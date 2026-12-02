package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.EtfSearchHit

/** När Fondsök frågar Avanza efter en börshandlad fond (issue #304, POR-11). */
class EtfSearchRuleTest {

    @Test
    fun `ingen sökning när katalogen har träffar`() {
        assertNull(EtfSearchRule.searchTerm("Global", catalogHasHits = true))
    }

    @Test
    fun `ingen sökning för tomt eller för kort sökord`() {
        assertNull(EtfSearchRule.searchTerm("", catalogHasHits = false))
        assertNull(EtfSearchRule.searchTerm("  NT ", catalogHasHits = false))
    }

    @Test
    fun `kortkod på tre tecken söks, trimmad`() {
        assertEquals("XNA", EtfSearchRule.searchTerm(" XNA ", catalogHasHits = false))
    }

    @Test
    fun `ISIN skickas med versaler, namn som det skrevs`() {
        assertEquals("IE00BMFKG444", EtfSearchRule.searchTerm("ie00bmfkg444", catalogHasHits = false))
        assertEquals("Nordisk teknik", EtfSearchRule.searchTerm("Nordisk teknik", catalogHasHits = false))
    }

    @Test
    fun `bara en notering i kronor med ISIN kan läggas till`() {
        val sek = EtfSearchHit("1", "Nordisk Teknik 100 UCITS ETF", "IE0000000001", "NT100", "SEK", "Stockholmsbörsen")
        assertTrue(sek.tradable)
        assertFalse(sek.copy(currency = "EUR").tradable)
        assertFalse(sek.copy(isin = null).tradable)
    }
}
