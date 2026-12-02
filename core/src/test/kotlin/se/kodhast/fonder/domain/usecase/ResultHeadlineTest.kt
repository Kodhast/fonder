package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Resultatkortets huvudrad (HEM-1): värdet minus det insatta är resultatet – även efter avrundningen. */
class ResultHeadlineTest {

    private fun total(netDeposits: Double, gain: Double?, partial: Boolean = false) = PortfolioTotalCalc.Result(
        netDepositsKr = netDeposits,
        totalGainKr = gain,
        totalGainFraction = null,
        moneyWeightedAnnualReturn = null,
        partial = partial,
        ageDays = 400
    )

    @Test
    fun `satt in ar insatt netto och resultatet ar vardet minus det`() {
        val headline = ResultHeadline.of(412_860.0, total(netDeposits = 380_000.0, gain = 32_860.0))!!
        assertEquals(412_860.0, headline.valueKr, 0.0)
        assertEquals(380_000.0, headline.depositedKr!!, 0.0)
        assertEquals(32_860.0, headline.gainKr, 0.0)
        assertFalse(headline.isLoss)
    }

    @Test
    fun `de visade talen gar ihop aven nar avrundningen annars gett en krona fel`() {
        // 412 860,60 − 380 000,40 = 32 860,20: var för sig blir det 412 861 − 380 000 = 32 861, inte 32 860.
        val headline = ResultHeadline.of(412_860.6, total(netDeposits = 380_000.4, gain = 32_860.2))!!
        assertEquals(headline.valueKr - headline.depositedKr!!, headline.gainKr, 0.0)
        assertEquals(MoneyFormat.kr(32_861.0), MoneyFormat.kr(headline.gainKr))
    }

    @Test
    fun `under tusen kronor behalls orena och talen gar ihop`() {
        val headline = ResultHeadline.of(500.25, total(netDeposits = 400.1, gain = 100.15))!!
        assertEquals(100.15, headline.gainKr, 1e-9)
    }

    @Test
    fun `en forlust ar tappat`() {
        val headline = ResultHeadline.of(95_880.0, total(netDeposits = 100_000.0, gain = -4_120.0))!!
        assertTrue(headline.isLoss)
        assertEquals(-4_120.0, headline.gainKr, 0.0)
    }

    @Test
    fun `utan positivt netto namns inget insatt`() {
        val headline = ResultHeadline.of(10_000.0, total(netDeposits = -2_000.0, gain = 12_000.0))!!
        assertNull(headline.depositedKr)
        assertEquals(12_000.0, headline.gainKr, 0.0)
    }

    @Test
    fun `saknas kurs for nagot innehav finns ingen huvudrad`() {
        assertNull(ResultHeadline.of(60_000.0, total(netDeposits = 50_000.0, gain = null, partial = true)))
        assertNull(ResultHeadline.of(0.0, PortfolioTotalCalc.Result.EMPTY))
    }

    @Test
    fun `displayed avrundar som kr visar`() {
        assertEquals(834.5, MoneyFormat.displayed(834.499), 0.0)
        assertEquals(1_235.0, MoneyFormat.displayed(1_234.5), 0.0)
        assertEquals(1_000.0, MoneyFormat.displayed(999.996), 0.0)
        assertEquals(-2_140.0, MoneyFormat.displayed(-2_140.4), 0.0)
    }
}
