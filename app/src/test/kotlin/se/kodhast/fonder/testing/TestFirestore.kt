package se.kodhast.fonder.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import se.kodhast.db.data.CallBrake
import se.kodhast.db.testing.FakeCollections
import se.kodhast.db.testing.TestUserScope
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.data.firestore.AppSettingsCodec
import se.kodhast.fonder.data.firestore.FonderDb
import se.kodhast.fonder.data.firestore.FonderStore

/**
 * Fonders användardata (ADR-002) i db-bibliotekets [FakeCollections] för tester: samma samlingar, codecs och
 * dataformat som appen, i minnet, med en inloggad användare ([userScope]).
 *
 * Samlingarnas delade lyssnare körs på `Dispatchers.Unconfined`: fake-samlingarna är synkrona, så en skrivning syns
 * direkt i flödena oavsett vilken testdispatcher testet själv kör på – utan den blev en Turbine-väntan beroende av
 * att testet råkade flytta fram rätt schemaläggare (skill testing-strategy → flakiness).
 */
class TestFonderData(
    val userScope: TestUserScope = TestUserScope(),
    val collections: FakeCollections = FakeCollections(scope = userScope, schema = FonderDb.SCHEMA),
    /** Där lyssnarna körs; testets egen dispatcher när ett test behöver flytta fram tiden (t.ex. lyssnarens nya försök). */
    appScope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
) {
    /** Spärren mot för många anrop, som appens men med gränser ett test aldrig når av sig självt ([tripBrake]). */
    val brake = CallBrake(CallBrake.Limits(perMinute = BRAKE_LIMIT, perDay = BRAKE_LIMIT)).also { collections.store.brake = it }

    val store = FonderStore(collections, userScope, appScope)

    /**
     * Lägger [settings] direkt i fejkens databas, som om de sparats tidigare (eller på en annan enhet) – utan att starta
     * någon lyssnare, så att ett test kan pröva vad appen gör när den läser dem första gången.
     */
    fun storeSettings(settings: AppSettings) {
        collections.store.set(
            "users/${userScope.uid.value}/${FonderDb.SETTINGS.name}",
            AppSettings.ID,
            AppSettingsCodec.encode(AppSettingsCodec.keyed(settings)),
            merge = false
        )
    }

    /** Löser ut spärren: lyssnarna stängs med `TooManyCalls` och skrivningar nekas tills [CallBrake.reset]. */
    fun tripBrake() {
        runCatching { brake.countReads(BRAKE_LIMIT + 1) }
    }

    /** En riktig [PreferencesRepository]: användarens val i [store], enhetens status i [dataStore]. */
    fun preferences(dataStore: DataStore<Preferences>): PreferencesRepository = PreferencesRepository(dataStore, store, userScope)

    private companion object {
        const val BRAKE_LIMIT = 1_000_000_000
    }
}

/** [PreferencesRepository] på [dataStore] med användarens val i en egen [TestFonderData]. */
fun testPreferences(dataStore: DataStore<Preferences>, data: TestFonderData = TestFonderData()): PreferencesRepository = data.preferences(dataStore)
