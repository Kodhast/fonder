package se.kodhast.fonder.data.repository

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.network.AvanzaEtfParser
import se.kodhast.fonder.data.network.AvanzaSource
import se.kodhast.fonder.domain.model.EtfSearchHit

/**
 * Börshandlade fonder (ETF:er) för Fondsök (issue #304, POR-11, TP-22): fondlista-katalogen och
 * Avanzas fondsök har inga ETF:er, så de slås upp i Avanzas allmänna sök.
 */
interface EtfSearchRepository {

    /**
     * ETF:er som matchar [query] (ISIN, kortkod eller namn), högst [MAX_HITS], i källans ordning.
     * En träff per ETF: noteringen i kronor (med ISIN, [EtfSearchHit.tradable]) när en sådan finns,
     * annars den första noteringen i annan valuta. Ett nätverks- eller tolkningsfel ger en tom lista –
     * ETF-träffarna är ett tillägg till katalogen, och ett fel där ska inte se ut som ett fel i den.
     */
    suspend fun search(query: String): List<EtfSearchHit>

    /** ETF-noteringens risknivå 1–7 ur källans detaljvy, null om den saknas eller inte gick att hämta. */
    suspend fun riskLevel(hit: EtfSearchHit): Int?

    companion object {
        /** Flest ETF:er en sökning visar – varje notering i kronor kostar ett anrop för sitt ISIN. */
        const val MAX_HITS = 5
    }
}

@Singleton
class AvanzaEtfSearchRepository @Inject constructor(
    private val source: AvanzaSource
) : EtfSearchRepository {

    override suspend fun search(query: String): List<EtfSearchHit> {
        val response = suspendRunCatching { source.searchInstruments(query) }
            .onFailure { Log.w(TAG, "Kunde inte hämta ETF-sökningen för \"$query\"", it) }
            .getOrNull() ?: return emptyList()
        // Samma ETF har en notering per marknadsplats, med samma namn: en träff per namn. Varje träff
        // har sin egen felhantering – en detaljvy som inte går att hämta fäller bara den träffen.
        return AvanzaEtfParser.parseSearch(response)
            .groupBy { it.name.lowercase() }
            .values
            .take(EtfSearchRepository.MAX_HITS)
            .mapNotNull { listings ->
                suspendRunCatching { toHit(listings) }
                    .onFailure { Log.w(TAG, "Kunde inte hämta ETF-träffen ${listings.first().orderbookId}", it) }
                    .getOrNull()
            }
    }

    override suspend fun riskLevel(hit: EtfSearchHit): Int? {
        val isin = hit.isin ?: return null
        val listing = AvanzaEtfParser.EtfListing(hit.orderbookId, hit.name, hit.shortName, hit.currency, hit.marketPlace)
        return suspendRunCatching { AvanzaEtfParser.parseFundFacts(source.fetchEtfDetails(hit.orderbookId), isin, listing)?.risk }
            .onFailure { Log.w(TAG, "Kunde inte hämta risknivån för ${hit.orderbookId}", it) }
            .getOrNull()
    }

    /**
     * Noteringen i kronor med sitt ISIN ur detaljvyn (söksvaret saknar ISIN), annars den första
     * noteringen utan ISIN. En notering i kronor vars detaljvy inte går att tolka hoppas över: utan
     * ISIN kan den varken läggas till eller förklaras. Kastar om detaljvyn inte går att hämta.
     */
    private suspend fun toHit(listings: List<AvanzaEtfParser.EtfListing>): EtfSearchHit? {
        val sek = AvanzaEtfParser.sekListing(listings)
        if (sek == null) {
            val first = listings.first()
            return EtfSearchHit(first.orderbookId, first.name, isin = null, first.shortName, first.currency, first.marketPlace)
        }
        val details = AvanzaEtfParser.parseDetails(source.fetchEtf(sek.orderbookId)) ?: return null
        return EtfSearchHit(sek.orderbookId, sek.name, details.isin, sek.shortName ?: details.shortName, sek.currency, sek.marketPlace ?: details.marketPlace)
    }

    private companion object {
        const val TAG = "EtfSearchRepository"
    }
}
