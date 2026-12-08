package se.kodhast.fonder.data.firestore

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import se.kodhast.db.data.CollectionSource
import se.kodhast.db.data.DataError
import se.kodhast.db.data.EntityCollection
import se.kodhast.db.data.FieldPath
import se.kodhast.db.data.UserScope
import se.kodhast.db.data.retryWithBackoff
import se.kodhast.db.data.updateChanged
import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.SafeIds
import se.kodhast.fonder.di.ApplicationScope

/**
 * En av Fonders samlingar som repositories använder den (ADR-002, #341 steg C).
 *
 * - **En lyssnare per samling** ([keyed]), delad av alla skärmar och repositories: urvalen som Room gjorde i SQL görs
 *   på listan i minnet (några tusen dokument), och spärren (`CallBrake`) räknar samlingen när lyssnaren startar – inte
 *   en gång per skärm eller per skrivning. Flödet emitterar inget när ingen är inloggad, och aldrig en tidigare
 *   användares lista.
 * - **Läsningar inför en skrivning** ([all], [get]) tar lyssnarens senaste lista, som också visar appens egna
 *   skrivningar direkt (offline först). Varje skrivning väntar tills lyssnaren visar den ([awaitShown]), så att nästa
 *   läs–ändra–skriv aldrig utgår från en lista utan förra ändringen. Utloggad: [DataError.NotSignedIn]; kan lyssnaren
 *   inte visa samlingen: felet som stängde den.
 * - **Skrivningar** kastar db-bibliotekets [DataError] när de inte kan göras; de läggs i cachen direkt och synkas sedan.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedCollection<T>(
    val collection: EntityCollection<Keyed<T>>,
    /** Samlingens namn och codec ur samlingstabellen ([FonderDb]). */
    val definition: FonderCollection<T>,
    private val userScope: UserScope,
    appScope: CoroutineScope
) {
    val codec: KeyedCodec<T> get() = definition.codec

    /**
     * Lyssnarens senaste svar, delat och märkt med användaren det gäller: [Shown.Loading] före första svaret, annars
     * listan eller felet som stängde lyssnaren; `null` utloggad. Ett tillfälligt fel görs om med backoff utan att synas;
     * ett bestående (spärren, rules) visas för alla som läser, och lyssnaren prövas igen efter [RETRY_MAX] – utlöst
     * spärr kostar då inget anrop, och öppnas den igen (banderollen) syns listan igen utan omstart av appen. När
     * lyssnaren stannat glöms svaret (`replayExpiration` 0), så att ingen läser en lista som kan vara inaktuell.
     */
    private val shared: Flow<Shown<T>?> = userScope.uid
        .flatMapLatest { uid ->
            if (uid == null) {
                flowOf(null)
            } else {
                var last: List<Keyed<T>>? = null
                collection.observe()
                    .retryWithBackoff(first = RETRY_FIRST, max = RETRY_MAX, retryOn = ::isTransient)
                    .map<List<Keyed<T>>, Shown<T>?> { list -> Shown.Loaded(uid, list).also { last = list } }
                    .retryWhen { error, _ ->
                        Log.w(TAG, "Lyssnaren på en samling stängdes", error)
                        emit(Shown.Failed(uid, error, last))
                        delay(RETRY_MAX)
                        true
                    }
                    .onStart { emit(Shown.Loading(uid)) }
            }
        }
        .shareIn(appScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS, replayExpirationMillis = 0), replay = 1)

    /**
     * Svaren för den användare som är inloggad nu. Ett svar för en annan användare (precis vid ett kontobyte, innan
     * lyssnaren startat om) släpps aldrig igenom – en ny användare ser aldrig den förras lista.
     */
    private val current: Flow<Shown<T>> = shared.filter { it != null && it.uid == userScope.uid.value }.map { it!! }

    /**
     * Dokumenten med sina id:n. Kastar aldrig: kan lyssnaren inte visa samlingen står senast visade lista kvar (eller
     * väntar flödet på den första), och appen visar orsaken på ett ställe (spärrens banderoll, steg D) i stället för
     * att varje skärm som samlar flödet kraschar.
     */
    val keyed: Flow<List<Keyed<T>>> = current.mapNotNull { shown ->
        when (shown) {
            is Shown.Loaded -> shown.list
            is Shown.Failed -> shown.last
            is Shown.Loading -> null
        }
    }.distinctUntilChanged()

    /** Modellerna, i dokument-id-ordning. */
    val values: Flow<List<T>> = keyed.map { list -> list.map { it.value } }

    /** Dokumentet [id] ur den delade listan; `null` när det inte finns. */
    fun observe(id: String): Flow<T?> = keyed.map { list -> list.firstOrNull { it.id == id }?.value }.distinctUntilChanged()

    /**
     * Dokumentet [id], eller [fallback] när det inte finns – också när lyssnaren stängts innan den visat något. För
     * värden appen inte kan vänta på, som temat vid start: hellre förvalen än en app som står still.
     */
    fun observeOr(id: String, fallback: T): Flow<T> = current.mapNotNull { shown ->
        val list = when (shown) {
            is Shown.Loaded -> shown.list
            is Shown.Failed -> shown.last.orEmpty()
            is Shown.Loading -> return@mapNotNull null
        }
        list.firstOrNull { it.id == id }?.value ?: fallback
    }.distinctUntilChanged()

    /** Hela samlingen inför en skrivning: lyssnarens senaste lista (offline först) för den inloggade användaren. */
    suspend fun all(): List<Keyed<T>> {
        if (userScope.uid.value == null) throw DataError.NotSignedIn
        return when (val shown = current.first { it !is Shown.Loading }) {
            is Shown.Loaded -> shown.list
            is Shown.Failed -> throw shown.error
            is Shown.Loading -> error("filtrerat bort")
        }
    }

    /** Dokumentet [id] inför en skrivning, ur [all]; `null` när det inte finns. */
    suspend fun get(id: String): T? = all().firstOrNull { it.id == id }?.value

    /** Skapar eller skriver över [value] (okända fält i ett befintligt dokument står kvar). */
    suspend fun upsert(value: T) {
        val item = codec.keyed(value)
        collection.upsert(item).getOrThrow()
        awaitShown(mapOf(item.id to value))
    }

    /** Skriver bara de fält som skiljer [after] från [before]; ett dokument som raderats under tiden återuppstår inte. */
    suspend fun update(before: T, after: T) {
        val item = codec.keyed(after)
        collection.updateChanged(codec, codec.keyed(before), item).getOrThrow()
        awaitShown(mapOf(item.id to after))
    }

    /** Skriver bara [fields] ur [value] med merge, utan att läsa; saknas dokumentet skapas det med bara dem. */
    suspend fun merge(value: T, fields: Set<FieldPath>) {
        collection.merge(codec.keyed(value), fields).getOrThrow()
        awaitFields(value, fields.mapTo(mutableSetOf()) { it.first() })
    }

    suspend fun delete(id: String) {
        collection.delete(id).getOrThrow()
        awaitShown(mapOf(id to null))
    }

    /** [upserts] och [deletes] i batchar om 500, atomärt inom varje (offline först). */
    suspend fun batch(upserts: List<T> = emptyList(), deletes: List<String> = emptyList()) {
        if (upserts.isEmpty() && deletes.isEmpty()) return
        val items = upserts.map(codec::keyed)
        collection.batch(items, deletes).getOrThrow()
        awaitShown(deletes.associateWith { null } + items.associate { it.id to it.value })
    }

    /** Ett nytt numeriskt dokument-id ([LongIds]) som ingen i samlingen har – för dokument som skapas i appen, också offline. */
    suspend fun newLongId(): Long {
        val taken = all().mapTo(mutableSetOf()) { it.id }
        return SafeIds.newLongId(taken = { LongIds.text(it) in taken })
    }

    /** Ersätter toppfälten [fields] ur [value] i ett befintligt dokument i sin helhet (också en nästlad map); övriga fält står kvar. */
    suspend fun replace(value: T, fields: Set<String>) {
        collection.update(codec.keyed(value), fields).getOrThrow()
        awaitFields(value, fields)
    }

    /**
     * Samlingen blir exakt [items]: allt i [items] skrivs med sina id:n, resten tas bort – i samma batchar, så att listan
     * aldrig är tom på vägen. Anroparen håller låset.
     */
    suspend fun replaceAll(items: List<T>) {
        val kept = items.mapTo(mutableSetOf()) { codec.idOf(it) }
        batch(upserts = items, deletes = all().map { it.id }.filterNot { it in kept })
    }

    /** Tar bort alla dokument i samlingen, i batchar. */
    suspend fun clear() {
        batch(deletes = all().map { it.id })
    }

    /**
     * Väntar tills lyssnaren visar [expected] (id → värde, `null` = borttaget). Firestore lägger en skrivning i cachen
     * och visar den för lyssnarna på millisekunder; [SHOW_WAIT] är bara ett skyddsnät, och efter det går skrivningen
     * vidare ändå – den är redan gjord. Värdena jämförs som lagrade dokument: fält som inte lagras (t.ex. en kandidats
     * Room-id) får inte se ut som en skrivning som inte syns.
     */
    private suspend fun awaitShown(expected: Map<String, T?>) {
        if (expected.isEmpty()) return
        val wanted = expected.mapValues { (_, value) -> value?.let(::stored) }
        awaitListener { list -> wanted.all { (id, doc) -> list[id]?.let(::stored) == doc } }
    }

    /** Som [awaitShown] för en skrivning av bara toppfälten [fields] ur [value] (merge, ersätt). */
    private suspend fun awaitFields(value: T, fields: Set<String>) {
        val id = codec.idOf(value)
        val wanted = stored(value).filterKeys { it in fields }
        awaitListener { list -> list[id]?.let { shown -> stored(shown).filterKeys { it in fields } == wanted } == true }
    }

    private suspend fun awaitListener(shows: (Map<String, T>) -> Boolean) {
        withTimeoutOrNull(SHOW_WAIT) {
            // Kan lyssnaren inte visa samlingen finns inget att vänta på; skrivningen är gjord.
            current.first { shown -> shown is Shown.Failed || (shown is Shown.Loaded && shows(shown.list.associate { it.id to it.value })) }
        } ?: Log.w(TAG, "En skrivning syntes inte i lyssnaren inom $SHOW_WAIT")
    }

    private fun stored(value: T): Doc = codec.encode(codec.keyed(value))

    private sealed interface Shown<out T> {
        val uid: String

        data class Loading(override val uid: String) : Shown<Nothing>

        data class Loaded<T>(override val uid: String, val list: List<Keyed<T>>) : Shown<T>

        /** [last] är listan lyssnaren visade innan den stängdes, `null` om den aldrig visat någon. */
        data class Failed<T>(override val uid: String, val error: Throwable, val last: List<Keyed<T>>?) : Shown<T>
    }

    private companion object {
        const val TAG = "SharedCollection"

        /** Lyssnaren står kvar en stund efter sista skärmen, så att ett flikbyte eller en rotation inte startar om den. */
        const val STOP_TIMEOUT_MILLIS = 60_000L
        val RETRY_FIRST = 2.seconds
        val RETRY_MAX = 1.minutes
        val SHOW_WAIT = 2.seconds

        /** Spärren, rules och en för ny dataversion görs inte om – de ändras inte av att vänta. */
        fun isTransient(error: Throwable): Boolean = error !is DataError ||
            error !in setOf(DataError.TooManyCalls, DataError.PermissionDenied, DataError.UpdateRequired, DataError.NotSignedIn)
    }
}

/**
 * Fonders användardata i Firestore för appens repositories (ADR-002, #341 steg C): samlingarna, `settings/app` och
 * låset för läs–ändra–skriv.
 *
 * Firestores transaktioner kräver nät, så skrivningar som i Room var en databastransaktion är här en läsning ur cachen
 * och en skrivning (ofta en batch) under [locked] (ADR-002 punkt 3b). Låset gäller alla samlingar, eftersom några
 * ändringar rör två (en ändrad transaktion och bevakningens likvid). Det är inte återinträdande: kod under låset anropar
 * aldrig ett annat repository.
 */
@Singleton
class FonderStore @Inject constructor(
    source: CollectionSource,
    userScope: UserScope,
    @ApplicationScope appScope: CoroutineScope
) {
    /** Samlingarna utan delning – säkerhetskopians läsning och skrivning ([UserCollections.read]/[UserCollections.write]). */
    val raw = UserCollections(source)

    val funds = SharedCollection(raw.funds, FonderDb.FUNDS, userScope, appScope)
    val transactions = SharedCollection(raw.transactions, FonderDb.TRANSACTIONS, userScope, appScope)
    val switchWatches = SharedCollection(raw.switchWatches, FonderDb.SWITCH_WATCHES, userScope, appScope)
    val suggestionRecords = SharedCollection(raw.suggestionRecords, FonderDb.SUGGESTION_RECORDS, userScope, appScope)
    val suggestionDismissals = SharedCollection(raw.suggestionDismissals, FonderDb.SUGGESTION_DISMISSALS, userScope, appScope)
    val settings = SharedCollection(raw.settings, FonderDb.SETTINGS, userScope, appScope)

    private val mutex = Mutex()

    /** Läs–ändra–skriv utan att en annan skrivning i appen kommer emellan. */
    suspend fun <R> locked(block: suspend () -> R): R = mutex.withLock { block() }

    /** Samlingarna som är listor av användardata (inte `settings/app`), i samma ordning som säkerhetskopian. */
    val userLists: List<SharedCollection<*>> get() = listOf(funds, transactions, switchWatches, suggestionRecords, suggestionDismissals)

    /** Alla samlingar: [userLists] och `settings`. */
    private val collections: List<SharedCollection<*>> get() = userLists + settings

    /**
     * Om varje samling visat sin lista för den inloggade användaren inom [timeout] ([SharedCollection.all]). Falskt när
     * någon inte gjort det i tid, när en lyssnare stängts (spärren, rules) eller när ingen är inloggad – för ett
     * bakgrundsjobb, som då försöker senare i stället för att vänta för evigt på ett flöde (#341 steg D).
     */
    suspend fun awaitLoaded(timeout: Duration): Boolean = try {
        withTimeout(timeout) { collections.forEach { it.all() } }
        true
    } catch (e: TimeoutCancellationException) {
        false
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Användardatan gick inte att läsa: ${e::class.simpleName}")
        false
    }

    /**
     * Kör [block] med alla lyssnare startade, så att de inte stannar ([SharedCollection]s minut utan läsare) mellan
     * blockets läsningar: ett bakgrundsjobb som läser med `first()` efter en lång kursuppdatering ska få den lista som
     * redan visats, inte vänta på en ny start av lyssnaren. Stängs en lyssnare under tiden står dess senaste lista kvar.
     */
    suspend fun <R> keepingListeners(block: suspend () -> R): R = coroutineScope {
        val listening = launch { merge(*collections.map { it.keyed }.toTypedArray()).collect { } }
        try {
            block()
        } finally {
            listening.cancel()
        }
    }

    private companion object {
        const val TAG = "FonderStore"
    }
}
