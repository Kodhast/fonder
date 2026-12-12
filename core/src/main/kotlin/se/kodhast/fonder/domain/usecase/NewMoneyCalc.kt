package se.kodhast.fonder.domain.usecase

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Nya pengar mot en målportfölj per fond (ANA-16, issue #306) och mål mot nuläge per fond.
 * Definitionen står i skill `fondmatematik` → "Nya pengar"; golden-värdena kommer ur
 * `python tools/fondmatte/fondmatte.py golden tools/fondmatte/nyapengar.json`.
 *
 * **Fyll underifrån:** bara fonderna i målet räknas. S = summan av deras värden, T = S + belopp,
 * underskottet g_i = max(0, w_i·T − v_i). Nivån L ≥ 0 väljs så att Σ max(0, g_i − L) = beloppet och
 * köp_i = max(0, g_i − L): den som ligger längst under målet i kronor fylls först, och ligger flera
 * lika långt under delas resten lika. Aldrig sälj, aldrig negativt köp. Köpen avrundas till ören och
 * öresresten läggs på det största köpet (första vid lika).
 *
 * **Hela andelar (ETF):** köpet avrundas nedåt till hela andelar à [Position.wholeSharePrice]. Det som
 * blir över – summerat över alla sådana fonder – läggs på den fond i målet som köps i kronor och efter
 * köpen har störst kvarvarande underskott w_i·T − v_i − köp_i (störst vinner även om negativt, första
 * vid lika). Finns ingen sådan fond blir resten över ([Allocation.leftoverKr]).
 *
 * **Indata:** anroparen skickar bara fonderna i målportföljen – innehav utanför målet filtreras bort
 * före anropet och påverkar varken S eller vikterna. Vikterna förutsätts validerade (summa 1), men en
 * annan summa kraschar inte: negativa vikter räknas som 0, vikterna skalas till summan 1, och är alla
 * 0 används lika vikter.
 */
object NewMoneyCalc {

    /**
     * En fond i målportföljen. [value] är innehavets värde i kronor – 0 för en fond utan innehav, `null`
     * när innehav finns men kursen saknas. [wholeSharePrice] är senaste kursen för en fond som bara
     * köps i hela andelar (ETF); [wholeSharesOnly] följer den som standard, och är den `true` utan
     * kurs saknas kursen.
     */
    data class Position(
        val fundId: String,
        val value: Double?,
        val targetWeight: Double,
        val wholeSharePrice: Double? = null,
        val wholeSharesOnly: Boolean = wholeSharePrice != null
    )

    /** Resultatet av [allocate]. */
    sealed interface AllocationResult

    /** Resultatet av [targetVsCurrent]. */
    sealed interface StatusResult

    /** Någon fond i målet saknar kurs – inget räknas, i stället för att räkna den som noll. */
    data class MissingPrice(val fundIds: List<String>) :
        AllocationResult,
        StatusResult

    /**
     * Fördelningen av [amountKr] (beloppet avrundat till ören; 0 när det var 0 eller negativt).
     * [boughtKr] = Σ köp = [amountKr] − [leftoverKr]. [redistributedKr] är ETF-resten som flyttades
     * till [redistributedToFundId].
     */
    data class Allocation(
        val amountKr: Double,
        val fillLevelKr: Double,
        val buys: List<Buy>,
        val boughtKr: Double,
        val redistributedKr: Double,
        val redistributedToFundId: String?,
        val leftoverKr: Double
    ) : AllocationResult

    /**
     * Köpet i en fond. [shares] är antalet hela andelar för en ETF, annars `null`. [weightBefore] är
     * andelen av S (`null` när S = 0), [weightAfter] andelen av S + det som faktiskt köptes (`null` när
     * den summan är 0). [deviationBeforeKr] = v − w·S, positivt = över målet.
     */
    data class Buy(
        val fundId: String,
        val targetWeight: Double,
        val valueKr: Double,
        val shortfallKr: Double,
        val buyKr: Double,
        val shares: Long?,
        val weightBefore: Double?,
        val weightAfter: Double?,
        val deviationBeforeKr: Double
    )

    /** Mål mot nuläge för hela målet; [totalValueKr] = S. */
    data class Status(val totalValueKr: Double, val rows: List<StatusRow>) : StatusResult

    /**
     * En fonds vikt nu mot målet. [currentWeight] och [deviationPp] (procentenheter, positivt = över)
     * är `null` när S = 0; [deviationKr] = v − w·S.
     */
    data class StatusRow(
        val fundId: String,
        val valueKr: Double,
        val targetWeight: Double,
        val currentWeight: Double?,
        val deviationKr: Double,
        val deviationPp: Double?
    )

    private const val SHARE_EPSILON = 1e-9

    /**
     * Hela andelar för högst [amountKr] till kursen [price], avrundat nedåt, och vad de kostar i ören – samma
     * avrundning för köpen här och för säljen i [RebalanceCalc].
     */
    internal fun wholeShares(amountKr: Double, price: Double): Pair<Long, Double> {
        val whole = floor(amountKr / price + SHARE_EPSILON).toLong()
        return whole to roundOre(whole * price)
    }

    /** Mål mot nuläge per fond, utan belopp. */
    fun targetVsCurrent(positions: List<Position>): StatusResult {
        val missing = positions.filter { it.valueOrNull() == null }.map { it.fundId }
        if (missing.isNotEmpty()) return MissingPrice(missing)
        val weights = normalizedWeights(positions)
        val values = positions.map { it.valueOrNull()!! }
        val total = values.sum()
        val rows = positions.indices.map { i ->
            val v = values[i]
            val w = weights[i]
            StatusRow(
                fundId = positions[i].fundId,
                valueKr = v,
                targetWeight = w,
                currentWeight = if (total > 0) v / total else null,
                deviationKr = v - w * total,
                deviationPp = if (total > 0) (v / total - w) * 100.0 else null
            )
        }
        return Status(total, rows)
    }

    /** Fördelar [amountKr] över [positions] enligt klassens regel. */
    fun allocate(positions: List<Position>, amountKr: Double): AllocationResult {
        val missing = positions.filter { it.valueOrNull() == null || (it.wholeSharesOnly && it.sharePriceOrNull() == null) }
            .map { it.fundId }
        if (missing.isNotEmpty()) return MissingPrice(missing)
        val amount = if (amountKr.isFinite() && amountKr > 0) roundOre(amountKr) else 0.0
        if (positions.isEmpty()) return Allocation(amount, 0.0, emptyList(), 0.0, 0.0, null, amount)

        val n = positions.size
        val weights = normalizedWeights(positions)
        val values = positions.map { it.valueOrNull()!! }
        val total = values.sum()
        val targetsKr = weights.map { it * (total + amount) }
        val shortfalls = List(n) { max(0.0, targetsKr[it] - values[it]) }

        val level = if (amount > 0) fillLevel(shortfalls, amount) else 0.0
        val buys = DoubleArray(n) { if (amount > 0) roundOre(max(0.0, shortfalls[it] - level)) else 0.0 }
        if (amount > 0) {
            val largest = buys.indices.maxBy { buys[it] }
            buys[largest] = roundOre(buys[largest] + amount - buys.sum())
        }

        val shares = arrayOfNulls<Long>(n)
        var rest = 0.0
        positions.forEachIndexed { i, p ->
            if (p.wholeSharesOnly) {
                val (whole, cost) = wholeShares(buys[i], p.sharePriceOrNull()!!)
                shares[i] = whole
                rest += buys[i] - cost
                buys[i] = cost
            }
        }
        rest = roundOre(rest)

        var redistributed = 0.0
        var recipient: String? = null
        var leftover = 0.0
        if (rest > 0) {
            val best = positions.indices.filter { !positions[it].wholeSharesOnly }
                .maxByOrNull { targetsKr[it] - values[it] - buys[it] }
            if (best != null) {
                buys[best] = roundOre(buys[best] + rest)
                redistributed = rest
                recipient = positions[best].fundId
            } else {
                leftover = rest
            }
        }

        val bought = roundOre(buys.sum())
        val totalAfter = total + bought
        val rows = positions.indices.map { i ->
            Buy(
                fundId = positions[i].fundId,
                targetWeight = weights[i],
                valueKr = values[i],
                shortfallKr = shortfalls[i],
                buyKr = buys[i],
                shares = shares[i],
                weightBefore = if (total > 0) values[i] / total else null,
                weightAfter = if (totalAfter > 0) (values[i] + buys[i]) / totalAfter else null,
                deviationBeforeKr = values[i] - weights[i] * total
            )
        }
        return Allocation(amount, level, rows, bought, redistributed, recipient, leftover)
    }

    /**
     * Nivån L ≥ 0 där Σ max(0, g − L) = [amount]: underskotten sorteras fallande, och L för de k
     * största är (Σ_k g − belopp) / k – den första som inte hamnar under nästa underskott gäller.
     */
    internal fun fillLevel(shortfalls: List<Double>, amount: Double): Double {
        val sorted = shortfalls.filter { it > 0 }.sortedDescending()
        var sum = 0.0
        for (k in sorted.indices) {
            sum += sorted[k]
            val level = (sum - amount) / (k + 1)
            if (level >= (sorted.getOrNull(k + 1) ?: 0.0)) return max(0.0, level)
        }
        return 0.0
    }

    /** Till hela ören, halva uppåt (samma som `round_ore` i `fondmatte.py`). */
    internal fun roundOre(x: Double): Double = (x * 100.0).roundToLong() / 100.0

    private fun Position.valueOrNull(): Double? = value?.takeIf { it.isFinite() }?.let { max(0.0, it) }

    internal fun Position.sharePriceOrNull(): Double? = wholeSharePrice?.takeIf { it.isFinite() && it > 0 }

    private fun normalizedWeights(positions: List<Position>): List<Double> {
        val raw = positions.map { w -> w.targetWeight.takeIf { it.isFinite() }?.let { max(0.0, it) } ?: 0.0 }
        val sum = raw.sum()
        return if (sum > 0) raw.map { it / sum } else raw.map { 1.0 / raw.size }
    }
}
