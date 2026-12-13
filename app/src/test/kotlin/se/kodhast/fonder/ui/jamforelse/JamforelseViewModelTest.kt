package se.kodhast.fonder.ui.jamforelse

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
import se.kodhast.fonder.data.datastore.BenchmarkComponentRef
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSuggestionRecordRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.usecase.ChartPeriodFilter
import se.kodhast.fonder.domain.usecase.FacitSummary
import se.kodhast.fonder.domain.usecase.IndexBenchmarkSelector
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.testing.FailingUntilRetry
import se.kodhast.fonder.testing.awaitItemSkipping
import se.kodhast.fonder.testing.awaitRecoveryAfterRetry
import se.kodhast.fonder.testing.holdOnly
import se.kodhast.fonder.testing.price
import se.kodhast.fonder.testing.quoteOnly
import se.kodhast.fonder.testing.testFundMetadata
import se.kodhast.fonder.testing.testPreferences
import se.kodhast.fonder.worker.BackgroundWork
import se.kodhast.fonder.worker.FakeFundPriceRefreshScheduler
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.common.errorOrNull
import se.kodhast.ui.common.valueOrNull

/**
 * Jämförelse (issue #359): raderna mot ränta, Stockholmsbörsen, världsindex och eget val, läst ur cachen; skanningen
 * som skärmen begär när en referens saknas; och det egna valet (flyttat från Inställningar, issue #102).
 *
 * Standardportföljen: "Fond A" köpt för 30 dagar sedan, 10 andelar à 100 kr, kurs 100 → 110 → 120 (+20 %).
 * Referenserna har kurs samma första och sista dag, så skuggportföljen köper för 1 000 kr på periodens första dag.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class JamforelseViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var preferences: PreferencesRepository

    private val transactionRepo = FakeTransactionRepository()
    private val priceRepo = FakeCachedPriceRepository()
    private val metadataRepo = FakeFundMetadataRepository()
    private val scheduler = FakeFundPriceRefreshScheduler()
    private val today = LocalDate.now()
    private val fond = Fund(fundId = "SHB0000442", name = "Fond A", isin = HELD_ISIN)

    /** Slår upp ISIN för en katalogfond utan ett – null = fonden går inte att jämföra mot (issue #102). */
    private var isinByFundId: Map<String, String> = emptyMap()

    private val lookupPriceRepo = object : FundPriceRepository by priceRepo {
        override suspend fun lookupIsin(fundId: String): String? = isinByFundId[fundId]
    }

    private fun viewModel(transactions: TransactionRepository = transactionRepo): JamforelseViewModel {
        val switchWatches = FakeSwitchWatchRepository()
        return JamforelseViewModel(
            transactions,
            lookupPriceRepo,
            metadataRepo,
            preferences,
            scheduler,
            FacitSummary(FakeSuggestionRecordRepository(), transactions, priceRepo, metadataRepo, switchWatches, dispatcher),
            dispatcher
        )
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        // Samma dispatcher som testet (se SettingsViewModelTest) – DataStores skrivning hör till samma virtuella tid.
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatcher + SupervisorJob()),
            produceFile = { tempFolder.newFile("jamforelse_test.preferences_pb") }
        )
        preferences = testPreferences(dataStore)
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun holdFund() {
        transactionRepo.holdOnly(fond, today.minusDays(30))
        priceRepo.priceHistoryByFundId = mapOf(
            fond.fundId to listOf(price(fond, today.minusDays(30), 100.0), price(fond, today.minusDays(15), 110.0), price(fond, today, 120.0))
        )
        priceRepo.quoteOnly(fond, today, 120.0)
    }

    /** Referensens kurs [start] för 30 dagar sedan och [end] i dag – samma dagar som innehavet. */
    private fun reference(isin: String, start: Double, end: Double, firstDaysAgo: Long = 30) {
        priceRepo.priceHistoryByFundId = priceRepo.priceHistoryByFundId + (
            isin to listOf(
                FundPrice(fundId = isin, epochDay = today.minusDays(firstDaysAgo).toEpochDay(), nav = start),
                FundPrice(fundId = isin, epochDay = today.toEpochDay(), nav = end)
            )
            )
        metadataRepo.metadataByIsin = metadataRepo.metadataByIsin + (isin to testFundMetadata(isin = isin, name = NAMES.getValue(isin)))
    }

    /** Alla tre referenserna valda och med kurser: ränta +1 %, Sverige +5 %, världen +10 %. */
    private suspend fun allReferences() {
        reference(RATE_ISIN, 100.0, 101.0)
        reference(SWEDEN_ISIN, 100.0, 105.0)
        reference(WORLD_ISIN, 200.0, 220.0)
        preferences.setSingleReference(IndexBenchmarkSelector.Kind.SHORT_RATE, RATE_ISIN)
        preferences.setSingleReference(IndexBenchmarkSelector.Kind.SWEDEN_EQUITY, SWEDEN_ISIN)
        preferences.setBenchmark(listOf(BenchmarkComponentRef(WORLD_ISIN, weight = 1.0)))
    }

    private suspend fun ReceiveTurbine<JamforelseUiState>.awaitRows(ready: (JamforelseView) -> Boolean = { true }): JamforelseView = awaitItemSkipping { state -> state.view.valueOrNull()?.takeIf { it.hasTransactions && ready(it) } == null }.view.valueOrNull()!!

    private fun JamforelseView.row(kind: ReferenceKind) = rows.single { it.kind == kind }

    private fun JamforelseView.available(kind: ReferenceKind) = row(kind).value as ReferenceValue.Available

    // --- Raderna (issue #359) ---

    @Test
    fun `utan transaktioner finns inget att jamfora och ingen skanning begars`() = runTest(dispatcher) {
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.view.valueOrNull() == null }.view.valueOrNull()!!
            assertFalse(view.hasTransactions)
            assertTrue(view.rows.isEmpty())
            assertEquals(0, scheduler.benchmarkScans)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `raderna visar skillnaden i kronor och procentenheter mot varje referens`() = runTest(dispatcher) {
        holdFund()
        allReferences()

        viewModel().uiState.test {
            val view = awaitRows { it.rows.all { row -> row.selectable } }
            assertEquals(listOf(ReferenceKind.RANTA, ReferenceKind.SVERIGE, ReferenceKind.VARLD), view.rows.map { it.kind })
            assertEquals(0.20, view.portfolioReturn!!, 1e-9)
            // Värdet 1 200 kr mot skuggportföljen: 1 000 kr köpt periodens första dag i referensen.
            assertEquals(0.19, view.available(ReferenceKind.RANTA).differenceFraction, 1e-9)
            assertEquals(1_200.0 - 1_010.0, view.available(ReferenceKind.RANTA).differenceKr, 1e-9)
            assertEquals(0.15, view.available(ReferenceKind.SVERIGE).differenceFraction, 1e-9)
            assertEquals(1_200.0 - 1_050.0, view.available(ReferenceKind.SVERIGE).differenceKr, 1e-9)
            assertEquals(0.10, view.available(ReferenceKind.VARLD).referenceReturn, 1e-9)
            assertEquals(1_200.0 - 1_100.0, view.available(ReferenceKind.VARLD).differenceKr, 1e-9)
            assertEquals("Global Index", view.row(ReferenceKind.VARLD).fundName)
            // Allt fanns i cachen – ingen källfråga.
            assertEquals(0, scheduler.benchmarkScans)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en portfolj yngre an perioden sager det i stallet for att lata som`() = runTest(dispatcher) {
        holdFund()
        allReferences()
        val vm = viewModel()

        vm.uiState.test {
            // Förvalet är ett år; portföljen är 30 dagar.
            assertFalse(awaitRows { it.rows.all { row -> row.selectable } }.coversPeriod)
            vm.onEvent(JamforelseEvent.SelectPeriod(ChartPeriodFilter.Period.EN_MANAD))
            val month = awaitItemSkipping { it.period != ChartPeriodFilter.Period.EN_MANAD || it.view.valueOrNull()?.coversPeriod != true }
            assertTrue(month.view.valueOrNull()!!.coversPeriod)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en saknad referens visar Hamtar och begar en skanning en gang`() = runTest(dispatcher) {
        holdFund()
        reference(WORLD_ISIN, 200.0, 220.0)
        preferences.setBenchmark(listOf(BenchmarkComponentRef(WORLD_ISIN, weight = 1.0)))

        viewModel().uiState.test {
            val view = awaitRows()
            assertEquals(ReferenceValue.Fetching, view.row(ReferenceKind.RANTA).value)
            assertEquals(ReferenceValue.Fetching, view.row(ReferenceKind.SVERIGE).value)
            assertTrue(view.row(ReferenceKind.VARLD).selectable)

            // En ny emission (kursändring) ger ingen till skanning.
            priceRepo.quoteOnly(fond, today, 121.0)
            awaitItem()
            assertEquals(1, scheduler.benchmarkScans)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `nar skanningen ar klar utan referens star raden som saknad, inte som hamtas`() = runTest(dispatcher) {
        holdFund()
        val vm = viewModel()

        vm.uiState.test {
            awaitRows { it.row(ReferenceKind.RANTA).value == ReferenceValue.Fetching }
            scheduler.runningWork.value = setOf(BackgroundWork.BENCHMARK_SCAN)
            advanceUntilIdle()
            // Jobbet är klart men källan gav ingen fond av sorten.
            scheduler.runningWork.value = emptySet()
            scheduler.benchmarkPending.value = false
            val view = awaitRows { it.row(ReferenceKind.RANTA).value == ReferenceValue.Unavailable }
            assertEquals(ReferenceValue.Unavailable, view.row(ReferenceKind.VARLD).value)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `nar backstopen blir klar fore den egna skanningen star raden kvar som hamtas`() = runTest(dispatcher) {
        holdFund()
        val vm = viewModel()

        vm.uiState.test {
            awaitRows { it.row(ReferenceKind.RANTA).value == ReferenceValue.Fetching }
            // Backstopen kör och blir klar; den egna skanningen väntar fortfarande.
            scheduler.runningWork.value = setOf(BackgroundWork.BENCHMARK_SCAN)
            advanceUntilIdle()
            scheduler.runningWork.value = emptySet()
            advanceUntilIdle()
            assertEquals(ReferenceValue.Fetching, vm.uiState.value.view.valueOrNull()!!.row(ReferenceKind.RANTA).value)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en referens vars kurser borjar efter periodens start har ingen siffra och gar inte att valja`() = runTest(dispatcher) {
        holdFund()
        allReferences()
        // Räntefonden startade efter köpet: skuggportföljen kan inte köpa den periodens första dag.
        reference(RATE_ISIN, 100.0, 101.0, firstDaysAgo = 10)

        viewModel().uiState.test {
            val view = awaitRows { it.row(ReferenceKind.VARLD).selectable }
            assertEquals(ReferenceValue.MissingHistory, view.row(ReferenceKind.RANTA).value)
            assertFalse(view.row(ReferenceKind.RANTA).selectable)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `diagrammet ritar forsta valbara raden nar den valda saknar siffra`() = runTest(dispatcher) {
        holdFund()
        allReferences()
        reference(RATE_ISIN, 100.0, 101.0, firstDaysAgo = 10)
        val vm = viewModel()

        vm.uiState.test {
            val state = awaitItemSkipping { it.view.valueOrNull()?.row(ReferenceKind.VARLD)?.selectable != true }
            // Förvalet ränta saknar siffra – Sverige är första valbara.
            assertEquals(ReferenceKind.SVERIGE, state.chartRow?.kind)
            vm.onEvent(JamforelseEvent.SelectReference(ReferenceKind.VARLD))
            assertEquals(ReferenceKind.VARLD, awaitItemSkipping { it.selected != ReferenceKind.VARLD }.chartRow?.kind)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en viktad varldsreferens namnges med sina andelar`() = runTest(dispatcher) {
        holdFund()
        allReferences()
        reference(BOND_ISIN, 100.0, 100.0)
        preferences.setBenchmark(listOf(BenchmarkComponentRef(WORLD_ISIN, weight = 0.7), BenchmarkComponentRef(BOND_ISIN, weight = 0.3)))

        viewModel().uiState.test {
            val view = awaitRows { it.row(ReferenceKind.VARLD).selectable && it.row(ReferenceKind.VARLD).fundName!!.contains("/") }
            assertEquals("${MoneyFormat.percent(0.7)} Global Index / ${MoneyFormat.percent(0.3)} Räntefond X", view.row(ReferenceKind.VARLD).fundName)
            // 70 % i en fond som steg 10 %, 30 % i en som stod still.
            assertEquals(0.07, view.available(ReferenceKind.VARLD).referenceReturn, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en varldsreferens sparad i det gamla formatet lases som en enkomponentsblandning`() = runTest(dispatcher) {
        // Issue #96 sparade ett ensamt ISIN. En uppgradering får inte tappa referensen.
        holdFund()
        allReferences()
        dataStore.edit {
            it.remove(stringPreferencesKey("benchmark_components"))
            it[stringPreferencesKey("benchmark_isin")] = WORLD_ISIN
        }

        viewModel().uiState.test {
            val view = awaitRows { it.row(ReferenceKind.VARLD).selectable }
            assertEquals("Global Index", view.row(ReferenceKind.VARLD).fundName)
            assertEquals(0, scheduler.benchmarkScans)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `eget val ar en egen rad och ersatter inte varldsindex`() = runTest(dispatcher) {
        holdFund()
        allReferences()
        reference(CUSTOM_ISIN, 100.0, 130.0)
        preferences.setChosenBenchmarkIsin(CUSTOM_ISIN)

        viewModel().uiState.test {
            val view = awaitRows { it.rows.size == 4 && it.rows.all { row -> row.selectable } }
            assertEquals("Mitt val", view.row(ReferenceKind.EGET).fundName)
            assertEquals(-0.10, view.available(ReferenceKind.EGET).differenceFraction, 1e-9)
            assertEquals("Global Index", view.row(ReferenceKind.VARLD).fundName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en referens som ar det egna storsta innehavet sager det`() = runTest(dispatcher) {
        holdFund()
        allReferences()
        reference(HELD_ISIN, 100.0, 120.0)
        preferences.setChosenBenchmarkIsin(HELD_ISIN)

        viewModel().uiState.test {
            val view = awaitRows { it.rows.size == 4 }
            assertTrue(view.row(ReferenceKind.EGET).ownedMostly)
            assertFalse(view.row(ReferenceKind.VARLD).ownedMostly)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett lasfel visas som fel och Forsok igen laser om (NFR-6)`() = runTest(dispatcher) {
        holdFund()
        allReferences()
        val source = FailingUntilRetry()
        val flaky = object : TransactionRepository by transactionRepo {
            override fun observeTransactions() = source.guard { transactionRepo.observeTransactions() }
        }
        val vm = viewModel(flaky)

        vm.uiState.test {
            val recovered = awaitRecoveryAfterRetry(source, { vm.onEvent(JamforelseEvent.Retry) }, { it.view is DetailUiState.Loading }, { it.view.errorOrNull() })
            assertTrue(recovered.view.valueOrNull()!!.hasTransactions)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Eget val (flyttat från Inställningar, issue #102) ---

    @Test
    fun `valt ISIN sparas, valjs i diagrammet och startar en skanning`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.uiState.test {
            awaitItem()
            vm.onEvent(JamforelseEvent.ChooseCustom(Fund(fundId = "SHB1", name = "Mitt val", isin = CUSTOM_ISIN)))
            advanceUntilIdle()
            assertEquals(CUSTOM_ISIN, preferences.chosenBenchmarkIsin.first())
            assertEquals(ReferenceKind.EGET, awaitItemSkipping { it.selected != ReferenceKind.EGET }.selected)
            // Utan skanningen hade fondens historik dröjt till nästa körning. Den köas efter en som redan kör,
            // som läste valet innan det sparades.
            assertEquals(1, scheduler.benchmarkScans)
            assertEquals(1, scheduler.benchmarkFollowUps)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en katalogfond utan ISIN slas upp innan den sparas`() = runTest(dispatcher) {
        isinByFundId = mapOf("SHB1" to CUSTOM_ISIN)
        val vm = viewModel()

        vm.onEvent(JamforelseEvent.ChooseCustom(Fund(fundId = "SHB1", name = "Mitt val", isin = null)))
        advanceUntilIdle()

        assertEquals(CUSTOM_ISIN, preferences.chosenBenchmarkIsin.first())
    }

    @Test
    fun `en fond vars ISIN inte gar att sla upp sparas inte alls`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.uiState.test {
            awaitItem()
            vm.onEvent(JamforelseEvent.ChooseCustom(Fund(fundId = "SHB1", name = "Fond utan ISIN", isin = null)))
            advanceUntilIdle()
            assertTrue(awaitItemSkipping { !it.customPickFailed }.customPickFailed)
            assertNull(preferences.chosenBenchmarkIsin.first())
            assertEquals(0, scheduler.benchmarkScans)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `borttaget val tar bort raden och valjer ranta igen`() = runTest(dispatcher) {
        preferences.setChosenBenchmarkIsin(CUSTOM_ISIN)
        val vm = viewModel()

        vm.uiState.test {
            awaitItem()
            vm.onEvent(JamforelseEvent.SelectReference(ReferenceKind.EGET))
            vm.onEvent(JamforelseEvent.ClearCustom)
            advanceUntilIdle()
            assertNull(preferences.chosenBenchmarkIsin.first())
            assertEquals(ReferenceKind.RANTA, awaitItemSkipping { it.selected != ReferenceKind.RANTA }.selected)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en vald ETF som inte bevakas far sitt namn uppslaget`() = runTest(dispatcher) {
        // Metadatacachen har bara bevakade ETF:er; den valda slås upp innan valet sparas.
        metadataRepo.etfFactsByIsin = mapOf(ETF_ISIN to testFundMetadata(isin = ETF_ISIN, name = "Nordisk Teknik 100 UCITS ETF"))
        val vm = viewModel()

        vm.onEvent(JamforelseEvent.ChooseCustom(Fund(fundId = ETF_ISIN, name = "Nordisk Teknik 100 UCITS ETF", isin = ETF_ISIN, instrumentType = InstrumentType.ETF)))
        advanceUntilIdle()

        assertEquals(ETF_ISIN, preferences.chosenBenchmarkIsin.first())
        assertEquals("Nordisk Teknik 100 UCITS ETF", metadataRepo.cachedMetadataFor(listOf(ETF_ISIN))[ETF_ISIN]?.name)
    }

    @Test
    fun `ett senare val skrivs inte over av ett langsamt ETF-uppslag`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        metadataRepo.beforeCacheEtfFacts = { gate.await() }
        val vm = viewModel()

        vm.onEvent(JamforelseEvent.ChooseCustom(Fund(fundId = ETF_ISIN, name = "Nordisk Teknik 100 UCITS ETF", isin = ETF_ISIN, instrumentType = InstrumentType.ETF)))
        advanceUntilIdle()
        vm.onEvent(JamforelseEvent.ChooseCustom(Fund(fundId = "SE0000NGI001", name = "Nordisk Global Index A", isin = "SE0000NGI001")))
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("SE0000NGI001", preferences.chosenBenchmarkIsin.first())
    }

    @Test
    fun `en ETF sparas aven nar uppslaget av namnet kastar`() = runTest(dispatcher) {
        metadataRepo.beforeCacheEtfFacts = { throw IllegalStateException("databasen låst") }
        val vm = viewModel()

        vm.onEvent(JamforelseEvent.ChooseCustom(Fund(fundId = ETF_ISIN, name = "Nordisk Teknik 100 UCITS ETF", isin = ETF_ISIN, instrumentType = InstrumentType.ETF)))
        advanceUntilIdle()

        assertEquals(ETF_ISIN, preferences.chosenBenchmarkIsin.first())
    }

    private companion object {
        const val HELD_ISIN = "SE0000000001"
        const val RATE_ISIN = "SE0007777777"
        const val SWEDEN_ISIN = "SE0006666666"
        const val WORLD_ISIN = "SE0009999999"
        const val BOND_ISIN = "SE0008888888"
        const val CUSTOM_ISIN = "SE0005555555"
        const val ETF_ISIN = "IE0000NT1001"
        val NAMES = mapOf(
            HELD_ISIN to "Fond A",
            RATE_ISIN to "Räntefond Kort",
            SWEDEN_ISIN to "Sverige Index",
            WORLD_ISIN to "Global Index",
            BOND_ISIN to "Räntefond X",
            CUSTOM_ISIN to "Mitt val"
        )
    }
}
