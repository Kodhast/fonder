package se.kodhast.fonder.ui.jamforelse

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.datastore.BenchmarkComponentRef
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.di.DefaultDispatcher
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.ChartPeriodFilter
import se.kodhast.fonder.domain.usecase.FacitSnapshot
import se.kodhast.fonder.domain.usecase.FacitSummary
import se.kodhast.fonder.domain.usecase.IndexBenchmarkSelector
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.PortfolioCalc
import se.kodhast.fonder.domain.usecase.PortfolioReturnSeriesCalc
import se.kodhast.fonder.domain.usecase.ReferenceComparisonCalc
import se.kodhast.fonder.worker.BackgroundWork
import se.kodhast.fonder.worker.FundPriceRefreshScheduler
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.common.RetrySignal
import se.kodhast.ui.common.catchAsDetailError
import se.kodhast.ui.common.restartOn
import se.kodhast.ui.common.valueOrNull

/** Referenserna på Jämförelse (issue #359), i skärmens ordning. */
enum class ReferenceKind { RANTA, SVERIGE, VARLD, EGET }

/** En referens värde för vald period – eller varför det saknas (ANA-4: hellre sagt än gissat). */
@Immutable
sealed interface ReferenceValue {
    /** Referensen väljs eller dess kurser hämtas i bakgrunden ("Hämtar …", UI-19). */
    data object Fetching : ReferenceValue

    /** Referensens kurser når inte periodens början – ingen siffra, raden går inte att välja. */
    data object MissingHistory : ReferenceValue

    /** Ingen fond av den sorten fanns i källans katalog. */
    data object Unavailable : ReferenceValue

    data class Available(
        /** Referensens kurva i periodens fönster, nollställd mot periodens första dag. */
        val points: ImmutableList<Pair<Long, Double>>,
        val referenceReturn: Double,
        /** Portföljens avkastning minus referensens; plus = dina fonder gick bättre. */
        val differenceFraction: Double,
        /** Portföljens värde minus skuggportföljens sista dagen; plus = dina fonder gick bättre. */
        val differenceKr: Double
    ) : ReferenceValue
}

/** En rad på kortet "Mot andra sätt att spara". */
@Immutable
data class ReferenceRow(
    val kind: ReferenceKind,
    /** Referensens fond (en blandning som "70 % X / 30 % Y"), null tills den är vald. */
    val fundName: String?,
    val value: ReferenceValue,
    /** Referensen är ett eget innehav som är minst halva portföljen – skillnaden blir då liten. */
    val ownedMostly: Boolean = false
) {
    val selectable: Boolean get() = value is ReferenceValue.Available
}

/** Det Jämförelse visar för vald period. */
@Immutable
data class JamforelseView(
    /** Inga transaktioner – inget att jämföra, tomt läge. */
    val hasTransactions: Boolean = false,
    /** Portföljens kurva i periodens fönster; tom när historiken inte räcker till två punkter. */
    val portfolioPoints: ImmutableList<Pair<Long, Double>> = persistentListOf(),
    val portfolioReturn: Double? = null,
    /** Portföljens kurva når hela periodens längd bakåt; annars gäller siffrorna sedan första köpet. */
    val coversPeriod: Boolean = true,
    val purchaseEpochDays: ImmutableList<Long> = persistentListOf(),
    val rows: ImmutableList<ReferenceRow> = persistentListOf(),
    /** Något innehav saknade kurs en värderad dag (HEM-2). */
    val partial: Boolean = false,
    val facit: FacitSnapshot = FacitSnapshot()
)

@Immutable
data class JamforelseUiState(
    val view: DetailUiState<JamforelseView> = DetailUiState.Loading,
    val period: ChartPeriodFilter.Period = DEFAULT_PERIOD,
    /** Vald rad; förval ränta. Faller tillbaka på första valbara raden när den valda saknar siffra. */
    val selected: ReferenceKind = ReferenceKind.RANTA,
    /** Den senast valda egna fonden saknade ISIN och sparades inte. */
    val customPickFailed: Boolean = false
) {
    /** Raden diagrammet ritar: den valda om den har en kurva, annars den första som har det. */
    val chartRow: ReferenceRow?
        get() {
            val rows = view.valueOrNull()?.rows.orEmpty()
            return rows.firstOrNull { it.kind == selected && it.selectable } ?: rows.firstOrNull { it.selectable }
        }

    companion object {
        val DEFAULT_PERIOD = ChartPeriodFilter.Period.ETT_AR
    }
}

/** Användarens handlingar på Jämförelse, till [JamforelseViewModel.onEvent]. */
sealed interface JamforelseEvent {
    data class SelectPeriod(val period: ChartPeriodFilter.Period) : JamforelseEvent

    /** Ett tryck på en rad – den referensen ritas i diagrammet. Sparas inte. */
    data class SelectReference(val kind: ReferenceKind) : JamforelseEvent

    /** Fonden från Fondsöks valläge blir det egna valet (issue #102). */
    data class ChooseCustom(val fund: Fund) : JamforelseEvent

    /** Tar bort det egna valet. */
    data object ClearCustom : JamforelseEvent

    /** "Försök igen" efter ett läsfel (NFR-6). */
    data object Retry : JamforelseEvent
}

/**
 * Jämförelse (issue #359): portföljen mot ränta, Stockholmsbörsen, världsindex och ett eget val, för vald
 * period, och Facits sammanfattning. Läser **bara cachen** – referenserna väljs och deras kurser hämtas av
 * bakgrundsjobbet ([se.kodhast.fonder.worker.FundPriceUpdateWorker.scanBenchmark]), som skärmen ber om en gång
 * när en referens saknas. Beräkningen är [ReferenceComparisonCalc].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class JamforelseViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val fundPriceRepository: FundPriceRepository,
    private val fundMetadataRepository: FundMetadataRepository,
    private val preferencesRepository: PreferencesRepository,
    private val fundPriceRefreshScheduler: FundPriceRefreshScheduler,
    facitSummary: FacitSummary,
    @param:DefaultDispatcher private val computation: CoroutineDispatcher
) : ViewModel() {

    private val period = MutableStateFlow(JamforelseUiState.DEFAULT_PERIOD)
    private val selected = MutableStateFlow(ReferenceKind.RANTA)
    private val customPickFailed = MutableStateFlow(false)
    private val retrySignal = RetrySignal()

    /** Skanningen den här skärmen bett om: begärd, igång, klar. Se [requestScanIfMissing] – högst en begäran per skärm. */
    private enum class Scan { NONE, REQUESTED, RUNNING, DONE }

    private var scan = Scan.NONE

    private data class References(
        val world: List<BenchmarkComponentRef>,
        val singles: Map<IndexBenchmarkSelector.Kind, String>,
        val custom: String?
    ) {
        val isins: List<String> get() = (world.map { it.isin } + singles.values + listOfNotNull(custom)).distinct()
    }

    private val references: Flow<References> = combine(
        preferencesRepository.benchmark,
        preferencesRepository.singleReferences,
        preferencesRepository.chosenBenchmarkIsin,
        ::References
    )

    private data class Input(
        val funds: List<Fund>,
        val transactions: List<Transaction>,
        val references: References,
        val histories: Map<String, List<FundPrice>>,
        val fetching: Boolean
    )

    private val input: Flow<Input> =
        combine(transactionRepository.observeFunds(), transactionRepository.observeTransactions(), references, ::Triple)
            .flatMapLatest { (funds, transactions, refs) ->
                if (transactions.isEmpty()) return@flatMapLatest flowOf(Input(funds, transactions, refs, emptyMap(), fetching = false))
                val first = transactions.minOf { it.epochDay }
                val ids = (funds.map { it.fundId } + refs.isins).distinct()
                combine(fundPriceRepository.observeHistories(ids, first), fundPriceRefreshScheduler.observeRunningWork()) { histories, running ->
                    Input(funds, transactions, refs, histories, fetching = BackgroundWork.BENCHMARK_SCAN in running)
                }
            }

    val uiState: StateFlow<JamforelseUiState> =
        combine(input, period, facitSummary.observe()) { current, chosenPeriod, facit ->
            requestScanIfMissing(current)
            scan = when {
                current.fetching && scan != Scan.NONE -> Scan.RUNNING

                scan == Scan.RUNNING -> Scan.DONE

                // Jobbet hann klart mellan två emissioner, eller WorkManager rapporterade det aldrig som igång.
                scan == Scan.REQUESTED && !missing(current) -> Scan.DONE

                else -> scan
            }
            // "Hämtar …" medan skanningen är begärd eller igång – också innan WorkManager hunnit starta den.
            val fetching = current.fetching || scan == Scan.REQUESTED || scan == Scan.RUNNING
            withContext(computation) { build(current, chosenPeriod, facit, fetching) }
        }.map { DetailUiState.Content(it) as DetailUiState<JamforelseView> }
            .catchAsDetailError(AppErrors) { it }
            .restartOn(retrySignal)
            .combine(combine(period, selected, customPickFailed, ::Triple)) { view, (chosenPeriod, kind, failed) ->
                JamforelseUiState(view = view, period = chosenPeriod, selected = kind, customPickFailed = failed)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), JamforelseUiState())

    fun onEvent(event: JamforelseEvent) {
        when (event) {
            is JamforelseEvent.SelectPeriod -> period.value = event.period
            is JamforelseEvent.SelectReference -> selected.value = event.kind
            is JamforelseEvent.ChooseCustom -> chooseCustom(event.fund)
            JamforelseEvent.ClearCustom -> clearCustom()
            JamforelseEvent.Retry -> retrySignal.retry()
        }
    }

    /**
     * Ber bakgrundsjobbet välja och hämta referenserna när någon saknas, högst en gång per skärm och bara med
     * transaktioner – skanningen kostar källfrågor och en historikhämtning per referens. Misslyckas den frågar
     * nästa besök igen; ingen omförsökssnurra.
     */
    private fun requestScanIfMissing(input: Input) {
        if (scan != Scan.NONE || input.transactions.isEmpty() || !missing(input)) return
        scan = Scan.REQUESTED
        fundPriceRefreshScheduler.triggerBenchmarkScan()
    }

    /** En referens är inte vald än, eller dess kurser saknas i cachen. */
    private fun missing(input: Input): Boolean = input.references.world.isEmpty() ||
        input.references.singles.size < IndexBenchmarkSelector.Kind.entries.size ||
        input.references.isins.any { input.histories[it].isNullOrEmpty() }

    private suspend fun build(input: Input, period: ChartPeriodFilter.Period, facit: FacitSnapshot, fetching: Boolean): JamforelseView {
        if (input.transactions.isEmpty()) return JamforelseView(hasTransactions = false, facit = facit)
        val historyByFundId = input.funds.associate { it.fundId to input.histories[it.fundId].orEmpty() }
        val series = PortfolioReturnSeriesCalc.compute(input.funds, input.transactions, historyByFundId)
        val window = ReferenceComparisonCalc.window(series, period)
        val purchases = input.transactions.filter { it.type == TransactionType.KOP }.map { it.epochDay }.distinct().sorted().toImmutableList()
        val names = fundMetadataRepository.cachedMetadataFor(input.references.isins).mapValues { it.value.name }
        val shares = valueShareByIsin(input.funds, input.transactions, historyByFundId)

        fun row(kind: ReferenceKind, refs: List<BenchmarkComponentRef>?): ReferenceRow {
            if (refs.isNullOrEmpty()) {
                return ReferenceRow(kind, fundName = null, value = if (fetching) ReferenceValue.Fetching else ReferenceValue.Unavailable)
            }
            val label = label(refs, names)
            val histories = refs.map { input.histories[it.isin].orEmpty() }
            val value = when {
                window == null -> ReferenceValue.MissingHistory

                histories.any { it.isEmpty() } -> if (fetching) ReferenceValue.Fetching else ReferenceValue.MissingHistory

                else -> when (
                    val outcome = ReferenceComparisonCalc.compare(
                        input.funds,
                        input.transactions,
                        historyByFundId,
                        window,
                        refs.zip(histories).map { (ref, history) -> PortfolioReturnSeriesCalc.BenchmarkComponent(ref.weight, history) }
                    )
                ) {
                    ReferenceComparisonCalc.Outcome.MissingHistory -> ReferenceValue.MissingHistory

                    is ReferenceComparisonCalc.Outcome.Available -> ReferenceValue.Available(
                        points = outcome.points.toImmutableList(),
                        referenceReturn = outcome.referenceReturn,
                        differenceFraction = outcome.differenceFraction,
                        differenceKr = outcome.differenceKr
                    )
                }
            }
            val owned = refs.sumOf { ref -> ref.weight * (shares[ref.isin] ?: 0.0) }
            return ReferenceRow(kind, label, value, ownedMostly = owned >= OWNED_MOSTLY_SHARE)
        }

        val refs = input.references
        val rows = buildList {
            add(row(ReferenceKind.RANTA, refs.singles[IndexBenchmarkSelector.Kind.SHORT_RATE]?.let { listOf(BenchmarkComponentRef(it, 1.0)) }))
            add(row(ReferenceKind.SVERIGE, refs.singles[IndexBenchmarkSelector.Kind.SWEDEN_EQUITY]?.let { listOf(BenchmarkComponentRef(it, 1.0)) }))
            add(row(ReferenceKind.VARLD, refs.world))
            refs.custom?.let { add(row(ReferenceKind.EGET, listOf(BenchmarkComponentRef(it, 1.0)))) }
        }
        return JamforelseView(
            hasTransactions = true,
            portfolioPoints = window?.points.orEmpty().toImmutableList(),
            portfolioReturn = window?.portfolioReturn,
            coversPeriod = window == null || period.days.let { days -> days == null || window.startEpochDay <= window.endEpochDay - days + PERIOD_SLACK_DAYS },
            purchaseEpochDays = purchases,
            rows = rows.toImmutableList(),
            partial = series.partial,
            facit = facit
        )
    }

    /** En fond namnges rakt av, en blandning som "70 % X / 30 % Y"; okänt namn visar ISIN:et hellre än inget. */
    private fun label(refs: List<BenchmarkComponentRef>, names: Map<String, String>): String = if (refs.size == 1) {
        names[refs.single().isin] ?: refs.single().isin
    } else {
        refs.joinToString(" / ") { ref -> "${MoneyFormat.percent(ref.weight)} ${names[ref.isin] ?: ref.isin}" }
    }

    /** Varje ISIN:s andel av portföljens värde i dag, för upplysningen om att referensen är ett eget innehav. */
    private fun valueShareByIsin(funds: List<Fund>, transactions: List<Transaction>, historyByFundId: Map<String, List<FundPrice>>): Map<String, Double> {
        val values = PortfolioCalc.computeHoldings(funds, transactions).mapNotNull { holding ->
            val isin = holding.fund.isin ?: return@mapNotNull null
            val nav = historyByFundId[holding.fund.fundId].orEmpty().maxByOrNull { it.epochDay }?.nav ?: return@mapNotNull null
            isin to holding.netShares * nav
        }
        val total = values.sumOf { it.second }
        if (total <= 0.0) return emptyMap()
        return values.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() / total }
    }

    /**
     * Sparar [fund] som eget val (issue #102). Katalogens träffar saknar ISIN, så det slås upp – hela
     * jämförelsekedjan är ISIN-nycklad. Går det inte **sparas ingenting** och skärmen säger varför. Ett sparat
     * val startar en skanning direkt, så fondens kurser inte dröjer till nästa körning.
     */
    private var customJob: Job? = null

    private fun chooseCustom(fund: Fund) {
        // Ett nytt val avbryter ett pågående: ETF-uppslaget går över nätet och fick annars skriva över ett senare val.
        customJob?.cancel()
        customJob = viewModelScope.launch {
            val isin = fund.isin ?: fundPriceRepository.lookupIsin(fund.fundId)
            if (isin == null) {
                customPickFailed.value = true
                return@launch
            }
            customPickFailed.value = false
            // En ETF som inte bevakas finns inte i metadatacachen, och namnet läses bara därifrån. Uppslaget är bara
            // för namnet: går det fel sparas valet ändå.
            suspendRunCatching {
                if (fund.instrumentType == InstrumentType.ETF && fundMetadataRepository.cachedMetadataFor(listOf(isin)).isEmpty()) {
                    fundMetadataRepository.cacheEtfFacts(isin)
                }
            }
            preferencesRepository.setChosenBenchmarkIsin(isin)
            selected.value = ReferenceKind.EGET
            scan = Scan.REQUESTED
            fundPriceRefreshScheduler.triggerBenchmarkScan()
        }
    }

    private fun clearCustom() {
        customJob?.cancel()
        customJob = viewModelScope.launch {
            customPickFailed.value = false
            preferencesRepository.clearChosenBenchmarkIsin()
            if (selected.value == ReferenceKind.EGET) selected.value = ReferenceKind.RANTA
        }
    }

    private companion object {
        /** Från den här andelen av portföljen säger raden att referensen är ett eget innehav (issue #359). */
        const val OWNED_MOSTLY_SHARE = 0.5

        /** Fönstrets första NAV-dag kan ligga några dagar efter periodens början (helger, helgdagar) utan att perioden är kortare. */
        const val PERIOD_SLACK_DAYS = 7L
    }
}
