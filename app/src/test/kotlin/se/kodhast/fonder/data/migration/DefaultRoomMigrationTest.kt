package se.kodhast.fonder.data.migration

import java.time.ZoneId
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.db.data.CallBrake
import se.kodhast.db.schema.RawDocument
import se.kodhast.db.schema.SchemaPolicy
import se.kodhast.db.testing.FixedClock
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.data.firestore.FonderDb
import se.kodhast.fonder.data.firestore.FonderRules
import se.kodhast.fonder.data.firestore.UserCollections
import se.kodhast.fonder.data.firestore.UserData
import se.kodhast.fonder.data.migration.MigrationState.Reason
import se.kodhast.fonder.data.repository.BackupPayload
import se.kodhast.fonder.data.repository.BackupSerializer
import se.kodhast.fonder.data.repository.toBackupPayload
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.testing.SilentAndroidLog
import se.kodhast.fonder.testing.TestFonderData
import se.kodhast.fonder.testing.testPreferencesRepository

/**
 * Engångsflytten från Room till Firestore (#341 steg D, ADR-002 beslut 7) mot fejkar: servern i db-bibliotekets
 * `FakeStore`, Room som en färdig säkerhetskopia och Hämtade filer i minnet. Fallen är issuets "Kan gå sönder" (#1, #4,
 * #5) och flyttens steg a–e.
 */
class DefaultRoomMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val log = SilentAndroidLog()

    private val dispatcher = StandardTestDispatcher()
    private val data = TestFonderData()
    private val uid = checkNotNull(data.userScope.uid.value)
    private val server = FakeMigrationServer(data.collections.store)
    private val legacy = FakeLegacyUserData()
    private val copies = FakeCopyFileStore()
    private val clock = FixedClock(Instant.parse("2026-12-07T10:00:00Z"))
    private val preferences: PreferencesRepository by lazy { testPreferencesRepository(dispatcher, tempFolder, "migration", data) }

    private val fund = Fund(fundId = "SE0000000001", name = "Fond A")

    /** Room med en fond, [transactions] köp och – med [chosenTheme] – ett val. */
    private fun roomData(transactions: Int = 2, chosenTheme: Boolean = true) = BackupPayload(
        exportedAtEpochMillis = 1,
        funds = listOf(fund),
        transactions = (1..transactions).map { id ->
            Transaction(id = id.toLong(), fundId = fund.fundId, type = TransactionType.KOP, epochDay = 20_000L + id, shares = 1.5, pricePerShare = 100.25)
        },
        themeMode = if (chosenTheme) ThemeMode.DARK else ThemeMode.AUTO
    )

    private fun TestScope.migration() = DefaultRoomMigration(
        userScope = data.userScope,
        local = legacy,
        preferences = preferences,
        server = MigrationServer(server, server, server),
        copies = copies,
        scope = backgroundScope,
        appVersion = "9.9.9",
        clock = clock,
        zone = ZoneId.of("Europe/Stockholm")
    )

    private suspend fun RoomMigration.settled(): MigrationState = state.first { it !is MigrationState.Checking && it !is MigrationState.Running }

    private fun transactionsOnServer(user: String = uid) = server.collectionOf(FonderDb.PATHS.collection(user, FonderDb.TRANSACTIONS.name))

    private fun marker(user: String = uid) = server.read(FonderDb.PATHS.user(user))?.get(DefaultRoomMigration.ROOM_MIGRATION_FIELD)

    // --- Kontrollen ---

    @Test
    fun `ny installation - inget att flytta, ingen serverlasning, markoren satt`() = runTest(dispatcher) {
        val migration = migration()

        assertEquals(MigrationState.NotNeeded, migration.settled())
        assertEquals(0, server.documentReads)
        assertEquals(uid, preferences.roomMigrationUid())
        assertTrue(copies.files.isEmpty())
    }

    @Test
    fun `bara forval i de gamla valen raknas som tomt`() = runTest(dispatcher) {
        legacy.payload = BackupPayload(exportedAtEpochMillis = 5, themeMode = ThemeMode.AUTO)

        assertEquals(MigrationState.NotNeeded, migration().settled())
        assertEquals(0, server.documentReads)
    }

    @Test
    fun `redan flyttad pa telefonen - Room lases inte och servern fragas inte`() = runTest(dispatcher) {
        preferences.setRoomMigrationUid("uid-tidigare")
        legacy.payload = roomData()

        assertEquals(MigrationState.NotNeeded, migration().settled())
        assertEquals(0, legacy.reads)
        assertEquals(0, server.documentReads)
    }

    @Test
    fun `Room med data och utan markor pa servern - Needed med antalen`() = runTest(dispatcher) {
        legacy.payload = roomData(transactions = 3)

        assertEquals(MigrationState.Needed(MigrationCounts(funds = 1, transactions = 3, settings = 1)), migration().settled())
        assertNull(preferences.roomMigrationUid())
    }

    @Test
    fun `flyttad fran en annan telefon - kontot skrivs inte over men kopian sparas`() = runTest(dispatcher) {
        legacy.payload = roomData()
        val earlier = roomMigrationMarker(MigrationCounts(funds = 9), Instant.parse("2026-12-01T08:00:00Z"), "2.0.0")
        server.createIfMissing(uid, mapOf(SchemaPolicy.FIELD to 1L) + earlier).getOrThrow()

        assertEquals(MigrationState.NotNeeded, migration().settled())
        assertTrue(server.batches.isEmpty())
        assertEquals(earlier.getValue(DefaultRoomMigration.ROOM_MIGRATION_FIELD), marker())
        assertEquals(listOf("Fonder-kopia-2026-12-07.json"), copies.files.keys.toList())
        assertEquals(BackupSerializer.encode(legacy.payload), copies.files.values.single().decodeToString())
        assertEquals(uid, preferences.roomMigrationUid())
    }

    @Test
    fun `offline vid kontrollen - Failed OFFLINE utan kopia, och Forsok igen kontrollerar igen`() = runTest(dispatcher) {
        legacy.payload = roomData()
        server.online = false
        val migration = migration()

        assertEquals(MigrationState.Failed(Reason.OFFLINE, MigrationCounts(funds = 1, transactions = 2, settings = 1), 0, copySaved = false), migration.settled())
        assertTrue(copies.files.isEmpty())

        server.online = true
        migration.retry()

        assertTrue(migration.settled() is MigrationState.Needed)
        assertTrue(server.batches.isEmpty())
    }

    @Test
    fun `Room som inte gar att lasa - Failed utan antal`() = runTest(dispatcher) {
        legacy.error = IllegalStateException("trasig databas")

        assertEquals(MigrationState.Failed(Reason.FAILED, null, 0, copySaved = false), migration().settled())
    }

    @Test
    fun `settings app som redan finns i kontot ersatts i sin helhet, sa att lasningen tillbaka stammer`() = runTest(dispatcher) {
        legacy.payload = roomData()
        val settingsPath = FonderDb.PATHS.document(uid, FonderDb.SETTINGS.name, AppSettings.ID)
        // Från en annan telefon utan markör: en nästlad map som merge annars hade slagit ihop på djupet.
        server.writeBatch(listOf(RawDocument(settingsPath, mapOf("themeMode" to "LIGHT", "fromOtherPhone" to mapOf("7" to 1.0))))).getOrThrow()
        val migration = migration()
        assertTrue(migration.settled() is MigrationState.Needed)

        migration.start()

        assertTrue(migration.settled() is MigrationState.Done)
        val stored = checkNotNull(server.read(settingsPath))
        assertNull(stored["fromOtherPhone"])
        assertEquals("DARK", stored["themeMode"])
    }

    @Test
    fun `Forsok igen oppnar flyttens sparr`() = runTest(dispatcher) {
        legacy.payload = roomData()
        server.online = false
        val brake = CallBrake(CallBrake.Limits(perMinute = 1, perDay = 1))
        runCatching { brake.countWrites(2) }
        val migration = DefaultRoomMigration(
            userScope = data.userScope,
            local = legacy,
            preferences = preferences,
            server = MigrationServer(server, server, server, brake),
            copies = copies,
            scope = backgroundScope,
            appVersion = "9.9.9",
            clock = clock,
            zone = ZoneId.of("Europe/Stockholm")
        )
        assertTrue(migration.settled() is MigrationState.Failed)
        assertNotNull(brake.tripped.value)

        migration.retry()

        assertNull(brake.tripped.value)
    }

    // --- Flytten ---

    @Test
    fun `hela flytten - kopia, skrivning, lasning tillbaka, markor och Done`() = runTest(dispatcher) {
        legacy.payload = roomData()
        val migration = migration()
        migration.settled()

        migration.start()
        val counts = MigrationCounts(funds = 1, transactions = 2, settings = 1)

        assertEquals(MigrationState.Done(counts, verified = counts, fileName = "Fonder-kopia-2026-12-07.json"), migration.settled())
        // Kopian är exakt exportfilens innehåll.
        assertEquals(BackupSerializer.encode(legacy.payload), copies.files.getValue("Fonder-kopia-2026-12-07.json").decodeToString())
        // Datan läses med appens samlingar som samma säkerhetskopia.
        val moved = UserCollections(data.collections).read().getOrThrow().toBackupPayload(exportedAtEpochMillis = 1)
        assertEquals(legacy.payload, moved)
        // Markören sist, i rules form, och den lokala.
        val user = checkNotNull(server.read(FonderDb.PATHS.user(uid)))
        assertEquals(FonderDb.SCHEMA.currentVersion.toLong(), user[SchemaPolicy.FIELD])
        assertEquals(roomMigrationMarker(counts, clock.instant, "9.9.9").getValue(DefaultRoomMigration.ROOM_MIGRATION_FIELD), marker())
        assertEquals(emptyList<Any>(), FonderRules.validate(FonderRules.USERS, uid, user))
        assertEquals(uid, preferences.roomMigrationUid())

        migration.finish()
        assertEquals(MigrationState.NotNeeded, migration.state.value)
    }

    @Test
    fun `utan gjorda val skrivs inget settings-dokument`() = runTest(dispatcher) {
        legacy.payload = roomData(chosenTheme = false)
        val migration = migration()
        migration.settled()

        migration.start()
        val done = migration.settled() as MigrationState.Done

        assertEquals(0, done.counts.settings)
        assertTrue(server.collectionOf(FonderDb.PATHS.collection(uid, FonderDb.SETTINGS.name)).isEmpty())
    }

    @Test
    fun `forloppet visas efter varje batch om hogst 500`() = runTest(dispatcher) {
        legacy.payload = roomData(transactions = 1_000)
        val migration = migration()
        migration.settled()
        val seen = mutableListOf<MigrationState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { migration.state.collect { seen += it } }

        migration.start()
        migration.settled()

        val counts = MigrationCounts(funds = 1, transactions = 1_000, settings = 1)
        // Två hela batchar, resten och markören.
        assertEquals(listOf(500, 500, 2, 1), server.batches)
        assertEquals(listOf(0, 500, 1_000, 1_002), seen.filterIsInstance<MigrationState.Running>().map { it.written })
        assertTrue(seen.filterIsInstance<MigrationState.Running>().all { it.counts == counts })
    }

    @Test
    fun `kopian gar inte att spara - inget skrivs`() = runTest(dispatcher) {
        legacy.payload = roomData()
        copies.failSave = true
        val migration = migration()
        migration.settled()

        migration.start()

        assertEquals(MigrationState.Failed(Reason.COPY_FAILED, MigrationCounts(funds = 1, transactions = 2, settings = 1), 0, copySaved = false), migration.settled())
        assertTrue(server.batches.isEmpty())
        assertNull(preferences.roomMigrationUid())
    }

    @Test
    fun `kopian lases inte tillbaka likadan - inget skrivs, och Forsok igen sparar en ny`() = runTest(dispatcher) {
        legacy.payload = roomData()
        copies.corruptRead = true
        val migration = migration()
        migration.settled()

        migration.start()

        assertEquals(Reason.COPY_FAILED, (migration.settled() as MigrationState.Failed).reason)
        assertTrue(server.batches.isEmpty())

        copies.corruptRead = false
        migration.retry()

        assertEquals("Fonder-kopia-2026-12-07 (1).json", (migration.settled() as MigrationState.Done).fileName)
    }

    @Test
    fun `ett dokument som rules inte slapper in stoppar flytten fore forsta skrivningen`() = runTest(dispatcher) {
        legacy.payload = roomData().let { it.copy(funds = it.funds + Fund(fundId = "SE0000000002", name = "x".repeat(FonderRules.MAX_SHORT + 1))) }
        val migration = migration()
        migration.settled()

        migration.start()

        assertEquals(MigrationState.Failed(Reason.FAILED, MigrationCounts(funds = 2, transactions = 2, settings = 1), 0, copySaved = true), migration.settled())
        assertTrue(server.batches.isEmpty())
        assertEquals(1, copies.files.size)
    }

    @Test
    fun `natet forsvinner mitt i - Forsok igen skriver om allt utan dubbletter`() = runTest(dispatcher) {
        legacy.payload = roomData(transactions = 600)
        server.failAfterBatches = 1
        val migration = migration()
        migration.settled()

        migration.start()
        val counts = MigrationCounts(funds = 1, transactions = 600, settings = 1)

        assertEquals(MigrationState.Failed(Reason.OFFLINE, counts, written = 500, copySaved = true), migration.settled())
        assertNull(marker())

        server.failAfterBatches = null
        migration.retry()

        assertEquals(MigrationState.Done(counts, counts, "Fonder-kopia-2026-12-07 (1).json"), migration.settled())
        assertEquals(600, transactionsOnServer().size)
    }

    @Test
    fun `appen dodas mitt i - nasta start ar Needed och flytten gors om utan dubbletter`() = runTest(dispatcher) {
        legacy.payload = roomData(transactions = 600)
        server.failAfterBatches = 1
        val first = migration()
        first.settled()
        first.start()
        first.settled()
        // Första batchen: fonden och 499 köp.
        assertEquals(499, transactionsOnServer().size)

        // En ny process: ingen markör någonstans, så flytten behövs fortfarande.
        server.failAfterBatches = null
        val second = migration()
        val counts = MigrationCounts(funds = 1, transactions = 600, settings = 1)
        assertEquals(MigrationState.Needed(counts), second.settled())

        second.start()

        assertTrue(second.settled() is MigrationState.Done)
        assertEquals(600, transactionsOnServer().size)
        assertEquals(legacy.payload, UserCollections(data.collections).read().getOrThrow().toBackupPayload(exportedAtEpochMillis = 1))
    }

    @Test
    fun `det som lases tillbaka stammer inte - VERIFY_FAILED och ingen markor`() = runTest(dispatcher) {
        legacy.payload = roomData()
        server.tamper = { path, doc -> if (path.endsWith("/${FonderDb.TRANSACTIONS.name}/2")) doc + ("shares" to 99.0) else doc }
        val migration = migration()
        migration.settled()

        migration.start()

        assertEquals(MigrationState.Failed(Reason.VERIFY_FAILED, MigrationCounts(funds = 1, transactions = 2, settings = 1), 4, copySaved = true), migration.settled())
        assertNull(marker())
        assertNull(preferences.roomMigrationUid())
    }

    @Test
    fun `offline nar markoren ska skrivas - Failed OFFLINE med allt skrivet`() = runTest(dispatcher) {
        legacy.payload = roomData()
        // Datan (en batch) går igenom; markören, skrivningen efter användardokumentet, gör det inte.
        server.failAfterBatches = 1
        val migration = migration()
        migration.settled()

        migration.start()

        val failed = migration.settled() as MigrationState.Failed
        assertEquals(Reason.OFFLINE, failed.reason)
        assertEquals(4, failed.written)
        assertNull(marker())
    }

    @Test
    fun `kontobyte fore flytten - kontrollen gors om och flytten skriver under det nya kontot`() = runTest(dispatcher) {
        legacy.payload = roomData()
        val migration = migration()
        assertTrue(migration.settled() is MigrationState.Needed)

        data.userScope.uid.value = "uid-annan"
        data.userScope.setVersion(FonderDb.SCHEMA.currentVersion)
        runCurrent()
        assertTrue(migration.settled() is MigrationState.Needed)
        migration.start()

        val done = migration.settled()
        assertTrue(done.toString(), done is MigrationState.Done)
        assertEquals(2, transactionsOnServer("uid-annan").size)
        assertTrue(transactionsOnServer(uid).isEmpty())
        assertNotNull(marker("uid-annan"))
        assertEquals("uid-annan", preferences.roomMigrationUid())
    }

    @Test
    fun `kontobyte efter flytten - ett annat konto borjar tomt`() = runTest(dispatcher) {
        legacy.payload = roomData()
        val migration = migration()
        migration.settled()
        migration.start()
        migration.settled()
        migration.finish()
        val writes = server.batches.size

        data.userScope.uid.value = null
        runCurrent()
        assertEquals(MigrationState.Checking, migration.state.value)
        data.userScope.uid.value = "uid-annan"
        data.userScope.setVersion(FonderDb.SCHEMA.currentVersion)

        assertEquals(MigrationState.NotNeeded, migration.settled())
        assertEquals(writes, server.batches.size)
        assertTrue(transactionsOnServer("uid-annan").isEmpty())
    }

    @Test
    fun `start gor inget utom fran Needed`() = runTest(dispatcher) {
        val migration = migration()
        assertEquals(MigrationState.NotNeeded, migration.settled())

        migration.start()
        migration.retry()
        runCurrent()

        assertEquals(MigrationState.NotNeeded, migration.state.value)
        assertTrue(server.batches.isEmpty())
        assertTrue(copies.files.isEmpty())
    }

    // --- Markörens form (rules) ---

    @Test
    fun `markoren har exakt formen i rules`() {
        val counts = MigrationCounts(funds = 3, transactions = 40, switchWatches = 2, suggestionRecords = 7, suggestionDismissals = 1, settings = 1)
        val user = mapOf(SchemaPolicy.FIELD to 1L) + roomMigrationMarker(counts, Instant.parse("2026-12-07T10:00:00Z"), "2.0.0")

        assertEquals(emptyList<Any>(), FonderRules.validate(FonderRules.USERS, "uid", user))
        val inner = user.getValue(DefaultRoomMigration.ROOM_MIGRATION_FIELD) as Map<*, *>
        assertEquals(setOf("completedAt", "counts", "appVersion"), inner.keys)
        assertEquals(FonderDb.COLLECTIONS.map { it.name }.toSet(), (inner["counts"] as Map<*, *>).keys)
        assertEquals(counts.total.toLong(), (inner["counts"] as Map<*, *>).values.sumOf { it as Long })
    }

    @Test
    fun `rules nekar en markor med fel form - kontrollen ar skarp`() {
        val marker = roomMigrationMarker(MigrationCounts(), Instant.parse("2026-12-07T10:00:00Z"), "2.0.0")
            .getValue(DefaultRoomMigration.ROOM_MIGRATION_FIELD) as Map<*, *>
        val wrong = listOf(
            marker + ("extra" to 1L),
            marker + ("completedAt" to "igår"),
            marker + ("counts" to mapOf("okand" to 1L)),
            marker + ("counts" to mapOf(FonderDb.FUNDS.name to -1L)),
            marker - "completedAt"
        )
        for (doc in wrong) {
            val user = mapOf(SchemaPolicy.FIELD to 1L, DefaultRoomMigration.ROOM_MIGRATION_FIELD to doc)
            assertTrue(doc.toString(), FonderRules.validate(FonderRules.USERS, "uid", user).isNotEmpty())
        }
    }

    @Test
    fun `tom sakerhetskopia - ocksa med en annan exporttid och temat Auto`() {
        assertTrue(BackupPayload(exportedAtEpochMillis = 42).isEmpty())
        assertTrue(BackupPayload(exportedAtEpochMillis = 42, themeMode = ThemeMode.AUTO).isEmpty())
        assertTrue(!BackupPayload(exportedAtEpochMillis = 42, notificationsEnabled = true).isEmpty())
        assertTrue(!BackupPayload(exportedAtEpochMillis = 42, funds = listOf(fund)).isEmpty())
        assertEquals(0, countsOf(UserData(settings = AppSettings(themeMode = ThemeMode.AUTO))).settings)
        assertEquals(1, countsOf(UserData(settings = AppSettings(notificationsEnabled = true))).settings)
    }
}
