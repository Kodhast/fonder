package se.kodhast.fonder.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import se.kodhast.db.schema.SafeIds
import se.kodhast.fonder.data.firestore.FonderStore
import se.kodhast.fonder.data.firestore.LongIds
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.Transaction

/** Kontrakt för fonder och deras transaktioner (single source of truth = Firestore, ADR-002). */
interface TransactionRepository {
    fun observeFunds(): Flow<List<Fund>>

    /**
     * Fonderna just nu, sorterade som [observeFunds] – en läsning inför en skrivning (importen, bytets start). Kastar
     * (utloggad, lyssnaren stängd av spärren eller rules) i stället för att vänta för evigt som `observeFunds().first()`
     * gör när lyssnaren stängts innan den visat något.
     */
    suspend fun funds(): List<Fund>

    fun observeTransactions(): Flow<List<Transaction>>

    /** Transaktionerna just nu, sorterade som [observeTransactions] – en läsning som kastar i stället för att vänta, som [funds]. */
    suspend fun transactions(): List<Transaction>
    fun observeTransactionsForFund(fundId: String): Flow<List<Transaction>>

    /**
     * Sparar fonden. [Fund.isin] och [Fund.fondlistaFundId] **bevaras** från den lagrade raden
     * när det inkommande värdet är null — de fylls i över tid (användarens egen inmatning i
     * Fonddetalj, NAV-2, eller ett maskinellt uppslag) medan flera anropare bara har den
     * magra katalog-/sökträffen i handen. Utan sammanslagningen raderade ett andra "Lägg till"
     * från Fondsök ett bekräftat ISIN och därmed kurskedjan för fonden. Samma princip som
     * [se.kodhast.fonder.data.repository.FundMetadataRepository]s `toEntityPreservingDerivedState`.
     *
     * Av samma skäl (issue #304): [Fund.manualFeePercent] bevaras när det inkommande värdet är null —
     * den sätts och rensas bara av [setManualFeePercent] — och [Fund.instrumentType] bevaras när det
     * inkommande är standardvärdet [InstrumentType.FUND]. En sökträff eller importrad bär alltid
     * standardvärdena och får inte radera användarens avgift eller göra en ETF till en vanlig fond.
     * Läsningen och skrivningen sker under appens skrivlås, så en samtidig [setManualFeePercent] inte tappas.
     */
    suspend fun upsertFund(fund: Fund)

    /**
     * Sätter ([percent]) eller rensar (null) avgiften användaren angett för fonden (issue #304), i
     * procent som [Fund.manualFeePercent]: 0,20 % är `0.2`. Bara det fältet skrivs; en fond som inte
     * finns är ingen ändring — ingen rad skapas. Att värdet är rimligt prövas av anroparen;
     * ett värde utanför 0–100 (eller NaN) är ett programmeringsfel och kastar [IllegalArgumentException].
     */
    suspend fun setManualFeePercent(fundId: String, percent: Double?)

    /** Den lagrade fonden med [fundId], null när den inte finns. */
    suspend fun getFund(fundId: String): Fund?

    /**
     * Sätter bara fondlista-koden (issue #39) – inte hela fonden. Uppslaget görs mellan läsning och skrivning (ett
     * nätverksanrop), och en hel fond skriven efteråt hade skrivit över det användaren hunnit ändra under tiden, som en
     * angiven avgift (#304). En fond som inte finns är ingen ändring.
     */
    suspend fun setFondlistaFundId(fundId: String, fondlistaFundId: String)

    /**
     * Skriver raden — **bara** raden. Skärmar och importer ska inte anropa den här direkt utan gå
     * via [se.kodhast.fonder.domain.usecase.RecordTransaction] (BYT-2), som också driver bytets
     * livscykel; en transaktion som skrivs här utan den vägen lämnar ett pågående byte okopplat.
     */
    suspend fun addTransaction(tx: Transaction): Long

    /** Den lagrade transaktionen med [id], null när den inte finns (raderad under tiden). */
    suspend fun getTransaction(id: Long): Transaction?

    /**
     * Ändrar transaktionen [tx] på plats, med samma id (TRX-10, issue #312): handelsdag, antal,
     * kurs och avgift. Fond och typ rörs aldrig. Skärmar går via
     * [se.kodhast.fonder.domain.usecase.RecordTransaction.update] (BYT-2), som prövar ändringen
     * och begär omräkningen av planen — det här är bara skrivningen.
     *
     * Under appens skrivlås: raden skrivs, och är den säljet i en bevakning (öppen eller
     * stängd) sätts bevakningens likvid till det nya beloppet minus avgiften — en likvid som inte
     * följer med hade visat det gamla beloppet på Beslut och räknat fel pengar på väg (BYT-3).
     * Markeringen [Transaction.dateEstimated] rensas när dagen ändras, eller när [tx] bär den
     * som falsk — användaren har bekräftat datumet (TRX-9, IMP-2). Sann i [tx] rensar aldrig.
     *
     * @return sant när raden skrevs; falskt när den inte finns längre — ingen rad skapas och ingen bevakning rörs.
     */
    suspend fun updateTransaction(tx: Transaction): Boolean

    /**
     * Tar bort transaktionen (TRX-2). En bevakning som pekar på den får sina länkar nollade men
     * ligger kvar — användardata raderas aldrig som sidoeffekt.
     */
    suspend fun deleteTransaction(id: Long)

    /**
     * Tömmer all bevakad data (fonder, transaktioner, cachade kurser och inspelade
     * bytesförslag med användarens avståenden) — irreversibelt, se SET-1. `suggestion_records` ingår eftersom raderna är
     * genuin, ej rekonstruerbar användardata (samma skäl som de ingår i backup-kontraktet):
     * lämnades de kvar visade Hem efter en tömning fortfarande "Sälj X → Köp Y" för en
     * portfölj som inte längre finns, och dygnsdedupen spärrade en nyberäknad plan.
     *
     * `fund_metadata` och `fx_rates` rensas medvetet **inte** — ren cache som hämtas om vid
     * behov (se `FundMetadataEntity`s KDoc), utan koppling till vad användaren har bevakat.
     * Fondernas innehavsdata (`fund_exposures`/`fund_exposure_fetches`, issue #307) töms däremot: den
     * hämtas bara för fonder användaren äger, så dess ISIN är innehavet, och workern hämtar om den
     * för en ny portfölj.
     */
    suspend fun clearAll()
}

/**
 * Fonder och transaktioner i Firestore (ADR-002, #341 steg C) – samlingarna `funds` och `transactions`, offline först.
 * Urvalen och sorteringen som Room gjorde i SQL görs på den delade listan ([FonderStore]); skrivningar som läser före de
 * skriver görs under [FonderStore.locked]. Kurs- och innehavscachen ligger kvar i Room.
 */
@Singleton
class FirestoreTransactionRepository @Inject constructor(
    private val store: FonderStore,
    private val deviceStorage: DeviceStorage
) : TransactionRepository {

    override fun observeFunds(): Flow<List<Fund>> = store.funds.values.map(::byName)

    override suspend fun funds(): List<Fund> = byName(store.funds.all().map { it.value })

    private fun byName(funds: List<Fund>): List<Fund> = funds.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    override fun observeTransactions(): Flow<List<Transaction>> = store.transactions.values.map { list -> list.sortedWith(NEWEST_FIRST) }

    override suspend fun transactions(): List<Transaction> = store.transactions.all().map { it.value }.sortedWith(NEWEST_FIRST)

    override fun observeTransactionsForFund(fundId: String): Flow<List<Transaction>> = store.transactions.values.map { list ->
        list.filter { it.fundId == fundId }.sortedWith(compareBy<Transaction> { it.epochDay }.thenBy { it.id })
    }

    override suspend fun upsertFund(fund: Fund) {
        store.locked {
            val stored = store.funds.get(fund.fundId)
            store.funds.upsert(fund.mergedOver(stored))
        }
    }

    override suspend fun getFund(fundId: String): Fund? = store.funds.get(fundId)

    override suspend fun setFondlistaFundId(fundId: String, fondlistaFundId: String) {
        store.locked {
            val stored = store.funds.get(fundId) ?: return@locked
            store.funds.update(stored, stored.copy(fondlistaFundId = fondlistaFundId))
        }
    }

    override suspend fun setManualFeePercent(fundId: String, percent: Double?) {
        requireManualFeePercent(percent)
        store.locked {
            val stored = store.funds.get(fundId) ?: return@locked
            store.funds.update(stored, stored.copy(manualFeePercent = percent))
        }
    }

    override suspend fun addTransaction(tx: Transaction): Long = store.locked {
        // Ett givet id behålls bara om det är giltigt och ledigt: en ny transaktion skriver aldrig över en befintlig (Room
        // avvisade id-krocken). Annars, och för id 0, ett nytt id.
        val free = SafeIds.isSafe(tx.id) && store.transactions.get(LongIds.text(tx.id)) == null
        val id = if (free) tx.id else store.transactions.newLongId()
        store.transactions.upsert(tx.copy(id = id))
        id
    }

    override suspend fun getTransaction(id: Long): Transaction? = if (SafeIds.isSafe(id)) store.transactions.get(LongIds.text(id)) else null

    override suspend fun updateTransaction(tx: Transaction): Boolean = store.locked {
        val stored = getTransaction(tx.id) ?: return@locked false
        val updated = stored.copy(
            epochDay = tx.epochDay,
            shares = tx.shares,
            pricePerShare = tx.pricePerShare,
            fee = tx.fee,
            // Rensas när dagen ändras eller datumet bekräftats (TRX-9, IMP-2); sann i tx rensar aldrig.
            dateEstimated = stored.dateEstimated && tx.dateEstimated && stored.epochDay == tx.epochDay
        )
        store.transactions.update(stored, updated)
        // Synken går på länken, inte på typen: bara ett sälj kan vara en bevaknings säljtransaktion (BYT-3).
        val proceeds = updated.amount - updated.fee
        store.switchWatches.all().map { it.value }.filter { it.sellTransactionId == tx.id }.forEach { watch ->
            store.switchWatches.update(watch, watch.copy(proceedsKr = proceeds))
        }
        true
    }

    override suspend fun deleteTransaction(id: Long) {
        if (!SafeIds.isSafe(id)) return
        store.locked {
            // Länkarna nollas först, som i Room.
            clearWatchLinks(store, id)
            store.transactions.delete(LongIds.text(id))
        }
    }

    override suspend fun clearAll() {
        store.locked {
            // Användardatan i Firestore – bevakningar och förslag med avståendena hör till portföljen som töms (SET-1).
            store.userLists.forEach { it.clear() }
        }
        // Cachen i Room: kurserna och innehavsdatan hämtades för de fonder som just tömts (issue #307).
        deviceStorage.clear()
    }

    private companion object {
        val NEWEST_FIRST = compareByDescending<Transaction> { it.epochDay }.thenByDescending { it.id }
    }
}

/** Bevakningen utan länkar till transaktionen [transactionId] (TRX-2) – den rörs inte i övrigt. */
internal fun SwitchWatch.withoutTransactionLinks(transactionId: Long): SwitchWatch = copy(
    sellTransactionId = sellTransactionId.takeUnless { it == transactionId },
    buyTransactionId = buyTransactionId.takeUnless { it == transactionId }
)

/**
 * Den inkommande fonden sammanslagen med den lagrade raden ([stored], null om ny) enligt
 * [TransactionRepository.upsertFund]: ett ifyllt värde vinner, ett tomt (null, eller standardvärdet
 * [InstrumentType.FUND]) behåller det lagrade. Ren funktion, så regeln kan testas utan Room och den
 * delade fake:n följer samma regel.
 */
internal fun Fund.mergedOver(stored: Fund?): Fund = copy(
    isin = isin ?: stored?.isin,
    fondlistaFundId = fondlistaFundId ?: stored?.fondlistaFundId,
    instrumentType = if (instrumentType == InstrumentType.FUND) stored?.instrumentType ?: InstrumentType.FUND else instrumentType,
    manualFeePercent = manualFeePercent ?: stored?.manualFeePercent
)

/** Kontraktet för [TransactionRepository.setManualFeePercent]: null eller en procentsiffra 0–100 (NaN nekas). */
internal fun requireManualFeePercent(percent: Double?) {
    require(percent == null || percent in 0.0..100.0) { "Avgiften ska vara null eller en procentsiffra 0–100" }
}
