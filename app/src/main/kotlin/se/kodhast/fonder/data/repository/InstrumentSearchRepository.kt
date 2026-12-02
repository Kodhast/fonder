package se.kodhast.fonder.data.repository

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.network.AvanzaEtfParser
import se.kodhast.fonder.data.network.AvanzaFundListParser
import se.kodhast.fonder.data.network.AvanzaFundListRequestBuilder
import se.kodhast.fonder.data.network.AvanzaJsonParser
import se.kodhast.fonder.data.network.AvanzaSearchParser
import se.kodhast.fonder.data.network.AvanzaSource
import se.kodhast.fonder.domain.model.AvanzaSearchHit
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundScreenQuery
import se.kodhast.fonder.domain.model.InstrumentType

/**
 * Fonder och börshandlade fonder hos Avanza för Fondsök (issue #304, #327; NAV-3, POR-11, TP-22): Avanzas
 * allmänna sök hittar både vanliga fonder och ETF:er, också de som inte finns i fondlista-katalogen.
 */
interface InstrumentSearchRepository {

    /**
     * Fonder och ETF:er som matchar [query] (ISIN, kortkod eller namn), högst [MAX_HITS] (varav högst
     * [MAX_ETF_HITS] ETF:er), i källans ordning.
     *
     * - En fond får ISIN och risknivå ur fondlistan när den finns där (ett anrop för hela sökningen);
     *   det fondlistan inte hade slås upp med [details], och fondens valuta likaså när fonden läggs till
     *   eller väljs. Fram till dess är valutan "SEK".
     * - En träff per ETF: noteringen i kronor (med ISIN, [AvanzaSearchHit.tradable]) när en sådan finns,
     *   annars den första noteringen i annan valuta. En ETF vars detaljvy inte går att hämta hoppas över
     *   utan att fälla de andra.
     *
     * Ett misslyckat [Result] med en [DataError] när själva sökningen inte gick att göra
     * ([DataError.Network]) eller svaret inte gick att tolka ([DataError.SourceUnreadable]) – skilt från en
     * sökning utan träffar.
     */
    suspend fun search(query: String): Result<List<AvanzaSearchHit>>

    /**
     * [hit] med det som återstod ([AvanzaSearchHit.needsDetails]): för en fond valutan ur guiden ("SEK" när
     * guiden saknar den, som `FundPriceRepository.findFundByIsin`) och ISIN och risknivå om de saknades,
     * för en ETF i kronor risknivån ur detaljvyn. Alltid med [AvanzaSearchHit.detailsLoaded] satt; ett fel
     * lämnar det okända som null (risken blir "Risk okänd", UI-10) och kastas aldrig.
     */
    suspend fun details(hit: AvanzaSearchHit): AvanzaSearchHit

    companion object {
        /** Flest träffar en sökning visar. */
        const val MAX_HITS = 8

        /** Flest ETF:er en sökning visar – varje notering i kronor kostar ett anrop för sitt ISIN. */
        const val MAX_ETF_HITS = 5
    }
}

@Singleton
class AvanzaInstrumentSearchRepository @Inject constructor(
    private val source: AvanzaSource
) : InstrumentSearchRepository {

    override suspend fun search(query: String): Result<List<AvanzaSearchHit>> {
        val response = suspendRunCatching { source.searchInstruments(query) }
            .onFailure { Log.w(TAG, "Kunde inte söka hos Avanza", it) }
            .getOrElse { return Result.failure(it) }
        // Svaret kom men gick inte att tolka: inget nätverksfel (TP-22).
        val listings = AvanzaSearchParser.parse(response) ?: return Result.failure(DataError.SourceUnreadable)
        val entries = entries(listings)
        val fundFacts = fundFacts(query, entries)
        // Varje träff har sin egen felhantering – en detaljvy som inte går att hämta fäller bara den träffen.
        return Result.success(
            entries.mapNotNull { entry ->
                when (entry) {
                    is Entry.Fund -> entry.listing.toHit(fundFacts[entry.listing.orderbookId])

                    is Entry.Etf -> suspendRunCatching { toEtfHit(entry.listings) }
                        .onFailure { Log.w(TAG, "Kunde inte hämta ETF-träffen ${entry.listings.first().orderbookId}", it) }
                        .getOrNull()
                }
            }
        )
    }

    override suspend fun details(hit: AvanzaSearchHit): AvanzaSearchHit = when (hit.instrumentType) {
        InstrumentType.FUND -> {
            val guide = suspendRunCatching { AvanzaJsonParser.parseGuide(source.fetchGuide(hit.orderbookId)) }
                .onFailure { Log.w(TAG, "Kunde inte hämta guiden för ${hit.orderbookId}", it) }
                .getOrNull()
            hit.copy(
                isin = hit.isin ?: guide?.isin,
                // Fondens egen valuta, samma regel som findFundByIsin (AvanzaPriceSource.findFund).
                currency = guide?.currency ?: SEK,
                riskLevel = hit.riskLevel ?: guide?.risk,
                detailsLoaded = true
            )
        }

        InstrumentType.ETF -> hit.copy(riskLevel = hit.riskLevel ?: etfRiskLevel(hit), detailsLoaded = true)
    }

    private suspend fun etfRiskLevel(hit: AvanzaSearchHit): Int? {
        val isin = hit.isin ?: return null
        if (!hit.tradable) return null
        val listing = AvanzaEtfParser.EtfListing(hit.orderbookId, hit.name, hit.shortName, hit.currency, hit.marketPlace)
        return suspendRunCatching { AvanzaEtfParser.parseFundFacts(source.fetchEtfDetails(hit.orderbookId), isin, listing)?.risk }
            .onFailure { Log.w(TAG, "Kunde inte hämta risknivån för ${hit.orderbookId}", it) }
            .getOrNull()
    }

    /** En rad i resultatet: en fond, eller alla noteringar av en ETF. */
    private sealed interface Entry {
        data class Fund(val listing: AvanzaSearchParser.FundListing) : Entry
        data class Etf(val listings: List<AvanzaEtfParser.EtfListing>) : Entry
    }

    /**
     * Träffarna i källans ordning: varje fond för sig, och en ETF:s noteringar (samma namn, en per
     * marknadsplats) samlade där den första står. Högst [InstrumentSearchRepository.MAX_HITS] rader, varav
     * högst [InstrumentSearchRepository.MAX_ETF_HITS] ETF:er.
     */
    private fun entries(listings: List<AvanzaSearchParser.Listing>): List<Entry> {
        val etfListings = listings.filterIsInstance<AvanzaSearchParser.EtfHit>().map { it.listing }.groupBy { it.name.lowercase() }
        val seenEtfs = mutableSetOf<String>()
        val entries = mutableListOf<Entry>()
        for (listing in listings) {
            if (entries.size == InstrumentSearchRepository.MAX_HITS) break
            when (listing) {
                is AvanzaSearchParser.FundListing -> entries += Entry.Fund(listing)

                is AvanzaSearchParser.EtfHit -> {
                    val key = listing.name.lowercase()
                    if (key in seenEtfs || seenEtfs.size == InstrumentSearchRepository.MAX_ETF_HITS) continue
                    seenEtfs += key
                    entries += Entry.Etf(etfListings.getValue(key))
                }
            }
        }
        return entries
    }

    /**
     * ISIN och risknivå per `orderbookId` för fonderna i [entries], ur fondlistan med sökordet som namnfilter
     * – **ett** anrop för hela sökningen i stället för en guide per fond. Fondlistan söker på delsträng i
     * namnet och Avanzas sök är friare, så en fond kan saknas här; den slås upp med [details]. Ett fel ger
     * en tom karta, aldrig ett fel i sökningen.
     */
    private suspend fun fundFacts(query: String, entries: List<Entry>): Map<String, FundMetadata> {
        if (entries.none { it is Entry.Fund }) return emptyMap()
        return suspendRunCatching {
            AvanzaFundListParser.parse(source.fetchFundList(AvanzaFundListRequestBuilder.buildPayload(FundScreenQuery(nameContains = query))))
        }
            .onFailure { Log.w(TAG, "Kunde inte hämta fondlistan för sökningen", it) }
            .getOrNull()
            ?.funds
            ?.associateBy { it.orderbookId }
            .orEmpty()
    }

    /**
     * Söksvarets prisvaluta används inte: den är i praktiken kronor även för en fond i annan valuta, medan
     * `Fund.currency` för en ISIN-matchad fond är fondens egen valuta ur guiden ([details]).
     */
    private fun AvanzaSearchParser.FundListing.toHit(facts: FundMetadata?): AvanzaSearchHit = AvanzaSearchHit(
        orderbookId = orderbookId,
        name = name,
        instrumentType = InstrumentType.FUND,
        isin = facts?.isin,
        currency = SEK,
        riskLevel = facts?.risk,
        fundType = fundType,
        indexFund = indexFund,
        region = region
    )

    /**
     * Noteringen i kronor med sitt ISIN ur detaljvyn (söksvaret saknar ISIN), annars den första
     * noteringen utan ISIN. En notering i kronor vars detaljvy inte går att tolka hoppas över: utan
     * ISIN kan den varken läggas till eller förklaras. Kastar om detaljvyn inte går att hämta.
     */
    private suspend fun toEtfHit(listings: List<AvanzaEtfParser.EtfListing>): AvanzaSearchHit? {
        val sek = AvanzaEtfParser.sekListing(listings)
        if (sek == null) {
            val first = listings.first()
            return AvanzaSearchHit(first.orderbookId, first.name, InstrumentType.ETF, isin = null, first.currency, first.shortName, first.marketPlace)
        }
        val details = AvanzaEtfParser.parseDetails(source.fetchEtf(sek.orderbookId)) ?: return null
        return AvanzaSearchHit(sek.orderbookId, sek.name, InstrumentType.ETF, details.isin, sek.currency, sek.shortName ?: details.shortName, sek.marketPlace ?: details.marketPlace)
    }

    private companion object {
        const val TAG = "InstrumentSearchRepo"
        const val SEK = "SEK"
    }
}
