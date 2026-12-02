package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Innehavskortet i Fonddetalj (POR-6, ANA-10): värdet minus köpt för är vinsten – även efter avrundningen. */
class HoldingHeadlineTest {

    @Test
    fun `vinsten ar vardet minus kopt for och procenten ar mot kopt for`() {
        val headline = HoldingHeadline.of(value = 34_250.0, boughtFor = 30_000.0)
        assertEquals(34_250.0, headline.valueKr, 0.0)
        assertEquals(30_000.0, headline.boughtForKr, 0.0)
        assertEquals(4_250.0, headline.gainKr, 0.0)
        assertEquals(4_250.0 / 30_000.0, headline.gainFraction!!, 1e-12)
    }

    @Test
    fun `de visade talen gar ihop aven nar avrundningen annars gett en krona fel`() {
        // 34 250,40 − 29 999,60 = 4 250,80: var för sig blir det 34 250 − 30 000 = 4 250, inte 4 251.
        val headline = HoldingHeadline.of(value = 34_250.4, boughtFor = 29_999.6)
        assertEquals(headline.valueKr - headline.boughtForKr, headline.gainKr, 0.0)
        assertEquals(MoneyFormat.kr(4_250.0), MoneyFormat.kr(headline.gainKr))
        // Procenten på de exakta talen, som Holding.gainLossFraction.
        assertEquals(4_250.8 / 29_999.6, headline.gainFraction!!, 1e-12)
    }

    @Test
    fun `forlust ger negativ vinst och procent`() {
        val headline = HoldingHeadline.of(value = 18_400.0, boughtFor = 20_000.0)
        assertEquals(-1_600.0, headline.gainKr, 0.0)
        assertEquals(-0.08, headline.gainFraction!!, 1e-12)
    }

    @Test
    fun `under tusen kronor behalls oren och talen gar ihop`() {
        val headline = HoldingHeadline.of(value = 512.35, boughtFor = 500.1)
        assertEquals(512.35, headline.valueKr, 0.0)
        assertEquals(500.1, headline.boughtForKr, 0.0)
        assertEquals(12.25, headline.gainKr, 1e-9)
    }

    @Test
    fun `utan positivt kopt for finns ingen procent`() {
        assertNull(HoldingHeadline.of(value = 100.0, boughtFor = 0.0).gainFraction)
    }
}
