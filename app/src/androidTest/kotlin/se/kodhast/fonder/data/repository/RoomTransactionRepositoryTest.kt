package se.kodhast.fonder.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import se.kodhast.fonder.data.room.AppDatabase
import se.kodhast.fonder.data.room.entities.FundEntity
import se.kodhast.fonder.data.room.entities.FundExposureEntity
import se.kodhast.fonder.data.room.entities.FundPriceEntity
import se.kodhast.fonder.data.room.entities.SuggestionDismissalEntity
import se.kodhast.fonder.data.room.entities.SuggestionRecordEntity
import se.kodhast.fonder.data.room.entities.SwitchWatchCandidateEntity
import se.kodhast.fonder.data.room.entities.SwitchWatchEntity
import se.kodhast.fonder.data.room.entities.TransactionEntity
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * Verifierar [TransactionRepository.clearAll] (SET-1, töm databasen) och att [TransactionRepository.upsertFund]
 * slår ihop mot lagrad rad i stället för att skriva över den, samt [TransactionRepository.updateTransaction]
 * (TRX-10, issue #312) — även datumrättningen av ett uppskattat datum (IMP-2, #222).
 */
@RunWith(AndroidJUnit4::class)
class RoomTransactionRepositoryTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: TransactionRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).build()
        repository = RoomTransactionRepository(
            db,
            db.fundDao(),
            db.transactionDao(),
            db.fundPriceDao(),
            db.suggestionRecordDao(),
            db.switchWatchDao(),
            db.suggestionDismissalDao(),
            db.fundExposureDao()
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun clearAll_tommer_fonder_transaktioner_kurser_inspelade_forslag_och_innehavsdata() = runTest {
        db.fundDao().upsert(FundEntity(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033"))
        db.transactionDao().insert(
            TransactionEntity(fundId = "SHB0000442", type = "KOP", epochDay = 100, shares = 3.0, pricePerShare = 50.0)
        )
        db.fundPriceDao().upsertAll(
            listOf(FundPriceEntity(fundId = "SHB0000442", epochDay = 100, nav = 50.0, currency = "SEK"))
        )
        // Inspelade bytesförslag (HEM-8) är användardata, inte cache — de måste med i tömningen,
        // annars visar Hem råd som prissatts mot en portfölj som inte längre finns.
        db.suggestionRecordDao().insert(
            SuggestionRecordEntity(
                suggestedAtEpochDay = 100,
                planIndex = 0,
                sellIsin = "SE0000582033",
                buyIsin = "SE0001466368",
                sellNavAtSuggestion = 50.0,
                buyNavAtSuggestion = 120.0,
                switchValueKr = 1_000.0,
                followed = null
            )
        )

        // Pågående byten (ANA-12, issue #114) är användardata i samma kategori — och en
        // bevakning som överlevde tömningen hade pekat på en säljfond som inte finns kvar.
        val watchId = db.switchWatchDao().insertWatch(
            SwitchWatchEntity(
                sellIsin = "SE0000582033", sellFundName = "Fond A", soldAtEpochDay = 100,
                proceedsKr = 1_000.0, targetLevel = 4, sourceRecordId = null,
                closedAtEpochDay = null, boughtIsin = null, closeReason = null
            )
        )
        db.switchWatchDao().insertCandidates(
            listOf(
                SwitchWatchCandidateEntity(
                    watchId = watchId,
                    isin = "SE0001466368",
                    name = "Kandidat",
                    navAtStart = 120.0,
                    navAtStartEpochDay = 100
                )
            )
        )

        // Avståenden (HEM-14) gäller en portfölj som inte längre finns efter tömningen.
        db.suggestionDismissalDao().upsert(
            SuggestionDismissalEntity(sellIsin = "SE0000582033", buyIsin = "SE0001466368", kind = "RISK_PLAN", dismissedAtEpochDay = 100)
        )

        // Innehavsdatan (issue #307) hämtas bara för ägda fonder – dess ISIN är innehavet och töms med det.
        db.fundExposureDao().replaceForFund(
            "SE0000582033",
            listOf(FundExposureEntity("SE0000582033", "HOLDING", "apple", "Apple", 0.0652, 100)),
            fetchedAtEpochDay = 100
        )
        db.fundExposureDao().replaceForFund("SE0001466368", emptyList(), fetchedAtEpochDay = 100)

        repository.clearAll()

        assertTrue(db.fundExposureDao().observeAll().first().isEmpty())
        assertTrue(db.fundExposureDao().getFetches(listOf("SE0000582033", "SE0001466368")).isEmpty())
        assertTrue(repository.observeFunds().first().isEmpty())
        assertTrue(repository.observeTransactions().first().isEmpty())
        assertTrue(db.fundPriceDao().getRange("SHB0000442", 0, 200).isEmpty())
        assertTrue(db.suggestionRecordDao().getAll().isEmpty())
        assertTrue(db.switchWatchDao().getAll().isEmpty())
        assertTrue(db.suggestionDismissalDao().getAll().isEmpty())
    }

    @Test
    fun upsertFund_behaller_lagrat_isin_nar_den_inkommande_fonden_saknar_det() = runTest {
        // Regression: `@Insert(REPLACE)` skrev hela raden, så en fond från katalogen/sökträffen
        // (isin = null) raderade ett ISIN användaren själv bekräftat i Fonddetalj (NAV-2) —
        // och därmed hela kurskedjan via ISIN för den fonden.
        val fund = Fund(fundId = "SHB0000442", name = "Fond A", currency = "SEK")
        repository.upsertFund(fund)
        repository.upsertFund(fund.copy(isin = "SE0000582033", fondlistaFundId = "FL-442"))

        repository.upsertFund(fund)

        val stored = repository.observeFunds().first().single()
        assertEquals("SE0000582033", stored.isin)
        assertEquals("FL-442", stored.fondlistaFundId)
    }

    @Test
    fun upsertFund_skriver_over_lagrat_isin_med_ett_nytt_ifyllt_varde() = runTest {
        // Sammanslagningen får inte göra fältet oföränderligt: rättar användaren ett felaktigt
        // ISIN ska det nya värdet vinna.
        val fund = Fund(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000000000")
        repository.upsertFund(fund)

        repository.upsertFund(fund.copy(isin = "SE0000582033"))

        assertEquals("SE0000582033", repository.observeFunds().first().single().isin)
    }

    @Test
    fun upsertFund_behaller_angiven_avgift_och_etf_markering_mot_en_mager_soktraff() = runTest {
        // Issue #304: en sökträff eller importrad bär standardvärdena (FUND, ingen avgift) och får
        // inte radera användarens avgift eller göra en ETF till en vanlig fond.
        val etf = Fund(fundId = "IE00BMFKG444", name = "Testindex ETF", isin = "IE00BMFKG444", instrumentType = InstrumentType.ETF)
        repository.upsertFund(etf)
        repository.setManualFeePercent(etf.fundId, 0.2)

        repository.upsertFund(Fund(fundId = etf.fundId, name = "Testindex ETF"))

        val stored = repository.observeFunds().first().single()
        assertEquals(InstrumentType.ETF, stored.instrumentType)
        assertEquals(0.2, stored.manualFeePercent!!, 1e-12)
        assertEquals("IE00BMFKG444", stored.isin)
    }

    @Test
    fun setManualFeePercent_satter_och_rensar_bara_avgiften() = runTest {
        val fund = Fund(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033", fondlistaFundId = "FL-442")
        repository.upsertFund(fund)

        repository.setManualFeePercent(fund.fundId, 0.35)
        assertEquals(fund.copy(manualFeePercent = 0.35), repository.observeFunds().first().single())

        repository.setManualFeePercent(fund.fundId, null)
        assertEquals(fund, repository.observeFunds().first().single())

        // En fond som inte finns är ingen ändring — ingen rad skapas.
        repository.setManualFeePercent("SE0000000000", 0.5)
        assertEquals(1, db.fundDao().getAll().size)
    }

    @Test
    fun deleteTransaction_nollar_bevakningens_lank_men_lamnar_bevakningen_kvar() = runTest {
        // TRX-2 + BYT-1: transaktionen försvinner, bevakningen är användardata och raderas aldrig
        // som sidoeffekt — den blir en bevakning utan känd transaktion, som en rad från före 0.67.0.
        db.fundDao().upsert(FundEntity(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033"))
        val saleId = db.transactionDao().insert(
            TransactionEntity(fundId = "SHB0000442", type = "SALJ", epochDay = 100, shares = 3.0, pricePerShare = 50.0)
        )
        val watchId = db.switchWatchDao().insertWatch(
            SwitchWatchEntity(
                sellIsin = "SE0000582033", sellFundName = "Fond A", soldAtEpochDay = 100,
                proceedsKr = 150.0, targetLevel = 4, sourceRecordId = null,
                closedAtEpochDay = null, boughtIsin = null, closeReason = null,
                sellTransactionId = saleId
            )
        )

        repository.deleteTransaction(saleId)

        assertTrue(repository.observeTransactions().first().isEmpty())
        val watch = db.switchWatchDao().getById(watchId)!!.toDomain()
        assertNull(watch.sellTransactionId)
        assertTrue(watch.isOpen)
        assertEquals(150.0, watch.proceedsKr!!, 1e-9)
    }

    // --- Ändra en transaktion på plats (TRX-10, issue #312) ---

    private fun watch(sellTransactionId: Long?, buyTransactionId: Long? = null, closed: Boolean = false) = SwitchWatchEntity(
        sellIsin = "SE0000582033", sellFundName = "Fond A", soldAtEpochDay = 19_200,
        proceedsKr = 1.0, targetLevel = 4, sourceRecordId = null,
        closedAtEpochDay = if (closed) 19_210 else null, boughtIsin = if (closed) "SE0001466368" else null,
        closeReason = if (closed) "KOPT" else null,
        sellTransactionId = sellTransactionId, buyTransactionId = buyTransactionId
    )

    @Test
    fun updateTransaction_behaller_id_och_ror_bara_sin_rad() = runTest {
        db.fundDao().upsert(FundEntity(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033"))
        val edited = db.transactionDao().insert(
            TransactionEntity(fundId = "SHB0000442", type = "KOP", epochDay = 19_000, shares = 12.5, pricePerShare = 101.25, fee = 9.0)
        )
        val other = db.transactionDao().insert(
            TransactionEntity(fundId = "SHB0000442", type = "KOP", epochDay = 19_100, shares = 2.0, pricePerShare = 110.0, fee = 1.0)
        )

        val written = repository.updateTransaction(
            Transaction(id = edited, fundId = "SHB0000442", type = TransactionType.KOP, epochDay = 19_001, shares = 10.0, pricePerShare = 99.5, fee = 0.0)
        )

        assertTrue(written)
        val all = repository.observeTransactions().first().associateBy { it.id }
        assertEquals(setOf(edited, other), all.keys)
        val stored = all.getValue(edited)
        assertEquals(Transaction(id = edited, fundId = "SHB0000442", type = TransactionType.KOP, epochDay = 19_001, shares = 10.0, pricePerShare = 99.5, fee = 0.0), stored)
        assertEquals(Transaction(id = other, fundId = "SHB0000442", type = TransactionType.KOP, epochDay = 19_100, shares = 2.0, pricePerShare = 110.0, fee = 1.0), all.getValue(other))
    }

    @Test
    fun updateTransaction_ror_aldrig_fond_eller_typ() = runTest {
        db.fundDao().upsert(FundEntity(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033"))
        val id = db.transactionDao().insert(TransactionEntity(fundId = "SHB0000442", type = "KOP", epochDay = 19_000, shares = 1.0, pricePerShare = 100.0))

        repository.updateTransaction(Transaction(id = id, fundId = "ANNAN", type = TransactionType.SALJ, epochDay = 19_000, shares = 2.0, pricePerShare = 100.0))

        val stored = repository.getTransaction(id)!!
        assertEquals("SHB0000442", stored.fundId)
        assertEquals(TransactionType.KOP, stored.type)
        assertEquals(2.0, stored.shares, 1e-9)
    }

    @Test
    fun updateTransaction_pa_ett_id_som_inte_finns_skapar_ingen_rad() = runTest {
        val written = repository.updateTransaction(Transaction(id = 9_999, fundId = "SHB0000442", type = TransactionType.KOP, epochDay = 19_000, shares = 1.0, pricePerShare = 100.0))

        assertFalse(written)
        assertTrue(repository.observeTransactions().first().isEmpty())
        assertNull(repository.getTransaction(9_999))
    }

    @Test
    fun updateTransaction_rensar_uppskattat_datum_nar_dagen_andras_eller_bekraftas() = runTest {
        val base = insertEstimatedBuy()
        val id = base.id

        // En ändrad avgift med kvar markering gör inte datumet känt.
        repository.updateTransaction(base.copy(fee = 5.0))
        assertEquals(true, repository.getTransaction(id)!!.dateEstimated)

        // Ett flyttat datum rensar markeringen även när indatan bär den.
        repository.updateTransaction(base.copy(fee = 5.0, epochDay = 18_990, dateEstimated = true))
        val stored = repository.getTransaction(id)!!
        assertEquals(false, stored.dateEstimated)
        assertEquals(18_990L, stored.epochDay)
    }

    @Test
    fun updateTransaction_bekraftat_datum_rensar_markeringen_utan_att_flytta_dagen() = runTest {
        val base = insertEstimatedBuy()
        val id = base.id

        assertTrue(repository.updateTransaction(base.copy(dateEstimated = false)))
        val stored = repository.getTransaction(id)!!
        assertEquals(false, stored.dateEstimated)
        assertEquals(19_000L, stored.epochDay)
    }

    @Test
    fun updateTransaction_synkar_likviden_i_saljets_bevakningar_aven_stangda() = runTest {
        db.fundDao().upsert(FundEntity(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033"))
        val saleId = db.transactionDao().insert(TransactionEntity(fundId = "SHB0000442", type = "SALJ", epochDay = 19_200, shares = 3.0, pricePerShare = 50.0))
        val otherSaleId = db.transactionDao().insert(TransactionEntity(fundId = "SHB0000442", type = "SALJ", epochDay = 19_200, shares = 1.0, pricePerShare = 50.0))
        val openWatch = db.switchWatchDao().insertWatch(watch(sellTransactionId = saleId))
        val closedWatch = db.switchWatchDao().insertWatch(watch(sellTransactionId = saleId, closed = true))
        val otherWatch = db.switchWatchDao().insertWatch(watch(sellTransactionId = otherSaleId))
        // En bevakning där transaktionen är köpet får aldrig en likvid ur den.
        val buyWatch = db.switchWatchDao().insertWatch(watch(sellTransactionId = null, buyTransactionId = saleId, closed = true))

        repository.updateTransaction(repository.getTransaction(saleId)!!.copy(shares = 4.0, pricePerShare = 52.0, fee = 8.0))

        suspend fun watchById(id: Long) = db.switchWatchDao().getById(id)!!.toDomain()
        assertEquals(4.0 * 52.0 - 8.0, watchById(openWatch).proceedsKr!!, 1e-9)
        val closed = watchById(closedWatch)
        assertEquals(4.0 * 52.0 - 8.0, closed.proceedsKr!!, 1e-9)
        assertFalse(closed.isOpen)
        assertEquals(saleId, closed.sellTransactionId)
        assertEquals(19_200L, closed.soldAtEpochDay)
        assertEquals(1.0, watchById(otherWatch).proceedsKr!!, 1e-9)
        assertEquals(1.0, watchById(buyWatch).proceedsKr!!, 1e-9)
    }

    @Test
    fun isLinkedToTransaction_galler_salj_och_kop_i_oppna_och_stangda_bevakningar() = runTest {
        val dao = db.switchWatchDao()
        dao.insertWatch(watch(sellTransactionId = 1))
        dao.insertWatch(watch(sellTransactionId = 2, buyTransactionId = 3, closed = true))

        assertTrue(dao.isLinkedToTransaction(1))
        assertTrue(dao.isLinkedToTransaction(2))
        assertTrue(dao.isLinkedToTransaction(3))
        assertFalse(dao.isLinkedToTransaction(4))
    }

    /** Ett köp på dag 19 000 med uppskattat datum (IMP-2), i fonden "Fond A". */
    private suspend fun insertEstimatedBuy(): Transaction {
        db.fundDao().upsert(FundEntity(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033"))
        val id = db.transactionDao().insert(
            TransactionEntity(fundId = "SHB0000442", type = "KOP", epochDay = 19_000, shares = 1.0, pricePerShare = 100.0, dateEstimated = true)
        )
        return repository.getTransaction(id)!!
    }
}
