package se.kodhast.fonder.data.migration

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.time.ZoneId
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.db.testing.FixedClock
import se.kodhast.fonder.data.datastore.LegacyUserSettings
import se.kodhast.fonder.data.firestore.UserCollections
import se.kodhast.fonder.data.repository.BackupPayload
import se.kodhast.fonder.data.repository.RoomUserData
import se.kodhast.fonder.data.repository.asStoredInFirestore
import se.kodhast.fonder.data.repository.fullBackupPayload
import se.kodhast.fonder.data.repository.toBackupPayload
import se.kodhast.fonder.data.room.AppDatabase
import se.kodhast.fonder.data.room.entities.FundEntity
import se.kodhast.fonder.data.room.entities.SuggestionCandidateEntity
import se.kodhast.fonder.data.room.entities.SuggestionDismissalEntity
import se.kodhast.fonder.data.room.entities.SuggestionRecordEntity
import se.kodhast.fonder.data.room.entities.SwitchWatchWithCandidates
import se.kodhast.fonder.data.room.entities.TransactionEntity
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.testing.SilentAndroidLog
import se.kodhast.fonder.testing.TestFonderData

/**
 * Rundturen som flytten i #341 steg D måste klara (regel 1): **Room och de gamla valen i DataStore → Firestore-dokument →
 * säkerhetskopia**, med varje fält i [BackupPayload] satt ([fullBackupPayload]). Room är en riktig in-memory-databas och
 * valen ligger under sina gamla nycklar; flytten läser dem med [RoomUserData] och [LegacyUserSettings], skriver till
 * db-bibliotekets fejk och läses tillbaka med appens samlingar. Skillnaderna är bara de som [asStoredInFirestore]
 * beskriver (ordningen och kandidaternas Room-radid).
 */
@RunWith(RobolectricTestRunner::class)
class RoomMigrationRoundTripTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val log = SilentAndroidLog()

    private val dispatcher = StandardTestDispatcher()
    private val data = TestFonderData()

    // Reglaget för bytesförslag (SET-14, #352) kom efter Room: det fanns aldrig där och flyttas som av.
    private val fixture = fullBackupPayload().copy(switchPlanEnabled = false, rebalanceDismissedAtEpochDay = null, keptOutsideTargetFundIds = emptyList())
    private lateinit var db: AppDatabase
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var room: RoomUserData

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).allowMainThreadQueries().build()
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatcher + SupervisorJob()),
            produceFile = { tempFolder.newFile("room_migration.preferences_pb") }
        )
        room = RoomUserData(db.fundDao(), db.transactionDao(), db.suggestionRecordDao(), db.switchWatchDao(), db.suggestionDismissalDao(), LegacyUserSettings(dataStore))
    }

    @After
    fun tearDown() = db.close()

    /** [fixture] som den låg på telefonen före ADR-002: tabellerna i Room och valen under DataStore-nycklarna. */
    private suspend fun seedLikeBefore() {
        fixture.funds.forEach { db.fundDao().upsert(FundEntity.fromDomain(it)) }
        fixture.transactions.forEach { db.transactionDao().insert(TransactionEntity.fromDomain(it)) }
        fixture.suggestionRecords.forEach { record ->
            db.suggestionRecordDao().insertWithCandidates(SuggestionRecordEntity.fromDomain(record), record.candidates.map { SuggestionCandidateEntity.fromDomain(it, record.id) })
        }
        fixture.switchWatches.forEach { watch ->
            val stored = SwitchWatchWithCandidates.fromDomain(watch)
            db.switchWatchDao().insertWatch(stored.watch)
            db.switchWatchDao().insertCandidates(stored.candidates)
        }
        fixture.suggestionDismissals.forEach { db.suggestionDismissalDao().upsert(SuggestionDismissalEntity.fromDomain(it)) }
        dataStore.edit { prefs ->
            prefs[LegacyUserSettings.RISK_PROFILE] = Json.encodeToString(RiskProfile.serializer(), checkNotNull(fixture.riskProfile))
            prefs[LegacyUserSettings.ACCOUNT_TYPE] = checkNotNull(fixture.accountType).name
            prefs[LegacyUserSettings.THEME_MODE] = fixture.themeMode.name
            prefs[LegacyUserSettings.CHOSEN_BENCHMARK] = checkNotNull(fixture.chosenBenchmarkIsin)
            prefs[LegacyUserSettings.SWITCH_WATCH_TTL_DAYS] = checkNotNull(fixture.switchWatchTtlDays)
            prefs[LegacyUserSettings.TARGET_PORTFOLIO] = Json.encodeToString(TargetPortfolio.serializer(), checkNotNull(fixture.targetPortfolio))
            prefs[LegacyUserSettings.NOTIFICATIONS_ENABLED] = fixture.notificationsEnabled
            prefs[LegacyUserSettings.FUND_SEARCH_CHOICE] = checkNotNull(fixture.fundSearchChoice)
            prefs[LegacyUserSettings.TRADING_PLATFORM] = checkNotNull(fixture.tradingPlatform)
        }
    }

    @Test
    fun `Room och de gamla valen lases som sakerhetskopian med varje falt`() = runTest(dispatcher) {
        seedLikeBefore()

        val snapshot = room.snapshot().copy(exportedAtEpochMillis = fixture.exportedAtEpochMillis)

        assertEquals(fixture.asStoredInFirestore(), snapshot.asStoredInFirestore())
    }

    @Test
    fun `varje falt overlever flytten Room till Firestore-dokument och tillbaka`() = runTest(dispatcher) {
        seedLikeBefore()
        val server = FakeMigrationServer(data.collections.store)
        val migration = DefaultRoomMigration(
            userScope = data.userScope,
            local = room,
            preferences = data.preferences(dataStore),
            server = MigrationServer(server, server, server),
            copies = FakeCopyFileStore(),
            scope = backgroundScope,
            appVersion = "9.9.9",
            clock = FixedClock(Instant.parse("2026-12-07T10:00:00Z")),
            zone = ZoneId.of("Europe/Stockholm")
        )
        val counts = MigrationCounts(funds = 2, transactions = 2, switchWatches = 2, suggestionRecords = 3, suggestionDismissals = 2, settings = 1)
        assertEquals(MigrationState.Needed(counts), migration.state.first { it is MigrationState.Needed || it is MigrationState.Failed })

        migration.start()
        val done = migration.state.first { it is MigrationState.Done || it is MigrationState.Failed }

        assertEquals(MigrationState.Done(counts, counts, "Fonder-kopia-2026-12-07.json"), done)
        val moved = UserCollections(data.collections).read().getOrThrow().toBackupPayload(fixture.exportedAtEpochMillis)
        assertEquals(fixture.asStoredInFirestore(), moved.asStoredInFirestore())
        // Room och de gamla nycklarna lämnas orörda (steg F tar bort dem).
        assertEquals(fixture.asStoredInFirestore(), room.snapshot().copy(exportedAtEpochMillis = fixture.exportedAtEpochMillis).asStoredInFirestore())
    }
}
