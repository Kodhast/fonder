package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.usecase.SwitchEffectCalc.Direction

/** [TargetRiskCalc] (HEM-20, issue #352 C). */
class TargetRiskCalcTest {

    private val eps = 1e-12
    private val profile = mapOf(3 to 0.10, 4 to 0.50, 5 to 0.30, 6 to 0.10)

    @Test
    fun `malets vikter summeras per riskniva och jamfors med riskprofilen`() {
        // Två fonder på nivå 4 läggs ihop; nivå 3 finns bara i profilen.
        val result = TargetRiskCalc.compute(
            weights = mapOf("A" to 0.40, "B" to 0.30, "C" to 0.15, "D" to 0.15),
            riskByFundId = mapOf("A" to 4, "B" to 4, "C" to 5, "D" to 6),
            profileAllocation = profile
        )!!

        assertEquals(listOf(3, 4, 5, 6), result.effect.levels.map { it.level })
        assertEquals(listOf(0.0, 0.70, 0.15, 0.15), result.effect.levels.map { it.actualFraction }.map { Math.round(it * 1e9) / 1e9 })
        assertEquals(listOf(0.10, 0.50, 0.30, 0.10), result.effect.levels.map { it.targetFraction })
        // Snittet 4,45 mot profilens 4,40: mindre än en kvarts nivå – pengarna ligger på andra nivåer.
        assertEquals(Direction.MIXED, result.effect.direction)
        assertTrue(result.deviates)
        assertEquals(0.0, result.unknownWeight, eps)
    }

    @Test
    fun `mer pa hog risk an profilen`() {
        val result = TargetRiskCalc.compute(mapOf("A" to 0.5, "B" to 0.5), mapOf("A" to 6, "B" to 5), profile)!!

        assertEquals(Direction.TOO_MUCH_RISK, result.effect.direction)
    }

    @Test
    fun `en fond utan kand riskniva raknas som okand och aldrig pa en niva`() {
        val result = TargetRiskCalc.compute(
            weights = mapOf("A" to 0.80, "ETF" to 0.20),
            riskByFundId = mapOf("A" to 4, "ETF" to null),
            profileAllocation = mapOf(4 to 1.0)
        )!!

        assertEquals(0.20, result.unknownWeight, eps)
        assertEquals(listOf(4), result.effect.levels.map { it.level })
        assertEquals(1.0, result.effect.levels.single().actualFraction, eps)
        assertEquals(Direction.IN_LINE, result.effect.direction)
        assertFalse(result.deviates)
    }

    @Test
    fun `bara okanda fonder ger inget lage`() {
        val result = TargetRiskCalc.compute(mapOf("ETF" to 1.0), emptyMap(), profile)!!

        assertNull(result.effect.direction)
        assertFalse(result.deviates)
        assertEquals(1.0, result.unknownWeight, eps)
    }

    @Test
    fun `en avvikelse ar minst 5 pp, strax under ar det inte`() {
        // Samma gräns som riskkortet (MIN_GAP_PP): 5,1 pp är en avvikelse, 4,9 pp inte.
        val at = TargetRiskCalc.compute(mapOf("A" to 0.551, "B" to 0.449), mapOf("A" to 4, "B" to 5), mapOf(4 to 0.50, 5 to 0.50))!!
        val below = TargetRiskCalc.compute(mapOf("A" to 0.549, "B" to 0.451), mapOf("A" to 4, "B" to 5), mapOf(4 to 0.50, 5 to 0.50))!!

        assertTrue(at.deviates)
        assertFalse(below.deviates)
    }

    @Test
    fun `exakt 5 pp ar en avvikelse`() {
        // 55/45 mot 50/50: 5,0 pp på båda nivåerna – gränsen är "minst", som riskkortets.
        val exact = TargetRiskCalc.compute(mapOf("A" to 0.55, "B" to 0.45), mapOf("A" to 4, "B" to 5), mapOf(4 to 0.50, 5 to 0.50))!!

        assertTrue(exact.deviates)
    }

    @Test
    fun `utan profil eller utan vikter finns inget att granska`() {
        assertNull(TargetRiskCalc.compute(mapOf("A" to 1.0), mapOf("A" to 4), emptyMap()))
        assertNull(TargetRiskCalc.compute(emptyMap(), emptyMap(), profile))
        assertNull(TargetRiskCalc.compute(mapOf("A" to 0.0), mapOf("A" to 4), profile))
    }
}
