package se.kodhast.fonder.data.firestore

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.data.firestore.FirestoreFixture.applyTo
import se.kodhast.fonder.testing.repoJson

/**
 * [FonderRules] godtar det codecs skriver och fäller samma brott som `firestore.rules` – fallen i
 * `tools/db/test/fixtures/violations.json`, som rules-testet kör mot emulatorn. Samlingarna och databasen är desamma
 * som i `tools/db/db.config.json`.
 */
class FonderRulesTest {

    @Test
    fun `varje kodat fixturdokument och anvandardokumentet godtas`() {
        for (collection in FonderDb.COLLECTIONS) {
            val (id, data) = FirestoreFixture.document(collection.name)
            assertEquals(collection.name, emptyList<Any>(), FonderRules.validate(collection.name, id, data))
        }
        assertEquals(emptyList<Any>(), FonderRules.validate(FonderRules.USERS, "uid-test", FirestoreFixture.user))
    }

    @Test
    fun `varje brott som rules nekar falls ocksa av tabellen och namner faltet`() {
        for (case in FirestoreFixture.violationCases) {
            val (id, data) = FirestoreFixture.document(case.collection)
            val violations = FonderRules.validate(case.collection, id, case.applyTo(data))
            assertTrue("${case.collection}.${case.field}", violations.any { it.field.startsWith(case.field) })
        }
    }

    @Test
    fun `felen namner langder och tal men aldrig texten`() {
        val (id, data) = FirestoreFixture.document(FonderDb.FUNDS.name)
        val secret = "Hemligt fondnamn ".repeat(40)

        val violations = FonderRules.validate(FonderDb.FUNDS.name, id, data + mapOf("name" to secret, "instrumentType" to "Hemligt"))

        assertEquals(listOf("name", "instrumentType"), violations.map { it.field })
        assertFalse(violations.toString(), violations.any { "Hemligt" in it.reason })
    }

    @Test
    fun `numeriska samlingar kraver id 1 till 2^53-1, installningarna bara app`() {
        for (name in FonderDb.LONG_ID_COLLECTIONS) {
            for (id in FirestoreFixture.validLongIds) assertTrue("$name/$id", FonderRules.isValidId(name, id))
            for (id in FirestoreFixture.invalidLongIds) assertFalse("$name/$id", FonderRules.isValidId(name, id))
        }
        assertEquals(listOf("ogiltigt dokument-id (5 tecken)"), FonderRules.validate(FonderDb.SETTINGS.name, "annat", emptyMap()).map { it.reason })
        assertTrue(FonderRules.isValidId(FonderDb.FUNDS.name, "SHB0000442"))
        assertFalse(FonderRules.isValidId(FonderDb.FUNDS.name, "a/b"))
    }

    @Test
    fun `hogst 40 falt pa toppniva`() {
        val (id, data) = FirestoreFixture.document(FonderDb.FUNDS.name)
        val full = data + (data.size until FonderRules.MAX_FIELDS).associate { "x$it" to it.toLong() }

        assertEquals(emptyList<Any>(), FonderRules.validate(FonderDb.FUNDS.name, id, full))
        assertEquals(1, FonderRules.validate(FonderDb.FUNDS.name, id, full + ("enForMycket" to 1L)).size)
    }

    @Test
    fun `samlingarna, databasen och formatet ar desamma som i verktygens db-config`() {
        val config = repoJson("tools/db/db.config.json").jsonObject
        val configured = config.getValue("collections").jsonArray.map { it.jsonObject }

        assertEquals(FonderDb.COLLECTIONS.map { it.name }, configured.map { it.getValue("name").jsonPrimitive.content })
        assertEquals(
            FonderDb.COLLECTIONS.map { FonderDb.PATHS.collection("{uid}", it.name) },
            configured.map { it.getValue("path").jsonPrimitive.content }
        )
        assertEquals(FonderDb.DATABASE_ID, config.getValue("databaseId").jsonPrimitive.content)
        assertEquals(FonderDb.PATHS.root, config.getValue("root").jsonPrimitive.content)
        assertEquals(FonderDb.SCHEMA.currentVersion.toString(), config.getValue("schema").jsonObject.getValue("currentVersion").jsonPrimitive.content)
    }
}
