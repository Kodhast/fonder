package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import kotlin.math.floor
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.Holding
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.Transaction

/**
 * Hur långt flytten till målportföljen har kommit (HEM-19, issue #309) – härlett ur målet och
 * innehaven, utan någon egen data:
 *
 * - **Flyttat** = värdet av innehaven i fonder som ingår i målportföljen.
 * - **Kvar att sälja** = värdet av innehaven i fonder utanför målet.
 * - **På väg** = likvid från ett sälj som ännu inte köpts för, per bevakning – bytesplanens regel
 *   ([SwitchPlanCalc.pendingProceeds], BYT-3), där dessutom ett köp i en fond i målportföljen förbrukar
 *   likviden ([pendingFor]).
 *
 * Ett innehav utan kurs räknas inte in (aldrig som 0). Ett sådant utanför målet står ändå kvar i
 * [Result.left] – det är fortfarande kvar att sälja – och nämns i [Result.missingPriceFundNames]; en
 * målfond utan kurs nämns redan av Mål mot nuläge (HEM-18). En fond i målet räknas som flyttad med hela
 * sitt värde, även när den ligger över målet. Äger man samma fond
 * hos två banker räknas allt som flyttat – appen vet inte var andelarna ligger.
 *
 * Ett innehav utanför målet som användaren **behåller** (issue #356) räknas varken som flyttat eller kvar att sälja; det
 * står i [Result.kept] och spärrar inte säljrådet (ANA-17), som bara ges när flytten inte pågår.
 */
object MoveProgressCalc {

    /** Ett sålt byte som inte köpts för än: säljfonden, det som återstår och säljdagen. */
    data class OnTheWay(val fundName: String, val amountKr: Double, val soldAtEpochDay: Long)

    /**
     * @param left innehaven utanför målet, i innehavens ordning – även de utan kurs.
     * @param onTheWay de sålda bytena som inte köpts för än, äldst först.
     * @param kept innehaven utanför målet som användaren behåller, i innehavens ordning – räknas inte in.
     */
    data class Result(
        val movedKr: Double,
        val leftKr: Double,
        val left: List<Holding>,
        val onTheWay: List<OnTheWay>,
        val missingPriceFundNames: List<String>,
        val kept: List<Holding> = emptyList()
    ) {
        val onTheWayKr: Double get() = onTheWay.sumOf { it.amountKr }

        /**
         * Flyttat i hela procent av flyttat + kvar att sälja + på väg, avrundat **nedåt** – och högst 99 så
         * länge något är kvar eller på väg (ett innehav utan kurs väger 0 kr men är kvar), så att 100 %
         * betyder att flytten är klar. Det som är på väg ingår i nämnaren: ett sälj höjer inte andelen,
         * den stiger först när köpet registreras. Null när alla tre är 0 kr (allt saknar kurs) – då finns
         * ingen andel att visa.
         */
        val movedPercent: Int?
            get() {
                val whole = movedKr + leftKr + onTheWayKr
                if (whole <= 0.0) return null
                val percent = floor(movedKr / whole * 100.0).toInt().coerceIn(0, 100)
                return if (inProgress) percent.coerceAtMost(99) else percent
            }

        /** Något är kvar att sälja eller på väg – annars är flytten klar och kortet visas inte. */
        val inProgress: Boolean get() = left.isNotEmpty() || onTheWay.isNotEmpty()
    }

    /**
     * @param target målportföljen; null ger null – utan mål finns ingen flytt att beskriva.
     * @param holdings innehaven med aktuellt värde ([PortfolioCalc.withCurrentValue]).
     * @param pending likviden på väg per bevakning ([SwitchPlanCalc.pendingProceeds]).
     * @param keptFundIds fonderna utanför målet som användaren behåller; en fond i målet räknas alltid som i målet.
     */
    fun compute(
        target: TargetPortfolio?,
        holdings: List<Holding>,
        pending: List<SwitchPlanCalc.PendingProceeds>,
        keptFundIds: Set<String> = emptySet()
    ): Result? {
        if (target == null) return null
        val targetIds = target.weights.mapTo(mutableSetOf()) { it.fundId }
        val (inTarget, notInTarget) = holdings.partition { it.fund.fundId in targetIds }
        val (kept, outside) = notInTarget.partition { it.fund.fundId in keptFundIds }
        return Result(
            movedKr = inTarget.sumOf { it.currentValue ?: 0.0 },
            leftKr = outside.sumOf { it.currentValue ?: 0.0 },
            left = outside,
            onTheWay = pending
                .sortedWith(compareBy({ it.watch.soldAtEpochDay }, { it.watch.id }))
                .map { OnTheWay(it.watch.sellFundName, it.remainingKr, it.watch.soldAtEpochDay) },
            missingPriceFundNames = outside.filter { it.currentValue == null }.map { it.fund.name },
            kept = kept
        )
    }

    /** En rest under en krona är avrundning, inte pengar på väg – samma gräns som `TargetSide.MIN_KR` (HEM-18). */
    const val MIN_ON_THE_WAY_KR = 1.0

    /**
     * Likviden på väg för flytten: [SwitchPlanCalc.pendingProceeds] med BYT-3 först och sedan ett andra
     * pass där köp i [target]s fonder som ingen bevakning tagit förbrukar det som återstår (äldsta
     * bevakning först, varje köp högst en gång) – köper man en målfond som inte är bevakningens kandidat
     * eller på dess nivå är pengarna ändå framme. Datan skiljer inte likvid från nya pengar: ett
     * månadssparande i en målfond efter säljdagen förbrukar alltså också likviden. Hellre det än att
     * samma pengar står både som flyttade och på väg. En rest under [MIN_ON_THE_WAY_KR] räknas som
     * förbrukad. Bytesplanen och Beslut räknar fortfarande med BYT-3:s regel som den är. Tom utan mål.
     */
    fun pendingFor(
        target: TargetPortfolio?,
        watches: List<SwitchWatch>,
        transactions: List<Transaction>,
        funds: List<Fund>,
        buyIsinByRecordId: Map<Long, String>,
        metadataByIsin: Map<String, FundMetadata>,
        today: LocalDate,
        ttlDays: Long
    ): List<SwitchPlanCalc.PendingProceeds> {
        if (target == null) return emptyList()
        return SwitchPlanCalc.pendingProceeds(
            watches,
            transactions,
            funds,
            buyIsinByRecordId,
            metadataByIsin,
            today,
            ttlDays,
            alsoConsumingFundIds = target.weights.mapTo(mutableSetOf()) { it.fundId }
        ).filter { it.remainingKr >= MIN_ON_THE_WAY_KR }
    }
}
