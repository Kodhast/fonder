package se.kodhast.fonder.domain.model

/**
 * Fondnamn + valuta för ett exakt känt ISIN, från en [se.kodhast.fonder.data.network.IsinPriceHistorySource].
 * [instrumentType] säger vilken sorts instrument källan hittade (issue #304): en träff via ETF-sökningen
 * är [InstrumentType.ETF], och fonden sparas då som en sådan — källan avgör, inget gissas i repositoryt.
 */
data class IsinFundInfo(
    val name: String,
    val currency: String,
    val instrumentType: InstrumentType = InstrumentType.FUND
)
