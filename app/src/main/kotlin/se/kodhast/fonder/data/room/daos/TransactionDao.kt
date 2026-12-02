package se.kodhast.fonder.data.room.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import se.kodhast.fonder.data.room.entities.TransactionEntity

@Dao
interface TransactionDao {

    @Query("SELECT * FROM transactions ORDER BY epochDay DESC, id DESC")
    fun observeAll(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE fundId = :fundId ORDER BY epochDay ASC, id ASC")
    fun observeForFund(fundId: String): Flow<List<TransactionEntity>>

    @Insert
    suspend fun insert(tx: TransactionEntity): Long

    /** En enskild transaktion som ett engångssvar — ändringens läsning före skrivningen (TRX-10). Null när den inte finns. */
    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun getById(id: Long): TransactionEntity?

    /**
     * Ändrar en transaktion på plats (TRX-10, issue #312): handelsdag, antal, kurs och avgift
     * skrivs om på raden med samma id, så en bevaknings koppling till den
     * (`sellTransactionId`/`buyTransactionId`) ligger kvar. Fond och typ rörs aldrig — fel fond
     * eller typ rättas med radera och registrera om.
     *
     * [TransactionEntity.dateEstimated] rensas när dagen ändras eller när användaren bekräftat
     * datumet ([confirmDate]: valt det i datumfältet, även samma dag) (IMP-2, TRX-9): en ändrad
     * avgift på ett importerat köp gör inte det uppskattade datumet känt. Villkoret står i SQL
     * (`SET` läser radens värden före uppdateringen), så det gäller oavsett anropare.
     *
     * @return antal ändrade rader: 1, eller 0 när id:t inte finns — ingen rad skapas.
     */
    @Query(
        """
        UPDATE transactions
        SET epochDay = :epochDay, shares = :shares, pricePerShare = :pricePerShare, fee = :fee,
            dateEstimated = CASE WHEN :confirmDate OR epochDay <> :epochDay THEN 0 ELSE dateEstimated END
        WHERE id = :id
        """
    )
    suspend fun update(id: Long, epochDay: Long, shares: Double, pricePerShare: Double, fee: Double, confirmDate: Boolean): Int

    /**
     * Rättar handelsdagen och rensar [TransactionEntity.dateEstimated] i samma uppdatering (IMP-2,
     * #222) — ett datum användaren själv satt är inte längre en uppskattning. Returnerar antalet
     * ändrade rader (0 om id:t inte finns). Appen rättar datum via [update] (Ändra, TRX-10); den här
     * används av migreringstestet.
     */
    @Query("UPDATE transactions SET epochDay = :epochDay, dateEstimated = 0 WHERE id = :id")
    suspend fun correctDate(id: Long, epochDay: Long): Int

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM transactions")
    suspend fun getAll(): List<TransactionEntity>

    @Query("DELETE FROM transactions")
    suspend fun deleteAll()
}
