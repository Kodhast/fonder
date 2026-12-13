package se.kodhast.fonder.data.firestore

import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.DocumentRules
import se.kodhast.db.schema.DocumentRules.Check
import se.kodhast.db.schema.DocumentRules.Shape
import se.kodhast.db.schema.DocumentRules.Violation
import se.kodhast.db.schema.WireEnum
import se.kodhast.db.schema.doubleOrNull
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.DownturnReaction
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.PrimaryGoal
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SwitchWatchCandidateSource
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.domain.model.TimeHorizon
import se.kodhast.fonder.domain.model.TransactionType

/**
 * `firestore.rules` i Kotlin (ADR-002): fälten, typerna, enumlistorna och gränserna per samling i db-bibliotekets
 * [DocumentRules], plus det rules kontrollerar som biblioteket 0.1.0 inte har en `Check` för – dokument-id:n
 * ([isValidId]) och talintervall ([NUMBER_RANGES]). `FonderRulesParityTest` läser rules och kräver att tabellen är
 * densamma; importen och flytten (steg D) kör [validate] på varje dokument innan något skrivs.
 *
 * Elementen i listor (kandidaterna, målportföljens vikter) kan rules inte gå igenom; deras form står bara här.
 */
object FonderRules {
    /** `maxShort()` i rules: fritext som fondnamn och ISIN. */
    const val MAX_SHORT = 500

    /** `maxFields()` i rules. */
    const val MAX_FIELDS = 40

    /** Användardokumentet `users/{uid}` (dataformatet och markören för flytten). */
    const val USERS = "users"

    /** Högst så många kandidater per bevakning och förslag (`nullOrList(…, 20)`). */
    const val MAX_CANDIDATES = 20

    /** Högst så många vikter i målportföljen (`nullOrList(…, 1000)`). */
    const val MAX_TARGET_WEIGHTS = 1000

    /** Bevakningstiden i dagar (SET-8), `nullOrRange(…, 1, 3650)`. */
    val WATCH_TTL_DAYS = 1..3650

    /** Talintervall per samling och fält (`nullOrNumberIn`), som [DocumentRules] 0.1.0 saknar en kontroll för. */
    val NUMBER_RANGES: Map<String, Map<String, ClosedFloatingPointRange<Double>>> = mapOf(
        FonderDb.FUNDS.name to mapOf("manualFeePercent" to 0.0..100.0)
    )

    private val stamps = mapOf("updatedAt" to Check.TimestampField, "createdAt" to Check.TimestampField)

    private val level = Check.Range(RiskProfileCodec.LEVELS)

    private inline fun <reified E> oneOf(): Check.OneOf where E : Enum<E>, E : WireEnum = Check.OneOf(DocumentRules.wires(enumValues<E>().toList()))

    private val roomMigration = Shape(
        fields = mapOf(
            "completedAt" to Check.TimestampField,
            "counts" to Check.Nested(Shape(FonderDb.COLLECTIONS.associate { it.name to Check.Min(0) }, closed = true)),
            "appVersion" to Check.ShortText
        ),
        required = setOf("completedAt", "counts"),
        closed = true
    )

    private val switchWatchCandidate = Shape(
        mapOf(
            "isin" to Check.AnyText,
            "name" to Check.AnyText,
            "navAtStart" to Check.NumberField,
            "navAtStartEpochDay" to Check.IntField,
            "source" to oneOf<SwitchWatchCandidateSource>(),
            "position" to Check.IntField
        )
    )

    private val suggestionCandidate = Shape(
        mapOf(
            "isin" to Check.AnyText,
            "name" to Check.AnyText,
            "position" to Check.IntField,
            "totalFee" to Check.NumberField,
            "risk" to Check.IntField,
            "category" to Check.AnyText,
            "fundType" to Check.AnyText,
            "companyName" to Check.AnyText,
            "developmentOneYear" to Check.NumberField
        )
    )

    private val riskProfile = Shape(
        mapOf(
            "targetAllocation" to Check.TokenMap("^[${RiskProfileCodec.LEVELS.first}-${RiskProfileCodec.LEVELS.last}]$", RiskProfileCodec.LEVELS.count(), Check.NumberField),
            "answers" to Check.Nested(Shape(mapOf("horizon" to oneOf<TimeHorizon>(), "reaction" to oneOf<DownturnReaction>(), "goal" to oneOf<PrimaryGoal>()))),
            "targetRiskLevel" to level
        )
    )

    private val targetPortfolio = Shape(
        mapOf("weights" to Check.ListOf(Shape(mapOf("fundId" to Check.AnyText, "weight" to Check.NumberField)), max = MAX_TARGET_WEIGHTS))
    )

    /** Tabellen; nycklarna är samlingarnas namn och [USERS]. */
    val RULES = DocumentRules(
        fields = mapOf(
            USERS to mapOf("schemaVersion" to Check.Min(FonderDb.SCHEMA.firstVersion), "roomMigration" to Check.Nested(roomMigration)) + stamps,
            FonderDb.FUNDS.name to mapOf(
                "name" to Check.ShortText,
                "currency" to Check.ShortText,
                "isin" to Check.ShortText,
                "fondlistaFundId" to Check.ShortText,
                "instrumentType" to oneOf<InstrumentType>(),
                "manualFeePercent" to Check.NumberField
            ) + stamps,
            FonderDb.TRANSACTIONS.name to mapOf(
                "fundId" to Check.ShortText,
                "type" to oneOf<TransactionType>(),
                "epochDay" to Check.IntField,
                "shares" to Check.NumberField,
                "pricePerShare" to Check.NumberField,
                "fee" to Check.NumberField,
                "dateEstimated" to Check.BoolField
            ) + stamps,
            FonderDb.SWITCH_WATCHES.name to mapOf(
                "sellIsin" to Check.ShortText,
                "sellFundName" to Check.ShortText,
                "soldAtEpochDay" to Check.IntField,
                "proceedsKr" to Check.NumberField,
                "targetLevel" to level,
                "sourceRecordId" to Check.IntField,
                "closedAtEpochDay" to Check.IntField,
                "boughtIsin" to Check.ShortText,
                "closeReason" to oneOf<SwitchWatchCloseReason>(),
                "candidates" to Check.ListOf(switchWatchCandidate, max = MAX_CANDIDATES),
                "sellTransactionId" to Check.IntField,
                "buyTransactionId" to Check.IntField,
                "indexOnly" to Check.BoolField
            ) + stamps,
            FonderDb.SUGGESTION_RECORDS.name to mapOf(
                "suggestedAtEpochDay" to Check.IntField,
                "planIndex" to Check.IntField,
                "sellIsin" to Check.ShortText,
                "buyIsin" to Check.ShortText,
                "sellNavAtSuggestion" to Check.NumberField,
                "buyNavAtSuggestion" to Check.NumberField,
                "switchValueKr" to Check.NumberField,
                "followed" to Check.BoolField,
                "batchEpochMillis" to Check.IntField,
                "kind" to oneOf<SuggestionKind>(),
                "navEpochDay" to Check.IntField,
                "candidates" to Check.ListOf(suggestionCandidate, max = MAX_CANDIDATES)
            ) + stamps,
            FonderDb.SUGGESTION_DISMISSALS.name to mapOf(
                "sellIsin" to Check.ShortText,
                "buyIsin" to Check.ShortText,
                "kind" to oneOf<SuggestionKind>(),
                "dismissedAtEpochDay" to Check.IntField
            ) + stamps,
            FonderDb.SETTINGS.name to mapOf(
                "riskProfile" to Check.Nested(riskProfile),
                "accountType" to oneOf<AccountType>(),
                "themeMode" to oneOf<ThemeMode>(),
                "chosenBenchmarkIsin" to Check.ShortText,
                "switchWatchTtlDays" to Check.Range(WATCH_TTL_DAYS),
                "targetPortfolio" to Check.Nested(targetPortfolio),
                "notificationsEnabled" to Check.BoolField,
                "fundSearchChoice" to Check.ShortText,
                "tradingPlatform" to Check.ShortText,
                "switchPlanEnabled" to Check.BoolField,
                "rebalanceDismissedAtEpochDay" to Check.IntField,
                "keptOutsideTargetFundIds" to Check.PatternList(".+", MAX_TARGET_WEIGHTS)
            ) + stamps
        ),
        required = mapOf(
            USERS to setOf("schemaVersion"),
            FonderDb.FUNDS.name to setOf("name"),
            FonderDb.TRANSACTIONS.name to setOf("fundId", "type", "epochDay", "shares", "pricePerShare"),
            FonderDb.SWITCH_WATCHES.name to setOf("sellIsin", "sellFundName", "soldAtEpochDay"),
            FonderDb.SUGGESTION_RECORDS.name to setOf("suggestedAtEpochDay", "planIndex", "sellIsin", "buyIsin", "sellNavAtSuggestion", "buyNavAtSuggestion"),
            FonderDb.SUGGESTION_DISMISSALS.name to setOf("sellIsin", "buyIsin", "dismissedAtEpochDay")
        ),
        maxFields = MAX_FIELDS,
        limits = DocumentRules.TextLimits(short = MAX_SHORT)
    )

    /**
     * Om rules släpper in dokument-id:t [id] i [collection]: numeriska samlingar 1..2^53-1 ([LongIds]), inställningarna
     * bara `app`, övriga varje id Firestore godtar.
     */
    fun isValidId(collection: String, id: String): Boolean = DocumentRules.isValidId(id) &&
        when (collection) {
            in FonderDb.LONG_ID_COLLECTIONS -> LongIds.isValid(id)
            FonderDb.SETTINGS.name -> id == AppSettings.ID
            else -> true
        }

    /**
     * **Alla** brott mot rules i dokumentet [doc] med id:t [id] i [collection] vid `create`; tom = rules godtar det.
     * Felen nämner fält, längder och tal – aldrig text (persondata).
     */
    fun validate(collection: String, id: String, doc: Doc): List<Violation> {
        val idViolation = if (isValidId(collection, id)) emptyList() else listOf(Violation("", "ogiltigt dokument-id (${id.length} tecken)"))
        val ranges = NUMBER_RANGES[collection].orEmpty().mapNotNull { (field, range) ->
            doc.doubleOrNull(field)?.takeIf { it !in range }?.let { Violation(field, "utanför intervallet $range: $it") }
        }
        return idViolation + RULES.validate(collection, doc) + ranges
    }
}
