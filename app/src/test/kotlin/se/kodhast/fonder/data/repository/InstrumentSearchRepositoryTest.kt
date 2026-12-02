package se.kodhast.fonder.data.repository

import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.network.AvanzaSource
import se.kodhast.fonder.domain.model.AvanzaSearchHit
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.testing.XNAS_SEARCH_HITS

/**
 * Sökningen hos Avanza för Fondsök (issue #304, #327; NAV-3, POR-11, TP-22) mot sparade, trimmade svar från
 * Avanza – aldrig mot nätet. Påhittade fonder och ETF:er utom XNAS-svaret, som är verifierat live 2026-12-02.
 */
class InstrumentSearchRepositoryTest {

    /** Felvägen loggar – `Log` finns inte i JVM-testerna. */
    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private class Source(
        private val instrumentSearch: (String) -> String,
        private val etf: (String) -> String = { "" },
        private val details: (String) -> String = { "" },
        private val guide: (String) -> String = { error("används inte") },
        private val fundList: (String) -> String = { error("används inte") }
    ) : AvanzaSource {
        val etfCalls = mutableListOf<String>()
        val guideCalls = mutableListOf<String>()
        val fundListCalls = mutableListOf<String>()
        override suspend fun search(query: String): String = error("används inte")
        override suspend fun fetchGuide(orderbookId: String): String {
            guideCalls += orderbookId
            return guide(orderbookId)
        }
        override suspend fun fetchChart(orderbookId: String, from: LocalDate, to: LocalDate): String = error("används inte")
        override suspend fun fetchFundList(requestBody: String): String {
            fundListCalls += requestBody
            return fundList(requestBody)
        }
        override suspend fun searchInstruments(query: String): String = instrumentSearch(query)
        override suspend fun fetchEtf(orderbookId: String): String {
            etfCalls += orderbookId
            return etf(orderbookId)
        }
        override suspend fun fetchEtfDetails(orderbookId: String): String = details(orderbookId)
    }

    private val xnasHits = XNAS_SEARCH_HITS

    private val xnasDetails = """
        {"orderbookId":"2143396","name":"Xtrackers NASDAQ 100 UCITS ETF 1C","isin":"IE00BMFKG444",
         "listing":{"shortName":"XNAS","currency":"SEK","marketPlaceName":"Stockholmsbörsen"},"type":"EXCHANGE_TRADED_FUND"}
    """.trimIndent()

    private val eurOnly = """
        {"hits":[
            {"type":"EXCHANGE_TRADED_FUND","title":"Alpin Världsindex UCITS ETF (ALPW)","orderBookId":"77","price":{"currency":"EUR"},"marketPlaceName":"Xetra"},
            {"type":"STOCK","title":"Alpin AB (ALP)","orderBookId":"78","price":{"currency":"SEK"},"marketPlaceName":"Stockholmsbörsen"}
        ]}
    """.trimIndent()

    @Test
    fun `två noteringar av samma ETF ger en träff i kronor med ISIN ur detaljvyn`() = runTest {
        val source = Source(instrumentSearch = { xnasHits }, etf = { xnasDetails })

        val hits = AvanzaInstrumentSearchRepository(source).search("IE00BMFKG444").getOrThrow()

        assertEquals(
            listOf(AvanzaSearchHit("2143396", "Xtrackers NASDAQ 100 UCITS ETF 1C", InstrumentType.ETF, "IE00BMFKG444", "SEK", "XNAS", "Stockholmsbörsen")),
            hits
        )
        assertEquals(listOf("2143396"), source.etfCalls)
        assertTrue(hits.single().tradable)
    }

    @Test
    fun `ETF bara i euro ger en träff utan ISIN och utan anrop till detaljvyn`() = runTest {
        val source = Source(instrumentSearch = { eurOnly })

        val hit = AvanzaInstrumentSearchRepository(source).search("Alpin").getOrThrow().single()

        assertEquals(AvanzaSearchHit("77", "Alpin Världsindex UCITS ETF", InstrumentType.ETF, null, "EUR", "ALPW", "Xetra"), hit)
        assertTrue(source.etfCalls.isEmpty())
    }

    @Test
    fun `notering i kronor vars detaljvy inte går att tolka hoppas över`() = runTest {
        val hits = AvanzaInstrumentSearchRepository(Source(instrumentSearch = { xnasHits }, etf = { "{}" })).search("XNAS").getOrThrow()

        assertTrue(hits.isEmpty())
    }

    @Test
    fun `nätverksfel ger ett fel, inte en tom lista`() = runTest {
        val result = AvanzaInstrumentSearchRepository(Source(instrumentSearch = { throw IOException("nere") })).search("XNAS")

        assertEquals(DataError.Network, result.exceptionOrNull())
    }

    @Test
    fun `ett svar som inte går att tolka ger ett tolkningsfel, inte ett nätverksfel – ett svar utan träffar en tom lista`() = runTest {
        assertEquals(DataError.SourceUnreadable, AvanzaInstrumentSearchRepository(Source(instrumentSearch = { "inte json" })).search("XNAS").exceptionOrNull())
        assertEquals(emptyList<AvanzaSearchHit>(), AvanzaInstrumentSearchRepository(Source(instrumentSearch = { """{"hits":[]}""" })).search("XNAS").getOrThrow())
    }

    @Test
    fun `en träff vars detaljvy felar hoppas över, övriga visas`() = runTest {
        val twoSek = """
            {"hits":[
                {"type":"EXCHANGE_TRADED_FUND","title":"Nordisk Teknik 100 UCITS ETF (NT100)","orderBookId":"9001","price":{"currency":"SEK"},"marketPlaceName":"Stockholmsbörsen"},
                {"type":"EXCHANGE_TRADED_FUND","title":"Fjäll Räntor UCITS ETF (FJRA)","orderBookId":"9003","price":{"currency":"SEK"},"marketPlaceName":"Stockholmsbörsen"},
                {"type":"EXCHANGE_TRADED_FUND","title":"Alpin Världsindex UCITS ETF (ALPW)","orderBookId":"77","price":{"currency":"EUR"},"marketPlaceName":"Xetra"}
            ]}
        """.trimIndent()
        val fjallDetails = """
            {"orderbookId":"9003","name":"Fjäll Räntor UCITS ETF","isin":"SE0000FJRA01",
             "listing":{"shortName":"FJRA","currency":"SEK","marketPlaceName":"Stockholmsbörsen"},"type":"EXCHANGE_TRADED_FUND"}
        """.trimIndent()
        val source = Source(
            instrumentSearch = { twoSek },
            etf = { id -> if (id == "9001") throw IOException("nere") else fjallDetails }
        )

        val hits = AvanzaInstrumentSearchRepository(source).search("UCITS").getOrThrow()

        assertEquals(
            listOf(
                AvanzaSearchHit("9003", "Fjäll Räntor UCITS ETF", InstrumentType.ETF, "SE0000FJRA01", "SEK", "FJRA", "Stockholmsbörsen"),
                AvanzaSearchHit("77", "Alpin Världsindex UCITS ETF", InstrumentType.ETF, null, "EUR", "ALPW", "Xetra")
            ),
            hits
        )
        assertEquals(listOf("9001", "9003"), source.etfCalls)
    }

    @Test
    fun `avbrott i en träff släpps igenom och fälls inte till en tom lista`() = runTest {
        val source = Source(instrumentSearch = { xnasHits }, etf = { throw CancellationException("avbruten") })

        val thrown = runCatching { AvanzaInstrumentSearchRepository(source).search("XNAS") }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
    }

    @Test
    fun `högst fem ETF-träffar`() = runTest {
        val many = (1..8).joinToString(",", prefix = """{"hits":[""", postfix = "]}") {
            """{"type":"EXCHANGE_TRADED_FUND","title":"ETF nummer $it (E$it)","orderBookId":"$it","price":{"currency":"EUR"}}"""
        }

        assertEquals(InstrumentSearchRepository.MAX_ETF_HITS, AvanzaInstrumentSearchRepository(Source(instrumentSearch = { many })).search("ETF").getOrThrow().size)
    }

    @Test
    fun `risknivån för en ETF läses ur detaljvyn, fel ger okänd`() = runTest {
        val hit = AvanzaSearchHit("2143396", "Xtrackers NASDAQ 100 UCITS ETF 1C", InstrumentType.ETF, "IE00BMFKG444", "SEK", "XNAS", "Stockholmsbörsen")
        val ok = Source(instrumentSearch = { "" }, details = { """{"category":"Aktieindex","issuer":"DWS","riskScore":"FIVE"}""" })
        val failing = Source(instrumentSearch = { "" }, details = { throw IOException("nere") })

        assertEquals(hit.copy(riskLevel = 5, detailsLoaded = true), AvanzaInstrumentSearchRepository(ok).details(hit))
        assertEquals(hit.copy(detailsLoaded = true), AvanzaInstrumentSearchRepository(failing).details(hit))
        assertNull(AvanzaInstrumentSearchRepository(ok).details(hit.copy(isin = null)).riskLevel)
    }

    // --- Vanliga fonder hos Avanza (issue #327) ---

    /** Påhittade fonder: två i fondlistan, en bara i Avanzas sök, och en ETF emellan. */
    private val fundsAndEtf = """
        {"hits":[
            {"type":"FUND","title":"Nordisk Global Index","orderBookId":"5001","price":{"last":"272,05","currency":"SEK"},
             "fundTags":[{"title":"Aktiefond","tagCategory":"TYPE"},{"title":"Index","tagCategory":"INDEX"},{"title":"Global","tagCategory":"COMMON_REGION"}],
             "marketPlaceName":"Fondmarknaden"},
            {"type":"EXCHANGE_TRADED_FUND","title":"Nordisk Teknik 100 UCITS ETF (NT100)","orderBookId":"9001","price":{"currency":"SEK"},"marketPlaceName":"Stockholmsbörsen"},
            {"type":"FUND","title":"Nordisk Tillväxtmarknader","orderBookId":"5002","price":{"currency":"SEK"},
             "fundTags":[{"title":"Aktiefond","tagCategory":"TYPE"},{"title":"Tillväxtmarknader","tagCategory":"COMMON_REGION"}]},
            {"type":"FUND","title":"Nordisk Dollarränta (USD)","orderBookId":"5003","price":{"currency":"SEK"},"fundTags":[]}
        ]}
    """.trimIndent()

    private val fundListPage = """
        {"fundListViews":[
            {"isin":"SE0000NGI001","name":"Nordisk Global Index","orderbookId":"5001","risk":4,"tagList":[]},
            {"isin":"SE0000NTM002","name":"Nordisk Tillväxtmarknader","orderbookId":"5002","risk":5,"tagList":[]}
        ],"totalNoFunds":2}
    """.trimIndent()

    private val nt100Details = """
        {"orderbookId":"9001","name":"Nordisk Teknik 100 UCITS ETF","isin":"IE0000NT1001",
         "listing":{"shortName":"NT100","currency":"SEK","marketPlaceName":"Stockholmsbörsen"},"type":"EXCHANGE_TRADED_FUND"}
    """.trimIndent()

    @Test
    fun `fonder och ETF i källans ordning, fondernas ISIN och risk ur ett anrop till fondlistan`() = runTest {
        val source = Source(instrumentSearch = { fundsAndEtf }, etf = { nt100Details }, fundList = { fundListPage })

        val hits = AvanzaInstrumentSearchRepository(source).search("nordisk").getOrThrow()

        assertEquals(
            listOf(
                AvanzaSearchHit("5001", "Nordisk Global Index", InstrumentType.FUND, "SE0000NGI001", "SEK", riskLevel = 4, fundType = "Aktiefond", indexFund = true, region = "Global"),
                AvanzaSearchHit("9001", "Nordisk Teknik 100 UCITS ETF", InstrumentType.ETF, "IE0000NT1001", "SEK", "NT100", "Stockholmsbörsen"),
                AvanzaSearchHit("5002", "Nordisk Tillväxtmarknader", InstrumentType.FUND, "SE0000NTM002", "SEK", riskLevel = 5, fundType = "Aktiefond", region = "Tillväxtmarknader"),
                // Inte i fondlistan: ISIN och risk slås upp med details (valutan för alla fonder).
                AvanzaSearchHit("5003", "Nordisk Dollarränta (USD)", InstrumentType.FUND, null, "SEK")
            ),
            hits
        )
        // Ett anrop till fondlistan för hela sökningen, med sökordet som namnfilter – guiden först i details.
        assertEquals(1, source.fundListCalls.size)
        assertTrue(source.fundListCalls.single().contains("\"name\":\"nordisk\""))
        assertTrue(source.guideCalls.isEmpty())
    }

    @Test
    fun `en sökning utan fonder anropar inte fondlistan`() = runTest {
        val source = Source(instrumentSearch = { XNAS_SEARCH_HITS }, etf = { xnasDetails })

        AvanzaInstrumentSearchRepository(source).search("XNAS").getOrThrow()

        assertTrue(source.fundListCalls.isEmpty())
    }

    @Test
    fun `fondlistan nere ger fonderna utan ISIN, inte ett fel i sökningen`() = runTest {
        val source = Source(instrumentSearch = { fundsAndEtf }, etf = { nt100Details }, fundList = { throw IOException("nere") })

        val funds = AvanzaInstrumentSearchRepository(source).search("nordisk").getOrThrow().filter { it.instrumentType == InstrumentType.FUND }

        assertEquals(3, funds.size)
        assertTrue(funds.all { it.isin == null && it.needsDetails })
    }

    @Test
    fun `en fonds ISIN och risknivå ur guiden, även i annan valuta`() = runTest {
        val hit = AvanzaSearchHit("5003", "Nordisk Dollarränta (USD)", InstrumentType.FUND, null, "SEK")
        val source = Source(instrumentSearch = { "" }, guide = { """{"isin":"LU0000NDR003","name":"Nordisk Dollarränta (USD)","currency":"USD","risk":2,"nav":36.7}""" })

        val detailed = AvanzaInstrumentSearchRepository(source).details(hit)

        assertEquals(hit.copy(isin = "LU0000NDR003", currency = "USD", riskLevel = 2, detailsLoaded = true), detailed)
        assertTrue("en fond i annan valuta kan följas – kurserna kommer i kronor", detailed.tradable)
        assertEquals(listOf("5003"), source.guideCalls)
    }

    @Test
    fun `en fonds valuta är guidens på båda vägarna – med eller utan fondlistan`() = runTest {
        // Söksvaret visar priset i kronor (och här i USD) – det är inte fondens valuta. Fondlistan ger ISIN för
        // 5001 men ingen valuta; 5003 finns bara i sök. Båda får guidens valuta, som findFundByIsin ger.
        val search = """
            {"hits":[
                {"type":"FUND","title":"Nordisk Global Index","orderBookId":"5001","price":{"currency":"USD"}},
                {"type":"FUND","title":"Nordisk Dollarränta (USD)","orderBookId":"5003","price":{"currency":"SEK"}}
            ]}
        """.trimIndent()
        val source = Source(
            instrumentSearch = { search },
            fundList = { fundListPage },
            guide = { id -> """{"isin":"LU0000${id}X","currency":"USD","risk":3}""" }
        )
        val repository = AvanzaInstrumentSearchRepository(source)

        val hits = repository.search("nordisk").getOrThrow()
        assertEquals(listOf("SEK", "SEK"), hits.map { it.currency })
        assertTrue("guiden är inte frågad än – den slås upp när fonden läggs till", hits.none { it.detailsLoaded })

        val detailed = hits.map { repository.details(it) }
        assertEquals(listOf("USD", "USD"), detailed.map { it.currency })
        assertEquals("fondlistans ISIN och risk står kvar", "SE0000NGI001" to 4, detailed[0].isin to detailed[0].riskLevel)
        assertEquals(listOf("5001", "5003"), source.guideCalls)
    }

    @Test
    fun `en guide utan valuta eller som felar ger kronor, som findFundByIsin`() = runTest {
        val hit = AvanzaSearchHit("5003", "Nordisk Dollarränta (USD)", InstrumentType.FUND, "LU0000NDR003", "USD")

        val noCurrency = AvanzaInstrumentSearchRepository(Source(instrumentSearch = { "" }, guide = { """{"risk":2}""" })).details(hit)
        val failing = AvanzaInstrumentSearchRepository(Source(instrumentSearch = { "" }, guide = { throw IOException("nere") })).details(hit)

        assertEquals("SEK", noCurrency.currency)
        assertEquals("SEK", failing.currency)
    }

    @Test
    fun `en guide utan ISIN eller som felar ger en fond som inte kan läggas till`() = runTest {
        val hit = AvanzaSearchHit("5003", "Nordisk Dollarränta (USD)", InstrumentType.FUND, null, "SEK")
        val noIsin = AvanzaInstrumentSearchRepository(Source(instrumentSearch = { "" }, guide = { """{"currency":"SEK","risk":9}""" })).details(hit)
        val failing = AvanzaInstrumentSearchRepository(Source(instrumentSearch = { "" }, guide = { throw IOException("nere") })).details(hit)

        assertEquals(hit.copy(detailsLoaded = true), noIsin)
        assertEquals(hit.copy(detailsLoaded = true), failing)
        assertTrue(!noIsin.tradable && !noIsin.needsDetails)
    }

    @Test
    fun `en trasig fondträff fäller inte de andra`() = runTest {
        val broken = """
            {"hits":[
                {"type":"FUND","title":"Nordisk Global Index","orderBookId":"5001","price":"inte ett objekt"},
                {"type":"FUND","orderBookId":"5004"},
                {"type":"FUND","title":"Nordisk Tillväxtmarknader","orderBookId":"5002","price":{"currency":"SEK"}}
            ]}
        """.trimIndent()
        val source = Source(instrumentSearch = { broken }, fundList = { fundListPage })

        val hits = AvanzaInstrumentSearchRepository(source).search("nordisk").getOrThrow()

        assertEquals(listOf("5002"), hits.map { it.orderbookId })
    }

    @Test
    fun `högst åtta träffar`() = runTest {
        val many = (1..10).joinToString(",", prefix = """{"hits":[""", postfix = "]}") {
            """{"type":"FUND","title":"Fond nummer $it","orderBookId":"$it","price":{"currency":"SEK"}}"""
        }
        val source = Source(instrumentSearch = { many }, fundList = { """{"fundListViews":[],"totalNoFunds":0}""" })

        assertEquals(InstrumentSearchRepository.MAX_HITS, AvanzaInstrumentSearchRepository(source).search("Fond").getOrThrow().size)
    }
}
