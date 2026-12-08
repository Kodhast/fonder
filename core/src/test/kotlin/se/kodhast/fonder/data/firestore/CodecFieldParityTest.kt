package se.kodhast.fonder.data.firestore

import kotlinx.serialization.KSerializer
import org.junit.Assert.assertEquals
import org.junit.Test
import se.kodhast.db.schema.Doc
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.RiskProfileAnswers
import se.kodhast.fonder.domain.model.SuggestionCandidate
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.Transaction

/**
 * Fältvakten för Firestore (regel 1): varje fält som en domänmodell har i säkerhetskopian (`BackupPayload`, samma
 * serialiserare) har en plats i sin codec – som fält eller som dokument-id. Får modellen ett nytt fält faller testet
 * tills codecen, `firestore.rules`, [FonderRules] och fixturen har det. Inställningarnas fält mot `BackupPayload` vaktas
 * i `:app` (`BackupDocumentsTest`).
 */
class CodecFieldParityTest {

    @Test
    fun `varje falt i domanmodellerna har en plats i codecen`() {
        val encoded = FonderDb.COLLECTIONS.associate { it.name to encodedFixture(it) }
        fun keys(collection: String) = encoded.getValue(collection).keys
        fun first(collection: String, list: String) = (encoded.getValue(collection).getValue(list) as List<*>).first() as Doc
        fun nested(collection: String, field: String) = encoded.getValue(collection).getValue(field) as Doc

        // Modellens fält, minus de som är dokumentets id eller förälderns – de lagras inte som fält.
        assertFields(Fund.serializer(), keys(FonderDb.FUNDS.name), "fundId")
        assertFields(Transaction.serializer(), keys(FonderDb.TRANSACTIONS.name), "id")
        assertFields(SwitchWatch.serializer(), keys(FonderDb.SWITCH_WATCHES.name), "id")
        assertFields(SwitchWatchCandidate.serializer(), first(FonderDb.SWITCH_WATCHES.name, "candidates").keys, "id", "watchId")
        assertFields(SuggestionRecord.serializer(), keys(FonderDb.SUGGESTION_RECORDS.name), "id")
        assertFields(SuggestionCandidate.serializer(), first(FonderDb.SUGGESTION_RECORDS.name, "candidates").keys, "id", "recordId")
        assertFields(SuggestionDismissal.serializer(), keys(FonderDb.SUGGESTION_DISMISSALS.name))
        val profile = nested(FonderDb.SETTINGS.name, "riskProfile")
        assertFields(RiskProfile.serializer(), profile.keys)
        assertFields(RiskProfileAnswers.serializer(), (profile.getValue("answers") as Doc).keys)
        assertFields(TargetPortfolio.serializer(), nested(FonderDb.SETTINGS.name, "targetPortfolio").keys)
        assertFields(TargetWeight.serializer(), ((nested(FonderDb.SETTINGS.name, "targetPortfolio").getValue("weights") as List<*>).first() as Doc).keys)
    }

    @Test
    fun `codecen skriver varje falt aven utan varde, sa att en merge tommer det anvandaren tomt`() {
        for (collection in FonderDb.COLLECTIONS) {
            assertEquals(collection.name, encodedFixture(collection).keys, encodedEmpty(collection).keys)
        }
    }

    private fun assertFields(serializer: KSerializer<*>, encoded: Set<String>, vararg ids: String) {
        val descriptor = serializer.descriptor
        assertEquals(descriptor.serialName, (0 until descriptor.elementsCount).map(descriptor::getElementName).toSet() - ids.toSet(), encoded)
    }

    private fun <T> encodedFixture(collection: FonderCollection<T>): Doc {
        val (id, data) = FirestoreFixture.document(collection.name)
        return collection.codec.encode(collection.codec.decode(id, data))
    }

    private fun <T> encodedEmpty(collection: FonderCollection<T>): Doc = collection.codec.encode(collection.codec.decode(FirestoreFixture.document(collection.name).first, emptyMap()))
}
