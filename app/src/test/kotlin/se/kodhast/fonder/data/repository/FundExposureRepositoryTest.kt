package se.kodhast.fonder.data.repository

import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import se.kodhast.fonder.data.network.AvanzaSource
import se.kodhast.fonder.data.room.daos.FundExposureDao
import se.kodhast.fonder.data.room.daos.FundMetadataDao
import se.kodhast.fonder.data.room.daos.FundNameRisk
import se.kodhast.fonder.data.room.entities.FundExposureEntity
import se.kodhast.fonder.data.room.entities.FundExposureFetchEntity
import se.kodhast.fonder.data.room.entities.FundExposureFetchWithRows
import se.kodhast.fonder.data.room.entities.FundMetadataEntity
import se.kodhast.fonder.domain.model.ExposureKind
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.usecase.FundMetadataFreshness
import se.kodhast.fonder.testing.ETF_DETAILS_WITH_EXPOSURES
import se.kodhast.fonder.testing.FUND_GUIDE_WITHOUT_EXPOSURES
import se.kodhast.fonder.testing.FUND_GUIDE_WITH_EXPOSURES
import se.kodhast.fonder.testing.XNAS_SEARCH_HITS
import se.kodhast.fonder.testing.XNAS_SEARCH_HITS_EUR_ONLY

/** Cachen i minnet, med samma ersätt-per-fond-semantik som Room-DAO:n. */
private class InMemoryFundExposureDao : FundExposureDao {
    val rows = MutableStateFlow<List<FundExposureEntity>>(emptyList())
    val states = MutableStateFlow<Map<String, FundExposureFetchEntity>>(emptyMap())

    /** Fonder vars `replaceForFund` kastar – ett skrivfel för just den fonden. */
    val failingWrites = mutableSetOf<String>()

    /** Senaste lyckade hämtdag per fond – bara fonder som någon gång hämtats. */
    val fetchedAt: Map<String, Long> get() = states.value.mapNotNull { (isin, state) -> state.fetchedAtEpochDay?.let { isin to it } }.toMap()

    override fun observeAll(): Flow<List<FundExposureFetchWithRows>> = states.map { snapshot() }

    override suspend fun getByIsins(isins: List<String>): List<FundExposureFetchWithRows> = snapshot().filter { it.fetch.fundIsin in isins }

    override suspend fun getFetches(isins: List<String>): List<FundExposureFetchEntity> = states.value.filterKeys { it in isins }.values.toList()

    override suspend fun replaceForFund(fundIsin: String, rows: List<FundExposureEntity>, fetchedAtEpochDay: Long) {
        if (fundIsin in failingWrites) throw IllegalStateException("skrivfel")
        super.replaceForFund(fundIsin, rows, fetchedAtEpochDay)
    }

    override suspend fun deleteRowsForFund(fundIsin: String) {
        rows.value = rows.value.filterNot { it.fundIsin == fundIsin }
    }

    override suspend fun insertRows(rows: List<FundExposureEntity>) {
        this.rows.value = this.rows.value + rows
    }

    override suspend fun upsertFetch(fetch: FundExposureFetchEntity) {
        states.value = states.value + (fetch.fundIsin to fetch)
    }

    override suspend fun deleteAllRows() {
        rows.value = emptyList()
    }

    override suspend fun deleteAllFetches() {
        states.value = emptyMap()
    }

    private fun snapshot() = states.value.values.map { state -> FundExposureFetchWithRows(state, rows.value.filter { it.fundIsin == state.fundIsin }) }
}

/** Fondmetadatans cache – bara `orderbookId` per ISIN behövs här. */
private class OrderbookIdMetadataDao(private val orderbookIds: Map<String, String>) : FundMetadataDao {
    override suspend fun getAll(): List<FundMetadataEntity> = orderbookIds.keys.mapNotNull { getByIsin(it) }

    override suspend fun getByIsin(isin: String): FundMetadataEntity? = orderbookIds[isin]?.let { id ->
        FundMetadataEntity(
            isin = isin, name = "Testfond", orderbookId = id, totalFee = null, managementFee = null, category = null,
            fundType = null, companyName = null, risk = null, indexFund = false, startDateEpochDay = null, minimumBuy = null,
            tagsJson = "[]", availableAtHandelsbanken = null, availabilityResolvedAtEpochDay = null, fetchedAtEpochDay = 0
        )
    }

    override suspend fun getByIsins(isins: List<String>): List<FundMetadataEntity> = isins.mapNotNull { getByIsin(it) }

    override suspend fun getKnownRisks(): List<FundNameRisk> = emptyList()

    override suspend fun upsert(row: FundMetadataEntity) = Unit

    override suspend fun upsertAll(rows: List<FundMetadataEntity>) = Unit

    override suspend fun deleteAll() = Unit

    override suspend fun clearComparisons() = Unit
}

/** Källan: svar per orderbookId, null = nätverksfel. Varje anrop antecknas. */
private class ExposureAvanzaSource : AvanzaSource {
    val guides = mutableMapOf<String, String?>()
    val etfDetails = mutableMapOf<String, String?>()
    var searchResponse: String? = """{"fundSearchViews":[]}"""
    var instrumentSearchResponse: String? = """{"hits":[]}"""
    val calls = mutableListOf<String>()

    override suspend fun search(query: String): String {
        calls += "search"
        return searchResponse ?: throw IOException("nätverksfel")
    }

    override suspend fun fetchGuide(orderbookId: String): String {
        calls += "guide/$orderbookId"
        return guides[orderbookId] ?: throw IOException("nätverksfel")
    }

    override suspend fun fetchChart(orderbookId: String, from: LocalDate, to: LocalDate): String = error("ska inte anropas")

    override suspend fun fetchFundList(requestBody: String): String = error("ska inte anropas")

    override suspend fun searchInstruments(query: String): String {
        calls += "searchInstruments"
        return instrumentSearchResponse ?: throw IOException("nätverksfel")
    }

    override suspend fun fetchEtf(orderbookId: String): String = error("ska inte anropas")

    override suspend fun fetchEtfDetails(orderbookId: String): String {
        calls += "etf/$orderbookId"
        return etfDetails[orderbookId] ?: throw IOException("nätverksfel")
    }
}

/**
 * [AvanzaFundExposureRepository] (issue #307): TTL, att ett fel behåller cachen, att en fond utan
 * uppgift sparas som hämtad, budgeten och ordningen, och att ETF:en går sin egen väg.
 */
class FundExposureRepositoryTest {

    private val today = LocalDate.of(2026, 12, 2)
    private val dao = InMemoryFundExposureDao()
    private val source = ExposureAvanzaSource()

    private val global = Fund(fundId = "SHB1", name = "Testfond Global", isin = "SE0000000001")
    private val ranta = Fund(fundId = "SHB2", name = "Testfond Ränta", isin = "SE0000000002")
    private val etf = Fund(fundId = "IE0000000003", name = "Testindex ETF", isin = "IE0000000003", instrumentType = InstrumentType.ETF)

    private fun repo(orderbookIds: Map<String, String> = mapOf("SE0000000001" to "878001", "SE0000000002" to "878002", "IE0000000003" to "2143396")) = AvanzaFundExposureRepository(source, dao, OrderbookIdMetadataDao(orderbookIds))

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
        source.guides["878001"] = FUND_GUIDE_WITH_EXPOSURES
        source.guides["878002"] = FUND_GUIDE_WITHOUT_EXPOSURES
        source.etfDetails["2143396"] = ETF_DETAILS_WITH_EXPOSURES
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    @Test
    fun `en aldrig hamtad fond hamtas och sparas - med cachat orderbookId utan sokning`() = runTest {
        val repository = repo()

        val attempted = repository.refreshIfStale(listOf(global), today = today)

        assertEquals(1, attempted)
        assertEquals(listOf("guide/878001"), source.calls)
        val exposures = repository.observeExposures().first().getValue("SE0000000001")
        assertEquals(0.0652, exposures.single { it.kind == ExposureKind.HOLDING && it.key == "apple" }.weight, 1e-12)
        // Ordningen: sort, sedan störst vikt först.
        assertEquals(ExposureKind.entries.toList(), exposures.map { it.kind }.distinct())
        assertEquals("apple", exposures.first().key)
        assertEquals(today.toEpochDay(), dao.fetchedAt.getValue("SE0000000001"))
    }

    @Test
    fun `utan cachat orderbookId slas fonden upp pa ISIN forst`() = runTest {
        source.searchResponse = """{"fundSearchViews":[{"isin":"SE0000000001","name":"Testfond Global","orderbookId":"878001"}]}"""

        repo(orderbookIds = emptyMap()).refreshIfStale(listOf(global), today = today)

        assertEquals(listOf("search", "guide/878001"), source.calls)
        assertTrue(dao.rows.value.isNotEmpty())
    }

    @Test
    fun `en farsk fond kostar inget anrop, en inaktuell hamtas om`() = runTest {
        val repository = repo()
        val ttl = FundMetadataFreshness.EXPOSURE_TTL_DAYS
        repository.refreshIfStale(listOf(global), today = today.minusDays(ttl))
        source.calls.clear()

        assertEquals(0, repository.refreshIfStale(listOf(global), today = today))
        assertTrue(source.calls.isEmpty())

        assertEquals(1, repository.refreshIfStale(listOf(global), today = today.plusDays(1)))
        assertEquals(listOf("guide/878001"), source.calls)
        assertEquals(today.plusDays(1).toEpochDay(), dao.fetchedAt.getValue("SE0000000001"))
    }

    @Test
    fun `ett fel fran kallan behaller cachen och stamplar ingen hamtdag`() = runTest {
        val repository = repo()
        repository.refreshIfStale(listOf(global), today = today.minusDays(30))
        val before = repository.exposuresFor(listOf("SE0000000001"))
        source.guides["878001"] = null

        assertEquals(1, repository.refreshIfStale(listOf(global), today = today))

        assertEquals(before, repository.exposuresFor(listOf("SE0000000001")))
        assertTrue(before.getValue("SE0000000001").isNotEmpty())
        assertEquals(today.minusDays(30).toEpochDay(), dao.fetchedAt.getValue("SE0000000001"))
    }

    @Test
    fun `ett svar som inte gar att tolka behaller ocksa cachen`() = runTest {
        val repository = repo()
        repository.refreshIfStale(listOf(global), today = today.minusDays(30))
        val before = repository.exposuresFor(listOf("SE0000000001"))
        source.guides["878001"] = "<html>brandvägg</html>"

        repository.refreshIfStale(listOf(global), today = today)

        assertEquals(before, repository.exposuresFor(listOf("SE0000000001")))
        assertEquals(today.minusDays(30).toEpochDay(), dao.fetchedAt.getValue("SE0000000001"))
    }

    @Test
    fun `ett natfel for en aldrig hamtad fond lamnar den vantande - den provas igen nasta dag, inte samma`() = runTest {
        val repository = repo()
        source.guides["878001"] = null

        repository.refreshIfStale(listOf(global), today = today)

        assertFalse("SE0000000001" in repository.observeExposures().first())
        source.guides["878001"] = FUND_GUIDE_WITH_EXPOSURES
        assertEquals(0, repository.refreshIfStale(listOf(global), today = today))
        assertEquals(1, repository.refreshIfStale(listOf(global), today = today.plusDays(1)))
        assertTrue(repository.observeExposures().first().getValue("SE0000000001").isNotEmpty())
        // En lyckad hämtning nollställer försöken.
        assertEquals(0, dao.states.value.getValue("SE0000000001").failedAttempts)
    }

    @Test
    fun `ett misslyckat forsok raknas upp med forsoksdag och behaller poster och hamtdag`() = runTest {
        val repository = repo()
        repository.refreshIfStale(listOf(global), today = today.minusDays(30))
        source.guides["878001"] = null

        repository.refreshIfStale(listOf(global), today = today)
        repository.refreshIfStale(listOf(global), today = today.plusDays(1))

        val state = dao.states.value.getValue("SE0000000001")
        assertEquals(2, state.failedAttempts)
        assertEquals(today.plusDays(1).toEpochDay(), state.lastAttemptEpochDay)
        assertEquals(today.minusDays(30).toEpochDay(), state.fetchedAtEpochDay)
        assertTrue(repository.exposuresFor(listOf("SE0000000001")).getValue("SE0000000001").isNotEmpty())
    }

    @Test
    fun `efter tre misslyckade forsok provas fonden forst efter TTL fran senaste forsoket och raknas som saknad`() = runTest {
        val repository = repo()
        val ttl = FundMetadataFreshness.EXPOSURE_TTL_DAYS
        val max = FundMetadataFreshness.EXPOSURE_MAX_FAILED_ATTEMPTS
        source.guides["878001"] = null

        repeat(max) { day ->
            assertEquals(1, repository.refreshIfStale(listOf(global), today = today.plusDays(day.toLong())))
            // Färre än tre försök: väntar (saknas i kartan). Tre: uppgift saknas (tom lista).
            val expected = if (day + 1 < max) null else emptyList<Any>()
            assertEquals(expected, repository.observeExposures().first()["SE0000000001"])
        }
        val lastAttempt = today.plusDays(max - 1L)

        assertEquals(0, repository.refreshIfStale(listOf(global), today = lastAttempt.plusDays(1)))
        assertEquals(0, repository.refreshIfStale(listOf(global), today = lastAttempt.plusDays(ttl)))
        assertEquals(1, repository.refreshIfStale(listOf(global), today = lastAttempt.plusDays(ttl + 1)))
    }

    @Test
    fun `ordningen - aldrig provade forst, sedan forfallna efter aldsta hamtning, misslyckade sist`() = runTest {
        val ny = Fund(fundId = "SHB4", name = "Testfond Ny", isin = "SE0000000004")
        val repository = repo(mapOf("SE0000000001" to "878001", "SE0000000002" to "878002", "SE0000000004" to "878004"))
        source.guides["878004"] = FUND_GUIDE_WITH_EXPOSURES
        // Global misslyckades i går (ett försök), räntefonden hämtades för 20 dagar sedan, den nya aldrig.
        source.guides["878001"] = null
        repository.refreshIfStale(listOf(global), today = today.minusDays(1))
        source.guides["878001"] = FUND_GUIDE_WITH_EXPOSURES
        repository.refreshIfStale(listOf(ranta), today = today.minusDays(20))
        source.calls.clear()

        assertEquals(3, repository.refreshIfStale(listOf(global, ranta, ny), today = today))

        assertEquals(listOf("guide/878004", "guide/878002", "guide/878001"), source.calls)
    }

    @Test
    fun `en fond som felar ater inte budgeten for de andra`() = runTest {
        val repository = repo()
        source.guides["878001"] = null
        repository.refreshIfStale(listOf(global), today = today.minusDays(1))
        source.calls.clear()

        // Budget 1: den aldrig provade räntefonden går före den misslyckade.
        repository.refreshIfStale(listOf(global, ranta), limit = 1, today = today)

        assertEquals(listOf("guide/878002"), source.calls)
    }

    @Test
    fun `ett skrivfel for en fond hoppar inte over resten`() = runTest {
        dao.failingWrites += "SE0000000001"

        assertEquals(2, repo().refreshIfStale(listOf(global, ranta), today = today))

        assertEquals(listOf("guide/878001", "guide/878002"), source.calls)
        assertEquals(setOf("SE0000000002"), dao.fetchedAt.keys)
    }

    @Test
    fun `ett fondsokssvar med bytt faltnamn raknas som olasbart, inte som att fonden saknas`() = runTest {
        source.searchResponse = """{"fundSearchViews":[{"isinCode":"SE0000000001","name":"Testfond Global","orderbookId":"878001"}]}"""

        repo(orderbookIds = emptyMap()).refreshIfStale(listOf(global), today = today)

        assertTrue(dao.fetchedAt.isEmpty())
        assertEquals(1, dao.states.value.getValue("SE0000000001").failedAttempts)
    }

    @Test
    fun `en ETF utan redovisade innehav sparas som hamtad men tom`() = runTest {
        source.etfDetails["2143396"] = """{"category":"Aktieindex","issuer":"Testutgivaren","riskScore":"FOUR"}"""

        repo().refreshIfStale(listOf(etf), today = today)

        assertEquals(emptyList<Any>(), repo().observeExposures().first().getValue("IE0000000003"))
    }

    @Test
    fun `en fond utan innehav sparas som hamtad men tom och fragas inte nasta dag`() = runTest {
        val repository = repo()

        repository.refreshIfStale(listOf(ranta), today = today)
        source.calls.clear()

        assertEquals(emptyList<Any>(), repository.observeExposures().first().getValue("SE0000000002"))
        assertEquals(0, repository.refreshIfStale(listOf(ranta), today = today.plusDays(1)))
        assertTrue(source.calls.isEmpty())
    }

    @Test
    fun `en fond som kallan inte kanner sparas som hamtad men tom`() = runTest {
        val repository = repo(orderbookIds = emptyMap())

        repository.refreshIfStale(listOf(global), today = today)

        assertEquals(listOf("search"), source.calls)
        assertEquals(emptyList<Any>(), repository.observeExposures().first().getValue("SE0000000001"))
    }

    @Test
    fun `nya poster ersatter de gamla helt - en post som forsvunnit fran kallan forsvinner ur cachen`() = runTest {
        val repository = repo()
        repository.refreshIfStale(listOf(global), today = today.minusDays(30))
        source.guides["878001"] = """{"portfolioDate":"2026-12-31","holdingChartData":[{"name":"Apple","y":7.0,"orderbookId":"3323"}]}"""

        repository.refreshIfStale(listOf(global), today = today)

        val single = repository.exposuresFor(listOf("SE0000000001")).getValue("SE0000000001").single()
        assertEquals("apple", single.key)
        assertEquals(0.07, single.weight, 1e-12)
    }

    @Test
    fun `ETF-en hamtas ur detaljvyn, och utan cachat id via ETF-soket`() = runTest {
        repo().refreshIfStale(listOf(etf), today = today)
        assertEquals(listOf("etf/2143396"), source.calls)
        assertEquals(0.0817884, dao.rows.value.single { it.fundIsin == "IE0000000003" && it.key == "apple" && it.kind == "HOLDING" }.weight, 1e-12)

        source.calls.clear()
        source.instrumentSearchResponse = XNAS_SEARCH_HITS
        repo(orderbookIds = emptyMap()).refreshIfStale(listOf(etf), today = today.plusDays(30))
        // Noteringen i kronor, samma som kurserna använder.
        assertEquals(listOf("searchInstruments", "etf/2143396"), source.calls)
    }

    @Test
    fun `ett fondsokssvar som inte gar att lasa sparas inte som ingen uppgift`() = runTest {
        source.searchResponse = "<html>brandvägg</html>"
        repo(orderbookIds = emptyMap()).refreshIfStale(listOf(global), today = today)
        source.searchResponse = """{"statusCode":503}"""
        repo(orderbookIds = emptyMap()).refreshIfStale(listOf(global), today = today.plusDays(1))

        assertTrue(dao.fetchedAt.isEmpty())
    }

    @Test
    fun `ett ETF-sokssvar som inte gar att lasa sparas inte som ingen uppgift`() = runTest {
        source.instrumentSearchResponse = """{"message":"rate limited"}"""

        repo(orderbookIds = emptyMap()).refreshIfStale(listOf(etf), today = today)

        assertTrue(dao.fetchedAt.isEmpty())
    }

    @Test
    fun `en guide med felkod behaller cachen`() = runTest {
        val repository = repo()
        repository.refreshIfStale(listOf(global), today = today.minusDays(30))
        source.guides["878001"] = """{"statusCode":404,"message":"Not found"}"""

        repository.refreshIfStale(listOf(global), today = today)

        assertTrue(repository.exposuresFor(listOf("SE0000000001")).getValue("SE0000000001").isNotEmpty())
        assertEquals(today.minusDays(30).toEpochDay(), dao.fetchedAt.getValue("SE0000000001"))
    }

    @Test
    fun `en ETF utan notering i kronor hamtas pa den forsta noteringens id`() = runTest {
        source.instrumentSearchResponse = XNAS_SEARCH_HITS_EUR_ONLY
        source.etfDetails["1233192"] = ETF_DETAILS_WITH_EXPOSURES

        repo(orderbookIds = emptyMap()).refreshIfStale(listOf(etf), today = today)

        assertEquals(listOf("searchInstruments", "etf/1233192"), source.calls)
        assertTrue(dao.rows.value.any { it.fundIsin == "IE0000000003" && it.key == "apple" })
    }

    @Test
    fun `ett natfel i ETF-soket sparas inte som ingen uppgift`() = runTest {
        source.instrumentSearchResponse = null

        repo(orderbookIds = emptyMap()).refreshIfStale(listOf(etf), today = today)

        assertTrue(dao.fetchedAt.isEmpty())
    }

    @Test
    fun `budgeten halls - aldrig hamtade forst, sedan aldst, vid lika i anroparens ordning`() = runTest {
        val repository = repo()
        // Global hämtades för 20 dagar sedan, räntefonden för 10: båda inaktuella. ETF:en aldrig.
        repository.refreshIfStale(listOf(global), today = today.minusDays(20))
        repository.refreshIfStale(listOf(ranta), today = today.minusDays(10))
        source.calls.clear()

        assertEquals(2, repository.refreshIfStale(listOf(ranta, global, etf), limit = 2, today = today))

        assertEquals(listOf("etf/2143396", "guide/878001"), source.calls)
        assertEquals(today.minusDays(10).toEpochDay(), dao.fetchedAt.getValue("SE0000000002"))
    }

    @Test
    fun `fonder utan ISIN hoppas over och samma ISIN hamtas en gang`() = runTest {
        val utanIsin = Fund(fundId = "SHB9", name = "Testfond utan ISIN")

        assertEquals(1, repo().refreshIfStale(listOf(utanIsin, global, global.copy(fundId = "SHB1b")), today = today))
        assertEquals(listOf("guide/878001"), source.calls)
        assertEquals(0, repo().refreshIfStale(emptyList(), today = today))
        assertEquals(0, repo().refreshIfStale(listOf(ranta), limit = 0, today = today))
    }

    @Test
    fun `exposuresFor ger bara de efterfragade fonderna`() = runTest {
        val repository = repo()
        repository.refreshIfStale(listOf(global, ranta), today = today)

        assertEquals(setOf("SE0000000002"), repository.exposuresFor(listOf("SE0000000002", "SE0000000009")).keys)
        assertEquals(emptyMap<String, Any>(), repository.exposuresFor(emptyList()))
    }
}
