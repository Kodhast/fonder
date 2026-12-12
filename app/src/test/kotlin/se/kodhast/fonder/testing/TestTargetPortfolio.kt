package se.kodhast.fonder.testing

import java.time.LocalDate
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSuggestionRecordRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.SwitchWatchRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.OutOfBandFund
import se.kodhast.fonder.domain.usecase.PendingProceedsSource
import se.kodhast.fonder.domain.usecase.PortfolioRiskSource
import se.kodhast.fonder.domain.usecase.RebalanceAdvice
import se.kodhast.fonder.domain.usecase.RebalanceLeg
import se.kodhast.fonder.domain.usecase.TargetPortfolioSource
import se.kodhast.fonder.domain.usecase.TargetRiskSource

/**
 * En riktig [TargetPortfolioSource] på fakes – målportföljen (SET-12) som Målportfölj, Nya pengar och
 * Beslut läser, delad så att varje test inte bygger den själv (skill testing-strategy → DRY i tester).
 */
fun testTargetPortfolioSource(
    preferences: PreferencesRepository,
    transactionRepo: TransactionRepository = FakeTransactionRepository(),
    priceRepo: FundPriceRepository = FakeCachedPriceRepository(),
    pendingProceeds: PendingProceedsSource = testPendingProceedsSource(preferences),
    today: () -> LocalDate = LocalDate::now
): TargetPortfolioSource = TargetPortfolioSource(preferences, transactionRepo, priceRepo, pendingProceeds, today)

/** En riktig [PendingProceedsSource] på fakes – likviden på väg i flytten (HEM-19); utan bevakningar ingen. */
fun testPendingProceedsSource(
    preferences: PreferencesRepository,
    watchRepository: SwitchWatchRepository = FakeSwitchWatchRepository(),
    metadata: FundMetadataRepository = FakeFundMetadataRepository(),
    today: () -> LocalDate = LocalDate::now,
    onError: (Throwable) -> Unit = {}
): PendingProceedsSource = PendingProceedsSource(
    metadata,
    PortfolioRiskSource(preferences, watchRepository, FakeSuggestionRecordRepository()),
    today,
    onError
)

/** En riktig [TargetRiskSource] på fakes – riskprofilen och fondernas cachade risknivå (HEM-20). */
fun testTargetRiskSource(
    preferences: PreferencesRepository,
    transactionRepo: TransactionRepository = FakeTransactionRepository(),
    metadata: FundMetadataRepository = FakeFundMetadataRepository()
): TargetRiskSource = TargetRiskSource(preferences, transactionRepo, metadata)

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

    /** [funds] med ISIN "SE_<id>", så att deras risknivå kan slås upp (HEM-20). */
    fun withIsins(funds: List<Fund>): List<Fund> = funds.map { it.copy(isin = "SE_${it.fundId}") }

    /** Cachade risknivåer för [withIsins]: global 4, tillväxtmarknader 5 – ETF:en saknar nivå. Mot profilen 50/50 på nivå 4 och 5 avviker målet. */
    fun riskMetadata() = FakeFundMetadataRepository(
        mapOf("SE_NGI" to testFundMetadata("SE_NGI", risk = 4), "SE_TMI" to testFundMetadata("SE_TMI", risk = 5))
    )

    val riskProfile = RiskProfile(targetAllocation = mapOf(4 to 0.5, 5 to 0.5))

    /** Mockupens säljråd (#351, R1/R3): Nordisk Global Index 77,4 % mot målet 70 %, sälj 13 800 kr, köp i två fonder, ETF-rest 650 kr. */
    val rebalance = RebalanceAdvice(
        outOfBand = listOf(OutOfBandFund("NGI", "Nordisk Global Index", currentWeight = 0.774, targetWeight = 0.70, bandPp = 5.0)),
        legs = listOf(
            RebalanceLeg("NGI", "Nordisk Global Index", sell = true, amountKr = 13_800.0, shares = null),
            RebalanceLeg("TMI", "Tillväxtmarknader Index", sell = false, amountKr = 8_670.0, shares = null),
            RebalanceLeg("NTE", "Nordisk Teknik 100 UCITS ETF", sell = false, amountKr = 5_130.0, shares = 9)
        ),
        redistributedKr = 650.0,
        redistributedToFundName = "Tillväxtmarknader Index"
    )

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
