package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min
import se.kodhast.fonder.domain.model.ExposureKind
import se.kodhast.fonder.domain.model.FundExposure
import se.kodhast.fonder.domain.model.Holding

/**
 * Genomlysning av portföljen (POR-13, POR-14, issue #307): vad fonderna äger sammanlagt per bolag,
 * land och bransch, hur mycket fonderna överlappar och hur stor del av varje fond de kända bolagen
 * täcker. Definitionen står i skill `fondmatematik` → "Genomlysning"; golden-värdena kommer ur
 * `python tools/fondmatte/fondmatte.py golden tools/fondmatte/genomlysning.json`.
 *
 * **Viktning:** en post får andelen Σ (fondens värde / värdet av fonderna **med uppgift** i sorten) ×
 * postens vikt i fonden, summerat per [LookThroughEntry.key]. Fonder utan uppgift räknas inte med i
 * nämnaren; de redovisas i [Breakdown.missingFunds] med sin andel av hela portföljen. Bara fonder med
 * ändligt värde > 0 räknas över huvud taget.
 *
 * **En fonds poster:** samma nyckel två gånger slås ihop (första namnet gäller), vikter som inte är
 * ändliga eller är ≤ 0 stryks, och summerar resten till mer än 1 skalas de ner till summan 1. Summerar
 * de till mindre än 1 hamnar resten i "Övriga" ([Breakdown.otherFraction]). En `null`-lista, eller en
 * lista som blir tom, betyder att uppgiften saknas för fonden.
 *
 * **Undre gräns:** källan ger bara fondernas största innehav, så bolagsandelarna och [Overlap.fraction]
 * är undre gränser. Bolag kopplas ihop på nyckeln datalagret ger (normaliserat bolagsnamn); två aktieslag i samma bolag är två nycklar och
 * räknas som två bolag.
 */
object PortfolioLookThroughCalc {

    /** Länder och branscher visas som de [TOP_COUNT] största plus "Övriga"; bolagslistan visar lika många. */
    const val TOP_COUNT = 5

    /** Uppgifter äldre än så här många dagar märks som gamla ([Result.isStale]). */
    const val STALE_AFTER_DAYS = 100L

    /**
     * Minsta överlapp som visas: ett par under en halv procent blir "minst 0 %" i hela procent och säger
     * ingenting, så det utelämnas ([Result.shownOverlaps]).
     */
    const val MIN_SHOWN_OVERLAP = 0.005

    /** En post i en fond: bolag (normaliserat namn), land eller bransch. [weight] är andel 0–1 av fonden. */
    data class LookThroughEntry(val key: String, val name: String, val weight: Double)

    /**
     * En fond i portföljen med sitt värde i kronor. `null` i [holdings], [countries] eller [sectors] =
     * uppgiften saknas för fonden. [portfolioDate] är dagen källans uppgifter avser.
     */
    data class LookThroughFund(
        val fundId: String,
        val name: String,
        val valueKr: Double,
        val holdings: List<LookThroughEntry>?,
        val countries: List<LookThroughEntry>?,
        val sectors: List<LookThroughEntry>?,
        val portfolioDate: LocalDate?
    )

    /** Portföljens exponering mot en post: [fraction] av värdet av fonderna med uppgift, [valueKr] i kronor. */
    data class Exposure(val key: String, val name: String, val fraction: Double, val valueKr: Double)

    /** En fond utan uppgift i en sort, med [portfolioFraction] = dess andel av hela portföljens värde. */
    data class MissingFund(val fundId: String, val name: String, val portfolioFraction: Double)

    /**
     * En sort (bolag, länder eller branscher). [entries] är alla poster fallande på andel (nyckeln vid
     * lika). [coveredValueKr] är nämnaren – värdet av fonderna med uppgift – och [coveredFraction] dess
     * andel av portföljen.
     */
    data class Breakdown(
        val entries: List<Exposure>,
        val coveredValueKr: Double,
        val coveredFraction: Double,
        val missingFunds: List<MissingFund>
    ) {
        /** De [TOP_COUNT] största posterna. */
        val top: List<Exposure> get() = entries.take(TOP_COUNT)

        /** "Övriga": resten upp till 100 % efter [top], aldrig under 0. 0 när ingen fond har uppgift. */
        val otherFraction: Double get() = if (entries.isEmpty()) 0.0 else max(0.0, 1.0 - top.sumOf { it.fraction })

        /** Summan av alla kända posters andelar – för bolag en undre gräns för hur mycket som är känt. */
        val knownFraction: Double get() = entries.sumOf { it.fraction }

        companion object {
            val EMPTY = Breakdown(emptyList(), 0.0, 0.0, emptyList())
        }
    }

    /** Minst [fraction] av fond A och av fond B är samma bolag ([commonCount] gemensamma nycklar). */
    data class Overlap(
        val fundIdA: String,
        val nameA: String,
        val fundIdB: String,
        val nameB: String,
        val fraction: Double,
        val commonCount: Int
    )

    /** Hur stor del av fonden de kända bolagen utgör (summan av deras vikter, högst 1). */
    data class FundCoverage(val fundId: String, val name: String, val holdingsFraction: Double)

    data class Result(
        val holdings: Breakdown,
        val countries: Breakdown,
        val sectors: Breakdown,
        /** Fondpar med överlapp > 0, fallande (indataordningen vid lika). */
        val overlaps: List<Overlap>,
        /** Per fond med bolagsuppgift, i indataordning. */
        val coverage: List<FundCoverage>,
        /** Äldsta [LookThroughFund.portfolioDate] bland medräknade fonder med någon uppgift. */
        val oldestPortfolioDate: LocalDate?,
        /** Summan av de medräknade fondernas värde (värde > 0). */
        val totalValueKr: Double
    ) {
        /** [overlaps] som är minst [MIN_SHOWN_OVERLAP] – de par Innehav visar (POR-14). */
        val shownOverlaps: List<Overlap> get() = overlaps.filter { it.fraction >= MIN_SHOWN_OVERLAP }

        /** Sant när den äldsta uppgiften är mer än [STALE_AFTER_DAYS] dagar gammal den dagen. */
        fun isStale(today: LocalDate): Boolean = oldestPortfolioDate?.let { ChronoUnit.DAYS.between(it, today) > STALE_AFTER_DAYS } ?: false
    }

    /**
     * Genomlysningens läge för en portfölj (kortet "Vad fonderna äger" på Innehav, POR-13). Varje fond med
     * värde är i ett av tre lägen: **väntar** (har ISIN men har aldrig hämtats), **saknas** (hämtad utan
     * uppgift – dit räknar datalagret också tre misslyckade hämtningar i rad – eller utan ISIN och kan
     * därför aldrig hämtas) eller har uppgift.
     * - [NoHoldings]: inget innehav med värde – kortet visas inte.
     * - [NotFetched]: ingen fond har uppgift, och minst en väntar.
     * - [Unavailable]: ingen fond har uppgift och ingen väntar – det kommer inte bli bättre av att vänta.
     * - [Available]: minst en fond har uppgift i någon sort.
     */
    sealed interface Status {
        data object NoHoldings : Status

        data object NotFetched : Status

        data object Unavailable : Status

        /**
         * [pending] är fonderna som väntar på sin första hämtning, med andel av portföljen. De ingår i
         * [result] som fonder utan uppgift, men ska inte sägas sakna uppgift – se [missingFunds].
         */
        data class Available(val result: Result, val pending: List<MissingFund> = emptyList()) : Status {
            /** Fonderna som saknar uppgift i [breakdown] och inte bara väntar. */
            fun missingFunds(breakdown: Breakdown): List<MissingFund> {
                val pendingIds = pending.map { it.fundId }.toSet()
                return breakdown.missingFunds.filterNot { it.fundId in pendingIds }
            }
        }
    }

    /**
     * Innehaven som [LookThroughFund] – det enda stället innehavsdatan ([FundExposure], per ISIN) möter
     * innehaven. Fondens värde är [Holding.currentValue], samma värde som exponeringskartan (POR-9) väger
     * med; utan värde blir det 0 och fonden räknas inte. Ett ISIN som saknas i [exposuresByIsin] (aldrig
     * hämtat) och en tom lista (hämtad utan uppgift) ger båda `null` i varje sort, liksom en sort fonden
     * saknar poster i. [LookThroughFund.portfolioDate] är fondens äldsta `portfolioDate`.
     */
    fun fundsOf(holdings: List<Holding>, exposuresByIsin: Map<String, List<FundExposure>>): List<LookThroughFund> = holdings.map { holding ->
        val exposures = holding.fund.isin?.let { exposuresByIsin[it] }.orEmpty()
        fun entries(kind: ExposureKind): List<LookThroughEntry>? = exposures.filter { it.kind == kind }.map { LookThroughEntry(it.key, it.name, it.weight) }.takeIf { it.isNotEmpty() }
        LookThroughFund(
            fundId = holding.fund.fundId,
            name = holding.fund.name,
            valueKr = holding.currentValue ?: 0.0,
            holdings = entries(ExposureKind.HOLDING),
            countries = entries(ExposureKind.COUNTRY),
            sectors = entries(ExposureKind.SECTOR),
            portfolioDate = exposures.mapNotNull { it.portfolioDateEpochDay }.minOrNull()?.let(LocalDate::ofEpochDay)
        )
    }

    /** Läget för [holdings] med innehavsdatan [exposuresByIsin], se [Status]. */
    fun status(holdings: List<Holding>, exposuresByIsin: Map<String, List<FundExposure>>): Status {
        val valued = holdings.filter { (it.currentValue ?: 0.0).let { v -> v.isFinite() && v > 0.0 } }
        if (valued.isEmpty()) return Status.NoHoldings
        val result = compute(fundsOf(valued, exposuresByIsin))
        val pendingIds = valued.filter { holding -> holding.fund.isin?.let { it !in exposuresByIsin } == true }.map { it.fund.fundId }.toSet()
        val empty = listOf(result.holdings, result.countries, result.sectors).all { it.entries.isEmpty() }
        return when {
            empty && pendingIds.isNotEmpty() -> Status.NotFetched

            empty -> Status.Unavailable

            else -> Status.Available(
                result,
                pending = valued.filter { it.fund.fundId in pendingIds }.map {
                    MissingFund(it.fund.fundId, it.fund.name, (it.currentValue ?: 0.0) / result.totalValueKr)
                }
            )
        }
    }

    private class Counted(val fund: LookThroughFund, val valueKr: Double)

    fun compute(funds: List<LookThroughFund>): Result {
        val counted = funds.filter { it.valueKr.isFinite() && it.valueKr > 0.0 }.map { Counted(it, it.valueKr) }
        val totalValueKr = counted.sumOf { it.valueKr }
        val withHoldings = counted.mapNotNull { c -> normalized(c.fund.holdings)?.let { c.fund to it } }
        val oldest = counted
            .filter { c -> listOf(c.fund.holdings, c.fund.countries, c.fund.sectors).any { normalized(it) != null } }
            .mapNotNull { it.fund.portfolioDate }
            .minOrNull()
        return Result(
            holdings = breakdown(counted, totalValueKr) { it.holdings },
            countries = breakdown(counted, totalValueKr) { it.countries },
            sectors = breakdown(counted, totalValueKr) { it.sectors },
            overlaps = overlaps(withHoldings),
            coverage = withHoldings.map { (fund, weights) -> FundCoverage(fund.fundId, fund.name, weights.values.sumOf { it.weight }) },
            oldestPortfolioDate = oldest,
            totalValueKr = totalValueKr
        )
    }

    /**
     * En fonds poster per nyckel: dubbletter ihopslagna, ogiltiga och icke-positiva vikter strukna,
     * summa över 1 skalad till 1. `null` när uppgiften saknas eller inget återstår.
     */
    private fun normalized(entries: List<LookThroughEntry>?): Map<String, LookThroughEntry>? {
        if (entries == null) return null
        val merged = LinkedHashMap<String, LookThroughEntry>()
        for (entry in entries) {
            if (!entry.weight.isFinite() || entry.weight <= 0.0) continue
            val previous = merged[entry.key]
            merged[entry.key] = previous?.copy(weight = previous.weight + entry.weight) ?: entry
        }
        if (merged.isEmpty()) return null
        val total = merged.values.sumOf { it.weight }
        if (total <= 1.0) return merged
        return merged.mapValuesTo(LinkedHashMap()) { (_, e) -> e.copy(weight = e.weight / total) }
    }

    private fun breakdown(counted: List<Counted>, totalValueKr: Double, entriesOf: (LookThroughFund) -> List<LookThroughEntry>?): Breakdown {
        if (counted.isEmpty()) return Breakdown.EMPTY
        val missing = mutableListOf<MissingFund>()
        val names = LinkedHashMap<String, String>()
        val sums = LinkedHashMap<String, Double>()
        var coveredValueKr = 0.0
        for (c in counted) {
            val weights = normalized(entriesOf(c.fund))
            if (weights == null) {
                missing += MissingFund(c.fund.fundId, c.fund.name, c.valueKr / totalValueKr)
                continue
            }
            coveredValueKr += c.valueKr
            for ((key, entry) in weights) {
                names.putIfAbsent(key, entry.name)
                sums[key] = (sums[key] ?: 0.0) + c.valueKr * entry.weight
            }
        }
        val entries = sums
            .map { (key, valueKr) -> Exposure(key, names.getValue(key), valueKr / coveredValueKr, valueKr) }
            .sortedWith(compareByDescending<Exposure> { it.fraction }.thenBy { it.key })
        return Breakdown(entries, coveredValueKr, coveredValueKr / totalValueKr, missing)
    }

    private fun overlaps(withHoldings: List<Pair<LookThroughFund, Map<String, LookThroughEntry>>>): List<Overlap> {
        val result = mutableListOf<Overlap>()
        for (i in withHoldings.indices) {
            val (a, weightsA) = withHoldings[i]
            for (j in i + 1 until withHoldings.size) {
                val (b, weightsB) = withHoldings[j]
                val common = weightsA.keys.intersect(weightsB.keys)
                val fraction = common.sumOf { min(weightsA.getValue(it).weight, weightsB.getValue(it).weight) }
                if (fraction > 0.0) result += Overlap(a.fundId, a.name, b.fundId, b.name, fraction, common.size)
            }
        }
        return result.sortedByDescending { it.fraction }
    }
}
