package se.kodhast.fonder.data.firestore

import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.doubleOrNull
import se.kodhast.db.schema.encodeWire
import se.kodhast.db.schema.string
import se.kodhast.db.schema.stringOrNull
import se.kodhast.db.schema.wire
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType

/** `funds/{fundId}` (ADR-002): dokument-id = [Fund.fundId], övriga fält som i modellen och säkerhetskopian. */
object FundCodec : KeyedCodec<Fund>() {
    override fun idOf(value: Fund): String = value.fundId

    override fun encodeValue(value: Fund): Doc = mapOf(
        "name" to value.name,
        "currency" to value.currency,
        "isin" to value.isin,
        "fondlistaFundId" to value.fondlistaFundId,
        "instrumentType" to value.instrumentType.encodeWire(),
        "manualFeePercent" to value.manualFeePercent
    )

    override fun decodeValue(id: String, doc: Doc): Fund = Fund(
        fundId = id,
        name = doc.string("name"),
        currency = doc.string("currency", DEFAULT_CURRENCY),
        isin = doc.stringOrNull("isin"),
        fondlistaFundId = doc.stringOrNull("fondlistaFundId"),
        instrumentType = doc.wire("instrumentType", InstrumentType.FUND),
        manualFeePercent = doc.doubleOrNull("manualFeePercent")
    )

    /** Som defaulten i [Fund]: en fond utan valuta är i kronor. */
    private const val DEFAULT_CURRENCY = "SEK"
}
