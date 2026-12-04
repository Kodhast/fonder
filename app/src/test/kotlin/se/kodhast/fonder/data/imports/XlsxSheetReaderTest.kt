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
}
