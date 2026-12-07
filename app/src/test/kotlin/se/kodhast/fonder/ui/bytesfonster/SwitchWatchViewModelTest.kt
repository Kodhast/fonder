package se.kodhast.fonder.ui.bytesfonster

import app.cash.turbine.test
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.SwitchWatchRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCatalog
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.SwitchWatchCandidateSource
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.SwitchPlanCalc
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc
import se.kodhast.fonder.testing.testPreferencesRepository
import se.kodhast.fonder.testing.testTargetLevelPreselection
import se.kodhast.fonder.ui.navigation.TransactionFormKey
import se.kodhast.fonder.worker.FakeFundPriceRefreshScheduler

/**
 * Skärmen Pågående byte (ANA-12/ANA-13, issue #114) — automatiska förslag, ankring av
 * nollpunkten, utvecklingen sedan säljdagen och kvitteringen av köpet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SwitchWatchViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule val tempFolder = TemporaryFolder()

    /** Bevakningstiden läses ur riktiga inställningar (SET-8) — standardtiden när inget valts. */
    private val preferences by lazy { testPreferencesRepository(dispatcher, tempFolder, "switch_watch_vm") }
    private val today: LocalDate = LocalDate.now()
    private val soldAt = today.minusDays(3)

    private val funds = MutableStateFlow(
        listOf(Fund(fundId = "SHB1", name = "Såld fond", isin = "SE_SALJ"))
    )

    private val fakeTransactionRepo = FakeTransactionRepository(funds)

    /** Kurshistorik per ISIN för [FundPriceRepository.historyForIsin] — kandidaterna appen aldrig ägt. */
    private var historyByIsin: Map<String, List<Pair<Long, Double>>> = emptyMap()
    private var suggestedIsin: String? = null
    private val historyCalls = mutableListOf<String>()

    private val fakePriceRepo = object : FundPriceRepository by FakeCachedPriceRepository() {
        override suspend fun priceHistory(fundId: String, fromEpochDay: Long, toEpochDay: Long): List<FundPrice> = historyByIsin[fundId].orEmpty().map { (day, nav) -> FundPrice(fundId, day, nav, "SEK") }
        override suspend fun historyForIsin(isin: String, from: LocalDate, to: LocalDate): List<FundPrice> {
            historyCalls += isin
            return historyByIsin[isin].orEmpty()
                .filter { it.first in from.toEpochDay()..to.toEpochDay() }
                .map { (day, nav) -> FundPrice(isin, day, nav, "SEK") }
        }
        override suspend fun suggestIsin(fundName: String): String? = suggestedIsin
    }

    private val switchWatchRepo = FakeSwitchWatchRepository()
    private val metadataRepo = FakeFundMetadataRepository()
    private val scheduler = FakeFundPriceRefreshScheduler()

    /** Riskprofilen målnivåns förval läser (issue #150) — null: förvalet är säljfondens egen nivå. */
    private var riskProfile: RiskProfile? = null

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun metadata(isin: String, risk: Int? = 4, fee: Double? = 0.4) = FundMetadata(
        isin = isin,
        name = "Fond $isin",
        orderbookId = isin,
        totalFee = fee,
        managementFee = fee,
        category = null,
        fundType = null,
        companyName = null,
        risk = risk,
        indexFund = false,
        startDateEpochDay = null,
        minimumBuy = null,
        tags = emptyList()
    )

    private suspend fun startWatch(
        targetLevel: Int? = 5,
        candidates: List<SwitchWatchCandidate> = emptyList(),
        sourceRecordId: Long? = null,
        proceedsKr: Double? = 10_000.0
    ): Long = switchWatchRepo.start(
        SwitchWatch(
            sellIsin = "SE_SALJ",
            sellFundName = "Såld fond",
            soldAtEpochDay = soldAt.toEpochDay(),
            proceedsKr = proceedsKr,
            targetLevel = targetLevel,
            sourceRecordId = sourceRecordId,
            candidates = candidates
        )
    )

    private fun viewModel(watchId: Long, watches: SwitchWatchRepository = switchWatchRepo) = SwitchWatchViewModel(
        watchId,
        watches,
        fakePriceRepo,
        metadataRepo,
        fakeTransactionRepo,
        testTargetLevelPreselection(fakeTransactionRepo, switchWatchRepo, riskProfile, fakePriceRepo),
        scheduler,
        preferences
    )

    @Test
    fun `en tom bevakning fylls med appens forslag pa malnivan, utan agda fonder`() = runTest(dispatcher) {
        metadataRepo.switchCandidates = listOf("SE_A", "SE_B", "SE_C", "SE_D").map { isin ->
            SwitchPlanCalc.Candidate(metadata(isin), twelveMonthReturn = 0.1)
        }
        val watchId = startWatch(targetLevel = 5)

        val vm = viewModel(watchId)
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        // Taket för automatiska förslag: resten av utrymmet upp till MAX_CANDIDATES är
        // användarens eget (ANA-13).
        val stored = switchWatchRepo.watches.value.single()
        assertEquals(SwitchWatchCalc.AUTO_CANDIDATES, stored.candidates.size)
        assertTrue(stored.candidates.all { it.source == SwitchWatchCandidateSource.AUTO })
        // Säljfonden och redan ägda fonder ska aldrig föreslås som köpkandidat.
        assertEquals(listOf(5 to setOf("SE_SALJ")), metadataRepo.switchCandidateCalls)
    }

    @Test
    fun `utan kand malniva hamtas inga forslag alls`() = runTest(dispatcher) {
        // En gissad nivå hade gett alternativ på fel risk — sämre än inga alternativ (ANA-4).
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_A"), 0.1))
        val watchId = startWatch(targetLevel = null)

        val vm = viewModel(watchId)
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        assertTrue(metadataRepo.switchCandidateCalls.isEmpty())
        assertTrue(switchWatchRepo.watches.value.single().candidates.isEmpty())
    }

    // --- Målnivå i efterhand och tomlägets orsak (issue #149) ---

    private suspend fun TestScope.settledState(vm: SwitchWatchViewModel): SwitchWatchUiState {
        lateinit var state: SwitchWatchUiState
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            state = expectMostRecentItem()
            cancelAndIgnoreRemainingEvents()
        }
        return state
    }

    @Test
    fun `utan malniva slas saljfondens risk upp, sparas och forslagen fylls`() = runTest(dispatcher) {
        metadataRepo.metadataByIsin = mapOf("SE_SALJ" to metadata("SE_SALJ", risk = 3))
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_A"), 0.1))
        val watchId = startWatch(targetLevel = null)

        val state = settledState(viewModel(watchId))

        val stored = switchWatchRepo.watches.value.single()
        assertEquals(3, stored.targetLevel)
        assertEquals(listOf("SE_A"), stored.candidates.map { it.isin })
        assertEquals(listOf(3 to setOf("SE_SALJ")), metadataRepo.switchCandidateCalls)
        assertNull(state.content.emptyReason)
    }

    @Test
    fun `en niva som hann sparas av annan vag galler fore den uppslagna`() = runTest(dispatcher) {
        metadataRepo.metadataByIsin = mapOf("SE_SALJ" to metadata("SE_SALJ", risk = 3))
        val watchId = startWatch(targetLevel = null)
        switchWatchRepo.beforeFillMissingTargetLevel = { id ->
            switchWatchRepo.watches.value = switchWatchRepo.watches.value.map {
                if (it.id == id) it.copy(targetLevel = 4) else it
            }
        }

        val state = settledState(viewModel(watchId))

        assertEquals(4, switchWatchRepo.watches.value.single().targetLevel)
        assertEquals(listOf(4 to setOf("SE_SALJ")), metadataRepo.switchCandidateCalls)
        assertEquals(4, state.content.targetLevel)
    }

    @Test
    fun `utan malniva aven i kallan sags orsaken och inget sparas`() = runTest(dispatcher) {
        metadataRepo.metadataByIsin = mapOf("SE_SALJ" to metadata("SE_SALJ", risk = null))
        val watchId = startWatch(targetLevel = null)

        val state = settledState(viewModel(watchId))

        assertEquals(SwitchWatchEmptyReason.NO_TARGET_LEVEL, state.content.emptyReason)
        assertNull(switchWatchRepo.watches.value.single().targetLevel)
        assertTrue(metadataRepo.switchCandidateCalls.isEmpty())
    }

    @Test
    fun `inga kopbara pa nivan sags som egen orsak`() = runTest(dispatcher) {
        val watchId = startWatch(targetLevel = 5)

        val state = settledState(viewModel(watchId))

        assertEquals(SwitchWatchEmptyReason.NONE_AVAILABLE, state.content.emptyReason)
        assertEquals(5, state.content.targetLevel)
    }

    @Test
    fun `tomlaget bar banken sokningen provade kopbarheten mot`() = runTest(dispatcher) {
        // SET-13, issue #308: "gick att köpa hos <bank>" – banken repositoryt säger att sökningen använde, inte
        // inställningen (här fortfarande förvalet Handelsbanken).
        val watchId = startWatch(targetLevel = 5)
        assertEquals(TradingPlatform.HANDELSBANKEN, settledState(viewModel(watchId)).content.tradingPlatform)

        metadataRepo.switchSearchPlatform = TradingPlatform.AVANZA
        val state = settledState(viewModel(watchId))

        assertEquals(SwitchWatchEmptyReason.NONE_AVAILABLE, state.content.emptyReason)
        assertEquals(TradingPlatform.AVANZA, state.content.tradingPlatform)
    }

    @Test
    fun `tomlaget behaller banken sokningen gjordes mot nar banken byts`() = runTest(dispatcher) {
        // SET-13: "gick inte att köpa hos Handelsbanken" får inte bli "… hos Avanza" utan att någon sökt hos Avanza.
        val watchId = startWatch(targetLevel = 5)
        val vm = viewModel(watchId)
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertEquals(TradingPlatform.HANDELSBANKEN, vm.uiState.value.content.tradingPlatform)

            preferences.setTradingPlatform(TradingPlatform.AVANZA)
            advanceUntilIdle()
            val state = vm.uiState.value
            assertEquals(SwitchWatchEmptyReason.NONE_AVAILABLE, state.content.emptyReason)
            assertEquals(TradingPlatform.HANDELSBANKEN, state.content.tradingPlatform)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `byte av bank mitt i ett pagaende byte lamnar de sparade alternativen ororda`() = runTest(dispatcher) {
        val saved = listOf(
            SwitchWatchCandidate(isin = "SE_A", name = "Fond SE_A", position = 0),
            SwitchWatchCandidate(isin = "SE_B", name = "Fond SE_B", position = 1)
        )
        val watchId = startWatch(targetLevel = 5, candidates = saved)
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            preferences.setTradingPlatform(TradingPlatform.AVANZA)
            advanceUntilIdle()
            // Bankbytet ger ingen ny emission (skärmens bank följer sökningen), så läs det senaste tillståndet.
            val state = vm.uiState.value
            // Ingen sökning gjordes mot Avanza – skärmens bank är fortfarande den förslagen hörde till.
            assertEquals(TradingPlatform.HANDELSBANKEN, state.content.tradingPlatform)
            assertEquals(listOf("SE_A", "SE_B"), state.content.rows.map { it.isin }.sorted())
            cancelAndIgnoreRemainingEvents()
        }
        // Inga nya förslag hämtas av bytet självt – nya förslag (nivåbyte, Försök igen) prövas mot den nya banken.
        assertTrue(metadataRepo.switchCandidateCalls.isEmpty())
        assertEquals(listOf("SE_A", "SE_B"), switchWatchRepo.watches.value.single().candidates.map { it.isin })
    }

    @Test
    fun `misslyckat uppslag sags och forsok igen kor om autofyllningen`() = runTest(dispatcher) {
        metadataRepo.switchLookupFailed = true
        val watchId = startWatch(targetLevel = 5)
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertEquals(SwitchWatchEmptyReason.LOOKUP_FAILED, expectMostRecentItem().content.emptyReason)

            metadataRepo.switchLookupFailed = false
            metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_A"), 0.1))
            vm.onEvent(SwitchWatchEvent.RetryAutoFill)
            advanceUntilIdle()

            val state = expectMostRecentItem()
            assertNull(state.content.emptyReason)
            assertEquals(listOf("SE_A"), state.content.rows.map { it.isin })
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(2, metadataRepo.switchCandidateCalls.size)
    }

    @Test
    fun `dubbeltryck pa forsok igen kor autofyllningen en gang`() = runTest(dispatcher) {
        metadataRepo.switchLookupFailed = true
        val watchId = startWatch(targetLevel = 5)
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            metadataRepo.switchLookupFailed = false
            metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_A"), 0.1))
            metadataRepo.switchSearchDelayMs = 1_000
            vm.onEvent(SwitchWatchEvent.RetryAutoFill)
            runCurrent() // första försöket väntar nu i sökningen
            vm.onEvent(SwitchWatchEvent.RetryAutoFill)
            advanceUntilIdle()

            assertEquals(listOf("SE_A"), expectMostRecentItem().content.rows.map { it.isin })
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(2, metadataRepo.switchCandidateCalls.size)
    }

    @Test
    fun `en handplockad kandidat efter misslyckat uppslag tar bort orsaken`() = runTest(dispatcher) {
        metadataRepo.switchLookupFailed = true
        val watchId = startWatch(targetLevel = 5)
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            vm.onEvent(SwitchWatchEvent.AddCandidate(Fund(fundId = "X", name = "Egen fond", isin = "SE_EGEN")))
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertEquals(1, state.content.rows.size)
            assertNull(state.content.emptyReason)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `nollpunkten ankras pa saljdagen och utvecklingen mats darifran`() = runTest(dispatcher) {
        historyByIsin = mapOf(
            "SE_A" to listOf(
                soldAt.minusDays(1).toEpochDay() to 90.0,
                soldAt.toEpochDay() to 100.0,
                today.toEpochDay() to 105.0
            )
        )
        metadataRepo.metadataByIsin = mapOf("SE_A" to metadata("SE_A", risk = 5, fee = 0.35))
        val watchId = startWatch(
            targetLevel = null,
            candidates = listOf(SwitchWatchCandidate(isin = "SE_A", name = "Fond A", source = SwitchWatchCandidateSource.MANUELL))
        )

        val vm = viewModel(watchId)
        var row: CandidateRow? = null
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            row = expectMostRecentItem().content.rows.single()
            cancelAndIgnoreRemainingEvents()
        }

        // 100 → 105 = +5 %, på 10 000 kr = 500 kr. Kursen dagen *före* säljet får inte användas.
        assertEquals(0.05, row!!.changeFraction!!, 1e-9)
        assertEquals(500.0, row!!.changeKr!!, 1e-9)
        assertFalse(row!!.partial)
        assertEquals(5, row!!.riskLevel)
        assertEquals(0.35, row!!.feePercent!!, 1e-9)
        assertEquals(100.0, switchWatchRepo.watches.value.single().candidates.single().navAtStart!!, 1e-9)
    }

    @Test
    fun `en kandidat utan hamtbar historik visas som ej utvarderad, inte som noll`() = runTest(dispatcher) {
        historyByIsin = emptyMap()
        val watchId = startWatch(
            targetLevel = null,
            candidates = listOf(SwitchWatchCandidate(isin = "SE_A", name = "Fond A"))
        )

        val vm = viewModel(watchId)
        var state: SwitchWatchUiState? = null
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            state = expectMostRecentItem()
            cancelAndIgnoreRemainingEvents()
        }

        val row = state!!.content.rows.single()
        assertTrue(row.historyUnavailable)
        assertNull(row.changeFraction)
        // Raden försvinner aldrig — annars hade kandidaten sett ut som om den aldrig lagts till.
        assertEquals("SE_A", row.isin)
        assertTrue(state!!.content.candidateSeries.isEmpty())
    }

    @Test
    fun `kopte den har stanger ingenting sjalv - kopet registreras i formularet`() = runTest(dispatcher) {
        // ANA-12/BYT-2: knappen öppnar köpformuläret för kandidaten (TransactionFormKey.bought) och
        // det sparade köpet stänger bevakningen med köptransaktionen — se TransactionFormViewModelTest
        // och RecordTransactionTest. Skärmen själv kvitterar ingenting utan transaktion.
        val watchId = startWatch(
            targetLevel = null,
            candidates = listOf(SwitchWatchCandidate(isin = "SE_A", name = "Fond A")),
            sourceRecordId = 7
        )

        val vm = viewModel(watchId)
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(
            TransactionFormKey(fundIsin = "SE_A", type = TransactionType.KOP, watchId = watchId),
            TransactionFormKey.bought(watchId, "SE_A")
        )
        assertTrue(switchWatchRepo.watches.value.single().isOpen)
    }

    @Test
    fun `en fond utan ISIN gar inte att bevaka och sags ut`() = runTest(dispatcher) {
        suggestedIsin = null
        val watchId = startWatch(targetLevel = null)

        val vm = viewModel(watchId)
        var state: SwitchWatchUiState? = null
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            vm.onEvent(SwitchWatchEvent.AddCandidate(Fund(fundId = "SHB9", name = "Fond utan ISIN", isin = null)))
            advanceUntilIdle()
            state = expectMostRecentItem()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(SwitchWatchMessage.IsinUnavailable, state!!.message)
        assertTrue(switchWatchRepo.watches.value.single().candidates.isEmpty())
    }

    @Test
    fun `taket pa antal bevakade alternativ hindrar ett sjatte`() = runTest(dispatcher) {
        val watchId = startWatch(
            targetLevel = null,
            candidates = (1..SwitchWatchCalc.MAX_CANDIDATES).map {
                SwitchWatchCandidate(isin = "SE_$it", name = "Fond $it")
            }
        )

        val vm = viewModel(watchId)
        var state: SwitchWatchUiState? = null
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            vm.onEvent(SwitchWatchEvent.AddCandidate(Fund(fundId = "SE_NY", name = "Fond ny", isin = "SE_NY")))
            advanceUntilIdle()
            state = expectMostRecentItem()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(SwitchWatchMessage.CandidateLimitReached, state!!.message)
        assertEquals(SwitchWatchCalc.MAX_CANDIDATES, switchWatchRepo.watches.value.single().candidates.size)
        assertFalse(state!!.canAddCandidate)
    }

    @Test
    fun `varje kandidats historik hamtas en gang, inte per emission`() = runTest(dispatcher) {
        historyByIsin = mapOf("SE_A" to listOf(soldAt.toEpochDay() to 100.0, today.toEpochDay() to 101.0))
        val watchId = startWatch(
            targetLevel = null,
            candidates = listOf(SwitchWatchCandidate(isin = "SE_A", name = "Fond A"))
        )

        val vm = viewModel(watchId)
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            // Ankringen skriver till bevakningen, vilket ger en ny emission — hämtningen får
            // inte gå om på den, annars kostar varje skrivning ett nätverksanrop till (TP-14).
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(listOf("SE_A"), historyCalls)
    }

    @Test
    fun `en bevakning som inte finns visas som saknad i stallet for tom`() = runTest(dispatcher) {
        val vm = viewModel(watchId = 404)
        var state: SwitchWatchUiState? = null
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            state = expectMostRecentItem()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(DataError.NotFound, state!!.error?.cause)
        assertFalse(state!!.loading)
    }

    @Test
    fun `ett lasfel i bevakningen visas som fel i stallet for en krasch (NFR-6)`() = runTest(dispatcher) {
        val failing = object : SwitchWatchRepository by switchWatchRepo {
            override fun observe(id: Long): Flow<SwitchWatch?> = flow { throw DataError.Database }
        }
        val vm = viewModel(watchId = 1, watches = failing)
        var state: SwitchWatchUiState? = null
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            state = expectMostRecentItem()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(DataError.Database, state!!.error?.cause)
        assertTrue(state!!.error!!.retryable)
        assertFalse(state!!.canChangeSelection)
    }

    @Test
    fun `Försök igen läser om bevakningen efter ett läsfel (NFR-6)`() = runTest(dispatcher) {
        val watchId = startWatch()
        var fails = true
        val flaky = object : SwitchWatchRepository by switchWatchRepo {
            override fun observe(id: Long): Flow<SwitchWatch?> = flow {
                if (fails) throw DataError.Database
                emitAll(switchWatchRepo.observe(id))
            }
        }
        val vm = viewModel(watchId = watchId, watches = flaky)
        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertEquals(DataError.Database, expectMostRecentItem().error?.cause)

            fails = false
            vm.onEvent(SwitchWatchEvent.Retry)
            advanceUntilIdle()

            val state = expectMostRecentItem()
            assertNull(state.error)
            assertEquals("Såld fond", state.content.sellFundName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Målnivå och indexfilter på skärmen (issue #150) ---

    private fun auto(isin: String, position: Int) = SwitchWatchCandidate(isin = isin, name = "Fond $isin", source = SwitchWatchCandidateSource.AUTO, position = position)

    private fun manual(isin: String, position: Int) = SwitchWatchCandidate(isin = isin, name = "Egen $isin", source = SwitchWatchCandidateSource.MANUELL, position = position)

    @Test
    fun `utan malniva med riskprofil forvaljs nivan med storst gap och planen raknas om`() = runTest(dispatcher) {
        // Inga innehav: hela portföljen är likviden, och nivå 4 har störst andel i målet — inte
        // säljfondens egen nivå 3, som förvalet utan profil hade gett.
        riskProfile = RiskProfile(targetAllocation = mapOf(2 to 0.3, 4 to 0.7))
        metadataRepo.metadataByIsin = mapOf("SE_SALJ" to metadata("SE_SALJ", risk = 3))
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_A"), 0.1))
        val watchId = startWatch(targetLevel = null)

        val state = settledState(viewModel(watchId))

        assertEquals(4, switchWatchRepo.watches.value.single().targetLevel)
        assertEquals(listOf(4 to setOf("SE_SALJ")), metadataRepo.switchCandidateCalls)
        assertEquals(4, state.content.targetLevel)
        assertEquals(3, state.content.sellLevel)
        // Likviden räknas på målnivån (BYT-3) — en nivå som nyss blev känd ändrar planen.
        assertEquals(1, scheduler.switchPlanScans)
    }

    @Test
    fun `med riskprofil visas nivan profilen saknar mest pa och gapet - aven nar en annan niva ar vald`() = runTest(dispatcher) {
        // Inga innehav: hela portföljen är bevakningens likvid, som ligger på ingen nivå — nivå 3
        // saknar 60 pp (avrundat från 60,0) och nivå 5 40 pp. Bevakningen har redan nivå 5 vald.
        riskProfile = RiskProfile(targetAllocation = mapOf(3 to 0.6, 5 to 0.4))
        val watchId = startWatch(targetLevel = 5)

        val state = settledState(viewModel(watchId))

        assertEquals(5, state.content.targetLevel)
        assertEquals(3, state.content.profileSuggestedLevel)
        assertEquals(60, state.content.profileGapPp)
    }

    @Test
    fun `utan riskprofil eller for en stangd bevakning finns ingen profilniva`() = runTest(dispatcher) {
        val withoutProfile = settledState(viewModel(startWatch(targetLevel = 5)))
        assertNull(withoutProfile.content.profileSuggestedLevel)
        assertNull(withoutProfile.content.profileGapPp)

        riskProfile = RiskProfile(targetAllocation = mapOf(3 to 0.6, 5 to 0.4))
        val closedId = startWatch(targetLevel = 5)
        switchWatchRepo.close(closedId, SwitchWatchCloseReason.AVBRUTEN, today)
        val closed = settledState(viewModel(closedId))
        assertNull(closed.content.profileSuggestedLevel)
        assertNull(closed.content.profileGapPp)
    }

    @Test
    fun `nivabyte ersatter appens forslag men behaller de handplockade`() = runTest(dispatcher) {
        metadataRepo.metadataByIsin = mapOf("SE_SALJ" to metadata("SE_SALJ", risk = 5))
        metadataRepo.switchCandidates = listOf("SE_B", "SE_C", "SE_D", "SE_E").map { SwitchPlanCalc.Candidate(metadata(it, risk = 3), 0.1) }
        val watchId = startWatch(targetLevel = 5, candidates = listOf(auto("SE_A", 0), manual("SE_EGEN", 1)))
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertEquals(3, state.content.targetLevel)
            assertEquals(5, state.content.sellLevel)
            assertNull(state.content.emptyReason)

            // Samma nivå igen: ingen ny sökning, inga förslag byts ut.
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        val stored = switchWatchRepo.watches.value.single()
        assertEquals(3, stored.targetLevel)
        // Nivå 5:s förslag (SE_A) är borta, den handplockade ligger kvar, och nivå 3:s tre bästa
        // läggs efter den — utan att fonder som redan bevakas söks igen.
        assertEquals(listOf("SE_EGEN", "SE_B", "SE_C", "SE_D"), stored.candidates.map { it.isin })
        assertEquals(
            listOf(SwitchWatchCandidateSource.MANUELL) + List(SwitchWatchCalc.AUTO_CANDIDATES) { SwitchWatchCandidateSource.AUTO },
            stored.candidates.map { it.source }
        )
        assertEquals(listOf(3 to setOf("SE_SALJ", "SE_EGEN")), metadataRepo.switchCandidateCalls)
        assertEquals(1, scheduler.switchPlanScans)
    }

    @Test
    fun `indexfiltret ger bara indexfonder och tomlaget sager att det ar filtret`() = runTest(dispatcher) {
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_AKTIV"), 0.2))
        val watchId = startWatch(targetLevel = 5)
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertEquals(listOf("SE_AKTIV"), expectMostRecentItem().content.rows.map { it.isin })

            vm.onEvent(SwitchWatchEvent.IndexOnlyChanged(true))
            advanceUntilIdle()
            val filtered = expectMostRecentItem()
            assertTrue(filtered.content.indexOnly)
            assertTrue(filtered.content.rows.isEmpty())
            assertEquals(SwitchWatchEmptyReason.NONE_AVAILABLE, filtered.content.emptyReason)
            assertTrue(filtered.content.emptyBecauseOfIndexFilter)

            // En indexfond på nivån: filtret av och på igen ger just den, en gång per val.
            metadataRepo.switchCandidates += SwitchPlanCalc.Candidate(metadata("SE_INDEX").copy(indexFund = true), 0.1)
            vm.onEvent(SwitchWatchEvent.IndexOnlyChanged(false))
            advanceUntilIdle()
            vm.onEvent(SwitchWatchEvent.IndexOnlyChanged(true))
            advanceUntilIdle()
            val indexOnly = expectMostRecentItem()
            assertEquals(listOf("SE_INDEX"), indexOnly.content.rows.map { it.isin })
            assertFalse(indexOnly.content.emptyBecauseOfIndexFilter)
            cancelAndIgnoreRemainingEvents()
        }

        assertTrue(switchWatchRepo.watches.value.single().indexOnly)
        assertEquals(listOf(false, true, false, true), metadataRepo.switchSearchIndexOnly)
        // Filtret påverkar inte likviden på väg (BYT-3) — ingen omräkning av planen.
        assertEquals(0, scheduler.switchPlanScans)
    }

    @Test
    fun `ett nytt nivaval medan forra sokningen pagar lamnar inga forslag fran den forra`() = runTest(dispatcher) {
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_B"), 0.1))
        val watchId = startWatch(targetLevel = 5, candidates = listOf(manual("SE_EGEN", 0)))
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            metadataRepo.switchSearchDelayMs = 1_000
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            runCurrent() // sökningen för nivå 3 väntar nu på källan
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(4))
            advanceUntilIdle()
            assertEquals(4, expectMostRecentItem().content.targetLevel)
            cancelAndIgnoreRemainingEvents()
        }

        // Sökningen för nivå 3 avbröts innan den svarade; bara nivå 4:s förslag finns.
        assertEquals(listOf(4), metadataRepo.switchCandidateCalls.map { it.first })
        assertEquals(listOf("SE_EGEN", "SE_B"), switchWatchRepo.watches.value.single().candidates.map { it.isin })
    }

    @Test
    fun `dubbeltryck pa samma niva lamnar aldrig listan tom`() = runTest(dispatcher) {
        // Granskning #150, punkt 1: det andra trycket avbröt påfyllningen efter att nivån skrivits
        // och appens förslag raderats — och returnerade sedan, eftersom nivån redan var vald.
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_B"), 0.1))
        val watchId = startWatch(targetLevel = 5, candidates = listOf(auto("SE_A", 0)))
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            metadataRepo.switchSearchDelayMs = 1_000
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            runCurrent() // nivå 3 är skriven, SE_A borta, sökningen väntar på källan
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(listOf("SE_B"), switchWatchRepo.watches.value.single().candidates.map { it.isin })
        assertEquals(listOf(3), metadataRepo.switchCandidateCalls.map { it.first })
    }

    @Test
    fun `ett nivabyte under skarmoppningens pafyllning avbryter och invantar den`() = runTest(dispatcher) {
        // Punkt 4: skärmöppningens påfyllning låg utanför jobbet ett nivåbyte avbryter — båda
        // sökningarna gick, och den som blev klar sist bestämde väntesnurran och tomlägets orsak.
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_B"), 0.1))
        metadataRepo.switchSearchDelayMs = 1_000
        val watchId = startWatch(targetLevel = 5)
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            runCurrent() // skärmöppningens sökning på nivå 5 väntar på källan
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertEquals(3, state.content.targetLevel)
            assertFalse(state.fillingCandidates)
            assertNull(state.content.emptyReason)
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(listOf(3), metadataRepo.switchCandidateCalls.map { it.first })
        assertEquals(listOf("SE_B"), switchWatchRepo.watches.value.single().candidates.map { it.isin })
    }

    @Test
    fun `en kandidat som laggs till igen efter nivabyte far sin nollpunkt`() = runTest(dispatcher) {
        // Punkt 2: historiken för SE_B var redan hämtad, så den nya raden (nytt id, ingen nollpunkt)
        // hoppades över och ankrades aldrig — utvecklingen hade aldrig gått att mäta.
        historyByIsin = mapOf("SE_B" to listOf(soldAt.toEpochDay() to 100.0, today.toEpochDay() to 110.0))
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_B"), 0.1))
        val watchId = startWatch(targetLevel = 5)
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val firstId = switchWatchRepo.watches.value.single().candidates.single().id
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            advanceUntilIdle()
            val readded = switchWatchRepo.watches.value.single().candidates.single()
            assertTrue(readded.id != firstId)
            assertEquals(100.0, readded.navAtStart!!, 0.0)
            assertEquals(soldAt.toEpochDay(), readded.navAtStartEpochDay)
            cancelAndIgnoreRemainingEvents()
        }

        // Historiken hämtades en gång; nollpunkten för den nya raden kom ur minnet.
        assertEquals(listOf("SE_B"), historyCalls)
    }

    /** Transaktionsläsningen förvalet gör — kastar som ett nätverksfel, eller räknar portföljläsningarna. */
    private fun preselectionTransactions(fail: () -> Boolean, loads: MutableList<Unit>? = null) = object : TransactionRepository by fakeTransactionRepo {
        override fun observeTransactions(): Flow<List<Transaction>> {
            loads?.add(Unit)
            return if (fail()) flow { throw java.io.IOException("ingen anslutning") } else flowOf(emptyList())
        }
    }

    private fun viewModelWithPreselectionTransactions(watchId: Long, transactions: TransactionRepository) = SwitchWatchViewModel(
        watchId,
        switchWatchRepo,
        fakePriceRepo,
        metadataRepo,
        fakeTransactionRepo,
        testTargetLevelPreselection(transactions, switchWatchRepo, riskProfile, fakePriceRepo),
        scheduler,
        preferences
    )

    @Test
    fun `ett fel i profilens forslag sparar ingen niva - forsok igen raknar om`() = runTest(dispatcher) {
        // Punkt 5: läsningen kan gå till nätet; ett fel fick tidigare krascha skärmen. Andra
        // granskningen, B: med riskprofil fick ett tillfälligt fel inte spara säljfondens nivå för gott.
        riskProfile = RiskProfile(targetAllocation = mapOf(3 to 0.6, 5 to 0.4))
        metadataRepo.metadataByIsin = mapOf("SE_SALJ" to metadata("SE_SALJ", risk = 4))
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_B"), 0.1))
        var offline = true
        val watchId = startWatch(targetLevel = null)
        val vm = viewModelWithPreselectionTransactions(watchId, preselectionTransactions(fail = { offline }))

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val failed = expectMostRecentItem()
            assertNull(failed.content.profileSuggestedLevel)
            assertNull(failed.content.profileGapPp)
            assertEquals(SwitchWatchEmptyReason.LOOKUP_FAILED, failed.content.emptyReason)
            assertNull(switchWatchRepo.watches.value.single().targetLevel)

            offline = false
            vm.onEvent(SwitchWatchEvent.RetryAutoFill)
            advanceUntilIdle()
            val retried = expectMostRecentItem()
            assertEquals(3, retried.content.profileSuggestedLevel)
            assertEquals(3, retried.content.targetLevel)
            assertEquals(listOf("SE_B"), retried.content.rows.map { it.isin })
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(metadataRepo.switchCandidateCalls.map { it.first } == listOf(3))
    }

    @Test
    fun `utan riskprofil sparas saljfondens niva som forut`() = runTest(dispatcher) {
        metadataRepo.metadataByIsin = mapOf("SE_SALJ" to metadata("SE_SALJ", risk = 4))
        val watchId = startWatch(targetLevel = null)

        val vm = viewModelWithPreselectionTransactions(watchId, preselectionTransactions(fail = { true }))
        settledState(vm)

        // Utan profil läses ingen portfölj — inget kan misslyckas.
        assertEquals(4, switchWatchRepo.watches.value.single().targetLevel)
    }

    @Test
    fun `ett tryck pa en niva ignoreras aldrig nar databasen har en annan`() = runTest(dispatcher) {
        // Andra granskningen, C: valet i minnet (3) jämfördes i stället för databasens värde.
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_B"), 0.1))
        val watchId = startWatch(targetLevel = 5, candidates = listOf(auto("SE_A", 0)))
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            advanceUntilIdle()
            switchWatchRepo.setTargetLevel(watchId, 5) // en annan väg skriver nivån
            advanceUntilIdle()
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(3, switchWatchRepo.watches.value.single().targetLevel)
    }

    @Test
    fun `ett nivaval fore forsta lasningen avbryts inte av skarmoppningens pafyllning`() = runTest(dispatcher) {
        // C: skärmöppningens påfyllning avbröt ett byte som ännu inte skrivit valet — trycket försvann.
        metadataRepo.switchCandidates = listOf(SwitchPlanCalc.Candidate(metadata("SE_B"), 0.1))
        val watchId = startWatch(targetLevel = 5)
        val vm = viewModel(watchId)

        vm.uiState.test {
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3)) // innan bevakningen ens lästs
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(3, switchWatchRepo.watches.value.single().targetLevel)
        assertEquals(listOf(3), metadataRepo.switchCandidateCalls.map { it.first })
        assertEquals(listOf("SE_B"), switchWatchRepo.watches.value.single().candidates.map { it.isin })
        assertEquals(1, scheduler.switchPlanScans)
    }

    @Test
    fun `en nollpunkt som inte gick att skriva skrivs vid nasta forsok`() = runTest(dispatcher) {
        // Andra granskningen, E: kandidaten markerades som ankrad före skrivningen — ett fel lämnade
        // den utan nollpunkt för resten av skärmens livstid.
        historyByIsin = mapOf("SE_B" to listOf(soldAt.toEpochDay() to 100.0, today.toEpochDay() to 110.0))
        val watchId = startWatch(targetLevel = 5, candidates = listOf(auto("SE_B", 0)))
        var failNext = true
        val flaky = object : SwitchWatchRepository by switchWatchRepo {
            override suspend fun setNavAtStart(watchId: Long, isin: String, nav: Double, epochDay: Long) {
                if (failNext) {
                    failNext = false
                    throw java.io.IOException("disken full")
                }
                switchWatchRepo.setNavAtStart(watchId, isin, nav, epochDay)
            }
        }
        val vm = SwitchWatchViewModel(
            watchId,
            flaky,
            fakePriceRepo,
            metadataRepo,
            fakeTransactionRepo,
            testTargetLevelPreselection(fakeTransactionRepo, flaky, riskProfile, fakePriceRepo),
            scheduler,
            preferences
        )

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertNull(switchWatchRepo.watches.value.single().candidates.single().navAtStart)
            vm.onEvent(SwitchWatchEvent.Refresh)
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(100.0, switchWatchRepo.watches.value.single().candidates.single().navAtStart!!, 0.0)
    }

    @Test
    fun `skarmoppningen laser portfoljen en gang for forslaget och forvalet`() = runTest(dispatcher) {
        // Punkt 6: profilens förslag och förvalet av en saknad nivå läste var sin portfölj, parallellt.
        riskProfile = RiskProfile(targetAllocation = mapOf(3 to 0.6, 5 to 0.4))
        val loads = mutableListOf<Unit>()
        val watchId = startWatch(targetLevel = null)

        val vm = viewModelWithPreselectionTransactions(watchId, preselectionTransactions(fail = { false }, loads = loads))
        val state = settledState(vm)

        assertEquals(1, loads.size)
        assertEquals(3, state.content.profileSuggestedLevel)
        assertEquals(3, switchWatchRepo.watches.value.single().targetLevel)
    }

    @Test
    fun `en kopplad bevakning med flyttad saljdag hamtar om historiken och ankras pa nya dagen`() = runTest(dispatcher) {
        // Sista granskningen, punkt 3: kopplingen till ett sälj från en annan dag nollar nollpunkten
        // (BYT-2). Kandidaten låg kvar som ankrad, och historiken i minnet nådde inte den nya dagen.
        val movedTo = soldAt.minusDays(20).toEpochDay()
        historyByIsin = mapOf("SE_B" to listOf(movedTo to 80.0, soldAt.toEpochDay() to 100.0, today.toEpochDay() to 110.0))
        val watchId = startWatch(targetLevel = 5, candidates = listOf(auto("SE_B", 0)))
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertEquals(100.0, switchWatchRepo.watches.value.single().candidates.single().navAtStart!!, 0.0)
            switchWatchRepo.linkSellTransaction(watchId, transactionId = 99, proceedsKr = 9_000.0, soldAtEpochDay = movedTo)
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        val candidate = switchWatchRepo.watches.value.single().candidates.single()
        assertEquals(80.0, candidate.navAtStart!!, 0.0)
        assertEquals(movedTo, candidate.navAtStartEpochDay)
        assertEquals(listOf("SE_B", "SE_B"), historyCalls)
    }

    @Test
    fun `en stangd bevakning byter varken niva eller filter`() = runTest(dispatcher) {
        val watchId = startWatch(targetLevel = 5, candidates = listOf(auto("SE_A", 0)))
        switchWatchRepo.close(watchId, SwitchWatchCloseReason.AVBRUTEN, today)
        val vm = viewModel(watchId)

        vm.uiState.test {
            awaitItem()
            advanceUntilIdle()
            assertFalse(expectMostRecentItem().canChangeSelection)
            vm.onEvent(SwitchWatchEvent.SelectTargetLevel(3))
            vm.onEvent(SwitchWatchEvent.IndexOnlyChanged(true))
            advanceUntilIdle()
            cancelAndIgnoreRemainingEvents()
        }

        val stored = switchWatchRepo.watches.value.single()
        assertEquals(5, stored.targetLevel)
        assertFalse(stored.indexOnly)
        assertEquals(listOf("SE_A"), stored.candidates.map { it.isin })
        assertTrue(metadataRepo.switchCandidateCalls.isEmpty())
        assertEquals(0, scheduler.switchPlanScans)
    }
}
