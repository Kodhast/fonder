package se.kodhast.fonder.domain.usecase

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.testPreferencesRepository
import se.kodhast.fonder.testing.testTargetPortfolioSource

/**
 * Målportföljen mot portföljen (SET-12, HEM-18, ANA-16): positionerna byggs på ett ställe, en borttagen
 * fond och innehav utanför målet räknas inte, en saknad kurs räknas aldrig som noll, och Besluts råd
 * (NAV-9) pekar ut fonden längst under målet. Mockupens påhittade portfölj ([TestTargetPortfolio]).
 */
class TargetPortfolioSourceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val transactions = FakeTransactionRepository(
        funds = MutableStateFlow(TestTargetPortfolio.funds + TestTargetPortfolio.outside),
        transactions = MutableStateFlow(TestTargetPortfolio.transactions(withOutside = true))
    )
    private val prices = FakeCachedPriceRepository().apply { latestPrices.value = TestTargetPortfolio.prices() }

    private fun snapshot(target: TargetPortfolio? = TestTargetPortfolio.target) = TargetPortfolioSnapshot.of(
        target,
        transactions.funds.value,
        transactions.transactions.value,
        prices.latestPrices.value
    )

    @Test
    fun `positionerna har innehavets varde och ETF-kursen`() {
        val positions = snapshot().positions.associateBy { it.fundId }

        assertEquals(152_400.0, positions.getValue("NGI").value!!, 0.01)
        assertEquals(28_300.0, positions.getValue("NTE").value!!, 0.01)
        assertEquals(TestTargetPortfolio.ETF_PRICE, positions.getValue("NTE").wholeSharePrice!!, 0.0)
        assertTrue(positions.getValue("NTE").wholeSharesOnly)
        assertFalse(positions.getValue("NGI").wholeSharesOnly)
        assertNull(positions.getValue("NGI").wholeSharePrice)
    }

    @Test
    fun `innehav utanfor malet raknas inte men visas`() {
        val snapshot = snapshot()

        assertEquals(listOf("SRF"), snapshot.outside.map { it.fund.fundId })
        assertEquals(listOf("NGI", "NTE", "TMI"), snapshot.positions.map { it.fundId })
        val status = snapshot.status() as NewMoneyCalc.Status
        assertEquals(202_600.0, status.totalValueKr, 0.01)
    }

    @Test
    fun `mockupens fordelning av 10 000 kr`() {
        val allocation = snapshot().allocate(10_000.0) as NewMoneyCalc.Allocation
        val buys = allocation.buys.associateBy { it.fundId }

        assertEquals(0.0, buys.getValue("NGI").buyKr, 0.0)
        assertEquals(2L, buys.getValue("NTE").shares)
        assertEquals(1_316.40, buys.getValue("NTE").buyKr, 0.001)
        assertEquals(8_683.60, buys.getValue("TMI").buyKr, 0.001)
        assertEquals(483.60, allocation.redistributedKr, 0.001)
        assertEquals("TMI", allocation.redistributedToFundId)
        assertEquals(listOf("TMI", "NTE", "NGI"), allocation.buysLargestFirst.map { it.fundId })
        assertEquals("TMI", allocation.furthestBelowFundId)
    }

    @Test
    fun `en fond som tagits bort ur appen raknas inte`() {
        // Målet sparades med fonden BORTA, som sedan raderats ur appen; vikten för resten skalas till 100 %.
        val snapshot = snapshot(TargetPortfolio(listOf(TargetWeight("NGI", 0.7), TargetWeight("BORTA", 0.3))))

        assertEquals(listOf("BORTA"), snapshot.removedFundIds)
        assertEquals(listOf("NGI"), snapshot.positions.map { it.fundId })
        val status = snapshot.status() as NewMoneyCalc.Status
        assertEquals(1.0, status.rows.single().targetWeight, 1e-9)
    }

    @Test
    fun `saknad kurs for ett innehav raknas aldrig som noll`() {
        prices.latestPrices.value = TestTargetPortfolio.prices(without = setOf("TMI"))

        val snapshot = snapshot()

        assertEquals(NewMoneyCalc.MissingPrice(listOf("TMI")), snapshot.status())
        assertEquals(NewMoneyCalc.MissingPrice(listOf("TMI")), snapshot.allocate(10_000.0))
        assertEquals(listOf("Tillväxtmarknader Index"), snapshot.advice()!!.missingPriceFundNames)
        assertFalse(snapshot.advice()!!.onTarget)
    }

    @Test
    fun `en ETF utan innehav och utan kurs saknar kurs i kalkylatorn`() {
        transactions.transactions.value = TestTargetPortfolio.transactions().filterNot { it.fundId == "NTE" }
        prices.latestPrices.value = TestTargetPortfolio.prices(without = setOf("NTE"))

        val snapshot = snapshot()

        assertEquals(0.0, snapshot.positions.first { it.fundId == "NTE" }.value!!, 0.0)
        assertEquals(NewMoneyCalc.MissingPrice(listOf("NTE")), snapshot.allocate(10_000.0))
    }

    @Test
    fun `radet pekar ut fonden langst under malet`() {
        val advice = snapshot().advice()!!

        assertEquals("Tillväxtmarknader Index", advice.nextFundName)
        assertEquals(8_490.0, advice.nextUnderKr!!, 0.0)
        assertEquals(listOf(10_580.0, -2_090.0, -8_490.0), advice.deviations.map { Math.round(it.deviationKr).toDouble() })
        assertEquals(listOf(TargetSide.OVER, TargetSide.UNDER, TargetSide.UNDER), advice.deviations.map { it.side })
    }

    @Test
    fun `ligger ingen under malet ligger portfoljen pa malet`() {
        val balanced = TargetPortfolio(listOf(TargetWeight("NGI", 0.7522), TargetWeight("NTE", 0.1397), TargetWeight("TMI", 0.1081)))
        // Vikter som exakt motsvarar värdena: varje avvikelse under en krona.
        val exact = TargetPortfolio(
            listOf(
                TargetWeight("NGI", 152_400.0 / 202_600.0),
                TargetWeight("NTE", 28_300.0 / 202_600.0),
                TargetWeight("TMI", 21_900.0 / 202_600.0)
            )
        )

        assertTrue(snapshot(exact).advice()!!.onTarget)
        assertFalse(snapshot(balanced).advice()!!.onTarget)
    }

    @Test
    fun `finns ingen av malets fonder kvar ar radet att andra malet - inte pa malet`() {
        // Båda fonderna i målet har raderats ur appen; innehavet SRF ligger utanför målet.
        val snapshot = snapshot(TargetPortfolio(listOf(TargetWeight("BORTA1", 0.6), TargetWeight("BORTA2", 0.4))))

        assertTrue(snapshot.noFundsLeft)
        assertEquals(listOf("BORTA1", "BORTA2"), snapshot.removedFundIds)
        val advice = snapshot.advice()!!
        assertTrue(advice.noFundsLeft)
        assertFalse(advice.onTarget)
        assertNull(advice.nextFundName)
        assertTrue(advice.deviations.isEmpty())
        // Med en fond kvar är det inte läget.
        assertFalse(snapshot(TargetPortfolio(listOf(TargetWeight("NGI", 0.6), TargetWeight("BORTA2", 0.4)))).noFundsLeft)
        assertFalse(snapshot(null).noFundsLeft)
    }

    @Test
    fun `utan innehav fordelas nasta insattning enligt malet - ingen fond langst under och ingen pa malet`() {
        transactions.transactions.value = emptyList()

        val advice = snapshot().advice()!!

        assertTrue(advice.nothingInvested)
        assertNull(advice.nextFundName)
        assertNull(advice.nextUnderKr)
        assertFalse(advice.onTarget)
        assertEquals(listOf(0.70, 0.15, 0.15), advice.deviations.map { it.targetWeight })
    }

    @Test
    fun `saljradet staller tillbaka mockupens portfolj och namner fonden langst utanfor bandet forst (ANA-17)`() {
        // S = 202 600: Nordisk Global Index 75,2 % (band 65–75 %), Tillväxtmarknader Index 10,8 % (band 11,25–18,75 %).
        val rebalance = snapshot().advice(RebalanceGate(allowed = true))!!.rebalance!!

        assertEquals(listOf("TMI", "NGI"), rebalance.outOfBand.map { it.fundId })
        assertEquals(0.1125, rebalance.outOfBand.first().bandLow, 1e-12)
        assertEquals(
            listOf(
                RebalanceLeg("NGI", "Nordisk Global Index", sell = true, amountKr = 10_464.60, shares = null),
                RebalanceLeg("TMI", "Tillväxtmarknader Index", sell = false, amountKr = 8_490.0, shares = null),
                RebalanceLeg("NTE", "Nordisk Teknik 100 UCITS ETF", sell = false, amountKr = 1_974.60, shares = 3)
            ),
            rebalance.legs
        )
        // ETF-resten 115,40 kr: efter köpen ligger båda kronfonderna på målet, och vid lika vinner den första – den sålda.
        // Säljet minskar då i stället för att köpet växer, så ingen mening om resten behövs.
        assertEquals(0.0, rebalance.redistributedKr, 1e-9)
        assertNull(rebalance.redistributedToFundName)
        assertEquals(1, rebalance.etfCount)
        // Spärren stängd: inget säljråd, nästa insättning som förut.
        assertNull(snapshot().advice(RebalanceGate.OFF)!!.rebalance)
    }

    @Test
    fun `saljradets sparrar - kontotyp, pagaende flytt, saknad kurs och overhoppat (ANA-17)`() = runTest(dispatcher) {
        val day = 20_700L
        var today = day
        val preferences = testPreferencesRepository(dispatcher, tempFolder, "target_rebalance")
        val inTarget = FakeTransactionRepository(MutableStateFlow(TestTargetPortfolio.funds), MutableStateFlow(TestTargetPortfolio.transactions()))
        val source = testTargetPortfolioSource(preferences, inTarget, prices, today = { java.time.LocalDate.ofEpochDay(today) })
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        suspend fun advice() = source.observeAdviceReading().first { it.snapshot.target != null }.advice!!

        // Ingen kontotyp vald: aldrig ett säljråd (SET-4).
        assertNull(advice().rebalance)
        preferences.setAccountType(se.kodhast.fonder.domain.model.AccountType.DEPA_AF)
        assertNull(advice().rebalance)
        preferences.setAccountType(se.kodhast.fonder.domain.model.AccountType.ISK_KF)
        assertTrue(advice().rebalanceWaiting)

        // Överhoppat i dag: gäller dag 29, inte dag 30.
        preferences.setRebalanceDismissedAtEpochDay(day)
        today = day + 29
        assertEquals(day, advice().rebalance!!.dismissedAtEpochDay)
        today = day + 30
        assertTrue(advice().rebalanceWaiting)

        // Kurs saknas: inget säljråd.
        prices.latestPrices.value = TestTargetPortfolio.prices(without = setOf("TMI"))
        assertNull(advice().rebalance)
        prices.latestPrices.value = TestTargetPortfolio.prices()

        // Flytten pågår (ett innehav utanför målet är kvar att sälja, HEM-19): inget säljråd.
        inTarget.funds.value = TestTargetPortfolio.funds + TestTargetPortfolio.outside
        inTarget.transactions.value = TestTargetPortfolio.transactions(withOutside = true)
        val reading = source.observeAdviceReading().first { it.move?.inProgress == true }
        assertNull(reading.advice!!.rebalance)
    }

    @Test
    fun `utan mal finns inget rad`() {
        assertNull(snapshot(null).advice())
        assertTrue(snapshot(null).positions.isEmpty())
    }

    @Test
    fun `kallan laser malet fonderna och cachade kurser`() = runTest(dispatcher) {
        val preferences = testPreferencesRepository(dispatcher, tempFolder, "target_source")
        val source = testTargetPortfolioSource(preferences, transactions, prices)

        // Utan mål och med bytesförslagen av (förvalet, SET-14): rådet är att sätta en målportfölj (issue #352).
        assertEquals(TargetAdvice(noTarget = true), source.observeAdvice().first())
        // Med bytesförslagen på är planen rådet, som före #352.
        preferences.setSwitchPlanEnabled(true)
        assertNull(source.observeAdvice().first { it == null })
        preferences.setTargetPortfolio(TestTargetPortfolio.target)

        val snapshot = source.observe().first { it.target != null }
        assertEquals(TestTargetPortfolio.target, snapshot.target)
        assertEquals("Tillväxtmarknader Index", source.observeAdvice().first { it != null }!!.nextFundName)

        preferences.clearTargetPortfolio()
        assertNull(source.observeAdvice().first { it == null })
        preferences.setSwitchPlanEnabled(false)
        assertTrue(source.observeAdvice().first { it != null }!!.noTarget)
    }

    @Test
    fun `utan innehav ges inget rad att satta en malportfolj`() = runTest(dispatcher) {
        // Issue #352: Ändra andelar börjar som innehaven – utan innehav finns inget att fördela, Beslut visar sitt tomma läge.
        val preferences = testPreferencesRepository(dispatcher, tempFolder, "target_source_empty")
        val empty = FakeTransactionRepository(MutableStateFlow(TestTargetPortfolio.funds), MutableStateFlow(emptyList()))
        val source = testTargetPortfolioSource(preferences, empty, prices)

        assertNull(source.observeAdvice().first())
        empty.transactions.value = TestTargetPortfolio.transactions()
        assertTrue(source.observeAdvice().first { it != null }!!.noTarget)
    }
}
