package se.kodhast.fonder.data.repository

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.db.data.DataError
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.testing.TestFonderData

/**
 * [FirestoreTransactionRepository] mot db-bibliotekets fejk (ADR-002, #341 steg C) – ersätter
 * `RoomTransactionRepositoryTest`: [TransactionRepository.clearAll] (SET-1), att [TransactionRepository.upsertFund]
 * slår ihop mot lagrad fond i stället för att skriva över den, och [TransactionRepository.updateTransaction]
 * (TRX-10, issue #312) – även datumrättningen av ett uppskattat datum (IMP-2, #222).
 */
class FirestoreTransactionRepositoryTest {

    private val data = TestFonderData()
    private val store = data.store
    private val deviceStorage = CountingDeviceStorage()
    private val repository: TransactionRepository = FirestoreTransactionRepository(store, deviceStorage)

    private class CountingDeviceStorage : DeviceStorage {
        var clears = 0
        override suspend fun clear() {
            clears++
        }
    }

    private val fundA = Fund(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033")

    private suspend fun storeTransaction(transaction: Transaction): Long {
        store.transactions.upsert(transaction)
        return transaction.id
    }

    private suspend fun storeWatch(watch: SwitchWatch): Long {
        store.switchWatches.upsert(watch)
        return watch.id
    }

    @Test
    fun funds_ger_fonderna_sorterade_som_observeFunds_och_kastar_i_stallet_for_att_vanta() = runTest {
        store.funds.upsert(fundA)
        store.funds.upsert(Fund(fundId = "SE0000000009", name = "aktiefond B"))

        assertEquals(repository.observeFunds().first(), repository.funds())
        assertEquals(listOf("Fond A", "aktiefond B").sortedWith(String.CASE_INSENSITIVE_ORDER), repository.funds().map { it.name })

        data.userScope.uid.value = null
        assertEquals(DataError.NotSignedIn, runCatching { repository.funds() }.exceptionOrNull())
    }

    @Test
    fun clearAll_tommer_fonder_transaktioner_inspelade_forslag_bevakningar_avstaenden_och_cachen() = runTest {
        store.funds.upsert(fundA)
        storeTransaction(Transaction(id = 1, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 100, shares = 3.0, pricePerShare = 50.0))
        // Inspelade bytesförslag (HEM-8) är användardata, inte cache – de måste med i tömningen, annars visar Hem råd som
        // prissatts mot en portfölj som inte längre finns.
        store.suggestionRecords.upsert(
            SuggestionRecord(
                id = 1,
                suggestedAtEpochDay = 100,
                planIndex = 0,
                sellIsin = "SE0000582033",
                buyIsin = "SE0001466368",
                sellNavAtSuggestion = 50.0,
                buyNavAtSuggestion = 120.0,
                switchValueKr = 1_000.0
            )
        )
        // Pågående byten (ANA-12, issue #114) är användardata i samma kategori – en bevakning som överlevde tömningen hade
        // pekat på en säljfond som inte finns kvar.
        storeWatch(
            SwitchWatch(
                id = 1,
                sellIsin = "SE0000582033",
                sellFundName = "Fond A",
                soldAtEpochDay = 100,
                proceedsKr = 150.0,
                targetLevel = 4,
                candidates = listOf(SwitchWatchCandidate(isin = "SE0001466368", name = "Kandidat"))
            )
        )
        store.suggestionDismissals.upsert(SuggestionDismissal(sellIsin = "SE0000582033", buyIsin = "SE0001466368", kind = SuggestionKind.FEE, dismissedAtEpochDay = 100))

        repository.clearAll()

        assertTrue(repository.observeFunds().first().isEmpty())
        assertTrue(repository.observeTransactions().first().isEmpty())
        store.userLists.forEach { assertTrue(it.all().isEmpty()) }
        // Kurserna och innehavsdatan (Room) hämtades för fonderna som just tömts (issue #307).
        assertEquals(1, deviceStorage.clears)
    }

    @Test
    fun upsertFund_behaller_lagrat_isin_nar_den_inkommande_fonden_saknar_det() = runTest {
        // Regression: en fond från katalogen/sökträffen (isin = null) fick inte radera ett ISIN användaren själv
        // bekräftat i Fonddetalj (NAV-2) – och därmed hela kurskedjan via ISIN för den fonden.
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
        // Sammanslagningen får inte göra fältet oföränderligt: rättar användaren ett felaktigt ISIN ska det nya vinna.
        val fund = Fund(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000000000")
        repository.upsertFund(fund)

        repository.upsertFund(fund.copy(isin = "SE0000582033"))

        assertEquals("SE0000582033", repository.observeFunds().first().single().isin)
    }

    @Test
    fun upsertFund_behaller_angiven_avgift_och_etf_markering_mot_en_mager_soktraff() = runTest {
        // Issue #304: en sökträff eller importrad bär standardvärdena (FUND, ingen avgift) och får inte radera
        // användarens avgift eller göra en ETF till en vanlig fond.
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
        val fund = fundA.copy(fondlistaFundId = "FL-442")
        repository.upsertFund(fund)

        repository.setManualFeePercent(fund.fundId, 0.35)
        assertEquals(fund.copy(manualFeePercent = 0.35), repository.observeFunds().first().single())

        repository.setManualFeePercent(fund.fundId, null)
        assertEquals(fund, repository.observeFunds().first().single())

        // En fond som inte finns är ingen ändring – inget dokument skapas.
        repository.setManualFeePercent("SE0000000000", 0.5)
        assertEquals(1, store.funds.all().size)
    }

    @Test
    fun getFund_och_setFondlistaFundId_ror_bara_den_fonden() = runTest {
        repository.upsertFund(fundA)

        repository.setFondlistaFundId(fundA.fundId, "FL-442")
        repository.setFondlistaFundId("SAKNAS", "FL-1")

        assertEquals(fundA.copy(fondlistaFundId = "FL-442"), repository.getFund(fundA.fundId))
        assertNull(repository.getFund("SAKNAS"))
        assertEquals(1, store.funds.all().size)
    }

    @Test
    fun addTransaction_ger_nya_transaktioner_egna_id() = runTest {
        repository.upsertFund(fundA)
        val buy = Transaction(fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_000, shares = 1.0, pricePerShare = 100.0)

        val first = repository.addTransaction(buy)
        val second = repository.addTransaction(buy.copy(epochDay = 19_001))

        assertTrue(first != second)
        assertEquals(setOf(first, second), repository.observeTransactions().first().map { it.id }.toSet())
    }

    @Test
    fun addTransaction_skriver_aldrig_over_en_befintlig_transaktion() = runTest {
        // Room avvisade id-krocken; här får den nya transaktionen ett eget id i stället för att ersätta den gamla.
        repository.upsertFund(fundA)
        val existing = storeTransaction(Transaction(id = 7, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_000, shares = 1.0, pricePerShare = 100.0))

        val added = repository.addTransaction(Transaction(id = existing, fundId = fundA.fundId, type = TransactionType.SALJ, epochDay = 19_100, shares = 1.0, pricePerShare = 120.0))

        assertTrue(added != existing)
        assertEquals(TransactionType.KOP, repository.getTransaction(existing)!!.type)
        assertEquals(TransactionType.SALJ, repository.getTransaction(added)!!.type)
    }

    @Test
    fun deleteTransaction_nollar_bevakningens_lank_men_lamnar_bevakningen_kvar() = runTest {
        // TRX-2 + BYT-1: transaktionen försvinner, bevakningen är användardata och raderas aldrig som sidoeffekt – den blir
        // en bevakning utan känd transaktion, som en rad från före 0.67.0.
        store.funds.upsert(fundA)
        val saleId = storeTransaction(Transaction(id = 5, fundId = fundA.fundId, type = TransactionType.SALJ, epochDay = 100, shares = 3.0, pricePerShare = 50.0))
        val watchId = storeWatch(watch(id = 1, sellTransactionId = saleId).copy(soldAtEpochDay = 100, proceedsKr = 150.0))

        repository.deleteTransaction(saleId)

        assertTrue(repository.observeTransactions().first().isEmpty())
        val watch = watchById(watchId)
        assertNull(watch.sellTransactionId)
        assertTrue(watch.isOpen)
        assertEquals(150.0, watch.proceedsKr!!, 1e-9)
    }

    // --- Ändra en transaktion på plats (TRX-10, issue #312) ---

    private fun watch(id: Long, sellTransactionId: Long?, buyTransactionId: Long? = null, closed: Boolean = false) = SwitchWatch(
        id = id, sellIsin = "SE0000582033", sellFundName = "Fond A", soldAtEpochDay = 19_200,
        proceedsKr = 1.0, targetLevel = 4,
        closedAtEpochDay = if (closed) 19_210 else null, boughtIsin = if (closed) "SE0001466368" else null,
        closeReason = if (closed) SwitchWatchCloseReason.KOPT else null,
        sellTransactionId = sellTransactionId, buyTransactionId = buyTransactionId
    )

    private suspend fun watchById(id: Long): SwitchWatch = store.switchWatches.all().single { it.value.id == id }.value

    @Test
    fun updateTransaction_behaller_id_och_ror_bara_sin_rad() = runTest {
        store.funds.upsert(fundA)
        val edited = storeTransaction(Transaction(id = 1, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_000, shares = 12.5, pricePerShare = 101.25, fee = 9.0))
        val other = storeTransaction(Transaction(id = 2, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_100, shares = 2.0, pricePerShare = 110.0, fee = 1.0))

        val written = repository.updateTransaction(
            Transaction(id = edited, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_001, shares = 10.0, pricePerShare = 99.5, fee = 0.0)
        )

        assertTrue(written)
        val all = repository.observeTransactions().first().associateBy { it.id }
        assertEquals(setOf(edited, other), all.keys)
        assertEquals(Transaction(id = edited, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_001, shares = 10.0, pricePerShare = 99.5, fee = 0.0), all.getValue(edited))
        assertEquals(Transaction(id = other, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_100, shares = 2.0, pricePerShare = 110.0, fee = 1.0), all.getValue(other))
    }

    @Test
    fun updateTransaction_ror_aldrig_fond_eller_typ() = runTest {
        store.funds.upsert(fundA)
        val id = storeTransaction(Transaction(id = 1, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_000, shares = 1.0, pricePerShare = 100.0))

        repository.updateTransaction(Transaction(id = id, fundId = "ANNAN", type = TransactionType.SALJ, epochDay = 19_000, shares = 2.0, pricePerShare = 100.0))

        val stored = repository.getTransaction(id)!!
        assertEquals(fundA.fundId, stored.fundId)
        assertEquals(TransactionType.KOP, stored.type)
        assertEquals(2.0, stored.shares, 1e-9)
    }

    @Test
    fun updateTransaction_pa_ett_id_som_inte_finns_skapar_ingen_rad() = runTest {
        val written = repository.updateTransaction(Transaction(id = 9_999, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_000, shares = 1.0, pricePerShare = 100.0))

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
        store.funds.upsert(fundA)
        val saleId = storeTransaction(Transaction(id = 1, fundId = fundA.fundId, type = TransactionType.SALJ, epochDay = 19_200, shares = 3.0, pricePerShare = 50.0))
        val otherSaleId = storeTransaction(Transaction(id = 2, fundId = fundA.fundId, type = TransactionType.SALJ, epochDay = 19_200, shares = 1.0, pricePerShare = 50.0))
        val openWatch = storeWatch(watch(id = 1, sellTransactionId = saleId))
        val closedWatch = storeWatch(watch(id = 2, sellTransactionId = saleId, closed = true))
        val otherWatch = storeWatch(watch(id = 3, sellTransactionId = otherSaleId))
        // En bevakning där transaktionen är köpet får aldrig en likvid ur den.
        val buyWatch = storeWatch(watch(id = 4, sellTransactionId = null, buyTransactionId = saleId, closed = true))

        repository.updateTransaction(repository.getTransaction(saleId)!!.copy(shares = 4.0, pricePerShare = 52.0, fee = 8.0))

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
        val watches = FirestoreSwitchWatchRepository(store)
        storeWatch(watch(id = 1, sellTransactionId = 1))
        storeWatch(watch(id = 2, sellTransactionId = 2, buyTransactionId = 3, closed = true))

        assertTrue(watches.isLinkedToTransaction(1))
        assertTrue(watches.isLinkedToTransaction(2))
        assertTrue(watches.isLinkedToTransaction(3))
        assertFalse(watches.isLinkedToTransaction(4))
    }

    /** Ett köp på dag 19 000 med uppskattat datum (IMP-2), i fonden "Fond A". */
    private suspend fun insertEstimatedBuy(): Transaction {
        store.funds.upsert(fundA)
        val id = storeTransaction(Transaction(id = 1, fundId = fundA.fundId, type = TransactionType.KOP, epochDay = 19_000, shares = 1.0, pricePerShare = 100.0, dateEstimated = true))
        return repository.getTransaction(id)!!
    }
}
