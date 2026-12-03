package se.kodhast.fonder.data.room.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import se.kodhast.fonder.data.room.entities.FundExposureEntity
import se.kodhast.fonder.data.room.entities.FundExposureFetchEntity
import se.kodhast.fonder.data.room.entities.FundExposureFetchWithRows

/** Cachen för fondernas innehav, länder och branscher (`fund_exposures`, issue #307). */
@Dao
interface FundExposureDao {

    /** Varje provad fond med sina poster – fonder som aldrig provats saknas. */
    @Transaction
    @Query("SELECT * FROM fund_exposure_fetches")
    fun observeAll(): Flow<List<FundExposureFetchWithRows>>

    @Transaction
    @Query("SELECT * FROM fund_exposure_fetches WHERE fundIsin IN (:isins)")
    suspend fun getByIsins(isins: List<String>): List<FundExposureFetchWithRows>

    /** Bara hämtlägena – det färskhetsprövningen behöver, utan att läsa posterna. */
    @Query("SELECT * FROM fund_exposure_fetches WHERE fundIsin IN (:isins)")
    suspend fun getFetches(isins: List<String>): List<FundExposureFetchEntity>

    /**
     * Ersätter fondens poster med [rows] och stämplar hämtdagen, i en transaktion – en läsare ser aldrig
     * en halv fond. Tom [rows] sparar fonden som "hämtad, ingen uppgift". Nollställer misslyckade försök.
     */
    @Transaction
    suspend fun replaceForFund(fundIsin: String, rows: List<FundExposureEntity>, fetchedAtEpochDay: Long) {
        deleteRowsForFund(fundIsin)
        insertRows(rows)
        upsertFetch(FundExposureFetchEntity(fundIsin, fetchedAtEpochDay, failedAttempts = 0, lastAttemptEpochDay = fetchedAtEpochDay))
    }

    /**
     * Ett misslyckat försök för fonden [fundIsin] den dagen [attemptEpochDay]: räknar upp försöken och sätter
     * försöksdagen. Posterna och senaste lyckade hämtdag rörs inte – cachen behålls.
     */
    @Transaction
    suspend fun recordFailedAttempt(fundIsin: String, attemptEpochDay: Long) {
        val previous = getFetches(listOf(fundIsin)).firstOrNull()
        upsertFetch(
            FundExposureFetchEntity(
                fundIsin = fundIsin,
                fetchedAtEpochDay = previous?.fetchedAtEpochDay,
                failedAttempts = (previous?.failedAttempts ?: 0) + 1,
                lastAttemptEpochDay = attemptEpochDay
            )
        )
    }

    @Query("DELETE FROM fund_exposures WHERE fundIsin = :fundIsin")
    suspend fun deleteRowsForFund(fundIsin: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRows(rows: List<FundExposureEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFetch(fetch: FundExposureFetchEntity)

    /**
     * Tömmer båda tabellerna (SET-1, töm databasen). Cachen är fondfakta, men vilka ISIN som finns i den
     * avslöjar vad användaren ägt – efter en tömning ska den inte ligga kvar.
     */
    @Transaction
    suspend fun deleteAll() {
        deleteAllRows()
        deleteAllFetches()
    }

    @Query("DELETE FROM fund_exposures")
    suspend fun deleteAllRows()

    @Query("DELETE FROM fund_exposure_fetches")
    suspend fun deleteAllFetches()
}
