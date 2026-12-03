package se.kodhast.fonder.data.repository

import se.kodhast.fonder.data.room.daos.FundMetadataDao
import se.kodhast.fonder.data.room.daos.FundNameRisk
import se.kodhast.fonder.data.room.entities.FundMetadataEntity

/** In-memory-[FundMetadataDao] för metadatalagret och bankbytet ([TradingPlatformSwitch], SET-13). */
class FakeFundMetadataDao : FundMetadataDao {
    val stored = mutableMapOf<String, FundMetadataEntity>()

    /** Antal [clearComparisons]-anrop — driver att ett byte av bank gör jämförelserna inaktuella (SET-13). */
    var clearComparisonsCount = 0

    /** Kastas av [clearComparisons] när satt — en härledd cache som inte går att tömma. */
    var clearComparisonsFailure: Exception? = null

    override suspend fun getAll(): List<FundMetadataEntity> = stored.values.toList()
    override suspend fun getByIsin(isin: String): FundMetadataEntity? = stored[isin]
    override suspend fun getByIsins(isins: List<String>): List<FundMetadataEntity> = isins.mapNotNull { stored[it] }
    override suspend fun getKnownRisks(): List<FundNameRisk> = stored.values.mapNotNull { row -> row.risk?.let { FundNameRisk(row.name, it) } }
    override suspend fun upsert(row: FundMetadataEntity) {
        stored[row.isin] = row
    }
    override suspend fun upsertAll(rows: List<FundMetadataEntity>) {
        rows.forEach { stored[it.isin] = it }
    }
    override suspend fun deleteAll() {
        stored.clear()
    }
    override suspend fun clearComparisons() {
        clearComparisonsCount++
        clearComparisonsFailure?.let { throw it }
        stored.replaceAll { _, row ->
            row.copy(cheapestAlternativeIsin = null, cheapestAlternativeFee = null, shownAlternativeIsinsJson = "[]", comparisonResolvedAtEpochDay = null)
        }
    }
}
