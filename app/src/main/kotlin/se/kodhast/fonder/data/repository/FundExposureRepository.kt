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
 * ISIN:et saknas = aldrig hämtat (eller hämtningen har inte lyckats än), tom lista = hämtat men källan
 * har ingen uppgift för fonden, poster = uppgiften (med `portfolioDate` per post).
 */
interface FundExposureRepository {

    /** Alla hämtade fonders poster, per ISIN – följer cachen. */
    fun observeExposures(): Flow<Map<String, List<FundExposure>>>

    /** Som [observeExposures], en gång och bara för [isins]. */
    suspend fun exposuresFor(isins: Collection<String>): Map<String, List<FundExposure>>

    /**
     * Hämtar om innehavsdatan för de av [funds] (med ISIN) som aldrig hämtats eller vars hämtning är
     * äldre än [FundMetadataFreshness.EXPOSURE_TTL_DAYS] – högst [limit] fonder, aldrig hämtade först,
     * sedan äldst; vid lika gäller ordningen i [funds]. En färsk fond kostar inget anrop.
     *
     * Ett fel från källan (nätet, ett oväntat svar) **behåller cachen** och stämplar ingen hämtdag, så
     * fonden prövas igen nästa körning. En fond som källan inte känner, eller som inte redovisar några
     * innehav, sparas som "hämtad, ingen uppgift" och frågas först efter TTL:en.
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
        val fetchedAt = dao.getFetches(candidates.mapNotNull { it.isin }).associate { it.fundIsin to it.fetchedAtEpochDay }
        val targets = candidates
            .filter { fund ->
                val last = fetchedAt[fund.isin]
                last == null || FundMetadataFreshness.isStale(last, today, FundMetadataFreshness.EXPOSURE_TTL_DAYS)
            }
            .sortedBy { fetchedAt[it.isin] ?: Long.MIN_VALUE }
            .take(limit)
        targets.forEach { refresh(it, today) }
        return targets.size
    }

    private suspend fun refresh(fund: Fund, today: LocalDate) {
        val isin = fund.isin ?: return
        // Bara att något gick fel loggas – aldrig fonden, id:t eller svaret: listan över hämtade fonder
        // är innehavet (skill data-privacy-security).
        val result = suspendRunCatching { fetch(fund, isin) }
        val exposures = result.getOrNull()
        if (exposures == null) {
            Log.w(TAG, if (result.isFailure) "Kunde inte hämta innehavsdata – behåller cachen" else "Oväntat svar med innehavsdata – behåller cachen")
            return
        }
        dao.replaceForFund(isin, exposures.map(FundExposureEntity::fromDomain), today.toEpochDay())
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
                val id = cachedId ?: run {
                    val response = source.search(isin)
                    // Ett söksvar som inte går att läsa (brandväggssida, nytt format) är ett fel, inte "fonden finns inte".
                    if (!AvanzaJsonParser.isSearchResponse(response)) return null
                    AvanzaJsonParser.findByIsin(response, isin)?.orderbookId
                } ?: return emptyList()
                AvanzaExposureParser.parseFundGuide(source.fetchGuide(id), isin)
            }

            InstrumentType.ETF -> {
                // Inte findSekEtfListing: den sväljer fel, och ett nätverksfel får inte sparas som "ingen uppgift".
                val id = cachedId ?: run {
                    val response = source.searchInstruments(isin)
                    if (AvanzaSearchParser.parse(response) == null) return null
                    // Innehaven är fondens, inte noteringens: utan notering i kronor duger den första (en ETF som
                    // bara handlas i euro kan ha följts sedan förut eller läggas till senare).
                    val listings = AvanzaEtfParser.parseSearch(response)
                    (AvanzaEtfParser.sekListing(listings) ?: listings.firstOrNull())?.orderbookId
                } ?: return emptyList()
                AvanzaExposureParser.parseEtfDetails(source.fetchEtfDetails(id), isin)
            }
        }
    }

    private fun List<FundExposureFetchWithRows>.toDomain(): Map<String, List<FundExposure>> = associate { fetched ->
        fetched.fetch.fundIsin to fetched.rows.mapNotNull { it.toDomain() }.sortedWith(EXPOSURE_ORDER)
    }

    private companion object {
        const val TAG = "FundExposureRepository"

        /** Sort, sedan störst vikt först, sedan nyckel – en stabil ordning oavsett radernas ordning i tabellen. */
        val EXPOSURE_ORDER = compareBy<FundExposure>({ it.kind.ordinal }, { -it.weight }, { it.key })
    }
}
