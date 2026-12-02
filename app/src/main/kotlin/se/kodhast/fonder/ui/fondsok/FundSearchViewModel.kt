package se.kodhast.fonder.ui.fondsok

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.kodhast.fonder.R
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.repository.EtfSearchRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.EtfSearchHit
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCompany
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.usecase.EtfSearchRule
import se.kodhast.fonder.domain.usecase.FundNameKey
import se.kodhast.ui.common.ListUiState
import se.kodhast.ui.common.UiError
import se.kodhast.ui.common.errorOrNull
import se.kodhast.ui.common.itemsOrEmpty
import se.kodhast.ui.common.toListUiState

@Immutable
data class FundSearchUiState(
    /**
     * Katalogens träffar efter bolag och sökord — laddning, tomt ("inga träffar"), fel eller fonder
     * (NFR-6). Felet är skilt från "sökningen gav inga träffar" — annars ser ett nätverksfel ut som
     * ett tomt sökresultat (issue #78).
     */
    val list: ListUiState<Fund> = ListUiState.Loading,
    val query: String = "",
    val companies: ImmutableList<FundCompany> = persistentListOf(),
    val selectedCompany: FundCompany? = null,
    /**
     * Fonder som redan bevakas — både de som lagts till i den här sessionen och de som redan
     * fanns i portföljen. Tidigare bara det förstnämnda, så en fond man redan ägde visades utan
     * bock och med "Lägg till" kvar (issue #78).
     */
    val addedFundIds: ImmutableSet<String> = persistentSetOf(),
    /**
     * Sant medan en **användarstyrd** omhämtning av katalogen pågår (UI-11). Skild från
     * [ListUiState.Loading]: den första laddningen har inget innehåll att visa och får sin egen
     * förloppsindikator, medan en dragning sker ovanpå en lista som redan står där.
     */
    val refreshing: Boolean = false,
    /**
     * Risknivå (1–7, TP-21) per fond i [results] (UI-10, issue #85). Nyckel: `Fund.fundId`.
     * Katalogens träffar saknar ISIN (`HandelsbankenHtmlParser.parseFundCatalog`), så nivån slås
     * upp på normaliserat fondnamn mot **cachad** metadata
     * ([FundMetadataRepository.cachedRiskByFundName]) — en fond som inte hunnit hamna i cachen
     * saknas i kartan och visas som okänd risk, aldrig gissad.
     */
    val riskLevels: ImmutableMap<String, Int> = persistentMapOf(),
    /**
     * Börshandlade fonder hos Avanza för sökordet (POR-11, issue #304) – söks bara när katalogen saknar
     * träff ([EtfSearchRule]). Tom = inget ETF-kort, och Fondsök ser ut som utan ETF:er.
     */
    val etfHits: ImmutableList<EtfSearchHit> = persistentListOf(),
    /** Risknivå (1–7) per ETF-notering i [etfHits], nyckel `orderbookId`; saknas = "Risk okänd" (UI-10). */
    val etfRiskLevels: ImmutableMap<String, Int> = persistentMapOf()
) {
    val loading: Boolean get() = list is ListUiState.Loading
    val results: ImmutableList<Fund> get() = list.itemsOrEmpty()

    /** Katalogen gick inte att hämta (NFR-6). */
    val error: UiError? get() = list.errorOrNull()
}

/** Användarens handlingar på Fondsök, till [FundSearchViewModel.onEvent]. */
sealed interface FundSearchEvent {
    /** Dra ned för att uppdatera (UI-11). */
    data object Refresh : FundSearchEvent

    /** "Försök igen" efter ett fel (NFR-6). */
    data object Retry : FundSearchEvent

    /** Söktexten ändras. */
    data class QueryChange(val query: String) : FundSearchEvent

    /** Ett fondbolag väljs; null = "Alla fondbolag". */
    data class CompanySelected(val company: FundCompany?) : FundSearchEvent

    /** Lägger till fonden i bevakningen. */
    data class AddFund(val fund: Fund) : FundSearchEvent

    /** Lägger till en börshandlad fond ur ETF-träffarna (POR-11) – bara en notering i kronor. */
    data class AddEtf(val hit: EtfSearchHit) : FundSearchEvent
}

/**
 * Sök bland fonder — filtrerat per fondbolag (dropdown, se issue #3-uppföljning) — och lägg
 * till dem i bevakningen.
 *
 * Både bolagslistan och fondlistan kommer från källan (KRAVLISTA TP-18, issue #37): utan
 * `company` levererar den **hela plattformens** katalog (1523 fonder i dagens data, mot 469
 * när anropet låstes till Handelsbanken), med `company` exakt det bolagets fonder. Tidigare
 * hämtades bara Handelsbankens lista en gång och filtrerades lokalt med en namn-/prefixgissning
 * (`FundCompanyMatcher.matches`, borttagen) — den gissningen behövs inte längre.
 */
@OptIn(FlowPreview::class)
@HiltViewModel(assistedFactory = FundSearchViewModel.Factory::class)
class FundSearchViewModel @AssistedInject constructor(
    /**
     * Skärmen är en väljare (HEM-10, ANA-13 – `onPickFund` i [FundSearchScreen]): väljaren tar bara fonder
     * ur katalogen, så ingen ETF-sökning görs hos Avanza.
     */
    @Assisted private val picking: Boolean,
    private val fundPriceRepository: FundPriceRepository,
    private val transactionRepository: TransactionRepository,
    private val fundMetadataRepository: FundMetadataRepository,
    private val etfSearchRepository: EtfSearchRepository
) : ViewModel() {

    private val allFunds = MutableStateFlow<List<Fund>>(emptyList())
    private val visibleFunds = MutableStateFlow<List<Fund>>(emptyList())
    private val companies = MutableStateFlow<List<FundCompany>>(emptyList())
    private val selectedCompany = MutableStateFlow<FundCompany?>(null)
    private val query = MutableStateFlow("")

    /**
     * Katalogens hämtningstillstånd i **ett** värde, inte tre flöden: de tre flaggorna beskriver
     * samma hämtning, och delade de på var sitt `MutableStateFlow` gick det att observera ett
     * mellanläge som aldrig funnits — "klar, utan fel, utan träffar" mellan att felflaggan och
     * `loading` skrevs, eftersom `combine` cachar varje gren för sig och emitterar så fort
     * någon av dem ändras. Ett sådant mellanläge är exakt vad UI:t inte får rita.
     */
    private data class CatalogState(
        val loading: Boolean = true,
        /** Katalogen gick inte att hämta — ett fel per misslyckad hämtning. */
        val error: UiError? = null,
        /** Bara den användarstyrda omhämtningen (UI-11), inte första laddningen. */
        val refreshing: Boolean = false
    )

    private val catalogState = MutableStateFlow(CatalogState())

    /** Pågående katalogshämtning — se [refresh]. */
    private var catalogJob: Job? = null

    /** Fonder tillagda i den här sessionen — slås ihop med de redan bevakade, se [uiState]. */
    private val addedThisSession = MutableStateFlow<Set<String>>(emptySet())

    /** Redan bevakade fonder, reaktivt ur Room — så en fond man äger aldrig erbjuds som ny. */
    private val trackedFundIds: Flow<Set<String>> =
        transactionRepository.observeFunds().map { funds -> funds.mapTo(mutableSetOf()) { it.fundId } }

    /** Ett bolagsbyte i taget — ett snabbt byte ska inte kunna skriva över resultatet av ett senare. */
    private var companyLoadJob: Job? = null

    /**
     * Risknivå per normaliserat fondnamn ur metadatacachen (UI-10) — läses **en gång** per
     * ViewModel-livstid, inte per sökning: kartan är en ren cache-läsning som inte ändras av att
     * användaren skriver i sökfältet, och att läsa om den vid varje tangenttryck vore en
     * databasfråga per tecken.
     */
    private val riskByNameKey = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** ETF-träffarna för ett sökord ([term]) och deras risknivåer, som de kommer – se [searchEtfs]. */
    private data class EtfState(
        val term: String? = null,
        val hits: List<EtfSearchHit> = emptyList(),
        val riskLevels: Map<String, Int> = emptyMap()
    )

    private val etf = MutableStateFlow(EtfState())

    /**
     * Det sökord som gäller just nu ([etfSearchTerm]), satt innan fördröjningen – se [searchEtfs]. Bara
     * huvudtråden läser och skriver det.
     */
    private var currentEtfTerm: String? = null

    /**
     * Sökordet som ska skickas till Avanza, eller null ([EtfSearchRule]): bara när katalogen är hämtad
     * utan fel och inte har någon träff på sökordet. Under laddning eller fel söks inget – då vet vi inte
     * om katalogen har fonden.
     *
     * Träffarna bedöms mot **hela** katalogen ([allFunds]), inte mot det valda fondbolagets lista: ett
     * sökord som ger en fond hos ett annat bolag ger ingen ETF-sökning. Handelsbanken är förvalt, så att
     * stänga av sökningen när ett bolag är valt hade stängt av den i grundläget.
     */
    private val etfSearchTerm: Flow<String?> =
        combine(allFunds, query, catalogState) { funds, query, catalog ->
            val catalogHasHits = catalog.loading || catalog.error != null || filterCatalog(funds, query).isNotEmpty()
            EtfSearchRule.searchTerm(query, catalogHasHits)
        }.distinctUntilChanged()

    val uiState: StateFlow<FundSearchUiState> =
        combine(visibleFunds, companies, selectedCompany, query, catalogState) { funds, companies, selected, query, catalog ->
            val filtered = filterCatalog(funds, query)
            FundSearchUiState(
                list = when {
                    catalog.loading -> ListUiState.Loading
                    catalog.error != null -> ListUiState.Error(catalog.error)
                    else -> filtered.toListUiState()
                },
                refreshing = catalog.refreshing,
                query = query,
                companies = companies.toImmutableList(),
                selectedCompany = selected
            )
        }.combine(riskByNameKey) { state, riskByName ->
            state.copy(
                riskLevels = state.results.mapNotNull { fund ->
                    val risk = riskByName[FundNameKey.of(fund.name)] ?: return@mapNotNull null
                    fund.fundId to risk
                }.toMap().toImmutableMap()
            )
        }.combine(combine(addedThisSession, trackedFundIds) { added, tracked -> added + tracked }) { state, added ->
            state.copy(addedFundIds = added.toImmutableSet())
        }.combine(etf) { state, etf ->
            state.copy(etfHits = etf.hits.toImmutableList(), etfRiskLevels = etf.riskLevels.toImmutableMap())
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = FundSearchUiState()
        )

    fun onEvent(event: FundSearchEvent) {
        when (event) {
            FundSearchEvent.Refresh -> refresh()
            FundSearchEvent.Retry -> retry()
            is FundSearchEvent.QueryChange -> onQueryChange(event.query)
            is FundSearchEvent.CompanySelected -> onCompanySelected(event.company)
            is FundSearchEvent.AddFund -> addFund(event.fund)
            is FundSearchEvent.AddEtf -> addEtf(event.hit)
        }
    }

    private fun filterCatalog(funds: List<Fund>, query: String): List<Fund> = if (query.isBlank()) {
        funds
    } else {
        funds.filter { it.name.contains(query, ignoreCase = true) }
    }

    /**
     * Hämtar fondkatalogen. Körs en gång när skärmen öppnas och sedan **på begäran** när
     * användaren drar ned (UI-11) — samma kodväg, så en dragning ger exakt det skärmöppningen
     * ger. Ett nätverksfel är den vanligaste anledningen att vilja dra: [FundSearchUiState.error] visas som
     * ett eget tillstånd (issue #78) och dragningen är vägen ur det.
     *
     * En pågående hämtning återanvänds i stället för att avbrytas — katalogen är ~125 kB, och
     * två parallella hämtningar vore två svar på samma fråga.
     */
    private fun refresh() = loadCatalog(pulled = true)

    /**
     * "Försök igen" efter ett fel (NFR-6): samma hämtning som [refresh], men listan visar laddning i
     * stället för felet medan katalogen hämtas – knappen står i felvyn, inte ovanpå en lista.
     */
    private fun retry() {
        if (catalogJob?.isActive == true) return
        catalogState.update { it.copy(loading = true, error = null) }
        loadCatalog(pulled = false)
    }

    /** Hämtningen bakom [refresh] och [retry]; [pulled] = användaren drog ned (UI-11), som får dragindikatorn. */
    private fun loadCatalog(pulled: Boolean) {
        if (catalogJob?.isActive == true) return
        catalogJob = viewModelScope.launch {
            if (pulled) catalogState.update { it.copy(refreshing = true) }
            try {
                // Null = hämtningen misslyckades; vyn visar tomt sökresultat i stället för att
                // krascha (samma degraderingsprincip som onCompanySelected nedan).
                val catalog = fundPriceRepository.fetchFundCatalog()
                allFunds.value = catalog?.funds.orEmpty()
                visibleFunds.value = catalog?.funds.orEmpty()
                companies.value = catalog?.companies.orEmpty()
                // Ett enda skriv: "klar" och "gick det bra" hör ihop och får aldrig observeras
                // var för sig, se CatalogState.
                catalogState.update { it.copy(loading = false, error = if (catalog == null) catalogError() else null) }
                catalog?.companies?.firstOrNull { it.id == FundCompany.HANDELSBANKEN_ID }
                    ?.let(::onCompanySelected)
            } finally {
                catalogState.update { it.copy(refreshing = false) }
            }
        }
    }

    /**
     * Fondlistan kom inte (källan returnerar `null` vid nätverks- och tolkningsfel): ett
     * [DataError.Network] via [AppErrors], med fondsökens egen text om att bevakade fonder inte påverkas.
     */
    private fun catalogError(): UiError = AppErrors.map(DataError.Network).withMessage(R.string.fondsok_load_failed_body)

    init {
        viewModelScope.launch { riskByNameKey.value = fundMetadataRepository.cachedRiskByFundName() }
        // Första hämtningen visar listans laddning, inte dragindikatorn – den hör till en dragning (UI-11).
        loadCatalog(pulled = false)
        searchEtfs()
    }

    /**
     * ETF-sökningen (POR-11): väntar [EtfSearchRule.DEBOUNCE_MILLIS] efter sista ändringen – aldrig ett
     * anrop per tangenttryck – och ett nytt sökord avbryter det förra (`collectLatest`). Försvinner
     * sökordet (katalogen fick träff, för kort) töms ETF-kortet direkt. Träffarna visas så fort de kom;
     * risknivåerna hämtas efteråt, en i taget, så de aldrig håller tillbaka listan.
     */
    private fun searchEtfs() {
        if (picking) return
        viewModelScope.launch {
            etfSearchTerm
                .onEach { term ->
                    currentEtfTerm = term
                    // Träffar för ett annat sökord än det som gäller nu visas aldrig, inte heller medan
                    // det nya sökordet väntar på sin sökning.
                    if (term != etf.value.term) etf.value = EtfState()
                }
                .debounce { term -> if (term == null) 0L else EtfSearchRule.DEBOUNCE_MILLIS }
                .collectLatest { term ->
                    if (term == null) return@collectLatest
                    val hits = etfSearchRepository.search(term)
                    // Sökordet kan ha bytts medan sökningen pågick: det nya når collectLatest först efter
                    // fördröjningen, så utan kontrollen skrevs träffar för ett sökord som inte längre gäller.
                    if (currentEtfTerm != term) return@collectLatest
                    etf.value = EtfState(term = term, hits = hits)
                    hits.filter { it.tradable }.forEach { hit ->
                        val level = etfSearchRepository.riskLevel(hit) ?: return@forEach
                        etf.update { current ->
                            if (current.term == term) current.copy(riskLevels = current.riskLevels + (hit.orderbookId to level)) else current
                        }
                    }
                }
        }
    }

    private fun onQueryChange(newQuery: String) {
        query.value = newQuery
    }

    /** [company] = null betyder "Alla fondbolag" — då visas hela katalogen igen, utan nytt anrop. */
    private fun onCompanySelected(company: FundCompany?) {
        companyLoadJob?.cancel()
        selectedCompany.value = company
        if (company == null) {
            visibleFunds.value = allFunds.value
            catalogState.update { it.copy(loading = false) }
            return
        }
        // Sätts synkront, före coroutinen: annars finns ett observerbart mellanläge med det
        // *nya* bolaget men det *gamla* bolagets fondlista — i UI:t en blink av fel lista.
        catalogState.update { it.copy(loading = true) }
        companyLoadJob = viewModelScope.launch {
            // Null = hämtningen misslyckades; behåll den lista som redan visas i stället för
            // att tömma vyn (samma degraderingsprincip som kurscachen, POR-3).
            fundPriceRepository.fetchFundsForCompany(company.id)?.let { visibleFunds.value = it }
            catalogState.update { it.copy(loading = false) }
        }
    }

    private fun addFund(fund: Fund) {
        viewModelScope.launch {
            // Källan bär fondens ISIN på dess egen sida (TP-18) — hämta det direkt i stället
            // för att låta fonden vara utan tills ett namnbaserat förslag bekräftats i
            // Fonddetalj (TP-14/NAV-2). Bästa-försök: misslyckas uppslaget läggs fonden till ändå.
            val isin = fund.isin ?: fundPriceRepository.lookupIsin(fund.fundId)
            transactionRepository.upsertFund(fund.copy(isin = isin))
            addedThisSession.value = addedThisSession.value + fund.fundId
        }
    }

    /**
     * Sparar ETF:en som en fond med `fundId = isin` (samma som ISIN-fonderna, TP-14) och
     * [InstrumentType.ETF]. En notering i annan valuta kan inte följas och läggs aldrig till.
     */
    private fun addEtf(hit: EtfSearchHit) {
        val isin = hit.isin
        if (isin == null || !hit.tradable) return
        viewModelScope.launch {
            transactionRepository.upsertFund(
                Fund(fundId = isin, name = hit.name, currency = hit.currency, isin = isin, instrumentType = InstrumentType.ETF)
            )
            addedThisSession.value = addedThisSession.value + isin
        }
    }

    /** Skapar ViewModeln för normalläget eller väljarläget (assisted injection, `hiltViewModel` med `creationCallback`). */
    @AssistedFactory
    interface Factory {
        fun create(picking: Boolean): FundSearchViewModel
    }
}
