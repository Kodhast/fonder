package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * [ReferenceComparisonCalc] – portföljen mot en referens under vald period (Jämförelse, issue #359).
 *
 * Indata är fixturen `tools/fondmatte/jamforelse.json`; de förväntade värdena kommer ur
 * `python tools/fondmatte/fondmatte.py golden tools/fondmatte/jamforelse.json` (skill fondmatematik).
 */
class ReferenceComparisonCalcTest {

    private fun day(iso: String) = LocalDate.parse(iso).toEpochDay()

    private val fondA = Fund(fundId = "A", name = "Fond A")

    private fun tx(type: TransactionType, iso: String, shares: Double, price: Double, fee: Double = 0.0) = Transaction(fundId = "A", type = type, epochDay = day(iso), shares = shares, pricePerShare = price, fee = fee)

    private fun priser(fundId: String, vararg points: Pair<String, Double>) = points.map { (iso, nav) -> FundPrice(fundId = fundId, epochDay = day(iso), nav = nav) }

    private val transaktioner = listOf(
        tx(TransactionType.KOP, "2026-01-02", 100.0, 100.0),
        // En insättning och ett uttag mitt i perioden – kronorna väger in när pengarna kom, procenten inte.
        tx(TransactionType.KOP, "2026-04-01", 50.0, 104.0, fee = 9.0),
        tx(TransactionType.SALJ, "2026-05-04", 40.0, 112.0, fee = 9.0)
    )

    private val historik = mapOf(
        "A" to priser(
            "A",
            "2026-01-02" to 100.0,
            "2026-02-02" to 97.0,
            "2026-03-03" to 101.0,
            "2026-04-01" to 104.0,
            "2026-05-04" to 112.0,
            "2026-06-01" to 108.0
        )
    )

    private val r = priser("R", "2025-12-01" to 50.0, "2026-03-03" to 52.0, "2026-04-01" to 51.0, "2026-05-04" to 54.0, "2026-06-01" to 55.5)

    /** B startar först 2026-04-01 – efter periodens första dag. */
    private val b = priser("B", "2026-04-01" to 10.0, "2026-06-01" to 10.1)

    private val series = PortfolioReturnSeriesCalc.compute(listOf(fondA), transaktioner, historik)

    private fun compare(period: ChartPeriodFilter.Period, components: List<PortfolioReturnSeriesCalc.BenchmarkComponent>): ReferenceComparisonCalc.Outcome {
        val window = ReferenceComparisonCalc.window(series, period)
        assertNotNull(window)
        return ReferenceComparisonCalc.compare(listOf(fondA), transaktioner, historik, window!!, components)
    }

    @Test
    fun `fonstret ar perioden bakat fran sista kursen nollstallt mot forsta dagen`() {
        val window = ReferenceComparisonCalc.window(series, ChartPeriodFilter.Period.TRE_MANADER)!!

        assertEquals(day("2026-03-03"), window.startEpochDay)
        assertEquals(day("2026-06-01"), window.endEpochDay)
        assertEquals(0.0, window.points.first().second, 1e-9)
        // golden mot_r.portfolio_return
        assertEquals(0.06930693069306915, window.portfolioReturn, 1e-9)
    }

    @Test
    fun `skuggan startar med portfoljens varde och speglar flodena under perioden`() {
        val outcome = compare(ChartPeriodFilter.Period.TRE_MANADER, listOf(PortfolioReturnSeriesCalc.BenchmarkComponent(1.0, r)))
            as ReferenceComparisonCalc.Outcome.Available

        // golden mot_r
        assertEquals(0.06730769230769229, outcome.referenceReturn, 1e-9)
        assertEquals(0.001999238385376856, outcome.differenceFraction, 1e-9)
        assertEquals(45.81322272498801, outcome.differenceKr, 1e-9)
        assertEquals(0.0, outcome.points.first().second, 1e-9)
        assertEquals(outcome.referenceReturn, outcome.points.last().second, 1e-12)
        assertFalse(outcome.partial)
    }

    @Test
    fun `allt jamfor fran forsta kopet`() {
        val outcome = compare(ChartPeriodFilter.Period.ALLT, listOf(PortfolioReturnSeriesCalc.BenchmarkComponent(1.0, r)))
            as ReferenceComparisonCalc.Outcome.Available

        // golden allt_mot_r
        assertEquals(0.1100000000000001, outcome.referenceReturn, 1e-9)
        assertEquals(-0.03000000000000025, outcome.differenceFraction, 1e-9)
        assertEquals(-274.3790849673187, outcome.differenceKr, 1e-9)
    }

    @Test
    fun `allt ger samma referenskurva som den gamla skuggportfoljen`() {
        // Med startvärdet = första köpet och samma dag är skuggan densamma som PortfolioReturnSeriesCalc.benchmark (HEM-10).
        val components = listOf(PortfolioReturnSeriesCalc.BenchmarkComponent(1.0, r))
        val outcome = compare(ChartPeriodFilter.Period.ALLT, components) as ReferenceComparisonCalc.Outcome.Available
        val old = PortfolioReturnSeriesCalc.benchmark(transaktioner, components)!!

        assertEquals(old.points.last().second, outcome.referenceReturn, 1e-9)
    }

    @Test
    fun `en referens utan kurs periodens forsta dag saknar historik`() {
        // golden mot_b_saknar_start: available = false
        val outcome = compare(
            ChartPeriodFilter.Period.TRE_MANADER,
            listOf(PortfolioReturnSeriesCalc.BenchmarkComponent(0.7, r), PortfolioReturnSeriesCalc.BenchmarkComponent(0.3, b))
        )

        assertEquals(ReferenceComparisonCalc.Outcome.MissingHistory, outcome)
    }

    @Test
    fun `en referens som startar under perioden ger historik fran sin start nar perioden borjar dar`() {
        // Samma B, men perioden en månad (från 2026-05-02 → första punkten 2026-05-04): B har kurs på eller före.
        val outcome = compare(ChartPeriodFilter.Period.EN_MANAD, listOf(PortfolioReturnSeriesCalc.BenchmarkComponent(1.0, b)))

        assertTrue(outcome is ReferenceComparisonCalc.Outcome.Available)
    }

    @Test
    fun `ett byte efter att portfoljen slagit referensen nollstaller inte skillnaden`() {
        // Handräknat, samma fall som ReferenceComparisonTest i test_fondmatte.py: 100 A à 100; A → 130, R → 110.
        // Bytet säljer 13 000 kr A och köper 13 000 kr B samma dag. Skuggan har bara 11 000 kr men säljer och
        // köper lika många R-andelar, så den behåller 100 andelar à 110 = 11 000 kr; portföljen är 13 000 kr.
        val fondB = Fund(fundId = "B", name = "Fond B")
        val txs = listOf(
            tx(TransactionType.KOP, "2026-01-02", 100.0, 100.0),
            tx(TransactionType.SALJ, "2026-02-02", 100.0, 130.0),
            Transaction(fundId = "B", type = TransactionType.KOP, epochDay = day("2026-02-02"), shares = 100.0, pricePerShare = 130.0)
        )
        val hist = mapOf(
            "A" to priser("A", "2026-01-02" to 100.0, "2026-02-02" to 130.0, "2026-03-02" to 130.0),
            "B" to priser("B", "2026-02-02" to 130.0, "2026-03-02" to 130.0)
        )
        val ref = priser("R", "2026-01-02" to 100.0, "2026-02-02" to 110.0, "2026-03-02" to 110.0)
        val all = PortfolioReturnSeriesCalc.compute(listOf(fondA, fondB), txs, hist)
        val window = ReferenceComparisonCalc.window(all, ChartPeriodFilter.Period.ALLT)!!

        val outcome = ReferenceComparisonCalc.compare(listOf(fondA, fondB), txs, hist, window, listOf(PortfolioReturnSeriesCalc.BenchmarkComponent(1.0, ref)))
            as ReferenceComparisonCalc.Outcome.Available

        assertEquals(2_000.0, outcome.differenceKr, 1e-6)
    }

    @Test
    fun `under tva punkter finns inget fonster`() {
        val one = PortfolioReturnSeriesCalc.compute(listOf(fondA), transaktioner.take(1), mapOf("A" to historik.getValue("A").take(1)))

        assertNull(ReferenceComparisonCalc.window(one, ChartPeriodFilter.Period.ALLT))
    }
}
