package se.kodhast.fonder.data.network

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.data.network.AvanzaEtfParser.EtfLookup

/**
 * Fixturerna är trimmade utdrag av verkliga svar från avanza.se (verifierat live 2026-12-02 mot
 * `/_api/search/filtered-search` och `/_api/market-etf/{id}`, issue #304). Söksvaret har
 * `orderBookId` med stort B och inget ISIN-fält; detaljvyn har `orderbookId` och ISIN.
 */
class AvanzaEtfParserTest {

    private val twoListings = """
        {"totalNumberOfHits":2,"hits":[
            {"type":"EXCHANGE_TRADED_FUND","title":"Xtrackers NASDAQ 100 UCITS ETF 1C (XNAS)","flagCode":"DE","orderBookId":"1233192","tradeable":true,"price":{"last":"58,72","currency":"EUR","todayChangePercent":"0,17"},"marketPlaceName":"Xetra","subType":"Aktieindex"},
            {"type":"EXCHANGE_TRADED_FUND","title":"Xtrackers NASDAQ 100 UCITS ETF 1C (XNAS)","flagCode":"SE","orderBookId":"2143396","tradeable":true,"price":{"last":"658,20","currency":"SEK","todayChangePercent":"0,37"},"marketPlaceName":"Stockholmsbörsen","subType":"Aktieindex"}
        ],"searchQuery":"IE00BMFKG444","facets":{"types":[{"type":"EXCHANGE_TRADED_FUND","count":2}]}}
    """.trimIndent()

    private val eurOnly = """
        {"totalNumberOfHits":1,"hits":[
            {"type":"EXCHANGE_TRADED_FUND","title":"Xtrackers NASDAQ 100 UCITS ETF 1C (XNAS)","orderBookId":"1233192","price":{"last":"58,72","currency":"EUR"},"marketPlaceName":"Xetra"}
        ]}
    """.trimIndent()

    private val mixedTypes = """
        {"hits":[
            {"type":"STOCK","title":"Nasdaq Inc (NDAQ)","orderBookId":"111","price":{"currency":"SEK"},"marketPlaceName":"Stockholmsbörsen"},
            {"type":"FUND","title":"Spiltan Aktiefond Investmentbolag","orderBookId":"325406","price":{"currency":"SEK"}},
            {"type":"EXCHANGE_TRADED_FUND","title":"XACT OMXS30 ESG (UCITS ETF) (XACT OMXS30)","orderBookId":"5510","price":{"currency":"SEK"},"marketPlaceName":"Stockholmsbörsen"}
        ]}
    """.trimIndent()

    private val etfDetails = """
        {"orderbookId":"2143396","name":"Xtrackers NASDAQ 100 UCITS ETF 1C","isin":"IE00BMFKG444","tradable":"BUYABLE_AND_SELLABLE",
         "listing":{"shortName":"XNAS","tickerSymbol":"XNAS","countryCode":"SE","currency":"SEK","marketPlaceCode":"XSTO","marketPlaceName":"Stockholmsbörsen"},
         "historicalClosingPrices":{"start":519.50,"startDate":"2025-08-20"},"type":"EXCHANGE_TRADED_FUND"}
    """.trimIndent()

    @Test
    fun `selectSekListing valjer noteringen i kronor bland tva noteringar`() {
        val lookup = AvanzaEtfParser.selectSekListing(twoListings)

        val listing = (lookup as EtfLookup.Found).listing
        assertEquals("2143396", listing.orderbookId)
        assertEquals("SEK", listing.currency)
        assertEquals("Xtrackers NASDAQ 100 UCITS ETF 1C", listing.name)
        assertEquals("XNAS", listing.shortName)
        assertEquals("Stockholmsbörsen", listing.marketPlace)
    }

    @Test
    fun `selectSekListing utan notering i kronor ger ingen traff men sager att ETF-en finns i annan valuta`() {
        val lookup = AvanzaEtfParser.selectSekListing(eurOnly)

        assertEquals(EtfLookup.OtherCurrencyOnly(name = "Xtrackers NASDAQ 100 UCITS ETF 1C", currencies = listOf("EUR")), lookup)
    }

    @Test
    fun `parseSearch filtrerar bort andra typer an ETF`() {
        val listings = AvanzaEtfParser.parseSearch(mixedTypes)

        assertEquals(listOf("5510"), listings.map { it.orderbookId })
    }

    @Test
    fun `parseSearch tar kortkoden ur titelns sista parentes aven med mellanslag`() {
        val listing = AvanzaEtfParser.parseSearch(mixedTypes).single()

        assertEquals("XACT OMXS30 ESG (UCITS ETF)", listing.name)
        assertEquals("XACT OMXS30", listing.shortName)
    }

    @Test
    fun `parseSearch behaller titeln som namn nar kortkod saknas`() {
        val json = """{"hits":[{"type":"EXCHANGE_TRADED_FUND","title":"En ETF utan kortkod","orderBookId":"1","price":{"currency":"SEK"}}]}"""

        val listing = AvanzaEtfParser.parseSearch(json).single()

        assertEquals("En ETF utan kortkod", listing.name)
        assertNull(listing.shortName)
        assertNull(listing.marketPlace)
    }

    @Test
    fun `parseSearch hoppar over traffar utan id eller valuta`() {
        val json = """
            {"hits":[
                {"type":"EXCHANGE_TRADED_FUND","title":"Utan id (A)","price":{"currency":"SEK"}},
                {"type":"EXCHANGE_TRADED_FUND","title":"Utan pris (B)","orderBookId":"2"},
                {"type":"EXCHANGE_TRADED_FUND","title":"Utan valuta (C)","orderBookId":"3","price":{"last":"1,00"}}
            ]}
        """.trimIndent()

        assertTrue(AvanzaEtfParser.parseSearch(json).isEmpty())
        assertEquals(EtfLookup.NotFound, AvanzaEtfParser.selectSekListing(json))
    }

    @Test
    fun `selectSekListing ar NotFound for bara andra typer`() {
        val json = """{"hits":[{"type":"FUND","title":"Spiltan Aktiefond Investmentbolag","orderBookId":"325406","price":{"currency":"SEK"}}]}"""

        assertEquals(EtfLookup.NotFound, AvanzaEtfParser.selectSekListing(json))
    }

    @Test
    fun `tomt eller trasigt svar ger inga traffar`() {
        assertTrue(AvanzaEtfParser.parseSearch("""{"totalNumberOfHits":0,"hits":[]}""").isEmpty())
        assertTrue(AvanzaEtfParser.parseSearch("").isEmpty())
        assertTrue(AvanzaEtfParser.parseSearch("inte json").isEmpty())
        assertEquals(EtfLookup.NotFound, AvanzaEtfParser.selectSekListing("""{"fundSearchViews":[]}"""))
        assertEquals(EtfLookup.NotFound, AvanzaEtfParser.selectSekListing("<html>"))
    }

    @Test
    fun `parseDetails laser isin kortkod och valuta ur market-etf`() {
        val details = AvanzaEtfParser.parseDetails(etfDetails)

        assertEquals(
            AvanzaEtfParser.EtfDetails(
                orderbookId = "2143396",
                isin = "IE00BMFKG444",
                name = "Xtrackers NASDAQ 100 UCITS ETF 1C",
                shortName = "XNAS",
                currency = "SEK",
                marketPlace = "Stockholmsbörsen"
            ),
            details
        )
    }

    @Test
    fun `parseDetails ar null utan isin, for annan typ och for trasigt svar`() {
        assertNull(AvanzaEtfParser.parseDetails("""{"orderbookId":"2143396","name":"X","type":"EXCHANGE_TRADED_FUND"}"""))
        assertNull(AvanzaEtfParser.parseDetails("""{"orderbookId":"1","name":"X","isin":"SE0000000001","type":"STOCK"}"""))
        assertNull(AvanzaEtfParser.parseDetails("inte json"))
    }

    // --- Fondfakta ur market-etf/{id}/details (issue #304, punkt 4) ---

    /** Trimmat utdrag av `market-etf/2143396/details` (verifierat live 2026-12-02); exponeringarna utelämnade. */
    private val etfFacts = """
        {"assetCategory":"Aktier","category":"Aktieindex","subCategory":"Nasdaq-100","issuer":"DWS",
         "description":"The investment objective of the Fund is to track the performance …","tradingUnit":1,
         "introDate":"2025-08-20","riskScore":"FIVE","holdingPeriod":"UNDEFINED","portfolioDate":"2026-10-31",
         "fundExposures":[{"orderbookId":"3323","name":"Apple","exposure":0.0817884,"instrumentType":"STOCK"}],
         "countryExposures":{"updated":"2026-10-31","exposures":[{"countryCode":"US","countryName":"USA","weight":97.279828}]}}
    """.trimIndent()

    private val sekListing = AvanzaEtfParser.EtfListing(
        orderbookId = "2143396",
        name = "Xtrackers NASDAQ 100 UCITS ETF 1C",
        shortName = "XNAS",
        currency = "SEK",
        marketPlace = "Stockholmsbörsen"
    )

    @Test
    fun `parseFundFacts mappar risk, utgivare, kategori och startdatum`() {
        val facts = AvanzaEtfParser.parseFundFacts(etfFacts, "IE00BMFKG444", sekListing)!!

        assertEquals("IE00BMFKG444", facts.isin)
        assertEquals("Xtrackers NASDAQ 100 UCITS ETF 1C", facts.name)
        assertEquals("2143396", facts.orderbookId)
        assertEquals(5, facts.risk)
        assertEquals("DWS", facts.companyName)
        assertEquals("Aktieindex, Nasdaq-100", facts.category)
        assertEquals(LocalDate.of(2025, 8, 20).toEpochDay(), facts.startDateEpochDay)
        assertTrue(facts.indexFund)
    }

    @Test
    fun `parseFundFacts satter ingen avgift, fondtyp eller taggar`() {
        val facts = AvanzaEtfParser.parseFundFacts(etfFacts, "IE00BMFKG444", sekListing)!!

        assertNull(facts.totalFee)
        assertNull(facts.managementFee)
        assertNull(facts.fundType)
        assertNull(facts.minimumBuy)
        assertTrue(facts.tags.isEmpty())
    }

    @Test
    fun `parseFundFacts ar inte indexfond utan index i kategorin`() {
        // XACT Sverige följer ett index men har kategorin "Hållbarhet" (stickprov 2026-12-02) — inget
        // i svaret belägger det, så den räknas inte som indexfond.
        val json = """{"category":"Hållbarhet","issuer":"XACT","riskScore":"FOUR","introDate":"2003-06-02"}"""

        val facts = AvanzaEtfParser.parseFundFacts(json, "SE0001056045", sekListing)!!

        assertEquals(false, facts.indexFund)
        assertEquals("Hållbarhet", facts.category)
    }

    @Test
    fun `riskLevel mappar ONE till SEVEN och lamnar okant som null`() {
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6, 7),
            listOf("ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX", "SEVEN").map { AvanzaEtfParser.riskLevel(it) }
        )
        assertNull(AvanzaEtfParser.riskLevel("UNDEFINED"))
        assertNull(AvanzaEtfParser.riskLevel("EIGHT"))
        assertNull(AvanzaEtfParser.riskLevel("5"))
        assertNull(AvanzaEtfParser.riskLevel(null))
    }

    @Test
    fun `parseFundFacts med riskScore UNDEFINED ger okand risk men en rad`() {
        val json = """{"category":"Aktieindex","issuer":"DWS","riskScore":"UNDEFINED"}"""

        val facts = AvanzaEtfParser.parseFundFacts(json, "IE00BMFKG444", sekListing)!!

        assertNull(facts.risk)
        assertEquals("Aktieindex", facts.category)
    }

    @Test
    fun `parseFundFacts ar null for trasigt eller tomt svar och tal okant datum`() {
        assertNull(AvanzaEtfParser.parseFundFacts("inte json", "IE00BMFKG444", sekListing))
        assertNull(AvanzaEtfParser.parseFundFacts("{}", "IE00BMFKG444", sekListing))
        assertNull(AvanzaEtfParser.parseFundFacts("<html>", "IE00BMFKG444", sekListing))
        val badDate = AvanzaEtfParser.parseFundFacts("""{"riskScore":"TWO","introDate":"snart"}""", "IE00BMFKG444", sekListing)!!
        assertNull(badDate.startDateEpochDay)
        assertEquals(2, badDate.risk)
    }
}
