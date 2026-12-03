package se.kodhast.fonder.data.repository

import android.util.Log
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.network.AvanzaEtfParser
import se.kodhast.fonder.data.network.AvanzaExposureParser
import se.kodhast.fonder.data.network.AvanzaJsonParser
import se.kodhast.fonder.data.network.AvanzaSearchParser
import se.kodhast.fonder.data.network.AvanzaSource
import se.kodhast.fonder.data.room.daos.FundExposureDao
import se.kodhast.fonder.data.room.daos.FundMetadataDao
import se.kodhast.fonder.data.room.entities.FundExposureEntity
import se.kodhast.fonder.data.room.entities.FundExposureFetchEntity
import se.kodhast.fonder.data.room.entities.FundExposureFetchWithRows
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundExposure
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.usecase.FundMetadataFreshness

/**
 * Fondernas största innehav, länder och branscher (issue #307) – cachade ur Avanzas öppna fondsida
 * (`fund-guide/guide`) och ETF-sida (`market-etf/{id}/details`), se [AvanzaExposureParser].
 *
 * Läsningen går **bara** mot cachen; nätet nås bara från [refreshIfStale], som bakgrundsworkern anropar
 * med låg takt – aldrig per skärmvisning. Resultatet är en karta ISIN → poster med tre lägen:
 * - ISIN:et saknas = **väntar**: aldrig provat, eller bara misslyckade försök färre än
 *   [FundMetadataFreshness.EXPOSURE_MAX_FAILED_ATTEMPTS];
 * - tom lista = **uppgift saknas**: hämtat men källan har ingen uppgift för fonden, eller så många
 *   misslyckade försök i rad utan att något någonsin hämtats att det inte blir bättre av att vänta;
 * - poster = uppgiften ur senaste lyckade hämtning (med `portfolioDate` per post), även om senare försök
 *   misslyckats.
 */
interface FundExposureRepository {

    /** Alla hämtade fonders poster, per ISIN – följer cachen. */
    fun observeExposures(): Flow<Map<String, List<FundExposure>>>

    /** Som [observeExposures], en gång och bara för [isins]. */
    suspend fun exposuresFor(isins: Collection<String>): Map<String, List<FundExposure>>

    /**
     * Hämtar innehavsdatan för de av [funds] (med ISIN) som är **förfallna**, högst [limit] fonder:
     * 1. aldrig provade, först;
     * 2. lyckat hämtade för mer än [FundMetadataFreshness.EXPOSURE_TTL_DAYS] dygn sedan, äldst först;
     * 3. misslyckade, sist (äldst försök först): med färre än
     *    [FundMetadataFreshness.EXPOSURE_MAX_FAILED_ATTEMPTS] försök i rad provas fonden igen tidigast dagen
     *    efter senaste försöket, därefter först när TTL:en gått räknat från senaste försöket.
     * Vid lika gäller ordningen i [funds]. En färsk fond kostar inget anrop.
     *
     * Ett fel från källan (nätet, ett oläsbart svar) **behåller cachade poster**, räknar upp försöken och
     * sätter försöksdagen; en lyckad hämtning nollställer. En fond som källan inte känner, eller som inte
     * redovisar några innehav, sparas som "hämtad, ingen uppgift" och frågas först efter TTL:en. Ett fel när
     * en fond sparas loggas och hoppar inte över resten.
     *
     * @return antalet fonder som prövades mot källan (≤ [limit]).
     */
    suspend fun refreshIfStale(funds: List<Fund>, limit: Int = Int.MAX_VALUE, today: LocalDate = LocalDate.now()): Int
}

@Singleton
class AvanzaFundExposureRepository @Inject constructor(
    private val source: AvanzaSource,
    private val dao: FundExposureDao,
    private val metadataDao: FundMetadataDao
) : FundExposureRepository {

    override fun observeExposures(): Flow<Map<String, List<FundExposure>>> = dao.observeAll().map { it.toDomain() }

    override suspend fun exposuresFor(isins: Collection<String>): Map<String, List<FundExposure>> {
        val distinct = isins.distinct()
        return if (distinct.isEmpty()) emptyMap() else dao.getByIsins(distinct).toDomain()
    }

    override suspend fun refreshIfStale(funds: List<Fund>, limit: Int, today: LocalDate): Int {
        val candidates = funds.filter { it.isin != null }.distinctBy { it.isin }
        if (candidates.isEmpty() || limit <= 0) return 0
        val states = dao.getFetches(candidates.mapNotNull { it.isin }).associateBy { it.fundIsin }
        val targets = candidates
            .filter { isDue(states[it.isin], today) }
            .sortedWith(compareBy({ dueGroup(states[it.isin]) }, { dueOrder(states[it.isin]) }))
            .take(limit)
        targets.forEach { refresh(it, today) }
        return targets.size
    }

    /** Är fonden med hämtläget [state] (null = aldrig provad) förfallen [today]? Se [refreshIfStale]. */
    private fun isDue(state: FundExposureFetchEntity?, today: LocalDate): Boolean {
        val ttl = FundMetadataFreshness.EXPOSURE_TTL_DAYS
        return when {
            state == null -> true

            state.failedAttempts == 0 -> state.fetchedAtEpochDay?.let { FundMetadataFreshness.isStale(it, today, ttl) } ?: true

            else -> {
                val lastAttempt = state.lastAttemptEpochDay ?: return true
                if (state.failedAttempts < FundMetadataFreshness.EXPOSURE_MAX_FAILED_ATTEMPTS) {
                    lastAttempt < today.toEpochDay()
                } else {
                    FundMetadataFreshness.isStale(lastAttempt, today, ttl)
                }
            }
        }
    }

    /** 0 = aldrig provad, 1 = förfallen efter lyckad hämtning, 2 = misslyckad – se [refreshIfStale]. */
    private fun dueGroup(state: FundExposureFetchEntity?): Int = when {
        state == null -> 0
        state.failedAttempts == 0 -> 1
        else -> 2
    }

    /** Äldst först inom gruppen: hämtdagen för lyckade, försöksdagen för misslyckade. */
    private fun dueOrder(state: FundExposureFetchEntity?): Long = when {
        state == null -> Long.MIN_VALUE
        state.failedAttempts == 0 -> state.fetchedAtEpochDay ?: Long.MIN_VALUE
        else -> state.lastAttemptEpochDay ?: Long.MIN_VALUE
    }

    private suspend fun refresh(fund: Fund, today: LocalDate) {
        val isin = fund.isin ?: return
        // Bara att något gick fel loggas – aldrig fonden, id:t eller svaret: listan över hämtade fonder
        // är innehavet (skill data-privacy-security).
        val result = suspendRunCatching { fetch(fund, isin) }
        val exposures = result.getOrNull()
        if (exposures == null) {
            Log.w(TAG, if (result.isFailure) "Kunde inte hämta innehavsdata – behåller cachen" else "Oväntat svar med innehavsdata – behåller cachen")
        }
        // Ett fel när fonden sparas får inte hoppa över resten av körningens fonder.
        suspendRunCatching {
            if (exposures == null) {
                dao.recordFailedAttempt(isin, today.toEpochDay())
            } else {
                dao.replaceForFund(isin, exposures.map(FundExposureEntity::fromDomain), today.toEpochDay())
            }
        }.onFailure { Log.w(TAG, "Kunde inte spara innehavsdata") }
    }

    /**
     * Fondens poster ur källan; tom lista när källan inte känner fonden (ett läsbart söksvar utan den); null
     * när något svar – söket, guiden eller detaljvyn – inte gick att tolka. Ett nätverksfel kastas. Avanzas `orderbookId` tas ur fondmetadatans cache när den finns
     * (`fund_metadata`, skriven av fondlistan respektive ETF-uppslaget) och slås annars upp på ISIN –
     * samma uppslag som kurserna gör ([se.kodhast.fonder.data.network.AvanzaPriceSource]).
     */
    private suspend fun fetch(fund: Fund, isin: String): List<FundExposure>? {
        val cachedId = metadataDao.getByIsin(isin)?.orderbookId?.takeIf { it.isNotBlank() }
        return when (fund.instrumentType) {
            InstrumentType.FUND -> {
                val id = cachedId ?: when (val lookup = AvanzaJsonParser.lookupByIsin(source.search(isin), isin)) {
                    is AvanzaJsonParser.IsinLookup.Found -> lookup.match.orderbookId

                    // Söksvaret gick att läsa och fonden finns inte hos källan: "hämtad, ingen uppgift".
                    AvanzaJsonParser.IsinLookup.NotFound -> return emptyList()

                    // Brandväggssida, felobjekt eller nytt format: ett fel, inte "fonden finns inte".
                    AvanzaJsonParser.IsinLookup.Unreadable -> return null
                }
                AvanzaExposureParser.parseFundGuide(source.fetchGuide(id), isin)
            }

            InstrumentType.ETF -> {
                // Inte findSekEtfListing: den sväljer fel, och ett nätverksfel får inte sparas som "ingen uppgift".
                val id = cachedId ?: run {
                    val response = source.searchInstruments(isin)
                    if (AvanzaSearchParser.parse(response) == null) return null
                    // Innehaven är fondens, inte noteringens: utan notering i kronor duger den första (en ETF som
                    // bara handlas i euro kan ha följts sedan förut eller läggas till senare). Sökningen görs på
                    // fondens ISIN, och källan ger då bara träffar med exakt det ISIN:et (verifierat 2026-12-02,
                    // se AvanzaEtfParser) – varje notering i svaret är samma instrument. Träffarna har inget
                    // ISIN-fält att kontrollera mot; det är källans beteende som garanterar det.
                    val listings = AvanzaEtfParser.parseSearch(response)
                    (AvanzaEtfParser.sekListing(listings) ?: listings.firstOrNull())?.orderbookId
                } ?: return emptyList()
                AvanzaExposureParser.parseEtfDetails(source.fetchEtfDetails(id), isin)
            }
        }
    }

    /**
     * Kartan enligt [FundExposureRepository]: en fond som aldrig hämtats och har färre än
     * [FundMetadataFreshness.EXPOSURE_MAX_FAILED_ATTEMPTS] misslyckade försök saknas (väntar); en som gett
     * upp får en tom lista (uppgift saknas).
     */
    private fun List<FundExposureFetchWithRows>.toDomain(): Map<String, List<FundExposure>> = filter { fetched ->
        fetched.fetch.fetchedAtEpochDay != null || fetched.fetch.failedAttempts >= FundMetadataFreshness.EXPOSURE_MAX_FAILED_ATTEMPTS
    }.associate { fetched ->
        fetched.fetch.fundIsin to fetched.rows.mapNotNull { it.toDomain() }.sortedWith(EXPOSURE_ORDER)
    }

    private companion object {
        const val TAG = "FundExposureRepository"

        /** Sort, sedan störst vikt först, sedan nyckel – en stabil ordning oavsett radernas ordning i tabellen. */
        val EXPOSURE_ORDER = compareBy<FundExposure>({ it.kind.ordinal }, { -it.weight }, { it.key })
    }
}
