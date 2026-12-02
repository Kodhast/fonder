package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.AvanzaSearchHit
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType

/** När Fondsök frågar Avanza (issue #304, #327; NAV-3, POR-11), och vilka träffar som kan läggas till. */
class AvanzaSearchRuleTest {

    @Test
    fun `ingen sökning när katalogen har träffar`() {
        assertNull(AvanzaSearchRule.searchTerm("Global", catalogHasHits = true))
    }

    @Test
    fun `ingen sökning för tomt eller för kort sökord`() {
        assertNull(AvanzaSearchRule.searchTerm("", catalogHasHits = false))
        assertNull(AvanzaSearchRule.searchTerm("  NT ", catalogHasHits = false))
    }

    @Test
    fun `kortkod på tre tecken söks, trimmad`() {
        assertEquals("XNA", AvanzaSearchRule.searchTerm(" XNA ", catalogHasHits = false))
    }

    @Test
    fun `ISIN skickas med versaler, namn som det skrevs`() {
        assertEquals("IE00BMFKG444", AvanzaSearchRule.searchTerm("ie00bmfkg444", catalogHasHits = false))
        assertEquals("Nordisk teknik", AvanzaSearchRule.searchTerm("Nordisk teknik", catalogHasHits = false))
    }

    @Test
    fun `bara en notering i kronor med ISIN kan läggas till`() {
        val sek = AvanzaSearchHit("1", "Nordisk Teknik 100 UCITS ETF", InstrumentType.ETF, "IE0000000001", "SEK", "NT100", "Stockholmsbörsen")
        assertTrue(sek.tradable)
        assertFalse(sek.copy(currency = "EUR").tradable)
        assertFalse(sek.copy(isin = null).tradable)
    }

    private val fund = AvanzaSearchHit("2", "Nordisk Global Index", InstrumentType.FUND, isin = null, currency = "SEK")

    @Test
    fun `en vanlig fond kan läggas till i alla valutor men bara med ISIN`() {
        assertFalse(fund.tradable)
        assertTrue(fund.copy(isin = "SE0000000002").tradable)
        assertTrue(fund.copy(isin = "LU0000000002", currency = "USD").tradable)
    }

    @Test
    fun `en fond behöver uppslag i guiden tills det gjorts – även med ISIN och risknivå, för valutan`() {
        assertTrue(fund.needsDetails)
        assertTrue(fund.copy(isin = "SE0000000002").needsDetails)
        assertTrue(fund.copy(isin = "SE0000000002", riskLevel = 4).needsDetails)
        assertFalse(fund.copy(detailsLoaded = true).needsDetails)
    }

    @Test
    fun `en ETF behöver uppslag bara för risknivån och bara i kronor`() {
        val etf = AvanzaSearchHit("1", "Nordisk Teknik 100 UCITS ETF", InstrumentType.ETF, "IE0000000001", "SEK")
        assertTrue(etf.needsDetails)
        assertFalse(etf.copy(riskLevel = 5).needsDetails)
        assertFalse(etf.copy(currency = "EUR").needsDetails)
    }

    @Test
    fun `toFund sparar ISIN som fundId med träffens typ och ger null utan ISIN`() {
        assertEquals(
            Fund(fundId = "LU0000000002", name = "Nordisk Global Index", currency = "USD", isin = "LU0000000002", instrumentType = InstrumentType.FUND),
            fund.copy(isin = "LU0000000002", currency = "USD").toFund()
        )
        assertNull(fund.toFund())
        assertNull(AvanzaSearchHit("1", "Alpin ETF", InstrumentType.ETF, "IE0000000001", "EUR").toFund())
    }
}
