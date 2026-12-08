package se.kodhast.fonder.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import se.kodhast.db.data.CallBrake
import se.kodhast.db.data.UserDirectory
import se.kodhast.db.firestore.FirestoreInstance
import se.kodhast.db.firestore.FirestoreRawDocuments
import se.kodhast.db.firestore.FirestoreRawWriter
import se.kodhast.fonder.data.migration.CopyFileStore
import se.kodhast.fonder.data.migration.DefaultRoomMigration
import se.kodhast.fonder.data.migration.MediaStoreCopyFileStore
import se.kodhast.fonder.data.migration.MigrationServer
import se.kodhast.fonder.data.migration.RoomMigration
import se.kodhast.fonder.data.repository.LegacyUserData
import se.kodhast.fonder.data.repository.RoomUserData

/** Flytten från Room till Firestore (#341 steg D): [RoomMigration] och det den läser lokalt och sparar kopian i. */
@Module
@InstallIn(SingletonComponent::class)
abstract class MigrationModule {
    @Binds
    abstract fun bindRoomMigration(impl: DefaultRoomMigration): RoomMigration

    @Binds
    abstract fun bindLegacyUserData(impl: RoomUserData): LegacyUserData

    @Binds
    abstract fun bindCopyFileStore(impl: MediaStoreCopyFileStore): CopyFileStore
}

/**
 * Servern för flytten ([MigrationServer]): läsningar och skrivningar mot servern i databasen `fonder`, räknade i en
 * egen spärr med bibliotekets gränser för flytt och import (`CallBrake.Limits.BULK`, #341 punkt 9a) – inte i appens,
 * som en stor flytt annars hade löst ut. En egen modul, så att instrumenttesterna (`FakeMigrationServerModule`) byter
 * den och aldrig når en riktig databas.
 */
@Module
@InstallIn(SingletonComponent::class)
object MigrationServerModule {
    @Provides
    @Singleton
    fun migrationServer(firestore: FirestoreInstance, directory: UserDirectory): MigrationServer {
        val brake = CallBrake(CallBrake.Limits.BULK)
        return MigrationServer(FirestoreRawDocuments(firestore, brake), FirestoreRawWriter(firestore, brake), directory, brake)
    }
}
