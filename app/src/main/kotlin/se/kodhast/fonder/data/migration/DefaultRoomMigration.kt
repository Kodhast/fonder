package se.kodhast.fonder.data.migration

import android.util.Log
import java.io.IOException
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import se.kodhast.db.data.CallBrake
import se.kodhast.db.data.DataError
import se.kodhast.db.data.RawDocumentWriter
import se.kodhast.db.data.RawDocuments
import se.kodhast.db.data.UserDirectory
import se.kodhast.db.data.UserScope
import se.kodhast.db.firestore.firestoreError
import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.RawDocument
import se.kodhast.db.schema.SchemaPolicy
import se.kodhast.fonder.BuildConfig
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.data.firestore.FonderDb
import se.kodhast.fonder.data.firestore.UserData
import se.kodhast.fonder.data.firestore.UserDocument
import se.kodhast.fonder.data.firestore.documents
import se.kodhast.fonder.data.firestore.violations
import se.kodhast.fonder.data.migration.MigrationState.Reason
import se.kodhast.fonder.data.repository.BackupPayload
import se.kodhast.fonder.data.repository.BackupSerializer
import se.kodhast.fonder.data.repository.LegacyUserData
import se.kodhast.fonder.data.repository.toUserData
import se.kodhast.fonder.di.ApplicationScope
import se.kodhast.fonder.domain.model.ThemeMode

/**
 * Servern som flytten läser och skriver: alltid mot servern, aldrig ur cachen ([RawDocuments], [RawDocumentWriter]
 * väntar på serverns kvitto), med flyttens egen spärr (`CallBrake.Limits.BULK`, `MigrationServerModule`) så att en
 * stor flytt aldrig löser ut appens. Ett objekt, så att instrumenttesterna byter alla tre på en gång.
 */
class MigrationServer(
    val documents: RawDocuments,
    val writer: RawDocumentWriter,
    val directory: UserDirectory,
    /** Flyttens egen spärr; "Försök igen" öppnar den igen, så att en utlöst spärr inte står kvar tills appen startas om. */
    val brake: CallBrake? = null
)

/**
 * Engångsflytten av användardatan från Room och DataStore till Firestore (ADR-002 beslut 7, #341 steg D), för den
 * inloggade användaren ([UserScope.uid]) – en kontroll per inloggning, flytten på användarens begäran ([start]).
 *
 * **Kontrollen** (varje gång användaren byts):
 * 1. Har den här telefonen redan flyttat sin Room-data, till något konto ([PreferencesRepository.roomMigrationUid]),
 *    behövs inget: Room flyttas en gång per telefon, och ett annat konto börjar tomt.
 * 2. Är Room och de gamla valen tomma (ny installation) behövs inget, och appen öppnas direkt. I bakgrunden får kontot
 *    markören `roomMigration` med antalen 0 om det saknar den ([claimEmptyAccount]), så att en gammal telefon som loggar
 *    in senare inte blandar in sin Room-data; den lokala markören sätts först när serverns markör finns.
 * 3. Annars läses `users/{uid}` från servern. Bär det redan markören `roomMigration` är flytten gjord från en annan
 *    telefon: kontot skrivs **aldrig** över (kan gå sönder #5); den här telefonens data sparas som kopia i Hämtade filer
 *    och [Reason.ACCOUNT_HAS_DATA] säger det (går kopian inte att spara: [Reason.COPY_FAILED], och kontrollen kan göras
 *    om). Utan
 *    markör: [MigrationState.Needed]. Offline: [MigrationState.Failed] med [Reason.OFFLINE] – Room-datan visas aldrig
 *    som om den vore aktuell (kan gå sönder #4). Ett fel i kontrollen görs om av bakgrundskörningen ([recheck]).
 *
 * **Flytten** ([start], [retry]): (a) kopian i Hämtade filer (`Fonder-kopia-<datum>.json`, [BackupSerializer]), läst
 * tillbaka och jämförd byte för byte – ingen kopia, ingen skrivning; (b) varje dokument prövas mot rules, markören på
 * servern läses igen (en annan telefon kan ha flyttat under tiden) och varje sökväg som ska skrivas läses: har kontot
 * redan ett annat dokument där skrivs ingenting ([Reason.ACCOUNT_HAS_DATA]; [finish] öppnar då appen utan flytt).
 * Sedan skrivs allt med merge i batchar om högst 500 med serverns kvitto ([MigrationState.Running] efter varje);
 * (c) allt läses tillbaka från servern och jämförs med det skrivna, dokument för dokument och per samling; (d)
 * `users/{uid}` säkerställs och markören `roomMigration` skrivs sist; (e) den lokala markören sätts. Dokument-id:t är
 * Room-id:t, så en avbruten flytt (nät, appen dödas) görs om från början utan dubbletter (kan gå sönder #1). Varje ny
 * körning sparar en ny kopia – enklast och säkert, och en kopia för mycket kostar inget.
 *
 * Room-tabellerna och DataStore-nycklarna raderas inte (steg F). Loggarna nämner bara antal och feltyp, aldrig innehåll.
 */
@Singleton
class DefaultRoomMigration internal constructor(
    private val userScope: UserScope,
    private val local: LegacyUserData,
    private val preferences: PreferencesRepository,
    private val server: MigrationServer,
    private val copies: CopyFileStore,
    private val scope: CoroutineScope,
    private val appVersion: String,
    private val clock: Clock,
    private val zone: ZoneId
) : RoomMigration {

    @Inject
    constructor(
        userScope: UserScope,
        local: LegacyUserData,
        preferences: PreferencesRepository,
        server: MigrationServer,
        copies: CopyFileStore,
        @ApplicationScope scope: CoroutineScope
    ) : this(userScope, local, preferences, server, copies, scope, BuildConfig.VERSION_NAME, Clock.System, ZoneId.systemDefault())

    private val mutableState = MutableStateFlow<MigrationState>(MigrationState.Checking)
    override val state: StateFlow<MigrationState> = mutableState.asStateFlow()

    private val lock = Any()

    /** Användaren som kontrollen och flytten gäller just nu. */
    private var uid: String? = null

    /** Kontrollen eller flytten som pågår (eller senast gjordes) för [uid]. */
    private var work: Job? = null

    /** Om [work] är flytten och inte kontrollen – ett fel där görs om som en flytt ([retry]). */
    private var workIsRun = false

    /** Om kopian sparats i den körning som pågår (eller senast gjordes) – det som ett oväntat fel rapporterar. */
    @Volatile private var copySaved = false

    init {
        scope.launch { userScope.uid.collect(::follow) }
    }

    override fun start() {
        synchronized(lock) {
            val id = uid ?: return
            val needed = mutableState.value as? MigrationState.Needed ?: return
            if (work?.isActive == true) return
            // Direkt, så att skärmen visar att flytten börjat och ett andra tryck inte startar en till.
            mutableState.value = MigrationState.Running(needed.counts, written = 0)
            launch(id, isRun = true) { run(id) }
        }
    }

    override fun retry() {
        synchronized(lock) {
            val id = uid ?: return
            val failed = mutableState.value as? MigrationState.Failed ?: return
            if (work?.isActive == true) return
            // Ett uttryckligt nytt försök: flyttens spärr (BULK) får räkna från noll igen.
            server.brake?.reset()
            if (workIsRun) {
                mutableState.value = MigrationState.Running(failed.counts ?: MigrationCounts(), written = 0)
                launch(id, isRun = true) { run(id) }
            } else {
                mutableState.value = MigrationState.Checking
                launch(id, isRun = false) { check(id) }
            }
        }
    }

    override fun finish() {
        synchronized(lock) {
            val current = mutableState.value
            if (current is MigrationState.Done) mutableState.value = MigrationState.NotNeeded
            // Kontot har redan annan data: appen öppnas utan flytt. Telefonens data finns i kopian, och den lokala markören
            // gör att den här telefonen inte frågar igen (Room flyttas en gång per telefon).
            // Skärmen lämnas direkt; går markören inte att spara visas frågan igen vid nästa start, och inget har skrivits.
            if (current is MigrationState.Failed && current.reason == Reason.ACCOUNT_HAS_DATA && work?.isActive != true) {
                val id = uid ?: return
                mutableState.value = MigrationState.NotNeeded
                work = scope.launch {
                    try {
                        preferences.setRoomMigrationUid(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Den lokala markören gick inte att spara: ${e::class.simpleName}")
                    }
                }
            }
        }
    }

    override fun recheck() {
        synchronized(lock) {
            val id = uid ?: return
            val failed = mutableState.value as? MigrationState.Failed ?: return
            // Väntar på användaren ("Öppna Fonder utan att flytta"): en ny kontroll hade bara sparat en kopia till.
            if (failed.reason == Reason.ACCOUNT_HAS_DATA || workIsRun || work?.isActive == true) return
            mutableState.value = MigrationState.Checking
            launch(id, isRun = false) { check(id) }
        }
    }

    /** En ny användare (eller utloggning): det som pågick för den förra avbryts, och kontrollen börjar om. */
    private fun follow(newUid: String?) {
        synchronized(lock) {
            work?.cancel()
            work = null
            uid = newUid
            mutableState.value = MigrationState.Checking
            if (newUid != null) launch(newUid, isRun = false) { check(newUid) }
        }
    }

    /**
     * Kör kontrollen eller flytten för [id]. Ett fel som inget steg väntat sig (t.ex. DataStore) lämnar aldrig skärmen
     * på "Kontrollerar" eller "Flyttar": det blir ett [MigrationState.Failed] som går att försöka igen. Anroparen håller
     * [lock].
     */
    private fun launch(id: String, isRun: Boolean, block: suspend () -> Unit) {
        workIsRun = isRun
        copySaved = false
        work = scope.launch {
            try {
                block()
            } catch (e: Stop) {
                publish(id, e.failure)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Flytten stannade oväntat: ${e::class.simpleName}")
                val running = mutableState.value as? MigrationState.Running
                publish(id, MigrationState.Failed(Reason.FAILED, running?.counts, running?.written ?: 0, copySaved = copySaved))
            }
        }
    }

    /** Sätter [state] om [id] fortfarande är den inloggade användaren – ett avbrutet jobb för en annan skriver aldrig. */
    private fun publish(id: String, state: MigrationState) {
        synchronized(lock) {
            if (uid == id) mutableState.value = state
        }
    }

    private suspend fun check(id: String) {
        if (preferences.roomMigrationUid() != null) return publish(id, MigrationState.NotNeeded)
        val payload = step({ MigrationState.Failed(Reason.FAILED, null, 0, copySaved = false) }) { local.snapshot() }
        if (payload.isEmpty()) {
            publish(id, MigrationState.NotNeeded)
            return claimEmptyAccount(id)
        }
        val counts = countsOf(payload.toUserData())
        if (!hasServerMarker(id) { failure(it, counts, written = 0, copySaved = false) }) return publish(id, MigrationState.Needed(counts))

        // Flyttat från en annan telefon: kontot skrivs inte över, men den här telefonens data finns kvar i en kopia. Går
        // kopian inte att spara lämnas telefonen inte: utan lokal markör kan kontrollen (och kopian) göras om.
        step({ MigrationState.Failed(Reason.COPY_FAILED, counts, 0, copySaved = false) }) { saveCopy(payload) }
        movedElsewhere(counts)
    }

    /**
     * Kontot är redan flyttat från (eller märkt av) en annan telefon och kopian är sparad: ingenting skrivs, och
     * användaren får veta det ([Reason.ACCOUNT_HAS_DATA]) i stället för att telefonens data tyst bara hamnar i kopian.
     * Först [finish] sätter den lokala markören.
     */
    private fun movedElsewhere(counts: MigrationCounts): Nothing = throw Stop(MigrationState.Failed(Reason.ACCOUNT_HAS_DATA, counts, 0, copySaved = true))

    /**
     * En tom telefon (ny installation) märker kontot som flyttat (`roomMigration` med antalen 0), så att en gammal
     * telefon med Room-data som loggar in senare ser markören och inte blandar in sin data med det som skrivs här (bara
     * kopian sparas där). En befintlig markör skrivs aldrig över. Appen är redan öppen ([MigrationState.NotNeeded]):
     * ett fel (offline, rules) loggas utan innehåll, och utan lokal markör görs det om nästa gång kontrollen körs.
     */
    private suspend fun claimEmptyAccount(id: String) {
        try {
            val user = fromServer { server.documents.document(FonderDb.PATHS.user(id)) }
            if (user?.get(ROOM_MIGRATION_FIELD) == null) writeMarker(id, MigrationCounts())
            preferences.setRoomMigrationUid(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Markören för en tom telefon skrevs inte, görs om vid nästa kontroll: ${e::class.simpleName}")
        }
    }

    /** `users/{uid}` säkerställs och markören `roomMigration` med [counts] skrivs med merge. */
    private suspend fun writeMarker(id: String, counts: MigrationCounts) {
        server.directory.createIfMissing(id, mapOf(SchemaPolicy.FIELD to FonderDb.SCHEMA.currentVersion.toLong())).getOrThrow()
        server.writer.writeBatch(listOf(RawDocument(FonderDb.PATHS.user(id), roomMigrationMarker(counts, clock.now(), appVersion)))).getOrThrow()
    }

    /** Om `users/{uid}` på servern redan bär markören `roomMigration`. */
    private suspend fun hasServerMarker(id: String, onError: (Throwable) -> MigrationState.Failed): Boolean = step(onError) { fromServer { server.documents.document(FonderDb.PATHS.user(id)) } }?.get(ROOM_MIGRATION_FIELD) != null

    private suspend fun run(id: String) {
        val payload = step({ MigrationState.Failed(Reason.FAILED, null, 0, copySaved = false) }) { local.snapshot() }
        val data = payload.toUserData()
        val counts = countsOf(data)
        publish(id, MigrationState.Running(counts, written = 0))

        // (a) Kopian först: utan en kopia som gick att läsa tillbaka skrivs ingenting.
        val copy = step({ MigrationState.Failed(Reason.COPY_FAILED, counts, 0, copySaved = false) }) { saveCopy(payload) }
        copySaved = true

        // (b) Allt prövas innan något skrivs: ett dokument som rules inte släpper in hade annars stoppat flytten halvvägs.
        val documents = step({ MigrationState.Failed(Reason.FAILED, counts, 0, copySaved = true) }) { documentsOf(data) }
        val violations = documents.violations()
        if (violations.isNotEmpty()) {
            Log.w(TAG, "Flytten stoppades före första skrivningen: ${violations.size} brott mot rules i ${violations.distinct().take(MAX_LOGGED)}")
            throw Stop(MigrationState.Failed(Reason.FAILED, counts, 0, copySaved = true))
        }
        val raw = documents.map { RawDocument(FonderDb.PATHS.document(id, it.collection, it.id), it.doc) }

        // Precis före första skrivningen: har en annan telefon flyttat under tiden skrivs kontot inte över (kan gå sönder #5).
        if (hasServerMarker(id) { failure(it, counts, written = 0, copySaved = true) }) movedElsewhere(counts)

        // Kontot får inte ha annan data på de sökvägar som skrivs: merge hade blandat ihop den med telefonens (två
        // telefoner, eller en ny installation som redan använts). Samma dokument (en avbruten körning) går bra.
        val before = step({ failure(it, counts, written = 0, copySaved = true) }) { fromServer { server.documents.documents(raw.map { it.path }) } }
        val conflicts = documents.zip(raw).count { (document, rawDocument) -> before[rawDocument.path]?.let { !document.matches(it) } ?: false }
        if (conflicts > 0) {
            Log.w(TAG, "Flytten stoppades före första skrivningen: $conflicts dokument i kontot skiljer sig")
            throw Stop(MigrationState.Failed(Reason.ACCOUNT_HAS_DATA, counts, 0, copySaved = true))
        }

        var written = 0
        for (batch in raw.chunked(RawDocumentWriter.MAX_BATCH)) {
            step({ failure(it, counts, written, copySaved = true) }) { server.writer.writeBatch(batch).getOrThrow() }
            written += batch.size
            publish(id, MigrationState.Running(counts, written))
        }

        // (c) Läst tillbaka från servern, jämfört dokument för dokument.
        val stored = step({ failure(it, counts, written, copySaved = true) }) { fromServer { server.documents.documents(raw.map { it.path }) } }
        val verified = step({ MigrationState.Failed(Reason.VERIFY_FAILED, counts, written, copySaved = true) }) {
            verifiedCounts(documents.zip(raw) { document, rawDocument -> document to stored[rawDocument.path] })
        }
        if (verified != counts) {
            Log.w(TAG, "Flytten stämde inte vid läsningen tillbaka: ${verified.total} av ${counts.total}")
            throw Stop(MigrationState.Failed(Reason.VERIFY_FAILED, counts, written, copySaved = true))
        }

        // (d) Användardokumentet och markören sist: utan dem görs flytten om, aldrig hoppas över.
        step({ failure(it, counts, written, copySaved = true) }) { writeMarker(id, counts) }

        // (e) Klart på den här telefonen.
        preferences.setRoomMigrationUid(id)
        publish(id, MigrationState.Done(counts, verified, copy.name))
    }

    /** Kopian i Hämtade filer, läst tillbaka och jämförd byte för byte. */
    private suspend fun saveCopy(payload: BackupPayload): SavedCopy {
        val bytes = BackupSerializer.encode(payload).encodeToByteArray()
        val date = java.time.Instant.ofEpochMilli(clock.now().toEpochMilliseconds()).atZone(zone).toLocalDate()
        val copy = copies.save("$COPY_PREFIX$date.json", bytes)
        if (!copies.read(copy).contentEquals(bytes)) throw IOException("Kopian lästes inte tillbaka likadan")
        return copy
    }

    /** Läsning från servern med en tidsgräns: svarar den inte räknas det som offline. */
    private suspend fun <T> fromServer(block: suspend () -> T): T = try {
        withTimeout(SERVER_TIMEOUT) { block() }
    } catch (e: TimeoutCancellationException) {
        throw DataError.Offline
    }

    /** Kör [block]; ett fel (inte ett avbrott) stoppar kontrollen eller flytten med [onError] och loggas utan innehåll. */
    private suspend fun <T> step(onError: (Throwable) -> MigrationState.Failed, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Stop) {
        throw e
    } catch (e: Exception) {
        val failure = onError(e)
        Log.w(TAG, "Flytten stannade (${failure.reason}) efter ${failure.written} av ${failure.counts?.total ?: "?"}: ${e::class.simpleName}")
        throw Stop(failure)
    }

    /** Ett fel mot servern: offline (också en tidsgräns) eller allt annat (rules, spärren, kvoten). */
    private fun failure(error: Throwable, counts: MigrationCounts, written: Int, copySaved: Boolean) = MigrationState.Failed(
        reason = if (firestoreError(error) == DataError.Offline) Reason.OFFLINE else Reason.FAILED,
        counts = counts,
        written = written,
        copySaved = copySaved
    )

    /** Avbryter kontrollen eller flytten med [failure]. */
    private class Stop(val failure: MigrationState.Failed) : Exception()

    companion object {
        private const val TAG = "RoomMigration"

        /** Fältet i `users/{uid}` som säger att flytten är gjord (`isRoomMigration` i `firestore.rules`). */
        const val ROOM_MIGRATION_FIELD = "roomMigration"

        /** Kopians namn i Hämtade filer: `Fonder-kopia-<yyyy-MM-dd>.json`. */
        const val COPY_PREFIX = "Fonder-kopia-"

        /** Så länge väntar en läsning från servern innan den räknas som offline. */
        private val SERVER_TIMEOUT = 60.seconds

        /** Högst så många fält nämns i loggen när rules skulle neka. */
        private const val MAX_LOGGED = 10
    }
}

/** Om [this] är en tom säkerhetskopia: inga poster och inga val utöver förvalen (temat "Auto" är ett förval). */
internal fun BackupPayload.isEmpty(): Boolean = copy(exportedAtEpochMillis = 0) == BackupPayload(exportedAtEpochMillis = 0)

/** Om inga val är gjorda: då skrivs inget `settings/app`, så att ett konto med val inte får dem nollställda. */
private fun AppSettings.isUnset(): Boolean = copy(themeMode = themeMode?.takeUnless { it == ThemeMode.AUTO }) == AppSettings()

/** Dokumenten i [data]; `settings/app` bara när några val är gjorda ([isUnset]). */
private fun documentsOf(data: UserData): List<UserDocument> = data.documents(withSettings = !data.settings.isUnset())

/** Antal dokument per del i [data] – det som skrivs och det som ska läsas tillbaka. */
internal fun countsOf(data: UserData): MigrationCounts = MigrationCounts(
    funds = data.funds.size,
    transactions = data.transactions.size,
    switchWatches = data.switchWatches.size,
    suggestionRecords = data.suggestionRecords.size,
    suggestionDismissals = data.suggestionDismissals.size,
    settings = if (data.settings.isUnset()) 0 else 1
)

/**
 * Om [stored] (läst från servern) är samma dokument som [this] ska skriva: samma modell avkodad, inte samma format
 * (heltal som `Long`, okända fält). Ett dokument som inte går att avkoda är inte samma.
 */
private fun UserDocument.matches(stored: Doc): Boolean = runCatching { decode(stored) == decode(doc) }.getOrDefault(false)

/** Per samling: hur många av de skrivna dokumenten som finns på servern med samma innehåll (modellen, inte formatet). */
private fun verifiedCounts(pairs: List<Pair<UserDocument, Doc?>>): MigrationCounts {
    val matching = pairs.filter { (written, stored) -> stored != null && written.matches(stored) }
        .groupingBy { (written, _) -> written.collection }.eachCount()
    return MigrationCounts(
        funds = matching[FonderDb.FUNDS.name] ?: 0,
        transactions = matching[FonderDb.TRANSACTIONS.name] ?: 0,
        switchWatches = matching[FonderDb.SWITCH_WATCHES.name] ?: 0,
        suggestionRecords = matching[FonderDb.SUGGESTION_RECORDS.name] ?: 0,
        suggestionDismissals = matching[FonderDb.SUGGESTION_DISMISSALS.name] ?: 0,
        settings = matching[FonderDb.SETTINGS.name] ?: 0
    )
}

/**
 * Det som skrivs med merge i `users/{uid}` när flytten är klar: `roomMigration {completedAt, counts, appVersion}`, exakt
 * formen i `firestore.rules` (`isRoomMigration`, `isCounts`) – nycklarna i `counts` är samlingarnas namn.
 */
internal fun roomMigrationMarker(counts: MigrationCounts, completedAt: Instant, appVersion: String): Doc = mapOf(
    DefaultRoomMigration.ROOM_MIGRATION_FIELD to mapOf(
        "completedAt" to completedAt,
        "counts" to mapOf(
            FonderDb.FUNDS.name to counts.funds.toLong(),
            FonderDb.TRANSACTIONS.name to counts.transactions.toLong(),
            FonderDb.SWITCH_WATCHES.name to counts.switchWatches.toLong(),
            FonderDb.SUGGESTION_RECORDS.name to counts.suggestionRecords.toLong(),
            FonderDb.SUGGESTION_DISMISSALS.name to counts.suggestionDismissals.toLong(),
            FonderDb.SETTINGS.name to counts.settings.toLong()
        ),
        "appVersion" to appVersion
    )
)
