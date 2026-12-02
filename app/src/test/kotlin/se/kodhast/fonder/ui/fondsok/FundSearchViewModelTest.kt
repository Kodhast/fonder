package se.kodhast.fonder.ui.fondsok

import app.cash.turbine.test
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import se.kodhast.fonder.data.repository.FakeInstrumentSearchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.InstrumentSearchRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.AvanzaSearchHit
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCatalog
import se.kodhast.fonder.domain.model.FundCompany
import se.kodhast.fonder.domain.model.FundFilterVocabulary
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.FundScreenQuery
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.usecase.AvanzaSearchRule
import se.kodhast.fonder.domain.usecase.FeeComparisonCalc
import se.kodhast.fonder.domain.usecase.FundNameKey
import se.kodhast.fonder.domain.usecase.SwitchPlanCalc
import se.kodhast.fonder.testing.testPreferencesRepository

@OptIn(ExperimentalCoroutinesApi::class)
class FundSearchViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val handelsbanken = FundCompany(id = FundCompany.HANDELSBANKEN_ID, name = "Handelsbanken")
    private val aberdeen = FundCompany(id = "1101", name = "Aberdeen Global Services S.A.")

    private val handelsbankenFond = Fund(fundId = "SHB0000442", name = "Handelsbanken Amerika Småbolag Tema")
    private val handelsbankenFond2 = Fund(fundId = "SHB0000627", name = "Handelsbanken Aktiv 50 (A14 NOK)")

    // Fondnamnet börjar varken med "Aberdeen" eller med SHB-prefix — den gamla
    // FundCompanyMatcher-heuristiken hade missat den helt. Källans company-filter vet bättre.
    private val extern = Fund(fundId = "0P000083RV", name = "Global Asia Pacific Equity Fund")

    private val catalog = FundCatalog(
        companies = listOf(handelsbanken, aberdeen),
        funds = listOf(handelsbankenFond, handelsbankenFond2, extern)
    )

    private val fundsByCompany = mapOf(
        FundCompany.HANDELSBANKEN_ID to listOf(handelsbankenFond, handelsbankenFond2),
        aberdeen.id to listOf(extern)
    )

    private val addedFunds = mutableListOf<Fund>()

    private open inner class FakePriceRepo : FundPriceRepository by FakeCachedPriceRepository() {
        val companyCalls = mutableListOf<String>()
        var catalogCalls = 0

        /** Källans svar på ett ISIN-uppslag (TP-9/TP-14) – fonden som Avanza-träffen sparas som. */
        var fundsByIsin: Map<String, Fund> = emptyMap()
        override suspend fun findFundByIsin(isin: String): Fund? = fundsByIsin[isin]
        override suspend fun lookupIsin(fundId: String): String? = "SE000$fundId"

        // Nullbar som i kontraktet, så en subklass kan simulera en misslyckad hämtning.
        override suspend fun fetchFundCatalog(): FundCatalog? {
            catalogCalls++
            return catalog
        }
        override suspend fun fetchFundsForCompany(companyId: String): List<Fund>? {
            companyCalls.add(companyId)
            return fundsByCompany[companyId]
        }
    }

    private val fakePriceRepo = FakePriceRepo()

    /** Redan bevakade fonder — Fondsök ska aldrig erbjuda dem som nya (issue #78). */
    private val trackedFunds = MutableStateFlow<List<Fund>>(emptyList())

    private val fakeTransactionRepo = object : TransactionRepository by FakeTransactionRepository(trackedFunds) {
        override suspend fun upsertFund(fund: Fund) {
            addedFunds.add(fund)
        }
    }

    /** Risknivåer ur metadatacachen (UI-10) — nyckel är normaliserat fondnamn, se [FundNameKey]. */
    private val fakeMetadataRepo = FakeFundMetadataRepository()
    private var cachedRiskByName: Map<String, Int> by fakeMetadataRepo::riskByFundName

    /** Fonder och börshandlade fonder hos Avanza (NAV-3, POR-11) – inga träffar om inte testet säger annat. */
    private val fakeEtfRepo = FakeInstrumentSearchRepository()

    @get:Rule
    val tempFolder = TemporaryFolder()

    /** Riktig DataStore på testets dispatcher – valet "Sök hos" sparas här (NAV-3). */
    private lateinit var preferences: PreferencesRepository

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        preferences = testPreferencesRepository(dispatcher, tempFolder, "fondsok")
    }

    /**
     * ViewModeln med [choice] sparat som senaste val. Katalogtesterna från före #327 utgår från Handelsbanken,
     * som då var förvalt; null = inget sparat val (förvalet Avanza).
     */
    private suspend fun viewModel(
        priceRepo: FundPriceRepository = fakePriceRepo,
        searchRepo: InstrumentSearchRepository = fakeEtfRepo,
        choice: FundSearchChoice? = FundSearchChoice.Company(FundCompany.HANDELSBANKEN_ID),
        picking: Boolean = false
    ): FundSearchViewModel {
        choice?.let { preferences.setFundSearchChoice(it) }
        return FundSearchViewModel(picking, priceRepo, fakeTransactionRepo, fakeMetadataRepo, searchRepo, preferences)
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `refresh hamtar om katalogen och tar sig ur ett natverksfel (UI-11)`() = runTest(dispatcher) {
        // Ett nätverksfel är den vanligaste anledningen att dra — och innan UI-11 fanns ingen
        // väg ur det utan att lämna skärmen och komma tillbaka.
        var fail = true
        val flakyRepo = object : FakePriceRepo() {
            override suspend fun fetchFundCatalog(): FundCatalog? = if (fail) null else catalog
        }
        val vm = viewModel(flakyRepo)

        vm.uiState.test {
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            assertEquals(DataError.Network, state.error?.cause)

            fail = false
            vm.onEvent(FundSearchEvent.Refresh)
            // Listan är laddning tills både katalogen och förvalt bolag hämtats (NFR-6).
            while (state.loading || state.error != null) state = awaitItem()

            assertNull(state.error)
            assertTrue(state.results.isNotEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Forsok igen visar laddning i stallet for felet och hamtar om katalogen (NFR-6)`() = runTest(dispatcher) {
        var fail = true
        val flakyRepo = object : FakePriceRepo() {
            override suspend fun fetchFundCatalog(): FundCatalog? = if (fail) null else catalog
        }
        val vm = viewModel(flakyRepo)

        vm.uiState.test {
            var state = awaitItem()
            // Första hämtningen är listans laddning, inte en dragning (UI-11).
            assertFalse(state.refreshing)
            while (state.loading) state = awaitItem()
            assertEquals(DataError.Network, state.error?.cause)

            fail = false
            vm.onEvent(FundSearchEvent.Retry)
            state = awaitItem()
            assertTrue("felet ersätts av laddning medan katalogen hämtas", state.loading)
            assertNull(state.error)
            while (state.loading) {
                assertFalse("Försök igen är ingen dragning", state.refreshing)
                state = awaitItem()
            }
            assertTrue(state.results.isNotEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `sparat val Handelsbanken visar bolagets lista fran kallans bolagsfilter`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.selectedCompany == null) state = awaitItem()

            assertEquals(handelsbanken, state.selectedCompany)
            assertEquals(listOf(FundCompany.HANDELSBANKEN_ID), fakePriceRepo.companyCalls)
            assertEquals(2, state.results.size)
            assertTrue(state.results.none { it.fundId == extern.fundId })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `byte av fondbolag hamtar bolagets fonder fran kallan`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.selectedCompany == null) state = awaitItem()

            vm.onEvent(FundSearchEvent.ChoiceSelected(FundSearchChoice.Company(aberdeen.id)))
            state = awaitItem()
            while (state.loading || state.selectedCompany != aberdeen) state = awaitItem()
            assertTrue(aberdeen.id in fakePriceRepo.companyCalls)
            assertEquals(listOf(extern.fundId), state.results.map { it.fundId })

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Alla fondbolag visar hela katalogen utan nytt anrop`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.selectedCompany == null) state = awaitItem()
            val callsBefore = fakePriceRepo.companyCalls.size

            vm.onEvent(FundSearchEvent.ChoiceSelected(FundSearchChoice.AllCompanies))
            state = awaitItem()
            while (state.choice != FundSearchChoice.AllCompanies || state.loading) state = awaitItem()

            assertEquals(3, state.results.size)
            assertNull(state.selectedCompany)
            assertEquals(callsBefore, fakePriceRepo.companyCalls.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `misslyckad bolagshamtning behaller foregaende lista`() = runTest(dispatcher) {
        val failing = object : FakePriceRepo() {
            override suspend fun fetchFundsForCompany(companyId: String): List<Fund>? = if (companyId == FundCompany.HANDELSBANKEN_ID) super.fetchFundsForCompany(companyId) else null
        }
        val vm = viewModel(failing)
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.selectedCompany == null) state = awaitItem()
            assertEquals(2, state.results.size)

            vm.onEvent(FundSearchEvent.ChoiceSelected(FundSearchChoice.Company(aberdeen.id)))
            state = awaitItem()
            while (state.loading || state.selectedCompany != aberdeen) state = awaitItem()

            // Tom vy vore fel — vi vet inte att bolaget saknar fonder, bara att hämtningen sprack.
            assertEquals(2, state.results.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `sok filtrerar inom valt fondbolag pa namn`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.selectedCompany == null) state = awaitItem()

            vm.onEvent(FundSearchEvent.QueryChange("Amerika"))
            state = awaitItem()
            while (state.query != "Amerika") state = awaitItem()
            assertEquals(1, state.results.size)
            assertEquals(handelsbankenFond.fundId, state.results.first().fundId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `addFund lagger till fonden med isin fran kallan och markerar den som tillagd`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.selectedCompany == null) state = awaitItem()

            vm.onEvent(FundSearchEvent.AddFund(handelsbankenFond))
            state = awaitItem()
            while (handelsbankenFond.fundId !in state.addedFundIds) state = awaitItem()

            // ISIN hämtas från fondsidan direkt vid tillägg (TP-18) — inget namnbaserat
            // förslag behöver bekräftas i Fonddetalj först.
            assertEquals(listOf(handelsbankenFond.copy(isin = "SE000SHB0000442")), addedFunds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en redan bevakad fond visas som tillagd utan att laggas till igen`() = runTest(dispatcher) {
        // Regression (issue #78): addedFundIds fylldes bara av den här sessionens tillägg, så en
        // fond man redan ägde visades utan bock och med "Lägg till" kvar — samma väg som #75:s
        // fynd H (raderat ISIN) gick.
        trackedFunds.value = listOf(handelsbankenFond)
        val vm = viewModel()

        vm.uiState.test {
            var state = awaitItem()
            while (handelsbankenFond.fundId !in state.addedFundIds) state = awaitItem()

            assertTrue(handelsbankenFond2.fundId !in state.addedFundIds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en fond som bevakas senare markeras utan att vyn behover skapas om`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.uiState.test {
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            assertTrue(state.addedFundIds.isEmpty())

            trackedFunds.value = listOf(handelsbankenFond)

            state = awaitItem()
            while (handelsbankenFond.fundId !in state.addedFundIds) state = awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `misslyckad kataloghamtning markeras som fel, inte som noll traffar`() = runTest(dispatcher) {
        // Regression (issue #78): samma tomma vy visades för nätverksfel och "inga träffar", så
        // ett trasigt nät såg ut som att fonden inte fanns.
        val failingRepo = object : FakePriceRepo() {
            override suspend fun fetchFundCatalog(): FundCatalog? = null
        }
        val vm = viewModel(failingRepo)

        vm.uiState.test {
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            // Ett nätverksfel (NFR-6) med fondsökens egen text, skilt från "inga träffar".
            val error = checkNotNull(state.error)
            assertEquals(DataError.Network, error.cause)
            assertEquals(R.string.fondsok_load_failed_body, error.message)
            assertTrue(error.retryable)
            assertTrue(state.results.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `lyckad kataloghamtning markeras inte som fel`() = runTest(dispatcher) {
        val vm = viewModel()

        vm.uiState.test {
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertNull(state.error)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Risknivå på träffraden (UI-10, issue #85) ---

    @Test
    fun `visar cachad risknniva for en traff via normaliserat fondnamn`() = runTest(dispatcher) {
        // Cachens namn kommer från en annan källa än katalogens och skiljer sig i skiljetecken
        // och versaler — normaliseringen ska överbrygga just den sortens skillnad.
        cachedRiskByName = mapOf(FundNameKey.of("handelsbanken aktiv 50 a14 nok") to 4)

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.riskLevels.isEmpty()) state = awaitItem()

            assertEquals(4, state.riskLevels[handelsbankenFond2.fundId])
            assertNull("Fond utan cachad metadata ska sakna risknivå, aldrig gissas", state.riskLevels[handelsbankenFond.fundId])
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `tom cache ger inga risknivaer alls`() = runTest(dispatcher) {
        cachedRiskByName = emptyMap()

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertTrue(state.riskLevels.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }
    // --- Börshandlade fonder hos Avanza (POR-11, issue #304) ---

    private val nt100 = AvanzaSearchHit("9001", "Nordisk Teknik 100 UCITS ETF", InstrumentType.ETF, "IE0000NT1001", "SEK", "NT100", "Stockholmsbörsen")
    private val alpin = AvanzaSearchHit("9002", "Alpin Världsindex UCITS ETF", InstrumentType.ETF, null, "EUR", "ALPW", "Xetra")

    /** ViewModeln med en prenumerant på tillståndet och katalogen färdighämtad. */
    private suspend fun TestScope.loadedViewModel(
        choice: FundSearchChoice? = FundSearchChoice.Company(FundCompany.HANDELSBANKEN_ID),
        picking: Boolean = false,
        priceRepo: FundPriceRepository = fakePriceRepo
    ): FundSearchViewModel {
        val vm = viewModel(priceRepo = priceRepo, choice = choice, picking = picking)
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `ETF-träff visas med risknivån när katalogen saknar träff`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("NT100" to listOf(nt100))
        fakeEtfRepo.riskByOrderbookId = mapOf(nt100.orderbookId to 5)
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.QueryChange("NT100"))
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.results.isEmpty())
        assertEquals(listOf(nt100.copy(riskLevel = 5, detailsLoaded = true)), state.avanzaHits)
    }

    @Test
    fun `ETF utan notering i kronor visas utan risknivå`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("Alpin" to listOf(alpin))
        fakeEtfRepo.riskByOrderbookId = mapOf(alpin.orderbookId to 4)
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.QueryChange("Alpin"))
        advanceUntilIdle()

        assertEquals(listOf(alpin), vm.uiState.value.avanzaHits)
        assertTrue("risknivån hämtas bara för en ETF som kan läggas till", fakeEtfRepo.detailCalls.isEmpty())
    }

    @Test
    fun `ingen ETF-sökning för sökord under gränsen`() = runTest(dispatcher) {
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.QueryChange("NT"))
        advanceUntilIdle()

        assertTrue(fakeEtfRepo.searches.isEmpty())
        assertTrue(vm.uiState.value.avanzaHits.isEmpty())
    }

    @Test
    fun `ETF-sökningen väntar tills skrivandet stannat och söker en gång`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("NT100" to listOf(nt100))
        val vm = loadedViewModel()

        listOf("NT1", "NT10", "NT100").forEach { query ->
            vm.onEvent(FundSearchEvent.QueryChange(query))
            advanceTimeBy(AvanzaSearchRule.DEBOUNCE_MILLIS / 2)
        }
        runCurrent()
        assertTrue("ingen sökning före fördröjningen", fakeEtfRepo.searches.isEmpty())

        advanceTimeBy(AvanzaSearchRule.DEBOUNCE_MILLIS)
        runCurrent()
        assertEquals(listOf("NT100"), fakeEtfRepo.searches)
        assertEquals(listOf(nt100), vm.uiState.value.avanzaHits.map { it.copy(riskLevel = null, detailsLoaded = false) })
    }

    @Test
    fun `katalogträff ger ingen ETF-sökning och tömmer ETF-kortet`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("Amerikas" to listOf(nt100))
        val vm = loadedViewModel()
        vm.onEvent(FundSearchEvent.QueryChange("Amerikas"))
        advanceUntilIdle()
        assertEquals(listOf(nt100), vm.uiState.value.avanzaHits.map { it.copy(riskLevel = null, detailsLoaded = false) })

        // "Amerika" finns i katalogen (Handelsbanken Amerika Småbolag Tema).
        vm.onEvent(FundSearchEvent.QueryChange("Amerika"))
        advanceUntilIdle()

        assertEquals(listOf("Amerikas"), fakeEtfRepo.searches)
        assertTrue(vm.uiState.value.avanzaHits.isEmpty())
    }

    @Test
    fun `ETF-träffar för ett sökord som slutat gälla skrivs aldrig`() = runTest(dispatcher) {
        // Fönstret: sökordet försvinner (katalogträff) och kortet töms direkt, men den pågående sökningen
        // avbryts först när det nya läget nått collectLatest genom debounce. Hur många steg det är beror på
        // kotlinx interna kedja, så sökningen släpps efter vart och ett av de första stegen.
        for (steps in 0..10) {
            val gate = CompletableDeferred<Unit>()
            val etfRepo = FakeInstrumentSearchRepository(hitsByQuery = mapOf("Amerikas" to listOf(nt100))).apply { gates = mapOf("Amerikas" to gate) }
            val vm = viewModel(searchRepo = etfRepo)
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()
            vm.onEvent(FundSearchEvent.QueryChange("Amerikas"))
            advanceTimeBy(AvanzaSearchRule.DEBOUNCE_MILLIS + 1)
            runCurrent()
            assertEquals("sökningen pågår", listOf("Amerikas"), etfRepo.searches)

            // "Amerika" finns i katalogen (Handelsbanken Amerika Småbolag Tema): inget ETF-sökord längre.
            vm.onEvent(FundSearchEvent.QueryChange("Amerika"))
            launch {
                repeat(steps) { yield() }
                gate.complete(Unit)
            }
            advanceUntilIdle()

            assertTrue("släppt efter $steps steg: träffar för ett inaktuellt sökord", vm.uiState.value.avanzaHits.isEmpty())
            collector.cancel()
        }
    }

    @Test
    fun `ETF-träffar töms direkt när sökordet byts till ett annat ETF-sökord`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("NT100" to listOf(nt100))
        val vm = viewModel()
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()
        vm.onEvent(FundSearchEvent.QueryChange("NT100"))
        advanceUntilIdle()
        assertEquals(listOf(nt100), vm.uiState.value.avanzaHits.map { it.copy(riskLevel = null, detailsLoaded = false) })

        // Nytt sökord utan katalogträff: de gamla träffarna får inte stå kvar under fördröjningen.
        vm.onEvent(FundSearchEvent.QueryChange("QQQZZ"))
        runCurrent()

        assertTrue(vm.uiState.value.avanzaHits.isEmpty())
    }

    @Test
    fun `en fond hos ett annat fondbolag ger ingen ETF-sökning`() = runTest(dispatcher) {
        // Handelsbanken är förvalt; "Global Asia" finns bara hos Aberdeen. Bedömt mot bolagets lista gav det
        // en ETF-sökning – och ETF:er som inte hade med sökordet att göra.
        fakeEtfRepo.hitsByQuery = mapOf("Global Asia" to listOf(nt100))
        val vm = loadedViewModel()
        assertEquals(handelsbanken, vm.uiState.value.selectedCompany)

        vm.onEvent(FundSearchEvent.QueryChange("Global Asia"))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.results.isEmpty())
        assertTrue(fakeEtfRepo.searches.isEmpty())
        assertTrue(vm.uiState.value.avanzaHits.isEmpty())
    }

    @Test
    fun `lägga till en ETF sparar den som ETF med ISIN som fundId och bockar den`() = runTest(dispatcher) {
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.AddAvanzaHit(nt100))
        advanceUntilIdle()

        assertEquals(
            listOf(Fund(fundId = "IE0000NT1001", name = "Nordisk Teknik 100 UCITS ETF", currency = "SEK", isin = "IE0000NT1001", instrumentType = InstrumentType.ETF)),
            addedFunds
        )
        assertTrue("IE0000NT1001" in vm.uiState.value.addedFundIds)
    }

    @Test
    fun `en ETF i annan valuta läggs aldrig till`() = runTest(dispatcher) {
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.AddAvanzaHit(alpin))
        advanceUntilIdle()

        assertTrue(addedFunds.isEmpty())
    }

    // --- Valet "Sök hos" och fonder hos Avanza (NAV-3, issue #327) ---

    private val globalIndex = AvanzaSearchHit(
        "5001", "Nordisk Global Index", InstrumentType.FUND, "SE0000NGI001", "SEK",
        riskLevel = 4, indexFund = true, region = "Global", detailsLoaded = true
    )
    private val dollarranta = AvanzaSearchHit("5003", "Nordisk Dollarränta (USD)", InstrumentType.FUND, null, "SEK")

    @Test
    fun `utan sparat val är Avanza förvalt och inget söks utan sökord`() = runTest(dispatcher) {
        val vm = loadedViewModel(choice = null)

        val state = vm.uiState.value
        assertEquals(FundSearchChoice.Avanza, state.choice)
        assertNull(state.selectedCompany)
        assertNull("inget sökord – bara anvisningen", state.avanza.term)
        assertFalse(state.avanza.searching)
        assertTrue(fakeEtfRepo.searches.isEmpty())
        assertTrue(fakePriceRepo.companyCalls.isEmpty())
    }

    @Test
    fun `med Avanza valt söks varje sökord från tre tecken efter fördröjningen, även när katalogen har träff`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("Han" to listOf(globalIndex))
        val vm = loadedViewModel(choice = null)

        vm.onEvent(FundSearchEvent.QueryChange("Ha"))
        advanceUntilIdle()
        assertTrue(fakeEtfRepo.searches.isEmpty())

        // "Han" finns i katalogen (Handelsbanken …) – med valet Avanza spelar det ingen roll.
        vm.onEvent(FundSearchEvent.QueryChange("Han"))
        runCurrent()
        assertTrue("laddning medan fördröjningen löper", vm.uiState.value.avanza.searching)
        advanceTimeBy(AvanzaSearchRule.DEBOUNCE_MILLIS - 1)
        runCurrent()
        assertTrue(fakeEtfRepo.searches.isEmpty())
        advanceUntilIdle()

        assertEquals(listOf("Han"), fakeEtfRepo.searches)
        assertEquals(listOf(globalIndex), vm.uiState.value.avanzaHits)
        assertFalse(vm.uiState.value.avanza.searching)
    }

    @Test
    fun `en fonds ISIN och risknivå slås upp efter att träffarna visats`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("Dollar" to listOf(globalIndex, dollarranta))
        fakeEtfRepo.isinByOrderbookId = mapOf(dollarranta.orderbookId to "LU0000NDR003")
        fakeEtfRepo.riskByOrderbookId = mapOf(dollarranta.orderbookId to 2)
        val vm = loadedViewModel(choice = null)

        vm.onEvent(FundSearchEvent.QueryChange("Dollar"))
        advanceUntilIdle()

        // Bara träffen som saknade något slås upp – inte den som fondlistan redan gav.
        assertEquals(listOf(dollarranta.orderbookId), fakeEtfRepo.detailCalls)
        assertEquals(
            listOf(globalIndex, dollarranta.copy(isin = "LU0000NDR003", riskLevel = 2, detailsLoaded = true)),
            vm.uiState.value.avanzaHits
        )
    }

    @Test
    fun `katalogfel stoppar inte sökningen hos Avanza`() = runTest(dispatcher) {
        val failingCatalog = object : FakePriceRepo() {
            override suspend fun fetchFundCatalog(): FundCatalog? = null
        }
        fakeEtfRepo.hitsByQuery = mapOf("Nordisk" to listOf(globalIndex))
        val vm = viewModel(priceRepo = failingCatalog, choice = null)
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()
        assertEquals(DataError.Network, vm.uiState.value.error?.cause)

        vm.onEvent(FundSearchEvent.QueryChange("Nordisk"))
        advanceUntilIdle()

        assertEquals(listOf(globalIndex), vm.uiState.value.avanzaHits)
        assertNull(vm.uiState.value.avanza.error)
    }

    @Test
    fun `fel hos Avanza visas med valet Avanza och Försök igen söker om`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("Nordisk" to listOf(globalIndex))
        fakeEtfRepo.failing = setOf("Nordisk")
        val vm = loadedViewModel(choice = null)

        vm.onEvent(FundSearchEvent.QueryChange("Nordisk"))
        advanceUntilIdle()
        val error = checkNotNull(vm.uiState.value.avanza.error)
        assertEquals(DataError.Network, error.cause)
        assertTrue(error.retryable)

        fakeEtfRepo.failing = emptySet()
        vm.onEvent(FundSearchEvent.Retry)
        runCurrent()
        assertTrue(vm.uiState.value.avanza.searching)
        assertNull(vm.uiState.value.avanza.error)
        advanceUntilIdle()

        assertEquals(listOf("Nordisk", "Nordisk"), fakeEtfRepo.searches)
        assertEquals(listOf(globalIndex), vm.uiState.value.avanzaHits)
        assertEquals("Försök igen hämtar inte om katalogen", 1, fakePriceRepo.catalogCalls)
    }

    @Test
    fun `ett sparat val läses och ett nytt val sparas`() = runTest(dispatcher) {
        val vm = loadedViewModel(choice = FundSearchChoice.Company(aberdeen.id))
        assertEquals(aberdeen, vm.uiState.value.selectedCompany)
        assertEquals(listOf(extern.fundId), vm.uiState.value.results.map { it.fundId })

        vm.onEvent(FundSearchEvent.ChoiceSelected(FundSearchChoice.AllCompanies))
        advanceUntilIdle()
        assertEquals(FundSearchChoice.AllCompanies, preferences.fundSearchChoice.first())

        vm.onEvent(FundSearchEvent.ChoiceSelected(FundSearchChoice.Avanza))
        advanceUntilIdle()
        assertEquals(FundSearchChoice.Avanza, preferences.fundSearchChoice.first())
        assertEquals(FundSearchChoice.Avanza, vm.uiState.value.choice)
    }

    @Test
    fun `ett sparat bolag som inte längre finns i katalogen ger Avanza`() = runTest(dispatcher) {
        val vm = loadedViewModel(choice = FundSearchChoice.Company("BORTA"))

        val state = vm.uiState.value
        assertEquals(FundSearchChoice.Avanza, state.choice)
        assertTrue(fakePriceRepo.companyCalls.isEmpty())
        // Katalogläget avslutas: ingen laddning kvar och katalogen står klar bakom valet.
        assertFalse("katalogen laddar inte längre", state.loading)
        assertNull(state.error)
        assertEquals(catalog.funds, state.results)
    }

    @Test
    fun `ett sparat bolag vars lista inte kommer visar felet, inte inga träffar, och ingen reservsökning`() = runTest(dispatcher) {
        // Regression (issue #78): ett nätverksfel får aldrig se ut som ett tomt sökresultat.
        val failingCompany = object : FakePriceRepo() {
            override suspend fun fetchFundsForCompany(companyId: String): List<Fund>? = null
        }
        fakeEtfRepo.hitsByQuery = mapOf("QQQZZ" to listOf(globalIndex))
        val vm = loadedViewModel(priceRepo = failingCompany)

        val error = checkNotNull(vm.uiState.value.error)
        assertEquals(DataError.Network, error.cause)
        assertEquals(R.string.fondsok_load_failed_body, error.message)
        assertFalse(vm.uiState.value.loading)

        // Utan bolagets lista vet vi inte om katalogen har fonden – ingen reservsökning hos Avanza.
        vm.onEvent(FundSearchEvent.QueryChange("QQQZZ"))
        advanceUntilIdle()
        assertTrue(fakeEtfRepo.searches.isEmpty())
        assertTrue(vm.uiState.value.avanzaHits.isEmpty())
    }

    @Test
    fun `dra ned behåller bolagets lista när den nya hämtningen av den misslyckas (POR-3)`() = runTest(dispatcher) {
        var fail = false
        val flaky = object : FakePriceRepo() {
            override suspend fun fetchFundsForCompany(companyId: String): List<Fund>? = if (fail) null else super.fetchFundsForCompany(companyId)
        }
        val vm = loadedViewModel(priceRepo = flaky)
        val shown = vm.uiState.value.results
        assertTrue(shown.isNotEmpty())

        fail = true
        vm.onEvent(FundSearchEvent.Refresh)
        advanceUntilIdle()

        assertNull(vm.uiState.value.error)
        assertEquals(shown, vm.uiState.value.results)
        assertFalse(vm.uiState.value.loading)
    }

    @Test
    fun `ett oväntat fel i sökningen hos Avanza har fondsökens text`() = runTest(dispatcher) {
        val failing = object : InstrumentSearchRepository by fakeEtfRepo {
            override suspend fun search(query: String): Result<List<AvanzaSearchHit>> = Result.failure(DataError.Unknown)
        }
        val vm = viewModel(searchRepo = failing, choice = null)
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onEvent(FundSearchEvent.QueryChange("Nordisk"))
        advanceUntilIdle()

        assertEquals(R.string.fondsok_load_failed_body, vm.uiState.value.avanza.error?.message)
    }

    @Test
    fun `i väljarläget lämnas en fond hos Avanza med guidens valuta, som när den läggs till`() = runTest(dispatcher) {
        val searchRepo = object : InstrumentSearchRepository by fakeEtfRepo {
            override suspend fun details(hit: AvanzaSearchHit): AvanzaSearchHit = hit.copy(currency = "USD", detailsLoaded = true)
        }
        val vm = viewModel(searchRepo = searchRepo, choice = null, picking = true)
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()
        val picked = mutableListOf<Fund>()

        vm.onEvent(FundSearchEvent.PickAvanzaHit(dollarranta.copy(isin = "LU0000NDR003")) { picked += it })
        advanceUntilIdle()

        assertEquals(
            listOf(Fund(fundId = "LU0000NDR003", name = "Nordisk Dollarränta (USD)", currency = "USD", isin = "LU0000NDR003", instrumentType = InstrumentType.FUND)),
            picked
        )
        assertTrue("väljarläget sparar ingen fond", addedFunds.isEmpty())
    }

    @Test
    fun `Försök igen efter ett misslyckat sparat bolag hämtar bolagets lista`() = runTest(dispatcher) {
        var fail = true
        val flaky = object : FakePriceRepo() {
            override suspend fun fetchFundsForCompany(companyId: String): List<Fund>? = if (fail) null else super.fetchFundsForCompany(companyId)
        }
        val vm = loadedViewModel(priceRepo = flaky)
        assertEquals(DataError.Network, vm.uiState.value.error?.cause)

        fail = false
        vm.onEvent(FundSearchEvent.Retry)
        advanceUntilIdle()

        assertNull(vm.uiState.value.error)
        assertEquals(listOf(handelsbankenFond, handelsbankenFond2), vm.uiState.value.results)
    }

    @Test
    fun `i väljarläget läses det sparade valet men ett byte sparas inte (HEM-10, ANA-13)`() = runTest(dispatcher) {
        val vm = loadedViewModel(choice = FundSearchChoice.Company(aberdeen.id), picking = true)
        assertEquals(aberdeen, vm.uiState.value.selectedCompany)

        vm.onEvent(FundSearchEvent.ChoiceSelected(FundSearchChoice.Avanza))
        advanceUntilIdle()

        assertEquals("valet gäller på skärmen", FundSearchChoice.Avanza, vm.uiState.value.choice)
        assertEquals("men sparas inte", FundSearchChoice.Company(aberdeen.id), preferences.fundSearchChoice.first())
    }

    @Test
    fun `ett svar från Avanza som inte går att tolka säger inte Kontrollera uppkopplingen`() = runTest(dispatcher) {
        val unreadable = object : InstrumentSearchRepository by fakeEtfRepo {
            override suspend fun search(query: String): Result<List<AvanzaSearchHit>> = Result.failure(DataError.SourceUnreadable)
        }
        val vm = viewModel(searchRepo = unreadable, choice = null)
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onEvent(FundSearchEvent.QueryChange("Nordisk"))
        advanceUntilIdle()

        val error = checkNotNull(vm.uiState.value.avanza.error)
        assertEquals(DataError.SourceUnreadable, error.cause)
        assertEquals(R.string.fondsok_avanza_unreadable_body, error.message)
        assertTrue(error.retryable)
    }

    @Test
    fun `byte från Avanza till ett fondbolag ger katalogen och tömmer träffarna hos Avanza`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("Amerika" to listOf(globalIndex))
        val vm = loadedViewModel(choice = null)
        vm.onEvent(FundSearchEvent.QueryChange("Amerika"))
        advanceUntilIdle()
        assertEquals(listOf(globalIndex), vm.uiState.value.avanzaHits)

        vm.onEvent(FundSearchEvent.ChoiceSelected(FundSearchChoice.Company(FundCompany.HANDELSBANKEN_ID)))
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(handelsbanken, state.selectedCompany)
        assertEquals(listOf(handelsbankenFond.fundId), state.results.map { it.fundId })
        // "Amerika" har katalogträff: ingen reservsökning, och de gamla träffarna står inte kvar.
        assertTrue(state.avanzaHits.isEmpty())
        assertEquals(listOf("Amerika"), fakeEtfRepo.searches)
    }

    @Test
    fun `reservsökningen bakom katalogen ger även vanliga fonder`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("Nordisk" to listOf(globalIndex, nt100))
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.QueryChange("Nordisk"))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.results.isEmpty())
        assertEquals(listOf(globalIndex.orderbookId, nt100.orderbookId), vm.uiState.value.avanzaHits.map { it.orderbookId })
    }

    @Test
    fun `träffar hos Avanza för ett sökord som slutat gälla skrivs aldrig`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val searchRepo = FakeInstrumentSearchRepository(hitsByQuery = mapOf("Nordisk" to listOf(globalIndex), "Nordisk T" to listOf(nt100)))
            .apply { gates = mapOf("Nordisk" to gate) }
        val vm = viewModel(searchRepo = searchRepo, choice = null)
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()
        vm.onEvent(FundSearchEvent.QueryChange("Nordisk"))
        advanceTimeBy(AvanzaSearchRule.DEBOUNCE_MILLIS + 1)
        runCurrent()
        assertEquals("sökningen pågår", listOf("Nordisk"), searchRepo.searches)

        vm.onEvent(FundSearchEvent.QueryChange("Nordisk T"))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue("träffarna för det gamla sökordet skrivs inte", vm.uiState.value.avanzaHits.isEmpty())
        assertTrue(vm.uiState.value.avanza.searching)

        advanceUntilIdle()
        assertEquals(listOf(nt100.orderbookId), vm.uiState.value.avanzaHits.map { it.orderbookId })
    }

    @Test
    fun `en fond hos Avanza sparas som ISIN-matchad fond med fondens valuta`() = runTest(dispatcher) {
        fakePriceRepo.fundsByIsin = mapOf(
            "LU0000NDR003" to Fund(fundId = "LU0000NDR003", name = "Nordisk Dollarränta (USD)", currency = "USD", isin = "LU0000NDR003")
        )
        val vm = loadedViewModel(choice = null)

        vm.onEvent(FundSearchEvent.AddAvanzaHit(dollarranta.copy(isin = "LU0000NDR003", detailsLoaded = true)))
        advanceUntilIdle()

        assertEquals(
            listOf(Fund(fundId = "LU0000NDR003", name = "Nordisk Dollarränta (USD)", currency = "USD", isin = "LU0000NDR003", instrumentType = InstrumentType.FUND)),
            addedFunds
        )
        assertTrue("LU0000NDR003" in vm.uiState.value.addedFundIds)
    }

    @Test
    fun `en fond hos Avanza sparas med träffens uppgifter när ISIN-uppslaget inte ger något`() = runTest(dispatcher) {
        val vm = loadedViewModel(choice = null)

        vm.onEvent(FundSearchEvent.AddAvanzaHit(globalIndex))
        advanceUntilIdle()

        assertEquals(
            listOf(Fund(fundId = "SE0000NGI001", name = "Nordisk Global Index", currency = "SEK", isin = "SE0000NGI001", instrumentType = InstrumentType.FUND)),
            addedFunds
        )
    }

    @Test
    fun `en fond hos Avanza sparas med guidens valuta när ISIN-uppslaget misslyckas och guiden inte hunnit slås upp`() = runTest(dispatcher) {
        // Samma valuta som findFundByIsin hade gett (guidens), inte söksvarets kronor.
        val searchRepo = object : InstrumentSearchRepository by fakeEtfRepo {
            override suspend fun details(hit: AvanzaSearchHit): AvanzaSearchHit = hit.copy(currency = "USD", detailsLoaded = true)
        }
        val vm = viewModel(searchRepo = searchRepo, choice = null)
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onEvent(FundSearchEvent.AddAvanzaHit(dollarranta.copy(isin = "LU0000NDR003")))
        advanceUntilIdle()

        assertEquals(
            listOf(Fund(fundId = "LU0000NDR003", name = "Nordisk Dollarränta (USD)", currency = "USD", isin = "LU0000NDR003", instrumentType = InstrumentType.FUND)),
            addedFunds
        )
    }

    @Test
    fun `en katalogfond som redan finns med ISIN som fundId läggs inte till igen`() = runTest(dispatcher) {
        // Tillagd via Avanza (fundId = ISIN); katalogens rad saknar ISIN tills det slagits upp (TP-18).
        trackedFunds.value = listOf(Fund(fundId = "SE000SHB0000442", name = "Handelsbanken Amerika Småbolag Tema", isin = "SE000SHB0000442"))
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.AddFund(handelsbankenFond))
        advanceUntilIdle()

        assertTrue("ingen dubblett", addedFunds.isEmpty())
        assertTrue("raden visas som tillagd", handelsbankenFond.fundId in vm.uiState.value.addedFundIds)
    }

    @Test
    fun `en fond hos Avanza utan ISIN läggs aldrig till`() = runTest(dispatcher) {
        val vm = loadedViewModel(choice = null)

        vm.onEvent(FundSearchEvent.AddAvanzaHit(dollarranta.copy(detailsLoaded = true)))
        advanceUntilIdle()

        assertTrue(addedFunds.isEmpty())
    }

    @Test
    fun `samma ISIN under ett fondlista-id visas som tillagd och läggs inte till igen`() = runTest(dispatcher) {
        trackedFunds.value = listOf(Fund(fundId = "SHB0000999", name = "Nordisk Global Index A", isin = "SE0000NGI001"))
        fakeEtfRepo.hitsByQuery = mapOf("Nordisk" to listOf(globalIndex))
        val vm = loadedViewModel(choice = null)
        vm.onEvent(FundSearchEvent.QueryChange("Nordisk"))
        advanceUntilIdle()
        assertTrue("SE0000NGI001" in vm.uiState.value.addedFundIds)

        vm.onEvent(FundSearchEvent.AddAvanzaHit(globalIndex))
        advanceUntilIdle()

        assertTrue("ingen dubblett", addedFunds.isEmpty())
    }
}
