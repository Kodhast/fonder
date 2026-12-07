package se.kodhast.fonder.data.firestore

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import se.kodhast.db.schema.Doc
import se.kodhast.fonder.testing.repoJson
import se.kodhast.fonder.testing.toStoredValue

/**
 * Wire-formatets facit (ADR-002) ur `tools/db/test/fixtures/`, samma filer som rules- och verktygstesterna i `tools/db`
 * läser: ett dokument per samling med varje fält satt, som codecs skriver det (`documents.json`), och brotten mot rules
 * (`violations.json`). Påhittad data.
 */
object FirestoreFixture {
    private val documents = repoJson("tools/db/test/fixtures/documents.json").jsonObject
    private val violations = repoJson("tools/db/test/fixtures/violations.json").jsonObject

    /** Användardokumentet `users/{uid}`. */
    val user: Doc = documents.getValue("user").doc()

    /** Samlingens dokument: id och data. */
    fun document(collection: String): Pair<String, Doc> {
        val (id, data) = documents.getValue(collection).jsonArray
        return id.jsonPrimitive.content to data.doc()
    }

    /** Ett brott: samlingen, fältet och värdet – [MISSING] = fältet tas bort. */
    data class Violation(val collection: String, val field: String, val value: Any?)

    /** Markör för ett fält som tas bort i ett [Violation]. */
    val MISSING = Any()

    val violationCases: List<Violation> = violations.getValue("fields").jsonArray.map { case ->
        val (collection, field, value) = case.jsonArray
        Violation(collection.jsonPrimitive.content, field.jsonPrimitive.content, expand(value))
    }

    val validLongIds: List<String> = violations.longIds("valid")
    val invalidLongIds: List<String> = violations.longIds("invalid")

    /** [base] med fallets fält ändrat eller borttaget. */
    fun Violation.applyTo(base: Doc): Doc = if (value === MISSING) base - field else base + (field to value)

    private fun JsonObject.longIds(key: String) = getValue("longIds").jsonObject.getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun JsonElement.doc(): Doc = jsonObject.mapValues { (_, value) -> value.toStoredValue() }

    /** Fallvärdena: `$missing`, `$text` (n tecken) och `$repeat` (n kopior), som `expand` i `documents.mjs`. */
    private fun expand(value: JsonElement): Any? {
        val marker = value as? JsonObject
        return when {
            marker == null -> value.toStoredValue()
            "\$missing" in marker -> MISSING
            "\$text" in marker -> "x".repeat(marker.getValue("\$text").jsonPrimitive.int)
            "\$repeat" in marker -> List(marker.getValue("\$repeat").jsonPrimitive.int) { expand(marker.getValue("of")) }
            else -> marker.mapValues { (_, nested) -> expand(nested) }
        }
    }
}
