package se.kodhast.fonder.ui.malportfolj

import app.cash.turbine.test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.awaitItemSkipping
import se.kodhast.fonder.testing.testPreferencesRepository
import se.kodhast.fonder.testing.testTargetPortfolioSource
import se.kodhast.fonder.testing.testTargetRiskSource
import se.kodhast.fonder.worker.FakeFundPriceRefreshScheduler

/**
 * Ändra andelar (SET-12): förifyllt med innehaven första gången, Spara bara när summan är 100 %,
 * rader med 0 tas bort vid Spara, bara fonder i appen kan läggas till och hela målet kan tas bort.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AndraMalportfoljViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var preferences: PreferencesRepository

    /** Mockupens tre fonder med innehav, och en bevakad fond utan innehav. */
    private val watched = TestTargetPortfolio.outside
    private val transactions = FakeTransactionRepository(
        funds = MutableStateFlow(TestTargetPortfolio.funds + watched),
        transactions = MutableStateFlow(TestTargetPortfolio.transactions())
    )
    private val prices = FakeCachedPriceRepository(MutableStateFlow(TestTargetPortfolio.prices()))
    private val scheduler = FakeFundPriceRefreshScheduler()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        preferences = testPreferencesRepository(dispatcher, tempFolder, "andra_malportfolj")
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(metadata: FakeFundMetadataRepository = FakeFundMetadataRepository()) = AndraMalportfoljViewModel(preferences, testTargetPortfolioSource(preferences, transactions, prices), scheduler, testTargetRiskSource(preferences, transactions, metadata))

    @Test
    fun `forsta gangen forifylls raderna med innehaven utan vikter`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            val state = awaitItemSkipping { it.editor.loading || it.funds.isEmpty() }

            assertEquals(listOf("NGI", "NTE", "TMI"), state.rows.map { it.fundId })
            assertTrue(state.rows.all { it.percentText.isEmpty() })
            assertEquals(0, state.sumPercent)
            assertFalse(state.valid)
            assertFalse(state.editor.canSave)
            assertFalse(state.hasSavedTarget)
            // Den bevakade fonden utan innehav kan läggas till.
            assertEquals(listOf(watched.fundId), state.addableFunds.map { it.fundId })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `meningen om riskprofilen star under summan bara nar malet avviker och summan gar ihop (HEM-20)`() = runTest(dispatcher) {
        transactions.funds.value = TestTargetPortfolio.withIsins(transactions.funds.value)
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        preferences.setRiskProfile(TestTargetPortfolio.riskProfile)
        val vm = viewModel(TestTargetPortfolio.riskMetadata())
        vm.uiState.test {
            assertNotNull(awaitItemSkipping { it.editor.loading || it.riskDeviation == null }.riskDeviation)
            // Summan går inte ihop: summans fel står där, inte riskmeningen.
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("NGI", "60"))
            assertNull(awaitItemSkipping { it.valid }.riskDeviation)
            // 50/50 på nivå 4 och 5 (ETF:en utan nivå räknas inte): i linje, ingen mening.
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("NGI", "45"))
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("NTE", "10"))
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("TMI", "45"))
            advanceUntilIdle()
            val inLine = expectMostRecentItem()
            assertEquals(100, inLine.sumPercent)
            assertTrue(inLine.valid)
            assertNull(inLine.riskDeviation)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en summa skild fran 100 kan inte sparas`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.editor.loading || it.funds.isEmpty() }
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("NGI", "70"))
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("NTE", "15"))
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("TMI", "10"))
            val state = awaitItemSkipping { it.sumPercent != 95 }

            assertEquals(95, state.sumPercent)
            assertFalse(state.valid)
            assertFalse(state.editor.canSave)

            vm.onEvent(AndraMalportfoljEvent.Save)
            dispatcher.scheduler.advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }
        assertNull(preferences.targetPortfolio.first())
    }

    @Test
    fun `100 procent sparas och en rad med 0 eller tomt tas bort`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.editor.loading || it.funds.isEmpty() }
            vm.onEvent(AndraMalportfoljEvent.AddFund(watched.fundId))
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("NGI", "70"))
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("NTE", "30"))
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("TMI", "0"))
            val state = awaitItemSkipping { it.sumPercent != 100 || it.rows.size != 4 }
            assertTrue(state.editor.canSave)

            vm.onEvent(AndraMalportfoljEvent.Save)
            awaitItemSkipping { !it.editor.done }
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(
            TargetPortfolio(listOf(TargetWeight("NGI", 0.70), TargetWeight("NTE", 0.30))),
            preferences.targetPortfolio.first()
        )
    }

    @Test
    fun `ett sparat mal laddas med procenten och kan tas bort`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        val vm = viewModel()
        vm.uiState.test {
            val state = awaitItemSkipping { it.editor.loading || it.funds.isEmpty() || !it.hasSavedTarget }
            assertEquals(listOf("70", "15", "15"), state.rows.map { it.percentText })
            assertTrue(state.valid)
            // Oförändrat: Spara är släckt tills något ändrats (UI-15).
            assertFalse(state.editor.canSave)

            assertEquals(0, scheduler.switchPlanScans)
            vm.onEvent(AndraMalportfoljEvent.Delete)
            awaitItemSkipping { !it.editor.done }
            cancelAndIgnoreRemainingEvents()
        }
        assertNull(preferences.targetPortfolio.first())
        // Planen från före målet är inaktuell – en ny begärs, så förslagen kommer tillbaka med omräkningen.
        assertEquals(1, scheduler.switchPlanScans)
        assertEquals(0, scheduler.forcedSwitchPlanScans)
    }

    @Test
    fun `ett sparat mal med en tredjedel var laddas som 100 procent och kan sparas om`() = runTest(dispatcher) {
        // Ett mål ur en säkerhetskopia behöver inte vara hela procent: 33 + 33 + 33 = 99 hade spärrat Spara.
        val third = 1.0 / 3.0
        preferences.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("NGI", third), TargetWeight("NTE", third), TargetWeight("TMI", third))))
        val vm = viewModel()
        vm.uiState.test {
            val state = awaitItemSkipping { it.editor.loading || it.funds.isEmpty() || !it.hasSavedTarget }
            assertEquals(listOf("34", "33", "33"), state.rows.map { it.percentText })
            assertEquals(100, state.sumPercent)
            assertTrue(state.valid)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `procentfaltet tar bara siffror och en fond laggs inte till tva ganger`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.editor.loading || it.funds.isEmpty() }
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("NGI", "7,5 %"))
            vm.onEvent(AndraMalportfoljEvent.AddFund("NGI"))
            val state = awaitItemSkipping { it.rows.first().percentText.isEmpty() }

            assertEquals("75", state.rows.first().percentText)
            assertEquals(3, state.rows.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en fond som tagits bort ur appen star kvar tills den satts till 0`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("NGI", 0.85), TargetWeight("BORTA", 0.15))))
        val vm = viewModel()
        vm.uiState.test {
            val state = awaitItemSkipping { it.editor.loading || it.funds.isEmpty() || !it.hasSavedTarget }
            assertEquals(listOf("NGI", "BORTA"), state.rows.map { it.fundId })
            assertNull(state.fund("BORTA"))

            vm.onEvent(AndraMalportfoljEvent.PercentChanged("BORTA", "0"))
            vm.onEvent(AndraMalportfoljEvent.PercentChanged("NGI", "100"))
            awaitItemSkipping { !it.editor.canSave }
            vm.onEvent(AndraMalportfoljEvent.Save)
            awaitItemSkipping { !it.editor.done }
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(TargetPortfolio(listOf(TargetWeight("NGI", 1.0))), preferences.targetPortfolio.first())
    }
}
