package se.kodhast.fonder.data.firestore

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import se.kodhast.db.data.DataError
import se.kodhast.db.data.UserDirectory
import se.kodhast.db.data.UserVersion
import se.kodhast.db.data.UserVersionSource
import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.SchemaPolicy
import se.kodhast.fonder.data.auth.AuthRepository
import se.kodhast.fonder.data.auth.AuthUser
import se.kodhast.fonder.testing.SilentAndroidLog

/** [UserSession] (ADR-002, #341 steg C): användaren ur inloggningen, versionen ur `users/{uid}` och nej från rules. */
class UserSessionTest {

    @get:Rule
    val log = SilentAndroidLog()

    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(dispatcher + SupervisorJob())

    private val signedIn = MutableStateFlow<AuthUser?>(null)

    private fun auth(startId: String?) = object : AuthRepository {
        override val currentUser: Flow<AuthUser?> = signedIn
        override val currentUserId: String? = startId
        override suspend fun signInWithGoogle(activityContext: Context): Result<AuthUser> = error("används inte")
        override suspend fun signOut() = Unit
    }

    /** `users/{uid}`: versionen per användare (`null` = saknas), och vilka dokument som skapats. */
    private val versions = MutableStateFlow<Map<String, Int>>(emptyMap())
    private var denied = false
    private val versionSource = object : UserVersionSource {
        override fun schemaVersion(uid: String): Flow<Int?> = flow {
            if (denied) throw DataError.PermissionDenied
            emitAll(versions.map { it[uid] })
        }
        override fun stamp(uid: String, version: Int) = Unit
    }

    private val created = mutableListOf<Pair<String, Doc>>()
    private var offlineAttempts = 0
    private val directory = object : UserDirectory {
        override suspend fun createIfMissing(uid: String, initial: Doc): Result<Doc> {
            if (offlineAttempts > 0) {
                offlineAttempts--
                return Result.failure(DataError.Offline)
            }
            created += uid to initial
            versions.value += uid to (initial[SchemaPolicy.FIELD] as Long).toInt()
            return Result.success(initial)
        }
    }

    /** Sessionens försök igen (varje minut) får inte leva kvar efter testet. */
    @After
    fun tearDown() = scope.cancel()

    private fun session(startId: String? = "uid-a") = UserSession(auth(startId), versionSource, directory, scope)

    @Test
    fun uid_borjar_pa_den_som_redan_ar_inloggad_och_foljer_sedan_inloggningen() = runTest(dispatcher) {
        val session = session(startId = "uid-a")
        assertEquals("uid-a", session.uid.value)

        signedIn.value = AuthUser("uid-b", null, null)
        runCurrent()
        assertEquals("uid-b", session.uid.value)

        signedIn.value = null
        runCurrent()
        assertNull(session.uid.value)
        assertNull(session.schemaVersion.value)
    }

    @Test
    fun ett_saknat_anvandardokument_ger_forsta_formatet_och_skapas_en_gang() = runTest(dispatcher) {
        signedIn.value = AuthUser("uid-a", null, null)
        val session = session()
        runCurrent()

        assertEquals(listOf("uid-a" to mapOf(SchemaPolicy.FIELD to FonderDb.SCHEMA.currentVersion.toLong())), created)
        assertEquals(UserVersion("uid-a", FonderDb.SCHEMA.currentVersion, exists = true), session.schemaVersion.value)
    }

    @Test
    fun offline_provas_skapandet_igen_tills_natet_finns() = runTest(dispatcher) {
        // Innan dokumentet finns gäller det första formatet, så att skrivningar fungerar offline.
        offlineAttempts = 2
        signedIn.value = AuthUser("uid-a", null, null)
        val session = session()
        runCurrent()
        assertEquals(UserVersion("uid-a", FonderDb.SCHEMA.firstVersion, exists = false), session.schemaVersion.value)

        advanceTimeBy(10 * 60_000)
        runCurrent()

        assertEquals(1, created.size)
        assertEquals(true, session.schemaVersion.value?.exists)
    }

    @Test
    fun nekar_rules_lasningen_blir_anvandaren_olasbar() = runTest(dispatcher) {
        denied = true
        signedIn.value = AuthUser("uid-a", null, null)
        val session = session()
        runCurrent()

        assertEquals("uid-a", session.unreadable.value)
        assertEquals(emptyList<Pair<String, Doc>>(), created)

        // Ett nej direkt efter inloggningen (t.ex. innan den nått Firestore) spärrar inte resten av sessionen.
        denied = false
        advanceTimeBy(61_000)
        runCurrent()
        assertNull(session.unreadable.value)
        assertEquals(true, session.schemaVersion.value?.exists)
    }
}
