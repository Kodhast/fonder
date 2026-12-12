package se.kodhast.fonder.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.usecase.MoneyFormat

class MoneyFormatTest {

    @Test
    fun `kr formaterar under tusen kronor med tva decimaler komma och kr-suffix`() {
        val out = MoneyFormat.kr(834.5)
        assertEquals("834,50 kr", out)
    }

    @Test
    fun `kr visar hela kronor fran tusen kronor`() {
        // sv-SE: tusentalsavgränsaren kan vara vanligt eller hårt blanksteg.
        fun kr(amount: Double) = MoneyFormat.kr(amount).replace('\u00A0', ' ').replace('\u202F', ' ')
        assertEquals("1 235 kr", kr(1234.5))
        assertEquals("412 860 kr", kr(412_860.0))
        assertEquals("1 000 kr", kr(1000.0))
        assertEquals("999,99 kr", kr(999.99))
        // Gränsen gäller beloppet avrundat till ören: aldrig "1 000,00 kr".
        assertEquals("1 000 kr", kr(999.996))
        assertEquals("-2 140 kr", kr(-2140.0))
        assertEquals("-50,00 kr", kr(-50.0))
        // Kronorna avrundas från det exakta beloppet, inte från det örenavrundade.
        assertEquals("1 234 kr", kr(1234.495))
        assertEquals("NaN kr", MoneyFormat.kr(Double.NaN))
    }

    @Test
    fun `krExact behaller oren aven over tusen kronor`() {
        assertEquals("1 234,50 kr", MoneyFormat.krExact(1234.5).replace('\u00A0', ' ').replace('\u202F', ' '))
    }

    @Test
    fun `percentSigned ger plus for positiv avkastning`() {
        val out = MoneyFormat.percentSigned(0.1234)
        assertTrue("fick: $out", out.startsWith("+"))
        assertTrue("fick: $out", out.contains("12,3"))
    }

    @Test
    fun `krSigned ger plus for inflode och akta minustecken for utflode`() {
        assertEquals("+2 140 kr", MoneyFormat.krSigned(2140.0).replace('\u00A0', ' ').replace('\u202F', ' '))
        assertEquals("−50,00 kr", MoneyFormat.krSigned(-50.0).replace('\u00A0', ' ').replace('\u202F', ' '))
    }

    @Test
    fun `percentSigned ger minustecken for negativ avkastning`() {
        assertTrue(MoneyFormat.percentSigned(-0.05).startsWith("−"))
    }

    @Test
    fun `percent ger osignerad procent med en decimal`() {
        val out = MoneyFormat.percent(0.182)
        assertTrue("fick: $out", out.contains("18,2"))
        assertTrue("fick: $out", out.trim().endsWith("%"))
        assertTrue("fick: $out", !out.startsWith("+")) // aldrig tecken (volatilitet är aldrig negativ)
    }

    @Test
    fun `percentWhole ger hela procent avrundat halvt uppat (POR-13)`() {
        assertEquals("62 %", MoneyFormat.percentWhole(0.62))
        assertEquals("3 %", MoneyFormat.percentWhole(0.025))
        assertEquals("31 %", MoneyFormat.percentWhole(0.3149))
        assertEquals("0 %", MoneyFormat.percentWhole(0.0))
    }

    @Test
    fun `percentRange visar hogst tva decimaler utan avslutande nollor (ANA-17)`() {
        assertEquals("65–75 %", MoneyFormat.percentRange(0.65, 0.75))
        assertEquals("11,25–18,75 %", MoneyFormat.percentRange(0.1125, 0.1875))
        assertEquals("0–2,5 %", MoneyFormat.percentRange(0.0, 0.025))
    }

    @Test
    fun `decimal ger tva decimaler och akta minustecken`() {
        assertTrue("fick: ${MoneyFormat.decimal(0.8)}", MoneyFormat.decimal(0.8).contains("0,80"))
        assertTrue(MoneyFormat.decimal(-0.4).startsWith("−"))
    }

    @Test
    fun `feePercent formaterar en avgift med tva decimaler, tar emot procentsiffran direkt`() {
        // Källans totalFee är redan en procentsiffra (0.73 = 0,73 %), ingen fraction (issue #59).
        val out = MoneyFormat.feePercent(0.73)
        assertTrue("fick: $out", out.contains("0,73"))
        assertTrue("fick: $out", out.trim().endsWith("%"))
    }

    @Test
    fun `feePercent behaller bada decimalerna for smaskillnader`() {
        // En decimal (som percent()) hade avrundat bort just den här skillnaden.
        assertTrue(MoneyFormat.feePercent(0.21).contains("0,21"))
        assertTrue(MoneyFormat.feePercent(0.20).contains("0,20"))
    }

    private fun plain(text: String) = text.replace('\u00A0', ' ').replace('\u202F', ' ')

    @Test
    fun `krWhole avrundar till hela kronor med akta minustecken`() {
        assertEquals("−2 130 kr", plain(MoneyFormat.krWhole(-2129.6)))
        assertEquals("250 000 kr", plain(MoneyFormat.krWhole(250_000.0)))
        assertEquals("0 kr", plain(MoneyFormat.krWhole(-0.4)))
    }

    @Test
    fun `rate visar hogst tva decimaler utan avslutande nollor`() {
        assertEquals("3,55 %", MoneyFormat.rate(0.0355))
        assertEquals("0,4 %", MoneyFormat.rate(0.004))
        assertEquals("30 %", MoneyFormat.rate(0.3))
        assertEquals("1,25 %", MoneyFormat.rate(0.0125))
    }
}
