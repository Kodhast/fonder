package se.kodhast.fonder.ui.portfolj

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.repository.FundExposureRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.data.repository.analysisHistory
import se.kodhast.fonder.data.repository.isPriceStale
import se.kodhast.fonder.data.repository.refreshFund
import se.kodhast.fonder.di.DefaultDispatcher
import se.kodhast.fonder.domain.model.FundExposure
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.Holding
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc
import se.kodhast.fonder.domain.usecase.PortfolioCalc
import se.kodhast.fonder.domain.usecase.PortfolioExposureCalc
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc
import se.kodhast.fonder.domain.usecase.PortfolioPerformanceCalc
import se.kodhast.fonder.domain.usecase.PortfolioTotalCalc
import se.kodhast.fonder.worker.BackgroundWork
import se.kodhast.fonder.worker.FundPriceRefreshScheduler
import se.kodhast.ui.common.ListUiState
import se.kodhast.ui.common.RetrySignal
import se.kodhast.ui.common.UiError
import se.kodhast.ui.common.catchAsListError
import se.kodhast.ui.common.errorOrNull
import se.kodhast.ui.common.itemsOrEmpty
import se.kodhast.ui.common.restartOn
import se.kodhast.ui.common.toListUiState

@Immutable
data class PortfoljUiState(
    /** Innehaven — laddning, tomt (POR-2), fel eller innehav (NFR-6). */
    val list: ListUiState<Holding> = ListUiState.Loading,
    val totalInvested: Double = 0.0,
    val totalValue: Double = 0.0,
    val totalGainLoss: Double = 0.0,
    val totalGainLossFraction: Double? = null,
    /** Totalresultat och pengaviktad avkastning över alla transaktioner, även helt sålda fonder (POR-3, issue #191). */
    val total: PortfolioTotalCalc.Result = PortfolioTotalCalc.Result.EMPTY,
    /** Dag/vecka/månads-förändring per fond, se issue #14 (POR-5). Nyckel: `Fund.fundId`. */
    val performance: ImmutableMap<String, PortfolioPerformanceCalc.HoldingPerformance> = persistentMapOf(),
    /** Äldsta NAV-datumet bland innehav med känt värde, för "per <datum>" bredvid totalen (POR-7, issue #27). */
    val navEpochDay: Long? = null,
    /** Säljsignal-status och ev. vinstsignal per innehav (ANA-3/ANA-8, POR-8, issue #26). Nyckel: `Fund.fundId`. */
    val analysis: ImmutableMap<String, FundAnalysisCalc.Analysis> = persistentMapOf(),
    /** Exponeringskarta: andel per fondtyp/region/index-aktivt (POR-9, issue #66). */
    val exposure: PortfolioExposureCalc.Result = EMPTY_EXPOSURE,
    /**
     * Risknivå (1–7, TP-21) per innehav (UI-10, issue #85). Nyckel: `Fund.fundId`. En fond utan
     * känd risknivå saknas i kartan och visas som okänd — aldrig gissad (ANA-4-principen).
     * Läses ur samma [metadata]-flöde som exponeringskartan, alltså utan extra nätverksanrop.
     */
    val riskLevels: ImmutableMap<String, Int> = persistentMapOf(),
    /**
     * Genomlysningen, kortet "Vad fonderna äger" (POR-13, POR-14, issue #307) – ur innehavsdatans cache,
     * viktad på samma värden som exponeringskartan. [PortfolioLookThroughCalc.Status.NoHoldings] = inget kort.
     */
    val lookThrough: PortfolioLookThroughCalc.Status = PortfolioLookThroughCalc.Status.NoHoldings,
    /** Den äldsta uppgiften i [lookThrough] är äldre än [PortfolioLookThroughCalc.STALE_AFTER_DAYS] dagar i dag. */
    val lookThroughStale: Boolean = false,
    /** Kurserna hämtas just nu i bakgrunden ([BackgroundWork.PRICE_REFRESH]) — dra-för-att-uppdaterans indikator (UI-11). */
    val pricesWorking: Boolean = false,
    /** Fondmetadatan slås upp just nu (nätverk per okänd ISIN) — exponeringskortet säger "Hämtar …". */
    val metadataWorking: Boolean = false,
    /**
     * Fonder vars engångsuppdatering av kursen pågår just nu (se [PortfoljViewModel]s `init`).
     * Per fond, inte ett gemensamt "något hämtas": en nyss tillagd fond uppdateras medan resten
     * av listan står färdig, och då ska bara **den** raden säga "Hämtar …".
     */
    val refreshingFundIds: ImmutableSet<String> = persistentSetOf()
) {
    val loading: Boolean get() = list is ListUiState.Loading
    val holdings: ImmutableList<Holding> get() = list.itemsOrEmpty()

    /** Läsfelet som visas i stället för portföljen (NFR-6). */
    val error: UiError? get() = list.errorOrNull()

    val isEmpty: Boolean get() = list is ListUiState.Empty

    /** En innehavsrad utan kurs säger "Hämtar …" när just dess kurs hämtas, eller när alla kurser uppdateras. */
    fun holdingWorking(fundId: String): Boolean = pricesWorking || fundId in refreshingFundIds
}

private val EMPTY_DIMENSION = PortfolioExposureCalc.Dimension(buckets = emptyList(), unknownValueKr = 0.0, unknownFraction = 0.0, unknownCount = 0)
private val EMPTY_EXPOSURE = PortfolioExposureCalc.Result(
    byType = EMPTY_DIMENSION,
    byRegion = EMPTY_DIMENSION,
    indexStatus = PortfolioExposureCalc.IndexStatusSplit(indexValueKr = 0.0, indexFraction = 0.0, activeValueKr = 0.0, activeFraction = 0.0),
    includedValueKr = 0.0,
    excludedCount = 0
)

/** Användarens handlingar på Innehav, till [PortfoljViewModel.onEvent]. */
sealed interface PortfoljEvent {
    /** Dra ned för att uppdatera (UI-11). */
    data object Refresh : PortfoljEvent

    /** "Försök igen" efter ett läsfel (NFR-6). */
    data object Retry : PortfoljEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PortfoljViewModel internal constructor(
    private val transactionRepository: TransactionRepository,
    private val fundPriceRepository: FundPriceRepository,
    private val fundMetadataRepository: FundMetadataRepository,
    private val fundExposureRepository: FundExposureRepository,
    private val fundPriceRefreshScheduler: FundPriceRefreshScheduler,
    /** Innehavens beräkningar, utanför huvudtråden – se [buildState]. Testdispatchern i testerna. */
    private val computation: CoroutineDispatcher,
    /** "Idag" — fast i testerna, så att genomlysningens "äldre än 100 dagar" (POR-13) inte beror på när de körs. */
    private val today: () -> LocalDate
) : ViewModel() {

    @Inject
    constructor(
        transactionRepository: TransactionRepository,
        fundPriceRepository: FundPriceRepository,
        fundMetadataRepository: FundMetadataRepository,
        fundExposureRepository: FundExposureRepository,
        fundPriceRefreshScheduler: FundPriceRefreshScheduler,
        @DefaultDispatcher computation: CoroutineDispatcher
    ) : this(
        transactionRepository,
        fundPriceRepository,
        fundMetadataRepository,
        fundExposureRepository,
        fundPriceRefreshScheduler,
        computation,
        LocalDate::now
    )

    /** Läsfelets "Försök igen" (NFR-6) – se [retry]. */
    private val retrySignal = RetrySignal()

    private val baseHoldings: Flow<Pair<List<Holding>, List<Transaction>>> =
        combine(transactionRepository.observeFunds(), transactionRepository.observeTransactions()) { funds, transactions ->
            PortfolioCalc.computeHoldings(funds, transactions) to transactions
        }

    /**
     * Fondmetadata i ett **eget** flöde, inte hämtad inne i tillståndets `map`.
     * [FundMetadataRepository.metadataFor] gör ett sekventiellt nätverksuppslag per ISIN som
     * saknas eller är inaktuell i cachen — låg det i `map` blockerades hela `uiState` på
     * nätverket, så vyn stod kvar i `loading` och ritade totalen som "0,00 kr · Kurs saknas"
     * så länge uppkopplingen hängde, trots att innehav och värden fanns lokalt. Nu ritas
     * portföljen direkt och exponeringskartan (POR-9) fylls i när metadatan landar.
     */
    private val metadata = MutableStateFlow<Map<String, FundMetadata>>(emptyMap())
    private var metadataJob: Job? = null
    private var metadataIsins: List<String>? = null

    /**
     * Sant medan uppslaget ovan pågår — exponeringskortets väntesnurra (NAV-6). Utan den ser en
     * ännu ofylld exponeringskarta likadan ut som en portfölj källan inte kan klassificera, och
     * de två betyder helt olika saker (ANA-4-principen).
     */
    private val metadataLoading = MutableStateFlow(false)

    /** Se [se.kodhast.fonder.ui.hem.HemViewModel]s motsvarighet: bara den senaste begäran får släcka snurran. */
    private var metadataRequestId = 0

    /** Fonder vars engångsuppdatering pågår — driver radernas snurra, se [PortfoljUiState.refreshingFundIds]. */
    private val refreshingFundIds = MutableStateFlow<Set<String>>(emptySet())

    private fun refreshMetadata(isins: List<String>) {
        if (isins == metadataIsins) return
        metadataIsins = isins
        val requestId = ++metadataRequestId
        metadataJob?.cancel()
        // Utan ISIN finns inget svar på väg — då ska kortet inte snurra. En snurra som tänds och
        // släcks utan att något hämtas lär användaren att inte se den, och tillståndet emitterar
        // två gånger i onödan.
        if (isins.isEmpty()) {
            metadataLoading.value = false
            metadata.value = emptyMap()
            return
        }
        metadataLoading.value = true
        metadataJob = viewModelScope.launch {
            try {
                metadata.value = fundMetadataRepository.metadataFor(isins)
            } finally {
                if (requestId == metadataRequestId) metadataLoading.value = false
            }
        }
    }

    /** Körstatusen samlad, så `uiState`-combinen växer med ett led i stället för tre. */
    private data class WorkState(
        val running: Set<BackgroundWork>,
        val metadataPending: Boolean,
        val refreshingFundIds: Set<String>
    )

    private val workState: Flow<WorkState> =
        combine(
            fundPriceRefreshScheduler.observeRunningWork(),
            metadataLoading,
            refreshingFundIds
        ) { running, metadataPending, refreshing ->
            WorkState(running, metadataPending, refreshing)
        }

    val uiState: StateFlow<PortfoljUiState> =
        baseHoldings.flatMapLatest { (holdings, transactions) ->
            val fundIds = holdings.map { it.fund.fundId }
            // Innehavsdatan (#307) är en cacheläsning: den hämtas av bakgrundsworkern, aldrig härifrån.
            combine(fundPriceRepository.observeLatestPrices(fundIds), metadata, fundExposureRepository.observeExposures()) { prices, metadataByIsin, exposures ->
                val enriched = PortfolioCalc.withCurrentValue(holdings, prices)
                // Sidoeffekten stannar på huvudtråden: den läser och skriver ViewModel:ens egna fält.
                refreshMetadata(enriched.mapNotNull { it.fund.isin })
                withContext(computation) { buildState(enriched, transactions, metadataByIsin, exposures) }
            }
        }.catchAsListError(AppErrors) { PortfoljUiState(list = it) }.restartOn(retrySignal).combine(workState) { state, work ->
            // Eget flöde, inte en gren i combinen ovan: körstatusen kommer från WorkManager och
            // från ViewModel:ens egna jobb — den ska inte kunna räkna om portföljen bara för att
            // ett jobb startade (samma gräns som HemViewModel drar).
            state.copy(
                pricesWorking = BackgroundWork.PRICE_REFRESH in work.running,
                metadataWorking = work.metadataPending,
                refreshingFundIds = work.refreshingFundIds.toImmutableSet()
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = PortfoljUiState()
        )

    /**
     * Innehavens tillstånd ur kurser och metadata: cacheläsningar och analysen av varje fond på
     * flera års kurser, som på en telefon tar märkbar tid (mätt i issue #314). Körs därför på
     * [computation], aldrig på huvudtråden – samma gräns som [se.kodhast.fonder.ui.hem.HemViewModel].
     */
    private suspend fun buildState(
        enriched: List<Holding>,
        transactions: List<Transaction>,
        metadataByIsin: Map<String, FundMetadata>,
        exposuresByIsin: Map<String, List<FundExposure>>
    ): PortfoljUiState {
        val navEpochDay = PortfolioCalc.oldestKnownNavEpochDay(enriched)
        val today = today()
        val lookThrough = PortfolioLookThroughCalc.status(enriched, exposuresByIsin)
        val transactionsByFundId = transactions.groupBy { it.fundId }
        val performance = enriched.associate { holding ->
            val history = fundPriceRepository.priceHistory(
                fundId = holding.fund.fundId,
                fromEpochDay = today.minusDays(PortfolioPerformanceCalc.HISTORY_LOOKBACK_DAYS).toEpochDay(),
                toEpochDay = today.toEpochDay()
            )
            holding.fund.fundId to PortfolioPerformanceCalc.holdingPerformance(holding, transactionsByFundId[holding.fund.fundId].orEmpty(), today, history)
        }
        return PortfoljUiState(
            list = enriched.toListUiState(),
            totalInvested = PortfolioCalc.totalInvested(enriched),
            totalValue = PortfolioCalc.totalValue(enriched),
            totalGainLoss = PortfolioCalc.totalGainLoss(enriched),
            totalGainLossFraction = PortfolioCalc.totalGainLossFraction(enriched),
            total = PortfolioTotalCalc.compute(transactions, enriched, navEpochDay),
            performance = performance.toImmutableMap(),
            navEpochDay = navEpochDay,
            analysis = buildAnalysis(enriched, transactions, today).toImmutableMap(),
            exposure = PortfolioExposureCalc.compute(enriched, metadataByIsin),
            riskLevels = enriched.mapNotNull { holding ->
                val risk = holding.fund.isin?.let { metadataByIsin[it]?.risk } ?: return@mapNotNull null
                holding.fund.fundId to risk
            }.toMap().toImmutableMap(),
            lookThrough = lookThrough,
            lookThroughStale = (lookThrough as? PortfolioLookThroughCalc.Status.Available)?.result?.isStale(today) == true
        )
    }

    /**
     * Analyserar varje innehav (ANA-3/ANA-8, POR-8, issue #26) — samma princip som
     * [se.kodhast.fonder.ui.hem.HemViewModel.buildAnalysisSummary], men returnerar hela
     * analysen per innehav i stället för en summering, eftersom Portfölj visar signalen på
     * varje enskild rad. Övrig kurshistorik hämtas ur den lokala cachen (Room), ingen ny
     * nätverksuppdatering.
     */
    private suspend fun buildAnalysis(
        enriched: List<Holding>,
        transactions: List<Transaction>,
        today: LocalDate
    ): Map<String, FundAnalysisCalc.Analysis> {
        if (enriched.isEmpty()) return emptyMap()

        // Analyshistoriken (samma fönster som Hem och Fonddetalj, issue #214); positionens
        // startdatum för "sedan köp"/CAGR tas ur Holding och periodraderna klipps mot köpet,
        // båda inne i analyzeAll (issue #194).
        val firstTransactionByFund = PortfolioCalc.firstTransactionEpochDayByFund(transactions)
        val historyByFundId = enriched.associate { holding ->
            val fundId = holding.fund.fundId
            fundId to fundPriceRepository.analysisHistory(fundId, firstTransactionByFund[fundId]?.let(LocalDate::ofEpochDay), today)
        }

        return FundAnalysisCalc.analyzeAll(today, enriched, transactions.groupBy { it.fundId }, historyByFundId)
    }

    fun onEvent(event: PortfoljEvent) {
        when (event) {
            PortfoljEvent.Refresh -> refresh()
            PortfoljEvent.Retry -> retry()
        }
    }

    /** "Försök igen" efter ett läsfel (NFR-6): läser om innehaven och kurserna från början. */
    private fun retry() {
        retrySignal.retry()
    }

    /**
     * Dra ned för att uppdatera (UI-11) — samma forcerade kursuppdatering som Hem begär, och
     * samma unika arbetsnamn, så en dragning på den ena skärmen och en på den andra aldrig blir
     * två körningar.
     */
    private fun refresh() {
        fundPriceRefreshScheduler.triggerManualRefresh()
    }

    // Engångsuppdatering per fond utan cachad kurs, eller vars cachade kurs är inaktuell
    // (TP-17 — så dag/vecka/månad räknas på så färsk NAV som källan har, utan att vänta på
    // nästa dagliga WorkManager-körning). Håll enkel: ett refresh-anrop per fund och
    // ViewModel-livstid, inte en ny bakgrundsjobb-mekanism (se issue #6).
    private val refreshedFundIds = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            transactionRepository.observeFunds().collect { funds ->
                funds.forEach { fund ->
                    if (refreshedFundIds.add(fund.fundId) && fundPriceRepository.isPriceStale(fund.fundId)) {
                        // Raden märks som pågående medan hämtningen kör (NAV-6) — `finally`, så
                        // en fond vars källa svarar med fel inte blir stående med en snurra som
                        // aldrig slutar.
                        refreshingFundIds.update { it + fund.fundId }
                        try {
                            // Samma horisont som analysen läser (issue #214) — repositoryt
                            // backfillar bara om cachen inte redan når dit (TP-18).
                            val firstTransaction = transactionRepository.observeTransactionsForFund(fund.fundId).first()
                                .minOfOrNull { it.epochDay }
                                ?.let(LocalDate::ofEpochDay)
                            fundPriceRepository.refreshFund(fund, FundAnalysisCalc.analysisHistoryStart(firstTransaction, today()))
                        } finally {
                            refreshingFundIds.update { it - fund.fundId }
                        }
                    }
                }
            }
        }
    }
}
