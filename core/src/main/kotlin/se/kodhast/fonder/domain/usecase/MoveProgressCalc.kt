package se.kodhast.fonder.domain.usecase

import kotlin.math.floor
import se.kodhast.fonder.domain.model.Holding
import se.kodhast.fonder.domain.model.TargetPortfolio

/**
 * Hur långt flytten till målportföljen har kommit (HEM-19, issue #309) – härlett ur målet och
 * innehaven, utan någon egen data:
 *
 * - **Flyttat** = värdet av innehaven i fonder som ingår i målportföljen.
 * - **Kvar att sälja** = värdet av innehaven i fonder utanför målet.
 * - **På väg** = likvid från ett sälj som ännu inte köpts för, per bevakning – samma regel som
 *   bytesplanen ([SwitchPlanCalc.pendingProceeds], BYT-3).
 *
 * Ett innehav utan kurs räknas inte in (aldrig som 0) och nämns i [Result.missingPriceFundNames]; ett
 * sådant utanför målet står ändå kvar i [Result.left] – det är fortfarande kvar att sälja. En fond i
 * målet räknas som flyttad med hela sitt värde, även när den ligger över målet. Äger man samma fond
 * hos två banker räknas allt som flyttat – appen vet inte var andelarna ligger.
 */
object MoveProgressCalc {

    /** Ett sålt byte som inte köpts för än: säljfonden, det som återstår och säljdagen. */
    data class OnTheWay(val fundName: String, val amountKr: Double, val soldAtEpochDay: Long)

    /**
     * @param left innehaven utanför målet, i innehavens ordning – även de utan kurs.
     * @param onTheWay de sålda bytena som inte köpts för än, äldst först.
     */
    data class Result(
        val movedKr: Double,
        val leftKr: Double,
        val left: List<Holding>,
        val onTheWay: List<OnTheWay>,
        val missingPriceFundNames: List<String>
    ) {
        val onTheWayKr: Double get() = onTheWay.sumOf { it.amountKr }

        /**
         * Flyttat i hela procent av flyttat + kvar att sälja + på väg, avrundat **nedåt** – så att 100 %
         * betyder att inget är kvar eller på väg. Det som är på väg ingår i nämnaren: ett sälj höjer inte
         * andelen, den stiger först när köpet registreras. Null när alla tre är 0 kr (allt saknar kurs) –
         * då finns ingen andel att visa.
         */
        val movedPercent: Int?
            get() {
                val whole = movedKr + leftKr + onTheWayKr
                if (whole <= 0.0) return null
                return floor(movedKr / whole * 100.0).toInt().coerceIn(0, 100)
            }

        /** Något är kvar att sälja eller på väg – annars är flytten klar och kortet visas inte. */
        val inProgress: Boolean get() = left.isNotEmpty() || onTheWay.isNotEmpty()
    }

    /**
     * @param target målportföljen; null ger null – utan mål finns ingen flytt att beskriva.
     * @param holdings innehaven med aktuellt värde ([PortfolioCalc.withCurrentValue]).
     * @param pending likviden på väg per bevakning ([SwitchPlanCalc.pendingProceeds]).
     */
    fun compute(target: TargetPortfolio?, holdings: List<Holding>, pending: List<SwitchPlanCalc.PendingProceeds>): Result? {
        if (target == null) return null
        val targetIds = target.weights.mapTo(mutableSetOf()) { it.fundId }
        val (inTarget, outside) = holdings.partition { it.fund.fundId in targetIds }
        return Result(
            movedKr = inTarget.sumOf { it.currentValue ?: 0.0 },
            leftKr = outside.sumOf { it.currentValue ?: 0.0 },
            left = outside,
            onTheWay = pending
                .sortedWith(compareBy({ it.watch.soldAtEpochDay }, { it.watch.id }))
                .map { OnTheWay(it.watch.sellFundName, it.remainingKr, it.watch.soldAtEpochDay) },
            missingPriceFundNames = holdings.filter { it.currentValue == null }.map { it.fund.name }
        )
    }
}
