package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Test

/** Avgiften användaren anger för en fond utan källans avgift (issue #304, POR-11). */
class ManualFeeTest {

    @Test
    fun `komma tolkas som decimaltecken`() {
        assertEquals(ManualFee.Input.Valid(0.2), ManualFee.parse("0,20"))
    }

    @Test
    fun `punkt, mellanslag och procenttecken tolkas`() {
        assertEquals(ManualFee.Input.Valid(0.35), ManualFee.parse(" 0.35 % "))
    }

    @Test
    fun `tomt fält rensar avgiften`() {
        assertEquals(ManualFee.Input.Valid(null), ManualFee.parse("  "))
    }

    @Test
    fun `gränserna 0 och 100 är giltiga`() {
        assertEquals(ManualFee.Input.Valid(0.0), ManualFee.parse("0"))
        assertEquals(ManualFee.Input.Valid(100.0), ManualFee.parse("100"))
    }

    @Test
    fun `över 100, negativt och otolkbart nekas`() {
        listOf("100,01", "-0,2", "abc", "0,2,1", "NaN", "Infinity").forEach {
            assertEquals(it, ManualFee.Input.Invalid, ManualFee.parse(it))
        }
    }

    @Test
    fun `angiven avgift förifylls med decimalkomma, ingen avgift ger tomt fält`() {
        assertEquals("0,2", ManualFee.editText(0.2))
        assertEquals("", ManualFee.editText(null))
    }

    @Test
    fun `källans avgift går före den angivna`() {
        assertEquals(ManualFee.Status.FromSource, ManualFee.status(sourceFeePercent = 0.4, manualFeePercent = 0.2, holdingValue = 10_000.0))
    }

    @Test
    fun `utan någon avgift är den okänd`() {
        assertEquals(ManualFee.Status.Unknown, ManualFee.status(sourceFeePercent = null, manualFeePercent = null, holdingValue = 10_000.0))
    }

    @Test
    fun `angiven avgift ger årskostnaden ur aktuellt värde`() {
        val status = ManualFee.status(sourceFeePercent = null, manualFeePercent = 0.2, holdingValue = 19_500.0) as ManualFee.Status.Manual
        assertEquals(0.2, status.percent, 1e-9)
        assertEquals(39.0, status.annualFeeKr!!, 1e-9)
    }

    @Test
    fun `angiven avgift utan känt värde ger inga kronor`() {
        assertEquals(ManualFee.Status.Manual(0.2, null), ManualFee.status(sourceFeePercent = null, manualFeePercent = 0.2, holdingValue = null))
    }
}
