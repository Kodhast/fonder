package se.kodhast.fonder.testing

import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton
import se.kodhast.db.data.CallBrake
import se.kodhast.db.data.CollectionSource
import se.kodhast.db.data.UserScope
import se.kodhast.db.testing.FakeCollections
import se.kodhast.db.testing.TestUserScope
import se.kodhast.fonder.data.firestore.FonderDb
import se.kodhast.fonder.di.FirestoreModule

/**
 * Ersätter [FirestoreModule] i alla `@HiltAndroidTest`: användardatan i db-bibliotekets fejk i minnet (samma codecs och
 * dataformat som appen) med en inloggad testanvändare – ett instrumenttest når aldrig en riktig databas, och varje test
 * börjar tomt.
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [FirestoreModule::class])
object FakeFirestoreModule {

    @Provides
    @Singleton
    fun userScope(): UserScope = TestUserScope(version = FonderDb.SCHEMA.currentVersion)

    @Provides
    @Singleton
    fun collections(scope: UserScope): CollectionSource = FakeCollections(scope = scope, schema = FonderDb.SCHEMA)

    /** Spärren som banderollen (StartViewModel) följer; fejken räknar inga anrop, så den löser aldrig ut. */
    @Provides
    @Singleton
    fun callBrake(): CallBrake = CallBrake()
}
