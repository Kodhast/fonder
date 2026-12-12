package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.usecase.NewMoneyCalc.Position
import se.kodhast.fonder.domain.usecase.RebalanceCalc.Advice
import se.kodhast.fonder.domain.usecase.RebalanceCalc.Leg

/**
 * [RebalanceCalc] (ANA-17, issue #351). Golden-värdena kommer ur
 * `python tools/fondmatte/fondmatte.py golden tools/fondmatte/ombalansering.json` → `rebalance.<fall>`; fallens namn står
 * i testnamnen. Påhittade portföljer.
 */
class RebalanceCalcTest {

    private fun advice(vararg positions: Position) = RebalanceCalc.compute(positions.toList()) as Advice

    private fun sell(fundId: String, kr: Double, shares: Long? = null) = Leg(fundId, sell = true, amountKr = kr, shares = shares)
    private fun buy(fundId: String, kr: Double, shares: Long? = null) = Leg(fundId, sell = false, amountKr = kr, shares = shares)

    private fun Advice.outIds() = outOfBand.map { it.fundId }

    private fun inBand(vararg positions: Position) = RebalanceCalc.compute(positions.toList()) is RebalanceCalc.InBand

    @Test
    fun `bandet ar min 5 pp och 25 procent av malet`() {
        assertEquals(5.0, RebalanceCalc.bandPp(0.70), 1e-12)
        assertEquals(3.75, RebalanceCalc.bandPp(0.15), 1e-12)
        assertEquals(0.5, RebalanceCalc.bandPp(0.02), 1e-12)
    }

    @Test
    fun `utanfor_bandet - salj overskottet, ETF i hela andelar och resten till storsta underskottet`() {
        val r = advice(Position("A", 144_300.0, 0.70), Position("B", 22_200.0, 0.15, wholeSharePrice = 570.0), Position("C", 19_900.0, 0.15))

        assertEquals(listOf("A", "C"), r.outIds())
        assertEquals(listOf(sell("A", 13_820.0), buy("C", 8_120.0), buy("B", 5_700.0, 10)), r.legs)
        assertEquals(13_820.0, r.soldKr, 1e-9)
        assertEquals(r.soldKr, r.boughtKr, 1e-9)
        assertEquals(60.0, r.redistributedKr, 1e-9)
        assertEquals("C", r.redistributedToFundId)
        assertEquals(0.0, r.leftoverKr, 1e-9)
    }

    @Test
    fun `acceptans_76_12_12 ger salj i forsta och kop i de tva andra, inom_bandet_73_14_13 inget`() {
        val r = advice(Position("A", 76_000.0, 0.70), Position("B", 12_000.0, 0.15), Position("C", 12_000.0, 0.15))
        assertEquals(listOf(sell("A", 6_000.0), buy("B", 3_000.0), buy("C", 3_000.0)), r.legs)

        assertTrue(inBand(Position("A", 73_000.0, 0.70), Position("B", 14_000.0, 0.15), Position("C", 13_000.0, 0.15)))
    }

    @Test
    fun `gransen ar inklusiv - precis_5_pp och precis_3_75_pp ar utanfor, strax_inom_3_75_pp inte`() {
        assertEquals(listOf("A"), advice(Position("A", 75_000.0, 0.70), Position("B", 12_500.0, 0.15), Position("C", 12_500.0, 0.15)).outIds())

        val r = advice(Position("A", 70_000.0, 0.70), Position("B", 11_250.0, 0.15), Position("C", 18_750.0, 0.15))
        assertEquals(listOf("B", "C"), r.outIds())
        assertEquals(listOf(sell("C", 3_750.0), buy("B", 3_750.0)), r.legs)

        assertTrue(inBand(Position("A", 70_000.0, 0.70), Position("B", 11_260.0, 0.15), Position("C", 18_740.0, 0.15)))
    }

    @Test
    fun `under_bandet och flera_utanfor - alla fonder stalls tillbaka, saljen forst`() {
        val under = advice(Position("A", 60_000.0, 0.70), Position("B", 20_000.0, 0.15), Position("C", 20_000.0, 0.15))
        assertEquals(listOf("A", "B", "C"), under.outIds())
        assertEquals(listOf(sell("B", 5_000.0), sell("C", 5_000.0), buy("A", 10_000.0)), under.legs)

        val flera = advice(Position("A", 50_000.0, 0.50), Position("B", 40_000.0, 0.30), Position("C", 10_000.0, 0.20))
        assertEquals(listOf("B", "C"), flera.outIds())
        assertEquals(listOf(sell("B", 10_000.0), buy("C", 10_000.0)), flera.legs)
    }

    @Test
    fun `etf_saljs_i_hela_andelar och rest_i_sald_fond`() {
        val etf = advice(Position("A", 40_000.0, 0.50), Position("B", 60_000.0, 0.50, wholeSharePrice = 812.5))
        assertEquals(listOf(sell("B", 9_750.0, 12), buy("A", 9_750.0)), etf.legs)

        // ETF:en köps i 30 andelar; resten 500 kr hamnar i A, som säljs – säljet minskar i stället.
        val rest = advice(Position("A", 80_000.0, 0.60), Position("B", 20_000.0, 0.40, wholeSharePrice = 650.0))
        assertEquals(listOf(sell("A", 19_500.0), buy("B", 19_500.0, 30)), rest.legs)
        assertEquals(500.0, rest.redistributedKr, 1e-9)
        assertEquals("A", rest.redistributedToFundId)
        assertEquals(rest.soldKr, rest.boughtKr, 1e-9)
    }

    @Test
    fun `bara_etf_rest_over redovisas som over`() {
        val r = advice(Position("A", 60_000.0, 0.50, wholeSharePrice = 333.0), Position("B", 40_000.0, 0.50, wholeSharePrice = 412.5))
        assertEquals(listOf(sell("A", 9_990.0, 30), buy("B", 9_900.0, 24)), r.legs)
        assertEquals(90.0, r.leftoverKr, 1e-9)
        assertEquals(r.soldKr, r.boughtKr + r.leftoverKr, 1e-9)
    }

    @Test
    fun `etf_andel_storre_an_overskottet och liten_andel_under_minsta_belopp ger inget rad`() {
        val etf = RebalanceCalc.compute(listOf(Position("A", 11_200.0, 0.50, wholeSharePrice = 2000.0), Position("B", 8_800.0, 0.50)))
        assertEquals(0.0, (etf as RebalanceCalc.BelowMinimum).largestLegKr, 1e-9)

        val liten = RebalanceCalc.compute(listOf(Position("A", 49_000.0, 0.49), Position("B", 49_000.0, 0.49), Position("C", 2_600.0, 0.02)))
        liten as RebalanceCalc.BelowMinimum
        assertEquals(listOf("C"), liten.outOfBand.map { it.fundId })
        assertEquals(588.0, liten.largestLegKr, 1e-9)
    }

    @Test
    fun `kurs_saknas, inget_investerat och inga fonder`() {
        assertEquals(RebalanceCalc.MissingPrice(listOf("B")), RebalanceCalc.compute(listOf(Position("A", 80_000.0, 0.70), Position("B", null, 0.30))))
        assertEquals(
            RebalanceCalc.MissingPrice(listOf("B")),
            RebalanceCalc.compute(listOf(Position("A", 80_000.0, 0.70), Position("B", 0.0, 0.30, wholeSharesOnly = true)))
        )
        assertEquals(RebalanceCalc.NothingInvested, RebalanceCalc.compute(listOf(Position("A", 0.0, 0.70), Position("B", 0.0, 0.30))))
        assertEquals(RebalanceCalc.NoFunds, RebalanceCalc.compute(emptyList()))
    }

    @Test
    fun `avstaendet galler 30 dagar fran dagen`() {
        assertFalse(RebalanceCalc.isDismissed(null, 100))
        assertTrue(RebalanceCalc.isDismissed(100, 100))
        assertTrue(RebalanceCalc.isDismissed(100, 129))
        assertFalse(RebalanceCalc.isDismissed(100, 130))
        // Ett datum i framtiden (fel klocka) döljer inte rådet.
        assertFalse(RebalanceCalc.isDismissed(100, 99))
    }
}
