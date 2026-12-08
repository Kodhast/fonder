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
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.SwitchWatchCandidateSource
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc

/**
 * Kontrakt för det pågående bytet (ANA-12, issue #114) — perioden mellan sälj och köp, med de
 * alternativ användaren bevakar under tiden. Se [SwitchWatch] för varför innehållet är genuin
 * användardata och ingår i backup-kontraktet (NFR-1).
 */
interface SwitchWatchRepository {

    /** De öppna bevakningarna, senast sålda först — Hems kort (HEM-11) och startgatorna. */
    fun observeOpen(): Flow<List<SwitchWatch>>

    /**
     * Bevakningar stängda på eller efter [epochDay], senast stängda först — Besluts sektion
     * "Avslutade och avstådda" (BYT-4) visar dem lika många dagar som bevakningstiden (SET-8).
     */
    fun observeClosedSince(epochDay: Long): Flow<List<SwitchWatch>>

    /** En enskild bevakning med sina kandidater, reaktivt. Null när den inte finns. */
    fun observe(id: Long): Flow<SwitchWatch?>

    /**
     * Bevakningar startade ur ett inspelat förslag (`sourceRecordId` satt), öppna som stängda —
     * Facit räknar ett genomfört förslags kronor på säljets likvid härifrån (SET-5, issue #317).
     */
    fun observeFromSuggestions(): Flow<List<SwitchWatch>>

    /** Hela historiken inklusive stängda — backup-kontraktets läsväg, ingen skärm läser den. */
    suspend fun getAll(): List<SwitchWatch>

    /** Sant om säljet (fond och dag) redan har en öppen bevakning, oavsett koppling — gaten för en bevakning ur ett förslag. */
    suspend fun hasOpenFor(sellIsin: String, soldAtEpochDay: Long): Boolean

    /**
     * Den öppna bevakning av säljfonden utan känd transaktion med **samma** säljdag som
     * [soldAtEpochDay] — äldst om flera, null om ingen; även en utgången som bakgrundskörningen
     * ännu inte stängt, anroparen avgör vad den betyder. Se [linkSellTransaction].
     */
    suspend fun findOpenWithoutTransactionFor(sellIsin: String, soldAtEpochDay: Long): SwitchWatch?

    /**
     * Kopplar en bevakning utan känd transaktion till säljtransaktionen (BYT-1) och sätter
     * likviden ur den. En bevakning startad ur ett förslag samma dag som säljet blir därmed
     * säljets bevakning i stället för att säljet får en andra. Utan [soldAtEpochDay] rörs varken
     * säljdagen eller kandidaternas nollpunkt.
     *
     * Med [soldAtEpochDay] (en annan dag än bevakningens — efter att användaren tillfrågats,
     * issue #144) flyttas säljdagen dit och kandidaternas nollpunkt nollas i samma
     * skrivning: nollpunkten är ankrad på den gamla dagen och mäter annars en utveckling
     * från fel dag. Kandidaterna själva — även de manuellt tillagda — ligger kvar. Är dagen
     * densamma som bevakningens rörs ingen nollpunkt.
     *
     * Med [sourceRecordId] tar en bevakning **utan** förslag över planraden (och [targetLevel])
     * när den kopplas — säljet var för raden, och bevakningen ska bli radens pågående byte (BYT-1).
     * En bevakning som redan har ett förslag rörs inte. En stängd bevakning kopplas aldrig.
     *
     * @return sant när länken skrevs nu; falskt när bevakningen redan var kopplad, stängd eller inte finns.
     */
    suspend fun linkSellTransaction(
        watchId: Long,
        transactionId: Long,
        proceedsKr: Double,
        soldAtEpochDay: Long? = null,
        sourceRecordId: Long? = null,
        targetLevel: Int? = null
    ): Boolean

    /**
     * Fyller i [SwitchWatch.targetLevel] i efterhand för en bevakning som startades utan känd
     * nivå (ANA-13, issue #149) — skriver bara när nivån saknas, en befintlig nivå rörs aldrig.
     *
     * @return sant när nivån skrevs nu; falskt när den redan fanns eller bevakningen inte finns.
     */
    suspend fun fillMissingTargetLevel(watchId: Long, targetLevel: Int): Boolean

    /**
     * Användarens val av målnivå på skärmen (ANA-13, issue #150). I **en** skrivning:
     * nivån skrivs och appens förslag ([SwitchWatchCandidateSource.AUTO]) tas bort — de hörde till
     * den gamla nivån — medan de handplockade ligger kvar. Anroparen fyller sedan på med förslag på
     * den nya nivån ([addAutoCandidates]). Bara en öppen bevakning, och bara när nivån faktiskt ändras.
     *
     * @return sant när nivån ändrades nu; falskt när den redan var den, bevakningen är stängd eller inte finns.
     */
    suspend fun setTargetLevel(watchId: Long, targetLevel: Int): Boolean

    /** Filtret "bara indexfonder" ([SwitchWatch.indexOnly], issue #150) — samma flöde och villkor som [setTargetLevel]. */
    suspend fun setIndexOnly(watchId: Long, indexOnly: Boolean): Boolean

    /** Sant om säljtransaktionen redan har en öppen bevakning (BYT-1) — en bevakning per sälj, oavsett startväg. */
    suspend fun hasOpenForTransaction(sellTransactionId: Long): Boolean

    /**
     * Sant om transaktionen är sälj- eller köptransaktion i någon bevakning, öppen eller stängd
     * (TRX-10, issue #312) — en sådan transaktions datum går inte att ändra: säljdagen är
     * kandidaternas nollpunkt och köpdagen bevakningens stängningsdag.
     */
    suspend fun isLinkedToTransaction(transactionId: Long): Boolean

    /** Startar en bevakning och returnerar dess id. Kandidaterna i [watch] skrivs med. */
    suspend fun start(watch: SwitchWatch): Long

    /**
     * Lägger till kandidater sist i listan. Överskjutande rader utöver
     * [SwitchWatchCalc.MAX_CANDIDATES] avvisas — taket är inte kosmetiskt: varje kandidat
     * kostar ett historikanrop mot en odokumenterad källa (TP-14) varje gång skärmen öppnas.
     *
     * @return antalet kandidater som faktiskt lades till.
     */
    suspend fun addCandidates(watchId: Long, candidates: List<SwitchWatchCandidate>): Int

    /**
     * Som [addCandidates], för appens förslag hämtade för [targetLevel] och [indexOnly] — skrivs
     * **bara** om bevakningen fortfarande är öppen med just den nivån och det filtret, prövat i samma
     * skrivning som insättningen. Ett svar på en sökning som hann bli inaktuell (användaren
     * bytte nivå medan källan svarade) läggs alltså aldrig till på fel nivå (issue #150).
     *
     * @return antalet kandidater som faktiskt lades till; 0 när valet ändrats under tiden.
     */
    suspend fun addAutoCandidates(watchId: Long, targetLevel: Int, indexOnly: Boolean, candidates: List<SwitchWatchCandidate>): Int

    /**
     * Tar bort kandidaten [isin] ur bevakningen [watchId]. En kandidat identifieras med sitt ISIN inom bevakningen – en
     * bevakning har aldrig samma fond två gånger ([addCandidates]) – eftersom kandidaterna saknar egna id:n i Firestore.
     */
    suspend fun removeCandidate(watchId: Long, isin: String)

    /** Ankrar kandidatens nollpunkt en gång, se [SwitchWatchCandidate.navAtStart]. Kandidaten identifieras som i [removeCandidate]. */
    suspend fun setNavAtStart(watchId: Long, isin: String, nav: Double, epochDay: Long)

    /**
     * Stänger bevakningen. [boughtIsin] och [buyTransactionId] bara vid
     * [SwitchWatchCloseReason.KOPT] — de andra avsluten vet per definition inte vad som köptes,
     * och att skriva ett ISIN eller en transaktion där hade påstått ett köp som aldrig gjordes.
     *
     * @return sant när **det här** anropet stängde den; falskt när den redan var stängd eller
     *   inte finns. Ett andra avslut skriver aldrig över det första.
     */
    suspend fun close(
        watchId: Long,
        reason: SwitchWatchCloseReason,
        today: LocalDate,
        boughtIsin: String? = null,
        buyTransactionId: Long? = null
    ): Boolean

    /** Nollar [SwitchWatch.sellTransactionId]/[SwitchWatch.buyTransactionId] som pekar på en borttagen transaktion (TRX-2). */
    suspend fun clearTransactionLinks(transactionId: Long)

    /**
     * Stänger öppna bevakningar som passerat bevakningstiden [ttlDays] (SET-8) som
     * [SwitchWatchCloseReason.UTGANGEN] — de raderas aldrig. Ett fondbyte tar dagar, inte
     * veckor; en bevakning som legat orörd längre än så beskriver ett läge som inte finns
     * längre (samma princip som `SwitchPlanCalc.PLAN_TTL_DAYS`).
     *
     * @return antalet stängda bevakningar.
     */
    suspend fun expireStale(today: LocalDate, ttlDays: Long): Int

    /** Ersätter hela innehållet — återställningens skrivväg (SET-6), aldrig en sammanslagning. */
    suspend fun replaceAll(watches: List<SwitchWatch>)
}

/**
 * Det pågående bytet i Firestore (ADR-002, #341 steg C) – samlingen `switchWatches`, kandidaterna inbäddade i sin
 * bevakning. Varje ändring läser bevakningen ur cachen och skriver de fält som ändrats, under [FonderStore.locked]: det
 * som i Room var en villkorad `UPDATE … WHERE` (stäng bara en öppen, koppla bara en okopplad) prövas här på den lästa
 * bevakningen, och låset gör att ingen annan skrivning i appen kommer emellan (ADR-002 punkt 3b).
 */
@Singleton
class FirestoreSwitchWatchRepository @Inject constructor(
    private val store: FonderStore
) : SwitchWatchRepository {

    private val watches get() = store.switchWatches

    /** Alla bevakningar, kandidaterna i visningsordning. */
    private val all: Flow<List<SwitchWatch>> = watches.values.map { list -> list.map(SwitchWatch::withSortedCandidates) }

    override fun observeOpen(): Flow<List<SwitchWatch>> = all.map { list ->
        list.filter { it.isOpen }.sortedWith(compareByDescending<SwitchWatch> { it.soldAtEpochDay }.thenByDescending { it.id })
    }

    override fun observeClosedSince(epochDay: Long): Flow<List<SwitchWatch>> = all.map { list ->
        list.filter { (it.closedAtEpochDay ?: return@filter false) >= epochDay }
            .sortedWith(compareByDescending<SwitchWatch> { it.closedAtEpochDay }.thenByDescending { it.id })
    }

    override fun observe(id: Long): Flow<SwitchWatch?> = if (SafeIds.isSafe(id)) watches.observe(LongIds.text(id)).map { it?.withSortedCandidates() } else flowOf(null)

    override fun observeFromSuggestions(): Flow<List<SwitchWatch>> = all.map { list -> list.filter { it.sourceRecordId != null }.sortedBy { it.id } }

    override suspend fun getAll(): List<SwitchWatch> = stored().sortedBy { it.id }

    override suspend fun hasOpenFor(sellIsin: String, soldAtEpochDay: Long): Boolean = stored().any { it.isOpen && it.sellIsin == sellIsin && it.soldAtEpochDay == soldAtEpochDay }

    override suspend fun findOpenWithoutTransactionFor(sellIsin: String, soldAtEpochDay: Long): SwitchWatch? = stored()
        .filter { it.isOpen && it.sellIsin == sellIsin && it.soldAtEpochDay == soldAtEpochDay && it.sellTransactionId == null }
        .minByOrNull { it.id }

    override suspend fun linkSellTransaction(
        watchId: Long,
        transactionId: Long,
        proceedsKr: Double,
        soldAtEpochDay: Long?,
        sourceRecordId: Long?,
        targetLevel: Int?
    ): Boolean = modify(watchId) { current ->
        // Aldrig över en befintlig länk, och aldrig en stängd bevakning – den har ett avslut.
        if (current.sellTransactionId != null || !current.isOpen) return@modify null
        var linked = current.copy(sellTransactionId = transactionId, proceedsKr = proceedsKr)
        if (soldAtEpochDay != null && soldAtEpochDay != current.soldAtEpochDay) {
            // Länk, dag och nollpunkt i **en** skrivning: en flyttad dag med gamla nollpunkter kvar hade mätt
            // kandidaterna från fel dag tills nästa hämtning råkade skriva om dem (issue #144).
            linked = linked.copy(
                soldAtEpochDay = soldAtEpochDay,
                candidates = linked.candidates.map { it.copy(navAtStart = null, navAtStartEpochDay = null) }
            )
        }
        // En bevakning utan förslag tar över planraden den kopplades för (BYT-1); en ur ett annat förslag skrivs aldrig om.
        if (sourceRecordId != null && targetLevel != null && current.sourceRecordId == null) {
            linked = linked.copy(sourceRecordId = sourceRecordId, targetLevel = targetLevel)
        }
        linked
    }

    override suspend fun hasOpenForTransaction(sellTransactionId: Long): Boolean = stored().any { it.isOpen && it.sellTransactionId == sellTransactionId }

    override suspend fun isLinkedToTransaction(transactionId: Long): Boolean = stored().any { it.sellTransactionId == transactionId || it.buyTransactionId == transactionId }

    override suspend fun fillMissingTargetLevel(watchId: Long, targetLevel: Int): Boolean = modify(watchId) { current ->
        current.takeIf { it.targetLevel == null }?.copy(targetLevel = targetLevel)
    }

    override suspend fun start(watch: SwitchWatch): Long = store.locked {
        val id = watches.newLongId()
        val candidates = watch.candidates
            .take(SwitchWatchCalc.MAX_CANDIDATES)
            .mapIndexed { index, candidate -> candidate.copy(id = 0, watchId = id, position = index) }
        // Bevakningen och dess kandidater i **ett** dokument: en avbruten start kan inte lämna en tom bevakning.
        watches.upsert(watch.copy(id = id, candidates = candidates))
        id
    }

    override suspend fun setTargetLevel(watchId: Long, targetLevel: Int): Boolean = changeSelection(watchId) { current ->
        current.takeIf { it.targetLevel != targetLevel }?.copy(targetLevel = targetLevel)
    }

    override suspend fun setIndexOnly(watchId: Long, indexOnly: Boolean): Boolean = changeSelection(watchId) { current ->
        current.takeIf { it.indexOnly != indexOnly }?.copy(indexOnly = indexOnly)
    }

    /**
     * Valet och borttagningen av appens förslag i **en** skrivning – aldrig en ny nivå med den gamlas förslag kvar. Bara
     * en öppen bevakning. "Inte manuell" i stället för "AUTO", så att en okänd källa också räknas som appens.
     */
    private suspend fun changeSelection(watchId: Long, choose: (SwitchWatch) -> SwitchWatch?): Boolean = modify(watchId) { current ->
        if (!current.isOpen) return@modify null
        choose(current)?.let { chosen -> chosen.copy(candidates = chosen.candidates.filter { it.source == SwitchWatchCandidateSource.MANUELL }) }
    }

    override suspend fun addCandidates(watchId: Long, candidates: List<SwitchWatchCandidate>): Int {
        if (candidates.isEmpty()) return 0
        return addWithinCap(watchId, candidates) { true }
    }

    override suspend fun addAutoCandidates(watchId: Long, targetLevel: Int, indexOnly: Boolean, candidates: List<SwitchWatchCandidate>): Int {
        if (candidates.isEmpty()) return 0
        // Prövat på den lästa bevakningen under låset: ett svar som hann bli inaktuellt läggs aldrig till på fel nivå (#150).
        return addWithinCap(watchId, candidates) { it.isOpen && it.targetLevel == targetLevel && it.indexOnly == indexOnly }
    }

    /** Lägger [candidates] sist under taket, utan dubbletter och utan säljfonden, när [stillValid] godtar bevakningen. */
    private suspend fun addWithinCap(watchId: Long, candidates: List<SwitchWatchCandidate>, stillValid: (SwitchWatch) -> Boolean): Int = store.locked {
        val existing = read(watchId)?.takeIf(stillValid) ?: return@locked 0
        val room = SwitchWatchCalc.MAX_CANDIDATES - existing.candidates.size
        if (room <= 0) return@locked 0
        val alreadyWatched = existing.candidates.mapTo(mutableSetOf()) { it.isin }
        val nextPosition = (existing.candidates.maxOfOrNull { it.position } ?: -1) + 1
        val toAdd = candidates
            .filterNot { it.isin in alreadyWatched || it.isin == existing.sellIsin }
            .distinctBy { it.isin }
            .take(room)
            .mapIndexed { index, candidate -> candidate.copy(id = 0, watchId = existing.id, position = nextPosition + index) }
        if (toAdd.isNotEmpty()) watches.update(existing, existing.copy(candidates = existing.candidates + toAdd))
        toAdd.size
    }

    override suspend fun removeCandidate(watchId: Long, isin: String) {
        modify(watchId) { current ->
            current.takeIf { watch -> watch.candidates.any { it.isin == isin } }?.copy(candidates = current.candidates.filterNot { it.isin == isin })
        }
    }

    override suspend fun setNavAtStart(watchId: Long, isin: String, nav: Double, epochDay: Long) {
        modify(watchId) { current ->
            current.takeIf { watch -> watch.candidates.any { it.isin == isin } }?.copy(
                candidates = current.candidates.map { if (it.isin == isin) it.copy(navAtStart = nav, navAtStartEpochDay = epochDay) else it }
            )
        }
    }

    override suspend fun close(
        watchId: Long,
        reason: SwitchWatchCloseReason,
        today: LocalDate,
        boughtIsin: String?,
        buyTransactionId: Long?
    ): Boolean = modify(watchId) { current -> current.closedAs(reason, today, boughtIsin, buyTransactionId) }

    override suspend fun clearTransactionLinks(transactionId: Long) {
        store.locked { clearWatchLinks(store, transactionId) }
    }

    override suspend fun expireStale(today: LocalDate, ttlDays: Long): Int = store.locked {
        val stale = stored().filter { it.isOpen && SwitchWatchCalc.isExpired(it, today, ttlDays) }
        stale.forEach { watch -> watch.closedAs(SwitchWatchCloseReason.UTGANGEN, today)?.let { watches.update(watch, it) } }
        stale.size
    }

    override suspend fun replaceAll(watches: List<SwitchWatch>) {
        store.locked { replaceSwitchWatches(store, watches) }
    }

    /** Bevakningarna ur cachen, inför ett beslut eller en skrivning. */
    private suspend fun stored(): List<SwitchWatch> = watches.all().map { it.value.withSortedCandidates() }

    private suspend fun read(watchId: Long): SwitchWatch? = if (SafeIds.isSafe(watchId)) watches.get(LongIds.text(watchId))?.withSortedCandidates() else null

    /**
     * Läser bevakningen [watchId], ger den till [change] och skriver resultatet under låset – `null` från [change] (eller
     * en bevakning som inte finns) betyder ingen ändring. Sant när något skrevs.
     */
    private suspend fun modify(watchId: Long, change: (SwitchWatch) -> SwitchWatch?): Boolean = store.locked {
        val current = read(watchId) ?: return@locked false
        val changed = change(current)?.takeIf { it != current } ?: return@locked false
        watches.update(current, changed)
        true
    }
}

/** Kandidaterna i visningsordning ([SwitchWatchCandidate.position]), som Room-relationen gav dem. */
private fun SwitchWatch.withSortedCandidates(): SwitchWatch = copy(candidates = candidates.sortedBy { it.position })

/**
 * Den stängda bevakningen, eller `null` när den redan är stängd – ett andra avslut skriver aldrig över det första.
 * [boughtIsin] och [buyTransactionId] bara vid [SwitchWatchCloseReason.KOPT].
 */
private fun SwitchWatch.closedAs(reason: SwitchWatchCloseReason, today: LocalDate, boughtIsin: String? = null, buyTransactionId: Long? = null): SwitchWatch? {
    if (!isOpen) return null
    val bought = reason == SwitchWatchCloseReason.KOPT
    return copy(
        closedAtEpochDay = today.toEpochDay(),
        boughtIsin = if (bought) boughtIsin else null,
        closeReason = reason,
        buyTransactionId = if (bought) buyTransactionId else null
    )
}

/**
 * Ersätter alla bevakningar med [watches] – återställningens skrivväg (SET-6), aldrig en sammanslagning
 * ([SharedCollection.replaceAll]). Anroparen håller låset.
 */
internal suspend fun replaceSwitchWatches(store: FonderStore, watches: List<SwitchWatch>) {
    store.switchWatches.replaceAll(withSafeIds(watches))
}

/**
 * [watches] med id:n som går att skriva: id:n bevaras, en bevakning utan giltigt id får ett nytt (som Room gav en rad
 * med id 0), och kandidaterna knyts till det id bevakningen faktiskt fick.
 */
internal fun withSafeIds(watches: List<SwitchWatch>): List<SwitchWatch> {
    val taken = watches.mapNotNullTo(mutableSetOf()) { it.id.takeIf(SafeIds::isSafe) }
    return watches.map { watch ->
        val id = watch.id.takeIf(SafeIds::isSafe) ?: SafeIds.newLongId(taken = { it in taken }).also { taken += it }
        watch.copy(id = id, candidates = watch.candidates.map { it.copy(id = 0, watchId = id) })
    }
}

/**
 * Nollar länkarna till transaktionen [transactionId] i varje bevakning som har den (TRX-2): en bevakning ska aldrig peka
 * på en transaktion som inte finns, och den rörs inte i övrigt. Anroparen håller låset.
 */
internal suspend fun clearWatchLinks(store: FonderStore, transactionId: Long) {
    store.switchWatches.all().map { it.value }
        .filter { it.sellTransactionId == transactionId || it.buyTransactionId == transactionId }
        .forEach { watch -> store.switchWatches.update(watch, watch.withoutTransactionLinks(transactionId)) }
}
