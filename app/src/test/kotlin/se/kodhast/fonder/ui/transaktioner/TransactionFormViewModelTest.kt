package se.kodhast.fonder.ui.transaktioner

import androidx.lifecycle.viewModelScope
import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.R
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSuggestionRecordRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCatalog
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.FollowedSuggestionLookup
import se.kodhast.fonder.domain.usecase.RecordTransaction
import se.kodhast.fonder.domain.usecase.SwitchDecision
import se.kodhast.fonder.domain.usecase.SwitchOption
import se.kodhast.fonder.testing.awaitItemSkipping
import se.kodhast.fonder.testing.testFundMetadata
import se.kodhast.fonder.testing.testPreferencesRepository
import se.kodhast.fonder.testing.testSwitchChoicesSource
import se.kodhast.fonder.testing.testTargetLevelPreselection
import se.kodhast.fonder.ui.navigation.TransactionFormKey
import se.kodhast.fonder.worker.FakeFundPriceRefreshScheduler

@OptIn(ExperimentalCoroutinesApi::class)
class TransactionFormViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val fund = Fund(fundId = "SHB0000442", name = "Handelsbanken Amerika Småbolag Tema")

    /** Fondens senast kända kurs i cachen, som förifyller kursfältet. */
    private val cachedPrice = FundPrice(fundId = fund.fundId, epochDay = 100, nav = 175.5, currency = "SEK")
    private val funds = MutableStateFlow(listOf(fund))
    private val transactions = MutableStateFlow<List<Transaction>>(emptyList())

    /** Det som läsningen av fonderna kastar — se testet om läsfel med "Försök igen" (NFR-6). */
    private var fundsFailure: Exception? = null
    private val addedTransactions = mutableListOf<Transaction>()
    private var latestPriceValue: FundPrice? = null
    private val pricesByFundId = mutableMapOf<String, FundPrice>()

    /** Fonder källan känner på ISIN men som inte bevakas än ("Köpte den här" på en kandidat). */
    private val foundByIsin = mutableMapOf<String, Fund>()
    private val upsertedFunds = mutableListOf<Fund>()

    /** Det som skrivningen av en transaktion kastar — se testerna om sparfel och avbrott (NFR-6). */
    private var addFailure: Exception? = null

    /** Håller kvar skrivningen tills testet släpper den — så att det pågående sparandet syns. */
    private var addGate: CompletableDeferred<Unit>? = null
    private var addCalls = 0

    /** Ändringarna som skrivits ([TransactionRepository.updateTransaction], TRX-10). */
    private val updatedTransactions = mutableListOf<Transaction>()

    /** Historiken skrivvägen ser, när den skiljer sig från formulärets — se testet om en avvisad ändring. */
    private var updateHistory: List<Transaction>? = null

    /** Fonden vars kursuppslag är långsamt — se testet om avbrutet uppslag. */
    private var slowFundId: String? = null

    private val fakeTransactionRepo = object : TransactionRepository {
        override suspend fun getFund(fundId: String): Fund? = null
        override suspend fun setFondlistaFundId(fundId: String, fondlistaFundId: String) {}
        override fun observeFunds(): Flow<List<Fund>> = fundsFailure?.let { failure -> flow { throw failure } } ?: funds
        override suspend fun funds(): List<Fund> = fundsFailure?.let { throw it } ?: funds.value
        override fun observeTransactions(): Flow<List<Transaction>> = transactions
        override suspend fun transactions(): List<Transaction> = transactions.value

        // Historiken RecordTransaction.update prövar en ändring mot (TRX-10) — [updateHistory] spelar en
        // historik som ändrats efter att formuläret prövade den.
        override fun observeTransactionsForFund(fundId: String): Flow<List<Transaction>> = transactions.map { all -> (updateHistory ?: all).filter { it.fundId == fundId } }
        override suspend fun upsertFund(fund: Fund) {
            upsertedFunds += fund
            funds.value = funds.value.filterNot { it.fundId == fund.fundId } + fund
        }
        override suspend fun addTransaction(tx: Transaction): Long {
            addCalls++
            addGate?.await()
            addFailure?.let { throw it }
            addedTransactions.add(tx)
            return 1
        }
        override suspend fun getTransaction(id: Long): Transaction? = transactions.value.firstOrNull { it.id == id }
        override suspend fun updateTransaction(tx: Transaction): Boolean {
            if (transactions.value.none { it.id == tx.id }) return false
            updatedTransactions += tx
            transactions.value = transactions.value.map { if (it.id == tx.id) tx else it }
            return true
        }
        override suspend fun setManualFeePercent(fundId: String, percent: Double?) {}
        override suspend fun deleteTransaction(id: Long) {}
        override suspend fun clearAll() {}
    }

    private val fakePriceRepo = object : FundPriceRepository by FakeCachedPriceRepository() {
        override suspend fun latestPrice(fundId: String): FundPrice? {
            if (fundId == slowFundId) delay(1_000)
            return pricesByFundId[fundId] ?: latestPriceValue
        }
        override suspend fun findFundByIsin(isin: String): Fund? = foundByIsin[isin]
    }

    @get:Rule
    val tempFolder = TemporaryFolder()
    private lateinit var preferences: PreferencesRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        preferences = testPreferencesRepository(dispatcher, tempFolder, "transaction_form_test")
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private val scheduler = FakeFundPriceRefreshScheduler()
    private val suggestionRepo = FakeSuggestionRecordRepository()
    private val switchWatchRepo = FakeSwitchWatchRepository()
    private val metadataRepo = FakeFundMetadataRepository()
    private val recordTransaction = RecordTransaction(
        fakeTransactionRepo,
        switchWatchRepo,
        suggestionRepo,
        metadataRepo,
        scheduler,
        testTargetLevelPreselection(fakeTransactionRepo, switchWatchRepo)
    )

    private fun viewModel(key: TransactionFormKey = TransactionFormKey()) = TransactionFormViewModel(
        key,
        fakeTransactionRepo,
        fakePriceRepo,
        recordTransaction,
        testSwitchChoicesSource(preferences, suggestionRepo, switchWatchRepo, metadataRepo = metadataRepo),
        FollowedSuggestionLookup(suggestionRepo, metadataRepo),
        switchWatchRepo
    )

    /** Formuläret är laddat: fonderna, formulärets startvärde och bytesväljarens indata är lästa. */
    private fun TransactionFormUiState.loaded() = !editor.loading && funds.isNotEmpty() && switchField != null

    /** Ett köp av [shares] andelar i [owned] — innehavet ett sälj prövas mot (TRX-5). */
    private fun own(owned: Fund, shares: Double, epochDay: Long = today.minusDays(30).toEpochDay()) {
        transactions.value = transactions.value + Transaction(fundId = owned.fundId, type = TransactionType.KOP, epochDay = epochDay, shares = shares, pricePerShare = 100.0)
    }

    @Test
    fun `formularet ar ogiltigt tills fond antal och kurs fyllts i`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }
            assertFalse(state.valid)

            vm.onEvent(TransactionFormEvent.FundSelected(fund))
            state = awaitItem()
            assertFalse(state.valid)

            vm.onEvent(TransactionFormEvent.SharesTextChange("2"))
            state = awaitItem()
            vm.onEvent(TransactionFormEvent.PriceTextChange("150"))
            state = awaitItem()
            assertTrue(state.valid)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `onFundSelected forifyller kurs fran senaste kanda pris`() = runTest(dispatcher) {
        latestPriceValue = cachedPrice
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }

            vm.onEvent(TransactionFormEvent.FundSelected(fund))
            state = awaitItemSkipping { it.priceText.isEmpty() }
            assertEquals("175,50", state.priceText)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `byte till en fond utan kurs lamnar inte kvar foregaende fonds kurs`() = runTest(dispatcher) {
        // Fältet nollades tidigare aldrig: valde användaren först en fond med cachad kurs och
        // sedan en utan, stod den första fondens NAV kvar — formuläret var giltigt och
        // transaktionen kunde sparas på fel fonds kurs (tyst fel i GAV och realiserat resultat).
        val utanKurs = Fund(fundId = "SHB0000999", name = "Handelsbanken Global Index Criteria")
        funds.value = listOf(fund, utanKurs)
        pricesByFundId[fund.fundId] = cachedPrice
        val vm = viewModel()

        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }

            vm.onEvent(TransactionFormEvent.FundSelected(fund))
            state = awaitItemSkipping { it.priceText.isEmpty() }
            assertEquals("175,50", state.priceText)

            vm.onEvent(TransactionFormEvent.FundSelected(utanKurs))
            state = awaitItemSkipping { it.selectedFund?.fundId != utanKurs.fundId }

            assertEquals("", state.priceText)
            assertFalse(state.valid)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett langsamt kursuppslag skriver inte over den fond som valts under tiden`() = runTest(dispatcher) {
        // Uppslaget för den övergivna fonden avbryts vid bytet — annars kunde det landa efter
        // att användaren redan bytt fond och skriva över den nya fondens kurs.
        val annanFond = Fund(fundId = "SHB0000999", name = "Handelsbanken Global Index Criteria")
        funds.value = listOf(fund, annanFond)
        pricesByFundId[fund.fundId] = cachedPrice
        pricesByFundId[annanFond.fundId] = FundPrice(fundId = annanFond.fundId, epochDay = 100, nav = 99.0, currency = "SEK")
        slowFundId = fund.fundId
        val vm = viewModel()

        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }

            vm.onEvent(TransactionFormEvent.FundSelected(fund))
            vm.onEvent(TransactionFormEvent.FundSelected(annanFond))

            state = awaitItemSkipping { it.priceText.isEmpty() }
            assertEquals("99,00", state.priceText)

            // Även efter att det långsamma uppslaget skulle ha hunnit svara.
            advanceTimeBy(5_000)
            assertEquals("99,00", vm.uiState.value.priceText)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `svenskt decimalkomma i antal och kurs gor formularet giltigt`() = runTest(dispatcher) {
        // Regression: KeyboardType.Decimal ger ofta bara komma på ett svenskt tangentbord —
        // formuläret ska inte tyst förbli ogiltigt när användaren skriver "2,5" i stället för "2.5".
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }

            vm.onEvent(TransactionFormEvent.FundSelected(fund))
            state = awaitItem()
            vm.onEvent(TransactionFormEvent.SharesTextChange("2,5"))
            state = awaitItem()
            vm.onEvent(TransactionFormEvent.PriceTextChange("150,75"))
            state = awaitItem()
            assertTrue(state.valid)

            vm.onEvent(TransactionFormEvent.Save)
            state = awaitItemSkipping { !it.saved }

            assertEquals(2.5, addedTransactions.first().shares, 1e-9)
            assertEquals(150.75, addedTransactions.first().pricePerShare, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** Väljer [fund] och fyller i 2 andelar à 150 kr — ett giltigt köp — och returnerar tillståndet efteråt. */
    private suspend fun ReceiveTurbine<TransactionFormUiState>.fillValidPurchase(vm: TransactionFormViewModel): TransactionFormUiState {
        vm.onEvent(TransactionFormEvent.FundSelected(fund))
        awaitItem()
        vm.onEvent(TransactionFormEvent.SharesTextChange("2"))
        awaitItem()
        vm.onEvent(TransactionFormEvent.PriceTextChange("150"))
        return awaitItem()
    }

    @Test
    fun `save sparar transaktion och markerar formularet som sparat`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }

            state = fillValidPurchase(vm)
            assertTrue(state.valid)

            vm.onEvent(TransactionFormEvent.Save)
            state = awaitItemSkipping { !it.saved }

            assertEquals(1, addedTransactions.size)
            assertEquals(fund.fundId, addedTransactions.first().fundId)
            assertEquals(2.0, addedTransactions.first().shares, 1e-9)
            assertEquals(150.0, addedTransactions.first().pricePerShare, 1e-9)
            assertEquals(0.0, addedTransactions.first().fee, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `sparat kvitteras och kommer inte tillbaka`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }
            vm.onEvent(TransactionFormEvent.FundSelected(fund))
            vm.onEvent(TransactionFormEvent.SharesTextChange("2"))
            vm.onEvent(TransactionFormEvent.PriceTextChange("150"))
            while (!state.valid) state = awaitItem()

            vm.onEvent(TransactionFormEvent.Save)
            while (!state.saved) state = awaitItem()

            // Ramen har gått tillbaka och kvitterar — händelsen är borta och kommer inte igen.
            vm.events.onDoneHandled()
            assertFalse(awaitItem().saved)
            expectNoEvents()
            assertEquals(1, addedTransactions.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `tomt avgiftsfalt sparas som 0 avgift`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }

            state = fillValidPurchase(vm)
            assertTrue(state.valid)

            vm.onEvent(TransactionFormEvent.Save)
            state = awaitItemSkipping { !it.saved }

            assertEquals(0.0, addedTransactions.first().fee, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ifylld avgift sparas med transaktionen`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }

            state = fillValidPurchase(vm)
            vm.onEvent(TransactionFormEvent.FeeTextChange("25"))
            state = awaitItem()
            assertTrue(state.valid)

            vm.onEvent(TransactionFormEvent.Save)
            state = awaitItemSkipping { !it.saved }

            assertEquals(25.0, addedTransactions.first().fee, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `negativ avgift gor formularet ogiltigt`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { !it.loaded() }

            state = fillValidPurchase(vm)
            assertTrue(state.valid)

            vm.onEvent(TransactionFormEvent.FeeTextChange("-10"))
            state = awaitItem()
            assertFalse(state.valid)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Bytesväljaren och det förifyllda läget (BYT-2, issue #144) ---

    private val today: LocalDate = LocalDate.now()
    private val held = Fund(fundId = "SHB_HELD", name = "Sverige Småbolag", isin = "SE_HELD")
    private val other = Fund(fundId = "SHB_OTHER", name = "Global Index", isin = "SE_OTHER")

    private fun meta(isin: String, name: String, risk: Int) = testFundMetadata(isin = isin, name = name, totalFee = 0.5, managementFee = 0.5, risk = risk)

    /** En inspelad plan med ett byte Sverige Småbolag → Kandidat, som Beslut visar det (HEM-8). */
    private suspend fun setUpPlan() {
        funds.value = listOf(held, other)
        metadataRepo.metadataByIsin = mapOf("SE_HELD" to meta("SE_HELD", "Sverige Småbolag", 5), "SE_CAND" to meta("SE_CAND", "Kandidat", 3))
        preferences.setAccountType(AccountType.ISK_KF)
        suggestionRepo.records.value = listOf(
            SuggestionRecord(
                id = 42,
                suggestedAtEpochDay = today.toEpochDay(),
                planIndex = 0,
                sellIsin = "SE_HELD",
                buyIsin = "SE_CAND",
                sellNavAtSuggestion = 300.0,
                buyNavAtSuggestion = 50.0,
                switchValueKr = 12_500.0
            )
        )
        pricesByFundId[held.fundId] = FundPrice(fundId = held.fundId, epochDay = today.toEpochDay(), nav = 325.0, currency = "SEK")
        own(held, 100.0)
    }

    private suspend fun openWatch(candidates: List<String> = listOf("SE_CAND"), soldAt: LocalDate = today.minusDays(2), sellTransactionId: Long? = 9) = switchWatchRepo.start(
        SwitchWatch(
            sellIsin = "SE_HELD",
            sellFundName = "Sverige Småbolag",
            soldAtEpochDay = soldAt.toEpochDay(),
            proceedsKr = 18_400.0,
            targetLevel = 3,
            sellTransactionId = sellTransactionId,
            candidates = candidates.map { SwitchWatchCandidate(isin = it, name = it) }
        )
    )

    private suspend fun ReceiveTurbine<TransactionFormUiState>.awaitUntil(predicate: (TransactionFormUiState) -> Boolean): TransactionFormUiState {
        var state = awaitItemSkipping { !predicate(it) }
        return state
    }

    @Test
    fun `folj forifyller saljet med last fond och typ dagens datum senaste kurs och andelar ur beloppet`() = runTest(dispatcher) {
        setUpPlan()
        val vm = viewModel(TransactionFormKey(fundIsin = "SE_HELD", type = TransactionType.SALJ, suggestionRecordId = 42, prefillAmountKr = 12_500.0))

        vm.uiState.test {
            val state = awaitUntil { it.loaded() && it.sharesText.isNotEmpty() && it.followIntro != null }

            assertEquals(held, state.selectedFund)
            assertEquals(TransactionType.SALJ, state.type)
            assertTrue(state.prefilled && state.fundLocked && state.typeLocked)
            assertEquals(today, state.date)
            assertEquals("325,00", state.priceText)
            assertEquals("38,4615", state.sharesText)
            assertEquals(12_500.0, state.prefillAmountKr!!, 1e-9)
            assertEquals(FollowIntro(planIndex = 0, buyFundName = "Kandidat", amountKr = 12_500.0), state.followIntro)
            // Planraden är förvald — inget att svara på, Spara är tänd.
            assertEquals(SwitchOption.Decide(SwitchDecision.ForSuggestion(42, 3)), state.switchField?.option)
            assertTrue(state.canSave)

            // Fond och typ är låsta.
            vm.onEvent(TransactionFormEvent.TypeChange(TransactionType.KOP))
            vm.onEvent(TransactionFormEvent.FundSelected(other))
            advanceUntilIdle()
            assertEquals(TransactionType.SALJ, vm.uiState.value.type)
            assertEquals(held, vm.uiState.value.selectedFund)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `det sparade saljet fran folj startar bevakningen ur planraden med koppling till saljet`() = runTest(dispatcher) {
        setUpPlan()
        val vm = viewModel(
            TransactionFormKey.follow(
                se.kodhast.fonder.domain.usecase.SwitchPlanResolver.Suggestion(
                    recordId = 42, planIndex = 0, sellIsin = "SE_HELD", buyIsin = "SE_CAND", sellFundName = "Sverige Småbolag",
                    buyFundName = "Kandidat", fromLevel = 5, toLevel = 3, feeDeltaPercent = 0.0, switchValueKr = 12_500.0
                )
            )
        )

        vm.uiState.test {
            awaitUntil { it.canSave }
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.saved }
            cancelAndIgnoreRemainingEvents()
        }

        val watch = switchWatchRepo.watches.value.single()
        assertEquals(42L, watch.sourceRecordId)
        assertEquals(3, watch.targetLevel)
        assertEquals(1L, watch.sellTransactionId)
        assertEquals(TransactionType.SALJ, addedTransactions.single().type)
        assertEquals(1, scheduler.switchPlanScans)
    }

    @Test
    fun `kop av en annan fond medan ett byte vantar kraver svar innan Spara tands`() = runTest(dispatcher) {
        funds.value = listOf(held, other)
        val watchId = openWatch()
        val vm = viewModel()

        vm.uiState.test {
            awaitUntil { it.loaded() }
            vm.onEvent(TransactionFormEvent.FundSelected(other))
            vm.onEvent(TransactionFormEvent.SharesTextChange("10"))
            vm.onEvent(TransactionFormEvent.PriceTextChange("100"))
            var state = awaitUntil { it.valid && it.selectedFund == other }

            assertTrue(state.switchField!!.unanswered)
            assertFalse(state.canSave)
            assertTrue(state.blockedBySwitch)
            vm.onEvent(TransactionFormEvent.Save)
            advanceUntilIdle()
            assertTrue(addedTransactions.isEmpty())

            vm.onEvent(TransactionFormEvent.SwitchSelected(SwitchOption.Decide(SwitchDecision.ClosesWatch(watchId))))
            state = awaitUntil { it.canSave }
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.saved }
            cancelAndIgnoreRemainingEvents()
        }

        val watch = switchWatchRepo.watches.value.single()
        assertFalse(watch.isOpen)
        assertEquals(1L, watch.buyTransactionId)
        assertEquals("SE_OTHER", watch.boughtIsin)
    }

    @Test
    fun `kop utan nagot byte att koppla till visar ingen valjare`() = runTest(dispatcher) {
        funds.value = listOf(other)
        val vm = viewModel()

        vm.uiState.test {
            awaitUntil { it.loaded() }
            vm.onEvent(TransactionFormEvent.FundSelected(other))
            val state = awaitUntil { it.selectedFund == other }
            assertTrue(state.switchField!!.hidden)
            assertFalse(state.switchField!!.unanswered)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `kopte den har slar upp kandidaten pa ISIN forvaljer bevakningen och lagger till fonden nar kopet sparas`() = runTest(dispatcher) {
        funds.value = listOf(held)
        val watchId = openWatch(candidates = listOf("SE_CAND"))
        val candidate = Fund(fundId = "SE_CAND", name = "Kandidat")
        foundByIsin["SE_CAND"] = candidate
        val vm = viewModel(TransactionFormKey.bought(watchId, "SE_CAND"))

        vm.uiState.test {
            var state = awaitUntil { it.loaded() && it.selectedFund != null }
            assertEquals("SE_CAND", state.selectedFund?.isin)
            assertTrue(state.fundLocked)
            assertEquals(TransactionType.KOP, state.type)
            assertEquals(SwitchOption.Decide(SwitchDecision.ClosesWatch(watchId)), state.switchField?.option)

            vm.onEvent(TransactionFormEvent.SharesTextChange("100"))
            vm.onEvent(TransactionFormEvent.PriceTextChange("184"))
            state = awaitUntil { it.canSave }
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.saved }
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(listOf(candidate.copy(isin = "SE_CAND")), upsertedFunds)
        val watch = switchWatchRepo.watches.value.single()
        assertFalse(watch.isOpen)
        assertEquals(1L, watch.buyTransactionId)
    }

    @Test
    fun `kopte den har for en fond som inte gar att sla upp lamnar fondvaljaren som reserv`() = runTest(dispatcher) {
        funds.value = listOf(held)
        val watchId = openWatch()
        val vm = viewModel(TransactionFormKey.bought(watchId, "SE_OKAND"))

        vm.uiState.test {
            val state = awaitUntil { it.loaded() && it.fundLookupFailed }
            assertFalse(state.fundLocked)
            assertEquals(null, state.selectedFund)
            assertTrue(state.typeLocked)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `salj av en fond med en okopplad bevakning fran en annan dag fragar och ja kopplar saljet`() = runTest(dispatcher) {
        funds.value = listOf(held)
        own(held, 50.0)
        val watchId = openWatch(soldAt = today.minusDays(3), sellTransactionId = null)
        val vm = viewModel()

        vm.uiState.test {
            awaitUntil { it.loaded() }
            vm.onEvent(TransactionFormEvent.FundSelected(held))
            vm.onEvent(TransactionFormEvent.TypeChange(TransactionType.SALJ))
            vm.onEvent(TransactionFormEvent.SharesTextChange("10"))
            vm.onEvent(TransactionFormEvent.PriceTextChange("300"))
            val state = awaitUntil { it.valid && it.type == TransactionType.SALJ && it.switchField?.options?.size == 3 }
            assertTrue(state.blockedBySwitch)
            assertTrue(SwitchOption.LinkOtherDay(watchId) in state.switchField!!.options.map { it.option })

            vm.onEvent(TransactionFormEvent.SwitchSelected(SwitchOption.LinkOtherDay(watchId)))
            awaitUntil { it.canSave }
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.saved }
            cancelAndIgnoreRemainingEvents()
        }

        val watch = switchWatchRepo.watches.value.single()
        assertEquals(1L, watch.sellTransactionId)
        assertEquals(today.toEpochDay(), watch.soldAtEpochDay)
        assertEquals(3_000.0, watch.proceedsKr!!, 1e-9)
        assertEquals("en skrivning, en omräkning", 1, scheduler.switchPlanScans)
    }

    @Test
    fun `kunde bevakningen inte kopplas sags det och formularet stangs inte som om allt gatt bra`() = runTest(dispatcher) {
        // Bevakningen hann kopplas eller stängas av något annat: säljet är sparat, men utan
        // koppling — det ska synas, och Spara är släckt så säljet inte sparas en gång till.
        funds.value = listOf(held)
        own(held, 50.0)
        val watchId = openWatch(soldAt = today.minusDays(3), sellTransactionId = null)
        switchWatchRepo.linkResult = false
        val vm = viewModel()

        vm.uiState.test {
            awaitUntil { it.loaded() }
            vm.onEvent(TransactionFormEvent.FundSelected(held))
            vm.onEvent(TransactionFormEvent.TypeChange(TransactionType.SALJ))
            vm.onEvent(TransactionFormEvent.SharesTextChange("10"))
            vm.onEvent(TransactionFormEvent.PriceTextChange("300"))
            awaitUntil { it.valid && it.switchField?.options?.size == 3 }
            vm.onEvent(TransactionFormEvent.SwitchSelected(SwitchOption.LinkOtherDay(watchId)))
            awaitUntil { it.canSave }
            vm.onEvent(TransactionFormEvent.Save)
            val state = awaitUntil { it.linkFailed }
            assertFalse(state.saved)
            assertFalse(state.canSave)
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(1, addedTransactions.size)
        assertEquals(null, switchWatchRepo.watches.value.single().sellTransactionId)
    }

    @Test
    fun `folj pa ett avgiftsalternativ som Besluts kalla inte visar slas upp pa radens id`() = runTest(dispatcher) {
        // Fonddetaljs avgiftsrader och Besluts billigare alternativ filtreras olika — Följ från
        // Fonddetalj får aldrig tappa förslaget tyst (BYT-2). Raden finns bara i inspelningen.
        funds.value = listOf(held)
        metadataRepo.metadataByIsin = mapOf("SE_BILLIG" to meta("SE_BILLIG", "Billig index", 5))
        suggestionRepo.records.value = listOf(
            SuggestionRecord(
                id = 77, suggestedAtEpochDay = today.minusDays(40).toEpochDay(), planIndex = 0, sellIsin = "SE_HELD", buyIsin = "SE_BILLIG",
                sellNavAtSuggestion = 300.0, buyNavAtSuggestion = 50.0, switchValueKr = 9_000.0, kind = SuggestionKind.FEE
            )
        )
        val vm = viewModel(TransactionFormKey.follow(fundId = held.fundId, recordId = 77))

        vm.uiState.test {
            val state = awaitUntil { it.loaded() && it.selectedFund != null && it.followIntro != null }
            assertEquals(SwitchOption.Decide(SwitchDecision.ForSuggestion(77, 5)), state.switchField?.option)
            assertEquals(FollowIntro(planIndex = null, buyFundName = "Billig index", amountKr = 9_000.0), state.followIntro)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `fonden ar last fran start nar nyckeln bar en fond och ett anvandarval skriver inte over den`() = runTest(dispatcher) {
        // Förifyllningen väntar på ett uppslag — under tiden får fondväljaren inte gå att använda,
        // och uppslaget får aldrig skriva över ett val (granskning #144).
        setUpPlan()
        slowFundId = held.fundId
        val vm = viewModel(TransactionFormKey(fundIsin = "SE_HELD", type = TransactionType.SALJ, suggestionRecordId = 42, prefillAmountKr = 12_500.0))

        vm.uiState.test {
            // Medan nyckelns fond och kurs läses visar ramen laddning, och fonden är redan låst.
            var state = awaitItem()
            assertTrue(state.editor.loading)
            assertTrue(state.fundLocked)
            vm.onEvent(TransactionFormEvent.FundSelected(other))
            state = awaitUntil { it.loaded() && it.selectedFund != null && it.priceText.isNotEmpty() }
            assertEquals(held, state.selectedFund)
            assertEquals("325,00", state.priceText)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Fel vid sparning (NFR-6) ---

    /** Formuläret ifyllt med [fund], 2 andelar à 150 kr — klart att spara. */
    private suspend fun ReceiveTurbine<TransactionFormUiState>.fillValidForm(vm: TransactionFormViewModel) {
        awaitUntil { it.loaded() }
        vm.onEvent(TransactionFormEvent.FundSelected(fund))
        vm.onEvent(TransactionFormEvent.SharesTextChange("2"))
        vm.onEvent(TransactionFormEvent.PriceTextChange("150"))
        awaitUntil { it.canSave }
    }

    @Test
    fun `ett sparfel sags och formularet star kvar med inmatningen`() = runTest(dispatcher) {
        addFailure = IllegalStateException("trasig")
        addGate = CompletableDeferred()
        val vm = viewModel()
        vm.uiState.test {
            fillValidForm(vm)

            vm.onEvent(TransactionFormEvent.Save)
            advanceUntilIdle()
            var state = expectMostRecentItem()
            assertTrue(state.saving)
            assertFalse("Spara är släckt medan det sparar", state.canSave)
            vm.onEvent(TransactionFormEvent.Save)
            advanceUntilIdle()
            assertEquals("ett dubbeltryck sparar inte två gånger", 1, addCalls)

            addGate!!.complete(Unit)
            state = awaitUntil { it.failure != null }
            assertEquals(DataError.Unknown, state.failure?.cause)
            assertFalse(state.saving)
            assertFalse(state.saved)
            assertEquals(fund, state.selectedFund)
            assertEquals("2", state.sharesText)
            assertEquals("150", state.priceText)
            assertTrue("ett nytt försök går att göra", state.canSave)
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(addedTransactions.isEmpty())
    }

    @Test
    fun `ett nytt forsok efter ett sparfel tar bort felet och sparar`() = runTest(dispatcher) {
        addFailure = IllegalStateException("trasig")
        val vm = viewModel()
        vm.uiState.test {
            fillValidForm(vm)
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.failure != null }
            // Ramen har visat snackbaren och kvitterat.
            vm.events.onFailureShown()

            addFailure = null
            vm.onEvent(TransactionFormEvent.Save)
            val state = awaitUntil { it.saved }
            assertEquals(null, state.failure)
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(1, addedTransactions.size)
    }

    @Test
    fun `ett avbrott under sparningen visas inte som fel`() = runTest(dispatcher) {
        // Skärmen stängs (ViewModel:n rensas) medan transaktionen skrivs: avbrottet släpps igenom och
        // blir inget sparfel.
        addGate = CompletableDeferred()
        val vm = viewModel()
        vm.uiState.test {
            fillValidForm(vm)
            vm.onEvent(TransactionFormEvent.Save)
            advanceUntilIdle()
            vm.viewModelScope.cancel()
            advanceUntilIdle()
            assertEquals(null, vm.uiState.value.failure)
            assertFalse(vm.uiState.value.saved)
            assertEquals("2", vm.uiState.value.sharesText)
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(addedTransactions.isEmpty())
    }

    // --- Läsfel, tomt läge, Sälj alla andelar och översälj (NFR-6, TRX-5, TRX-6) ---

    @Test
    fun `ett lasfel visas och Forsok igen laser fonderna pa nytt`() = runTest(dispatcher) {
        fundsFailure = IllegalStateException("trasig")
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitUntil { it.editor.loadError != null }
            assertFalse(state.canSave)
            assertFalse(state.noFunds)

            fundsFailure = null
            vm.onEvent(TransactionFormEvent.Retry)
            state = awaitUntil { it.loaded() }
            assertEquals(null, state.editor.loadError)
            assertEquals(listOf(fund), state.funds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `utan bevakade fonder ar formularet ett tomt lage`() = runTest(dispatcher) {
        funds.value = emptyList()
        val vm = viewModel()
        vm.uiState.test {
            val state = awaitUntil { !it.editor.loading }
            assertTrue(state.noFunds)

            // En fond bevakas i fondsök – formuläret visas när man kommer tillbaka.
            funds.value = listOf(fund)
            assertFalse(awaitUntil { it.funds.isNotEmpty() }.noFunds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `salj alla andelar fyller i hela innehavet med alla decimaler`() = runTest(dispatcher) {
        // Två köp och ett delsälj: 25,1234 + 15,4 − 3,0020 = 37,5214 andelar.
        own(fund, 25.1234)
        own(fund, 15.4)
        transactions.value = transactions.value + Transaction(fundId = fund.fundId, type = TransactionType.SALJ, epochDay = today.minusDays(10).toEpochDay(), shares = 3.002, pricePerShare = 120.0)
        val vm = viewModel()
        vm.uiState.test {
            awaitUntil { it.loaded() }
            vm.onEvent(TransactionFormEvent.FundSelected(fund))
            vm.onEvent(TransactionFormEvent.TypeChange(TransactionType.SALJ))
            var state = awaitUntil { it.ownedShares != null && it.selectedFund == fund }
            assertEquals(37.5214, state.ownedShares!!, 1e-9)

            vm.onEvent(TransactionFormEvent.SellAll)
            vm.onEvent(TransactionFormEvent.PriceTextChange("152,40"))
            state = awaitUntil { it.sharesText.isNotEmpty() && it.priceText == "152,40" }
            assertEquals("37,5214", state.sharesText)
            assertTrue(state.valid)
            assertEquals(null, state.editor.errorFor(TRANSACTION_SHARES))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `fler andelar an innehavet ar ett faltfel och sparas inte`() = runTest(dispatcher) {
        own(fund, 10.0)
        val vm = viewModel()
        vm.uiState.test {
            awaitUntil { it.loaded() }
            vm.onEvent(TransactionFormEvent.FundSelected(fund))
            vm.onEvent(TransactionFormEvent.TypeChange(TransactionType.SALJ))
            vm.onEvent(TransactionFormEvent.SharesTextChange("10,5"))
            vm.onEvent(TransactionFormEvent.PriceTextChange("150"))
            val state = awaitUntil { it.sharesText == "10,5" && it.priceText == "150" && it.type == TransactionType.SALJ }
            assertEquals(R.string.transaktionsform_error_oversell, state.editor.errorFor(TRANSACTION_SHARES))
            assertFalse(state.valid)
            assertFalse(state.canSave)

            vm.onEvent(TransactionFormEvent.Save)
            advanceUntilIdle()
            assertTrue(addedTransactions.isEmpty())

            // Hela innehavet går bra.
            vm.onEvent(TransactionFormEvent.SharesTextChange("10"))
            assertTrue(awaitUntil { it.sharesText == "10" }.valid)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `vid kop visas inget innehav och salj alla gor ingenting`() = runTest(dispatcher) {
        own(fund, 10.0)
        val vm = viewModel()
        vm.uiState.test {
            awaitUntil { it.loaded() }
            vm.onEvent(TransactionFormEvent.FundSelected(fund))
            vm.onEvent(TransactionFormEvent.SharesTextChange("20"))
            val state = awaitUntil { it.selectedFund == fund && it.sharesText == "20" }
            assertEquals(TransactionType.KOP, state.type)
            assertEquals(null, state.ownedShares)
            // Ett köp prövas aldrig mot innehavet.
            assertEquals(null, state.editor.errorFor(TRANSACTION_SHARES))

            vm.onEvent(TransactionFormEvent.SellAll)
            advanceUntilIdle()
            assertEquals("20", vm.uiState.value.sharesText)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett nytt formular gar inte att spara oforandrat men ett forifyllt gar`() = runTest(dispatcher) {
        setUpPlan()
        val fresh = viewModel()
        val prefilled = viewModel(TransactionFormKey(fundIsin = "SE_HELD", type = TransactionType.SALJ, suggestionRecordId = 42, prefillAmountKr = 12_500.0))
        prefilled.uiState.test {
            val state = awaitUntil { it.loaded() && it.sharesText.isNotEmpty() && it.switchField?.option != null }
            assertFalse(state.editor.isDirty)
            assertTrue(state.canSave)
            cancelAndIgnoreRemainingEvents()
        }
        fresh.uiState.test {
            val state = awaitUntil { it.loaded() }
            assertFalse(state.editor.isDirty)
            assertFalse(state.canSave)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Ändra en transaktion (TRX-10, issue #312) ---

    private val editBuy = Transaction(id = 1, fundId = fund.fundId, type = TransactionType.KOP, epochDay = 19_000, shares = 10.0, pricePerShare = 123.456789, fee = 9.0)
    private val editSale = Transaction(id = 2, fundId = fund.fundId, type = TransactionType.SALJ, epochDay = 19_100, shares = 8.0, pricePerShare = 150.0)

    /** Ändringsläget är laddat: transaktionen är läst och historiken som ändringen prövas mot. */
    private fun TransactionFormUiState.editLoaded() = editing && !editor.loading && selectedFund != null

    @Test
    fun `andra laddar transaktionen med last fond och typ och utan bytesvaljare`() = runTest(dispatcher) {
        transactions.value = listOf(editBuy, editSale)
        val vm = viewModel(TransactionFormKey.edit(editSale.id))
        vm.uiState.test {
            val state = awaitUntil { it.editLoaded() }
            assertEquals(fund, state.selectedFund)
            assertEquals(TransactionType.SALJ, state.type)
            assertTrue(state.fundLocked && state.typeLocked)
            assertFalse(state.prefilled)
            assertEquals(LocalDate.ofEpochDay(editSale.epochDay), state.date)
            assertEquals("8", state.sharesText)
            assertEquals("150,00", state.priceText)
            assertEquals("", state.feeText)
            assertEquals(null, state.switchField)
            assertEquals(null, state.ownedShares)
            assertFalse(state.linkedToSwitch)
            assertEquals(R.string.transaktionsform_title_edit_sale, state.titleRes())
            assertFalse("oförändrat går inte att spara", state.canSave)

            vm.onEvent(TransactionFormEvent.TypeChange(TransactionType.KOP))
            advanceUntilIdle()
            assertEquals(TransactionType.SALJ, vm.uiState.value.type)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en andring sparas pa plats och ett orort falt behaller sitt lagrade varde`() = runTest(dispatcher) {
        transactions.value = listOf(editBuy, editSale)
        val vm = viewModel(TransactionFormKey.edit(editBuy.id))
        vm.uiState.test {
            awaitUntil { it.editLoaded() }
            vm.onEvent(TransactionFormEvent.FeeTextChange("12"))
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.saved }
            cancelAndIgnoreRemainingEvents()
        }
        // Kursen 123,456789 stod i fältet men rördes inte: det lagrade värdet följer med exakt.
        assertEquals(listOf(editBuy.copy(fee = 12.0)), updatedTransactions)
        assertTrue("ingen ny transaktion", addedTransactions.isEmpty())
    }

    @Test
    fun `en oforandrad andring skriver inget och stanger formularet`() = runTest(dispatcher) {
        transactions.value = listOf(editBuy, editSale)
        val vm = viewModel(TransactionFormKey.edit(editBuy.id))
        vm.uiState.test {
            awaitUntil { it.editLoaded() }
            // Annan text, samma värde: formuläret är ändrat, transaktionen inte.
            vm.onEvent(TransactionFormEvent.SharesTextChange("10,0"))
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.saved }
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(updatedTransactions.isEmpty())
        assertTrue(addedTransactions.isEmpty())
    }

    @Test
    fun `en andring som gor ett senare salj oversalt sags under antalet och slacker Spara`() = runTest(dispatcher) {
        transactions.value = listOf(editBuy, editSale)
        val vm = viewModel(TransactionFormKey.edit(editBuy.id))
        vm.uiState.test {
            awaitUntil { it.editLoaded() }
            vm.onEvent(TransactionFormEvent.SharesTextChange("5"))
            val state = awaitUntil { it.negativeHolding != null }
            assertEquals(editSale.epochDay, state.negativeHolding!!.epochDay)
            assertEquals(3.0, state.negativeHolding!!.overshootShares, 1e-9)
            assertEquals(R.string.format_transaktionsform_error_negative_holding, state.editor.errorFor(TRANSACTION_SHARES))
            assertFalse(state.valid)
            assertFalse(state.canSave)
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(updatedTransactions.isEmpty())
    }

    @Test
    fun `ett flyttat kop efter saljet sags under antalet fast bara datumet rorts`() = runTest(dispatcher) {
        transactions.value = listOf(editBuy, editSale)
        val vm = viewModel(TransactionFormKey.edit(editBuy.id))
        vm.uiState.test {
            awaitUntil { it.editLoaded() }
            vm.onEvent(TransactionFormEvent.DateChange(LocalDate.ofEpochDay(editSale.epochDay + 1)))
            val state = awaitUntil { it.negativeHolding != null }
            assertEquals(8.0, state.negativeHolding!!.overshootShares, 1e-9)
            assertEquals(R.string.format_transaktionsform_error_negative_holding, state.editor.errorFor(TRANSACTION_SHARES))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en andring som skrivvagen avvisar som oversald star kvar med felet under antalet`() = runTest(dispatcher) {
        // Ett sälj till har registrerats sedan formuläret prövade historiken.
        val laterSale = Transaction(id = 3, fundId = fund.fundId, type = TransactionType.SALJ, epochDay = 19_200, shares = 3.0, pricePerShare = 150.0)
        transactions.value = listOf(editBuy, editSale)
        updateHistory = listOf(editBuy, editSale, laterSale)
        val vm = viewModel(TransactionFormKey.edit(editBuy.id))
        vm.uiState.test {
            awaitUntil { it.editLoaded() }
            vm.onEvent(TransactionFormEvent.SharesTextChange("9"))
            vm.onEvent(TransactionFormEvent.Save)
            val state = awaitUntil { it.failure != null && it.negativeHolding != null }
            assertEquals(R.string.transaktionsform_error_not_saved, state.failure?.message)
            assertEquals(laterSale.epochDay, state.negativeHolding!!.epochDay)
            assertEquals(2.0, state.negativeHolding!!.overshootShares, 1e-9)
            assertEquals(R.string.format_transaktionsform_error_negative_holding, state.editor.errorFor(TRANSACTION_SHARES))
            assertFalse(state.saved)
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(updatedTransactions.isEmpty())
    }

    @Test
    fun `en transaktion som raderats medan formularet var oppet ger finns inte langre och ingen ny rad`() = runTest(dispatcher) {
        transactions.value = listOf(editBuy, editSale)
        val vm = viewModel(TransactionFormKey.edit(editSale.id))
        vm.uiState.test {
            awaitUntil { it.editLoaded() }
            transactions.value = listOf(editBuy)
            vm.onEvent(TransactionFormEvent.FeeTextChange("5"))
            vm.onEvent(TransactionFormEvent.Save)
            val state = awaitUntil { it.failure != null }
            assertEquals(DataError.NotFound, state.failure?.cause)
            assertEquals(R.string.transaktionsform_error_gone, state.failure?.message)
            assertFalse(state.saved)
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(updatedTransactions.isEmpty())
        assertTrue(addedTransactions.isEmpty())
    }

    @Test
    fun `en transaktion som inte finns ar ett lasfel utan forsok igen`() = runTest(dispatcher) {
        transactions.value = listOf(editBuy)
        val vm = viewModel(TransactionFormKey.edit(99))
        vm.uiState.test {
            val state = awaitUntil { it.editor.loadError != null }
            assertEquals(DataError.NotFound, state.editor.loadError?.cause)
            assertFalse(state.editor.loadError!!.retryable)
            assertFalse("ingen tom fondlista i stället", state.noFunds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `datumet pa en transaktion i ett byte ar last men antalet gar att andra`() = runTest(dispatcher) {
        transactions.value = listOf(editBuy, editSale)
        openWatch(sellTransactionId = editSale.id)
        val vm = viewModel(TransactionFormKey.edit(editSale.id))
        vm.uiState.test {
            val loaded = awaitUntil { it.editLoaded() }
            assertTrue(loaded.linkedToSwitch)

            vm.onEvent(TransactionFormEvent.DateChange(LocalDate.ofEpochDay(editSale.epochDay - 3)))
            vm.onEvent(TransactionFormEvent.SharesTextChange("7"))
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.saved }
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf(editSale.copy(shares = 7.0)), updatedTransactions)
        // Likviden i bytet följer med via repositoryt — här rörs bara kopplingen inte.
        assertEquals(editSale.id, switchWatchRepo.watches.value.single().sellTransactionId)
    }

    @Test
    fun `ett byte som kopplas medan formularet ar oppet laser datumet och lagger tillbaka det lagrade`() = runTest(dispatcher) {
        transactions.value = listOf(editBuy, editSale)
        val vm = viewModel(TransactionFormKey.edit(editSale.id))
        vm.uiState.test {
            awaitUntil { it.editLoaded() }
            vm.onEvent(TransactionFormEvent.DateChange(LocalDate.ofEpochDay(editSale.epochDay - 3)))
            // Bytet startas från en annan skärm innan Spara.
            openWatch(sellTransactionId = editSale.id)
            vm.onEvent(TransactionFormEvent.Save)
            val state = awaitUntil { it.failure != null && it.linkedToSwitch }
            assertEquals(R.string.transaktionsform_date_locked, state.failure?.message)
            assertTrue(state.linkedToSwitch)
            assertEquals(LocalDate.ofEpochDay(editSale.epochDay), state.editor.value.date)
            assertFalse(state.saved)
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(updatedTransactions.isEmpty())
    }

    @Test
    fun `ett uppskattat datum som valts igen samma dag bekraftas och sparas`() = runTest(dispatcher) {
        val estimated = editBuy.copy(dateEstimated = true)
        transactions.value = listOf(estimated, editSale)
        val vm = viewModel(TransactionFormKey.edit(estimated.id))
        vm.uiState.test {
            awaitUntil { it.editLoaded() }
            vm.onEvent(TransactionFormEvent.DateChange(LocalDate.ofEpochDay(estimated.epochDay)))
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.saved }
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf(estimated.copy(dateEstimated = false)), updatedTransactions)
    }

    @Test
    fun `ett uppskattat datum ar kvar nar bara avgiften andras`() = runTest(dispatcher) {
        val estimated = editBuy.copy(dateEstimated = true)
        transactions.value = listOf(estimated, editSale)
        val vm = viewModel(TransactionFormKey.edit(estimated.id))
        vm.uiState.test {
            awaitUntil { it.editLoaded() }
            vm.onEvent(TransactionFormEvent.FeeTextChange("5"))
            vm.onEvent(TransactionFormEvent.Save)
            awaitUntil { it.saved }
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf(estimated.copy(fee = 5.0)), updatedTransactions)
    }
}
