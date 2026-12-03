package se.kodhast.fonder.data.network

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.ExposureKind
import se.kodhast.fonder.domain.model.FundExposure
import se.kodhast.fonder.testing.ETF_DETAILS_WITH_EXPOSURES
import se.kodhast.fonder.testing.FUND_GUIDE_WITHOUT_EXPOSURES
import se.kodhast.fonder.testing.FUND_GUIDE_WITH_EXPOSURES

/**
 * [AvanzaExposureParser] (issue #307). Det viktigaste är enheterna: fondens vikter är procent, ETF:ens
 * bolag andel men dess länder och branscher procent – allt ska ut som andel 0–1. Blandas de blir en
 * post hundra gånger för stor eller för liten.
 */
class AvanzaExposureParserTest {

    private val fundIsin = "SE0000000001"
    private val etfIsin = "IE0000000003"

    private fun List<FundExposure>.of(kind: ExposureKind) = filter { it.kind == kind }.associateBy { it.key }

    private fun day(iso: String) = LocalDate.parse(iso).toEpochDay()

    @Test
    fun `fondens procent blir andel - bolag, lander och branscher`() {
        val parsed = AvanzaExposureParser.parseFundGuide(FUND_GUIDE_WITH_EXPOSURES, fundIsin)!!

        val holdings = parsed.of(ExposureKind.HOLDING)
        assertEquals(0.0652, holdings.getValue("apple").weight, 1e-12)
        assertEquals("Apple", holdings.getValue("apple").name)
        assertEquals(0.0465, holdings.getValue("microsoft").weight, 1e-12)
        assertEquals(0.7238, parsed.of(ExposureKind.COUNTRY).getValue("US").weight, 1e-12)
        assertEquals("USA", parsed.of(ExposureKind.COUNTRY).getValue("US").name)
        assertEquals(0.3016, parsed.of(ExposureKind.SECTOR).getValue("TECH").weight, 1e-12)
        assertTrue(parsed.all { it.fundIsin == fundIsin })
    }

    @Test
    fun `ETF-ens bolag ar redan andel men lander och branscher ar procent`() {
        val parsed = AvanzaExposureParser.parseEtfDetails(ETF_DETAILS_WITH_EXPOSURES, etfIsin)!!

        assertEquals(0.0817884, parsed.of(ExposureKind.HOLDING).getValue("apple").weight, 1e-12)
        assertEquals(0.97279828, parsed.of(ExposureKind.COUNTRY).getValue("US").weight, 1e-12)
        assertEquals("USA", parsed.of(ExposureKind.COUNTRY).getValue("US").name)
        assertEquals(0.5790305, parsed.of(ExposureKind.SECTOR).getValue("TECH").weight, 1e-12)
        assertTrue(parsed.all { it.fundIsin == etfIsin })
    }

    @Test
    fun `samma bolag och bransch far samma nyckel i fondens och ETF-ens svar`() {
        val fund = AvanzaExposureParser.parseFundGuide(FUND_GUIDE_WITH_EXPOSURES, fundIsin)!!
        val etf = AvanzaExposureParser.parseEtfDetails(ETF_DETAILS_WITH_EXPOSURES, etfIsin)!!

        // Bolagen kopplas ihop på namnet, branscherna på koden (fondens "Teknik" = ETF:ens TECH).
        assertEquals(setOf("apple", "walmart"), fund.of(ExposureKind.HOLDING).keys intersect etf.of(ExposureKind.HOLDING).keys)
        assertEquals(setOf("TECH", "CONSUMER_CYCLIC"), fund.of(ExposureKind.SECTOR).keys intersect etf.of(ExposureKind.SECTOR).keys)
        assertEquals("Konsument, cyklisk", etf.of(ExposureKind.SECTOR).getValue("CONSUMER_CYCLIC").name)
        assertEquals("Teknik", fund.of(ExposureKind.SECTOR).getValue("TECH").name)
        assertEquals(setOf("US"), fund.of(ExposureKind.COUNTRY).keys intersect etf.of(ExposureKind.COUNTRY).keys)
    }

    @Test
    fun `Walmart med olika orderbookId i fondens och ETF-ens svar far samma nyckel`() {
        // Live 2026-12-02: 4008 (USA) i fondens svar, 1706902 (Xetra) i ETF:ens – samma bolag.
        val fund = AvanzaExposureParser.parseFundGuide(FUND_GUIDE_WITH_EXPOSURES, fundIsin)!!.of(ExposureKind.HOLDING)
        val etf = AvanzaExposureParser.parseEtfDetails(ETF_DETAILS_WITH_EXPOSURES, etfIsin)!!.of(ExposureKind.HOLDING)

        assertEquals(0.0084, fund.getValue("walmart").weight, 1e-12)
        assertEquals(0.0269678, etf.getValue("walmart").weight, 1e-12)
    }

    @Test
    fun `bolagsnyckeln - bolagsform, noteringsord, skiljetecken och accenter stryks, aktieslaget star kvar`() {
        val key = AvanzaExposureParser::companyKey

        assertEquals("walmart", key("Walmart Inc."))
        assertEquals("alphabet a", key("Alphabet Inc Class A"))
        assertEquals("alphabet c", key("Alphabet Inc Class C"))
        assertEquals(key("Meta Platforms A"), key("Meta Platforms, Inc. Class A"))
        assertEquals("asml", key("ASML HOLDING"))
        assertEquals(key("ASML Holding N.V."), key("ASML HOLDING"))
        assertEquals("nestle", key("Nestlé S.A."))
        assertEquals("novartis", key("Novartis AG"))
        assertEquals("novo nordisk b", key("Novo Nordisk A/S ser. B"))
        assertEquals("volvo b", key("AB Volvo ser. B"))
        assertEquals("merck", key("Merck & Co"))
        assertEquals("johnson johnson", key("Johnson & Johnson"))
        assertEquals("mcdonalds", key("McDonald's Corp"))
        assertEquals("home depot", key("The Home Depot"))
        assertEquals("taiwan semiconductor manufacturing", key("Taiwan Semiconductor Manufacturing Co Ltd ADR"))
        // Ett namn som bara är en bolagsform behålls hellre än blir tomt.
        assertEquals("ab", key("AB"))
    }

    @Test
    fun `ett bolag med namn som inte ger nagon nyckel nycklas pa orderbookId, sedan ISIN`() {
        val json = """
            {"holdingChartData":[
                {"name":"–","y":1.0,"orderbookId":"5555","isin":"SE0000000099"},
                {"name":"—","y":2.0,"orderbookId":null,"isin":"SE0000000098"}
            ]}
        """.trimIndent()

        val holdings = AvanzaExposureParser.parseFundGuide(json, fundIsin)!!.of(ExposureKind.HOLDING)

        assertEquals(setOf("5555", "SE0000000098"), holdings.keys)
    }

    @Test
    fun `datumet ar svarets portfolioDate, for ETF-ens lander och branscher sortens updated`() {
        val fund = AvanzaExposureParser.parseFundGuide(FUND_GUIDE_WITH_EXPOSURES, fundIsin)!!
        val etf = AvanzaExposureParser.parseEtfDetails(ETF_DETAILS_WITH_EXPOSURES, etfIsin)!!

        assertTrue(fund.all { it.portfolioDateEpochDay == day("2026-11-30") })
        assertTrue(etf.filter { it.kind == ExposureKind.HOLDING }.all { it.portfolioDateEpochDay == day("2026-10-31") })
        assertTrue(etf.filter { it.kind != ExposureKind.HOLDING }.all { it.portfolioDateEpochDay == day("2026-10-15") })
    }

    @Test
    fun `en fond utan innehav ger en tom lista, inte null`() {
        assertEquals(emptyList<FundExposure>(), AvanzaExposureParser.parseFundGuide(FUND_GUIDE_WITHOUT_EXPOSURES, fundIsin))
        assertEquals(emptyList<FundExposure>(), AvanzaExposureParser.parseEtfDetails("""{"portfolioDate":"2026-10-31","fundExposures":[]}""", etfIsin))
    }

    @Test
    fun `en ETF-detaljvy utan exponeringar och utan ISIN kanns igen pa fondfakta och ger tom lista`() {
        // Detaljvyn har aldrig `isin` (live 2026-12-02); fondfakta finns i varje riktigt svar.
        val facts = """{"category":"Aktieindex","subCategory":"Nasdaq-100","issuer":"Testutgivaren","riskScore":"FOUR","introDate":"2020-01-01"}"""
        assertEquals(emptyList<FundExposure>(), AvanzaExposureParser.parseEtfDetails(facts, etfIsin))
        assertEquals(emptyList<FundExposure>(), AvanzaExposureParser.parseEtfDetails("""{"riskScore":"UNDEFINED"}""", etfIsin))
        // Guiden utan diagram känns igen på fondens fält, men inte på ett namn ensamt.
        assertEquals(emptyList<FundExposure>(), AvanzaExposureParser.parseFundGuide("""{"name":"Testfond Ränta","currency":"SEK"}""", fundIsin))
        assertNull(AvanzaExposureParser.parseFundGuide("""{"name":"NotFoundError","message":"saknas"}""", fundIsin))
    }

    @Test
    fun `ett felobjekt eller tomt objekt ar inget svar om fonden och ger null, inte tom lista`() {
        assertNull(AvanzaExposureParser.parseFundGuide("""{"statusCode":404,"message":"Not found"}""", fundIsin))
        assertNull(AvanzaExposureParser.parseFundGuide("{}", fundIsin))
        assertNull(AvanzaExposureParser.parseEtfDetails("""{"errorCode":"NOT_FOUND"}""", etfIsin))
        assertNull(AvanzaExposureParser.parseEtfDetails("{}", etfIsin))
    }

    @Test
    fun `ett svar som inte ar ett JSON-objekt ger null`() {
        assertNull(AvanzaExposureParser.parseFundGuide("<html>brandvägg</html>", fundIsin))
        assertNull(AvanzaExposureParser.parseFundGuide("[]", fundIsin))
        assertNull(AvanzaExposureParser.parseEtfDetails("", etfIsin))
    }

    @Test
    fun `ett trasigt falt tar inte de andra med sig, och trasiga poster hoppas over`() {
        val json = """
            {"portfolioDate":"inte ett datum",
             "holdingChartData":"inte en lista",
             "countryChartData":[
                {"name":"USA","y":"60.5","countryCode":"us"},
                {"name":"Utan vikt","countryCode":"XX"},
                {"name":"Noll","y":0,"countryCode":"ZZ"},
                {"name":"Negativ","y":-1.5,"countryCode":"NN"},
                {"y":3.0,"countryCode":"YY"},
                "inte ett objekt"
             ],
             "sectorChartData":[{"name":"Ny bransch","y":4.0}]}
        """.trimIndent()

        val parsed = AvanzaExposureParser.parseFundGuide(json, fundIsin)!!

        assertTrue(parsed.none { it.kind == ExposureKind.HOLDING })
        val countries = parsed.of(ExposureKind.COUNTRY)
        // Talet som sträng godtas och landskoden normaliseras; poster utan vikt, med vikt ≤ 0 eller utan namn stryks.
        assertEquals(setOf("US"), countries.keys)
        assertEquals(0.605, countries.getValue("US").weight, 1e-12)
        assertNull(countries.getValue("US").portfolioDateEpochDay)
        // En okänd bransch behåller sitt namn som nyckel.
        assertEquals(0.04, parsed.of(ExposureKind.SECTOR).getValue("Ny bransch").weight, 1e-12)
    }

    @Test
    fun `samma nyckel tva ganger slas ihop - vikterna summeras och forsta namnet galler`() {
        val json = """
            {"fundExposures":[
                {"orderbookId":"3323","name":"Apple","exposure":0.05},
                {"orderbookId":"3323","name":"Apple Inc","exposure":0.01}
            ]}
        """.trimIndent()

        val holding = AvanzaExposureParser.parseEtfDetails(json, etfIsin)!!.single()

        assertEquals("apple", holding.key)
        assertEquals("Apple", holding.name)
        assertEquals(0.06, holding.weight, 1e-12)
    }

    @Test
    fun `en sort som summerar over gransen efter normaliseringen stryks - kallan har bytt enhet`() {
        // ETF:ens bolag i procent i stället för andel: 8,2 + 8,0 = 16,2 "andelar" – hundra gånger för stort.
        val json = """
            {"fundExposures":[
                {"orderbookId":"3323","name":"Apple","exposure":8.17884},
                {"orderbookId":"4478","name":"NVIDIA","exposure":8.01965}
            ],
             "countryExposures":{"exposures":[{"countryCode":"US","countryName":"USA","weight":97.3}]}}
        """.trimIndent()

        val parsed = AvanzaExposureParser.parseEtfDetails(json, etfIsin)!!

        assertTrue(parsed.none { it.kind == ExposureKind.HOLDING })
        assertEquals(0.973, parsed.of(ExposureKind.COUNTRY).getValue("US").weight, 1e-12)
    }

    @Test
    fun `ETF-ens lander som lista direkt godtas ocksa, och en okand branschkod behalls`() {
        val json = """
            {"countryExposures":[{"countryCode":"SE","countryName":"Sverige","weight":100.0}],
             "sectorExposures":{"exposures":[{"sector":"SPACE","weight":2.0}]}}
        """.trimIndent()

        val parsed = AvanzaExposureParser.parseEtfDetails(json, etfIsin)!!

        assertEquals(1.0, parsed.of(ExposureKind.COUNTRY).getValue("SE").weight, 1e-12)
        assertEquals("SPACE", parsed.of(ExposureKind.SECTOR).getValue("SPACE").name)
    }

    @Test
    fun `branschtabellen ar en-till-en - varje kod har ett eget svenskt namn`() {
        val names = AvanzaExposureParser.SECTOR_NAMES

        assertEquals(11, names.size)
        assertEquals(names.size, names.values.map { it.lowercase() }.toSet().size)
    }
}
