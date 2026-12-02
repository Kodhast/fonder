package se.kodhast.fonder.data.repository

import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import se.kodhast.fonder.data.network.AvanzaPriceSource
import se.kodhast.fonder.data.network.AvanzaSource
import se.kodhast.fonder.data.network.FondlistaFundPageSource
import se.kodhast.fonder.data.network.FondlistaHtmlSource
import se.kodhast.fonder.data.network.FxRatePoint
import se.kodhast.fonder.data.network.FxRateSource
import se.kodhast.fonder.data.network.IsinPriceHistorySource
import se.kodhast.fonder.data.room.daos.FundDao
import se.kodhast.fonder.data.room.daos.FundPriceDao
import se.kodhast.fonder.data.room.daos.FxRateDao
import se.kodhast.fonder.data.room.entities.FundEntity
import se.kodhast.fonder.data.room.entities.FundPriceEntity
import se.kodhast.fonder.data.room.entities.FxRateEntity
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.IsinFundInfo
import se.kodhast.fonder.domain.model.IsinPricePoint
import se.kodhast.fonder.domain.usecase.CurrencyConverter
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc
import se.kodhast.fonder.testing.TestDays

private class FakeFundPriceDao : FundPriceDao {
    val stored = mutableListOf<FundPriceEntity>()

    override suspend fun getLatest(fundId: String): FundPriceEntity? = stored.filter { it.fundId == fundId }.maxByOrNull { it.epochDay }

    override suspend fun getOldest(fundId: String): FundPriceEntity? = stored.filter { it.fundId == fundId }.minByOrNull { it.epochDay }

    override fun observeLatest(fundIds: List<String>): Flow<List<FundPriceEntity>> = flowOf(
        stored.filter { it.fundId in fundIds }
            .groupBy { it.fundId }
            .mapNotNull { (_, prices) -> prices.maxByOrNull { it.epochDay } }
    )

    override suspend fun getRange(fundId: String, fromEpochDay: Long, toEpochDay: Long): List<FundPriceEntity> = stored.filter { it.fundId == fundId && it.epochDay in fromEpochDay..toEpochDay }.sortedBy { it.epochDay }

    override fun observeRange(fundId: String, fromEpochDay: Long, toEpochDay: Long): Flow<List<FundPriceEntity>> = flowOf(stored.filter { it.fundId == fundId && it.epochDay in fromEpochDay..toEpochDay }.sortedBy { it.epochDay })

    override fun observeFrom(fundIds: List<String>, fromEpochDay: Long): Flow<List<FundPriceEntity>> = flowOf(
        stored.filter { it.fundId in fundIds && it.epochDay >= fromEpochDay }.sortedWith(compareBy({ it.fundId }, { it.epochDay }))
    )

    override suspend fun upsertAll(prices: List<FundPriceEntity>) {
        prices.forEach { new ->
            stored.removeAll { it.fundId == new.fundId && it.epochDay == new.epochDay }
            stored.add(new)
        }
    }

    override suspend fun deleteAll() {
        stored.clear()
    }
}

private class FakeFundDao : FundDao {
    val stored = mutableMapOf<String, FundEntity>()

    override fun observeAll(): Flow<List<FundEntity>> = flowOf(stored.values.toList())
    override suspend fun getByFundId(fundId: String): FundEntity? = stored[fundId]
    override suspend fun upsert(fund: FundEntity) {
        stored[fund.fundId] = fund
    }
    override suspend fun setFondlistaFundId(fundId: String, fondlistaFundId: String) {
        stored.computeIfPresent(fundId) { _, fund -> fund.copy(fondlistaFundId = fondlistaFundId) }
    }
    override suspend fun setManualFeePercent(fundId: String, manualFeePercent: Double?) {
        stored.computeIfPresent(fundId) { _, fund -> fund.copy(manualFeePercent = manualFeePercent) }
    }
    override suspend fun deleteByFundId(fundId: String) {
        stored.remove(fundId)
    }
    override suspend fun getAll(): List<FundEntity> = stored.values.toList()
    override suspend fun deleteAll() {
        stored.clear()
    }
}

private class FakeFxRateDao : FxRateDao {
    val stored = mutableListOf<FxRateEntity>()

    override suspend fun getRange(currency: String, fromEpochDay: Long, toEpochDay: Long): List<FxRateEntity> = stored.filter { it.currency == currency && it.epochDay in fromEpochDay..toEpochDay }.sortedBy { it.epochDay }

    override suspend fun getOldest(currency: String): FxRateEntity? = stored.filter { it.currency == currency }.minByOrNull { it.epochDay }

    override suspend fun getLatest(currency: String): FxRateEntity? = stored.filter { it.currency == currency }.maxByOrNull { it.epochDay }

    override suspend fun upsertAll(rates: List<FxRateEntity>) {
        rates.forEach { new ->
            stored.removeAll { it.currency == new.currency && it.epochDay == new.epochDay }
            stored.add(new)
        }
    }

    override suspend fun deleteAll() {
        stored.clear()
    }
}

/** Registrerar varje anrop mot valutakällan: (currency, from, to). */
private class RecordingFxRateSource(
    private val rates: (String, LocalDate, LocalDate) -> List<FxRatePoint> = { _, _, _ -> emptyList() }
) : FxRateSource {
    val calls = mutableListOf<Triple<String, LocalDate, LocalDate>>()
    override suspend fun fetchRates(currency: String, from: LocalDate, to: LocalDate): List<FxRatePoint> {
        calls.add(Triple(currency, from, to))
        return rates(currency, from, to)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class HandelsbankenFundPriceRepositoryTest {

    private val dao = FakeFundPriceDao()
    private val fundDao = FakeFundDao()
    private val fxRateDao = FakeFxRateDao()
    private val fxRateSource = RecordingFxRateSource()

    /** Repositoryt mot testets fakes; källorna är tomma om testet inte anger andra. */
    private fun repository(
        client: FondlistaHtmlSource = FondlistaHtmlSource { _, _, _, _ -> "" },
        fundPageClient: FondlistaFundPageSource = FondlistaFundPageSource { "" },
        isinSources: List<IsinPriceHistorySource> = emptyList()
    ) = HandelsbankenFundPriceRepository(
        computation = UnconfinedTestDispatcher(),
        client = client,
        fundPageClient = fundPageClient,
        dao = dao,
        fundDao = fundDao,
        fxRateDao = fxRateDao,
        fxRateSource = fxRateSource,
        isinSources = isinSources
    )

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    @Test
    fun `refresh parsar och cachar kurser fran kallan`() = runTest {
        val html = historyHtml(fundId = "SHB0000442", nav = "150,00", currency = "SEK", date = "2026-07-01")
        val repo = repository(client = FondlistaHtmlSource { _, _, _, _ -> html })

        val success = repo.refresh("SHB0000442")

        assertTrue(success)
        val latest = repo.latestPrice("SHB0000442")
        assertEquals(150.0, latest?.nav ?: -1.0, 1e-9)
        assertEquals("SEK", latest?.currency)
    }

    @Test
    fun `observeHistories grupperar kurserna per fond fran och med en dag`() = runTest {
        // Facit (issue #197) letar den senaste dag båda fonderna i ett förslag har en kurs.
        dao.upsertAll(
            listOf(
                FundPriceEntity(fundId = "SHB1", epochDay = 9, nav = 99.0, currency = "SEK"),
                FundPriceEntity(fundId = "SHB1", epochDay = 11, nav = 101.0, currency = "SEK"),
                FundPriceEntity(fundId = "SHB1", epochDay = 10, nav = 100.0, currency = "SEK"),
                FundPriceEntity(fundId = "SE_BUY", epochDay = 10, nav = 50.0, currency = "SEK"),
                FundPriceEntity(fundId = "ANNAN", epochDay = 10, nav = 1.0, currency = "SEK")
            )
        )

        val histories = repository().observeHistories(listOf("SHB1", "SE_BUY", "SAKNAS"), fromEpochDay = 10).first()

        assertEquals(setOf("SHB1", "SE_BUY"), histories.keys)
        assertEquals(listOf(10L, 11L), histories.getValue("SHB1").map { it.epochDay })
        assertEquals(50.0, histories.getValue("SE_BUY").single().nav, 1e-9)
        assertTrue(repository().observeHistories(emptyList(), 0).first().isEmpty())
    }

    /** Registrerar varje anrop mot fondlista-källan: (fundId, company, from, to). */
    private class RecordingSource(private val html: String = "") : FondlistaHtmlSource {
        val calls = mutableListOf<Call>()
        data class Call(val fundId: String?, val company: String?, val from: LocalDate, val to: LocalDate)
        override suspend fun fetchHistoryPage(fundId: String?, company: String?, from: LocalDate, to: LocalDate): String {
            calls.add(Call(fundId, company, from, to))
            return html
        }
    }

    @Test
    fun `refresh utan känd historikhorisont hamtar bara ett kort farskt fonster`() = runTest {
        // En bevakad men aldrig köpt fond behöver bara en färsk kurs — inte hela historiken.
        val client = RecordingSource()
        val repo = repository(client = client)

        repo.refresh("SHB0000442", since = null)

        val today = LocalDate.now()
        assertEquals(1, client.calls.size)
        assertEquals(today.minusDays(60), client.calls.first().from)
        assertEquals(today, client.calls.first().to)
    }

    @Test
    fun `refresh backfillar hela historiken nar cachen ar tom`() = runTest {
        // Källan har inget femårstak (TP-18) — hela spannet sedan första köpet hämtas i ETT
        // anrop, till skillnad från tidigare `minusYears(5)` + ett extra förtätningsanrop.
        val since = LocalDate.of(1998, 3, 2)
        val client = RecordingSource()
        val repo = repository(client = client)

        repo.refresh("SHB0000442", since = since)

        assertEquals(1, client.calls.size)
        assertEquals(since, client.calls.first().from)
        assertEquals(LocalDate.now(), client.calls.first().to)
    }

    @Test
    fun `refresh hamtar bara det korta fonstret nar cachen redan nar tillbaka till since`() = runTest {
        // Rutinuppdateringen får inte dra hem 30 års historik (~3,6 MB) varje gång — det är
        // hela poängen med backfill-gaten.
        val since = LocalDate.of(2020, 1, 1)
        dao.stored.add(FundPriceEntity(fundId = "SHB0000442", epochDay = since.minusDays(1).toEpochDay(), nav = 100.0, currency = "SEK"))
        val client = RecordingSource()
        val repo = repository(client = client)

        repo.refresh("SHB0000442", since = since)

        assertEquals(1, client.calls.size)
        assertEquals(LocalDate.now().minusDays(60), client.calls.first().from)
    }

    @Test
    fun `refresh backfillar nar cachen inte nar hela vagen tillbaka till since`() = runTest {
        val since = LocalDate.of(2010, 1, 1)
        dao.stored.add(FundPriceEntity(fundId = "SHB0000442", epochDay = LocalDate.of(2020, 1, 1).toEpochDay(), nav = 100.0, currency = "SEK"))
        val client = RecordingSource()
        val repo = repository(client = client)

        repo.refresh("SHB0000442", since = since)

        assertEquals(1, client.calls.size)
        assertEquals(since, client.calls.first().from)
    }

    @Test
    fun `refresh skickar inget fondbolag — kurstabellen ar bolagsoberoende`() = runTest {
        val client = RecordingSource()
        val repo = repository(client = client)

        repo.refresh("0P0001KRE7", since = LocalDate.of(2020, 1, 1))

        assertNull(client.calls.first().company)
    }

    @Test
    fun `refresh vid natverksfel behaller cachad data`() = runTest {
        dao.stored.add(FundPriceEntity(fundId = "SHB0000442", epochDay = LocalDate.of(2026, 6, 30).toEpochDay(), nav = 140.0, currency = "SEK"))
        val failingClient = FondlistaHtmlSource { _, _, _, _ -> throw IOException("nätverksfel") }
        val repo = repository(client = failingClient)

        val success = repo.refresh("SHB0000442")

        assertFalse(success)
        val latest = repo.latestPrice("SHB0000442")
        assertEquals(140.0, latest?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `latestPrice for okand fond ar null`() = runTest {
        val repo = repository()
        assertNull(repo.latestPrice("OKAND"))
    }

    @Test
    fun `fetchFundCatalog hamtar bolag och ofiltrerad fondkatalog i ett anrop`() = runTest {
        val html = """
            <select id="company" name="company"><option value="">Välj fondbolag</option>
            <option selected="selected" value="1">Handelsbanken</option>
            <option value="1101">Aberdeen Global Services S.A.</option>
            </select>
            <select id="FundId" name="FundId"><option value="">Välj fond</option>
            <option value="0P000083RV">AstraZeneca Allemansfond</option>
            <option value="SHB0000442">Handelsbanken Amerika Småbolag Tema</option>
            </select>
        """.trimIndent()
        val client = RecordingSource(html)
        val repo = repository(client = client)

        val catalog = repo.fetchFundCatalog()!!

        // Inget fondbolag i anropet — annars kapas katalogen till det bolagets fonder (TP-18).
        assertNull(client.calls.first().company)
        assertNull(client.calls.first().fundId)
        assertEquals(2, catalog.companies.size)
        assertEquals("Handelsbanken", catalog.companies.first { it.id == "1" }.name)
        assertEquals(2, catalog.funds.size)
    }

    @Test
    fun `fetchFundsForCompany skickar bolagets id och ger bolagets fonder`() = runTest {
        val html = """
            <select id="FundId" name="FundId"><option value="">Välj fond</option>
            <option value="0P0001KRE7">CPR Invest Global Gold Mines A USD Acc</option>
            </select>
        """.trimIndent()
        val client = RecordingSource(html)
        val repo = repository(client = client)

        val funds = repo.fetchFundsForCompany("1372")

        assertEquals("1372", client.calls.first().company)
        assertEquals(listOf("0P0001KRE7"), funds?.map { it.fundId })
    }

    @Test
    fun `fetchFundsForCompany ar null vid natverksfel sa anroparen kan behalla sin lista`() = runTest {
        val failingClient = FondlistaHtmlSource { _, _, _, _ -> throw IOException("nätverksfel") }
        val repo = repository(client = failingClient)

        assertNull(repo.fetchFundsForCompany("1372"))
    }

    @Test
    fun `lookupIsin laser fondens isin fran fondsidan`() = runTest {
        val fundPage = """<a href="/x?IdentifierType=1&Identifier=LU1989766289&Country=SE">Faktablad</a>"""
        val repo = repository(fundPageClient = { fundPage })

        assertEquals("LU1989766289", repo.lookupIsin("0P0001KRE7"))
    }

    @Test
    fun `lookupIsin ar null vid natverksfel`() = runTest {
        val repo = repository(fundPageClient = { throw IOException("nätverksfel") })

        assertNull(repo.lookupIsin("0P0001KRE7"))
    }

    @Test
    fun `fetchFundCatalog vid natverksfel ger null utan att krascha`() = runTest {
        // Null, inte en tom katalog: anropare som tolkar frånvaro som ett svar (t.ex.
        // FundMetadataRepository.resolveHandelsbankenAvailability) måste kunna skilja
        // "hämtningen misslyckades" från "källan känner inte till någon sådan fond".
        val failingClient = FondlistaHtmlSource { _, _, _, _ -> throw IOException("nätverksfel") }
        val repo = repository(client = failingClient)

        assertNull(repo.fetchFundCatalog())
    }

    private class FakeIsinSource(
        private val history: (String, LocalDate, LocalDate) -> List<IsinPricePoint> = { _, _, _ -> emptyList() },
        private val suggestion: (String) -> String? = { null },
        private val fundInfo: (String) -> IsinFundInfo? = { null }
    ) : IsinPriceHistorySource {
        var lastHistoryCall: Triple<String, LocalDate, LocalDate>? = null
        override suspend fun fetchHistory(isin: String, from: LocalDate, to: LocalDate): List<IsinPricePoint> {
            lastHistoryCall = Triple(isin, from, to)
            return history(isin, from, to)
        }
        override suspend fun suggestIsin(fundName: String): String? = suggestion(fundName)
        override suspend fun findFund(isin: String): IsinFundInfo? = fundInfo(isin)
    }

    private class FailingIsinSource : IsinPriceHistorySource {
        override suspend fun fetchHistory(isin: String, from: LocalDate, to: LocalDate): List<IsinPricePoint> = throw IOException("nätverksfel")
        override suspend fun suggestIsin(fundName: String): String? = throw IOException("nätverksfel")
        override suspend fun findFund(isin: String): IsinFundInfo? = throw IOException("nätverksfel")
    }

    @Test
    fun `refreshSince provar fondlista fore ISIN-kedjan`() = runTest {
        // Fondlista ger daglig, luckfri historik utan datumtak (TP-18) — Avanza är reserv,
        // inte primär väg för gamla köp (TP-14).
        val since = LocalDate.of(2016, 4, 13)
        val html = historyHtml(fundId = "0P0001KRE7", nav = "193,53", currency = "SEK", date = "2026-07-24")
        val avanza = FakeIsinSource(history = { _, _, _ ->
            listOf(IsinPricePoint(epochDay = since.toEpochDay(), nav = 1.0, currency = "SEK"))
        })
        val repo = repository(client = FondlistaHtmlSource { _, _, _, _ -> html }, isinSources = listOf(avanza))

        val success = repo.refreshSince("0P0001KRE7", "LU1989766289", since)

        assertTrue(success)
        assertNull("ISIN-kedjan ska inte anropas när fondlista levererat", avanza.lastHistoryCall)
        assertEquals(193.53, repo.latestPrice("0P0001KRE7")?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `refreshSince faller tillbaka till ISIN-kedjan nar fondlista ar tom`() = runTest {
        val since = LocalDate.of(2020, 1, 1)
        val avanza = FakeIsinSource(history = { _, _, _ ->
            listOf(IsinPricePoint(epochDay = since.toEpochDay(), nav = 55.0, currency = "SEK"))
        })
        val repo = repository(isinSources = listOf(avanza))

        assertTrue(repo.refreshSince("SHB0000442", "SE0004297927", since))
        assertEquals("SE0004297927", avanza.lastHistoryCall?.first)
        assertEquals(55.0, repo.latestPrice("SHB0000442")?.nav ?: -1.0, 1e-9)
    }

    /**
     * Källa som skiljer på katalogsidan (fundId = null) och kurshistoriken för en viss fond —
     * det som krävs för att testa uppslaget ISIN → fondlista-id (issue #39).
     */
    private class CatalogAndHistorySource(
        private val catalogHtml: String,
        private val historyByFundId: Map<String, String>
    ) : FondlistaHtmlSource {
        val historyCalls = mutableListOf<String>()
        var catalogCalls = 0
        override suspend fun fetchHistoryPage(fundId: String?, company: String?, from: LocalDate, to: LocalDate): String {
            if (fundId == null) {
                catalogCalls++
                return catalogHtml
            }
            historyCalls.add(fundId)
            return historyByFundId[fundId].orEmpty()
        }
    }

    private val katalogHtml = """
        <select id="FundId" name="FundId"><option value="">Välj fond</option>
        <option value="0P0000O30D">Franklin Gold and Prec Mtls A(acc)USD</option>
        <option value="SHB0000442">Handelsbanken Amerika Småbolag Tema</option>
        </select>
    """.trimIndent()

    /** En importmatchad fond: identiteten är ISIN:et (findFundByIsin, TP-13/TP-14). */
    private val isinFond = FundEntity(
        fundId = "LU0496367417",
        name = "Franklin Gold and Prec Mtls A(acc)USD",
        currency = "USD",
        isin = "LU0496367417"
    )

    private fun fundPageMedIsin(isin: String) = """<a href="/x?IdentifierType=1&Identifier=$isin&Country=SE">Faktablad</a>"""

    @Test
    fun `fondlista-kurs i USD raknas om till kronor via vaxelkurs`() = runTest {
        // Fondlista noterar en USD-fond i dollar. Appen räknar kronor, så kursen räknas om med
        // Riksbankens dagskurs i stället för att tolkas som kronor rakt av (issue #41/#43) —
        // 193,48 USD x 9,73973 ≈ 1884,44 kr, nära Avanzas 1878,75 samma dag.
        val html = historyHtml(fundId = "0P0001KRE7", nav = "193,48", currency = "USD", date = "2026-07-23")
        val fx = RecordingFxRateSource(rates = { _, _, _ ->
            listOf(FxRatePoint(epochDay = LocalDate.of(2026, 7, 23).toEpochDay(), rate = 9.73973))
        })
        val repo = HandelsbankenFundPriceRepository(
            computation = UnconfinedTestDispatcher(),
            client = FondlistaHtmlSource { _, _, _, _ -> html },
            fundPageClient = { "" },
            dao = dao,
            fundDao = fundDao,
            fxRateDao = fxRateDao,
            fxRateSource = fx,
            isinSources = emptyList()
        )

        val success = repo.refresh("0P0001KRE7", since = LocalDate.of(2020, 1, 1))

        assertTrue(success)
        val latest = repo.latestPrice("0P0001KRE7")
        assertEquals("SEK", latest?.currency)
        assertEquals(1884.44, latest?.nav ?: -1.0, 0.01)
        // Växelkursen efterfrågas per valuta ("USD"), inte per fond.
        assertEquals("USD", fx.calls.first().first)
    }

    @Test
    fun `USD-fond faller tillbaka pa ISIN-kedjan om ingen vaxelkurs finns`() = runTest {
        // Går växelkurshämtningen inte att lita på (nätverksfel, okänd valuta) blir
        // konverteringen tom — hellre Avanzas kronor direkt än ett gissat värde (POR-3).
        fundDao.stored[isinFond.fundId] = isinFond.copy(fondlistaFundId = "0P0000O30D")
        val usdHtml = historyHtml(fundId = "0P0000O30D", nav = "16,93", currency = "USD", date = "2026-07-24")
        val avanza = FakeIsinSource(history = { _, _, _ ->
            listOf(IsinPricePoint(epochDay = LocalDate.of(2026, 7, 23).toEpochDay(), nav = 164.35, currency = "SEK"))
        })
        val repo = repository(client = FondlistaHtmlSource { _, _, _, _ -> usdHtml }, isinSources = listOf(avanza))

        assertTrue(repo.refreshSince(isinFond.fundId, isinFond.isin!!, LocalDate.of(2020, 1, 1)))

        assertEquals(164.35, repo.latestPrice(isinFond.fundId)?.nav ?: -1.0, 1e-9)
        assertEquals("SEK", repo.latestPrice(isinFond.fundId)?.currency)
    }

    @Test
    fun `redan cachad vaxelkurs ateranvands utan nytt anrop`() = runTest {
        // Cachen behandlas som ett sammanhängande intervall (ensureRatesCached) — den måste
        // täcka HELA marginalfönstret före priskursens dag (MAX_RATE_AGE_DAYS), inte bara den
        // exakta dagen, annars ser koden det (korrekt) som en lucka att fylla. En riktig
        // tidigare hämtning fyller alltid ett sammanhängande spann, aldrig en enstaka dag.
        val priceDay = LocalDate.of(2026, 7, 23)
        for (day in priceDay.minusDays(CurrencyConverter.MAX_RATE_AGE_DAYS).toEpochDay()..priceDay.toEpochDay()) {
            fxRateDao.stored.add(FxRateEntity(currency = "USD", epochDay = day, rate = 9.73973))
        }
        val html = historyHtml(fundId = "0P0001KRE7", nav = "193,48", currency = "USD", date = "2026-07-23")
        val fx = RecordingFxRateSource()
        val repo = HandelsbankenFundPriceRepository(
            computation = UnconfinedTestDispatcher(),
            client = FondlistaHtmlSource { _, _, _, _ -> html },
            fundPageClient = { "" },
            dao = dao,
            fundDao = fundDao,
            fxRateDao = fxRateDao,
            fxRateSource = fx,
            isinSources = emptyList()
        )

        repo.refresh("0P0001KRE7", since = LocalDate.of(2020, 1, 1))

        assertTrue("Kursen fanns redan cachad — inget nätverksanrop borde behövts", fx.calls.isEmpty())
        assertEquals(1884.44, repo.latestPrice("0P0001KRE7")?.nav ?: -1.0, 0.01)
    }

    @Test
    fun `vaxelkurscachen fylls bara pa med det som saknas`() = runTest {
        // Redan hämtat 2026-07-01..2026-07-20 — en ny fråga för 2026-07-15..2026-07-25 ska
        // bara hämta den nya svansen (07-21..07-25), inte hela spannet igen.
        for (day in LocalDate.of(2026, 7, 1).toEpochDay()..LocalDate.of(2026, 7, 20).toEpochDay()) {
            fxRateDao.stored.add(FxRateEntity(currency = "USD", epochDay = day, rate = 9.7))
        }
        val html = historyHtml(fundId = "0P0001KRE7", nav = "100,00", currency = "USD", date = "2026-07-25")
        val fx = RecordingFxRateSource(rates = { _, from, to ->
            (from.toEpochDay()..to.toEpochDay()).map { FxRatePoint(epochDay = it, rate = 9.7) }
        })
        val repo = HandelsbankenFundPriceRepository(
            computation = UnconfinedTestDispatcher(),
            client = FondlistaHtmlSource { _, _, _, _ -> html },
            fundPageClient = { "" },
            dao = dao,
            fundDao = fundDao,
            fxRateDao = fxRateDao,
            fxRateSource = fx,
            isinSources = emptyList()
        )

        repo.refresh("0P0001KRE7", since = LocalDate.of(2020, 1, 1))

        assertEquals(1, fx.calls.size)
        assertEquals(LocalDate.of(2026, 7, 21), fx.calls.first().second)
        assertEquals(LocalDate.of(2026, 7, 25), fx.calls.first().third)
    }

    @Test
    fun `SEK-fond fran fondlista cachas som vanligt`() = runTest {
        val html = historyHtml(fundId = "0P00000L4S", nav = "323,07", currency = "SEK", date = "2026-07-24")
        val repo = repository(client = FondlistaHtmlSource { _, _, _, _ -> html })

        repo.refresh("0P00000L4S", since = LocalDate.of(2020, 1, 1))

        assertEquals(323.07, repo.latestPrice("0P00000L4S")?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `refreshSince loser upp fondlista-id for en ISIN-identifierad fond och sparar det`() = runTest {
        // Utan uppslaget hamnar hela importerade portföljer permanent på Avanza-grenen, som
        // ligger en handelsdag efter (issue #39).
        fundDao.stored[isinFond.fundId] = isinFond
        val client = CatalogAndHistorySource(
            catalogHtml = katalogHtml,
            historyByFundId = mapOf(
                "0P0000O30D" to historyHtml(fundId = "0P0000O30D", nav = "193,53", currency = "SEK", date = "2026-07-24")
            )
        )
        val avanza = FakeIsinSource(history = { _, _, _ ->
            listOf(IsinPricePoint(epochDay = LocalDate.of(2026, 7, 23).toEpochDay(), nav = 1.0, currency = "SEK"))
        })
        val repo = repository(client = client, fundPageClient = { fundPageMedIsin("LU0496367417") }, isinSources = listOf(avanza))

        val success = repo.refreshSince(isinFond.fundId, isinFond.isin!!, LocalDate.of(2020, 1, 1))

        assertTrue(success)
        assertEquals(listOf("0P0000O30D"), client.historyCalls)
        assertNull("Avanza ska inte behöva anropas när fondlista levererade", avanza.lastHistoryCall)
        // Uppslaget sparas på fonden — identiteten (fundId) är oförändrad.
        assertEquals("0P0000O30D", fundDao.stored[isinFond.fundId]?.fondlistaFundId)
        assertEquals("LU0496367417", fundDao.stored[isinFond.fundId]?.fundId)
        // Kurserna cachas under APPENS fundId, inte det uppslagna.
        assertEquals(193.53, repo.latestPrice("LU0496367417")?.nav ?: -1.0, 1e-9)
        assertNull(repo.latestPrice("0P0000O30D"))
    }

    @Test
    fun `uppslaget av fondlista-id skriver inte over en avgift som angavs under uppslaget`() = runTest {
        // Issue #304: uppslaget läser fonden, gör nätverksanrop och sparar sedan koden. Skrevs hela
        // den lästa raden tillbaka tappades en avgift användaren angav under tiden.
        fundDao.stored[isinFond.fundId] = isinFond
        val client = CatalogAndHistorySource(
            catalogHtml = katalogHtml,
            historyByFundId = mapOf(
                "0P0000O30D" to historyHtml(fundId = "0P0000O30D", nav = "193,53", currency = "SEK", date = "2026-07-24")
            )
        )
        val repo = repository(
            client = client,
            fundPageClient = {
                fundDao.setManualFeePercent(isinFond.fundId, 0.2)
                fundPageMedIsin("LU0496367417")
            }
        )

        assertTrue(repo.refreshSince(isinFond.fundId, isinFond.isin!!, LocalDate.of(2020, 1, 1)))

        assertEquals("0P0000O30D", fundDao.stored[isinFond.fundId]?.fondlistaFundId)
        assertEquals(0.2, fundDao.stored[isinFond.fundId]?.manualFeePercent ?: -1.0, 1e-9)
    }

    @Test
    fun `resolveFondlistaFundId provar flera rankade kandidater tills ISIN stammer`() = runTest {
        // Verklig andelsklasskollision (Handelsbanken Sverige-familjen): fondens namn delar
        // suffix-tokenet "sek" med tre felaktiga syskon, som Jaccard-rankar högre än den
        // suffixlösa basfonden — trots att basfonden (SE0000582033) är rätt träff. Bara den
        // högst rankade kandidaten verifierades tidigare; nu ska ISIN-verifieringen fortsätta
        // till nästa rankade kandidat tills en stämmer.
        val a1Fond = isinFond.copy(
            fundId = "SE0000582033",
            isin = "SE0000582033",
            name = "Handelsbanken Sverige (A1 SEK)",
            currency = "SEK"
        )
        fundDao.stored[a1Fond.fundId] = a1Fond
        val familjeKatalogHtml = """
            <select id="FundId" name="FundId"><option value="">Välj fond</option>
            <option value="SHB0000387">Handelsbanken Sverige (A10 SEK)</option>
            <option value="SHB0000541">Handelsbanken Sverige (A9 SEK)</option>
            <option value="SHB0000610">Handelsbanken Sverige (B1 SEK)</option>
            <option value="0P00000F8J">Handelsbanken Sverige</option>
            </select>
        """.trimIndent()
        val client = CatalogAndHistorySource(
            catalogHtml = familjeKatalogHtml,
            historyByFundId = mapOf(
                "0P00000F8J" to historyHtml(fundId = "0P00000F8J", nav = "193,53", currency = "SEK", date = "2026-07-24")
            )
        )
        val fundPageIsinByCandidate = mapOf(
            "SHB0000387" to "SE0000000001",
            "SHB0000541" to "SE0000000002",
            "SHB0000610" to "SE0000000003",
            "0P00000F8J" to "SE0000582033"
        )
        val repo = repository(client = client, fundPageClient = { fundId -> fundPageMedIsin(requireNotNull(fundPageIsinByCandidate[fundId])) })

        val success = repo.refreshSince(a1Fond.fundId, a1Fond.isin!!, LocalDate.of(2020, 1, 1))

        assertTrue(success)
        assertEquals("0P00000F8J", fundDao.stored[a1Fond.fundId]?.fondlistaFundId)
        assertEquals(193.53, repo.latestPrice(a1Fond.fundId)?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `redan uppslaget fondlista-id ateranvands utan ny kataloghamtning`() = runTest {
        fundDao.stored[isinFond.fundId] = isinFond.copy(fondlistaFundId = "0P0000O30D")
        val client = CatalogAndHistorySource(
            catalogHtml = katalogHtml,
            historyByFundId = mapOf(
                "0P0000O30D" to historyHtml(fundId = "0P0000O30D", nav = "193,53", currency = "SEK", date = "2026-07-24")
            )
        )
        val repo = repository(client = client, fundPageClient = { throw IOException("ska inte behövas") })

        assertTrue(repo.refreshSince(isinFond.fundId, isinFond.isin!!, LocalDate.of(2020, 1, 1)))

        assertEquals(0, client.catalogCalls)
        assertEquals(listOf("0P0000O30D"), client.historyCalls)
    }

    @Test
    fun `fel isin pa katalogkandidaten ger inget uppslag och faller tillbaka pa ISIN-kedjan`() = runTest {
        // Hellre Avanza än fel fond — ISIN måste stämma innan ett id sparas.
        fundDao.stored[isinFond.fundId] = isinFond
        val client = CatalogAndHistorySource(catalogHtml = katalogHtml, historyByFundId = emptyMap())
        val avanza = FakeIsinSource(history = { _, _, _ ->
            listOf(IsinPricePoint(epochDay = LocalDate.of(2026, 7, 23).toEpochDay(), nav = 55.0, currency = "SEK"))
        })
        val repo = repository(client = client, fundPageClient = { fundPageMedIsin("SE0009999999") }, isinSources = listOf(avanza))

        assertTrue(repo.refreshSince(isinFond.fundId, isinFond.isin!!, LocalDate.of(2020, 1, 1)))

        assertNull(fundDao.stored[isinFond.fundId]?.fondlistaFundId)
        assertTrue(client.historyCalls.isEmpty())
        assertEquals(55.0, repo.latestPrice(isinFond.fundId)?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `olosbar fond gor inte om uppslaget vid varje uppdatering`() = runTest {
        // En fond som saknas i katalogen (t.ex. en andelsklass som inte säljs där) får annars
        // ett katalog- och sidanrop per kursuppdatering, i all evighet.
        fundDao.stored[isinFond.fundId] = isinFond
        val client = CatalogAndHistorySource(catalogHtml = katalogHtml, historyByFundId = emptyMap())
        var sidanrop = 0
        val repo = repository(
            client = client,
            fundPageClient = {
                sidanrop++
                fundPageMedIsin("SE0009999999")
            },
            isinSources = listOf(FakeIsinSource())
        )

        repeat(3) { repo.refreshSince(isinFond.fundId, isinFond.isin!!, LocalDate.of(2020, 1, 1)) }

        assertEquals(1, client.catalogCalls)
        assertEquals(1, sidanrop)
    }

    @Test
    fun `refreshSince backfillar analyshistoriken fast cachen redan har nyare punkter`() = runTest {
        // Issue #214: en fond köpt för tre månader sedan har cachen full från köpet till i dag.
        // Analysens horisont ligger tre år bakåt — då måste hela spannet hämtas en gång, inte
        // bara det korta fönstret, trots att cachen redan har färska kurser.
        val days = TestDays()
        val today = days.today
        val purchase = today.minusDays(91)
        val since = FundAnalysisCalc.analysisHistoryStart(purchase, today)
        (purchase.toEpochDay()..today.toEpochDay()).forEach { day ->
            dao.stored.add(FundPriceEntity(fundId = "SHB0000442", epochDay = day, nav = 100.0, currency = "SEK"))
        }
        val client = RecordingSource()
        val repo = repository(client = client)

        repo.refreshSince("SHB0000442", "SE0004297927", since)

        assertEquals(since, client.calls.single().from)
        days.assertForTestDay(client.calls.single().to) { it }

        // När backfillen landat når cachen horisonten, och nästa uppdatering tar bara det korta fönstret.
        dao.stored.add(FundPriceEntity(fundId = "SHB0000442", epochDay = since.toEpochDay(), nav = 90.0, currency = "SEK"))
        client.calls.clear()
        repo.refreshSince("SHB0000442", "SE0004297927", since)
        days.assertForTestDay(client.calls.single().from) { it.minusDays(60) }
    }

    @Test
    fun `needsBackfill foljer samma cachekontroll som hamtningen, utan natverk`() = runTest {
        val since = LocalDate.of(2023, 10, 21) // lördag
        val client = RecordingSource()
        val repo = repository(client = client)

        assertTrue("tom cache", repo.needsBackfill("SHB0000442", since))
        dao.stored.add(FundPriceEntity(fundId = "SHB0000442", epochDay = LocalDate.of(2025, 1, 2).toEpochDay(), nav = 100.0, currency = "SEK"))
        assertTrue("cachen når inte horisonten", repo.needsBackfill("SHB0000442", since))
        dao.stored.add(FundPriceEntity(fundId = "SHB0000442", epochDay = since.plusDays(2).toEpochDay(), nav = 100.0, currency = "SEK"))
        assertFalse("framme inom toleransen", repo.needsBackfill("SHB0000442", since))
        assertTrue(client.calls.isEmpty())
    }

    @Test
    fun `en horisont pa en helg eller rod dag ger ingen ny helhamtning`() = runTest {
        // Cachen börjar på måndagen efter en horisont som föll på lördagen: framme, inom toleransen.
        val since = LocalDate.of(2023, 10, 21) // lördag
        dao.stored.add(FundPriceEntity(fundId = "SHB0000442", epochDay = since.plusDays(2).toEpochDay(), nav = 100.0, currency = "SEK"))
        val client = RecordingSource()
        val repo = repository(client = client)
        val days = TestDays()

        repo.refresh("SHB0000442", since = since)
        repo.refreshSince("SHB0000442", "SE0004297927", since)

        assertEquals(2, client.calls.size)
        client.calls.forEach { call -> days.assertForTestDay(call.from) { it.minusDays(60) } }
    }

    @Test
    fun `en fond yngre an horisonten helhamtas en gang per process, sedan bara kort fonster`() = runTest {
        // Källan börjar efter horisonten: cachen kan aldrig nå `since`. Efter en helhämtning
        // minns repositoryt källans första dag och hämtar sedan bara det korta fönstret.
        val since = LocalDate.of(2023, 1, 2)
        val launch = LocalDate.of(2025, 3, 3)
        val client = RecordingSource(historyHtml(fundId = "SHB0000442", nav = "100,00", currency = "SEK", date = launch.toString()))
        val repo = repository(client = client)
        val days = TestDays()

        repo.refresh("SHB0000442", since = since)
        repo.refresh("SHB0000442", since = since)
        repo.refreshSince("SHB0000442", "SE0004297927", since)

        assertEquals(since, client.calls[0].from)
        days.assertForTestDay(client.calls[1].from) { it.minusDays(60) }
        days.assertForTestDay(client.calls[2].from) { it.minusDays(60) }

        // En ny process (ny instans, samma cache) får högst en ny helhämtning.
        val restarted = repository(client = client)
        client.calls.clear()
        restarted.refresh("SHB0000442", since = since)
        restarted.refresh("SHB0000442", since = since)
        assertEquals(since, client.calls[0].from)
        days.assertForTestDay(client.calls[1].from) { it.minusDays(60) }
    }

    @Test
    fun `refreshSince ber ISIN-kedjan om hela analyshistoriken en gang, sedan kort fonster`() = runTest {
        // Utan plattformskod går fonden via ISIN-kedjan, som har samma cachekontroll (issue #214).
        val days = TestDays()
        val since = FundAnalysisCalc.analysisHistoryStart(null, days.today)
        val calls = mutableListOf<Pair<LocalDate, LocalDate>>()
        val avanza = FakeIsinSource(history = { _, from, to ->
            calls += from to to
            listOf(IsinPricePoint(epochDay = to.toEpochDay(), nav = 12.0, currency = "SEK"))
        })
        val repo = repository(isinSources = listOf(avanza))

        assertTrue(repo.refreshSince("LU0496367417", "LU0496367417", since))
        assertTrue(repo.refreshSince("LU0496367417", "LU0496367417", since))

        // Först det långa spannet och förtätningen av de senaste dagarna (issue #35); andra
        // gången bara det korta fönstret, utan förtätning.
        assertEquals(3, calls.size)
        assertEquals(since, calls[0].first)
        calls.forEach { (_, to) -> days.assertForTestDay(to) { it } }
        calls.drop(1).forEach { (from, to) -> assertEquals(to.minusDays(60), from) }
    }

    @Test
    fun `refreshSince hoppar over fondlista for fonder som saknas i katalogen`() = runTest {
        // `findFundByIsin`-fonder har `fundId == isin` och finns per definition inte i
        // fondlista-katalogen — ett anrop dit vore bara ett bortkastat nätverksanrop.
        val since = LocalDate.of(2020, 1, 1)
        val client = RecordingSource()
        val avanza = FakeIsinSource(history = { _, _, _ ->
            listOf(IsinPricePoint(epochDay = since.toEpochDay(), nav = 12.0, currency = "SEK"))
        })
        val repo = repository(client = client, isinSources = listOf(avanza))

        repo.refreshSince("LU0496367417", "LU0496367417", since)

        assertTrue(client.calls.isEmpty())
        assertEquals(12.0, repo.latestPrice("LU0496367417")?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `refreshSince hamtar och cachar historik fran forsta kallan som ger traff`() = runTest {
        val since = LocalDate.of(2020, 1, 1)
        val source = FakeIsinSource(history = { _, _, _ ->
            listOf(IsinPricePoint(epochDay = since.toEpochDay(), nav = 123.45, currency = "SEK"))
        })
        val repo = repository(isinSources = listOf(source))

        val success = repo.refreshSince("SHB0000442", "SE0004297927", since)

        assertTrue(success)
        assertEquals("SE0004297927", source.lastHistoryCall?.first)
        assertEquals(123.45, repo.latestPrice("SHB0000442")?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `refreshSince provar nasta kalla om forsta ar tom eller ger fel`() = runTest {
        val since = LocalDate.of(2020, 1, 1)
        val failing = FailingIsinSource()
        val empty = FakeIsinSource()
        val working = FakeIsinSource(history = { _, _, _ ->
            listOf(IsinPricePoint(epochDay = since.toEpochDay(), nav = 99.0, currency = "SEK"))
        })
        val repo = repository(isinSources = listOf(failing, empty, working))

        repo.refreshSince("SHB0000442", "SE0004297927", since)

        assertEquals(99.0, repo.latestPrice("SHB0000442")?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `refreshSince hamtar dessutom ett kort farskt fonster fran samma kalla`() = runTest {
        // issue #35: samma förtätningsprincip som för Handelsbanken-källan (se testet ovan),
        // men för ISIN-kedjan — bara relevant när `since` ligger långt tillbaka (annars är
        // det ursprungliga anropet redan ett kort fönster, se testet nedan).
        val since = LocalDate.of(2020, 1, 1)
        val calls = mutableListOf<Triple<LocalDate, LocalDate, LocalDate>>()
        val source = FakeIsinSource(history = { _, from, to ->
            calls.add(Triple(since, from, to))
            listOf(IsinPricePoint(epochDay = since.toEpochDay(), nav = 123.45, currency = "SEK"))
        })
        val repo = repository(isinSources = listOf(source))

        repo.refreshSince("SHB0000442", "SE0004297927", since)

        val today = LocalDate.now()
        assertEquals(2, calls.size)
        assertEquals(since, calls[0].second)
        assertEquals(today.minusDays(60), calls[1].second)
        assertEquals(today, calls[1].third)
    }

    @Test
    fun `refreshSince hoppar over det farska fonstret om since redan ligger inom det`() = runTest {
        val since = LocalDate.now().minusDays(10)
        var callCount = 0
        val source = FakeIsinSource(history = { _, _, _ ->
            callCount++
            listOf(IsinPricePoint(epochDay = since.toEpochDay(), nav = 100.0, currency = "SEK"))
        })
        val repo = repository(isinSources = listOf(source))

        repo.refreshSince("SHB0000442", "SE0004297927", since)

        assertEquals(1, callCount)
    }

    @Test
    fun `refreshSince behaller cache om ingen kalla ger traff`() = runTest {
        dao.stored.add(FundPriceEntity(fundId = "SHB0000442", epochDay = 100, nav = 140.0, currency = "SEK"))
        val repo = repository(isinSources = listOf(FailingIsinSource(), FakeIsinSource()))

        val success = repo.refreshSince("SHB0000442", "SE0004297927", LocalDate.of(2020, 1, 1))

        assertFalse(success)
        assertEquals(140.0, repo.latestPrice("SHB0000442")?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `suggestIsin returnerar forsta kallans forslag`() = runTest {
        val repo = repository(isinSources = listOf(FailingIsinSource(), FakeIsinSource(suggestion = { "SE0004297927" })))

        assertEquals("SE0004297927", repo.suggestIsin("Spiltan Aktiefond Investmentbolag"))
    }

    @Test
    fun `suggestIsin ar null om ingen kalla har ett forslag`() = runTest {
        val repo = repository(isinSources = listOf(FakeIsinSource()))

        assertNull(repo.suggestIsin("Okänd fond"))
    }

    @Test
    fun `findFundByIsin bygger en Fund med isin som fundId fran forsta kallan som ger traff`() = runTest {
        val source = FakeIsinSource(fundInfo = { isin ->
            if (isin == "LU0496367417") IsinFundInfo(name = "Franklin Gold and Prec Mtls A(acc)USD", currency = "USD") else null
        })
        val repo = repository(isinSources = listOf(source))

        val fund = repo.findFundByIsin("LU0496367417")

        assertEquals("LU0496367417", fund?.fundId)
        assertEquals("LU0496367417", fund?.isin)
        assertEquals("Franklin Gold and Prec Mtls A(acc)USD", fund?.name)
        assertEquals("USD", fund?.currency)
    }

    @Test
    fun `findFundByIsin markerar en fond som vanlig fond och en ETF-traff som ETF`() = runTest {
        // Issue #304: typen kommer ur källan (IsinFundInfo), inte ur en gissning i repositoryt.
        val source = FakeIsinSource(fundInfo = { isin ->
            when (isin) {
                "IE00BMFKG444" -> IsinFundInfo(name = "Xtrackers NASDAQ 100 UCITS ETF 1C", currency = "SEK", instrumentType = InstrumentType.ETF)
                "LU0496367417" -> IsinFundInfo(name = "Franklin Gold and Prec Mtls A(acc)USD", currency = "USD")
                else -> null
            }
        })
        val repo = repository(isinSources = listOf(source))

        assertEquals(InstrumentType.ETF, repo.findFundByIsin("IE00BMFKG444")?.instrumentType)
        assertEquals(InstrumentType.FUND, repo.findFundByIsin("LU0496367417")?.instrumentType)
    }

    @Test
    fun `refreshSince for en ETF slar inte upp fondlista-id utan gar direkt till ISIN-kedjan`() = runTest {
        // En ETF finns inte i fondlista-katalogen (issue #304): uppslaget vore ett katalog- och sidanrop i onödan.
        val etf = FundEntity(fundId = "IE00BMFKG444", name = "Xtrackers NASDAQ 100 UCITS ETF 1C", currency = "SEK", isin = "IE00BMFKG444", instrumentType = InstrumentType.ETF.name)
        fundDao.stored[etf.fundId] = etf
        val client = CatalogAndHistorySource(catalogHtml = katalogHtml, historyByFundId = emptyMap())
        var fundPageCalls = 0
        val avanza = FakeIsinSource(history = { _, _, _ ->
            listOf(IsinPricePoint(epochDay = LocalDate.of(2026, 7, 23).toEpochDay(), nav = 658.2, currency = "SEK"))
        })
        val repo = repository(client = client, fundPageClient = {
            fundPageCalls++
            ""
        }, isinSources = listOf(avanza))

        assertTrue(repo.refreshSince(etf.fundId, etf.isin!!, LocalDate.of(2026, 1, 1)))

        assertEquals(0, client.catalogCalls)
        assertEquals(0, fundPageCalls)
        assertEquals(658.2, repo.latestPrice(etf.fundId)?.nav ?: -1.0, 1e-9)
    }

    @Test
    fun `en fond tillagd fran Avanza i Fondsok far kurser via Avanza-kedjan`() = runTest {
        // Issue #327: Fondsök sparar en fond som bara finns hos Avanza med ISIN som fundId och typen FUND.
        // Katalogen har ingen fond med det namnet, så kurserna ska komma från AvanzaPriceSource – i kronor
        // och under appens fundId – även när fonden själv är i annan valuta. Påhittad fond.
        val avanzaFond = FundEntity(fundId = "LU0000NDR003", name = "Nordisk Dollarränta (USD)", currency = "USD", isin = "LU0000NDR003", instrumentType = InstrumentType.FUND.name)
        fundDao.stored[avanzaFond.fundId] = avanzaFond
        val client = CatalogAndHistorySource(catalogHtml = katalogHtml, historyByFundId = emptyMap())
        val avanzaSource = object : AvanzaSource {
            val chartCalls = mutableListOf<String>()
            override suspend fun search(query: String): String = """{"fundSearchViews":[{"isin":"LU0000NDR003","name":"Nordisk Dollarränta (USD)","orderbookId":"5003"}]}"""
            override suspend fun fetchGuide(orderbookId: String): String = """{"isin":"LU0000NDR003","currency":"USD","risk":2}"""
            override suspend fun fetchChart(orderbookId: String, from: LocalDate, to: LocalDate): String {
                chartCalls += orderbookId
                // 2026-07-23 00:00 svensk tid.
                return """{"dataSerie":[{"x":1784757600000,"y":371.5}]}"""
            }
            override suspend fun fetchFundList(requestBody: String): String = error("används inte")
            override suspend fun searchInstruments(query: String): String = error("en fond ska inte gå via ETF-sökningen")
            override suspend fun fetchEtf(orderbookId: String): String = error("används inte")
            override suspend fun fetchEtfDetails(orderbookId: String): String = error("används inte")
        }
        val repo = repository(client = client, fundPageClient = { "" }, isinSources = listOf(AvanzaPriceSource(avanzaSource)))

        assertTrue(repo.refreshSince(avanzaFond.fundId, avanzaFond.isin!!, LocalDate.of(2026, 1, 1)))

        // Helhämtningen och det korta färska fönstret – båda mot fondens orderbook-id hos Avanza.
        assertEquals(setOf("5003"), avanzaSource.chartCalls.toSet())
        assertTrue("inget fondlista-id gissas", client.historyCalls.isEmpty())
        assertNull(fundDao.stored[avanzaFond.fundId]?.fondlistaFundId)
        val latest = repo.latestPrice(avanzaFond.fundId)
        assertEquals(371.5, latest?.nav ?: -1.0, 1e-9)
        assertEquals("SEK", latest?.currency)
        assertEquals(LocalDate.of(2026, 7, 23).toEpochDay(), latest?.epochDay)
    }

    @Test
    fun `findFundByIsin provar nasta kalla om forsta ger fel`() = runTest {
        val working = FakeIsinSource(fundInfo = { IsinFundInfo(name = "Nordea Småbolagsfond Norden", currency = "SEK") })
        val repo = repository(isinSources = listOf(FailingIsinSource(), working))

        val fund = repo.findFundByIsin("FI0008813365")

        assertEquals("Nordea Småbolagsfond Norden", fund?.name)
    }

    @Test
    fun `findFundByIsin ar null om ingen kalla kanner till isin`() = runTest {
        val repo = repository(isinSources = listOf(FakeIsinSource()))

        assertNull(repo.findFundByIsin("SE0000000000"))
    }

    private fun historyHtml(fundId: String, nav: String, currency: String, date: String) = """
        <table><tbody>
        <tr class="funds-data">
            <td class="name "><span class="arrow" id="$fundId"></span></td>
            <td class="positive">$nav</td>
            <td class="left">$currency</td>
            <td>$date</td>
        </tr>
        </tbody></table>
    """.trimIndent()
}
