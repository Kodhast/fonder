package se.kodhast.fonder.data.firestore

import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.bool
import se.kodhast.db.schema.docs
import se.kodhast.db.schema.doubleOrNull
import se.kodhast.db.schema.encodeWire
import se.kodhast.db.schema.int
import se.kodhast.db.schema.intOrNull
import se.kodhast.db.schema.long
import se.kodhast.db.schema.longOrNull
import se.kodhast.db.schema.string
import se.kodhast.db.schema.stringOrNull
import se.kodhast.db.schema.wire
import se.kodhast.db.schema.wireOrNull
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.SwitchWatchCandidateSource
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason

/**
 * `switchWatches/{id}` (ADR-002): dokument-id = [SwitchWatch.id] som text, kandidaterna inbäddade i lagrad ordning.
 *
 * Kandidaternas Room-radid (`SwitchWatchCandidate.id`) och `watchId` lagras inte: `watchId` är bevakningens eget id och
 * sätts vid läsningen, och rad-id:t är Room-internt – säkerhetskopian numrerar redan om det vid återställning
 * (`FirestoreBackupRepository.restore`). Läst ur Firestore är det 0.
 */
object SwitchWatchCodec : KeyedCodec<SwitchWatch>() {
    override fun idOf(value: SwitchWatch): String = LongIds.text(value.id)

    override fun encodeValue(value: SwitchWatch): Doc = mapOf(
        "sellIsin" to value.sellIsin,
        "sellFundName" to value.sellFundName,
        "soldAtEpochDay" to value.soldAtEpochDay,
        "proceedsKr" to value.proceedsKr,
        "targetLevel" to value.targetLevel?.toLong(),
        "sourceRecordId" to value.sourceRecordId,
        "closedAtEpochDay" to value.closedAtEpochDay,
        "boughtIsin" to value.boughtIsin,
        "closeReason" to value.closeReason.encodeWire(),
        "candidates" to value.candidates.map(::encodeCandidate),
        "sellTransactionId" to value.sellTransactionId,
        "buyTransactionId" to value.buyTransactionId,
        "indexOnly" to value.indexOnly
    )

    override fun decodeValue(id: String, doc: Doc): SwitchWatch {
        val watchId = LongIds.parse(id)
        return SwitchWatch(
            id = watchId,
            sellIsin = doc.string("sellIsin"),
            sellFundName = doc.string("sellFundName"),
            soldAtEpochDay = doc.long("soldAtEpochDay"),
            proceedsKr = doc.doubleOrNull("proceedsKr"),
            targetLevel = doc.intOrNull("targetLevel"),
            sourceRecordId = doc.longOrNull("sourceRecordId"),
            closedAtEpochDay = doc.longOrNull("closedAtEpochDay"),
            boughtIsin = doc.stringOrNull("boughtIsin"),
            closeReason = doc.wireOrNull<SwitchWatchCloseReason>("closeReason"),
            candidates = doc.docs("candidates").map { decodeCandidate(watchId, it) },
            sellTransactionId = doc.longOrNull("sellTransactionId"),
            buyTransactionId = doc.longOrNull("buyTransactionId"),
            indexOnly = doc.bool("indexOnly")
        )
    }

    private fun encodeCandidate(candidate: SwitchWatchCandidate): Doc = mapOf(
        "isin" to candidate.isin,
        "name" to candidate.name,
        "navAtStart" to candidate.navAtStart,
        "navAtStartEpochDay" to candidate.navAtStartEpochDay,
        "source" to candidate.source.encodeWire(),
        "position" to candidate.position.toLong()
    )

    private fun decodeCandidate(watchId: Long, doc: Doc) = SwitchWatchCandidate(
        watchId = watchId,
        isin = doc.string("isin"),
        name = doc.string("name"),
        navAtStart = doc.doubleOrNull("navAtStart"),
        navAtStartEpochDay = doc.longOrNull("navAtStartEpochDay"),
        source = doc.wire("source", SwitchWatchCandidateSource.AUTO),
        position = doc.int("position")
    )
}
