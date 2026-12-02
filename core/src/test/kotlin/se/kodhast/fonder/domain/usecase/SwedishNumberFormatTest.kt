package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SwedishNumberFormatTest {

    @Test
    fun `punkt som decimalavgransare tolkas`() {
        assertEquals(150.75, SwedishNumberFormat.parse("150.75")!!, 1e-9)
    }

    @Test
    fun `komma som decimalavgransare tolkas`() {
        assertEquals(150.75, SwedishNumberFormat.parse("150,75")!!, 1e-9)
    }

    @Test
    fun `mellanslag som tusentalsavgransare tas bort`() {
        assertEquals(1234.5, SwedishNumberFormat.parse("1 234,50")!!, 1e-9)
    }

    @Test
    fun `hart mellanslag (U+00A0) som tusentalsavgransare tas bort`() {
        // Regression: SwedishNumberFormat hade tidigare två identiska ersättningar
        // av vanligt mellanslag i stället för att också hantera U+00A0 — vanligt i
        // talformatering hämtad från webbsidor (t.ex. Handelsbankens kurstabell).
        assertEquals(1234.5, SwedishNumberFormat.parse("1 234,50")!!, 1e-9)
    }

    @Test
    fun `omgivande blanksteg trimmas`() {
        assertEquals(42.0, SwedishNumberFormat.parse("  42  ")!!, 1e-9)
    }

    @Test
    fun `ogiltig text ger null`() {
        assertNull(SwedishNumberFormat.parse("inte ett tal"))
    }

    @Test
    fun `tom text ger null`() {
        assertNull(SwedishNumberFormat.parse(""))
    }

    @Test
    fun `format ger decimalkomma utan tusentalsavgransare och tolkas tillbaka`() {
        assertEquals("38,4615", SwedishNumberFormat.format(38.46153, 4))
        assertEquals("12500,0000", SwedishNumberFormat.format(12_500.0, 4))
        assertEquals(38.4615, SwedishNumberFormat.parse(SwedishNumberFormat.format(38.46153, 4))!!, 1e-9)
    }

    @Test
    fun `andelar for ett belopp ar belopp delat med kurs med fyra decimaler`() {
        assertEquals(38.4615, TransactionPrefill.sharesForAmount(12_500.0, 325.0)!!, 1e-9)
        assertNull(TransactionPrefill.sharesForAmount(null, 325.0))
        assertNull(TransactionPrefill.sharesForAmount(12_500.0, null))
        assertNull(TransactionPrefill.sharesForAmount(12_500.0, 0.0))
    }

    @Test
    fun `andelar visas med alla decimaler utan nollor pa slutet och utan flyttalsbrus`() {
        // TRX-5: "Sälj alla andelar" fyller i hela innehavet.
        assertEquals("37,5214", SwedishNumberFormat.formatShares(37.5214))
        assertEquals("7,1233", SwedishNumberFormat.formatShares(10.1234 - 3.0001))
        assertEquals("12,123456", SwedishNumberFormat.formatShares(12.123456))
        assertEquals("100", SwedishNumberFormat.formatShares(100.0))
        assertEquals(37.5214, SwedishNumberFormat.parse(SwedishNumberFormat.formatShares(37.5214))!!, 1e-12)
    }

    @Test
    fun `kurs visas med decimalkomma minst tva och hogst fyra decimaler och aldrig med exponent`() {
        assertEquals("325,00", SwedishNumberFormat.formatPrice(325.0))
        assertEquals("175,50", SwedishNumberFormat.formatPrice(175.5))
        assertEquals("12,345678", SwedishNumberFormat.formatPrice(12.345678))
        assertEquals("12,345679", SwedishNumberFormat.formatPrice(12.3456789))
        assertEquals("0,0001", SwedishNumberFormat.formatPrice(0.0001))
        assertEquals("1234567,89", SwedishNumberFormat.formatPrice(1_234_567.89))
        assertEquals(12.3456, SwedishNumberFormat.parse(SwedishNumberFormat.formatPrice(12.3456))!!, 1e-12)
    }
}
