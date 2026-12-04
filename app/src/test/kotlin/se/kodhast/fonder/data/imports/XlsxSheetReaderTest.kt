package se.kodhast.fonder.data.imports

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Den delade kalkylbladsläsaren (TP-13): datum som Excel-serienummer eller ISO-text. Raderna testas via parsrarna. */
class XlsxSheetReaderTest {

    @Test
    fun `excel-serienumret 46325 ar 30 oktober 2026`() {
        assertEquals(LocalDate.of(2026, 10, 30).toEpochDay(), XlsxSheetReader.epochDay("46325"))
        assertEquals(LocalDate.of(2026, 10, 30).toEpochDay(), XlsxSheetReader.epochDay("46325.75"))
        assertEquals(LocalDate.of(2026, 10, 30).toEpochDay(), XlsxSheetReader.epochDay("2026-10-30"))
        assertNull(XlsxSheetReader.epochDay("Köp"))
        assertNull(XlsxSheetReader.epochDay("0"))
    }

    @Test
    fun `ett ozippat blad kanns inte igen som zip`() {
        assertFalse(XlsxSheetReader.isZip("<worksheet/>".toByteArray()))
        assertTrue(XlsxSheetReader.isZip(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00)))
    }

    @Test
    fun `en cell utan r-attribut far kolumnen efter foregaende cell`() {
        val xml = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
            <row><c t="inlineStr"><is><t>a</t></is></c><c><v>1</v></c><c r="E1"><v>5</v></c><c><v>6</v></c></row>
            </sheetData></worksheet>
        """.trimIndent()

        assertEquals(mapOf("A" to "a", "B" to "1", "E" to "5", "F" to "6"), XlsxSheetReader.readSheetXml(xml, emptyList()).single())
    }

    @Test
    fun `kolumnnamn och index ar varandras omvandning`() {
        assertEquals(listOf("A", "Z", "AA", "AZ", "BA"), listOf(0, 25, 26, 51, 52).map(XlsxSheetReader::columnName))
        assertEquals(listOf(0, 25, 26, 51, 52), listOf("A", "Z", "AA", "AZ", "BA").map(XlsxSheetReader::columnIndex))
    }
}
