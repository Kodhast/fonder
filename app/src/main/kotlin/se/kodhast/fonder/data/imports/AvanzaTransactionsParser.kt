package se.kodhast.fonder.data.imports

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlin.math.abs
import se.kodhast.fonder.domain.model.ImportSkippedRows
import se.kodhast.fonder.domain.model.ImportedOrderTransaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.SwedishNumberFormat

/**
 * Parsar Avanzas transaktionsexport (Transaktioner på avanza.se) till köp och sälj (IMP-10).
 * Isolerad i en egen fil – precis som [AvrakningsnotaPdfParser] och [HoldingsImportParser] –
 * eftersom det är ett odokumenterat exportformat som kan ändras.
 *
 * Exporten är en `.xlsx` med ett blad (läses av den delade [XlsxSheetReader]): rubrikrad med
 * `Datum`, `Konto`, `Typ av transaktion`, `Värdepapper/beskrivning`, `Antal`, `Kurs`, `Belopp`,
 * `Transaktionsvaluta`, `Courtage`, `Valutakurs`, `Instrumentvaluta`, `ISIN` och `Resultat`. Datum
 * är Excel-serienummer, tal riktiga numeriska celler och tomma celler saknas. Samma rubriker som
 * semikolonseparerad text (CSV, decimalkomma, datum som `ÅÅÅÅ-MM-DD`) läses med samma radmappning.
 *
 * Kolumnerna hittas på rubriknamn, inte position: Avanza kan byta ordning eller lägga till
 * kolumner. Saknas en nödvändig rubrik är filen ingen transaktionsexport och [parse] ger null.
 *
 * Bara `Köp` och `Sälj` blir transaktioner. Antal, kurs, belopp och courtage sparas som magnitud –
 * riktningen bärs av typen (tecknet på Antal vid sälj är inte verifierat mot en riktig fil). Övriga
 * typer räknas per typ i [Result.skipped]. Kolumnen `Konto` läses aldrig.
 *
 * Appen räknar i kronor. Ett köp eller sälj vars `Transaktionsvaluta` eller `Instrumentvaluta` anger en
 * annan valuta än `SEK` importeras inte utan räknas som "i annan valuta"; att räkna om med `Valutakurs`
 * vore en gissning om vilken kurs exporten avser. En tom cell eller en saknad kolumn räknas som kronor.
 */
object AvanzaTransactionsParser {

    private const val DATE = "datum"
    private const val TYPE = "typ av transaktion"
    private const val NAME = "värdepapper/beskrivning"
    private const val SHARES = "antal"
    private const val PRICE = "kurs"
    private const val AMOUNT = "belopp"
    private const val FEE = "courtage"
    private const val ISIN = "isin"
    private const val TRANSACTION_CURRENCY = "transaktionsvaluta"
    private const val INSTRUMENT_CURRENCY = "instrumentvaluta"
    private const val SEK = "SEK"

    /** Rubriker som måste finnas; `Belopp` och `Courtage` är valfria. */
    private val REQUIRED = listOf(DATE, TYPE, NAME, SHARES, PRICE, ISIN)

    private const val CSV_SEPARATOR = ';'
    private val BOM = Char(0xFEFF)
    private val NARROW_NO_BREAK_SPACE = Char(0x202F)

    /** Filens köp och sälj, och raderna som hoppades över. */
    data class Result(
        val transactions: List<ImportedOrderTransaction>,
        val skipped: ImportSkippedRows
    )

    /** Null om filen inte har Avanzas rubrikrad. */
    fun parse(bytes: ByteArray, sourceFileName: String): Result? {
        val rows = if (XlsxSheetReader.isZip(bytes)) xlsxRows(bytes) else csvRows(decode(bytes))
        return parseRows(rows, sourceFileName)
    }

    /** Bladets celler i kolumnordning (A, B, … Z, AA, …), med tomma celler som tom text. */
    private fun xlsxRows(bytes: ByteArray): List<List<String>> = XlsxSheetReader.read(bytes).map { cells ->
        val width = cells.keys.maxOfOrNull(XlsxSheetReader::columnIndex)?.plus(1) ?: 0
        List(width) { index -> cells[XlsxSheetReader.columnName(index)].orEmpty() }
    }

    /** UTF-8 (med eller utan BOM); en fil som inte är giltig UTF-8 läses som Windows-1252. */
    private fun decode(bytes: ByteArray): String {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            String(bytes, charset("windows-1252"))
        }
        return text.trimStart(BOM)
    }

    /** Semikolonseparerade rader; fält inom citattecken får innehålla semikolon och `""`. */
    internal fun csvRows(text: String): List<List<String>> = text.lineSequence()
        .map { it.trimEnd('\r') }
        .map(::splitCsvLine)
        .toList()

    private fun splitCsvLine(line: String): List<String> {
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && line.getOrNull(i + 1) == '"' -> {
                    field.append('"')
                    i++
                }

                c == '"' -> quoted = !quoted

                !quoted && c == CSV_SEPARATOR -> {
                    fields += field.toString()
                    field.clear()
                }

                else -> field.append(c)
            }
            i++
        }
        fields += field.toString()
        return fields
    }

    internal fun parseRows(rows: List<List<String>>, sourceFileName: String): Result? {
        val headerIndex = rows.indexOfFirst { row -> row.map(::normalize).containsAll(REQUIRED) }
        if (headerIndex < 0) return null
        val columns = rows[headerIndex].mapIndexed { index, name -> normalize(name) to index }.toMap()

        val transactions = mutableListOf<ImportedOrderTransaction>()
        val skipped = linkedMapOf<String, Int>()
        val otherCurrency = linkedMapOf<String, Int>()
        var unreadable = 0

        rows.forEachIndexed { rowIndex, row ->
            if (rowIndex <= headerIndex) return@forEachIndexed
            fun cell(name: String): String = columns[name]?.let { row.getOrNull(it) }?.trim().orEmpty()

            val typeText = cell(TYPE)
            val type = when (typeText.lowercase()) {
                "köp" -> TransactionType.KOP

                "sälj" -> TransactionType.SALJ

                "" -> return@forEachIndexed

                else -> {
                    skipped[typeText] = (skipped[typeText] ?: 0) + 1
                    return@forEachIndexed
                }
            }
            // Appen räknar i kronor: ett köp eller sälj i annan valuta importeras inte som kronor.
            val currencies = listOf(TRANSACTION_CURRENCY, INSTRUMENT_CURRENCY).filter { it in columns }.map { cell(it).uppercase() }
            // En tom valutacell räknas som kronor; bara en angiven annan valuta avvisas.
            if (currencies.any { it.isNotEmpty() && it != SEK }) {
                otherCurrency[typeText] = (otherCurrency[typeText] ?: 0) + 1
                return@forEachIndexed
            }
            val transaction = toTransaction(type, ::cell, sourceFileName, rowIndex)
            if (transaction == null) unreadable++ else transactions += transaction
        }
        return Result(transactions, ImportSkippedRows(sourceFileName, skipped, unreadable, otherCurrency))
    }

    private fun toTransaction(
        type: TransactionType,
        cell: (String) -> String,
        sourceFileName: String,
        rowIndex: Int
    ): ImportedOrderTransaction? {
        val isin = cell(ISIN).uppercase()
        if (isin.isEmpty()) return null
        val epochDay = XlsxSheetReader.epochDay(cell(DATE)) ?: return null
        val shares = number(cell(SHARES))?.let(::abs) ?: return null
        val price = number(cell(PRICE))?.let(::abs) ?: return null
        if (shares <= 0.0 || price <= 0.0) return null
        return ImportedOrderTransaction(
            isin = isin,
            fundCompanyName = "",
            fundName = cell(NAME),
            type = type,
            epochDay = epochDay,
            shares = shares,
            pricePerShare = price,
            amount = number(cell(AMOUNT))?.let(::abs) ?: (shares * price),
            sourceFileName = sourceFileName,
            fee = number(cell(FEE))?.let(::abs) ?: 0.0,
            sourceRow = rowIndex
        )
    }

    private fun number(raw: String): Double? = SwedishNumberFormat.parse(raw.replace(NARROW_NO_BREAK_SPACE, ' '))

    private fun normalize(header: String): String = header.trim().trimStart(BOM).lowercase()
}
