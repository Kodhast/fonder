package se.kodhast.fonder.testing

import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.TargetPortfolioSource

/**
 * En riktig [TargetPortfolioSource] på fakes – målportföljen (SET-11) som Målportfölj, Nya pengar och
 * Beslut läser, delad så att varje test inte bygger den själv (skill testing-strategy → DRY i tester).
 */
fun testTargetPortfolioSource(
    preferences: PreferencesRepository,
    transactionRepo: TransactionRepository = FakeTransactionRepository(),
    priceRepo: FundPriceRepository = FakeCachedPriceRepository()
): TargetPortfolioSource = TargetPortfolioSource(preferences, transactionRepo, priceRepo)

/**
 * Mockupens påhittade portfölj (issue #306): Nordisk Global Index 152 400 kr / 70 %, Nordisk Teknik 100
 * UCITS ETF 28 300 kr / 15 % till kursen 658,20 och Tillväxtmarknader Index 21 900 kr / 15 %. Ett
 * innehav är en andel till kursen = värdet, utom ETF:en, vars andelar ger exakt 28 300 kr till kursen
 * 658,20. 10 000 kr ger då 0 kr, 2 andelar för 1 316,40 kr och 8 683,60 kr (483,60 kr ETF-rest flyttad).
 */
object TestTargetPortfolio {
    val global = Fund(fundId = "NGI", name = "Nordisk Global Index")
    val etf = Fund(fundId = "NTE", name = "Nordisk Teknik 100 UCITS ETF", instrumentType = InstrumentType.ETF)
    val emerging = Fund(fundId = "TMI", name = "Tillväxtmarknader Index")

    /** Ett innehav utanför målet. */
    val outside = Fund(fundId = "SRF", name = "Svensk Räntefond")

    const val ETF_PRICE = 658.20
    const val ETF_SHARES = 28_300.0 / ETF_PRICE

    val target = TargetPortfolio(listOf(TargetWeight("NGI", 0.70), TargetWeight("NTE", 0.15), TargetWeight("TMI", 0.15)))

    val funds = listOf(global, etf, emerging)

    fun transactions(withOutside: Boolean = false): List<Transaction> = listOfNotNull(
        buy("NGI", 1.0, 152_400.0),
        buy("NTE", ETF_SHARES, ETF_PRICE),
        buy("TMI", 1.0, 21_900.0),
        if (withOutside) buy("SRF", 1.0, 5_000.0) else null
    )

    /** Senaste kurser: innehavets värde för fonderna, ETF:ens börskurs. */
    fun prices(without: Set<String> = emptySet()): Map<String, FundPrice> = mapOf(
        "NGI" to 152_400.0,
        "NTE" to ETF_PRICE,
        "TMI" to 21_900.0,
        "SRF" to 5_000.0
    ).filterKeys { it !in without }.mapValues { (id, nav) -> FundPrice(id, EPOCH_DAY, nav) }

    private const val EPOCH_DAY = 20_600L

    private fun buy(fundId: String, shares: Double, price: Double) = Transaction(
        fundId = fundId,
        type = TransactionType.KOP,
        epochDay = EPOCH_DAY - 100,
        shares = shares,
        pricePerShare = price
    )
}
