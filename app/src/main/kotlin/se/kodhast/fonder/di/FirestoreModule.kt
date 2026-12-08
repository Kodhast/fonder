package se.kodhast.fonder.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import se.kodhast.db.data.CallBrake
import se.kodhast.db.data.CollectionSource
import se.kodhast.db.data.UserDirectory
import se.kodhast.db.data.UserScope
import se.kodhast.db.data.UserVersionSource
import se.kodhast.db.firestore.FirestoreCollections
import se.kodhast.db.firestore.FirestoreInstance
import se.kodhast.db.firestore.FirestoreSyncStatus
import se.kodhast.db.firestore.FirestoreUserDirectory
import se.kodhast.db.firestore.FirestoreUserVersions
import se.kodhast.fonder.data.firestore.FonderDb
import se.kodhast.fonder.data.firestore.UserSession

/**
 * Användardatan i Firestore (ADR-002, #341 steg C): Fonders namngivna databas `fonder`, offline-först med persistent
 * cache, och db-bibliotekets samlingar för den inloggade användaren ([UserSession]). En egen modul, så att
 * instrumenttesterna (`FakeFirestoreModule`) kan byta den mot `FakeCollections` och aldrig når en riktig databas.
 */
@Module
@InstallIn(SingletonComponent::class)
object FirestoreModule {

    @Provides
    @Singleton
    fun firestore(@IoDispatcher io: CoroutineDispatcher): FirestoreInstance = FirestoreInstance.forDatabase(io, FonderDb.DATABASE_ID)

    /**
     * Spärren mot en app som buggar ur (#341 punkt 9a). Gränserna är högre än bibliotekets förval (2 000/min, 50 000/dygn):
     * spärren räknar hela samlingen varje gång en lyssnare startar mot servern, och Fonders förslagshistorik kan ha
     * några tusen dokument (två års körningar, `SuggestionRecordRepository.RETENTION_DAYS`). En vanlig start får inte
     * lösa ut den; en loop som läser eller skriver utan stopp gör det fortfarande inom en minut.
     */
    @Provides
    @Singleton
    fun callBrake(): CallBrake = CallBrake(CallBrake.Limits(perMinute = 10_000, perDay = 100_000))

    @Provides
    @Singleton
    fun syncStatus(@ApplicationScope scope: CoroutineScope): FirestoreSyncStatus = FirestoreSyncStatus(scope)

    @Provides
    @Singleton
    fun collections(firestore: FirestoreInstance, scope: UserScope, sync: FirestoreSyncStatus, brake: CallBrake): CollectionSource = FirestoreCollections(
        firestore = firestore,
        scope = scope,
        sync = sync,
        clock = Clock.System,
        schema = FonderDb.SCHEMA,
        brake = brake
    )

    @Provides
    @Singleton
    fun userVersions(firestore: FirestoreInstance): UserVersionSource = FirestoreUserVersions(firestore, FonderDb.PATHS, FonderDb.SCHEMA)

    @Provides
    @Singleton
    fun userDirectory(firestore: FirestoreInstance): UserDirectory = FirestoreUserDirectory(firestore, FonderDb.PATHS)

    @Provides
    fun userScope(session: UserSession): UserScope = session
}
