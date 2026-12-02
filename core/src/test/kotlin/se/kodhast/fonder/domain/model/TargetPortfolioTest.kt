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

    @Test
    fun `hela procent ur en tredjedel var blir 100 med resten pa forsta raden`() {
        val third = 1.0 / 3.0
        val target = portfolio("FOND1" to third, "FOND2" to third, "FOND3" to third)

        assertTrue(target.isValid)
        assertEquals(listOf(34, 33, 33), target.wholePercents())
    }

    @Test
    fun `hela procent ger resten till storsta resten`() {
        // 12,5 / 37,5 / 50 → 12 + 37 + 50 = 99; resten 0,5 lika för de två första, den större vikten vinner.
        assertEquals(listOf(12, 38, 50), portfolio("FOND1" to 0.125, "FOND2" to 0.375, "FOND3" to 0.5).wholePercents())
        // Flyttalsfelet i 0,29 × 100 (28,999…) ger inte 28.
        assertEquals(listOf(71, 29), portfolio("FOND1" to 0.71, "FOND2" to 0.29).wholePercents())
        assertEquals(listOf(70, 15, 15), portfolio("FOND1" to 0.7, "FOND2" to 0.15, "FOND3" to 0.15).wholePercents())
    }

    @Test
    fun `hela procent ger en liten positiv vikt minst 1 procent tagen fran den storsta raden`() {
        // 0,4 % ur en säkerhetskopia hade avrundats till 0, och Spara hade tagit bort fonden.
        val small = portfolio("FOND1" to 0.6, "FOND2" to 0.004, "FOND3" to 0.396)
        assertTrue(small.isValid)
        assertEquals(listOf(59, 1, 40), small.wholePercents())
        // Två små vikter tar var sin procentenhet från den största raden.
        assertEquals(listOf(1, 98, 1), portfolio("FOND1" to 0.003, "FOND2" to 0.994, "FOND3" to 0.003).wholePercents())
    }
}
