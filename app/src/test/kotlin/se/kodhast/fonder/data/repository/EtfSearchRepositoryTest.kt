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
import se.kodhast.fonder.data.network.AvanzaSource
import se.kodhast.fonder.domain.model.EtfSearchHit
import se.kodhast.fonder.testing.XNAS_SEARCH_HITS

/**
 * ETF-sökningen för Fondsök (issue #304, POR-11, TP-22) mot sparade, trimmade svar från Avanza –
 * aldrig mot nätet. Påhittade ETF:er utom XNAS-svaret, som är verifierat live 2026-12-02.
 */
class EtfSearchRepositoryTest {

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
        private val details: (String) -> String = { "" }
    ) : AvanzaSource {
        val etfCalls = mutableListOf<String>()
        override suspend fun search(query: String): String = error("används inte")
        override suspend fun fetchGuide(orderbookId: String): String = error("används inte")
        override suspend fun fetchChart(orderbookId: String, from: LocalDate, to: LocalDate): String = error("används inte")
        override suspend fun fetchFundList(requestBody: String): String = error("används inte")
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

        val hits = AvanzaEtfSearchRepository(source).search("IE00BMFKG444")

        assertEquals(
            listOf(EtfSearchHit("2143396", "Xtrackers NASDAQ 100 UCITS ETF 1C", "IE00BMFKG444", "XNAS", "SEK", "Stockholmsbörsen")),
            hits
        )
        assertEquals(listOf("2143396"), source.etfCalls)
        assertTrue(hits.single().tradable)
    }

    @Test
    fun `ETF bara i euro ger en träff utan ISIN och utan anrop till detaljvyn`() = runTest {
        val source = Source(instrumentSearch = { eurOnly })

        val hit = AvanzaEtfSearchRepository(source).search("Alpin").single()

        assertEquals(EtfSearchHit("77", "Alpin Världsindex UCITS ETF", null, "ALPW", "EUR", "Xetra"), hit)
        assertTrue(source.etfCalls.isEmpty())
    }

    @Test
    fun `notering i kronor vars detaljvy inte går att tolka hoppas över`() = runTest {
        val hits = AvanzaEtfSearchRepository(Source(instrumentSearch = { xnasHits }, etf = { "{}" })).search("XNAS")

        assertTrue(hits.isEmpty())
    }

    @Test
    fun `nätverksfel ger tom lista`() = runTest {
        val hits = AvanzaEtfSearchRepository(Source(instrumentSearch = { throw IOException("nere") })).search("XNAS")

        assertTrue(hits.isEmpty())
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

        val hits = AvanzaEtfSearchRepository(source).search("UCITS")

        assertEquals(
            listOf(
                EtfSearchHit("9003", "Fjäll Räntor UCITS ETF", "SE0000FJRA01", "FJRA", "SEK", "Stockholmsbörsen"),
                EtfSearchHit("77", "Alpin Världsindex UCITS ETF", null, "ALPW", "EUR", "Xetra")
            ),
            hits
        )
        assertEquals(listOf("9001", "9003"), source.etfCalls)
    }

    @Test
    fun `avbrott i en träff släpps igenom och fälls inte till en tom lista`() = runTest {
        val source = Source(instrumentSearch = { xnasHits }, etf = { throw CancellationException("avbruten") })

        val thrown = runCatching { AvanzaEtfSearchRepository(source).search("XNAS") }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
    }

    @Test
    fun `högst fem ETF-träffar`() = runTest {
        val many = (1..8).joinToString(",", prefix = """{"hits":[""", postfix = "]}") {
            """{"type":"EXCHANGE_TRADED_FUND","title":"ETF nummer $it (E$it)","orderBookId":"$it","price":{"currency":"EUR"}}"""
        }

        assertEquals(EtfSearchRepository.MAX_HITS, AvanzaEtfSearchRepository(Source(instrumentSearch = { many })).search("ETF").size)
    }

    @Test
    fun `risknivån läses ur detaljvyn, fel ger okänd`() = runTest {
        val hit = EtfSearchHit("2143396", "Xtrackers NASDAQ 100 UCITS ETF 1C", "IE00BMFKG444", "XNAS", "SEK", "Stockholmsbörsen")
        val ok = Source(instrumentSearch = { "" }, details = { """{"category":"Aktieindex","issuer":"DWS","riskScore":"FIVE"}""" })
        val failing = Source(instrumentSearch = { "" }, details = { throw IOException("nere") })

        assertEquals(5, AvanzaEtfSearchRepository(ok).riskLevel(hit))
        assertNull(AvanzaEtfSearchRepository(failing).riskLevel(hit))
        assertNull(AvanzaEtfSearchRepository(ok).riskLevel(hit.copy(isin = null)))
    }
}
