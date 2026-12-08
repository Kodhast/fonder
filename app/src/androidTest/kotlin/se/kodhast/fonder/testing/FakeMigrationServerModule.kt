package se.kodhast.fonder.testing

import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton
import se.kodhast.db.data.DataError
import se.kodhast.db.data.RawDocumentWriter
import se.kodhast.db.data.RawDocuments
import se.kodhast.db.data.UserDirectory
import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.RawDocument
import se.kodhast.fonder.data.migration.MigrationServer
import se.kodhast.fonder.di.MigrationServerModule

/**
 * Ersätter [MigrationServerModule] i alla `@HiltAndroidTest`: en server som aldrig nås (offline). Instrumenttesterna
 * börjar med tom Room och tomma val, så flytten behöver aldrig servern (`MigrationState.NotNeeded` utan serverläsning);
 * skulle ett test ändå nå den blir det ett synligt `Failed(OFFLINE)`, aldrig en riktig databas. Flyttens egna fall
 * prövas på JVM (`DefaultRoomMigrationTest`).
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [MigrationServerModule::class])
object FakeMigrationServerModule {

    @Provides
    @Singleton
    fun migrationServer(): MigrationServer = MigrationServer(Unreachable, Unreachable, Unreachable)

    private object Unreachable : RawDocuments, RawDocumentWriter, UserDirectory {
        override suspend fun awaitPendingWrites() = throw DataError.Offline
        override suspend fun document(path: String): Doc? = throw DataError.Offline
        override suspend fun collection(path: String): Map<String, Doc> = throw DataError.Offline
        override suspend fun documents(paths: Collection<String>): Map<String, Doc> = throw DataError.Offline
        override suspend fun writeBatch(documents: List<RawDocument>): Result<Unit> = Result.failure(DataError.Offline)
        override suspend fun deleteBatch(paths: List<String>): Result<Unit> = Result.failure(DataError.Offline)
        override suspend fun createIfMissing(uid: String, initial: Doc): Result<Doc> = Result.failure(DataError.Offline)
    }
}
