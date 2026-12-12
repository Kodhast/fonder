package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight

/** [TargetRiskContext.review] (HEM-20, issue #352 C). */
class TargetRiskSourceTest {

    private val context = TargetRiskContext(RiskProfile(targetAllocation = mapOf(4 to 1.0)), mapOf("A" to 4, "ETF" to null))

    @Test
    fun `en borttagen fond raknas inte alls, en fond utan niva ar okand`() {
        val review = context.review(TargetPortfolio(listOf(TargetWeight("A", 0.6), TargetWeight("ETF", 0.2), TargetWeight("BORTA", 0.2))))!!

        // Av de 80 % som finns i appen är ETF:ens 20 % okända – den borttagna fonden sägs ut i Mål mot nuläge (HEM-18).
        assertEquals(0.25, review.unknownWeight, 1e-12)
        assertEquals(1.0, review.effect.levels.single().actualFraction, 1e-12)
    }

    @Test
    fun `finns ingen av malets fonder kvar finns inget att granska`() {
        assertNull(context.review(TargetPortfolio(listOf(TargetWeight("BORTA", 1.0)))))
    }
}
