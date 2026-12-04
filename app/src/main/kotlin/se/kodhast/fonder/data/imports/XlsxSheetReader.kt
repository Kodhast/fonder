package se.kodhast.fonder.data.imports

import java.time.LocalDate
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * Delad läsare för kalkylbladsexporter (regel 4): Handelsbankens innehavsexport
 * ([HoldingsImportParser]) och Avanzas transaktionsexport ([AvanzaTransactionsParser]). Läser
 * **första bladet** utan extra bibliotek – zip, delade strängar och bladets XML med en DOM-parser
 * härdad mot XXE.
 *
 * Två former: en riktig zip-baserad `.xlsx` (zip-magibytena `PK\x03\x04` avgör), eller bara
 * kalkylbladets råa XML (samma innehåll som `xl/worksheets/sheet1.xml`) – Handelsbankens export
 * är i praktiken det senare.
 *
 * Cellerna lämnas som text: delade strängar (`t="s"`) och inline-strängar slås upp, tal och
 * Excel-datum (serienummer) står som cellens råa värde (`"87.2519"`, `"46325"`). Tomma celler
 * saknas ofta helt i XML:en och saknas då i radens karta. Datum tolkas med [epochDay].
 */
object XlsxSheetReader {

    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04) // "PK\x03\x04"
    private val SHEET_ENTRY = Regex("""xl/worksheets/sheet\d+\.xml""")

    /** Excel räknar dagar från 1899-12-30 (med 1900 som felaktigt skottår inräknat för datum efter februari 1900). */
    private val EXCEL_EPOCH: LocalDate = LocalDate.of(1899, 12, 30)

    /** Excels största giltiga serienummer (9999-12-31) — större tal är inget datum. */
    private const val EXCEL_MAX_SERIAL = 2_958_465.0

    /** Sant om [bytes] börjar som en zip-fil (en riktig `.xlsx`). */
    fun isZip(bytes: ByteArray): Boolean = bytes.size >= ZIP_MAGIC.size && bytes.copyOfRange(0, ZIP_MAGIC.size).contentEquals(ZIP_MAGIC)

    /**
     * Första bladets rader, i filens ordning: kolumnbokstav (`"A"`, `"B"`, …) → cellens text. Tomt
     * om en zip saknar blad.
     */
    fun read(bytes: ByteArray): List<Map<String, String>> = if (isZip(bytes)) readZip(bytes) else readSheetXml(bytes.toString(Charsets.UTF_8), sharedStrings = emptyList())

    private fun readZip(bytes: ByteArray): List<Map<String, String>> {
        var sheetXml: String? = null
        var sharedStringsXml: String? = null

        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                when {
                    entry.name.matches(SHEET_ENTRY) && sheetXml == null ->
                        sheetXml = zip.readBytes().toString(Charsets.UTF_8)

                    entry.name == "xl/sharedStrings.xml" ->
                        sharedStringsXml = zip.readBytes().toString(Charsets.UTF_8)
                }
                entry = zip.nextEntry
            }
        }

        val xml = sheetXml ?: return emptyList()
        val sharedStrings = sharedStringsXml?.let { parseSharedStrings(it) } ?: emptyList()
        return readSheetXml(xml, sharedStrings)
    }

    /**
     * [value] som epoch-dag: ett ISO-datum (`"2026-10-30"`) eller ett Excel-serienummer (`"46325"`,
     * en eventuell tidsdel som decimaler kapas). Null om det inte är något av dem.
     */
    fun epochDay(value: String): Long? {
        val trimmed = value.trim()
        runCatching { LocalDate.parse(trimmed) }.getOrNull()?.let { return it.toEpochDay() }
        val serial = trimmed.toDoubleOrNull() ?: return null
        if (serial < 1.0 || serial > EXCEL_MAX_SERIAL) return null
        return EXCEL_EPOCH.plusDays(serial.toLong()).toEpochDay()
    }

    /**
     * XML-tolkning härdad mot XXE (external entities/DTD) — filen kommer från en
     * användarvald exportfil, inte en betrodd källa. `disallow-doctype-decl` räcker för att
     * stänga av både externa entiteter och DTD-baserade "billion laughs"-attacker.
     */
    private fun secureDocumentBuilder() = DocumentBuilderFactory.newInstance().apply {
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        isExpandEntityReferences = false
    }.newDocumentBuilder()

    internal fun parseSharedStrings(xml: String): List<String> {
        val doc = secureDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
        val items = doc.getElementsByTagName("si")
        return (0 until items.length).map { i ->
            val si = items.item(i) as Element
            val directText = si.getElementsByTagName("t")
            (0 until directText.length).joinToString("") { directText.item(it).textContent }
        }
    }

    /** Bladets rader ur dess XML, med delade strängar ur [sharedStrings]. */
    internal fun readSheetXml(xml: String, sharedStrings: List<String>): List<Map<String, String>> {
        val doc = secureDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
        val rowNodes = doc.getElementsByTagName("row")
        return (0 until rowNodes.length).map { i -> parseRow(rowNodes.item(i) as Element, sharedStrings) }
    }

    private fun parseRow(row: Element, sharedStrings: List<String>): Map<String, String> {
        val cellNodes = row.getElementsByTagName("c")
        val cells = mutableMapOf<String, String>()
        // `r` är valfritt i formatet: en cell utan det står i kolumnen efter föregående cell.
        var previous = -1
        for (i in 0 until cellNodes.length) {
            val cell = cellNodes.item(i) as Element
            val column = cell.getAttribute("r").takeWhile { it.isLetter() }.ifBlank { columnName(previous + 1) }
            previous = columnIndex(column)
            cells[column] = cellText(cell, sharedStrings)
        }
        return cells
    }

    /** "A" → 0, "Z" → 25, "AA" → 26. */
    internal fun columnIndex(column: String): Int = column.fold(0) { acc, c -> acc * 26 + (c.uppercaseChar() - 'A' + 1) } - 1

    /** 0 → "A", 25 → "Z", 26 → "AA". */
    internal fun columnName(index: Int): String {
        var n = index + 1
        val name = StringBuilder()
        while (n > 0) {
            name.insert(0, 'A' + (n - 1) % 26)
            n = (n - 1) / 26
        }
        return name.toString()
    }

    private fun cellText(cell: Element, sharedStrings: List<String>): String = when (cell.getAttribute("t")) {
        "inlineStr" -> firstChildText(cell, "is") ?: ""

        "s" -> firstChildText(cell, "v")
            ?.toIntOrNull()
            ?.let { sharedStrings.getOrNull(it) }
            ?: ""

        else -> firstChildText(cell, "v") ?: ""
    }

    private fun firstChildText(parent: Element, tagName: String): String? {
        val children = parent.getElementsByTagName(tagName)
        return if (children.length > 0) children.item(0).textContent else null
    }
}
