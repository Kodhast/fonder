package se.kodhast.fonder.ui.malportfolj

import app.cash.turbine.test
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.SwitchWatchRepository
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.MoveProgressCalc
import se.kodhast.fonder.domain.usecase.NewMoneyCalc
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.awaitItemSkipping
import se.kodhast.fonder.testing.testPendingProceedsSource
import se.kodhast.fonder.testing.testPreferencesRepository
import se.kodhast.fonder.testing.testTargetPortfolioSource
import se.kodhast.fonder.testing.testTargetRiskSource
import se.kodhast.ui.common.DetailUiState

/**
 * Målportfölj (SET-12, HEM-18, HEM-19): mål mot nuläge, tomt läge, borttagen fond, saknad kurs och kortet
 * Flytten – visas med något kvar att sälja eller på väg, försvinner när flytten är klar.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MalportfoljViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var preferences: PreferencesRepository
    private val transactions = FakeTransactionRepository(
        funds = MutableStateFlow(TestTargetPortfolio.funds + TestTargetPortfolio.outside),
        transactions = MutableStateFlow(TestTargetPortfolio.transactions(withOutside = true))
    )
    private val prices = FakeCachedPriceRepository(MutableStateFlow(TestTargetPortfolio.prices()))
    private val switchWatches = FakeSwitchWatchRepository()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        preferences = testPreferencesRepository(dispatcher, tempFolder, "malportfolj")
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private val errors = mutableListOf<Throwable>()

    private fun viewModel(
        metadata: FakeFundMetadataRepository = FakeFundMetadataRepository(),
        watchRepository: SwitchWatchRepository = switchWatches
    ) = MalportfoljViewModel(
        testTargetPortfolioSource(
            preferences,
            transactions,
            prices,
            testPendingProceedsSource(preferences, watchRepository, metadata, today = { LocalDate.ofEpochDay(TODAY) }, onError = { errors += it }),
            today = { LocalDate.ofEpochDay(TODAY) }
        ),
        testTargetRiskSource(preferences, transactions, metadata),
        preferences
    )

    private fun MalportfoljUiState.content(): TargetPortfolioView? = (view as? DetailUiState.Content)?.value

    @Test
    fun `malet granskas mot riskprofilen och en fond utan niva redovisas som okand (HEM-20)`() = runTest(dispatcher) {
        transactions.funds.value = TestTargetPortfolio.withIsins(TestTargetPortfolio.funds + TestTargetPortfolio.outside)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        preferences.setRiskProfile(TestTargetPortfolio.riskProfile)

        viewModel(TestTargetPortfolio.riskMetadata()).uiState.test {
            val review = awaitItemSkipping { it.content()?.targetRisk == null }.content()!!.targetRisk!!
            // ETF:en (15 %) saknar nivå; av de kända 85 %: nivå 4 = 70/85, nivå 5 = 15/85.
            assertEquals(0.15, review.result.unknownWeight, 1e-9)
            assertEquals(listOf(4, 5), review.result.effect.levels.map { it.level })
            assertEquals(70.0 / 85.0, review.result.effect.levels.first().actualFraction, 1e-9)
            assertTrue(review.result.deviates)
            assertEquals(TestTargetPortfolio.riskProfile, review.riskProfile)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `utan riskprofil uteblir granskningen`() = runTest(dispatcher) {
        transactions.funds.value = TestTargetPortfolio.withIsins(TestTargetPortfolio.funds + TestTargetPortfolio.outside)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)

        viewModel(TestTargetPortfolio.riskMetadata()).uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!
            assertNull(view.targetRisk)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett lasfel i granskningen visar malportfoljen utan kortet, aldrig som lasfel`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        preferences.setRiskProfile(TestTargetPortfolio.riskProfile)
        val failing = object : FakeFundMetadataRepository() {
            override suspend fun cachedMetadataFor(isins: List<String>): Map<String, FundMetadata> = throw IOException("cachen")
        }

        viewModel(failing).uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!
            assertNull(view.targetRisk)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `utan mal visas tomt lage`() = runTest(dispatcher) {
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content() == null }.content()!!
            assertFalse(view.hasTarget)
            assertNull(view.move)
            assertFalse(view.showMove)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `mal mot nulage per fond och innehav utanfor malet`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!
            val rows = (view.status as NewMoneyCalc.Status).rows

            assertEquals(listOf(0.752, 0.140, 0.108), rows.map { Math.round(it.currentWeight!! * 1000) / 1000.0 })
            assertEquals(listOf(10_580L, -2_090L, -8_490L), rows.map { Math.round(it.deviationKr) })
            assertEquals(listOf("Svensk Räntefond"), view.snapshot.outside.map { it.fund.name })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en fond som inte langre finns raknas inte`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("NGI", 0.7), TargetWeight("BORTA", 0.3))))
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!

            assertEquals(listOf("BORTA"), view.snapshot.removedFundIds)
            assertEquals(listOf("NGI"), (view.status as NewMoneyCalc.Status).rows.map { it.fundId })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `saknad kurs sags ut i stallet for att raknas som noll`() = runTest(dispatcher) {
        prices.latestPrices.value = TestTargetPortfolio.prices(without = setOf("NGI"))
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!

            assertEquals(NewMoneyCalc.MissingPrice(listOf("NGI")), view.status)
            assertTrue(view.hasTarget)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `med innehav utanfor malet visas Flytten med andelen flyttat`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!
            val move = view.move!!

            assertTrue(view.showMove)
            assertEquals(202_600L, Math.round(move.movedKr))
            assertEquals(5_000.0, move.leftKr, 1e-6)
            // 202 600 / 207 600 = 97,6 % – avrundat nedåt.
            assertEquals(97, move.movedPercent)
            assertEquals(listOf("Svensk Räntefond"), move.left.map { it.fund.name })
            assertTrue(move.onTheWay.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en fond utanfor bandet marks bara medan saljradet vantar, inte nar det ar overhoppat (ANA-17)`() = runTest(dispatcher) {
        transactions.transactions.value = TestTargetPortfolio.transactions(withOutside = false)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        preferences.setAccountType(AccountType.ISK_KF)
        viewModel().uiState.test {
            val waiting = awaitItemSkipping { it.content()?.rebalance == null }.content()!!
            assertTrue(waiting.isOutOfBand(waiting.rebalance!!.outOfBand.first().fundId))

            preferences.setRebalanceDismissedAtEpochDay(TODAY)
            val skipped = awaitItemSkipping { it.content()?.rebalance != null }.content()!!
            assertFalse(skipped.isOutOfBand(waiting.rebalance!!.outOfBand.first().fundId))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett behallet innehav utanfor malet spärrar inte saljradet och Salj anda tar med det igen (issue 356)`() = runTest(dispatcher) {
        transactions.transactions.value = TestTargetPortfolio.transactions(withOutside = true)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        preferences.setAccountType(AccountType.ISK_KF)
        val vm = viewModel()
        vm.uiState.test {
            val moving = awaitItemSkipping { it.content()?.move == null }.content()!!
            assertTrue(moving.showMove)
            assertNull(moving.rebalance)

            vm.onEvent(MalportfoljEvent.KeepOutsideTarget(TestTargetPortfolio.outside.fundId, kept = true))
            val kept = awaitItemSkipping { it.content()?.rebalance == null }.content()!!
            assertFalse(kept.showMove)
            assertEquals(listOf("Svensk Räntefond"), kept.move!!.kept.map { it.fund.name })

            vm.onEvent(MalportfoljEvent.KeepOutsideTarget(TestTargetPortfolio.outside.fundId, kept = false))
            val back = awaitItemSkipping { it.content()?.rebalance != null }.content()!!
            assertTrue(back.showMove)
            assertTrue(back.move!!.kept.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `allt i malet och inget pa vag - Flytten visas inte`() = runTest(dispatcher) {
        transactions.transactions.value = TestTargetPortfolio.transactions(withOutside = false)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!

            assertEquals(100, view.move!!.movedPercent)
            assertFalse(view.showMove)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `salt utan kop star som pa vag tills bevakningen stangs`() = runTest(dispatcher) {
        transactions.transactions.value = TestTargetPortfolio.transactions(withOutside = true) + sellOutside
        switchWatches.watches.value = listOf(openWatch)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content()?.move?.onTheWay.isNullOrEmpty() }.content()!!

            assertTrue(view.showMove)
            assertTrue(view.move!!.left.isEmpty())
            assertEquals(listOf(MoveProgressCalc.OnTheWay("Svensk Räntefond", 5_000.0, SOLD_AT)), view.move!!.onTheWay)

            switchWatches.watches.value = listOf(openWatch.copy(closedAtEpochDay = TODAY, closeReason = SwitchWatchCloseReason.KOPT))
            val closed = awaitItemSkipping { it.content()?.showMove != false }.content()!!
            assertTrue(closed.move!!.onTheWay.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett kop i malet forbrukar likviden och andelen stiger utan mellanlage med dubbelrakning`() = runTest(dispatcher) {
        transactions.transactions.value = TestTargetPortfolio.transactions(withOutside = true) + sellOutside
        switchWatches.watches.value = listOf(openWatch)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        viewModel().uiState.test {
            val sold = awaitItemSkipping { it.content()?.move?.onTheWay.isNullOrEmpty() }.content()!!.move!!
            // 202 600 / (202 600 + 5 000 på väg) = 97,6 % → 97: säljet höjde inte andelen.
            assertEquals(97, sold.movedPercent)

            // Köpet i målfonden är varken bevakningens kandidat eller på dess nivå – det förbrukar ändå likviden.
            transactions.transactions.value = transactions.transactions.value + buyTarget
            val after = mutableListOf<TargetPortfolioView>()
            do {
                val view = awaitItem().content()!!
                after += view
            } while (view.move!!.onTheWay.isNotEmpty())

            assertTrue(after.none { it.move!!.onTheWay.isNotEmpty() && it.move!!.movedKr > sold.movedKr + 1.0 })
            assertEquals(100, after.last().move!!.movedPercent)
            assertFalse(after.last().showMove)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett fel i likviden pa vag ger ingen likvid i stallet for fellage`() = runTest(dispatcher) {
        // Med ISIN slås metadatan upp – och den uppslagningen fallerar.
        transactions.funds.value = transactions.funds.value.map { it.copy(isin = "SE${it.fundId}") }
        transactions.transactions.value = TestTargetPortfolio.transactions(withOutside = true) + sellOutside
        switchWatches.watches.value = listOf(openWatch)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        val failing = object : FakeFundMetadataRepository() {
            override suspend fun cachedMetadataFor(isins: List<String>): Map<String, FundMetadata> = throw IOException("cachen")
        }
        viewModel(failing).uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!

            assertTrue(view.move!!.onTheWay.isEmpty())
            assertTrue(errors.isNotEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett tillfalligt lasfel i bevakningarna doljer inte pa vag resten av skarmens liv`() = runTest(dispatcher) {
        transactions.transactions.value = TestTargetPortfolio.transactions(withOutside = true) + sellOutside
        switchWatches.watches.value = listOf(openWatch)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        var failures = 1
        val flaky = object : SwitchWatchRepository by switchWatches {
            override suspend fun getAll(): List<SwitchWatch> {
                if (failures-- > 0) throw IOException("databasen")
                return switchWatches.getAll()
            }
        }
        viewModel(watchRepository = flaky).uiState.test {
            // Efter felet: ingen likvid på väg, men skärmen visas; efter nästa försök är den tillbaka.
            val recovered = awaitItemSkipping { it.content()?.move?.onTheWay.isNullOrEmpty() }.content()!!

            assertEquals(listOf(5_000.0), recovered.move!!.onTheWay.map { it.amountKr })
            assertEquals(1, errors.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private companion object {
        const val TODAY = 20_600L
        const val SOLD_AT = TODAY - 2

        /** Hela innehavet utanför målet sålt – likviden 5 000 kr. */
        val sellOutside = Transaction(id = 99, fundId = "SRF", type = TransactionType.SALJ, epochDay = SOLD_AT, shares = 1.0, pricePerShare = 5_000.0)

        /** 5 000 kr i Nordisk Global Index efter säljet – i målet, men utan ISIN och därför aldrig BYT-3:s köp. */
        val buyTarget = Transaction(id = 100, fundId = "NGI", type = TransactionType.KOP, epochDay = SOLD_AT + 1, shares = 5_000.0 / 152_400.0, pricePerShare = 152_400.0)

        val openWatch = SwitchWatch(
            id = 1,
            sellIsin = "SESRF",
            sellFundName = "Svensk Räntefond",
            soldAtEpochDay = SOLD_AT,
            proceedsKr = 5_000.0,
            targetLevel = 4,
            sellTransactionId = 99
        )
    }
}
