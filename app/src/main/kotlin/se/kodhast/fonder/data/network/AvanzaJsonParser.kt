package se.kodhast.fonder.data.network

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import se.kodhast.fonder.domain.model.IsinPricePoint

/**
 * Parsar JSON-svar från avanza.se:s fond-API. Isolerad från [AvanzaClient] så ett brott i
 * källans format är lätt att lokalisera/fixa (samma princip som [HandelsbankenHtmlParser]).
 */
object AvanzaJsonParser {

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Marknadens tidszon — källans kurspunkter är stämplade på lokal midnatt i Stockholm,
     * se [parseChart]. Fast zon, inte enhetens: NAV-datumet är en egenskap hos den svenska
     * handelsdagen och ska inte flytta sig för att telefonen står på en resa.
     */
    private val MARKET_ZONE: ZoneId = ZoneId.of("Europe/Stockholm")

    @Serializable
    private data class SearchResponse(val fundSearchViews: List<FundSearchView> = emptyList())

    @Serializable
    private data class FundSearchView(val isin: String, val name: String, val orderbookId: String)

    @Serializable
    private data class ChartResponse(val dataSerie: List<ChartPoint> = emptyList())

    @Serializable
    private data class ChartPoint(val x: Long, val y: Double? = null)

    data class SearchMatch(val isin: String, val orderbookId: String, val name: String)

    /** Exakt träff på [isin] bland sökresultaten (skiftlägesokänsligt), eller null. */
    fun findByIsin(responseJson: String, isin: String): SearchMatch? = searchViews(responseJson)
        .firstOrNull { it.isin.equals(isin, ignoreCase = true) }
        ?.toMatch()

    /** Utfallet av [lookupByIsin]: träff, läsbart svar utan fonden, eller ett svar som inte gick att läsa. */
    sealed interface IsinLookup {
        data class Found(val match: SearchMatch) : IsinLookup

        data object NotFound : IsinLookup

        data object Unreadable : IsinLookup
    }

    /**
     * Som [findByIsin], men tredelat (#307): [IsinLookup.NotFound] bara när svaret är ett objekt med listan
     * `fundSearchViews` (även tom) och varje träff gick att avkoda utan [isin] bland dem. En brandväggssida,
     * ett felobjekt, en saknad lista eller en träff med bytt fältnamn är [IsinLookup.Unreadable] – för
     * [findByIsin] är alla de null, som "finns inte". [findByIsin] är oförändrad för sina anropare.
     */
    fun lookupByIsin(responseJson: String, isin: String): IsinLookup {
        val hasList = runCatching { (json.parseToJsonElement(responseJson) as? JsonObject)?.get("fundSearchViews") is JsonArray }.getOrDefault(false)
        val views = if (hasList) runCatching { json.decodeFromString<SearchResponse>(responseJson).fundSearchViews }.getOrNull() else null
        views ?: return IsinLookup.Unreadable
        return views.firstOrNull { it.isin.equals(isin, ignoreCase = true) }?.let { IsinLookup.Found(it.toMatch()) } ?: IsinLookup.NotFound
    }

    /** Bästa (första, mest relevanta) träffen bland sökresultaten — används för namnsökning. */
    fun bestMatch(responseJson: String): SearchMatch? = searchViews(responseJson).firstOrNull()?.toMatch()

    /** Det Fondsök behöver ur fondens guide (issue #327): ISIN, valuta och risknivå 1–7, null där de saknas. */
    data class Guide(val isin: String?, val currency: String?, val risk: Int?)

    /** Fondens valuta, eller null om svaret saknar/inte kunde tolkas. */
    fun parseCurrency(responseJson: String): String? = parseGuide(responseJson)?.currency

    /**
     * Fondens guide (`fund-guide/guide/{orderbookId}`): ISIN, valuta och risknivå. En risknivå utanför
     * 1–7 räknas som okänd (UI-10). Null om svaret inte är ett JSON-objekt.
     *
     * Varje fält tolkas **för sig** och tolerant (`"risk":"4"` och `4.0` ger 4): valutan bär kurskedjan
     * ([parseCurrency], TP-19), så ett oväntat format på ISIN eller risknivå får aldrig ta valutan med sig –
     * utan valuta läses en USD-fonds NAV som kronor.
     */
    fun parseGuide(responseJson: String): Guide? {
        val guide = runCatching { json.parseToJsonElement(responseJson) as? JsonObject }.getOrNull() ?: return null
        return Guide(
            isin = guide.text("isin")?.takeIf { guide.isString("isin") },
            currency = guide.text("currency")?.takeIf { guide.isString("currency") },
            risk = guide.text("risk")?.toDoubleOrNull()
                ?.takeIf { it % 1.0 == 0.0 }
                ?.toInt()
                ?.takeIf { it in 1..7 }
        )
    }

    private fun JsonObject.isString(key: String): Boolean = (this[key] as? JsonPrimitive)?.isString == true

    /** Fältets värde som trimmad text när det är ett tal eller en sträng, annars null (saknas, `null`, objekt, lista). */
    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)
        ?.takeUnless { it is JsonNull }
        ?.content
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    /**
     * Daglig kurshistorik i [currency] (kräver `raw=true` för absolut NAV i stället för
     * procentavkastning, och `resolution=DAY` så långa spann inte nedsamplas till veckopunkter
     * — se [AvanzaClient.chartUrl]). Saknade (null) punkter filtreras bort.
     *
     * **Tidsstämplarna är lokal midnatt i Stockholm**, inte UTC-midnatt, och måste tolkas i
     * [MARKET_ZONE] — annars hamnar varje kurs en kalenderdag för tidigt. Verifierat mot
     * källans eget svar: `1577919600000` är 23:00:00Z, alltså 00:00 den 2020-01-02 svensk tid.
     * En UTC-tolkning gav 2020-01-01 (nyårsdagen, ingen NAV sätts då) och lät dessutom
     * helgfiltret nedan kasta varje **måndagskurs**, eftersom den då daterades på söndagen.
     *
     * **Helgdaterade punkter förkastas** (issue #39): källan levererar ibland kurser daterade
     * på lördag/söndag — verifierat 2026-07-27, där en fonds serie hoppade över fredagen och
     * gav en söndag i stället. Någon NAV den dagen finns inte, och eftersom datumet är *nyare*
     * än senaste handelsdag gjorde en sådan rad `FundPriceRepository.isPriceStale` (TP-17)
     * falskt negativ: fonden ansågs färsk och slutade uppdateras, permanent låst på fel kurs.
     * Vilken handelsdag punkten egentligen hör till går inte att veta, så den kastas hellre
     * bort än placeras på en gissad dag.
     */
    fun parseChart(responseJson: String, currency: String): List<IsinPricePoint> = runCatching { json.decodeFromString<ChartResponse>(responseJson) }
        .getOrNull()
        ?.dataSerie
        ?.mapNotNull { point ->
            val nav = point.y ?: return@mapNotNull null
            val date = Instant.ofEpochMilli(point.x).atZone(MARKET_ZONE).toLocalDate()
            if (date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY) {
                return@mapNotNull null
            }
            IsinPricePoint(epochDay = date.toEpochDay(), nav = nav, currency = currency)
        }
        ?: emptyList()

    private fun searchViews(responseJson: String): List<FundSearchView> = runCatching { json.decodeFromString<SearchResponse>(responseJson) }
        .getOrNull()
        ?.fundSearchViews
        ?: emptyList()

    private fun FundSearchView.toMatch() = SearchMatch(isin = isin, orderbookId = orderbookId, name = name)
}
