package se.kodhast.fonder.domain.usecase

import android.database.sqlite.SQLiteException
import android.util.Log
import java.io.IOException
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.domain.model.Transaction

/**
 * Likviden som väntar på köp **per bevakning** för Målportföljens kort Flytten (HEM-19), bara ur cachen.
 * Samma bevakningar och källförslag som riskkortet och planen ([PortfolioRiskSource.observeContext]) och
 * samma metadata som Beslut ([CachedRiskBaseSource]: innehavens ISIN, aldrig nätet); regeln är
 * [MoveProgressCalc.pendingFor] – BYT-3 och sedan köp i målportföljen.
 *
 * Transaktionerna läses **inte** här utan kommer från samma läsning som innehaven
 * ([TargetPortfolioSource.observeWithTransactions]): en egen prenumeration hade kunnat ligga en
 * emission efter, och ett nytt köp syntes då ett ögonblick både som flyttat och som på väg.
 *
 * Ett läsfel i databasen tar aldrig ned Målportfölj: bevakningarna blir inga tills nästa försök
 * ([observeContext] läser om efter [RETRY_DELAY_MS]) och en misslyckad metadataläsning ger ingen likvid
 * på väg ([pendingFor]) – kortet visar då flyttat och kvar att sälja. Andra fel (logikfel) släpps igenom.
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

    /**
     * Bevakningarna med källförslag; null efter ett läsfel i databasen. Flödet avslutas inte av felet:
     * det läses om efter [RETRY_DELAY_MS], så att "på väg" kommer tillbaka när läsningen fungerar igen.
     */
    fun observeContext(): Flow<PortfolioRiskSource.Context?> = portfolioRiskSource.observeContext()
        .map<PortfolioRiskSource.Context, PortfolioRiskSource.Context?> { it }
        .retryWhen { cause, _ ->
            if (!cause.isReadError()) return@retryWhen false
            onError(cause)
            emit(null)
            delay(RETRY_DELAY_MS)
            true
        }

    /**
     * Likviden på väg för [snapshot]s mål och fonder med [transactions] ur samma läsning; tom utan mål eller
     * bevakningar, och när metadatan inte gick att läsa ur databasen.
     */
    suspend fun pendingFor(
        snapshot: TargetPortfolioSnapshot,
        transactions: List<Transaction>,
        context: PortfolioRiskSource.Context?
    ): List<SwitchPlanCalc.PendingProceeds> {
        val target = snapshot.target ?: return emptyList()
        val watches = context?.watches ?: return emptyList()
        if (watches.watches.none { it.isOpen }) return emptyList()
        val heldIsins = snapshot.holdings.mapNotNull { it.fund.isin }.distinct()
        val metadata = if (heldIsins.isEmpty()) {
            emptyMap()
        } else {
            try {
                fundMetadataRepository.cachedMetadataFor(heldIsins)
            } catch (e: SQLiteException) {
                onError(e)
                return emptyList()
            } catch (e: IOException) {
                onError(e)
                return emptyList()
            }
        }
        return MoveProgressCalc.pendingFor(target, watches.watches, transactions, snapshot.funds, watches.buyIsinByRecordId, metadata, today(), watches.ttlDays)
    }

    private companion object {
        const val TAG = "PendingProceedsSource"

        /** Väntan före ett nytt försök efter ett läsfel – så att ett bestående fel inte blir en tät slinga. */
        const val RETRY_DELAY_MS = 5_000L

        fun Throwable.isReadError(): Boolean = this is SQLiteException || this is IOException
    }
}
