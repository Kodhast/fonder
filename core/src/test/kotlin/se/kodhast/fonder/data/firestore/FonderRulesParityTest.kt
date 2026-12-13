package se.kodhast.fonder.data.firestore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import se.kodhast.db.schema.DocumentRules.Check
import se.kodhast.db.schema.DocumentRules.Shape
import se.kodhast.db.schema.SafeIds
import se.kodhast.fonder.testing.repoFile

/**
 * `firestore.rules` och [FonderRules] är samma regler (ADR-002 punkt 3): testet läser rules – varje `valid…`-funktion och
 * de hjälpfunktioner den anropar – och kräver samma fält, typer, krav, enumlistor och gränser per samling, samma
 * id-regler och samma textgräns. Rules är facit; ändras den ena ska den andra ändras i samma PR.
 *
 * Läsaren känner bara de uttryck Fonders rules använder; ett fält i rules som den inte förstår fäller testet i stället
 * för att hoppas över.
 */
class FonderRulesParityTest {
    private val rules = repoFile("firestore.rules").readText()

    /** Funktionerna i rules: namn → parameter och `return`-uttrycket på en rad. */
    private val functions: Map<String, Pair<String, String>> = Regex("""function (\w+)\(([^)]*)\) \{\s*return (.*?);\s*\}""", RegexOption.DOT_MATCHES_ALL)
        .findAll(rules)
        .associate { m -> m.groupValues[1] to (m.groupValues[2] to m.groupValues[3].replace(Regex("\\s+"), " ")) }

    /** Samlingarna i rules: namn → villkoret för `create, update`. */
    private val writes: Map<String, String> = Regex("""match /(\w+)/\{(?:id|uid)\} \{\s*allow get, delete: [^;]+;\s*(?:allow list: [^;]+;\s*)?allow create, update: if ([^;]+);""")
        .findAll(rules)
        .associate { m -> m.groupValues[1] to m.groupValues[2] }

    @Test
    fun `samma samlingar och samma id-regler`() {
        assertEquals((listOf(FonderRules.USERS) + FonderDb.COLLECTIONS.map { it.name }).toSet(), writes.keys)
        assertEquals(FonderDb.LONG_ID_COLLECTIONS, writes.filterValues { "isLongId(id)" in it }.keys)
        assertTrue(body("validSettings").contains("docId == '${AppSettings.ID}'"))

        val longId = body("isLongId")
        assertTrue(longId, longId.contains("id.matches('${LongIds.PATTERN}')"))
        assertEquals(SafeIds.MAX_SAFE, Regex("""int\(id\) <= (\d+)""").find(longId)?.groupValues?.get(1)?.toLong())
    }

    @Test
    fun `samma textgrans och samma tak for antal falt`() {
        assertEquals(FonderRules.MAX_SHORT.toString(), body("maxShort"))
        assertEquals(FonderRules.MAX_SHORT, FonderRules.RULES.limits.short)
        assertEquals("request.resource.data.size() <= ${FonderRules.MAX_FIELDS}", body("maxFields"))
        assertEquals(FonderRules.MAX_FIELDS, FonderRules.RULES.maxFields)
    }

    @Test
    fun `samma falt, typer, krav, enumlistor och granser i varje samling`() {
        for ((collection, condition) in writes) {
            val function = checkNotNull(Regex("""(valid\w+)\(""").find(condition)) { "$collection: ingen valid-funktion" }.groupValues[1]
            val parsed = parse(function)
            assertTrue("$collection: maxFields()", parsed.maxFields)
            val table = Shape(FonderRules.RULES.fields.getValue(collection), FonderRules.RULES.required[collection].orEmpty())
            assertShape(collection, collection, parsed, table)
        }
    }

    // ---- Rules som modell ----

    private sealed interface Rule {
        val required: Boolean

        data class Typed(val type: String, override val required: Boolean) : Rule

        data class Min(val min: Long, override val required: Boolean = false) : Rule

        data class Range(val range: IntRange) : Rule {
            override val required = false
        }

        data class NumberIn(val range: ClosedFloatingPointRange<Double>) : Rule {
            override val required = false
        }

        data class OneOf(val values: Set<String>, override val required: Boolean) : Rule

        data class ListMax(val max: Int) : Rule {
            override val required = false
        }

        data class Nested(val function: String, override val required: Boolean) : Rule
    }

    private class Parsed(val fields: Map<String, Rule>, val keys: List<String>?, val maxFields: Boolean)

    private fun body(function: String): String = checkNotNull(functions[function]) { "rules saknar $function" }.second

    /** Uttrycken i [function] som fältregler; det som inte förstås lämnar kvar en fältåtkomst och fäller testet. */
    private fun parse(function: String): Parsed {
        var rest = body(function)
        val fields = linkedMapOf<String, Rule>()

        // Fältets namn står i den första åtkomsten: grupp [key] eller [key] + 1 (`field('x')` eller `p.get('x', null)`).
        fun take(pattern: String, key: Int = 1, rule: (MatchResult) -> Rule) {
            val regex = Regex(pattern.replace("ACC", ACCESS))
            regex.findAll(rest).forEach { m -> fields[(m.groups[key] ?: m.groups[key + 1])!!.value] = rule(m) }
            rest = regex.replace(rest, " ")
        }
        fun list(text: String) = Regex("'([^']*)'").findAll(text).map { it.groupValues[1] }.toList()
        val schemaVersion = Regex("""data\(\)\.get\('(\w+)', null\) is int && data\(\)\.\w+ >= (\d+)""")
        schemaVersion.find(rest)?.let { fields[it.groupValues[1]] = Rule.Min(it.groupValues[2].toLong(), required = true) }
        rest = schemaVersion.replace(rest, " ")
        take("""\(ACC == null \|\| (\w+)\(ACC\)\)""") { Rule.Nested(it.groupValues[3], required = false) }
        take("""nullOrShort\(ACC\)""") { Rule.Typed("text", false) }
        take("""short\(ACC\)""") { Rule.Typed("text", true) }
        take("""nullOrInt\(ACC\)""") { Rule.Typed("int", false) }
        take("""nullOrMin\(ACC, (-?\d+)\)""") { Rule.Min(it.groupValues[3].toLong()) }
        take("""nullOrRange\(ACC, (-?\d+), (-?\d+)\)""") { Rule.Range(it.groupValues[3].toInt()..it.groupValues[4].toInt()) }
        take("""nullOrNumberIn\(ACC, ([\d.]+), ([\d.]+)\)""") { Rule.NumberIn(it.groupValues[3].toDouble()..it.groupValues[4].toDouble()) }
        take("""nullOrNumber\(ACC\)""") { Rule.Typed("number", false) }
        take("""nullOrBool\(ACC\)""") { Rule.Typed("bool", false) }
        take("""nullOrTimestamp\(ACC\)""") { Rule.Typed("timestamp", false) }
        take("""nullOrIn\(ACC, \[([^\]]*)\]\)""") { Rule.OneOf(list(it.groupValues[3]).toSet(), required = false) }
        take("""nullOrList\(ACC, (\d+)\)""") { Rule.ListMax(it.groupValues[3].toInt()) }
        take("""ACC in \[([^\]]*)\]""") { Rule.OneOf(list(it.groupValues[3]).toSet(), required = true) }
        take("""ACC is (int|number|timestamp|bool|string)""") { Rule.Typed(if (it.groupValues[3] == "string") "text" else it.groupValues[3], true) }
        take("""(\w+)\(ACC\)""", key = 2) { Rule.Nested(it.groupValues[1].also { name -> check(name in functions) }, required = true) }
        if ("stamps()" in rest) listOf("updatedAt", "createdAt").forEach { fields[it] = Rule.Typed("timestamp", false) }
        val keys = Regex("""\w+\.keys\(\)\.hasOnly\(\[([^\]]*)\]\)""").find(rest)?.let { list(it.groupValues[1]) }
        if (Regex(ACCESS).containsMatchIn(rest) || "data()" in rest) fail("$function: uttryck som testet inte känner: $rest")
        return Parsed(fields, keys, maxFields = "maxFields()" in rest)
    }

    // ---- Jämförelsen ----

    private fun assertShape(collection: String, path: String, parsed: Parsed, table: Shape) {
        assertEquals("$path: fälten", parsed.fields.keys, table.fields.keys)
        assertEquals("$path: krävda fält", parsed.fields.filterValues { it.required }.keys, table.required)
        assertEquals("$path: stängt objekt", parsed.keys != null, table.closed)
        parsed.keys?.let { assertEquals("$path: nycklarna", it.toSet(), table.fields.keys) }
        for ((field, rule) in parsed.fields) assertField(collection, "$path.$field", field, rule, table.fields.getValue(field))
    }

    private fun assertField(collection: String, path: String, field: String, rule: Rule, check: Check) {
        val expected: Check = when (rule) {
            is Rule.Typed -> when (rule.type) {
                "text" -> Check.ShortText
                "int" -> Check.IntField
                "number" -> Check.NumberField
                "bool" -> Check.BoolField
                else -> Check.TimestampField
            }

            is Rule.Min -> Check.Min(rule.min)

            is Rule.Range -> Check.Range(rule.range)

            is Rule.NumberIn -> {
                assertEquals(path, rule.range, FonderRules.NUMBER_RANGES[collection]?.get(field))
                Check.NumberField
            }

            is Rule.OneOf -> {
                assertEquals(path, rule.values, (check as? Check.OneOf)?.values?.toSet())
                return
            }

            is Rule.ListMax -> {
                // En lista med objekt (ListOf) eller med texter (PatternList); elementen kan rules inte gå igenom.
                val max = when (check) {
                    is Check.ListOf -> check.max
                    is Check.PatternList -> check.max
                    else -> null
                }
                assertEquals(path, rule.max, max)
                return
            }

            is Rule.Nested -> return assertNested(collection, path, parse(rule.function), check)
        }
        assertEquals(path, expected, check)
    }

    /** Ett nästlat objekt: med fält som [Check.Nested], med bara tillåtna nycklar (målfördelningen) som [Check.TokenMap]. */
    private fun assertNested(collection: String, path: String, parsed: Parsed, check: Check) {
        when (check) {
            is Check.Nested -> assertShape(collection, path, parsed, check.shape)

            is Check.TokenMap -> {
                val keys = checkNotNull(parsed.keys) { "$path: rules har inga tillåtna nycklar" }
                assertTrue(path, parsed.fields.isEmpty())
                assertEquals(path, keys.size, check.max)
                assertTrue(path, keys.all { Regex(check.pattern).matches(it) })
            }

            else -> fail("$path: rules har ett objekt, tabellen $check")
        }
    }

    private companion object {
        /** En fältåtkomst: `field('x')` på toppnivå, `p.get('x', null)` i en hjälpfunktion. */
        const val ACCESS = """(?:field\('(\w+)'\)|\w+\.get\('(\w+)', null\))"""
    }
}
