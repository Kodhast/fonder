package se.kodhast.fonder.domain.usecase

import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.round
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.Holding
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.Transaction

/**
 * En fond i målportföljen som finns i appen (SET-12), med sin [position] till [NewMoneyCalc] – värdet
 * ur innehavet och, för en ETF, senaste kursen.
 */
data class TargetMember(val fund: Fund, val targetWeight: Double, val position: NewMoneyCalc.Position)

/**
 * Målportföljen mot portföljen som den ser ut i cachen (SET-12, HEM-18, ANA-16) – **ett** ställe som
 * bygger [NewMoneyCalc.Position]erna, så att Målportfölj, Nya pengar och Beslut aldrig räknar på olika
 * underlag.
 *
 * @param target den sparade målportföljen, null utan mål.
 * @param members fonderna i målet som finns i appen, i målets ordning.
 * @param removedFundIds fonder i målet som tagits bort ur appen – visas som "finns inte längre" och
 *   räknas inte (vikterna för de andra skalas då upp av [NewMoneyCalc]).
 * @param outside innehav som inte ingår i målet – visas som "utanför målet" och räknas inte.
 * @param funds alla fonder i appen (innehav och bevakade) – fondväljaren i Ändra andelar.
 * @param holdings alla innehav med aktuellt värde – förifyllningen första gången.
 */
data class TargetPortfolioSnapshot(
    val target: TargetPortfolio? = null,
    val members: List<TargetMember> = emptyList(),
    val removedFundIds: List<String> = emptyList(),
    val outside: List<Holding> = emptyList(),
    val funds: List<Fund> = emptyList(),
    val holdings: List<Holding> = emptyList()
) {
    /** Positionerna till [NewMoneyCalc] – bara fonderna i målet som finns i appen. */
    val positions: List<NewMoneyCalc.Position> get() = members.map { it.position }

    /** Mål mot nuläge per fond (HEM-18). */
    fun status(): NewMoneyCalc.StatusResult = NewMoneyCalc.targetVsCurrent(positions)

    /** Fördelningen av [amountKr] nya kronor (ANA-16). */
    fun allocate(amountKr: Double): NewMoneyCalc.AllocationResult = NewMoneyCalc.allocate(positions, amountKr)

    /**
     * Det finns ett mål men ingen av dess fonder finns kvar i appen – inget går att räkna, och Beslut,
     * Målportfölj och Nya pengar leder i stället till Ändra andelar (SET-12).
     */
    val noFundsLeft: Boolean get() = target != null && members.isEmpty()

    /** Fondens namn, null när fonden inte finns i appen. */
    fun nameOf(fundId: String): String? = funds.firstOrNull { it.fundId == fundId }?.name

    /** Rådet på Beslut (NAV-9) – null utan mål. */
    fun advice(): TargetAdvice? = if (target == null) null else TargetAdvice.of(this)

    companion object {

        /**
         * Bygger ögonblicksbilden. [prices] är cachens senaste kurser per fond-id: innehavens värde
         * ([PortfolioCalc.withCurrentValue]) och en ETF:s kurs för hela andelar. Ett innehav utan kurs
         * får värdet null (kursen saknas – räknas aldrig som noll); en fond i målet utan innehav har
         * värdet 0.
         */
        fun of(target: TargetPortfolio?, funds: List<Fund>, transactions: List<Transaction>, prices: Map<String, FundPrice>): TargetPortfolioSnapshot {
            val holdings = PortfolioCalc.withCurrentValue(PortfolioCalc.computeHoldings(funds, transactions), prices)
            if (target == null) return TargetPortfolioSnapshot(funds = funds, holdings = holdings, outside = holdings)
            val fundsById = funds.associateBy { it.fundId }
            val holdingsById = holdings.associateBy { it.fund.fundId }
            val members = target.weights.mapNotNull { weight ->
                val fund = fundsById[weight.fundId] ?: return@mapNotNull null
                val holding = holdingsById[weight.fundId]
                val etf = fund.instrumentType == InstrumentType.ETF
                TargetMember(
                    fund = fund,
                    targetWeight = weight.weight,
                    position = NewMoneyCalc.Position(
                        fundId = fund.fundId,
                        value = if (holding == null) 0.0 else holding.currentValue,
                        targetWeight = weight.weight,
                        wholeSharePrice = if (etf) prices[fund.fundId]?.nav else null,
                        wholeSharesOnly = etf
                    )
                )
            }
            val targetIds = target.weights.mapTo(mutableSetOf()) { it.fundId }
            return TargetPortfolioSnapshot(
                target = target,
                members = members,
                removedFundIds = target.weights.map { it.fundId }.filter { it !in fundsById },
                outside = holdings.filter { it.fund.fundId !in targetIds },
                funds = funds,
                holdings = holdings
            )
        }
    }
}

/** [TargetPortfolioSnapshot] och transaktionerna den räknades ur – se [TargetPortfolioSource.observeWithTransactions]. */
data class TargetPortfolioReading(val snapshot: TargetPortfolioSnapshot, val transactions: List<Transaction>)

/** Åt vilket håll en fond avviker från målet (HEM-18). */
enum class TargetSide {
    OVER,
    UNDER,
    ON;

    companion object {
        /** Minst en hel krona åt något håll; mindre än så är avrundning och räknas som på målet. */
        const val MIN_KR = 1.0

        fun of(deviationKr: Double): TargetSide = when {
            deviationKr >= MIN_KR -> OVER
            deviationKr <= -MIN_KR -> UNDER
            else -> ON
        }
    }
}

/** En fonds avvikelse från målet i kronor – positivt = över målet (HEM-18) – och dess mål 0..1. */
data class TargetDeviation(val fundName: String, val deviationKr: Double, val targetWeight: Double) {
    val side: TargetSide get() = TargetSide.of(deviationKr)
}

/**
 * Besluts råd mot målportföljen (NAV-9, HEM-8): fonden som ligger längst under målet i kronor – dit
 * nästa insättning ska – och avvikelsen per fond. Aldrig ett sälj. Räknas ur samma
 * [TargetPortfolioSnapshot] som Målportfölj och Nya pengar.
 *
 * @param nextFundName fonden längst under målet; null när ingen ligger under (portföljen ligger på
 *   målet), när en kurs saknas, när inget är investerat än och när målets fonder inte finns kvar.
 * @param nextUnderKr hur långt under målet den ligger, i kronor.
 * @param missingPriceFundNames fonder i målet med innehav men utan kurs – då räknas ingen avvikelse.
 * @param nothingInvested fonderna i målet har inget värde än (S = 0): nästa insättning fördelas enligt
 *   målet, ingen fond är "längst under" och ingen rad är "på målet".
 * @param noFundsLeft ingen av målets fonder finns kvar i appen ([TargetPortfolioSnapshot.noFundsLeft]).
 * @param noTarget ingen målportfölj är satt, bytesförslagen mot riskprofilen är av (SET-14, förvalet) och det finns
 *   innehav: rådet är att sätta en (NAV-9, HEM-13, issue #352). Inget annat fält är satt.
 */
data class TargetAdvice(
    val nextFundName: String? = null,
    val nextUnderKr: Double? = null,
    val deviations: List<TargetDeviation> = emptyList(),
    val missingPriceFundNames: List<String> = emptyList(),
    val nothingInvested: Boolean = false,
    val noFundsLeft: Boolean = false,
    val noTarget: Boolean = false
) {
    /** Ingen fond ligger under målet och inget saknas – portföljen ligger på målet. */
    val onTarget: Boolean get() = nextFundName == null && missingPriceFundNames.isEmpty() && !nothingInvested && !noFundsLeft && !noTarget

    /** Det finns ett mål att ge råd mot – då ersätter rådet bytesförslagen (SET-12). Utan mål ([noTarget]) gör det inte det. */
    val hasTarget: Boolean get() = !noTarget

    companion object {

        fun of(snapshot: TargetPortfolioSnapshot): TargetAdvice {
            if (snapshot.noFundsLeft) return TargetAdvice(noFundsLeft = true)
            val names = snapshot.members.associate { it.fund.fundId to it.fund.name }
            return when (val status = snapshot.status()) {
                is NewMoneyCalc.MissingPrice -> TargetAdvice(missingPriceFundNames = status.fundIds.mapNotNull { names[it] })

                is NewMoneyCalc.Status -> {
                    val deviations = status.rows.map { TargetDeviation(names.getValue(it.fundId), it.deviationKr, it.targetWeight) }
                    // Inget investerat än: ingen fond ligger "längst under" – första insättningen fördelas enligt målet.
                    if (status.totalValueKr <= 0.0) return TargetAdvice(deviations = deviations, nothingInvested = true)
                    val next = status.rows.filter { TargetSide.of(it.deviationKr) == TargetSide.UNDER }.minByOrNull { it.deviationKr }
                    TargetAdvice(
                        nextFundName = next?.let { names[it.fundId] },
                        nextUnderKr = next?.let { round(abs(it.deviationKr)) },
                        deviations = deviations
                    )
                }
            }
        }
    }
}

/** Köpen i den ordning Nya pengar visar dem (ANA-16): störst köp först, vid lika störst underskott. */
val NewMoneyCalc.Allocation.buysLargestFirst: List<NewMoneyCalc.Buy>
    get() = buys.sortedWith(compareByDescending<NewMoneyCalc.Buy> { it.buyKr }.thenByDescending { it.shortfallKr })

/** Fonden som låg längst under målet före köpen, i kronor – null när ingen låg under ([TargetSide]). */
val NewMoneyCalc.Allocation.furthestBelowFundId: String?
    get() = buys.filter { TargetSide.of(it.deviationBeforeKr) == TargetSide.UNDER }.minByOrNull { it.deviationBeforeKr }?.fundId

/**
 * Läser [TargetPortfolioSnapshot] ur målet, fonderna, transaktionerna och **cachade** kurser – aldrig
 * nätverket, så att Beslut och flikens märke kan läsa den utan att utlösa en hämtning (samma princip
 * som [CachedRiskBaseSource]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TargetPortfolioSource @Inject constructor(
    private val preferencesRepository: PreferencesRepository,
    private val transactionRepository: TransactionRepository,
    private val fundPriceRepository: FundPriceRepository
) {

    fun observe(): Flow<TargetPortfolioSnapshot> = observeWithTransactions().map { it.snapshot }.distinctUntilChanged()

    /**
     * Ögonblicksbilden med transaktionerna den räknades ur – bara Målportfölj, vars likvid på väg
     * (HEM-19) ska räknas på **samma** läsning, så att ett nytt köp aldrig syns i innehaven men inte i
     * likviden. Transaktionerna hålls utanför [TargetPortfolioSnapshot], så att dess likhet (och
     * Besluts, Nya pengars) inte jämför hela listan.
     */
    fun observeWithTransactions(): Flow<TargetPortfolioReading> = combine(
        preferencesRepository.targetPortfolio,
        transactionRepository.observeFunds(),
        transactionRepository.observeTransactions()
    ) { target, funds, transactions -> Triple(target, funds, transactions) }
        .flatMapLatest { (target, funds, transactions) ->
            val holdingIds = transactions.map { it.fundId }
            val ids = (holdingIds + target?.weights?.map { it.fundId }.orEmpty()).distinct()
            fundPriceRepository.observeLatestPrices(ids).map { prices -> TargetPortfolioReading(TargetPortfolioSnapshot.of(target, funds, transactions, prices), transactions) }
        }
        .distinctUntilChanged()

    /**
     * Besluts råd (NAV-9). Utan mål läses varken fonder eller kurser: med bytesförslagen mot riskprofilen av (SET-14,
     * förvalet) är rådet att sätta en målportfölj ([TargetAdvice.noTarget], issue #352) när det finns innehav, med dem på null – då är
     * bytesplanen rådet, som före #352.
     */
    fun observeAdvice(): Flow<TargetAdvice?> = combine(
        preferencesRepository.targetPortfolio.map { it != null }.distinctUntilChanged(),
        preferencesRepository.switchPlanEnabled
    ) { hasTarget, planEnabled -> hasTarget to planEnabled }
        .distinctUntilChanged()
        .flatMapLatest { (hasTarget, planEnabled) ->
            when {
                hasTarget -> observe().map { it.advice() }

                planEnabled -> flowOf(null)

                // Utan innehav finns inget att fördela (Ändra andelar börjar som innehaven): då inget råd, Besluts tomma läge.
                else -> combine(transactionRepository.observeFunds(), transactionRepository.observeTransactions()) { funds, transactions ->
                    PortfolioCalc.computeHoldings(funds, transactions).isNotEmpty()
                }.distinctUntilChanged().map { owns -> if (owns) TargetAdvice(noTarget = true) else null }
            }
        }
        .distinctUntilChanged()
}
