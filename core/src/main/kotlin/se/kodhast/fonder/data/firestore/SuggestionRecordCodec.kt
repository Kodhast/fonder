package se.kodhast.fonder.data.firestore

import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.boolOrNull
import se.kodhast.db.schema.docs
import se.kodhast.db.schema.double
import se.kodhast.db.schema.doubleOrNull
import se.kodhast.db.schema.encodeWire
import se.kodhast.db.schema.int
import se.kodhast.db.schema.intOrNull
import se.kodhast.db.schema.long
import se.kodhast.db.schema.longOrNull
import se.kodhast.db.schema.string
import se.kodhast.db.schema.stringOrNull
import se.kodhast.db.schema.wire
import se.kodhast.fonder.domain.model.SuggestionCandidate
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord

/**
 * `suggestionRecords/{id}` (ADR-002): dokument-id = [SuggestionRecord.id] som text, så att bevakningarnas
 * `sourceRecordId` pekar rätt; köpkandidaterna inbäddade i lagrad ordning. Kandidaternas Room-radid och `recordId`
 * lagras inte, av samma skäl som i [SwitchWatchCodec].
 */
object SuggestionRecordCodec : KeyedCodec<SuggestionRecord>() {
    override fun idOf(value: SuggestionRecord): String = LongIds.text(value.id)

    override fun encodeValue(value: SuggestionRecord): Doc = mapOf(
        "suggestedAtEpochDay" to value.suggestedAtEpochDay,
        "planIndex" to value.planIndex.toLong(),
        "sellIsin" to value.sellIsin,
        "buyIsin" to value.buyIsin,
        "sellNavAtSuggestion" to value.sellNavAtSuggestion,
        "buyNavAtSuggestion" to value.buyNavAtSuggestion,
        "switchValueKr" to value.switchValueKr,
        "followed" to value.followed,
        "batchEpochMillis" to value.batchEpochMillis,
        "kind" to value.kind.encodeWire(),
        "navEpochDay" to value.navEpochDay,
        "candidates" to value.candidates.map(::encodeCandidate)
    )

    override fun decodeValue(id: String, doc: Doc): SuggestionRecord {
        val recordId = LongIds.parse(id)
        return SuggestionRecord(
            id = recordId,
            suggestedAtEpochDay = doc.long("suggestedAtEpochDay"),
            planIndex = doc.int("planIndex"),
            sellIsin = doc.string("sellIsin"),
            buyIsin = doc.string("buyIsin"),
            sellNavAtSuggestion = doc.double("sellNavAtSuggestion"),
            buyNavAtSuggestion = doc.double("buyNavAtSuggestion"),
            switchValueKr = doc.doubleOrNull("switchValueKr"),
            followed = doc.boolOrNull("followed"),
            batchEpochMillis = doc.long("batchEpochMillis"),
            kind = doc.wire("kind", SuggestionKind.RISK_PLAN),
            navEpochDay = doc.longOrNull("navEpochDay"),
            candidates = doc.docs("candidates").map { decodeCandidate(recordId, it) }
        )
    }

    private fun encodeCandidate(candidate: SuggestionCandidate): Doc = mapOf(
        "isin" to candidate.isin,
        "name" to candidate.name,
        "position" to candidate.position.toLong(),
        "totalFee" to candidate.totalFee,
        "risk" to candidate.risk?.toLong(),
        "category" to candidate.category,
        "fundType" to candidate.fundType,
        "companyName" to candidate.companyName,
        "developmentOneYear" to candidate.developmentOneYear
    )

    private fun decodeCandidate(recordId: Long, doc: Doc) = SuggestionCandidate(
        recordId = recordId,
        isin = doc.string("isin"),
        name = doc.string("name"),
        position = doc.int("position"),
        totalFee = doc.doubleOrNull("totalFee"),
        risk = doc.intOrNull("risk"),
        category = doc.stringOrNull("category"),
        fundType = doc.stringOrNull("fundType"),
        companyName = doc.stringOrNull("companyName"),
        developmentOneYear = doc.doubleOrNull("developmentOneYear")
    )
}
