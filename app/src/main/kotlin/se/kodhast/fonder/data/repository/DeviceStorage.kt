package se.kodhast.fonder.data.repository

import androidx.room.withTransaction
import javax.inject.Inject
import se.kodhast.fonder.data.room.AppDatabase
import se.kodhast.fonder.data.room.daos.FundDao
import se.kodhast.fonder.data.room.daos.FundExposureDao
import se.kodhast.fonder.data.room.daos.FundPriceDao
import se.kodhast.fonder.data.room.daos.SuggestionDismissalDao
import se.kodhast.fonder.data.room.daos.SuggestionRecordDao
import se.kodhast.fonder.data.room.daos.SwitchWatchDao
import se.kodhast.fonder.data.room.daos.TransactionDao

/**
 * Det som ligger i Room på enheten och töms med användardatan ([TransactionRepository.clearAll], SET-1): kurserna och
 * fondernas innehavsdata (cache, hämtad för fonderna som just tömts, issue #307) och användartabellerna från före
 * ADR-002. De senare läses bara av flytten i steg D (`RoomUserData`) – en tömd portfölj får inte komma tillbaka därifrån.
 */
interface DeviceStorage {
    suspend fun clear()
}

class RoomDeviceStorage @Inject constructor(
    private val database: AppDatabase,
    private val fundPriceDao: FundPriceDao,
    private val fundExposureDao: FundExposureDao,
    private val fundDao: FundDao,
    private val transactionDao: TransactionDao,
    private val suggestionRecordDao: SuggestionRecordDao,
    private val switchWatchDao: SwitchWatchDao,
    private val suggestionDismissalDao: SuggestionDismissalDao
) : DeviceStorage {
    override suspend fun clear() {
        database.withTransaction {
            fundPriceDao.deleteAll()
            fundExposureDao.deleteAll()
            // Användartabellerna från före ADR-002; kandidaterna följer med via ON DELETE CASCADE.
            transactionDao.deleteAll()
            suggestionRecordDao.deleteAll()
            suggestionDismissalDao.deleteAll()
            switchWatchDao.deleteAll()
            fundDao.deleteAll()
        }
    }
}
