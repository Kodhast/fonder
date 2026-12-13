package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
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
import kotlinx.coroutines.flow.mapLatest
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.AccountType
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

    /** Rådet på Beslut (NAV-9) – null utan mål. [gate] avgör om ett säljråd får ges (ANA-17). */
    fun advice(gate: RebalanceGate = RebalanceGate.OFF): TargetAdvice? = if (target == null) null else TargetAdvice.of(this, gate)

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

/**
 * Allt rådet mot målet räknas på, ur **en** läsning: ögonblicksbilden, flytten (HEM-19) och spärren för säljrådet
 * (ANA-17) – se [TargetPortfolioSource.observeAdviceReading]. Målportfölj och Beslut läser samma, så de aldrig säger
 * olika om en fond utanför bandet.
 */
data class TargetAdviceReading(val snapshot: TargetPortfolioSnapshot, val move: MoveProgressCalc.Result?, val gate: RebalanceGate) {
    val advice: TargetAdvice? get() = snapshot.advice(gate)
}

/**
 * Får ombalanseringsrådet (ANA-17) ges, och är det avstått? [allowed] är falskt utanför ISK/KF (SET-4) och medan
 * flytten pågår (HEM-19); [dismissedAtEpochDay] är dagen användaren avstod, när det är inom [RebalanceCalc.DISMISS_DAYS]
 * dagar – annars null.
 */
data class RebalanceGate(val allowed: Boolean, val dismissedAtEpochDay: Long? = null) {
    companion object {
        /** Inget säljråd – för de som bara behöver avvikelsen och nästa insättning. */
        val OFF = RebalanceGate(allowed = false)
    }
}

/**
 * En fond utanför sitt band (ANA-17): vikten nu och målet (0..1) och bandets bredd åt varje håll i procentenheter.
 */
data class OutOfBandFund(val fundId: String, val fundName: String, val currentWeight: Double, val targetWeight: Double, val bandPp: Double) {
    val bandLow: Double get() = (targetWeight - bandPp / 100.0).coerceAtLeast(0.0)
    val bandHigh: Double get() = (targetWeight + bandPp / 100.0).coerceAtMost(1.0)
}

/** Ett ben i ombalanseringsrådet: sälj eller köp [amountKr] i [fundName]; [shares] hela andelar för en ETF, annars null. */
data class RebalanceLeg(val fundId: String, val fundName: String, val sell: Boolean, val amountKr: Double, val shares: Long?)

/**
 * Ombalanseringsrådet (ANA-17, issue #351) ur [RebalanceCalc]: fonderna utanför bandet, den som ligger längst utanför
 * först, och benen, säljen först. [redistributedToFundName] är fonden som fick ETF-resten när den köps (null annars);
 * [leftoverKr] det som blir över när alla köp är ETF:er. [dismissedAtEpochDay]: dagen användaren avstod – rådet räknas
 * då inte och visas bara längst ned på Beslut med Ångra.
 */
data class RebalanceAdvice(
    val outOfBand: List<OutOfBandFund>,
    val legs: List<RebalanceLeg>,
    val redistributedKr: Double = 0.0,
    val redistributedToFundName: String? = null,
    val leftoverKr: Double = 0.0,
    val dismissedAtEpochDay: Long? = null
) {
    val dismissed: Boolean get() = dismissedAtEpochDay != null

    /** Dagen rådet visas igen om det fortfarande gäller; null när det inte är avstått. */
    val dismissedUntilEpochDay: Long? get() = dismissedAtEpochDay?.plus(RebalanceCalc.DISMISS_DAYS)

    val soldKr: Double get() = legs.filter { it.sell }.sumOf { it.amountKr }
    val buyCount: Int get() = legs.count { !it.sell }

    /** Antalet ETF:er som handlas – då tillkommer courtage (Mats beslut 8: en rad utan belopp). */
    val etfCount: Int get() = legs.count { it.shares != null }

    companion object {
        fun of(advice: RebalanceCalc.Advice, names: Map<String, String>, dismissedAtEpochDay: Long?): RebalanceAdvice {
            val recipientBought = advice.legs.any { !it.sell && it.fundId == advice.redistributedToFundId }
            return RebalanceAdvice(
                outOfBand = advice.outOfBand
                    .sortedByDescending { kotlin.math.abs(it.deviationPp ?: 0.0) / RebalanceCalc.bandPp(it.targetWeight) }
                    .map { OutOfBandFund(it.fundId, names.getValue(it.fundId), it.currentWeight ?: 0.0, it.targetWeight, RebalanceCalc.bandPp(it.targetWeight)) },
                legs = advice.legs.map { RebalanceLeg(it.fundId, names.getValue(it.fundId), it.sell, it.amountKr, it.shares) },
                redistributedKr = if (recipientBought) advice.redistributedKr else 0.0,
                redistributedToFundName = if (recipientBought) advice.redistributedToFundId?.let(names::getValue) else null,
                leftoverKr = advice.leftoverKr,
                dismissedAtEpochDay = dismissedAtEpochDay
            )
        }
    }
}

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
 * @param rebalance säljrådet när en fond ligger utanför sitt band (ANA-17, issue #351) och [RebalanceGate] tillåter
 *   det – även avstått, då med [RebalanceAdvice.dismissed]. Null annars; då gäller nästa insättning som förut.
 */
data class TargetAdvice(
    val nextFundName: String? = null,
    val nextUnderKr: Double? = null,
    val deviations: List<TargetDeviation> = emptyList(),
    val missingPriceFundNames: List<String> = emptyList(),
    val nothingInvested: Boolean = false,
    val noFundsLeft: Boolean = false,
    val noTarget: Boolean = false,
    val rebalance: RebalanceAdvice? = null
) {
    /** Ett säljråd som inte är avstått väntar på ett beslut – räknas i märket och notisen (ANA-17). */
    val rebalanceWaiting: Boolean get() = rebalance?.dismissed == false

    /** Ingen fond ligger under målet och inget saknas – portföljen ligger på målet. */
    val onTarget: Boolean get() = nextFundName == null && missingPriceFundNames.isEmpty() && !nothingInvested && !noFundsLeft && !noTarget

    /** Det finns ett mål att ge råd mot – då ersätter rådet bytesförslagen (SET-12). Utan mål ([noTarget]) gör det inte det. */
    val hasTarget: Boolean get() = !noTarget

    companion object {

        fun of(snapshot: TargetPortfolioSnapshot, gate: RebalanceGate = RebalanceGate.OFF): TargetAdvice {
            if (snapshot.noFundsLeft) return TargetAdvice(noFundsLeft = true)
            val names = snapshot.members.associate { it.fund.fundId to it.fund.name }
            return when (val status = snapshot.status()) {
                is NewMoneyCalc.MissingPrice -> TargetAdvice(missingPriceFundNames = status.fundIds.mapNotNull { names[it] })

                is NewMoneyCalc.Status -> {
                    val deviations = status.rows.map { TargetDeviation(names.getValue(it.fundId), it.deviationKr, it.targetWeight) }
                    // Inget investerat än: ingen fond ligger "längst under" – första insättningen fördelas enligt målet.
                    if (status.totalValueKr <= 0.0) return TargetAdvice(deviations = deviations, nothingInvested = true)
                    val next = status.rows.filter { TargetSide.of(it.deviationKr) == TargetSide.UNDER }.minByOrNull { it.deviationKr }
                    val rebalance = if (gate.allowed) RebalanceCalc.compute(snapshot.positions) as? RebalanceCalc.Advice else null
                    TargetAdvice(
                        nextFundName = next?.let { names[it.fundId] },
                        nextUnderKr = next?.let { round(abs(it.deviationKr)) },
                        deviations = deviations,
                        rebalance = rebalance?.let { RebalanceAdvice.of(it, names, gate.dismissedAtEpochDay) }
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
class TargetPortfolioSource internal constructor(
    private val preferencesRepository: PreferencesRepository,
    private val transactionRepository: TransactionRepository,
    private val fundPriceRepository: FundPriceRepository,
    private val pendingProceedsSource: PendingProceedsSource,
    private val today: () -> LocalDate
) {
    @Inject
    constructor(
        preferencesRepository: PreferencesRepository,
        transactionRepository: TransactionRepository,
        fundPriceRepository: FundPriceRepository,
        pendingProceedsSource: PendingProceedsSource
    ) : this(preferencesRepository, transactionRepository, fundPriceRepository, pendingProceedsSource, LocalDate::now)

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
     * [TargetAdviceReading]: ögonblicksbilden, flytten med likviden på väg ([PendingProceedsSource], räknad på samma
     * läsning av transaktionerna) och spärren för säljrådet – ISK/KF (SET-4), ingen pågående flytt (HEM-19) och avståendet
     * ([PreferencesRepository.rebalanceDismissedAtEpochDay], [RebalanceCalc.DISMISS_DAYS] dagar). Ett innehav utanför målet
     * som användaren behåller ([PreferencesRepository.keptOutsideTargetFundIds], issue #356) räknas inte som kvar att sälja.
     */
    fun observeAdviceReading(): Flow<TargetAdviceReading> = combine(
        observeWithTransactions(),
        pendingProceedsSource.observeContext(),
        preferencesRepository.accountType,
        preferencesRepository.rebalanceDismissedAtEpochDay,
        preferencesRepository.keptOutsideTargetFundIds
    ) { reading, context, accountType, dismissedAt, kept -> RebalanceInputs(reading, context, accountType, dismissedAt, kept) }
        .mapLatest { input ->
            val snapshot = input.reading.snapshot
            val pending = pendingProceedsSource.pendingFor(snapshot, input.reading.transactions, input.context)
            val move = MoveProgressCalc.compute(snapshot.target, snapshot.holdings, pending, input.kept)
            val gate = RebalanceGate(
                allowed = input.accountType == AccountType.ISK_KF && move?.inProgress != true,
                dismissedAtEpochDay = input.dismissedAt?.takeIf { RebalanceCalc.isDismissed(it, today().toEpochDay()) }
            )
            TargetAdviceReading(snapshot, move, gate)
        }
        .distinctUntilChanged()

    private data class RebalanceInputs(
        val reading: TargetPortfolioReading,
        val context: PortfolioRiskSource.Context?,
        val accountType: AccountType?,
        val dismissedAt: Long?,
        val kept: Set<String>
    )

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
                hasTarget -> observeAdviceReading().map { it.advice }

                planEnabled -> flowOf(null)

                // Utan innehav finns inget att fördela (Ändra andelar börjar som innehaven): då inget råd, Besluts tomma läge.
                else -> combine(transactionRepository.observeFunds(), transactionRepository.observeTransactions()) { funds, transactions ->
                    PortfolioCalc.computeHoldings(funds, transactions).isNotEmpty()
                }.distinctUntilChanged().map { owns -> if (owns) TargetAdvice(noTarget = true) else null }
            }
        }
        .distinctUntilChanged()
}
