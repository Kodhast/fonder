package se.kodhast.fonder.domain.model

/**
 * En enskild fondtransaktion ur en importfil: en Handelsbanken-avräkningsnota (PDF-orderbekräftelse,
 * se [se.kodhast.fonder.data.imports.AvrakningsnotaPdfParser]) eller en köp-/säljrad i Avanzas
 * transaktionsexport ([se.kodhast.fonder.data.imports.AvanzaTransactionsParser]). Till skillnad från
 * [ImportedHoldingRow] (en aggregerad innehavssnapshot med uppskattat inköpsdatum) är detta en exakt,
 * redan bokförd transaktion — datum, kurs och antal andelar kommer direkt från banken, ingen
 * uppskattning behövs.
 *
 * @param fee courtage i kr (positivt), 0 när filen inte anger något.
 * @param sourceRow radens plats i filen – skiljer två annars likadana rader i samma fil åt.
 * @param sourceFileIndex filens plats bland de valda filerna – skiljer två filer med samma namn åt.
 */
data class ImportedOrderTransaction(
    val isin: String,
    val fundCompanyName: String,
    val fundName: String,
    val type: TransactionType,
    val epochDay: Long,
    val shares: Double,
    val pricePerShare: Double,
    val amount: Double,
    val sourceFileName: String,
    val fee: Double = 0.0,
    val sourceRow: Int = 0,
    val sourceFileIndex: Int = 0
)
