package se.kodhast.fonder.domain.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Målportföljens regel för vad som går att spara (issue #306). Påhittade fond-id:n. */
class TargetPortfolioTest {

    private fun portfolio(vararg weights: Pair<String, Double>) = TargetPortfolio(weights.map { (id, weight) -> TargetWeight(id, weight) })

    @Test
    fun `70-15-15 ar giltig trots flyttalsfelet i summan`() {
        val target = portfolio("FOND1" to 0.7, "FOND2" to 0.15, "FOND3" to 0.15)

        assertTrue(target.isValid)
        assertEquals(1.0, target.weightSum, TargetPortfolio.SUM_TOLERANCE)
    }

    @Test
    fun `en enda fond med hela vikten ar giltig`() {
        assertTrue(portfolio("FOND1" to 1.0).isValid)
    }

    @Test
    fun `ingen fond alls ar ogiltig`() {
        assertFalse(TargetPortfolio(emptyList()).isValid)
    }

    @Test
    fun `en summa som inte ar 100 procent ar ogiltig`() {
        assertFalse(portfolio("FOND1" to 0.7, "FOND2" to 0.29).isValid)
        assertFalse(portfolio("FOND1" to 0.7, "FOND2" to 0.31).isValid)
        assertEquals(0.99, portfolio("FOND1" to 0.7, "FOND2" to 0.29).weightSum, 1e-9)
    }

    @Test
    fun `samma fond tva ganger ar ogiltig aven nar summan stammer`() {
        assertFalse(portfolio("FOND1" to 0.5, "FOND1" to 0.5).isValid)
    }

    @Test
    fun `en vikt pa noll eller under ar ogiltig`() {
        assertFalse(portfolio("FOND1" to 1.0, "FOND2" to 0.0).isValid)
        assertFalse(portfolio("FOND1" to 1.2, "FOND2" to -0.2).isValid)
    }

    @Test
    fun `NaN och oandligt ar ogiltiga`() {
        assertFalse(portfolio("FOND1" to Double.NaN).isValid)
        assertFalse(portfolio("FOND1" to Double.POSITIVE_INFINITY).isValid)
    }

    @Test
    fun `ett tomt fond-id ar ogiltigt`() {
        assertFalse(portfolio(" " to 1.0).isValid)
    }

    @Test
    fun `serialiseringen ar ett stabilt format med vikterna i ordning`() {
        // Formatet hamnar i DataStore och i säkerhetskopian — fältnamnen får inte glida.
        val target = portfolio("FOND1" to 0.7, "FOND2" to 0.3)

        val json = Json.encodeToString(TargetPortfolio.serializer(), target)

        assertEquals("""{"weights":[{"fundId":"FOND1","weight":0.7},{"fundId":"FOND2","weight":0.3}]}""", json)
        assertEquals(target, Json.decodeFromString(TargetPortfolio.serializer(), json))
    }
}
