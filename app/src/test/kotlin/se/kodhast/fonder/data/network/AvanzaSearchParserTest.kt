package se.kodhast.fonder.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Avanzas allmänna sök (issue #304, #327) mot trimmade svar i källans form – påhittade fonder och ETF:er,
 * aldrig nätet.
 */
class AvanzaSearchParserTest {

    @Test
    fun `en fond med taggar ger namn, id, valuta, fondtyp, index och region`() {
        val json = """
            {"hits":[{"type":"FUND","title":"Nordisk Global Index","orderBookId":"5001","buyable":true,
              "price":{"last":"272,05","currency":"SEK"},
              "fundTags":[{"title":"Aktiefond","category":"fund-type","tagCategory":"TYPE"},{"title":"Index","tagCategory":"INDEX"},
                          {"title":"Mix bolag","tagCategory":"ALIGNMENT"},{"title":"Global","tagCategory":"COMMON_REGION"}],
              "marketPlaceName":"Fondmarknaden"}]}
        """.trimIndent()

        assertEquals(
            listOf(AvanzaSearchParser.FundListing("5001", "Nordisk Global Index", "SEK", fundType = "Aktiefond", indexFund = true, region = "Global")),
            AvanzaSearchParser.parse(json)
        )
    }

    @Test
    fun `en fonds titel behålls hel även med parentes, utan taggar och valuta`() {
        // En fonds parentes är andelsklassen, inte en kortkod som för en ETF.
        val json = """{"hits":[{"type":"FUND","title":"Nordisk Dollarränta (A1 USD)","orderBookId":"5003","price":{"currency":null}}]}"""

        assertEquals(
            listOf(AvanzaSearchParser.FundListing("5003", "Nordisk Dollarränta (A1 USD)", "SEK", fundType = null, indexFund = false, region = null)),
            AvanzaSearchParser.parse(json)
        )
    }

    @Test
    fun `en fond i annan valuta behåller källans valuta`() {
        val json = """{"hits":[{"type":"FUND","title":"Nordisk Dollarränta","orderBookId":"5003","price":{"currency":"USD"}}]}"""

        assertEquals("USD", (AvanzaSearchParser.parse(json)?.single() as AvanzaSearchParser.FundListing).currency)
    }

    @Test
    fun `en ETF ger noteringen med kortkod, valuta och marknadsplats`() {
        val json = """{"hits":[{"type":"EXCHANGE_TRADED_FUND","title":"Nordisk Teknik 100 UCITS ETF (NT100)","orderBookId":"9001","price":{"currency":"SEK"},"marketPlaceName":"Stockholmsbörsen"}]}"""

        assertEquals(
            listOf(AvanzaSearchParser.EtfHit(AvanzaEtfParser.EtfListing("9001", "Nordisk Teknik 100 UCITS ETF", "NT100", "SEK", "Stockholmsbörsen"))),
            AvanzaSearchParser.parse(json)
        )
    }

    @Test
    fun `okända typer hoppas över`() {
        val json = """
            {"hits":[
                {"type":"STOCK","title":"Nordisk Teknik AB (NTAB)","orderBookId":"1","price":{"currency":"SEK"}},
                {"type":"INDEX","title":"Nordisk Index (NIX)","orderBookId":"2","price":{"currency":null}},
                {"type":"FAQ","title":"Hur köper jag fonder?"},
                {"type":"FUND","title":"Nordisk Global Index","orderBookId":"5001","price":{"currency":"SEK"}}
            ]}
        """.trimIndent()

        assertEquals(listOf("5001"), AvanzaSearchParser.parse(json)?.map { it.orderbookId })
    }

    @Test
    fun `en trasig träff fäller inte de andra`() {
        val json = """
            {"hits":[
                {"type":"FUND","title":"Trasig","orderBookId":"5000","price":"inte ett objekt"},
                {"type":"FUND","orderBookId":"5004"},
                {"type":"FUND","title":"Utan id"},
                {"type":"EXCHANGE_TRADED_FUND","title":"ETF utan valuta (EUV)","orderBookId":"9009"},
                {"type":"FUND","title":"Nordisk Global Index","orderBookId":"5001","price":{"currency":"SEK"},"fundTags":"inte en lista"},
                {"type":"FUND","title":"Nordisk Tillväxtmarknader","orderBookId":"5002","price":{"currency":"SEK"}}
            ]}
        """.trimIndent()

        assertEquals(listOf("5002"), AvanzaSearchParser.parse(json)?.map { it.orderbookId })
    }

    @Test
    fun `ett svar som inte går att tolka är null, ett svar utan träffar en tom lista`() {
        assertNull(AvanzaSearchParser.parse("inte json"))
        assertNull(AvanzaSearchParser.parse(""))
        assertNull(AvanzaSearchParser.parse("""{"totalNumberOfHits":0}"""))
        assertTrue(AvanzaSearchParser.parse("""{"totalNumberOfHits":0,"hits":[]}""")!!.isEmpty())
    }
}
