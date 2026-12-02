package se.kodhast.fonder.data.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject

/**
 * Parsar avanza.se:s allmänna sök `search/filtered-search` (issue #304, #327): vanliga fonder (`FUND`) och
 * börshandlade fonder (`EXCHANGE_TRADED_FUND`). Andra typer (aktier, index, FAQ …) hoppas över. Isolerad
 * från [AvanzaClient] så ett brott i källans format är lätt att lokalisera; ETF-delen används även av
 * [AvanzaEtfParser] för uppslag på ISIN.
 *
 * Söksvaret saknar ISIN och risknivå för båda typerna (verifierat live 2026-12-02). En fond har källans
 * taggar (`fundTags`: fondtyp, index, region); en ETF har en notering per marknadsplats, med kortkoden i
 * titeln ("<namn> (<kortkod>)").
 */
object AvanzaSearchParser {

    private val json = Json { ignoreUnknownKeys = true }

    /** Källans typ för en vanlig fond i söksvaret. */
    internal const val FUND_TYPE = "FUND"

    /** Källans typ för en börshandlad fond i söksvaret. */
    internal const val ETF_TYPE = "EXCHANGE_TRADED_FUND"

    /** Titeln är "<namn> (<kortkod>)" – kortkoden kan innehålla mellanslag ("XACT OMXS30"). Bara för ETF:er. */
    private val TITLE_WITH_SHORT_NAME = Regex("""^(.+?)\s*\(([^()]+)\)$""")

    private const val TAG_TYPE = "TYPE"
    private const val TAG_INDEX = "INDEX"
    private const val TAG_REGION = "COMMON_REGION"

    @Serializable
    private data class SearchHit(
        val type: String? = null,
        val title: String? = null,
        val orderBookId: String? = null,
        val price: HitPrice? = null,
        val marketPlaceName: String? = null,
        val fundTags: List<FundTag> = emptyList()
    )

    @Serializable
    private data class HitPrice(val currency: String? = null)

    @Serializable
    private data class FundTag(val title: String? = null, val tagCategory: String? = null)

    /** En träff i söksvaret som Fondsök kan visa. */
    sealed interface Listing {
        val orderbookId: String
        val name: String
    }

    /**
     * En vanlig fond ur söksvaret. [currency] är den valuta källan visar priset i (i praktiken kronor även
     * för en fond i annan valuta), "SEK" när den saknas – kursen hämtas ändå i kronor (TP-14). Den blir inte
     * fondens valuta i appen; den läses ur guiden (`InstrumentSearchRepository.details`).
     */
    data class FundListing(
        override val orderbookId: String,
        override val name: String,
        val currency: String,
        val fundType: String?,
        val indexFund: Boolean,
        val region: String?
    ) : Listing

    /** En notering av en ETF ur söksvaret. */
    data class EtfHit(val listing: AvanzaEtfParser.EtfListing) : Listing {
        override val orderbookId: String get() = listing.orderbookId
        override val name: String get() = listing.name
    }

    /**
     * Fonderna och ETF-noteringarna i söksvaret, i källans ordning. Träffar av annan typ och träffar som
     * saknar id eller titel – och ETF:er utan valuta – hoppas över, utan att fälla de andra. **Null** när
     * svaret inte går att tolka alls (inte ett söksvar), skilt från ett söksvar utan träffar.
     *
     * Varje träff avkodas för sig: en träff med ett fält i oväntad form (t.ex. `price` som text) hoppas
     * över i stället för att fälla hela svaret.
     */
    fun parse(responseJson: String): List<Listing>? {
        val hits = runCatching { json.parseToJsonElement(responseJson).jsonObject["hits"] as? JsonArray }.getOrNull() ?: return null
        return hits.mapNotNull { element -> decodeHit(element)?.toListing() }
    }

    private fun decodeHit(element: JsonElement): SearchHit? = runCatching { json.decodeFromJsonElement(SearchHit.serializer(), element) }.getOrNull()

    private fun SearchHit.toListing(): Listing? {
        val id = orderBookId?.takeIf { it.isNotBlank() } ?: return null
        val fullTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when (type) {
            FUND_TYPE -> FundListing(
                orderbookId = id,
                name = fullTitle,
                currency = price?.currency?.takeIf { it.isNotBlank() } ?: SEK,
                fundType = tag(TAG_TYPE),
                indexFund = tag(TAG_INDEX) != null,
                region = tag(TAG_REGION)
            )

            ETF_TYPE -> {
                val currency = price?.currency?.takeIf { it.isNotBlank() } ?: return null
                val titleParts = TITLE_WITH_SHORT_NAME.matchEntire(fullTitle)
                EtfHit(
                    AvanzaEtfParser.EtfListing(
                        orderbookId = id,
                        name = titleParts?.groupValues?.get(1) ?: fullTitle,
                        shortName = titleParts?.groupValues?.get(2)?.trim(),
                        currency = currency,
                        marketPlace = marketPlaceName?.takeIf { it.isNotBlank() }
                    )
                )
            }

            else -> null
        }
    }

    private fun SearchHit.tag(category: String): String? = fundTags.firstOrNull { it.tagCategory == category }?.title?.trim()?.takeIf { it.isNotEmpty() }

    private const val SEK = "SEK"
}
