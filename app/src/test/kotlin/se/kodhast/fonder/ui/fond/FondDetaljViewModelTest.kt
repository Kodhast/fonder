package se.kodhast.fonder.ui.fond

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import app.cash.turbine.test
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSuggestionDismissalRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.SuggestionRecordRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCatalog
import se.kodhast.fonder.domain.model.FundFilterVocabulary
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.FundScreenQuery
import se.kodhast.fonder.domain.model.FundTag
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.DismissedPlanSource
import se.kodhast.fonder.domain.usecase.FeeComparisonCalc
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc
import se.kodhast.fonder.domain.usecase.InProgressSwitches
import se.kodhast.fonder.domain.usecase.ManualFee
import se.kodhast.fonder.domain.usecase.RecordTransaction
import se.kodhast.fonder.domain.usecase.SuggestionDismissals
import se.kodhast.fonder.domain.usecase.SwitchPlanCalc
import se.kodhast.fonder.testing.CountingDispatcher
import se.kodhast.fonder.testing.FailingUntilRetry
import se.kodhast.fonder.testing.TestDays
import se.kodhast.fonder.testing.awaitItemSkipping
import se.kodhast.fonder.testing.awaitRecoveryAfterRetry
import se.kodhast.fonder.testing.enableSwitchPlan
import se.kodhast.fonder.testing.price
import se.kodhast.fonder.testing.testFundMetadata
import se.kodhast.fonder.testing.testPreferences
import se.kodhast.fonder.testing.testTargetLevelPreselection
import se.kodhast.fonder.ui.navigation.TransactionFormKey
import se.kodhast.fonder.worker.FakeFundPriceRefreshScheduler

@OptIn(ExperimentalCoroutinesApi::class)
class FondDetaljViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var preferencesRepository: PreferencesRepository

    private val fund = Fund(fundId = "SHB0000442", name = "Fond A")
    private val funds = MutableStateFlow(listOf(fund))
    private val transactionsForFund = MutableStateFlow<List<Transaction>>(emptyList())

    /** Alla transaktioner (alla fonder) — [FundAnalysisCalc] behöver portföljvida holdings, issue #16. */
    private val allTransactions = MutableStateFlow<List<Transaction>>(emptyList())
    private val history = MutableStateFlow<List<FundPrice>>(emptyList())
    private val latestPricesFlow = MutableStateFlow<Map<String, FundPrice>>(emptyMap())
    private var latestPriceValue: FundPrice? = null
    private var refreshCalledFor: String? = null
    private var refreshSinceCall: Triple<String, String, LocalDate>? = null
    private var suggestIsinCalledWith: String? = null
    private var suggestIsinReturn: String? = null
    private var upsertedFund: Fund? = null
    private var capturedFromEpochDay: Long? = null
    private var needsBackfillCall: Pair<String, LocalDate>? = null
    private var needsBackfillResult = false

    private fun transaction(epochDay: Long) = Transaction(fundId = fund.fundId, type = TransactionType.KOP, epochDay = epochDay, shares = 1.0, pricePerShare = 100.0)

    // Skrivvägarna FondDetalj inte använder (ändra, rätta datum, radera, töm) går till den delade fake:n.
    private val fakeTransactionRepo = object : TransactionRepository by FakeTransactionRepository() {
        override fun observeFunds(): Flow<List<Fund>> = funds
        override suspend fun funds(): List<Fund> = funds.value
        override fun observeTransactions(): Flow<List<Transaction>> = allTransactions
        override suspend fun transactions(): List<Transaction> = allTransactions.value
        override fun observeTransactionsForFund(fundId: String): Flow<List<Transaction>> = transactionsForFund
        override suspend fun upsertFund(fund: Fund) {
            upsertedFund = fund
            funds.value = funds.value.map { if (it.fundId == fund.fundId) fund else it }
        }
        override suspend fun addTransaction(tx: Transaction): Long = 0
        override suspend fun setManualFeePercent(fundId: String, percent: Double?) {
            funds.value = funds.value.map { if (it.fundId == fundId) it.copy(manualFeePercent = percent) else it }
        }
    }

    private val fakePriceRepo = object : FundPriceRepository by FakeCachedPriceRepository() {
        override suspend fun latestPrice(fundId: String): FundPrice? = latestPriceValue
        override fun observeLatestPrices(fundIds: List<String>): Flow<Map<String, FundPrice>> = latestPricesFlow
        override suspend fun priceHistory(fundId: String, fromEpochDay: Long, toEpochDay: Long) = history.value
        override fun observePriceHistory(fundId: String, fromEpochDay: Long, toEpochDay: Long): Flow<List<FundPrice>> {
            capturedFromEpochDay = fromEpochDay
            return history
        }
        override suspend fun refresh(fundId: String, since: LocalDate?): Boolean {
            refreshCalledFor = fundId
            return true
        }
        override suspend fun refreshSince(fundId: String, isin: String, since: LocalDate): Boolean {
            refreshSinceCall = Triple(fundId, isin, since)
            return true
        }
        override suspend fun needsBackfill(fundId: String, since: LocalDate): Boolean {
            needsBackfillCall = fundId to since
            return needsBackfillResult
        }
        override suspend fun historyForIsin(isin: String, from: LocalDate, to: LocalDate): List<FundPrice> {
            historyForIsinCalls += isin
            return historyByIsin[isin].orEmpty()
        }
        override suspend fun suggestIsin(fundName: String): String? {
            suggestIsinCalledWith = fundName
            return suggestIsinReturn
        }
    }

    private var suggestCheaperAlternativesCall: Pair<String, Double>? = null
    private var suggestCheaperAlternativesReturn: List<FeeComparisonCalc.Alternative>? = emptyList()

    /** Kurshistorik per ISIN för jämförelsediagrammet (ANA-11), och räknaren som visar att den hämtas lazily. */
    private var historyByIsin: Map<String, List<FundPrice>> = emptyMap()
    private val historyForIsinCalls = mutableListOf<String>()

    private val fakeFundMetadataRepo = object : FakeFundMetadataRepository() {
        override suspend fun suggestCheaperAlternatives(isin: String, holdingValue: Double): List<FeeComparisonCalc.Alternative>? {
            suggestCheaperAlternativesCall = isin to holdingValue
            return suggestCheaperAlternativesReturn
        }
    }

    /**
     * Metadata per ISIN — fondens egen risknivå (UI-10) och bytesplanens uppslag (ANA-10). Samma
     * karta för `metadataFor` och `cachedMetadataFor`: testets metadata *är* cachen (de avstådda
     * raderna slås upp där).
     */
    private var metadataByIsin: Map<String, FundMetadata> by fakeFundMetadataRepo::metadataByIsin

    private val fakeSuggestionRecordRepo = object : SuggestionRecordRepository {
        val records = MutableStateFlow<List<SuggestionRecord>>(emptyList())
        override fun observeLatestBatch(): Flow<List<SuggestionRecord>> = records.map { list -> list.filter { it.kind == SuggestionKind.RISK_PLAN } }

        /** Nyast först, precis som DAO:ns `observeHistory` — ordningen är en del av kontraktet (issue #91). */
        override fun observeHistory(): Flow<List<SuggestionRecord>> = records.map { list ->
            list.sortedWith(
                compareByDescending<SuggestionRecord> { it.suggestedAtEpochDay }
                    .thenByDescending { it.batchEpochMillis }
                    .thenBy { it.planIndex }
            )
        }
        override suspend fun hasRecordedToday(sellIsin: String, buyIsin: String, epochDay: Long, kind: SuggestionKind): Boolean = false
        override suspend fun record(record: SuggestionRecord) {
            records.value = records.value + record
        }
        override suspend fun commitBatch(moves: List<SuggestionRecordRepository.BatchMove>, records: List<SuggestionRecord>) {}
        override suspend fun setFollowed(id: Long, followed: Boolean) {
            records.value = records.value.map { if (it.id == id) it.copy(followed = followed) else it }
        }
        override suspend fun prune(today: LocalDate) {}
    }

    private val fakeSwitchWatchRepo = FakeSwitchWatchRepository()
    private val fakeDismissalRepo = FakeSuggestionDismissalRepository()
    private val scheduler = FakeFundPriceRefreshScheduler()

    private fun viewModel(transactionRepo: TransactionRepository = fakeTransactionRepo) = FondDetaljViewModel(
        fund.fundId,
        transactionRepo,
        fakePriceRepo,
        fakeFundMetadataRepo,
        preferencesRepository,
        fakeSuggestionRecordRepo,
        fakeSwitchWatchRepo,
        RecordTransaction(
            fakeTransactionRepo,
            fakeSwitchWatchRepo,
            fakeSuggestionRecordRepo,
            fakeFundMetadataRepo,
            scheduler,
            testTargetLevelPreselection(fakeTransactionRepo, fakeSwitchWatchRepo)
        ),
        DismissedPlanSource(fakeSuggestionRecordRepo, fakeDismissalRepo, preferencesRepository, fakeFundMetadataRepo),
        InProgressSwitches(fakeSwitchWatchRepo, fakeSuggestionRecordRepo, preferencesRepository),
        computation
    )

    /** Beräkningsdispatchern – samma klocka som [dispatcher], men räknar att fondens data räknas där. */
    private val computation = CountingDispatcher(dispatcher)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        // Samma dispatcher som testet (se HemViewModelTest) — undviker en flaky Turbine-timeout
        // om DataStores egen skrivning annars kör på en frikopplad klocka.
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatcher + SupervisorJob()),
            produceFile = { tempFolder.newFile("fond_test.preferences_pb") }
        )
        preferencesRepository = testPreferences(dataStore).also { it.enableSwitchPlan() }
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `ett lasfel i databasen visas som fel i stallet for en tom fond (NFR-6)`() = runTest(dispatcher) {
        val failingRepo = object : TransactionRepository by fakeTransactionRepo {
            override fun observeTransactionsForFund(fundId: String): Flow<List<Transaction>> = flow { throw DataError.Database }
        }
        val vm = viewModel(failingRepo)
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertEquals(DataError.Database, state.error?.cause)
            assertFalse(state.isEmpty)
            assertNull(state.content.fundName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Forsok igen laser om fonden efter ett lasfel (NFR-6)`() = runTest(dispatcher) {
        val source = FailingUntilRetry()
        val flakyRepo = object : TransactionRepository by fakeTransactionRepo {
            override fun observeTransactionsForFund(fundId: String): Flow<List<Transaction>> = source.guard { fakeTransactionRepo.observeTransactionsForFund(fundId) }
        }
        val vm = viewModel(flakyRepo)
        vm.uiState.test {
            val state = awaitRecoveryAfterRetry(source, { vm.onEvent(FondDetaljEvent.Retry) }, { it.loading }, { it.error })
            assertEquals("Fond A", state.content.fundName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Forsok igen visar laddningen medan fonden lases om (NFR-6)`() = runTest(dispatcher) {
        var failing = true
        val released = MutableStateFlow(false)
        val slowRepo = object : TransactionRepository by fakeTransactionRepo {
            override fun observeTransactionsForFund(fundId: String): Flow<List<Transaction>> = flow {
                if (failing) throw DataError.Database
                // Omläsningen står still tills testet släpper den – laddningsläget hinner alltid synas.
                released.first { it }
                emitAll(fakeTransactionRepo.observeTransactionsForFund(fundId))
            }
        }
        val vm = viewModel(slowRepo)
        vm.uiState.test {
            var state = awaitItemSkipping { it.error == null }

            failing = false
            vm.onEvent(FondDetaljEvent.Retry)
            assertTrue("ramen ska visa laddningen, inte det gamla felet", awaitItem().loading)

            released.value = true
            state = awaitItem()
            while (state.loading) state = awaitItem()
            assertNull(state.error)
            assertEquals("Fond A", state.content.fundName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en fond som inte finns langre sags ut utan Forsok igen (NFR-6)`() = runTest(dispatcher) {
        funds.value = emptyList()
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertEquals(DataError.NotFound, state.error?.cause)
            assertFalse(state.error!!.retryable)
            assertFalse(state.isEmpty)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `tomt tillstand nar ingen kurshistorik finns`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertTrue(state.isEmpty)
            assertEquals("Fond A", state.content.fundName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `fondens data raknas pa berakningsdispatchern, inte pa huvudtraden`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            val state = awaitItemSkipping { it.loading }
            assertEquals("Fond A", state.content.fundName)
            assertTrue("fondens data räknades på huvudtråden", computation.dispatches > 0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `visar kurshistorik sorterad fallande pa datum`() = runTest(dispatcher) {
        // Inom diagrammets ettårsfönster för en fond utan köp (issue #214 — diagrammet klipps,
        // snittet och analysen räknas på den längre historiken).
        val today = LocalDate.now().toEpochDay()
        latestPriceValue = FundPrice(fundId = fund.fundId, epochDay = today, nav = 145.0, currency = "SEK")
        history.value = listOf(
            FundPrice(fundId = fund.fundId, epochDay = today - 100, nav = 140.0, currency = "SEK"),
            FundPrice(fundId = fund.fundId, epochDay = today, nav = 145.0, currency = "SEK")
        )

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertEquals(listOf(today, today - 100), state.content.prices.map { it.epochDay })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `levererar 200-dagarssnittet ur hela historiken, och inget nar historiken ar for kort (ANA-14)`() = runTest(dispatcher) {
        // 400 dagars kurser fram till i dag, osorterade som från en cache: snittet börjar dag 290
        // (första dagen med ett helt fönster bakom sig) och ligger i stigande ordning. Dagarna
        // räknas från `start` så att den sista är i dag och allt ryms i analyshistoriken.
        val start = LocalDate.now().toEpochDay() - 400
        history.value = (0L..400L).reversed().map { FundPrice(fundId = fund.fundId, epochDay = start + it, nav = 100.0 + it, currency = "SEK") }
        // Köpt dag 200: diagrammet visar dag 200 … 400, men snittet räknas ur hela historiken.
        transactionsForFund.value = listOf(transaction(epochDay = start + 200))

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertEquals((290L..400L).map { start + it }, state.content.movingAverage.map { it.first })
            // Dag 400: medel av dag 110 … 400 → NAV 210 … 500 = 355.
            assertEquals(355.0, state.content.movingAverage.last().second, 1e-9)
            assertEquals(201, state.content.prices.size)

            history.value = history.value.filter { it.epochDay >= start + 200 }
            do state = awaitItem() while (state.content.movingAverage.isNotEmpty())
            assertEquals(201, state.content.prices.size)
            assertEquals(emptyList<Pair<Long, Double>>(), state.content.movingAverage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `purchaseEpochDays innehaller bara kop, inte salj, utan dubbletter`() = runTest(dispatcher) {
        val sell = Transaction(fundId = fund.fundId, type = TransactionType.SALJ, epochDay = 250, shares = 1.0, pricePerShare = 100.0)
        transactionsForFund.value = listOf(
            transaction(epochDay = 100),
            transaction(epochDay = 100),
            transaction(epochDay = 200),
            sell
        )

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertEquals(listOf(100L, 200L), state.content.purchaseEpochDays.sorted())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `triggar engangsuppdatering nar ingen kurs ar cachad`() = runTest(dispatcher) {
        viewModel()
        advanceUntilIdle()
        assertEquals(fund.fundId, refreshCalledFor)
    }

    @Test
    fun `backfillar fond utan isin trots aktuell kurs nar cachen inte nar analysens horisont`() = runTest(dispatcher) {
        // Issue #214: S2/snittlinjen ska inte behöva vänta på bakgrundsjobbet.
        val days = TestDays()
        latestPriceValue = FundPrice(fundId = fund.fundId, epochDay = days.today.toEpochDay(), nav = 140.0, currency = "SEK")
        val purchase = days.today.minusDays(91)
        transactionsForFund.value = listOf(transaction(epochDay = purchase.toEpochDay()))
        needsBackfillResult = true

        viewModel()
        advanceUntilIdle()

        assertEquals(fund.fundId, refreshCalledFor)
        days.assertForTestDay(needsBackfillCall) { fund.fundId to FundAnalysisCalc.analysisHistoryStart(purchase, it) }
    }

    @Test
    fun `triggar inte uppdatering nar kursen redan ar aktuell`() = runTest(dispatcher) {
        // Gaten är den delade staleness-regeln (TP-17), inte längre "bara om cachen är tom":
        // en fond med en gammal cachad kurs ska uppdateras när man öppnar den (issue #37).
        latestPriceValue = FundPrice(fundId = fund.fundId, epochDay = LocalDate.now().toEpochDay(), nav = 140.0, currency = "SEK")
        viewModel()
        advanceUntilIdle()
        assertEquals(null, refreshCalledFor)
    }

    @Test
    fun `triggar uppdatering nar den cachade kursen ar inaktuell`() = runTest(dispatcher) {
        latestPriceValue = FundPrice(fundId = fund.fundId, epochDay = LocalDate.now().minusDays(10).toEpochDay(), nav = 140.0, currency = "SEK")
        viewModel()
        advanceUntilIdle()
        assertEquals(fund.fundId, refreshCalledFor)
    }

    @Test
    fun `hamtar historik sedan forsta kopet via ISIN nar fonden har ett`() = runTest(dispatcher) {
        val fundWithIsin = fund.copy(isin = "SE0004297927")
        funds.value = listOf(fundWithIsin)
        transactionsForFund.value = listOf(transaction(epochDay = 100), transaction(epochDay = 50))

        viewModel()
        advanceUntilIdle()

        assertEquals(Triple(fund.fundId, "SE0004297927", LocalDate.ofEpochDay(50)), refreshSinceCall)
        assertEquals(null, refreshCalledFor)
    }

    @Test
    fun `vidgar visad kurshistorik till forsta kopet, inte bara ett ar tillbaka`() = runTest(dispatcher) {
        transactionsForFund.value = listOf(transaction(epochDay = 50))

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(50L, capturedFromEpochDay)
    }

    @Test
    fun `foreslar isin nar fonden saknar det`() = runTest(dispatcher) {
        suggestIsinReturn = "SE0004297927"

        val vm = viewModel()
        advanceUntilIdle()
        assertEquals("Fond A", suggestIsinCalledWith)

        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertEquals("SE0004297927", state.content.suggestedIsin)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `foreslar inget isin nar fonden redan har ett`() = runTest(dispatcher) {
        funds.value = listOf(fund.copy(isin = "SE0004297927"))
        viewModel()
        advanceUntilIdle()
        assertEquals(null, suggestIsinCalledWith)
    }

    @Test
    fun `onIsinConfirmed sparar isin normaliserat och hamtar historik direkt`() = runTest(dispatcher) {
        transactionsForFund.value = listOf(transaction(epochDay = 50))
        val vm = viewModel()
        advanceUntilIdle()

        vm.onEvent(FondDetaljEvent.IsinConfirmed(" se0004297927 "))
        advanceUntilIdle()

        assertEquals("SE0004297927", upsertedFund?.isin)
        assertEquals(Triple(fund.fundId, "SE0004297927", LocalDate.ofEpochDay(50)), refreshSinceCall)
    }

    @Test
    fun `onIsinConfirmed med tomt varde gor ingenting`() = runTest(dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()

        vm.onEvent(FondDetaljEvent.IsinConfirmed("   "))
        advanceUntilIdle()

        assertNull(upsertedFund)
    }

    @Test
    fun `bygger analys for ett kvarvarande innehav`() = runTest(dispatcher) {
        val today = LocalDate.now()
        val tx = Transaction(fundId = fund.fundId, type = TransactionType.KOP, epochDay = today.minusYears(2).toEpochDay(), shares = 10.0, pricePerShare = 100.0)
        transactionsForFund.value = listOf(tx)
        allTransactions.value = listOf(tx)
        // Flat kurshistorik varannan vecka i två år — inga signaler ska triggas.
        history.value = (0..730L step 14).map { daysAgo -> price(fund, today.minusDays(daysAgo), 100.0) }
        latestPricesFlow.value = mapOf(fund.fundId to price(fund, today, 100.0))

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertEquals(FundAnalysisCalc.SignalLevel.GRON, state.content.analysis?.status)
            org.junit.Assert.assertNotNull(state.content.analysis?.trend) // S2 räknas (historiken når 290 dagar)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `fond kopt for tre manader sedan far S2 och snittlinje ur langre historik, medan diagram och kronor utgar fran kopet`() = runTest(dispatcher) {
        // Issue #214: kurshistorik två år bakåt men köpet bara 91 dagar sedan. Kursen är platt
        // (180) före dag 200, så "1 år" inte beror på om ViewModeln räknar med dagen efter.
        val days = TestDays()
        val today = days.today
        val purchase = today.minusDays(91)
        fun nav(daysAgo: Long) = if (daysAgo >= 200) 180.0 else 200.0 - daysAgo * 0.1
        funds.value = listOf(fund.copy(isin = "SE0004297927"))
        val tx = Transaction(fundId = fund.fundId, type = TransactionType.KOP, epochDay = purchase.toEpochDay(), shares = 10.0, pricePerShare = nav(91))
        transactionsForFund.value = listOf(tx)
        allTransactions.value = listOf(tx)
        history.value = (0..730L).map { daysAgo -> price(fund, today.minusDays(daysAgo), nav(daysAgo)) }
        latestPricesFlow.value = mapOf(fund.fundId to price(fund, today, nav(0)))

        val vm = viewModel()
        vm.uiState.test {
            val content = awaitItemSkipping { it.loading || it.content.analysis == null }.content
            val analysis = content.analysis!!
            // Signalerna och snittlinjen handlar om fondens kurs: S2 räknas, linjen finns och
            // täcker diagrammet från dess första punkt (köpdagen).
            org.junit.Assert.assertNotNull(analysis.trend)
            org.junit.Assert.assertNotNull(analysis.distanceFromHigh)
            assertTrue(content.movingAverage.isNotEmpty())
            assertTrue(content.movingAverage.first().first <= purchase.toEpochDay())
            // Diagrammet (och jämförelsen) visar fortsatt bara tiden sedan köpet, "Allt" förankrad i köpet (TP-12).
            assertEquals(purchase.toEpochDay(), content.prices.minOf { it.epochDay })
            // Periodprocenten är fondens kurs, kronorna bara andelarna som ägts – från köpet (ANA-1, #193).
            val oneYear = analysis.keyFigures.periodReturns.first { it.period == FundAnalysisCalc.Period.ETT_AR }
            val sincePurchase = analysis.keyFigures.periodReturns.first { it.period == FundAnalysisCalc.Period.SEDAN_KOP }
            assertEquals((nav(0) - nav(365)) / nav(365), oneYear.fraction!!, 1e-9)
            assertEquals(10.0 * (nav(0) - nav(91)), oneYear.amount!!, 1e-6)
            assertEquals((nav(0) - nav(91)) / nav(91), sincePurchase.fraction!!, 1e-9)
            assertEquals(10.0 * (nav(0) - nav(91)), sincePurchase.amount!!, 1e-6)
            assertEquals(nav(91), analysis.keyFigures.gavPerShare, 1e-9)
            assertEquals(purchase.toEpochDay(), content.firstPurchaseEpochDay)
            cancelAndIgnoreRemainingEvents()
        }
        // Läsning och hämtning har samma horisont: tre år bakåt, inte köpet.
        days.assertForTestDay(capturedFromEpochDay) { FundAnalysisCalc.analysisHistoryStart(purchase, it).toEpochDay() }
        days.assertForTestDay(refreshSinceCall) { Triple(fund.fundId, "SE0004297927", FundAnalysisCalc.analysisHistoryStart(purchase, it)) }
    }

    @Test
    fun `bevakad fond med isin men utan kop hamtar analyshistoriken via ISIN`() = runTest(dispatcher) {
        // Tidigare bara ett kort färskt fönster — då fick en bevakad fond aldrig en hel snittlinje (issue #214).
        val days = TestDays()
        funds.value = listOf(fund.copy(isin = "SE0004297927"))

        viewModel()
        advanceUntilIdle()

        days.assertForTestDay(refreshSinceCall) { Triple(fund.fundId, "SE0004297927", FundAnalysisCalc.analysisHistoryStart(null, it)) }
        assertEquals(null, refreshCalledFor)
    }

    @Test
    fun `analys ar null om fonden ar helt avsald`() = runTest(dispatcher) {
        val today = LocalDate.now()
        val buy = Transaction(fundId = fund.fundId, type = TransactionType.KOP, epochDay = today.minusYears(1).toEpochDay(), shares = 10.0, pricePerShare = 100.0)
        val sell = Transaction(fundId = fund.fundId, type = TransactionType.SALJ, epochDay = today.minusMonths(1).toEpochDay(), shares = 10.0, pricePerShare = 110.0)
        transactionsForFund.value = listOf(buy, sell)
        allTransactions.value = listOf(buy, sell)
        history.value = listOf(price(fund, today, 110.0))
        latestPricesFlow.value = mapOf(fund.fundId to price(fund, today, 110.0))

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertNull(state.content.analysis)
            // Helt avsåld fond är inget innehav längre — inget första köp/inköpsvärde att visa (POR-6).
            assertNull(state.content.firstPurchaseEpochDay)
            assertNull(state.content.netInvested)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `visar forsta kop och inkopsvarde for ett kvarvarande innehav (POR-6)`() = runTest(dispatcher) {
        val today = LocalDate.now()
        val tx = Transaction(fundId = fund.fundId, type = TransactionType.KOP, epochDay = today.minusYears(1).toEpochDay(), shares = 10.0, pricePerShare = 100.0)
        transactionsForFund.value = listOf(tx)
        allTransactions.value = listOf(tx)
        history.value = listOf(price(fund, today, 100.0))
        latestPricesFlow.value = mapOf(fund.fundId to price(fund, today, 100.0))

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertEquals(today.minusYears(1).toEpochDay(), state.content.firstPurchaseEpochDay)
            assertEquals(1000.0, state.content.netInvested)
            // Innehavskortets värde och "värde per <datum>" (ANA-10): kursen innehavet värderats med.
            assertEquals(1000.0, state.content.holdingValue)
            assertEquals(today.toEpochDay(), state.content.holdingNavEpochDay)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Billigare alternativ (ANA-9, issue #59) ---

    private fun setUpHolding(isin: String? = "SE0004297927") {
        funds.value = listOf(if (isin != null) fund.copy(isin = isin) else fund)
        val today = LocalDate.now()
        val tx = Transaction(fundId = fund.fundId, type = TransactionType.KOP, epochDay = today.minusYears(1).toEpochDay(), shares = 10.0, pricePerShare = 100.0)
        transactionsForFund.value = listOf(tx)
        allTransactions.value = listOf(tx)
        history.value = listOf(price(fund, today, 120.0))
        latestPricesFlow.value = mapOf(fund.fundId to price(fund, today, 120.0))
    }

    @Test
    fun `feeComparison kommer aven nar kurserna landar forst efter forsta tillstandet`() = runTest(dispatcher) {
        // Regression (issue #75): jobbet låste på `first { !it.loading }`. För ett innehav vars
        // kurscache ännu var tom var analysen null just då, jobbet gav upp för gott — och
        // ANA-9-kortet dök aldrig upp trots att refreshSince i samma init fyllde cachen strax
        // efter. Här seedas innehavet *utan* kurser, som i verkligheten vid en nyimport.
        val today = LocalDate.now()
        funds.value = listOf(fund.copy(isin = "SE0004297927"))
        val tx = Transaction(fundId = fund.fundId, type = TransactionType.KOP, epochDay = today.minusYears(1).toEpochDay(), shares = 10.0, pricePerShare = 100.0)
        transactionsForFund.value = listOf(tx)
        allTransactions.value = listOf(tx)

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertNull("Utan kurser finns ingen analys ännu", state.content.analysis)
            assertNull(state.feeComparison)

            // Kurserna landar (motsvarar att refreshSince fyllt cachen).
            history.value = listOf(price(fund, today, 120.0))
            latestPricesFlow.value = mapOf(fund.fundId to price(fund, today, 120.0))

            state = awaitItem()
            while (state.feeComparison == null || state.feeComparison is FeeComparisonUiState.Loading) state = awaitItem()

            assertEquals(FeeComparisonUiState.NoCheaperAlternative, state.feeComparison)
            assertEquals("SE0004297927", suggestCheaperAlternativesCall?.first)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `feeComparison forblir null om fonden inte ar ett kvarvarande innehav`() = runTest(dispatcher) {
        // Inga transaktioner — inget innehav, inget kort ska visas alls (skiljs från "Unavailable").
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertNull(state.content.analysis)
            assertNull(state.feeComparison)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
        assertNull("Inget uppslag ska göras för en fond som inte är ett innehav", suggestCheaperAlternativesCall)
    }

    @Test
    fun `feeComparison blir Unavailable direkt om innehavet saknar isin`() = runTest(dispatcher) {
        setUpHolding(isin = null)

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            assertTrue(state.content.analysis != null)
            while (state.feeComparison == null) state = awaitItem()
            assertEquals(FeeComparisonUiState.Unavailable, state.feeComparison)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
        assertNull("Utan ISIN ska repositoryt aldrig anropas", suggestCheaperAlternativesCall)
    }

    @Test
    fun `feeComparison anropar suggestCheaperAlternatives med ratt isin och innehavsvarde`() = runTest(dispatcher) {
        setUpHolding(isin = "SE0004297927")

        viewModel()
        advanceUntilIdle()

        // 10 andelar × 120 kr senaste NAV = 1200 kr innehavsvärde.
        assertEquals("SE0004297927" to 1200.0, suggestCheaperAlternativesCall)
    }

    @Test
    fun `feeComparison blir Found med alternativen fran repositoryt`() = runTest(dispatcher) {
        setUpHolding()
        val alternative = FeeComparisonCalc.Alternative(
            candidate = testFundMetadata(isin = "SE0000581434", name = "Länsförsäkringar Sverige Index", orderbookId = "12345", totalFee = 0.21, managementFee = 0.2, category = "Sverige", fundType = "EQUITY_FUND", companyName = "Länsförsäkringar", indexFund = true),
            candidateFeePercent = 0.21,
            annualSavingsKr = 1560.0
        )
        suggestCheaperAlternativesReturn = listOf(alternative)

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            while (state.feeComparison == null || state.feeComparison is FeeComparisonUiState.Loading) state = awaitItem()
            val found = state.feeComparison as FeeComparisonUiState.Found
            assertEquals(listOf(alternative), found.alternatives)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `feeComparison blir NoCheaperAlternative nar listan ar tom`() = runTest(dispatcher) {
        setUpHolding()
        suggestCheaperAlternativesReturn = emptyList()

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            while (state.feeComparison == null || state.feeComparison is FeeComparisonUiState.Loading) state = awaitItem()
            assertEquals(FeeComparisonUiState.NoCheaperAlternative, state.feeComparison)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `feeComparison blir Unavailable nar repositoryt inte kan jamfora fonden`() = runTest(dispatcher) {
        setUpHolding()
        suggestCheaperAlternativesReturn = null

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            while (state.feeComparison == null || state.feeComparison is FeeComparisonUiState.Loading) state = awaitItem()
            assertEquals(FeeComparisonUiState.Unavailable, state.feeComparison)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `feeComparison raknas om nar banken byts och visar banken resultatet galler (SET-13)`() = runTest(dispatcher) {
        setUpHolding()
        suggestCheaperAlternativesReturn = listOf(cheaperAlternative("SE0000581434", "Fond B"))

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            while (state.feeComparison !is FeeComparisonUiState.Found) state = awaitItem()
            assertEquals(TradingPlatform.HANDELSBANKEN, state.tradingPlatform)

            suggestCheaperAlternativesReturn = emptyList()
            preferencesRepository.setTradingPlatform(TradingPlatform.AVANZA)
            while (state.feeComparison != FeeComparisonUiState.NoCheaperAlternative) {
                state = awaitItem()
                // Den gamla bankens resultat visas aldrig med den nya bankens namn.
                if (state.tradingPlatform == TradingPlatform.AVANZA) assertFalse(state.feeComparison is FeeComparisonUiState.Found)
            }
            assertEquals(TradingPlatform.AVANZA, state.tradingPlatform)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Bytesbeslutet på fondkortet (ANA-10/ANA-11/UI-10, issue #85) ---

    private fun metadata(isin: String, name: String, risk: Int?, fee: Double?) = testFundMetadata(isin = isin, name = name, orderbookId = "ob-$isin", totalFee = fee, managementFee = fee, category = "Sverige", fundType = "EQUITY_FUND", companyName = "Bolaget", risk = risk, indexFund = true, tags = emptyList<FundTag>())

    /** Seedar ett innehav med ISIN, en ISK/KF-kontotyp och en färsk inspelad bytesplan. */
    private suspend fun setUpSwitchPlan(
        followed: Boolean? = null,
        suggestedAtEpochDay: Long = LocalDate.now().toEpochDay(),
        accountType: AccountType = AccountType.ISK_KF
    ) {
        setUpHolding(isin = "SE0004297927")
        metadataByIsin = mapOf(
            "SE0004297927" to metadata("SE0004297927", "Fond A", risk = 5, fee = 1.2),
            "SE0000581434" to metadata("SE0000581434", "Fond B", risk = 4, fee = 0.4)
        )
        preferencesRepository.setAccountType(accountType)
        fakeSuggestionRecordRepo.records.value = listOf(
            SuggestionRecord(
                id = 7, suggestedAtEpochDay = suggestedAtEpochDay, planIndex = 0,
                sellIsin = "SE0004297927", buyIsin = "SE0000581434",
                sellNavAtSuggestion = 120.0, buyNavAtSuggestion = 90.0,
                switchValueKr = 4000.0, followed = followed
            )
        )
    }

    @Test
    fun `visar fondens egen risknniva ur metadatan`() = runTest(dispatcher) {
        setUpHolding(isin = "SE0004297927")
        metadataByIsin = mapOf("SE0004297927" to metadata("SE0004297927", "Fond A", risk = 6, fee = 1.2))

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.riskLevel == null }
            assertEquals(6, state.riskLevel)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `risknniva forblir null nar metadatan inte kanner fonden`() = runTest(dispatcher) {
        setUpHolding(isin = "SE0004297927")
        metadataByIsin = emptyMap()

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            advanceUntilIdle()
            assertNull("Okänd risk ska aldrig gissas (ANA-4)", state.riskLevel)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `visar bytesplanens forslag som ror fonden`() = runTest(dispatcher) {
        setUpSwitchPlan()

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.switchPlan.isEmpty() }

            val suggestion = state.switchPlan.single()
            assertEquals(0, suggestion.planIndex)
            assertEquals("Fond B", suggestion.buyFundName)
            assertEquals(5, suggestion.fromLevel)
            assertEquals(4, suggestion.toLevel)
            assertEquals(4000.0, suggestion.switchValueKr)
            // Rådets "steg 1 av 1" (ANA-10): hela planens längd.
            assertEquals(1, state.planSize)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `med en malportfolj visas varken planforslag eller billigare alternativ - bara ett pagaende byte`() = runTest(dispatcher) {
        // SET-12/ANA-10: samma som Beslut (NAV-9) – med ett mål ges inga bytesråd, men ett sålt byte står kvar.
        setUpSwitchPlan()
        suggestCheaperAlternativesReturn = listOf(
            FeeComparisonCalc.Alternative(
                candidate = testFundMetadata(isin = "SE0000581434", name = "Fond B", orderbookId = "12345", totalFee = 0.21, managementFee = 0.2, category = "Sverige", fundType = "EQUITY_FUND", companyName = "Bolag", indexFund = true),
                candidateFeePercent = 0.21,
                annualSavingsKr = 1560.0
            )
        )
        preferencesRepository.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("F1", 1.0))))

        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.loading }
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertTrue(state.switchPlan.isEmpty())
            assertNull(state.feeComparison)
            // Rådet säger varför – aldrig "Behåll fonden" eller inget kort (ANA-4).
            assertEquals(FundAdvice.None(NoAdviceReason.TARGET), state.fundAdvice())

            // Ett pågående byte ur planen (BYT-1) står kvar, som på Beslut.
            fakeSwitchWatchRepo.start(
                SwitchWatch(sellIsin = "SE0004297927", sellFundName = "Fond A", soldAtEpochDay = LocalDate.now().toEpochDay(), sellTransactionId = 3, sourceRecordId = 7)
            )
            val withWatch = awaitItemSkipping { it.switchPlan.isEmpty() }
            assertTrue(withWatch.switchPlan.single().inProgress)
            assertNull(withWatch.feeComparison)
            assertTrue(withWatch.hasTarget)
            assertEquals(FundAdvice.None(NoAdviceReason.FOLLOWED), withWatch.fundAdvice())
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
        // Jämförelsen startas inte ens – den hade bara kostat nätverk för ett resultat som inte visas.
        assertNull(suggestCheaperAlternativesCall)
    }

    @Test
    fun `med en malportfolj raknas inga avstadda forslag`() = runTest(dispatcher) {
        // SET-12/NAV-9: Beslut visar inga avstådda förslag med ett mål – fondkortet säger inte "1 avstått förslag".
        setUpSwitchPlan()
        fakeDismissalRepo.dismiss("SE0004297927", "SE0000581434", SuggestionKind.RISK_PLAN, LocalDate.now())
        preferencesRepository.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("F1", 1.0))))

        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.loading }
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertTrue(state.hasTarget)
            assertEquals(0, state.dismissedPlanCount)
            assertEquals(0, state.dismissedCount)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `med bytesforslagen av visas inga planforslag eller avstadda men billigare alternativ star kvar`() = runTest(dispatcher) {
        // SET-14 (#352): reglaget av döljer bara bytesplanen mot riskprofilen – billigare alternativ är kvar.
        setUpSwitchPlan()
        fakeDismissalRepo.dismiss("SE0004297927", "SE0000581434", SuggestionKind.RISK_PLAN, LocalDate.now())
        suggestCheaperAlternativesReturn = listOf(
            FeeComparisonCalc.Alternative(
                candidate = testFundMetadata(isin = "SE0000581434", name = "Fond B", orderbookId = "12345", totalFee = 0.21, managementFee = 0.2, category = "Sverige", fundType = "EQUITY_FUND", companyName = "Bolag", indexFund = true),
                candidateFeePercent = 0.21,
                annualSavingsKr = 1560.0
            )
        )
        preferencesRepository.setSwitchPlanEnabled(false)

        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.loading }
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertTrue(state.switchPlan.isEmpty())
            assertEquals(0, state.dismissedPlanCount)
            assertFalse(state.hasTarget)
            assertNotNull(state.feeComparison)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `visar ingen bytesplan utan ISK eller KF`() = runTest(dispatcher) {
        setUpSwitchPlan(accountType = AccountType.DEPA_AF)

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            advanceUntilIdle()
            assertTrue("SET-4-gaten gäller även på fondkortet", state.switchPlan.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `depa visar skatten pa ett byte i stallet for en plan (ANA-15)`() = runTest(dispatcher) {
        setUpHolding(isin = "SE0004297927")
        preferencesRepository.setAccountType(AccountType.DEPA_AF)

        viewModel().uiState.test {
            val state = awaitItemSkipping { it.loading || it.switchTax == null }
            val switchTax = state.switchTax!!
            // 10 andelar à 100 kr, värda 1 200 kr: python tools/fondmatte/fondmatte.py depa --value 1200 --cost 1000
            //   → switch.gain 200, tax_all 60, per_amount 499.99999999999994
            assertEquals(200.0, switchTax.gain, 1e-9)
            assertEquals(60.0, switchTax.taxAll, 1e-9)
            assertEquals(499.99999999999994, switchTax.taxPerExampleAmount, 1e-9)
            assertTrue(state.depa)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `isk visar ingen skatt pa ett byte (ANA-15)`() = runTest(dispatcher) {
        setUpSwitchPlan()

        viewModel().uiState.test {
            val state = awaitItemSkipping { it.switchPlan.isEmpty() }
            assertNull(state.switchTax)
            assertFalse(state.depa)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `visar ingen bytesplan nar den inspelade planen ar for gammal`() = runTest(dispatcher) {
        // Äldre än SwitchPlanCalc.PLAN_TTL_DAYS — ett gammalt råd ska försvinna, inte ligga kvar.
        setUpSwitchPlan(suggestedAtEpochDay = LocalDate.now().minusDays(SwitchPlanCalc.PLAN_TTL_DAYS + 1).toEpochDay())

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            advanceUntilIdle()
            assertTrue(state.switchPlan.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `visar inte bytesforslag som handlar om andra fonder`() = runTest(dispatcher) {
        setUpHolding(isin = "SE0004297927")
        metadataByIsin = mapOf(
            "SE0004297927" to metadata("SE0004297927", "Fond A", risk = 5, fee = 1.2),
            "SE0000581434" to metadata("SE0000581434", "Fond B", risk = 4, fee = 0.4),
            "SE0009778954" to metadata("SE0009778954", "Fond C", risk = 3, fee = 0.3)
        )
        preferencesRepository.setAccountType(AccountType.ISK_KF)
        fakeSuggestionRecordRepo.records.value = listOf(
            SuggestionRecord(
                id = 9,
                suggestedAtEpochDay = LocalDate.now().toEpochDay(),
                planIndex = 0,
                sellIsin = "SE0000581434",
                buyIsin = "SE0009778954",
                sellNavAtSuggestion = 90.0,
                buyNavAtSuggestion = 80.0,
                switchValueKr = 1000.0
            )
        )

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            advanceUntilIdle()
            assertTrue("Planen nämner inte den öppnade fonden", state.switchPlan.isEmpty())
            // Planens längd räknas på hela planen, också när ingen rad rör fonden – "steg k av n" (ANA-10).
            assertEquals(1, vm.uiState.value.planSize)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `hamtar kandidatens kurshistorik forst nar forslaget falls ut, och bara en gang`() = runTest(dispatcher) {
        setUpHolding(isin = "SE0004297927")
        historyByIsin = mapOf(
            "SE0000581434" to listOf(
                FundPrice(fundId = "SE0000581434", epochDay = 200, nav = 110.0),
                FundPrice(fundId = "SE0000581434", epochDay = 100, nav = 100.0)
            )
        )

        val vm = viewModel()
        // Tillståndet måste kollektas: uiState delas med WhileSubscribed, så utan en aktiv
        // prenumerant körs uppströmsflödet aldrig och `value` stannar på initialtillståndet.
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }
            advanceUntilIdle()
            assertTrue("Ingen hämtning innan något fällts ut", historyForIsinCalls.isEmpty())

            vm.onEvent(FondDetaljEvent.SuggestionExpanded("SE0000581434"))
            advanceUntilIdle()
            vm.onEvent(FondDetaljEvent.SuggestionExpanded("SE0000581434"))
            advanceUntilIdle()

            assertEquals(listOf("SE0000581434"), historyForIsinCalls)
            val comparison = vm.uiState.value.comparisons["SE0000581434"]
            assertEquals(listOf(100L to 100.0, 200L to 110.0), (comparison as ComparisonUiState.Ready).points)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `kandidat utan hamtbar historik markeras som ojamforbar`() = runTest(dispatcher) {
        setUpHolding(isin = "SE0004297927")
        historyByIsin = emptyMap()

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.loading }

            vm.onEvent(FondDetaljEvent.SuggestionExpanded("SE0000581434"))
            advanceUntilIdle()

            assertEquals(ComparisonUiState.Unavailable, vm.uiState.value.comparisons["SE0000581434"])
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    // --- Kvittering av avgiftsbytet (ANA-9/SET-5, issue #91) ---

    /** Seedar ett innehav med ISIN och en inspelad FEE-rad för kandidaten [buyIsin]. */
    private suspend fun setUpRecordedFeeSwitch(
        buyIsin: String = "SE0000581434",
        followed: Boolean? = null,
        suggestedAtEpochDay: Long = LocalDate.now().toEpochDay(),
        id: Long = 21
    ) {
        setUpHolding(isin = "SE0004297927")
        fakeSuggestionRecordRepo.records.value = fakeSuggestionRecordRepo.records.value + SuggestionRecord(
            id = id, suggestedAtEpochDay = suggestedAtEpochDay, planIndex = 0,
            sellIsin = "SE0004297927", buyIsin = buyIsin,
            sellNavAtSuggestion = 120.0, buyNavAtSuggestion = 90.0,
            switchValueKr = 10_000.0, followed = followed, kind = SuggestionKind.FEE
        )
    }

    @Test
    fun `inspelat avgiftsbyte exponeras med sitt rad-id och sin kvittering`() = runTest(dispatcher) {
        setUpRecordedFeeSwitch(followed = true)

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.recordedFeeSwitches.isEmpty() }

            val recorded = state.recordedFeeSwitches.getValue("SE0000581434")
            assertEquals(21L, recorded.recordId)
            assertTrue(recorded.followed)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `alternativ utan inspelad rad saknas i kartan — ingen kryssruta som inte skriver nagonstans`() = runTest(dispatcher) {
        // Listan räknas om live vid varje skärmöppning, raden skrivs av bakgrundsskanningen.
        // Ett alternativ som just dykt upp har alltså inget att kvittera mot ännu.
        setUpRecordedFeeSwitch(buyIsin = "SE0009778954")

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.recordedFeeSwitches.isEmpty() }

            assertNull(state.recordedFeeSwitches["SE0000581434"])
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `planens rader hamnar aldrig bland avgiftsbytena`() = runTest(dispatcher) {
        // De två sorterna mäts var för sig; skulle en riskplansrad räknas som ett avgiftsbyte
        // hade kvitteringen på avgiftsraden skrivit mot fel rad i facit.
        setUpSwitchPlan()

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.switchPlan.isEmpty() }
            advanceUntilIdle()

            assertTrue(state.recordedFeeSwitches.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `senaste inspelningen per kandidat vinner`() = runTest(dispatcher) {
        // observeHistory är nyast först: kvitteringen ska gälla dagens råd, inte ett halvår
        // gammalt som råkar nämna samma kandidat.
        setUpRecordedFeeSwitch(id = 5, suggestedAtEpochDay = LocalDate.now().minusDays(180).toEpochDay())
        setUpRecordedFeeSwitch(id = 6, suggestedAtEpochDay = LocalDate.now().toEpochDay())

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.recordedFeeSwitches.isEmpty() }

            assertEquals(6L, state.recordedFeeSwitches.getValue("SE0000581434").recordId)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `folj pa fondkortet oppnar saljformularet for planraden och kvitterar ingenting`() = runTest(dispatcher) {
        // ANA-10/BYT-2: Följ navigerar till säljformuläret — samma nyckel som Beslut ger för
        // samma rad — och kvitterar ingenting utan transaktion.
        setUpSwitchPlan()
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.switchPlan.isEmpty() }

            val key = TransactionFormKey.follow(state.switchPlan.single())
            assertEquals(
                TransactionFormKey(fundIsin = "SE0004297927", type = TransactionType.SALJ, suggestionRecordId = 7, prefillAmountKr = 4000.0),
                key
            )
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()

        assertNull(fakeSuggestionRecordRepo.records.value.single().followed)
        assertEquals(
            TransactionFormKey(fundId = "SHB1", type = TransactionType.SALJ, suggestionRecordId = 6),
            TransactionFormKey.follow(fundId = "SHB1", recordId = 6)
        )
    }

    // --- Avstådda förslag (HEM-14) döljs även på fondkortet ---

    @Test
    fun `ett avstatt byte i planen visas inte och raknas som avstatt`() = runTest(dispatcher) {
        setUpSwitchPlan()
        fakeDismissalRepo.dismiss("SE0004297927", "SE0000581434", SuggestionKind.RISK_PLAN, LocalDate.now())

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.dismissedPlanCount == 0 }
            assertTrue(state.switchPlan.isEmpty())
            assertEquals(1, state.dismissedCount)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `en planrad vars forslag har en oppen bevakning ar pagaende aven pa fondkortet`() = runTest(dispatcher) {
        // Samma regel som Beslut (InProgressSwitches, BYT-1): bevakningen är startad ur rad 7.
        setUpSwitchPlan()
        fakeSwitchWatchRepo.start(
            SwitchWatch(sellIsin = "SE0004297927", sellFundName = "Fond A", soldAtEpochDay = LocalDate.now().toEpochDay(), sellTransactionId = 3, sourceRecordId = 7)
        )

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.switchPlan.isEmpty() || !it.switchPlan.single().inProgress }
            assertEquals(7L, state.switchPlan.single().recordId)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `ett avstatt par som lamnat planen raknas fortfarande som avstatt pa fondkortet`() = runTest(dispatcher) {
        // Omräkningen tar avstådda par ur planen (HEM-8); fondkortet läser samma källa som Beslut
        // (DismissedPlanSource), så det fortfarande säger att det finns något att ångra.
        setUpSwitchPlan()
        metadataByIsin = metadataByIsin + ("SE_ANNAN" to metadata("SE_ANNAN", "Fond C", risk = 4, fee = 0.3))
        // Testets fake skiljer inte körningar åt (observeLatestBatch ger alla planrader), så den
        // avstådda raden får plats 1 bakom den nya — poängen är att den inte är i den visade planen.
        fakeSuggestionRecordRepo.records.value = listOf(
            SuggestionRecord(
                id = 8, suggestedAtEpochDay = LocalDate.now().toEpochDay(), planIndex = 0,
                sellIsin = "SE0004297927", buyIsin = "SE_ANNAN",
                sellNavAtSuggestion = 120.0, buyNavAtSuggestion = 50.0, switchValueKr = 4000.0, batchEpochMillis = 2_000
            ),
            fakeSuggestionRecordRepo.records.value.single().copy(planIndex = 1, batchEpochMillis = 2_000)
        )
        fakeDismissalRepo.dismiss("SE0004297927", "SE0000581434", SuggestionKind.RISK_PLAN, LocalDate.now())

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.dismissedPlanCount == 0 || it.switchPlan.isEmpty() }
            assertEquals(listOf(8L), state.switchPlan.map { it.recordId })
            assertEquals(1, state.dismissedPlanCount)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    @Test
    fun `ett avstaende av avgiftsbytet doljer inte samma par i planen`() = runTest(dispatcher) {
        setUpSwitchPlan()
        fakeDismissalRepo.dismiss("SE0004297927", "SE0000581434", SuggestionKind.FEE, LocalDate.now())

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.switchPlan.isEmpty() }
            assertEquals(0, state.dismissedPlanCount)
            cancelAndIgnoreRemainingEvents()
        }
        advanceUntilIdle()
    }

    private fun cheaperAlternative(isin: String, name: String) = FeeComparisonCalc.Alternative(
        candidate = metadata(isin, name, risk = 4, fee = 0.2),
        candidateFeePercent = 0.2,
        annualSavingsKr = 100.0
    )

    @Test
    fun `ett avstatt billigare alternativ visas inte - ovriga star kvar`() = runTest(dispatcher) {
        setUpHolding()
        suggestCheaperAlternativesReturn = listOf(
            cheaperAlternative("SE0000581434", "Fond B"),
            cheaperAlternative("SE0009778954", "Fond C")
        )
        fakeDismissalRepo.dismiss("SE0004297927", "SE0000581434", SuggestionKind.FEE, LocalDate.now())

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.feeComparison !is FeeComparisonUiState.Found }
            val found = state.feeComparison as FeeComparisonUiState.Found
            assertEquals(listOf("SE0009778954"), found.alternatives.map { it.candidate.isin })
            assertEquals(1, state.dismissedFeeCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett kvitterat billigare alternativ doljs aldrig av ett avstaende`() = runTest(dispatcher) {
        setUpRecordedFeeSwitch(followed = true)
        suggestCheaperAlternativesReturn = listOf(cheaperAlternative("SE0000581434", "Fond B"))
        fakeDismissalRepo.dismiss("SE0004297927", "SE0000581434", SuggestionKind.FEE, LocalDate.now())

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.feeComparison !is FeeComparisonUiState.Found || it.recordedFeeSwitches.isEmpty() }
            assertEquals(1, (state.feeComparison as FeeComparisonUiState.Found).alternatives.size)
            assertEquals(0, state.dismissedFeeCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett utganget avstaende visar alternativet igen`() = runTest(dispatcher) {
        setUpHolding()
        suggestCheaperAlternativesReturn = listOf(cheaperAlternative("SE0000581434", "Fond B"))
        fakeDismissalRepo.dismiss(
            "SE0004297927",
            "SE0000581434",
            SuggestionKind.FEE,
            LocalDate.now().minusDays(SuggestionDismissals.TTL_DAYS + 1)
        )

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.feeComparison !is FeeComparisonUiState.Found }
            assertEquals(1, (state.feeComparison as FeeComparisonUiState.Found).alternatives.size)
            assertEquals(0, state.dismissedCount)
            cancelAndIgnoreRemainingEvents()
        }
    }
    // --- Avgift angiven av användaren och börshandlade fonder (POR-11, issue #304) ---

    private val etfIsin = "IE0000NT1001"

    /** Ett ETF-innehav (10 andelar à 120 kr = 1 200 kr) utan källans avgift, och en prenumerant på tillståndet. */
    private fun TestScope.etfViewModel(manualFeePercent: Double? = null): FondDetaljViewModel {
        setUpHolding(isin = etfIsin)
        funds.value = listOf(fund.copy(isin = etfIsin, instrumentType = InstrumentType.ETF, manualFeePercent = manualFeePercent))
        metadataByIsin = mapOf(etfIsin to testFundMetadata(etfIsin, totalFee = null, risk = 5))
        val vm = viewModel()
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `ETF utan avgift ger raden Avgift okänd och ingen avgiftsjämförelse`() = runTest(dispatcher) {
        val vm = etfViewModel()

        val state = vm.uiState.value
        assertTrue(state.content.etf)
        assertEquals(5, state.riskLevel)
        assertEquals(ManualFee.Status.Unknown, state.feeStatus)
        assertNull("billigare alternativ jämförs inte för en ETF", state.feeComparison)
        assertNull(suggestCheaperAlternativesCall)
    }

    @Test
    fun `fond med källans avgift har ingen avgiftsrad`() = runTest(dispatcher) {
        setUpHolding()
        metadataByIsin = mapOf("SE0004297927" to testFundMetadata("SE0004297927", totalFee = 0.4, risk = 4))
        val vm = viewModel()
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(4, vm.uiState.value.riskLevel)
        assertNull(vm.uiState.value.feeStatus)
        assertFalse(vm.uiState.value.content.etf)
    }

    @Test
    fun `vanlig fond utan avgift i metadatan har ingen avgiftsrad`() = runTest(dispatcher) {
        // Uppslaget misslyckades (offline utan cache): ingen metadata alls. Avgiftsraden hör bara till ETF:er.
        setUpHolding()
        metadataByIsin = emptyMap()
        val vm = viewModel()
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()
        assertFalse(vm.uiState.value.content.etf)
        assertNull(vm.uiState.value.feeStatus)

        // Inte heller när metadatan finns men saknar avgift.
        metadataByIsin = mapOf("SE0004297927" to testFundMetadata("SE0004297927", totalFee = null, risk = 4))
        val second = viewModel()
        backgroundScope.launch { second.uiState.collect {} }
        advanceUntilIdle()
        assertEquals(4, second.uiState.value.riskLevel)
        assertNull(second.uiState.value.feeStatus)
    }

    @Test
    fun `ETF köpt före första kända kurs visar vinst och GAV men ingen procent sedan köp, utan krasch`() = runTest(dispatcher) {
        // Issue #304, "Kan gå sönder" 3: köpet ligger före noteringens första kurs hos källan.
        val today = LocalDate.now()
        val firstKnown = today.minusDays(30)
        funds.value = listOf(fund.copy(isin = etfIsin, instrumentType = InstrumentType.ETF))
        val tx = Transaction(fundId = fund.fundId, type = TransactionType.KOP, epochDay = today.minusDays(60).toEpochDay(), shares = 10.0, pricePerShare = 100.0)
        transactionsForFund.value = listOf(tx)
        allTransactions.value = listOf(tx)
        history.value = (0..30L).map { daysAgo -> price(fund, today.minusDays(daysAgo), 121.0 - daysAgo * 0.3) }
        latestPricesFlow.value = mapOf(fund.fundId to price(fund, today, 121.0))

        val vm = viewModel()
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        val content = vm.uiState.value.content
        assertTrue(content.etf)
        // Diagrammet börjar vid första kända kurs, inte vid köpet.
        assertEquals(firstKnown.toEpochDay(), content.prices.minOf { it.epochDay })
        val analysis = content.analysis!!
        val sincePurchase = analysis.keyFigures.periodReturns.first { it.period == FundAnalysisCalc.Period.SEDAN_KOP }
        // Ingen kurs på köpdagen: procenten "sedan köp" är otillräcklig data, aldrig mätt från en senare kurs …
        assertNull(sincePurchase.fraction)
        assertNull(analysis.keyFigures.cagr)
        // … men vinsten mot anskaffningsvärdet och GAV räknas på köpkursen och dagens kurs.
        assertEquals(10.0 * 121.0 - 1000.0, sincePurchase.amount!!, 1e-6)
        assertEquals(0.21, analysis.keyFigures.gavFraction!!, 1e-9)
        assertEquals(today.minusDays(60).toEpochDay(), content.firstPurchaseEpochDay)
    }

    @Test
    fun `avgift med komma sparas och visas med årskostnaden`() = runTest(dispatcher) {
        val vm = etfViewModel()

        vm.onEvent(FondDetaljEvent.FeeDialogOpened)
        advanceUntilIdle()
        assertEquals(FeeDialogState(text = ""), vm.uiState.value.feeDialog)
        vm.onEvent(FondDetaljEvent.FeeTextChanged("0,20"))
        vm.onEvent(FondDetaljEvent.FeeSaved)
        advanceUntilIdle()

        assertNull(vm.uiState.value.feeDialog)
        assertEquals(0.2, funds.value.single().manualFeePercent!!, 1e-9)
        val status = vm.uiState.value.feeStatus as ManualFee.Status.Manual
        assertEquals(0.2, status.percent, 1e-9)
        assertEquals(2.4, status.annualFeeKr!!, 1e-9)
    }

    @Test
    fun `tomt fält rensar den angivna avgiften`() = runTest(dispatcher) {
        val vm = etfViewModel(manualFeePercent = 0.5)
        assertEquals(ManualFee.Status.Manual(0.5, 6.0), vm.uiState.value.feeStatus)

        vm.onEvent(FondDetaljEvent.FeeDialogOpened)
        advanceUntilIdle()
        assertEquals("0,5", vm.uiState.value.feeDialog?.text)
        vm.onEvent(FondDetaljEvent.FeeTextChanged(""))
        vm.onEvent(FondDetaljEvent.FeeSaved)
        advanceUntilIdle()

        assertNull(funds.value.single().manualFeePercent)
        assertEquals(ManualFee.Status.Unknown, vm.uiState.value.feeStatus)
    }

    @Test
    fun `orimlig avgift nekas och dialogen står kvar med fälttexten`() = runTest(dispatcher) {
        val vm = etfViewModel()

        vm.onEvent(FondDetaljEvent.FeeDialogOpened)
        vm.onEvent(FondDetaljEvent.FeeTextChanged("150"))
        vm.onEvent(FondDetaljEvent.FeeSaved)
        advanceUntilIdle()

        assertEquals(FeeDialogState(text = "150", invalid = true), vm.uiState.value.feeDialog)
        assertNull(funds.value.single().manualFeePercent)

        // Rättar man texten försvinner felet, och Avbryt stänger utan att spara.
        vm.onEvent(FondDetaljEvent.FeeTextChanged("15"))
        advanceUntilIdle()
        assertFalse(vm.uiState.value.feeDialog!!.invalid)
        vm.onEvent(FondDetaljEvent.FeeDialogDismissed)
        advanceUntilIdle()
        assertNull(vm.uiState.value.feeDialog)
        assertNull(funds.value.single().manualFeePercent)
    }
}
