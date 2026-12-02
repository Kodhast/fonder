package se.kodhast.fonder.ui.facit

import app.cash.turbine.test
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
import org.junit.Test
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.SuggestionRecordRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCatalog
import se.kodhast.fonder.domain.model.FundFilterVocabulary
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.FundScreenQuery
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.usecase.FacitSummary
import se.kodhast.fonder.domain.usecase.FeeComparisonCalc
import se.kodhast.fonder.domain.usecase.SwitchOutcomeCalc
import se.kodhast.fonder.domain.usecase.SwitchPlanCalc
import se.kodhast.fonder.worker.BackgroundWork
import se.kodhast.fonder.worker.FakeFundPriceRefreshScheduler

/** Facit-vyn (SET-5, issue #80) — se [FacitViewModel]. */
@OptIn(ExperimentalCoroutinesApi::class)
class FacitViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    private val records = MutableStateFlow<List<SuggestionRecord>>(emptyList())
    private val funds = MutableStateFlow<List<Fund>>(emptyList())
    private val prices = MutableStateFlow<Map<String, FundPrice>>(emptyMap())
    private val followedCalls = mutableListOf<Pair<Long, Boolean>>()
    private var metadataForCalled = false

    /** Historiken går inte att läsa ur databasen (NFR-6). */
    private var historyFails = false

    private val fakeSuggestionRepo = object : SuggestionRecordRepository {
        override fun observeLatestBatch(): Flow<List<SuggestionRecord>> = records

        // Avgörs när flödet samlas, inte när det skapas – så att "Försök igen" kan lyckas (NFR-6).
        override fun observeHistory(): Flow<List<SuggestionRecord>> = flow {
            if (historyFails) throw DataError.Database
            emitAll(
                records.map { all ->
                    all.sortedWith(
                        compareByDescending<SuggestionRecord> { it.suggestedAtEpochDay }
                            .thenByDescending { it.batchEpochMillis }
                            .thenBy { it.planIndex }
                    )
                }
            )
        }
        override suspend fun hasRecordedToday(sellIsin: String, buyIsin: String, epochDay: Long, kind: SuggestionKind): Boolean = false
        override suspend fun record(record: SuggestionRecord) {}
        override suspend fun commitBatch(moves: List<SuggestionRecordRepository.BatchMove>, records: List<SuggestionRecord>) {}
        override suspend fun prune(today: LocalDate) {}
        override suspend fun setFollowed(id: Long, followed: Boolean) {
            followedCalls += id to followed
            records.value = records.value.map { if (it.id == id) it.copy(followed = followed) else it }
        }
    }

    private val fakeTransactionRepo = FakeTransactionRepository(funds)

    private val fakePriceRepo = FakeCachedPriceRepository(prices)

    private val fakeMetadataRepo = object : FakeFundMetadataRepository() {
        override suspend fun metadataFor(isins: List<String>): Map<String, FundMetadata> {
            metadataForCalled = true
            return super.metadataFor(isins)
        }
    }

    /** Driver summeringskortets väntesnurra (NAV-6) — se [FakeFundPriceRefreshScheduler.runningWork]. */
    private val fakeScheduler = FakeFundPriceRefreshScheduler()

    private fun viewModel() = FacitViewModel(
        FacitSummary(fakeSuggestionRepo, fakeTransactionRepo, fakePriceRepo, fakeMetadataRepo, FakeSwitchWatchRepository(), dispatcher),
        fakeSuggestionRepo,
        fakeScheduler
    )

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun metadata(isin: String, name: String) = FundMetadata(
        isin = isin, name = name, orderbookId = isin, totalFee = 0.2, managementFee = 0.2,
        category = null, fundType = null, companyName = null, risk = 4, indexFund = false,
        startDateEpochDay = null, minimumBuy = null, tags = emptyList()
    )

    private fun record(
        id: Long,
        planIndex: Int = 0,
        sellNav: Double = 100.0,
        buyNav: Double = 200.0,
        switchValueKr: Double? = 10_000.0,
        followed: Boolean? = null,
        suggestedAtEpochDay: Long = 20_000,
        kind: SuggestionKind = SuggestionKind.RISK_PLAN
    ) = SuggestionRecord(
        id = id,
        suggestedAtEpochDay = suggestedAtEpochDay,
        planIndex = planIndex,
        sellIsin = "SE_SELL",
        buyIsin = "SE_BUY",
        sellNavAtSuggestion = sellNav,
        buyNavAtSuggestion = buyNav,
        switchValueKr = switchValueKr,
        followed = followed,
        kind = kind
    )

    /** Säljfonden är bevakad (kurs under fondens egen fundId), köpfonden inte (kurs under ISIN:et). */
    private fun setUpPrices(sellNavNow: Double? = 105.0, buyNavNow: Double? = 224.0) {
        funds.value = listOf(Fund(fundId = "SHB1", name = "Såld fond", isin = "SE_SELL"))
        fakeMetadataRepo.metadataByIsin = mapOf(
            "SE_SELL" to metadata("SE_SELL", "Såld fond"),
            "SE_BUY" to metadata("SE_BUY", "Köpt fond")
        )
        prices.value = buildMap {
            sellNavNow?.let { put("SHB1", FundPrice(fundId = "SHB1", epochDay = 20_100, nav = it)) }
            buyNavNow?.let { put("SE_BUY", FundPrice(fundId = "SE_BUY", epochDay = 20_100, nav = it)) }
        }
    }

    @Test
    fun `tomt tillstand utan inspelade forslag`() = runTest(dispatcher) {
        viewModel().uiState.test {
            assertTrue(awaitItem().loading)
            val loaded = awaitItem()
            assertFalse(loaded.loading)
            assertTrue(loaded.isEmpty)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett läsfel i databasen visas som fel i stället för ett tomt facit (NFR-6)`() = runTest(dispatcher) {
        historyFails = true
        viewModel().uiState.test {
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            assertEquals(DataError.Database, state.error?.cause)
            assertFalse(state.isEmpty)
            assertTrue(state.rows.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Försök igen läser om facit efter ett läsfel (NFR-6)`() = runTest(dispatcher) {
        historyFails = true
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            assertEquals(DataError.Database, state.error?.cause)

            historyFails = false
            vm.onEvent(FacitEvent.Retry)
            while (state.error != null || state.loading) state = awaitItem()
            assertTrue(state.isEmpty)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `refresh startar bytesplansskanningen (UI-11)`() = runTest(dispatcher) {
        // Facit läser bara cachen — utan skanningen finns ingenting nytt att räkna om, så det
        // är den dragningen ska starta, inte en kursuppdatering.
        viewModel().onEvent(FacitEvent.Refresh)

        assertEquals(1, fakeScheduler.switchPlanScans)
        assertEquals(0, fakeScheduler.manualRefreshes)
    }

    @Test
    fun `dra ned-indikatorn visas medan bytesplanen skannas`() = runTest(dispatcher) {
        // Det är skanningen som spelar in nya rader och fyller på utfallens NAV — alltså precis
        // den data Facit redovisar, och den körning dra ned startar (UI-11).
        setUpPrices()
        records.value = listOf(record(id = 1))
        fakeScheduler.runningWork.value = setOf(BackgroundWork.SWITCH_PLAN_SCAN)

        viewModel().uiState.test {
            var state = awaitItem()
            while (state.loading) state = awaitItem()
            assertTrue(state.switchPlanWorking)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `visar rad med uppslagna fondnamn och berakat utfall`() = runTest(dispatcher) {
        setUpPrices()
        records.value = listOf(record(id = 1))

        viewModel().uiState.test {
            awaitItem()
            val state = awaitItem()
            val row = state.rows.single()
            assertEquals("Såld fond", row.sellFundName)
            assertEquals("Köpt fond", row.buyFundName)
            assertEquals(0.07, row.outcome.excessReturn!!, 1e-9)
            assertEquals(700.0, row.outcome.excessKr!!, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `okant isin visas som isin i stallet for ett gissat namn`() = runTest(dispatcher) {
        setUpPrices()
        fakeMetadataRepo.metadataByIsin = emptyMap()
        records.value = listOf(record(id = 1))

        viewModel().uiState.test {
            awaitItem()
            val row = awaitItem().rows.single()
            assertEquals("SE_SELL", row.sellFundName)
            assertEquals("SE_BUY", row.buyFundName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `totalen for alla forslag skiljer sig fran totalen for enbart genomforda`() = runTest(dispatcher) {
        setUpPrices()
        records.value = listOf(
            record(id = 1, followed = true), // +7 pp, +700 kr
            record(id = 2, sellNav = 100.0, buyNav = 200.0, followed = null)
        )
        // Rad 2 har samma NAV-utgångsläge och samma kurser, alltså samma utfall — skillnaden
        // mellan måtten ska komma ur *urvalet*, inte ur att raderna råkar ha olika utfall.

        viewModel().uiState.test {
            awaitItem()
            val state = awaitItem()
            assertEquals(2, state.planAllSummary.totalCount)
            assertEquals(1400.0, state.planAllSummary.totalExcessKr!!, 1e-9)
            assertEquals(1, state.planFollowedSummary.totalCount)
            assertEquals(700.0, state.planFollowedSummary.totalExcessKr!!, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `rad utan kand kurs ar ej utvarderad och drar inte ner totalen`() = runTest(dispatcher) {
        setUpPrices(buyNavNow = null)
        records.value = listOf(record(id = 1))

        viewModel().uiState.test {
            awaitItem()
            val state = awaitItem()
            assertFalse(state.rows.single().outcome.isEvaluated)
            assertNull(state.planAllSummary.medianExcessReturn)
            assertEquals(0, state.planAllSummary.betterCount)
            assertEquals(0, state.planAllSummary.evaluatedCount)
            assertTrue(state.planByHorizon.isEmpty())
            assertEquals(1, state.planAllSummary.totalCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `bada fonderna mats pa samma dag aven nar saljfonden har en nyare kurs`() = runTest(dispatcher) {
        // Issue #197: säljfondens kurs uppdateras varje körning, köpfondens bara ibland. Säljfonden har
        // en kurs dag 20 105 (150, +50 %) som köpfonden saknar — båda mäts dag 20 100, aldrig på var sin dag.
        setUpPrices()
        prices.value = prices.value + ("SHB1" to FundPrice(fundId = "SHB1", epochDay = 20_105, nav = 150.0))
        fakePriceRepo.priceHistoryByFundId = mapOf("SHB1" to listOf(FundPrice(fundId = "SHB1", epochDay = 20_100, nav = 105.0)))
        records.value = listOf(record(id = 1))

        viewModel().uiState.test {
            awaitItem()
            val outcome = awaitItem().rows.single().outcome
            assertEquals(20_100L, outcome.measuredAtEpochDay)
            assertEquals(100L, outcome.days)
            assertEquals(0.07, outcome.excessReturn!!, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `traffandel och utfall per horisont`() = runTest(dispatcher) {
        // Ett förslag 100 dagar gammalt (+7 pp) och ett 5 dagar gammalt (−10 pp): träffandelen 1 av 2 och
        // var sitt horisontband — inget snitt över de två åldrarna (issue #197).
        setUpPrices()
        records.value = listOf(
            record(id = 1),
            record(id = 2, sellNav = 105.0, buyNav = 224.0 / 0.9, suggestedAtEpochDay = 20_095)
        )

        viewModel().uiState.test {
            awaitItem()
            val state = awaitItem()
            assertEquals(1, state.planAllSummary.betterCount)
            assertEquals(2, state.planAllSummary.evaluatedCount)
            assertEquals(
                listOf(SwitchOutcomeCalc.Horizon.UNDER_ONE_MONTH, SwitchOutcomeCalc.Horizon.ONE_TO_SIX_MONTHS),
                state.planByHorizon.map { it.horizon }
            )
            assertEquals(-0.10, state.planByHorizon.first().medianExcessReturn, 1e-9)
            assertEquals(0.07, state.planByHorizon.last().medianExcessReturn, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `snitt per plats i planen redovisas separat`() = runTest(dispatcher) {
        setUpPrices()
        records.value = listOf(record(id = 1, planIndex = 0), record(id = 2, planIndex = 1))

        viewModel().uiState.test {
            awaitItem()
            val state = awaitItem()
            assertEquals(listOf(0, 1), state.byPlanIndex.map { it.planIndex })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `avgiftsbyten summeras for sig och blandas aldrig in i planens matt`() = runTest(dispatcher) {
        // Samma NAV-utgångsläge och samma kurser för båda raderna, så ett hopslaget mått hade
        // gett exakt dubbla planens total — skillnaden kommer bara ur *sorten* (issue #91).
        setUpPrices()
        records.value = listOf(
            record(id = 1, followed = true),
            record(id = 2, kind = SuggestionKind.FEE, followed = null)
        )

        viewModel().uiState.test {
            awaitItem()
            val state = awaitItem()
            assertEquals(2, state.rows.size)
            assertEquals(1, state.planAllSummary.totalCount)
            assertEquals(700.0, state.planAllSummary.totalExcessKr!!, 1e-9)
            assertEquals(1, state.planFollowedSummary.totalCount)
            assertEquals(1, state.feeAllSummary.totalCount)
            assertEquals(700.0, state.feeAllSummary.totalExcessKr!!, 1e-9)
            // Avgiftsraden är inte kvitterad — den följda avgiftssummeringen ska vara tom, inte
            // ärva planens kvittering.
            assertEquals(0, state.feeFollowedSummary.totalCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `snittet per plats i planen raknar aldrig avgiftsraderna`() = runTest(dispatcher) {
        // Ett avgiftsbyte har alltid planIndex 0. Räknades det in hade "Plats 1" mätts på rader
        // som aldrig ingick i någon rangordning — och just det talet avgör om
        // MAX_SWITCHES_PER_PLAN kan höjas (SET-5).
        setUpPrices()
        records.value = listOf(
            record(id = 1, planIndex = 0),
            record(id = 2, planIndex = 0, kind = SuggestionKind.FEE)
        )

        viewModel().uiState.test {
            awaitItem()
            val state = awaitItem()
            assertEquals(listOf(0), state.byPlanIndex.map { it.planIndex })
            assertEquals(1, state.byPlanIndex.single().summary.totalCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `raden bar med sig sin sort till vyn`() = runTest(dispatcher) {
        setUpPrices()
        records.value = listOf(record(id = 1, kind = SuggestionKind.FEE))

        viewModel().uiState.test {
            awaitItem()
            assertEquals(SuggestionKind.FEE, awaitItem().rows.single().kind)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `att oppna facit gor aldrig ett natverksuppslag av metadata`() = runTest(dispatcher) {
        // Regression-skydd för SET-5:s avgränsning: metadataFor hämtar saknade/inaktuella rader
        // från nätet, cachedMetadataFor gör det aldrig. Historiken kan innehålla hundratals ISIN.
        setUpPrices()
        records.value = listOf(record(id = 1))

        viewModel().uiState.test {
            awaitItem()
            awaitItem()
            assertFalse(metadataForCalled)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `setFollowed skriver mot repositoryt och speglas i tillstandet`() = runTest(dispatcher) {
        setUpPrices()
        records.value = listOf(record(id = 7))

        val vm = viewModel()
        vm.uiState.test {
            awaitItem()
            assertFalse(awaitItem().rows.single().followed)

            vm.onEvent(FacitEvent.SetFollowed(7, true))

            assertTrue(awaitItem().rows.single().followed)
            assertEquals(listOf(7L to true), followedCalls)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
