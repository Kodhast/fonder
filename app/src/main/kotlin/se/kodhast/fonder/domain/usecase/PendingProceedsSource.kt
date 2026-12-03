package se.kodhast.fonder.domain.usecase

import android.util.Log
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import se.kodhast.fonder.data.repository.FundMetadataRepository

/**
 * Likviden som väntar på köp **per bevakning** för Målportföljens kort Flytten (HEM-19), bara ur cachen.
 * Samma bevakningar och källförslag som riskkortet och planen ([PortfolioRiskSource.observeContext]) och
 * samma metadata som Beslut ([CachedRiskBaseSource]: innehavens ISIN, aldrig nätet); regeln är
 * [MoveProgressCalc.pendingFor] – BYT-3 där också ett köp i målportföljen förbrukar likviden.
 *
 * Transaktionerna och fonderna läses **inte** här utan tas ur [TargetPortfolioSnapshot] ([pendingFor]):
 * en egen prenumeration hade kunnat ligga en emission efter, och ett nytt köp syntes då ett ögonblick
 * både som flyttat och som på väg.
 *
 * Ett fel här tar aldrig ned Målportfölj: bevakningarna faller tillbaka till inga ([observeContext]) och
 * beräkningen till ingen likvid på väg ([pendingFor]) – kortet visar då flyttat och kvar att sälja.
 */
class PendingProceedsSource internal constructor(
    private val fundMetadataRepository: FundMetadataRepository,
    private val portfolioRiskSource: PortfolioRiskSource,
    private val today: () -> LocalDate,
    private val onError: (Throwable) -> Unit
) {
    @Inject
    constructor(
        fundMetadataRepository: FundMetadataRepository,
        portfolioRiskSource: PortfolioRiskSource
    ) : this(fundMetadataRepository, portfolioRiskSource, LocalDate::now, { Log.w(TAG, "Likviden på väg kunde inte läsas – visas som ingen", it) })

    /** Bevakningarna med källförslag; null efter ett läsfel (då räknas ingen likvid på väg). */
    fun observeContext(): Flow<PortfolioRiskSource.Context?> = portfolioRiskSource.observeContext()
        .map<PortfolioRiskSource.Context, PortfolioRiskSource.Context?> { it }
        .catch { error ->
            onError(error)
            emit(null)
        }

    /** Likviden på väg för [snapshot]s mål, transaktioner och fonder; tom utan mål, bevakningar eller vid fel. */
    suspend fun pendingFor(snapshot: TargetPortfolioSnapshot, context: PortfolioRiskSource.Context?): List<SwitchPlanCalc.PendingProceeds> {
        val target = snapshot.target ?: return emptyList()
        val watches = context?.watches ?: return emptyList()
        if (watches.watches.none { it.isOpen }) return emptyList()
        return try {
            val heldIsins = snapshot.holdings.mapNotNull { it.fund.isin }.distinct()
            val metadata = if (heldIsins.isEmpty()) emptyMap() else fundMetadataRepository.cachedMetadataFor(heldIsins)
            MoveProgressCalc.pendingFor(target, watches.watches, snapshot.transactions, snapshot.funds, watches.buyIsinByRecordId, metadata, today(), watches.ttlDays)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
            emptyList()
        }
    }

    private companion object {
        const val TAG = "PendingProceedsSource"
    }
}
