package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.TransactionRepository

/**
 * Likviden som väntar på köp **per bevakning** ([SwitchPlanCalc.pendingProceeds], BYT-3) för en skärm
 * som bara läser cachen – Målportföljens kort Flytten (HEM-19). Samma bevakningar och källförslag som
 * riskkortet och planen ([PortfolioRiskSource.observeContext]) och samma metadata som Beslut
 * ([CachedRiskBaseSource]: innehavens ISIN, bara cachen, aldrig nätet), så att "på väg" är samma
 * belopp som bytesplanen räknar med.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PendingProceedsSource internal constructor(
    private val transactionRepository: TransactionRepository,
    private val fundMetadataRepository: FundMetadataRepository,
    private val portfolioRiskSource: PortfolioRiskSource,
    private val today: () -> LocalDate
) {
    @Inject
    constructor(
        transactionRepository: TransactionRepository,
        fundMetadataRepository: FundMetadataRepository,
        portfolioRiskSource: PortfolioRiskSource
    ) : this(transactionRepository, fundMetadataRepository, portfolioRiskSource, LocalDate::now)

    fun observe(): Flow<List<SwitchPlanCalc.PendingProceeds>> = combine(
        transactionRepository.observeFunds(),
        transactionRepository.observeTransactions(),
        portfolioRiskSource.observeContext()
    ) { funds, transactions, context -> Triple(funds, transactions, context) }
        .mapLatest { (funds, transactions, context) ->
            val watches = context.watches
            val heldIsins = PortfolioCalc.computeHoldings(funds, transactions).mapNotNull { it.fund.isin }.distinct()
            val metadata = if (heldIsins.isEmpty()) emptyMap() else fundMetadataRepository.cachedMetadataFor(heldIsins)
            SwitchPlanCalc.pendingProceeds(watches.watches, transactions, funds, watches.buyIsinByRecordId, metadata, today(), watches.ttlDays)
        }
        .distinctUntilChanged()
}
