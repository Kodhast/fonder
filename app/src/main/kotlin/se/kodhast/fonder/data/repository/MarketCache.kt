package se.kodhast.fonder.data.repository

import androidx.room.withTransaction
import javax.inject.Inject
import se.kodhast.fonder.data.room.AppDatabase
import se.kodhast.fonder.data.room.daos.FundExposureDao
import se.kodhast.fonder.data.room.daos.FundPriceDao

/**
 * Kurserna och fondernas innehavsdata på enheten (Room) – cache som hämtas om, till skillnad från användardatan i
 * Firestore (ADR-002). Töms med användardatan ([TransactionRepository.clearAll], SET-1): den hämtades för fonderna som
 * just tömts (issue #307).
 */
interface MarketCache {
    suspend fun clear()
}

class RoomMarketCache @Inject constructor(
    private val database: AppDatabase,
    private val fundPriceDao: FundPriceDao,
    private val fundExposureDao: FundExposureDao
) : MarketCache {
    override suspend fun clear() {
        database.withTransaction {
            fundPriceDao.deleteAll()
            fundExposureDao.deleteAll()
        }
    }
}
