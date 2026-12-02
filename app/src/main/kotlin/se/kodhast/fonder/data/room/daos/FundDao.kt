package se.kodhast.fonder.data.room.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import se.kodhast.fonder.data.room.entities.FundEntity

@Dao
interface FundDao {

    @Query("SELECT * FROM funds ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<FundEntity>>

    @Query("SELECT * FROM funds WHERE fundId = :fundId")
    suspend fun getByFundId(fundId: String): FundEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(fund: FundEntity)

    /**
     * Sätter bara fondlista-koden (issue #39) — inte hela raden. Uppslaget görs mellan läsning och
     * skrivning (ett nätverksanrop), och en hel rad skriven efteråt hade skrivit över det användaren
     * hunnit ändra under tiden, som en angiven avgift (#304).
     */
    @Query("UPDATE funds SET fondlistaFundId = :fondlistaFundId WHERE fundId = :fundId")
    suspend fun setFondlistaFundId(fundId: String, fondlistaFundId: String)

    /**
     * Sätter eller rensar (null) användarens angivna avgift i procent (issue #304). Bara den kolumnen;
     * en fond som inte finns ger ingen rad.
     */
    @Query("UPDATE funds SET manualFeePercent = :manualFeePercent WHERE fundId = :fundId")
    suspend fun setManualFeePercent(fundId: String, manualFeePercent: Double?)

    @Query("DELETE FROM funds WHERE fundId = :fundId")
    suspend fun deleteByFundId(fundId: String)

    @Query("SELECT * FROM funds")
    suspend fun getAll(): List<FundEntity>

    @Query("DELETE FROM funds")
    suspend fun deleteAll()
}
