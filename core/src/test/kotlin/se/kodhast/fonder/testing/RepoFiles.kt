package se.kodhast.fonder.testing

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** En fil i repot. Arbetskatalogen för `:core:test` är modulens katalog; filerna ligger i repots rot. */
fun repoFile(path: String): File = File("..", path)

/** JSON-filen [path] i repot. */
fun repoJson(path: String): JsonElement = Json.parseToJsonElement(repoFile(path).readText())

/**
 * JSON som Firestore lämnar värdena: heltal som `Long`, tal med decimaler som `Double`, objekt som `Map` i filens
 * ordning och listor som `List`.
 */
fun JsonElement.toStoredValue(): Any? = when (this) {
    is JsonObject -> mapValues { (_, value) -> value.toStoredValue() }

    is JsonArray -> map { it.toStoredValue() }

    JsonNull -> null

    is JsonPrimitive -> when {
        isString -> content
        booleanOrNull != null -> booleanOrNull
        content.any { it in ".eE" } -> content.toDouble()
        else -> content.toLong()
    }
}
