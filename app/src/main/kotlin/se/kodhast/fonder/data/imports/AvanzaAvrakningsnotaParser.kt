package se.kodhast.fonder.data.imports

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import se.kodhast.fonder.domain.model.ImportSkippedRows
import se.kodhast.fonder.domain.model.ImportedOrderTransaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.SwedishNumberFormat

/**
 * Parsar Avanzas "Avräkningsnota" – PDF:en Avanza skickar efter varje köp eller sälj (IMP-12).
 * Isolerad i en egen fil – precis som [AvrakningsnotaPdfParser] och [AvanzaTransactionsParser] –
 * eftersom det är ett odokumenterat format som kan ändras.
 *
 * Notans värden står i PDF:ens **formulärfält**, inte i sidtexten (sidtexten har bara rubrikerna),
 * så parsern läser fälten ([PdfContent.formFields]) på namn. Verifierat mot en riktig köpnota för en
 * ETF 2026-12-08:
 * - `isin_number` och `instrument_name`: värdepapperet.
 * - `instrument_headline`: "Enligt uppdrag har vi för Er räkning köpt följande värdepapper:" – "köpt"
 *   ger köp. "sålt" ger sälj; en säljnota är inte verifierad mot en riktig fil.
 * - Avslutstabellen: rubrikerna i `instrument_<kolumn>_label` (Antal, Kurs, Valuta, Tid …) och ett
 *   avslut per rad i `instrument_<kolumn>_<rad>_value`. Kolumnerna hittas på rubriknamn, inte position.
 *   En order som gick i flera avslut blir en transaktion per avslut.
 * - `business_date` (affärsdatum, ÅÅÅÅ-MM-DD) är handelsdagen; saknas det används radens Tid (ÅÅMMDD).
 * - Avräkningens poster i `sum_<n>_label`/`sum_<n>_value`: posten vars rubrik börjar med "Courtage"
 *   blir courtaget, på första avslutet (summan är det som räknas, inte fördelningen).
 *
 * Beloppet är antal × kurs per avslut. Appen räknar i kronor: ett avslut i annan valuta än `SEK`
 * importeras inte utan räknas som "i annan valuta", som i Avanzas export (IMP-10).
 */
object AvanzaAvrakningsnotaParser {

    private const val ISIN = "isin_number"
    private const val NAME = "instrument_name"
    private const val HEADLINE = "instrument_headline"
    private const val BUSINESS_DATE = "business_date"
    private const val SHARES = "antal"
    private const val PRICE = "kurs"
    private const val CURRENCY = "valuta"
    private const val TIME = "tid"
    private const val SEK = "SEK"
    private const val FEE_LABEL = "courtage"

    /** Kolumnerna i avslutstabellen är numrerade från 1; fler än så här letas inte efter. */
    private const val MAX_COLUMNS = 20
    private const val MAX_SUMS = 20

    /** Typens namn i "Hoppades över"-raden, samma ord som i Avanzas export. */
    private const val BUY_LABEL = "Köp"
    private const val SELL_LABEL = "Sälj"

    private val isinRegex = Regex("""[A-Z]{2}[A-Z0-9]{9}\d""")
    private val tradeTimeFormat = DateTimeFormatter.ofPattern("yyMMdd")

    /** Notans köp eller sälj, och avslut som inte blev transaktioner. */
    data class Result(
        val transactions: List<ImportedOrderTransaction>,
        val skipped: ImportSkippedRows
    )

    /** Null om fälten inte är en avräkningsnota från Avanza (ingen ISIN eller ingen köpt/sålt-rubrik). */
    fun parse(fields: Map<String, String>, sourceFileName: String): Result? {
        fun field(name: String): String = fields[name]?.trim().orEmpty()

        val isin = field(ISIN).uppercase().takeIf { isinRegex.matches(it) } ?: return null
        val headline = field(HEADLINE).lowercase()
        val (type, typeLabel) = when {
            Regex("""\bköpt\b""").containsMatchIn(headline) -> TransactionType.KOP to BUY_LABEL
            Regex("""\bsålt\b""").containsMatchIn(headline) -> TransactionType.SALJ to SELL_LABEL
            else -> return null
        }

        val columns = (1..MAX_COLUMNS)
            .mapNotNull { column -> field("instrument_${column}_label").lowercase().takeIf { it.isNotEmpty() }?.let { it to column } }
            .toMap()
        val sharesColumn = columns[SHARES] ?: return null
        val priceColumn = columns[PRICE] ?: return null
        fun cell(column: Int?, row: Int): String = column?.let { field("instrument_${column}_${row}_value") }.orEmpty()

        val businessDay = parseDate(field(BUSINESS_DATE))
        val fee = (1..MAX_SUMS)
            .firstOrNull { field("sum_${it}_label").lowercase().startsWith(FEE_LABEL) }
            ?.let { SwedishNumberFormat.parse(field("sum_${it}_value")) }
            ?.let(::abs) ?: 0.0

        val transactions = mutableListOf<ImportedOrderTransaction>()
        var otherCurrency = 0
        var unreadable = 0
        var row = 1
        // Avslutsraderna ligger i följd; första raden utan antal avslutar tabellen.
        while (cell(sharesColumn, row).isNotEmpty()) {
            val currency = cell(columns[CURRENCY], row).uppercase()
            val shares = SwedishNumberFormat.parse(cell(sharesColumn, row))?.let(::abs)
            val price = SwedishNumberFormat.parse(cell(priceColumn, row))?.let(::abs)
            val epochDay = businessDay ?: parseTradeTime(cell(columns[TIME], row))
            when {
                currency.isNotEmpty() && currency != SEK -> otherCurrency++

                shares == null || price == null || shares <= 0.0 || price <= 0.0 || epochDay == null -> unreadable++

                else -> transactions += ImportedOrderTransaction(
                    isin = isin,
                    fundCompanyName = "",
                    fundName = field(NAME),
                    type = type,
                    epochDay = epochDay,
                    shares = shares,
                    pricePerShare = price,
                    amount = shares * price,
                    sourceFileName = sourceFileName,
                    fee = if (transactions.isEmpty()) fee else 0.0,
                    sourceRow = row
                )
            }
            row++
        }
        val otherCurrencyByType = if (otherCurrency > 0) mapOf(typeLabel to otherCurrency) else emptyMap()
        return Result(transactions, ImportSkippedRows(sourceFileName, emptyMap(), unreadable, otherCurrencyByType))
    }

    private fun parseDate(raw: String): Long? = runCatching { LocalDate.parse(raw).toEpochDay() }.getOrNull()

    /** Radens Tid, "ÅÅMMDD tt:mm:ss". */
    private fun parseTradeTime(raw: String): Long? = runCatching { LocalDate.parse(raw.substringBefore(' '), tradeTimeFormat).toEpochDay() }.getOrNull()
}
