package se.kodhast.fonder.data.firestore

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import se.kodhast.db.data.DataError
import se.kodhast.db.data.UserDirectory
import se.kodhast.db.data.UserScope
import se.kodhast.db.data.UserVersion
import se.kodhast.db.data.UserVersionSource
import se.kodhast.db.data.retryWithBackoffWhile
import se.kodhast.db.schema.SchemaPolicy
import se.kodhast.fonder.data.auth.AuthRepository
import se.kodhast.fonder.di.ApplicationScope

/**
 * Den inloggade användaren som Fonders samlingar läser och skriver under (ADR-002, #341 steg C) – db-bibliotekets
 * [UserScope] ur Firebase-inloggningen ([AuthRepository]).
 *
 * - [uid] börjar på den användare Firebase redan känner till ([AuthRepository.currentUserId]), så att en läsning direkt
 *   vid start inte ser en utloggad app för ett ögonblick, och följer sedan inloggningen.
 * - [schemaVersion] läses ur `users/{uid}` ([UserVersionSource]). Saknas dokumentet (första inloggningen, eller offline
 *   med tom cache) gäller det första formatet, så att skrivningar fungerar offline, och dokumentet skapas så fort nätet
 *   finns – bara om servern bekräftar att det saknas ([UserDirectory.createIfMissing]), så att en nyare apps version
 *   aldrig skrivs över.
 * - Nekar rules läsningen blir användaren [unreadable] och skrivningar nekas (`writeBlocker`) tills läsningen, som
 *   prövas igen varje minut, går igenom.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class UserSession @Inject constructor(
    auth: AuthRepository,
    private val versions: UserVersionSource,
    private val directory: UserDirectory,
    @param:ApplicationScope private val scope: CoroutineScope
) : UserScope {

    override val uid: StateFlow<String?> = auth.currentUser.map { it?.id }.stateIn(scope, SharingStarted.Eagerly, auth.currentUserId)

    private val denied = MutableStateFlow<String?>(null)
    override val unreadable: StateFlow<String?> = denied.asStateFlow()

    /** Användarna vars dokument den här processen redan försökt skapa – en gång per inloggning räcker. */
    private val ensured = mutableSetOf<String>()

    override val schemaVersion: StateFlow<UserVersion?> = uid.flatMapLatest { id ->
        if (id == null) {
            flowOf(null)
        } else {
            versions.schemaVersion(id)
                .map { version -> UserVersion(id, version ?: SCHEMA.firstVersion, exists = version != null) }
                .onEach {
                    // Läsningen gick igenom: ett tidigare nej (t.ex. innan inloggningen nått Firestore) gäller inte längre.
                    denied.compareAndSet(id, null)
                    if (!it.exists) ensureUser(id)
                }
                .retryWhen { error, _ ->
                    // FirestoreUserVersions försöker själv igen vid allt utom ett nej från rules. Ett nej spärrar
                    // skrivningarna tills en läsning går igenom; den prövas igen efter en stund.
                    if (error == DataError.PermissionDenied) denied.value = id else Log.w(TAG, "Användarens version gick inte att läsa", error)
                    delay(RETRY_DENIED)
                    true
                }
        }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Skapar `users/{uid}` med dagens format om servern bekräftar att det saknas; offline görs det om tills nätet finns. */
    private fun ensureUser(id: String) {
        if (!synchronized(ensured) { ensured.add(id) }) return
        scope.launch {
            retryWithBackoffWhile(retryOn = { result: Result<*> -> result.exceptionOrNull() == DataError.Offline }) {
                directory.createIfMissing(id, mapOf(SchemaPolicy.FIELD to SCHEMA.currentVersion.toLong()))
            }.onFailure { error ->
                synchronized(ensured) { ensured.remove(id) }
                Log.w(TAG, "Användardokumentet gick inte att skapa", error)
            }
        }
    }

    private companion object {
        const val TAG = "UserSession"
        val RETRY_DENIED = 1.minutes
        val SCHEMA = FonderDb.SCHEMA
    }
}
