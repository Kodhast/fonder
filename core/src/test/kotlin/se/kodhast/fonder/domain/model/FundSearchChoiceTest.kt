package se.kodhast.fonder.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Strängformen för valet "Sök hos" (NAV-3, issue #327). Formen sparas i DataStore och i
 * säkerhetskopian (NFR-1), så den låses här: ett ändrat format hade tyst gett tillbaka förvalet.
 */
class FundSearchChoiceTest {

    @Test
    fun `varje val rundturar genom strangformen`() {
        listOf(
            FundSearchChoice.Avanza,
            FundSearchChoice.AllCompanies,
            FundSearchChoice.Company(FundCompany.HANDELSBANKEN_ID),
            FundSearchChoice.Company("4711")
        ).forEach { choice ->
            assertEquals(choice, FundSearchChoice.decode(choice.encoded))
        }
    }

    @Test
    fun `strangformen ar last`() {
        assertEquals("avanza", FundSearchChoice.Avanza.encoded)
        assertEquals("all", FundSearchChoice.AllCompanies.encoded)
        assertEquals("company:1", FundSearchChoice.Company("1").encoded)
    }

    @Test
    fun `forvalet ar Avanza`() {
        assertEquals(FundSearchChoice.Avanza, FundSearchChoice.DEFAULT)
        assertEquals(FundSearchChoice.Avanza, FundSearchChoice.decode(null))
    }

    @Test
    fun `okand eller trasig strang ger forvalet`() {
        listOf("", "AVANZA", "nordnet", "company:", "company:  ", "company").forEach { raw ->
            assertEquals("\"$raw\"", FundSearchChoice.Avanza, FundSearchChoice.decode(raw))
        }
    }

    @Test
    fun `bolagets id behalls ordagrant`() {
        assertEquals(FundSearchChoice.Company("a:b"), FundSearchChoice.decode("company:a:b"))
    }
}
