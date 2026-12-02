package se.kodhast.fonder.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import se.kodhast.fonder.domain.usecase.NewMoneyCalc.Allocation
import se.kodhast.fonder.domain.usecase.NewMoneyCalc.MissingPrice
import se.kodhast.fonder.domain.usecase.NewMoneyCalc.Position
import se.kodhast.fonder.domain.usecase.NewMoneyCalc.Status

/**
 * [NewMoneyCalc] (ANA-16, issue #306). Golden-värdena kommer ur
 * `python tools/fondmatte/fondmatte.py golden tools/fondmatte/nyapengar.json` → `new_money.<fall>`;
 * fallens namn står i testnamnen. Påhittade portföljer.
 *
 * Innehav utanför målet finns inte här: anroparen filtrerar bort dem före anropet (se klassens KDoc),
 * så de påverkar varken S eller vikterna.
 */
class NewMoneyCalcTest {

    private val eps = 1e-9

    private val control = listOf(
        Position("A", 152_400.0, 0.70),
        Position("B", 28_300.0, 0.15, wholeSharePrice = 658.20),
        Position("C", 21_900.0, 0.15)
    )

    private fun allocate(positions: List<Position>, amount: Double) = NewMoneyCalc.allocate(positions, amount) as Allocation

    private fun assertBuys(expected: List<Double>, result: Allocation) =
        expected.zip(result.buys.map { it.buyKr }).forEach { (e, a) -> assertEquals(e, a, eps) }

    @Test
    fun `kontrollexempel - fyll underifran, ETF i hela andelar och resten till storsta underskottet`() {
        val r = allocate(control, 10_000.0)

        assertEquals(1790.0, r.fillLevelKr, eps)
        assertEquals(listOf(0.0, 3590.0, 9990.0), r.buys.map { it.shortfallKr })
        assertBuys(listOf(0.0, 1316.4, 8683.6), r)
        assertEquals(listOf(null, 2L, null), r.buys.map { it.shares })
        assertEquals(483.6, r.redistributedKr, eps)
        assertEquals("C", r.redistributedToFundId)
        assertEquals(0.0, r.leftoverKr, eps)
        assertEquals(10_000.0, r.boughtKr, eps)
        val before = listOf(0.7522211253701876, 0.13968410661401776, 0.10809476801579466)
        val after = listOf(0.7168391345249294, 0.1393057384760113, 0.14385512699905925)
        before.zip(r.buys) { e, b -> assertEquals(e, b.weightBefore!!, eps) }
        after.zip(r.buys) { e, b -> assertEquals(e, b.weightAfter!!, eps) }
        listOf(10_580.0, -2_090.0, -8_490.0).zip(r.buys) { e, b -> assertEquals(e, b.deviationBeforeKr, eps) }
    }

    @Test
    fun `i_balans - kop enligt malvikterna`() {
        val r = allocate(listOf(Position("A", 70_000.0, 0.70), Position("B", 15_000.0, 0.15), Position("C", 15_000.0, 0.15)), 1000.0)

        assertEquals(0.0, r.fillLevelKr, eps)
        assertBuys(listOf(700.0, 150.0, 150.0), r)
        listOf(0.7, 0.15, 0.15).zip(r.buys) { e, b -> assertEquals(e, b.weightAfter!!, eps) }
    }

    @Test
    fun `kraftigt_underviktad - hela beloppet till fonden langst under`() {
        val r = allocate(listOf(Position("A", 60_000.0, 0.50), Position("B", 38_000.0, 0.30), Position("C", 2_000.0, 0.20)), 5000.0)

        assertEquals(14_000.0, r.fillLevelKr, eps)
        assertBuys(listOf(0.0, 0.0, 5000.0), r)
        assertEquals(0.06666666666666667, r.buys[2].weightAfter!!, eps)
        assertEquals(-18_000.0, r.buys[2].deviationBeforeKr, eps)
    }

    @Test
    fun `racker_inte_till_malet - tva fonder fylls ner till samma niva`() {
        val r = allocate(listOf(Position("A", 50_000.0, 0.34), Position("B", 30_000.0, 0.33), Position("C", 20_000.0, 0.33)), 12_000.0)

        assertEquals(5960.0, r.fillLevelKr, eps)
        assertEquals(listOf(0.0, 6960.0, 16_960.0), r.buys.map { it.shortfallKr }.map { Math.round(it * 1e6) / 1e6 })
        assertBuys(listOf(0.0, 1000.0, 11_000.0), r)
        listOf(0.44642857142857145, 0.2767857142857143, 0.2767857142857143).zip(r.buys) { e, b -> assertEquals(e, b.weightAfter!!, eps) }
    }

    @Test
    fun `alla_under_malet - beloppet tacker alla underskott och portfoljen hamnar pa malet`() {
        val r = allocate(listOf(Position("A", 30_000.0, 0.50), Position("B", 30_000.0, 0.30), Position("C", 10_000.0, 0.20)), 30_000.0)

        assertEquals(0.0, r.fillLevelKr, eps)
        assertBuys(listOf(20_000.0, 0.0, 10_000.0), r)
        listOf(0.5, 0.3, 0.2).zip(r.buys) { e, b -> assertEquals(e, b.weightAfter!!, eps) }
    }

    @Test
    fun `belopp_noll och belopp_negativt - inga kop`() {
        val zero = allocate(control, 0.0)
        assertEquals(0.0, zero.amountKr, eps)
        assertBuys(listOf(0.0, 0.0, 0.0), zero)
        assertEquals(listOf(null, 0L, null), zero.buys.map { it.shares })
        assertEquals(0.7522211253701876, zero.buys[0].weightAfter!!, eps)

        val negative = allocate(listOf(Position("A", 60_000.0, 0.5), Position("B", 40_000.0, 0.5)), -500.0)
        assertEquals(0.0, negative.amountKr, eps)
        assertBuys(listOf(0.0, 0.0), negative)
        assertEquals(0.0, negative.boughtKr, eps)
        assertEquals(0.4, negative.buys[1].weightAfter!!, eps)
    }

    @Test
    fun `fond_utan_innehav - vardet ar noll och den fylls forst`() {
        val r = allocate(listOf(Position("A", 80_000.0, 0.60), Position("B", 20_000.0, 0.20), Position("C", 0.0, 0.20)), 10_000.0)

        assertEquals(12_000.0, r.fillLevelKr, eps)
        assertBuys(listOf(0.0, 0.0, 10_000.0), r)
        assertEquals(0.0, r.buys[2].weightBefore!!, eps)
        assertEquals(0.09090909090909091, r.buys[2].weightAfter!!, eps)
        assertEquals(-20_000.0, r.buys[2].deviationBeforeKr, eps)
    }

    @Test
    fun `inga_innehav - S noll fordelar enligt malvikterna`() {
        val r = allocate(listOf(Position("A", 0.0, 0.70), Position("B", 0.0, 0.15), Position("C", 0.0, 0.15)), 10_000.0)

        assertBuys(listOf(7000.0, 1500.0, 1500.0), r)
        r.buys.forEach { assertNull(it.weightBefore) }
        listOf(0.7, 0.15, 0.15).zip(r.buys) { e, b -> assertEquals(e, b.weightAfter!!, eps) }
    }

    @Test
    fun `fond_utan_kurs - listar fonderna och raknar inget`() {
        val positions = listOf(
            Position("A", 152_400.0, 0.70),
            Position("B", null, 0.15),
            Position("C", 0.0, 0.15, wholeSharePrice = null, wholeSharesOnly = true)
        )

        assertEquals(MissingPrice(listOf("B", "C")), NewMoneyCalc.allocate(positions, 10_000.0))
        // Mål mot nuläge behöver bara värdet: ETF:en utan innehav går att visa, fonden utan kurs inte.
        assertEquals(MissingPrice(listOf("B")), NewMoneyCalc.targetVsCurrent(positions))
    }

    @Test
    fun `etf_jamna_andelar - jamnt antal andelar ger ingen rest`() {
        val r = allocate(listOf(Position("A", 9000.0, 0.5, wholeSharePrice = 250.0), Position("B", 11_000.0, 0.5)), 2000.0)

        assertBuys(listOf(2000.0, 0.0), r)
        assertEquals(8L, r.buys[0].shares)
        assertEquals(0.0, r.redistributedKr, eps)
        assertNull(r.redistributedToFundId)
        assertEquals(0.5, r.buys[0].weightAfter!!, eps)
    }

    @Test
    fun `bara_etf - resten blir over nar ingen fond kops i kronor`() {
        val r = allocate(listOf(Position("A", 50_000.0, 0.5, wholeSharePrice = 333.0), Position("B", 50_000.0, 0.5, wholeSharePrice = 412.5)), 5000.0)

        assertBuys(listOf(2331.0, 2475.0), r)
        assertEquals(listOf(7L, 6L), r.buys.map { it.shares })
        assertEquals(194.0, r.leftoverKr, eps)
        assertEquals(0.0, r.redistributedKr, eps)
        assertNull(r.redistributedToFundId)
        assertEquals(4806.0, r.boughtKr, eps)
        assertEquals(0.499313016430357, r.buys[0].weightAfter!!, eps)
        assertEquals(0.5006869835696429, r.buys[1].weightAfter!!, eps)
    }

    @Test
    fun `oresavrundning - oresresten pa storsta kopet och vikter som inte summerar till 1 skalas`() {
        val r = allocate(listOf(Position("A", 0.0, 1.0), Position("B", 0.0, 1.0), Position("C", 0.0, 1.0)), 100.0)

        assertBuys(listOf(33.34, 33.33, 33.33), r)
        assertEquals(100.0, r.boughtKr, eps)
        r.buys.forEach { assertEquals(0.3333333333333333, it.targetWeight, eps) }
        assertEquals(0.33340000000000003, r.buys[0].weightAfter!!, eps)
    }

    @Test
    fun `beloppet avrundas till oren och kopen summerar till det`() {
        val r = allocate(control, 1234.567)

        assertEquals(1234.57, r.amountKr, eps)
        assertEquals(r.amountKr, r.buys.sumOf { it.buyKr } + r.leftoverKr, eps)
        r.buys.forEach { assertEquals(Math.round(it.buyKr * 100) / 100.0, it.buyKr, 0.0) }
    }

    @Test
    fun `mal mot nulage utan belopp - kontrollexempel`() {
        val s = NewMoneyCalc.targetVsCurrent(control) as Status

        assertEquals(202_600.0, s.totalValueKr, eps)
        listOf(10_580.0, -2_090.0, -8_490.0).zip(s.rows) { e, r -> assertEquals(e, r.deviationKr, eps) }
        listOf(5.222112537018764, -1.031589338598224, -4.190523198420533).zip(s.rows) { e, r -> assertEquals(e, r.deviationPp!!, eps) }
        listOf(0.7522211253701876, 0.13968410661401776, 0.10809476801579466).zip(s.rows) { e, r -> assertEquals(e, r.currentWeight!!, eps) }
    }

    @Test
    fun `mal mot nulage utan innehav - ingen vikt nu`() {
        val s = NewMoneyCalc.targetVsCurrent(listOf(Position("A", 0.0, 0.7), Position("B", 0.0, 0.3))) as Status

        assertEquals(0.0, s.totalValueKr, eps)
        s.rows.forEach {
            assertNull(it.currentWeight)
            assertNull(it.deviationPp)
            assertEquals(0.0, it.deviationKr, eps)
        }
    }

    @Test
    fun `tom malportfolj och vikter som alla ar noll kraschar inte`() {
        val empty = allocate(emptyList(), 500.0)
        assertEquals(500.0, empty.leftoverKr, eps)
        assertEquals(0.0, empty.boughtKr, eps)

        val zeroWeights = allocate(listOf(Position("A", 0.0, 0.0), Position("B", 0.0, 0.0)), 100.0)
        assertBuys(listOf(50.0, 50.0), zeroWeights)
    }

    @Test
    fun `fyllnadsnivan loser ekvationen och delar lika vid lika underskott`() {
        val shortfalls = listOf(3590.0, 9990.0, 0.0, 9990.0)
        val level = NewMoneyCalc.fillLevel(shortfalls, 5000.0)

        assertEquals(7490.0, level, eps)
        assertEquals(5000.0, shortfalls.sumOf { maxOf(0.0, it - level) }, eps)
    }
}
