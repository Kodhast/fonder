package se.kodhast.fonder.data.repository

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.db.testing.FakeCollections
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.data.firestore.AppSettingsCodec
import se.kodhast.fonder.data.firestore.FonderDb
import se.kodhast.fonder.data.firestore.FonderRules
import se.kodhast.fonder.data.firestore.FundCodec
import se.kodhast.fonder.data.firestore.SuggestionDismissalCodec
import se.kodhast.fonder.data.firestore.UserCollections
import se.kodhast.fonder.data.firestore.UserData
import se.kodhast.fonder.domain.model.ThemeMode

/**
 * Rundturen `BackupPayload` → Firestore-dokument → `BackupPayload` (regel 1, ADR-002, #341 steg B): säkerhetskopian med
 * varje fält satt ([fullBackupPayload]) skrivs med samlingstabellen till db-bibliotekets `FakeCollections` och läses
 * tillbaka utan skillnad – utöver de två som [toUserData] beskriver. Och fältvakten: varje fält i [BackupPayload] har en
 * plats i Firestore.
 */
class BackupDocumentsTest {

    @Test
    fun `varje falt i sakerhetskopian overlever rundturen genom Firestore-dokumenten`() = runTest {
        val payload = fullBackupPayload()
        val collections = UserCollections(FakeCollections(schema = FonderDb.SCHEMA))

        collections.write(payload.toUserData()).getOrThrow()
        val restored = collections.read().getOrThrow().toBackupPayload(payload.exportedAtEpochMillis)

        assertEquals(payload.asStoredInFirestore(), restored.asStoredInFirestore())
        // Kandidaterna står kvar i sin ordning, knutna till sin bevakning och sitt förslag.
        assertEquals(payload.switchWatches.map { w -> w.candidates.map { it.isin to it.watchId } }, restored.switchWatches.sortedBy { it.id }.map { w -> w.candidates.map { it.isin to it.watchId } })
        assertEquals(payload.suggestionRecords.map { r -> r.candidates.map { it.isin to it.recordId } }, restored.suggestionRecords.sortedBy { it.id }.map { r -> r.candidates.map { it.isin to it.recordId } })
    }

    @Test
    fun `varje skrivet dokument godtas av rules`() = runTest {
        val fake = FakeCollections(schema = FonderDb.SCHEMA)
        UserCollections(fake).write(fullBackupPayload().toUserData()).getOrThrow()

        val uid = checkNotNull(fake.scope.uid.value)
        for (collection in FonderDb.COLLECTIONS) {
            val stored = fake.store.documents.value[FonderDb.PATHS.collection(uid, collection.name)].orEmpty()
            assertTrue(collection.name, stored.isNotEmpty())
            for ((id, doc) in stored) assertEquals("${collection.name}/$id", emptyList<Any>(), FonderRules.validate(collection.name, id, doc))
        }
    }

    @Test
    fun `en tom sakerhetskopia ar en tom anvandare och tillbaka`() = runTest {
        val empty = BackupPayload(exportedAtEpochMillis = 1)
        val collections = UserCollections(FakeCollections(schema = FonderDb.SCHEMA))

        collections.write(empty.toUserData()).getOrThrow()

        assertEquals(empty, collections.read().getOrThrow().toBackupPayload(1))
    }

    @Test
    fun `ett tema som inte ar valt eller okant blir AUTO i filen`() {
        for (stored in listOf(emptyMap(), mapOf("themeMode" to "SVART"))) {
            val read = AppSettingsCodec.decode(AppSettings.ID, stored).value

            assertNull(read.themeMode)
            assertEquals(ThemeMode.AUTO, UserData(settings = read).toBackupPayload(0).themeMode)
        }
    }

    @Test
    fun `faltvakten - varje falt i BackupPayload har en plats i Firestore`() {
        val descriptor = BackupPayload.serializer().descriptor
        val fields = (0 until descriptor.elementsCount).map(descriptor::getElementName).toSet()
        val fileOnly = setOf("formatVersion", "exportedAtEpochMillis")
        val collections = FonderDb.COLLECTIONS.map { it.name }.toSet() - FonderDb.SETTINGS.name
        val settings = AppSettingsCodec.encode(AppSettingsCodec.keyed(AppSettings())).keys

        assertEquals(fields, fileOnly + collections + settings)
        assertEquals(emptySet<String>(), fileOnly intersect (collections + settings))
    }

    /**
     * Payloaden som Firestore bär den: listorna i dokument-id-ordning och kandidaterna utan Room-radid – samma skillnader
     * som en återställning från fil redan ger.
     */
    private fun BackupPayload.asStoredInFirestore() = copy(
        funds = funds.sortedBy(FundCodec::idOf),
        transactions = transactions.sortedBy { it.id.toString() },
        switchWatches = switchWatches.sortedBy { it.id.toString() }.map { watch -> watch.copy(candidates = watch.candidates.map { it.copy(id = 0) }) },
        suggestionRecords = suggestionRecords.sortedBy { it.id.toString() }.map { record -> record.copy(candidates = record.candidates.map { it.copy(id = 0) }) },
        suggestionDismissals = suggestionDismissals.sortedBy(SuggestionDismissalCodec::idOf)
    )
}
