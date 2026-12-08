package se.kodhast.fonder.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.Transaction

/**
 * In-memory-fake av [TransactionRepository] för läsare av de bevakade fonderna — som
 * [se.kodhast.fonder.domain.usecase.FacitSummary], som slår upp säljfondens fundId ur [funds].
 * Den delade fake:n — nya tester ska använda den i stället för att bära en egen inbäddad. Ett test
 * som redan äger sina flöden skickar in dem; en variant (fel, fördröjning) är en
 * `object : TransactionRepository by fake { … }`.
 *
 * Med [switchWatches] speglar [updateTransaction] Firestore-implementationens synk: likviden i
 * bevakningen säljet startade följer med (TRX-10). Utan den rörs inga bevakningar.
 */
class FakeTransactionRepository(
    val funds: MutableStateFlow<List<Fund>> = MutableStateFlow(emptyList()),
    val transactions: MutableStateFlow<List<Transaction>> = MutableStateFlow(emptyList()),
    private val switchWatches: FakeSwitchWatchRepository? = null
) : TransactionRepository {

    /** Antal skrivna ändringar ([updateTransaction] som träffade en rad) — en oförändrad transaktion ska inte skrivas. */
    var updates = 0
        private set

    /** Antal gånger fondlistan begärts — en import ska läsa den en gång, inte per rad. */
    var fundsReads = 0

    override fun observeFunds(): Flow<List<Fund>> {
        fundsReads++
        return funds
    }

    /** Som [observeFunds] – räknas i [fundsReads]. Kastar [readError] när den är satt (lyssnaren stängd, utloggad). */
    override suspend fun funds(): List<Fund> {
        fundsReads++
        readError?.let { throw it }
        return funds.value
    }

    /** Felet [funds] och [transactions] kastar, som Firestore-implementationen när lyssnaren inte kan visa samlingen. */
    var readError: Throwable? = null

    override fun observeTransactions(): Flow<List<Transaction>> = transactions

    /** Som [observeTransactions] (i lagrad ordning); kastar [readError] när den är satt. */
    override suspend fun transactions(): List<Transaction> {
        readError?.let { throw it }
        return transactions.value
    }

    override fun observeTransactionsForFund(fundId: String): Flow<List<Transaction>> = transactions.map { all -> all.filter { it.fundId == fundId } }

    /** Samma sammanslagning mot lagrad fond som [FirestoreTransactionRepository] ([mergedOver]). */
    override suspend fun upsertFund(fund: Fund) {
        val stored = funds.value.firstOrNull { it.fundId == fund.fundId }
        funds.value = funds.value.filterNot { it.fundId == fund.fundId } + fund.mergedOver(stored)
    }

    override suspend fun setManualFeePercent(fundId: String, percent: Double?) {
        requireManualFeePercent(percent)
        funds.value = funds.value.map { if (it.fundId == fundId) it.copy(manualFeePercent = percent) else it }
    }

    override suspend fun getFund(fundId: String): Fund? = funds.value.firstOrNull { it.fundId == fundId }

    override suspend fun setFondlistaFundId(fundId: String, fondlistaFundId: String) {
        funds.value = funds.value.map { if (it.fundId == fundId) it.copy(fondlistaFundId = fondlistaFundId) else it }
    }

    override suspend fun addTransaction(tx: Transaction): Long {
        val id = (transactions.value.maxOfOrNull { it.id } ?: 0L) + 1
        transactions.value = transactions.value + tx.copy(id = id)
        return id
    }

    override suspend fun getTransaction(id: Long): Transaction? = transactions.value.firstOrNull { it.id == id }

    override suspend fun updateTransaction(tx: Transaction): Boolean {
        val stored = getTransaction(tx.id) ?: return false
        updates++
        // Som Room: fond och typ rörs inte, och markeringen rensas när dagen ändras eller datumet bekräftats.
        val updated = stored.copy(
            epochDay = tx.epochDay,
            shares = tx.shares,
            pricePerShare = tx.pricePerShare,
            fee = tx.fee,
            dateEstimated = stored.dateEstimated && tx.dateEstimated && stored.epochDay == tx.epochDay
        )
        transactions.value = transactions.value.map { if (it.id == tx.id) updated else it }
        switchWatches?.let { fake ->
            fake.watches.value = fake.watches.value.map { if (it.sellTransactionId == tx.id) it.copy(proceedsKr = updated.amount - updated.fee) else it }
        }
        return true
    }

    override suspend fun deleteTransaction(id: Long) {
        transactions.value = transactions.value.filterNot { it.id == id }
    }

    override suspend fun clearAll() {
        funds.value = emptyList()
        transactions.value = emptyList()
    }
}
