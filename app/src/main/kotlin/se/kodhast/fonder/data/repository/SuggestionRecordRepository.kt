package se.kodhast.fonder.data.repository

import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import se.kodhast.db.schema.SafeIds
import se.kodhast.fonder.data.firestore.FonderStore
import se.kodhast.fonder.data.firestore.LongIds
import se.kodhast.fonder.domain.model.SuggestionCandidate
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord

/** Kontrakt för bytesplanens facit-inspelning (HEM-8, issue #70) — se [SuggestionRecord]. */
interface SuggestionRecordRepository {

    /** Den senast inspelade **körningens** rader, sorterade på plats i planen — det Hem visar. */
    fun observeLatestBatch(): Flow<List<SuggestionRecord>>

    /**
     * Hela inspelade historiken, nyast först — facit-vyns läsväg (SET-5, issue #80). Skild från
     * [observeLatestBatch] med flit: Hem ska bara se den senaste körningen, facit ska se allt.
     */
    fun observeHistory(): Flow<List<SuggestionRecord>>

    /**
     * Förslag av sorten [kind] inspelade [sinceEpochDay] eller senare, nyast först — Beslutets läsväg
     * för avgiftsbytena (ANA-9, NAV-9). Defaulten här är urvalet ur [observeHistory], för fakes.
     */
    fun observeRecent(kind: SuggestionKind, sinceEpochDay: Long): Flow<List<SuggestionRecord>> = observeHistory().map { all -> all.filter { it.kind == kind && it.suggestedAtEpochDay >= sinceEpochDay } }

    /**
     * Sant om det här bytet av den här sorten redan spelats in [epochDay] — dedupspärr mot
     * upprepad inspelning samma dag (se [se.kodhast.fonder.worker.FundPriceUpdateWorker]).
     * [kind] ingår i nyckeln sedan issue #91: samma fondpar kan vara både ett riskplansbyte och
     * ett avgiftsbyte, och den ena ska inte tyst blockera den andra.
     */
    suspend fun hasRecordedToday(sellIsin: String, buyIsin: String, epochDay: Long, kind: SuggestionKind): Boolean

    suspend fun record(record: SuggestionRecord)

    /**
     * En inspelad planrad som flyttas till en ny körning — se [commitBatch]. [candidates] är den nya
     * körningens alternativ och **ersätter** radens (issue #239).
     */
    data class BatchMove(
        val id: Long,
        val batchEpochMillis: Long,
        val planIndex: Int,
        val switchValueKr: Double?,
        val candidates: List<SuggestionCandidate> = emptyList()
    )

    /**
     * Skriver en omräknad plan (HEM-8, issue #143) i **en** skrivning: rader för par som redan
     * spelats in i dag flyttas till den nya körningen ([moves] — samma rad, samma kvittering, så
     * facit räknar rådet en gång), nya par spelas in ([records]). Atomärt, så en avbruten
     * skrivning aldrig lämnar en körning utan sitt steg 0. Kandidaterna ([SuggestionRecord.candidates],
     * issue #239) skrivs med: en ny rad får sina, en flyttad rad får den nya körningens i stället för
     * sina gamla.
     */
    suspend fun commitBatch(moves: List<BatchMove>, records: List<SuggestionRecord>)

    /** Raderna med [ids] — de öppna bevakningarnas källförslag (BYT-1). Defaulten här är urvalet ur [observeHistory], för fakes. */
    fun observeByIds(ids: Set<Long>): Flow<List<SuggestionRecord>> = if (ids.isEmpty()) flowOf(emptyList()) else observeHistory().map { all -> all.filter { it.id in ids } }

    /**
     * Den senaste planraden ([SuggestionKind.RISK_PLAN]) per fondpar i [pairs] (sälj-ISIN, köp-ISIN)
     * — de avstådda förslagens rader (HEM-14). Defaulten här är samma urval ur [observeHistory], för fakes.
     */
    fun observeLatestPlanRecordsFor(pairs: Set<Pair<String, String>>): Flow<List<SuggestionRecord>> = if (pairs.isEmpty()) {
        flowOf(emptyList())
    } else {
        observeHistory().map { all -> latestPlanRecordPerPair(all).filter { (it.sellIsin to it.buyIsin) in pairs } }
    }

    /**
     * Markerar ett förslag som genomfört eller ej (HEM-8/SET-5, issue #80) — det som gör att
     * facit kan mäta *följda* råd separat från alla givna råd. Ett oföljt förslag är ett
     * hypotetiskt utfall, ett följt ett verkligt; slås de ihop mäter siffran ingetdera.
     */
    suspend fun setFollowed(id: Long, followed: Boolean)

    /**
     * Tar bort förslag äldre än [RETENTION_DAYS]. Facit behöver historik för att kunna
     * utvärderas, så det här är ett **tak mot obegränsad tillväxt** — inte en gallring av
     * användbar data: tabellen ingår i backup-kontraktet (NFR-1) och skulle annars växa med
     * varje backstop-körning för alltid, och därmed även den framtida backup-payloaden
     * (issue #75, punkt 6).
     */
    suspend fun prune(today: LocalDate)

    companion object {
        /** Två år räcker med marginal för att utvärdera ett förslag mot att ha behållit innehavet. */
        const val RETENTION_DAYS = 730L

        /** Den senaste planraden per fondpar, i planordning — också Firestore-repositoryts urval. */
        fun latestPlanRecordPerPair(records: List<SuggestionRecord>): List<SuggestionRecord> = records
            .filter { it.kind == SuggestionKind.RISK_PLAN }
            .sortedWith(
                compareByDescending<SuggestionRecord> { it.suggestedAtEpochDay }
                    .thenByDescending { it.batchEpochMillis }
                    .thenByDescending { it.id }
            )
            .distinctBy { it.sellIsin to it.buyIsin }
            .sortedWith(compareBy({ it.planIndex }, { it.id }))
    }
}

/**
 * Bytesplanens facit-inspelning i Firestore (ADR-002, #341 steg C) – samlingen `suggestionRecords`, kandidaterna
 * inbäddade i sitt förslag. Urvalen som Room gjorde i SQL görs på den delade listan ([FonderStore]); en omräknad plan
 * skrivs i en batch under [FonderStore.locked].
 */
@Singleton
class FirestoreSuggestionRecordRepository @Inject constructor(
    private val store: FonderStore
) : SuggestionRecordRepository {

    private val records get() = store.suggestionRecords

    private val all: Flow<List<SuggestionRecord>> = records.values.map { list -> list.map(SuggestionRecord::withSortedCandidates) }

    override fun observeLatestBatch(): Flow<List<SuggestionRecord>> = all.map(::latestBatch)

    override fun observeHistory(): Flow<List<SuggestionRecord>> = all.map { list ->
        list.sortedWith(compareByDescending<SuggestionRecord> { it.suggestedAtEpochDay }.thenByDescending { it.batchEpochMillis }.thenBy { it.planIndex }.thenBy { it.id })
    }

    override fun observeRecent(kind: SuggestionKind, sinceEpochDay: Long): Flow<List<SuggestionRecord>> = all.map { list ->
        list.filter { it.kind == kind && it.suggestedAtEpochDay >= sinceEpochDay }
            .sortedWith(compareByDescending<SuggestionRecord> { it.suggestedAtEpochDay }.thenByDescending { it.batchEpochMillis }.thenByDescending { it.id })
    }

    override suspend fun hasRecordedToday(sellIsin: String, buyIsin: String, epochDay: Long, kind: SuggestionKind): Boolean = records.all().any { (_, record) ->
        record.sellIsin == sellIsin && record.buyIsin == buyIsin && record.suggestedAtEpochDay == epochDay && record.kind == kind
    }

    override suspend fun record(record: SuggestionRecord) {
        store.locked {
            val taken = records.all().mapTo(mutableSetOf()) { it.id }
            records.upsert(record.withId(idFor(record, taken)))
        }
    }

    override suspend fun commitBatch(moves: List<SuggestionRecordRepository.BatchMove>, records: List<SuggestionRecord>) {
        store.locked {
            val stored = this.records.all().associate { it.id to it.value }
            val taken = stored.keys.toMutableSet()
            // En rad som hunnit försvinna (gallring, återställning) flyttas inte – och återuppstår inte.
            val moved = moves.mapNotNull { move ->
                stored[LongIds.text(move.id)]?.copy(
                    batchEpochMillis = move.batchEpochMillis,
                    planIndex = move.planIndex,
                    switchValueKr = move.switchValueKr,
                    candidates = move.candidates
                )?.withId(move.id)
            }
            val added = records.map { it.withId(idFor(it, taken)) }
            // Atomärt (en batch upp till 500 dokument): en avbruten skrivning lämnar aldrig en körning utan sitt steg 0.
            this.records.batch(upserts = moved + added)
        }
    }

    override fun observeByIds(ids: Set<Long>): Flow<List<SuggestionRecord>> = if (ids.isEmpty()) flowOf(emptyList()) else all.map { list -> list.filter { it.id in ids } }

    override fun observeLatestPlanRecordsFor(pairs: Set<Pair<String, String>>): Flow<List<SuggestionRecord>> = if (pairs.isEmpty()) {
        flowOf(emptyList())
    } else {
        all.map { list -> SuggestionRecordRepository.latestPlanRecordPerPair(list).filter { (it.sellIsin to it.buyIsin) in pairs } }
    }

    override suspend fun setFollowed(id: Long, followed: Boolean) {
        if (!SafeIds.isSafe(id)) return
        store.locked {
            val stored = records.get(LongIds.text(id)) ?: return@locked
            records.update(stored, stored.copy(followed = followed))
        }
    }

    override suspend fun prune(today: LocalDate) {
        val cutoff = today.toEpochDay() - SuggestionRecordRepository.RETENTION_DAYS
        store.locked {
            records.batch(deletes = records.all().filter { it.value.suggestedAtEpochDay < cutoff }.map { it.id })
        }
    }

    /**
     * Id:t för en ny rad: radens eget om det är säkert och ledigt, annars ett nytt. En ny rad skriver aldrig över en
     * befintlig (Room avvisade id-krocken); [taken] fylls på, så att två rader i samma skrivning inte får samma.
     */
    private fun idFor(record: SuggestionRecord, taken: MutableSet<String>): Long {
        val id = record.id.takeIf { SafeIds.isSafe(it) && LongIds.text(it) !in taken } ?: SafeIds.newLongId(taken = { LongIds.text(it) in taken })
        taken += LongIds.text(id)
        return id
    }
}

/** Förslaget med [id], kandidaterna knutna till det (deras egna Room-radid lagras inte, `SuggestionRecordCodec`). */
private fun SuggestionRecord.withId(id: Long): SuggestionRecord = copy(id = id, candidates = candidates.map { it.copy(id = 0, recordId = id) })

/** Kandidaterna i visningsordning ([SuggestionCandidate.position]), som Room-relationen gav dem. */
private fun SuggestionRecord.withSortedCandidates(): SuggestionRecord = copy(candidates = candidates.sortedBy { it.position })

/**
 * Den senast inspelade **körningen** av riskplanen – senaste dygnet, och inom det den senaste körningen – i planordning.
 * `kind = RISK_PLAN` gäller alla tre urvalen (issue #91): annars väljs dygn och körning ur avgiftsskanningens rader, och
 * Hem visar ett avgiftsbyte som "1. Sälj X → Köp Y" i en plan det aldrig ingick i.
 */
internal fun latestBatch(records: List<SuggestionRecord>): List<SuggestionRecord> {
    val plan = records.filter { it.kind == SuggestionKind.RISK_PLAN }
    val day = plan.maxOfOrNull { it.suggestedAtEpochDay } ?: return emptyList()
    val batch = plan.filter { it.suggestedAtEpochDay == day }.maxOf { it.batchEpochMillis }
    return plan.filter { it.suggestedAtEpochDay == day && it.batchEpochMillis == batch }.sortedWith(compareBy({ it.planIndex }, { it.id }))
}
