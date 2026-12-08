package se.kodhast.fonder.data.firestore

import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.encodeWire
import se.kodhast.db.schema.long
import se.kodhast.db.schema.string
import se.kodhast.db.schema.wire
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionKind

/**
 * `suggestionDismissals/{id}` (ADR-002): ett avstående per sort och fondpar, som Room-tabellens nyckel. Dokument-id:t
 * byggs av nyckeln, `<sort>_<sälj>_<köp>` (`FEE_SE0000000001_SE0000000002`), så att samma avstående alltid hamnar i
 * samma dokument. I fondparet skrivs `%`, `_` och `/` som `%25`, `%5F` och `%2F`: id:t blir giltigt i Firestore och två
 * olika par kan aldrig få samma id. Fälten bär nyckeln också, så id:t tolkas aldrig vid läsning.
 */
object SuggestionDismissalCodec : KeyedCodec<SuggestionDismissal>() {
    override fun idOf(value: SuggestionDismissal): String = listOf(value.kind.wire, escape(value.sellIsin), escape(value.buyIsin)).joinToString(SEPARATOR)

    override fun encodeValue(value: SuggestionDismissal): Doc = mapOf(
        "sellIsin" to value.sellIsin,
        "buyIsin" to value.buyIsin,
        "kind" to value.kind.encodeWire(),
        "dismissedAtEpochDay" to value.dismissedAtEpochDay
    )

    override fun decodeValue(id: String, doc: Doc): SuggestionDismissal = SuggestionDismissal(
        sellIsin = doc.string("sellIsin"),
        buyIsin = doc.string("buyIsin"),
        kind = doc.wire("kind", SuggestionKind.RISK_PLAN),
        dismissedAtEpochDay = doc.long("dismissedAtEpochDay")
    )

    private const val SEPARATOR = "_"

    private fun escape(part: String): String = part.replace("%", "%25").replace(SEPARATOR, "%5F").replace("/", "%2F")
}
