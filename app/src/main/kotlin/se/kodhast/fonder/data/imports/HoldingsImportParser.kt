package se.kodhast.fonder.data.imports

import java.io.InputStream
import java.time.LocalDate
import se.kodhast.fonder.domain.model.ImportedHoldingRow
import se.kodhast.fonder.domain.usecase.SwedishNumberFormat

/**
 * Parsar Handelsbankens "Innehav Fonder"-export till [ImportedHoldingRow] (issue #8).
 * Isolerad i en egen fil — precis som [se.kodhast.fonder.data.network.HandelsbankenHtmlParser]
 * — eftersom det är ett odokumenterat exportformat som kan ändras.
 *
 * Exporten visade sig i praktiken **inte** vara en riktig zip-baserad `.xlsx` (OOXML) —
 * den är bara det inre kalkylbladets råa XML. Den delade [XlsxSheetReader] läser båda formerna.
 *
 * Kolumnordning (headerrad med "ISIN" i kolumn A): ISIN, Kortnamn, Värdepapper, Antal,
 * Senast, Valuta, Kursdatum, Marknadsvärde (SEK), Anskaffningsvärde (SEK),
 * Värdeutveckling (SEK). Antal m.fl. lagras ibland som inline-textsträngar med svenskt
 * decimalkomma, ibland som numeriska celler med punkt — [SwedishNumberFormat.parse]
 * hanterar båda (komma-ersättning är ofarlig på redan punkt-separerade tal).
 */
object HoldingsImportParser {

    private val dateFormatter = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE

    /** Läser en exportfil (t.ex. från en filväljare) och returnerar de parsade raderna. */
    fun parse(input: InputStream): List<ImportedHoldingRow> = toHoldingRows(XlsxSheetReader.read(input.readBytes()))

    internal fun parseSheetXml(xml: String, sharedStrings: List<String>): List<ImportedHoldingRow> = toHoldingRows(XlsxSheetReader.readSheetXml(xml, sharedStrings))

    private fun toHoldingRows(rows: List<Map<String, String>>): List<ImportedHoldingRow> {
        val headerIndex = rows.indexOfFirst { it["A"]?.trim() == "ISIN" }
        if (headerIndex == -1) return emptyList()

        return rows.drop(headerIndex + 1)
            .takeWhile { !it["A"].isNullOrBlank() }
            .mapNotNull { cells -> toHoldingRow(cells) }
    }

    private fun toHoldingRow(cells: Map<String, String>): ImportedHoldingRow? {
        val isin = cells["A"]?.trim().orEmpty()
        if (isin.isEmpty()) return null
        val shares = cells["D"]?.let(SwedishNumberFormat::parse) ?: return null
        val acquisitionValue = cells["I"]?.let(SwedishNumberFormat::parse) ?: return null
        if (shares == 0.0) return null
        val quoteDate = cells["G"]?.trim()?.let { runCatching { LocalDate.parse(it, dateFormatter) }.getOrNull() }
        return ImportedHoldingRow(
            isin = isin,
            fundCompanyName = cells["B"]?.trim().orEmpty(),
            fundName = cells["C"]?.trim().orEmpty(),
            shares = shares,
            latestNav = cells["E"]?.let(SwedishNumberFormat::parse) ?: 0.0,
            currency = cells["F"]?.trim().orEmpty(),
            quoteEpochDay = quoteDate?.toEpochDay() ?: LocalDate.now().toEpochDay(),
            marketValue = cells["H"]?.let(SwedishNumberFormat::parse) ?: 0.0,
            acquisitionValue = acquisitionValue
        )
    }
}
