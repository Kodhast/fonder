package se.kodhast.fonder.data.firestore

import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.bool
import se.kodhast.db.schema.double
import se.kodhast.db.schema.encodeWire
import se.kodhast.db.schema.long
import se.kodhast.db.schema.string
import se.kodhast.db.schema.wire
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * `transactions/{id}` (ADR-002): dokument-id = [Transaction.id] som text ([LongIds]), så att bevakningarnas
 * `sellTransactionId`/`buyTransactionId` pekar rätt.
 *
 * En okänd [Transaction.type] läses som köp: rules släpper bara in `KOP` och `SALJ`, och ett nytt värde kräver höjd
 * `schemaVersion`, som gör en äldre app skrivskyddad – så det möter bara data skriven förbi rules.
 */
object TransactionCodec : KeyedCodec<Transaction>() {
    override fun idOf(value: Transaction): String = LongIds.text(value.id)

    override fun encodeValue(value: Transaction): Doc = mapOf(
        "fundId" to value.fundId,
        "type" to value.type.encodeWire(),
        "epochDay" to value.epochDay,
        "shares" to value.shares,
        "pricePerShare" to value.pricePerShare,
        "fee" to value.fee,
        "dateEstimated" to value.dateEstimated
    )

    override fun decodeValue(id: String, doc: Doc): Transaction = Transaction(
        id = LongIds.parse(id),
        fundId = doc.string("fundId"),
        type = doc.wire("type", TransactionType.KOP),
        epochDay = doc.long("epochDay"),
        shares = doc.double("shares"),
        pricePerShare = doc.double("pricePerShare"),
        fee = doc.double("fee"),
        dateEstimated = doc.bool("dateEstimated")
    )
}
