package se.kodhast.fonder.data.network

import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import se.kodhast.fonder.domain.model.FundMetadata

/**
 * Parsar avanza.se:s svar för börshandlade fonder (ETF:er): den allmänna sökningen
 * `search/filtered-search`, detaljvyn `market-etf/{id}` och fondfakta ur `market-etf/{id}/details`
 * ([parseFundFacts]). Isolerad från [AvanzaClient] och
 * [AvanzaJsonParser] så ett brott i källans format är lätt att lokalisera (issue #304).
 *
 * Fondsökets `fund-guide/search` ger inga träffar för en ETF, så ETF:er slås upp här. En ETF har
 * en notering per marknadsplats (t.ex. Xetra i EUR och Stockholmsbörsen i SEK för samma ISIN),
 * och bara **noteringen i kronor** kan följas — kursanropet ger börskursen i noteringens valuta,
 * och valutaomräkning av börskurser ligger utanför omfånget.
 *
 * Sökträffarna saknar ISIN-fält: en sökning på ISIN ger bara träffar med exakt det ISIN:et
 * (verifierat 2026-12-02 – ett ISIN med en ändrad siffra eller ett avkortat ISIN gav noll träffar),
 * medan en sökning på namn eller kortkod kan ge flera ETF:er och andra typer (t.ex. `STOCK`).
 * ISIN:et för en sådan träff bekräftas med [parseDetails].
 */
object AvanzaEtfParser {

    private val json = Json { ignoreUnknownKeys = true }

    /** Källans typ för en börshandlad fond i söksvaret. Andra typer (FUND, STOCK …) filtreras bort. */
    internal const val ETF_TYPE = "EXCHANGE_TRADED_FUND"

    /** Noteringsvalutan som kan följas. */
    internal const val SEK = "SEK"

    /** Titeln är "<namn> (<kortkod>)" – kortkoden kan innehålla mellanslag ("XACT OMXS30"). */
    private val TITLE_WITH_SHORT_NAME = Regex("""^(.+?)\s*\(([^()]+)\)$""")

    @Serializable
    private data class SearchResponse(val hits: List<SearchHit> = emptyList())

    @Serializable
    private data class SearchHit(
        val type: String? = null,
        val title: String? = null,
        val orderBookId: String? = null,
        val price: HitPrice? = null,
        val marketPlaceName: String? = null
    )

    @Serializable
    private data class HitPrice(val currency: String? = null)

    @Serializable
    private data class DetailsResponse(
        val orderbookId: String? = null,
        val name: String? = null,
        val isin: String? = null,
        val listing: Listing? = null,
        val type: String? = null
    )

    @Serializable
    private data class Listing(
        val shortName: String? = null,
        val currency: String? = null,
        val marketPlaceName: String? = null
    )

    /** En notering av en ETF ur söksvaret. [shortName] är null när titeln saknar kortkod. */
    data class EtfListing(
        val orderbookId: String,
        val name: String,
        val shortName: String?,
        val currency: String,
        val marketPlace: String?
    )

    /** Detaljvyn för en notering (`market-etf/{id}`), med ISIN:et som söksvaret saknar. */
    data class EtfDetails(
        val orderbookId: String,
        val isin: String,
        val name: String,
        val shortName: String?,
        val currency: String?,
        val marketPlace: String?
    )

    /** Utfallet av en ETF-uppslagning på ISIN. */
    sealed interface EtfLookup {
        /** ETF:en har en notering i kronor och kan följas. */
        data class Found(val listing: EtfListing) : EtfLookup

        /** ETF:en finns, men bara noterad i andra valutor ([currencies], i källans ordning) – kan inte läggas till. */
        data class OtherCurrencyOnly(val name: String, val currencies: List<String>) : EtfLookup

        /** Ingen ETF i svaret (eller svaret gick inte att tolka). */
        data object NotFound : EtfLookup
    }

    /**
     * Alla ETF-noteringar i söksvaret, i källans ordning. Träffar av annan typ och träffar som
     * saknar id, titel eller valuta hoppas över. Trasigt svar → tom lista.
     */
    fun parseSearch(responseJson: String): List<EtfListing> = runCatching { json.decodeFromString<SearchResponse>(responseJson) }
        .getOrNull()
        ?.hits
        ?.mapNotNull { it.toListing() }
        ?: emptyList()

    /**
     * Väljer noteringen i kronor bland söksvarets ETF-träffar för en sökning på **ISIN** (alla
     * träffar avser då samma fond). Finns flera SEK-noteringar tas den första.
     */
    fun selectSekListing(responseJson: String): EtfLookup {
        val listings = parseSearch(responseJson)
        if (listings.isEmpty()) return EtfLookup.NotFound
        val sek = sekListing(listings)
        return if (sek != null) {
            EtfLookup.Found(sek)
        } else {
            EtfLookup.OtherCurrencyOnly(name = listings.first().name, currencies = listings.map { it.currency }.distinct())
        }
    }

    /** Den första noteringen i kronor bland [listings] (samma ETF på flera marknadsplatser), eller null. */
    fun sekListing(listings: List<EtfListing>): EtfListing? = listings.firstOrNull { it.currency.equals(SEK, ignoreCase = true) }

    /** Detaljvyn för en ETF-notering, eller null om svaret inte är en ETF med ISIN och id. */
    fun parseDetails(responseJson: String): EtfDetails? {
        val details = runCatching { json.decodeFromString<DetailsResponse>(responseJson) }.getOrNull() ?: return null
        if (details.type != ETF_TYPE) return null
        val orderbookId = details.orderbookId?.takeIf { it.isNotBlank() } ?: return null
        val isin = details.isin?.takeIf { it.isNotBlank() } ?: return null
        val name = details.name?.takeIf { it.isNotBlank() } ?: return null
        return EtfDetails(
            orderbookId = orderbookId,
            isin = isin,
            name = name,
            shortName = details.listing?.shortName?.takeIf { it.isNotBlank() },
            currency = details.listing?.currency?.takeIf { it.isNotBlank() },
            marketPlace = details.listing?.marketPlaceName?.takeIf { it.isNotBlank() }
        )
    }

    @Serializable
    private data class FactsResponse(
        val category: String? = null,
        val subCategory: String? = null,
        val issuer: String? = null,
        val riskScore: String? = null,
        val introDate: String? = null
    )

    /**
     * Källans risknivå som ord (`riskScore`) → siffran på samma sjugradiga skala som fondernas
     * `risk` (TP-21). Stickprov 2026-12-02 på 168 ETF-noteringar: ONE–SIX och `UNDEFINED`
     * förekom; SEVEN är med för att skalan har sju steg. Allt annat är okänd risk (null).
     */
    private val RISK_SCORES = mapOf("ONE" to 1, "TWO" to 2, "THREE" to 3, "FOUR" to 4, "FIVE" to 5, "SIX" to 6, "SEVEN" to 7)

    /** [riskScore] som siffra 1–7, eller null för `UNDEFINED`, okänt ord och null. */
    fun riskLevel(riskScore: String?): Int? = riskScore?.trim()?.uppercase()?.let(RISK_SCORES::get)

    /**
     * Fondfakta för en ETF-notering ur detaljvyn `market-etf/{id}/details` (issue #304, punkt 4) —
     * i samma form som fondernas rader ur `fund-guide/list`, så de kan ligga i samma cache. Svaret
     * saknar namn och ISIN; de kommer ur sökträffen ([listing]) och uppslagets [isin].
     *
     * - `risk` ← `riskScore` ([riskLevel]), `companyName` ← `issuer`, `startDateEpochDay` ← `introDate`.
     * - `category` ← `category` och `subCategory`, som "Aktieindex, Nasdaq-100" (bara den ena om den andra saknas).
     * - `totalFee`/`managementFee` null: källan har ingen avgift (TER) för ETF:er.
     * - `fundType` null och `tags` tomma: källan har ingen motsvarighet till fondlistans `TYPE`-tagg,
     *   och en fondtyp sätts inte på gissning — exponeringskartan räknar då ETF:en som okänd fondtyp och region.
     * - `indexFund` sant bara när `category` eller `subCategory` säger "index" (t.ex. "Aktieindex").
     *   Fältet kan inte vara okänt, och källan märker inte alla indexföljande ETF:er så (XACT Sverige
     *   har kategorin "Hållbarhet"), så en sådan räknas som inte indexfond hellre än att gissas till en.
     *
     * Null om svaret inte går att tolka eller saknar både risk, kategori och utgivare — då är det inte
     * en detaljvy för en ETF, och ingen rad ska skrivas.
     */
    fun parseFundFacts(responseJson: String, isin: String, listing: EtfListing): FundMetadata? {
        val facts = runCatching { json.decodeFromString<FactsResponse>(responseJson) }.getOrNull() ?: return null
        val category = facts.category?.trim()?.takeIf { it.isNotEmpty() }
        val subCategory = facts.subCategory?.trim()?.takeIf { it.isNotEmpty() }
        val issuer = facts.issuer?.trim()?.takeIf { it.isNotEmpty() }
        if (facts.riskScore == null && category == null && issuer == null) return null
        return FundMetadata(
            isin = isin,
            name = listing.name,
            orderbookId = listing.orderbookId,
            totalFee = null,
            managementFee = null,
            category = listOfNotNull(category, subCategory).joinToString(", ").ifEmpty { null },
            fundType = null,
            companyName = issuer,
            risk = riskLevel(facts.riskScore),
            indexFund = listOfNotNull(category, subCategory).any { it.contains(INDEX_WORD, ignoreCase = true) },
            startDateEpochDay = facts.introDate?.let { runCatching { LocalDate.parse(it).toEpochDay() }.getOrNull() },
            minimumBuy = null,
            tags = emptyList()
        )
    }

    private const val INDEX_WORD = "index"

    private fun SearchHit.toListing(): EtfListing? {
        if (type != ETF_TYPE) return null
        val id = orderBookId?.takeIf { it.isNotBlank() } ?: return null
        val fullTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val currency = price?.currency?.takeIf { it.isNotBlank() } ?: return null
        val titleParts = TITLE_WITH_SHORT_NAME.matchEntire(fullTitle)
        return EtfListing(
            orderbookId = id,
            name = titleParts?.groupValues?.get(1) ?: fullTitle,
            shortName = titleParts?.groupValues?.get(2)?.trim(),
            currency = currency,
            marketPlace = marketPlaceName?.takeIf { it.isNotBlank() }
        )
    }
}
