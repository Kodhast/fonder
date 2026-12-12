package se.kodhast.fonder.domain.usecase

import kotlin.math.abs
import kotlin.math.min
import se.kodhast.fonder.domain.usecase.NewMoneyCalc.sharePriceOrNull

/**
 * Ombalansering mot en målportfölj per fond (ANA-17, issue #351): säljrådet ges först när en fond ligger utanför sitt
 * band enligt **5/25-regeln**. Definitionen står i skill `fondmatematik` → "Ombalansering"; golden-värdena kommer ur
 * `python tools/fondmatte/fondmatte.py golden tools/fondmatte/ombalansering.json`.
 *
 * **Bandet:** samma positioner som Mål mot nuläge ([NewMoneyCalc.targetVsCurrent]) – bara fonderna i målet, S = summan
 * av deras värden. En fond ligger utanför när |vikt nu − mål| i procentenheter är minst min(5, 25 % av målet i
 * procent) – mål 70 % ger 65–75 %, mål 15 % ger 11,25–18,75 %. Gränsen är inklusiv.
 *
 * **Rådet**, när minst en fond ligger utanför: alla fonder i målet ställs tillbaka till målet. Överskottet v − w·S säljs
 * (avrundat till ören; en ETF i hela andelar nedåt), och likviden fördelas med [NewMoneyCalc.allocate] på värdena efter
 * säljen – samma fyll-underifrån, hela andelar och ETF-rest till fonden i kronor med störst kvarvarande underskott. Hamnar
 * resten i en fond som säljs dras den från säljet i stället. Summan sälj = summan köp + det som blir över
 * ([Advice.leftoverKr], bara när alla fonder som köps är ETF:er).
 *
 * **Inget råd** när det största benet är under [MIN_LEG_KR] ([BelowMinimum]), och inte heller när en kurs saknas, inget
 * är investerat eller målet saknar fonder. Kontotyp och pågående flytt avgör anroparen.
 */
object RebalanceCalc {

    /** Bandets största bredd åt varje håll, i procentenheter. */
    const val BAND_MAX_PP = 5.0

    /** Bandets relativa bredd: 25 % av målandelen. */
    const val BAND_RELATIVE = 0.25

    /** Minsta belopp på det största benet (Mats beslut 2026-12-12) – under det ges inget säljråd. */
    const val MIN_LEG_KR = 1_000.0

    /** Ett avstått råd visas inte på så här många dagar från avståendet (HEM-14, ANA-17). */
    const val DISMISS_DAYS = 30L

    /** Marginal mot flyttalsavrundning, så att en avvikelse på exakt bandets gräns räknas som utanför. */
    private const val BAND_EPSILON = 1e-9

    sealed interface Result

    /** Målet har inga fonder att räkna på. */
    data object NoFunds : Result

    /** Någon fond i målet saknar kurs (värde eller, för en ETF, börskurs). */
    data class MissingPrice(val fundIds: List<String>) : Result

    /** Fonderna i målet har inget värde än (S = 0). */
    data object NothingInvested : Result

    /** Alla fonder ligger inom sitt band – inget säljråd. */
    data class InBand(val rows: List<NewMoneyCalc.StatusRow>) : Result

    /** Någon fond ligger utanför, men det största benet ([largestLegKr]) är under [MIN_LEG_KR]. */
    data class BelowMinimum(val outOfBand: List<NewMoneyCalc.StatusRow>, val largestLegKr: Double) : Result

    /**
     * Rådet. [outOfBand] är fonderna utanför bandet, i målets ordning; [legs] ett ben per fond som säljs eller köps,
     * säljen först och störst först inom varje sida. [redistributedKr] är ETF-resten som lades på
     * [redistributedToFundId].
     */
    data class Advice(
        val outOfBand: List<NewMoneyCalc.StatusRow>,
        val legs: List<Leg>,
        val soldKr: Double,
        val boughtKr: Double,
        val redistributedKr: Double,
        val redistributedToFundId: String?,
        val leftoverKr: Double
    ) : Result

    /** Ett ben: sälj eller köp [amountKr] i [fundId]; [shares] är antalet hela andelar för en ETF, annars null. */
    data class Leg(val fundId: String, val sell: Boolean, val amountKr: Double, val shares: Long?)

    /** Bandets bredd åt varje håll i procentenheter för målandelen [targetWeight] (0..1). */
    fun bandPp(targetWeight: Double): Double = min(BAND_MAX_PP, BAND_RELATIVE * targetWeight * 100.0)

    /** Ligger raden utanför sitt band? Falskt när S = 0 (ingen vikt att jämföra). */
    fun isOutOfBand(row: NewMoneyCalc.StatusRow): Boolean = row.deviationPp?.let { abs(it) >= bandPp(row.targetWeight) - BAND_EPSILON } ?: false

    /** Är ett råd avstått [dismissedAtEpochDay] fortfarande avstått [todayEpochDay]? */
    fun isDismissed(dismissedAtEpochDay: Long?, todayEpochDay: Long): Boolean = dismissedAtEpochDay != null && todayEpochDay - dismissedAtEpochDay in 0 until DISMISS_DAYS

    fun compute(positions: List<NewMoneyCalc.Position>, minLegKr: Double = MIN_LEG_KR): Result {
        if (positions.isEmpty()) return NoFunds
        val missing = positions.filter { it.wholeSharesOnly && it.sharePriceOrNull() == null }.map { it.fundId }
        val status = when (val result = NewMoneyCalc.targetVsCurrent(positions)) {
            is NewMoneyCalc.MissingPrice -> return MissingPrice((result.fundIds + missing).distinct())
            is NewMoneyCalc.Status -> result
        }
        if (missing.isNotEmpty()) return MissingPrice(missing)
        if (status.totalValueKr <= 0.0) return NothingInvested
        val outOfBand = status.rows.filter(::isOutOfBand)
        if (outOfBand.isEmpty()) return InBand(status.rows)

        val n = positions.size
        val sells = DoubleArray(n)
        val sellShares = arrayOfNulls<Long>(n)
        status.rows.forEachIndexed { i, row ->
            if (row.deviationKr <= 0.0) return@forEachIndexed
            val excess = NewMoneyCalc.roundOre(row.deviationKr)
            val price = positions[i].takeIf { it.wholeSharesOnly }?.sharePriceOrNull()
            if (price == null) {
                sells[i] = excess
            } else {
                val (whole, cost) = NewMoneyCalc.wholeShares(excess, price)
                sellShares[i] = whole
                sells[i] = cost
            }
        }
        val proceeds = NewMoneyCalc.roundOre(sells.sum())
        val after = positions.mapIndexed { i, p -> p.copy(value = status.rows[i].valueKr - sells[i]) }
        val allocation = NewMoneyCalc.allocate(after, proceeds) as NewMoneyCalc.Allocation

        val legs = allocation.buys.mapIndexedNotNull { i, buy ->
            // Resten kan hamna i en fond som säljs (alla andra som köps är ETF:er): dra den då från säljet.
            val net = NewMoneyCalc.roundOre(buy.buyKr - sells[i])
            when {
                net < 0.0 -> Leg(buy.fundId, sell = true, amountKr = -net, shares = sellShares[i])
                net > 0.0 -> Leg(buy.fundId, sell = false, amountKr = net, shares = buy.shares)
                else -> null
            }
        }
        val largest = legs.maxOfOrNull { it.amountKr } ?: 0.0
        if (largest < minLegKr) return BelowMinimum(outOfBand, largest)
        val ordered = legs.sortedWith(compareByDescending<Leg> { it.sell }.thenByDescending { it.amountKr })
        return Advice(
            outOfBand = outOfBand,
            legs = ordered,
            soldKr = NewMoneyCalc.roundOre(legs.filter { it.sell }.sumOf { it.amountKr }),
            boughtKr = NewMoneyCalc.roundOre(legs.filterNot { it.sell }.sumOf { it.amountKr }),
            redistributedKr = allocation.redistributedKr,
            redistributedToFundId = allocation.redistributedToFundId,
            leftoverKr = allocation.leftoverKr
        )
    }
}
