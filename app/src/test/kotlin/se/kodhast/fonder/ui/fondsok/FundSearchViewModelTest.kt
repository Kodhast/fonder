package se.kodhast.fonder.ui.fondsok

import app.cash.turbine.test
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Test
import se.kodhast.fonder.R
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeEtfSearchRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.EtfSearchHit
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCatalog
import se.kodhast.fonder.domain.model.FundCompany
import se.kodhast.fonder.domain.model.FundFilterVocabulary
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.FundScreenQuery
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.usecase.EtfSearchRule
import se.kodhast.fonder.domain.usecase.FeeComparisonCalc
import se.kodhast.fonder.domain.usecase.FundNameKey
import se.kodhast.fonder.domain.usecase.SwitchPlanCalc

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
        override suspend fun lookupIsin(fundId: String): String? = "SE000$fundId"

        // Nullbar som i kontraktet, så en subklass kan simulera en misslyckad hämtning.
        override suspend fun fetchFundCatalog(): FundCatalog? = catalog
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

    /** Börshandlade fonder hos Avanza (POR-11, issue #304) – inga träffar om inte testet säger annat. */
    private val fakeEtfRepo = FakeEtfSearchRepository()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `refresh hamtar om katalogen och tar sig ur ett natverksfel (UI-11)`() = runTest(dispatcher) {
        // Ett nätverksfel är den vanligaste anledningen att dra — och innan UI-11 fanns ingen
        // väg ur det utan att lämna skärmen och komma tillbaka.
        var fail = true
        val flakyRepo = object : FakePriceRepo() {
            override suspend fun fetchFundCatalog(): FundCatalog? = if (fail) null else catalog
        }
        val vm = FundSearchViewModel(false, flakyRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)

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
        val vm = FundSearchViewModel(false, flakyRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)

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
    fun `Handelsbanken ar forvalt bolag och listan kommer fran kallans bolagsfilter`() = runTest(dispatcher) {
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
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
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.selectedCompany == null) state = awaitItem()

            vm.onEvent(FundSearchEvent.CompanySelected(aberdeen))
            state = awaitItem()
            while (state.loading || state.selectedCompany != aberdeen) state = awaitItem()
            assertTrue(aberdeen.id in fakePriceRepo.companyCalls)
            assertEquals(listOf(extern.fundId), state.results.map { it.fundId })

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Alla fondbolag visar hela katalogen utan nytt anrop`() = runTest(dispatcher) {
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.selectedCompany == null) state = awaitItem()
            val callsBefore = fakePriceRepo.companyCalls.size

            vm.onEvent(FundSearchEvent.CompanySelected(null))
            state = awaitItem()
            while (state.selectedCompany != null) state = awaitItem()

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
        val vm = FundSearchViewModel(false, failing, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading || state.selectedCompany == null) state = awaitItem()
            assertEquals(2, state.results.size)

            vm.onEvent(FundSearchEvent.CompanySelected(aberdeen))
            state = awaitItem()
            while (state.loading || state.selectedCompany != aberdeen) state = awaitItem()

            // Tom vy vore fel — vi vet inte att bolaget saknar fonder, bara att hämtningen sprack.
            assertEquals(2, state.results.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `sok filtrerar inom valt fondbolag pa namn`() = runTest(dispatcher) {
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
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
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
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
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)

        vm.uiState.test {
            var state = awaitItem()
            while (handelsbankenFond.fundId !in state.addedFundIds) state = awaitItem()

            assertTrue(handelsbankenFond2.fundId !in state.addedFundIds)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en fond som bevakas senare markeras utan att vyn behover skapas om`() = runTest(dispatcher) {
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)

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
        val vm = FundSearchViewModel(false, failingRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)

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
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)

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

        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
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

        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading) state = awaitItem()

            assertTrue(state.riskLevels.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }
    // --- Börshandlade fonder hos Avanza (POR-11, issue #304) ---

    private val nt100 = EtfSearchHit("9001", "Nordisk Teknik 100 UCITS ETF", "IE0000NT1001", "NT100", "SEK", "Stockholmsbörsen")
    private val alpin = EtfSearchHit("9002", "Alpin Världsindex UCITS ETF", null, "ALPW", "EUR", "Xetra")

    /** ViewModeln med en prenumerant på tillståndet och katalogen färdighämtad. */
    private fun TestScope.loadedViewModel(): FundSearchViewModel {
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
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
        assertEquals(listOf(nt100), state.etfHits)
        assertEquals(5, state.etfRiskLevels[nt100.orderbookId])
    }

    @Test
    fun `ETF utan notering i kronor visas utan risknivå`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("Alpin" to listOf(alpin))
        fakeEtfRepo.riskByOrderbookId = mapOf(alpin.orderbookId to 4)
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.QueryChange("Alpin"))
        advanceUntilIdle()

        assertEquals(listOf(alpin), vm.uiState.value.etfHits)
        assertTrue("risknivån hämtas bara för en ETF som kan läggas till", vm.uiState.value.etfRiskLevels.isEmpty())
    }

    @Test
    fun `ingen ETF-sökning för sökord under gränsen`() = runTest(dispatcher) {
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.QueryChange("NT"))
        advanceUntilIdle()

        assertTrue(fakeEtfRepo.searches.isEmpty())
        assertTrue(vm.uiState.value.etfHits.isEmpty())
    }

    @Test
    fun `ETF-sökningen väntar tills skrivandet stannat och söker en gång`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("NT100" to listOf(nt100))
        val vm = loadedViewModel()

        listOf("NT1", "NT10", "NT100").forEach { query ->
            vm.onEvent(FundSearchEvent.QueryChange(query))
            advanceTimeBy(EtfSearchRule.DEBOUNCE_MILLIS / 2)
        }
        runCurrent()
        assertTrue("ingen sökning före fördröjningen", fakeEtfRepo.searches.isEmpty())

        advanceTimeBy(EtfSearchRule.DEBOUNCE_MILLIS)
        runCurrent()
        assertEquals(listOf("NT100"), fakeEtfRepo.searches)
        assertEquals(listOf(nt100), vm.uiState.value.etfHits)
    }

    @Test
    fun `katalogträff ger ingen ETF-sökning och tömmer ETF-kortet`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("Amerikas" to listOf(nt100))
        val vm = loadedViewModel()
        vm.onEvent(FundSearchEvent.QueryChange("Amerikas"))
        advanceUntilIdle()
        assertEquals(listOf(nt100), vm.uiState.value.etfHits)

        // "Amerika" finns i katalogen (Handelsbanken Amerika Småbolag Tema).
        vm.onEvent(FundSearchEvent.QueryChange("Amerika"))
        advanceUntilIdle()

        assertEquals(listOf("Amerikas"), fakeEtfRepo.searches)
        assertTrue(vm.uiState.value.etfHits.isEmpty())
    }

    @Test
    fun `ETF-träffar för ett sökord som slutat gälla skrivs aldrig`() = runTest(dispatcher) {
        // Fönstret: sökordet försvinner (katalogträff) och kortet töms direkt, men den pågående sökningen
        // avbryts först när det nya läget nått collectLatest genom debounce. Hur många steg det är beror på
        // kotlinx interna kedja, så sökningen släpps efter vart och ett av de första stegen.
        for (steps in 0..10) {
            val gate = CompletableDeferred<Unit>()
            val etfRepo = FakeEtfSearchRepository(hitsByQuery = mapOf("Amerikas" to listOf(nt100))).apply { gates = mapOf("Amerikas" to gate) }
            val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, etfRepo)
            val collector = backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()
            vm.onEvent(FundSearchEvent.QueryChange("Amerikas"))
            advanceTimeBy(EtfSearchRule.DEBOUNCE_MILLIS + 1)
            runCurrent()
            assertEquals("sökningen pågår", listOf("Amerikas"), etfRepo.searches)

            // "Amerika" finns i katalogen (Handelsbanken Amerika Småbolag Tema): inget ETF-sökord längre.
            vm.onEvent(FundSearchEvent.QueryChange("Amerika"))
            launch {
                repeat(steps) { yield() }
                gate.complete(Unit)
            }
            advanceUntilIdle()

            assertTrue("släppt efter $steps steg: träffar för ett inaktuellt sökord", vm.uiState.value.etfHits.isEmpty())
            collector.cancel()
        }
    }

    @Test
    fun `ETF-träffar töms direkt när sökordet byts till ett annat ETF-sökord`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("NT100" to listOf(nt100))
        val vm = FundSearchViewModel(false, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()
        vm.onEvent(FundSearchEvent.QueryChange("NT100"))
        advanceUntilIdle()
        assertEquals(listOf(nt100), vm.uiState.value.etfHits)

        // Nytt sökord utan katalogträff: de gamla träffarna får inte stå kvar under fördröjningen.
        vm.onEvent(FundSearchEvent.QueryChange("QQQZZ"))
        runCurrent()

        assertTrue(vm.uiState.value.etfHits.isEmpty())
    }

    @Test
    fun `väljarläget söker inga ETF-er (HEM-10, ANA-13)`() = runTest(dispatcher) {
        fakeEtfRepo.hitsByQuery = mapOf("NT100" to listOf(nt100))
        val vm = FundSearchViewModel(true, fakePriceRepo, fakeTransactionRepo, fakeMetadataRepo, fakeEtfRepo)
        backgroundScope.launch { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onEvent(FundSearchEvent.QueryChange("NT100"))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.results.isEmpty())
        assertTrue(fakeEtfRepo.searches.isEmpty())
        assertTrue(vm.uiState.value.etfHits.isEmpty())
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
        assertTrue(vm.uiState.value.etfHits.isEmpty())
    }

    @Test
    fun `lägga till en ETF sparar den som ETF med ISIN som fundId och bockar den`() = runTest(dispatcher) {
        val vm = loadedViewModel()

        vm.onEvent(FundSearchEvent.AddEtf(nt100))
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

        vm.onEvent(FundSearchEvent.AddEtf(alpin))
        advanceUntilIdle()

        assertTrue(addedFunds.isEmpty())
    }
}
