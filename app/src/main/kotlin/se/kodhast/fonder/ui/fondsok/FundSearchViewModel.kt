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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.kodhast.fonder.R
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.InstrumentSearchRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.AvanzaSearchHit
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCompany
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.usecase.AvanzaSearchRule
import se.kodhast.fonder.domain.usecase.FundNameKey
import se.kodhast.ui.common.ListUiState
import se.kodhast.ui.common.UiError
import se.kodhast.ui.common.errorOrNull
import se.kodhast.ui.common.itemsOrEmpty
import se.kodhast.ui.common.toListUiState

/** Sökningen hos Avanza för ett sökord (NAV-3, POR-11): pågår, gav träffar (kanske inga) eller felade. */
@Immutable
data class AvanzaSearchState(
    /** Sökordet som skickas till Avanza ([AvanzaSearchRule]); null = ingen sökning (för kort sökord, katalogträff). */
    val term: String? = null,
    /** Väntar på fördröjningen eller på svaret. */
    val searching: Boolean = false,
    /** Träffarna för [term], i källans ordning; ISIN och risknivå fylls i allteftersom de slås upp. */
    val hits: ImmutableList<AvanzaSearchHit> = persistentListOf(),
    /** Sökningen gick inte att göra – visas bara med valet Avanza; som reserv bakom katalogen är den tyst. */
    val error: UiError? = null
)

@Immutable
data class FundSearchUiState(
    /**
     * Katalogens träffar efter bolag och sökord — laddning, tomt ("inga träffar"), fel eller fonder
     * (NFR-6). Felet är skilt från "sökningen gav inga träffar" — annars ser ett nätverksfel ut som
     * ett tomt sökresultat (issue #78). Används bara med ett katalogval ([choice] inte Avanza).
     */
    val list: ListUiState<Fund> = ListUiState.Loading,
    val query: String = "",
    val companies: ImmutableList<FundCompany> = persistentListOf(),
    /**
     * Valet "Sök hos" (NAV-3, issue #327): Avanza, alla fondbolag eller ett fondbolag i katalogen. Null tills
     * det sparade valet lästs – då visas laddning.
     */
    val choice: FundSearchChoice? = null,
    /**
     * Fonder som redan bevakas — både de som lagts till i den här sessionen och de som redan
     * fanns i portföljen. Tidigare bara det förstnämnda, så en fond man redan ägde visades utan
     * bock och med "Lägg till" kvar (issue #78). Innehåller både `fundId` och ISIN, så en träff hos
     * Avanza (nyckel ISIN) känns igen även när fonden lagts till ur katalogen (issue #327).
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
     * Sökningen hos Avanza (issue #304, #327): med valet Avanza själva listan, med ett katalogval en reserv
     * när katalogen saknar träff ([AvanzaSearchRule]).
     */
    val avanza: AvanzaSearchState = AvanzaSearchState()
) {
    val loading: Boolean get() = list is ListUiState.Loading
    val results: ImmutableList<Fund> get() = list.itemsOrEmpty()

    /** Katalogen gick inte att hämta (NFR-6). */
    val error: UiError? get() = list.errorOrNull()

    /** Träffarna hos Avanza för sökordet som gäller. */
    val avanzaHits: ImmutableList<AvanzaSearchHit> get() = avanza.hits

    /** Det valda fondbolaget i katalogen, null för Avanza, alla fondbolag och ett bolag katalogen inte (än) har. */
    val selectedCompany: FundCompany? get() = (choice as? FundSearchChoice.Company)?.let { chosen -> companies.firstOrNull { it.id == chosen.id } }
}

/** Användarens handlingar på Fondsök, till [FundSearchViewModel.onEvent]. */
sealed interface FundSearchEvent {
    /** Dra ned för att uppdatera (UI-11). */
    data object Refresh : FundSearchEvent

    /** "Försök igen" efter ett fel (NFR-6). */
    data object Retry : FundSearchEvent

    /** Söktexten ändras. */
    data class QueryChange(val query: String) : FundSearchEvent

    /** Valet "Sök hos" ändras – sparas som senaste val (NAV-3). */
    data class ChoiceSelected(val choice: FundSearchChoice) : FundSearchEvent

    /** Lägger till fonden i bevakningen. */
    data class AddFund(val fund: Fund) : FundSearchEvent

    /** Lägger till en fond eller ETF ur träffarna hos Avanza (NAV-3, POR-11) – bara en träff som kan följas. */
    data class AddAvanzaHit(val hit: AvanzaSearchHit) : FundSearchEvent

    /** Väljarläget: träffen hos Avanza lämnas till [onPicked] som samma fond som "Lägg till" hade sparat. */
    data class PickAvanzaHit(val hit: AvanzaSearchHit, val onPicked: (Fund) -> Unit) : FundSearchEvent
}

/**
 * Sök bland fonder — hos Avanza (förvalt) eller i fondlista-katalogen, per fondbolag — och lägg till dem i
 * bevakningen (NAV-3).
 *
 * Både bolagslistan och fondlistan kommer från källan (KRAVLISTA TP-18, issue #37): utan
 * `company` levererar den **hela plattformens** katalog (1523 fonder i dagens data, mot 469
 * när anropet låstes till Handelsbanken), med `company` exakt det bolagets fonder. Tidigare
 * hämtades bara Handelsbankens lista en gång och filtrerades lokalt med en namn-/prefixgissning
 * (`FundCompanyMatcher.matches`, borttagen) — den gissningen behövs inte längre.
 *
 * Valet Avanza (issue #327) söker hos Avanza och hittar både vanliga fonder och ETF:er. Katalogen hämtas
 * ändå när skärmen öppnas – bolagen behövs i valet – men dess laddning och fel påverkar aldrig sökningen
 * hos Avanza.
 *
 * Väljarlägena (HEM-10, ANA-13 – `onPickFund` i [FundSearchScreen]) har samma förval och samma sökning; raden
 * skiljer sig (Välj i stället för Lägg till), och ett byte av "Sök hos" där sparas inte ([picking]).
 */
@OptIn(FlowPreview::class)
@HiltViewModel(assistedFactory = FundSearchViewModel.Factory::class)
class FundSearchViewModel @AssistedInject constructor(
    /**
     * Skärmen är en väljare (jämförelsefond HEM-10, kandidat i Pågående byte ANA-13): "Sök hos" läses från det
     * sparade valet men ett byte sparas inte – bara vanliga Fondsök sparar valet (NAV-3).
     */
    @Assisted private val picking: Boolean,
    private val fundPriceRepository: FundPriceRepository,
    private val transactionRepository: TransactionRepository,
    private val fundMetadataRepository: FundMetadataRepository,
    private val instrumentSearchRepository: InstrumentSearchRepository,
    private val preferencesRepository: PreferencesRepository
) : ViewModel() {

    private val allFunds = MutableStateFlow<List<Fund>>(emptyList())
    private val visibleFunds = MutableStateFlow<List<Fund>>(emptyList())
    private val companies = MutableStateFlow<List<FundCompany>>(emptyList())

    /** Valet "Sök hos"; null tills det sparade valet lästs. */
    private val choice = MutableStateFlow<FundSearchChoice?>(null)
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

    /** Fonder tillagda i den här sessionen (`fundId`) — slås ihop med de redan bevakade, se [uiState]. */
    private val addedThisSession = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Redan bevakade fonder, reaktivt ur Room — så en fond man äger aldrig erbjuds som ny. Både `fundId`
     * och ISIN, så en fond som finns under ett fondlista-id känns igen på ISIN hos Avanza (issue #327).
     */
    private val trackedKeys: Flow<Set<String>> =
        transactionRepository.observeFunds().map { funds -> funds.flatMapTo(mutableSetOf()) { listOfNotNull(it.fundId, it.isin) } }

    /** Ett bolagsbyte i taget — ett snabbt byte ska inte kunna skriva över resultatet av ett senare. */
    private var companyLoadJob: Job? = null

    /**
     * Risknivå per normaliserat fondnamn ur metadatacachen (UI-10) — läses **en gång** per
     * ViewModel-livstid, inte per sökning: kartan är en ren cache-läsning som inte ändras av att
     * användaren skriver i sökfältet, och att läsa om den vid varje tangenttryck vore en
     * databasfråga per tecken.
     */
    private val riskByNameKey = MutableStateFlow<Map<String, Int>>(emptyMap())

    private val avanza = MutableStateFlow(AvanzaSearchState())

    /** Ökas av "Försök igen" och dra ned med valet Avanza – samma sökord söks då om. */
    private val avanzaRetry = MutableStateFlow(0)

    /**
     * Det sökord som gäller just nu ([avanzaSearchTerm]), satt innan fördröjningen – se [searchAvanza]. Bara
     * huvudtråden läser och skriver det.
     */
    private var currentAvanzaTerm: String? = null

    /**
     * Sökordet som ska skickas till Avanza, eller null ([AvanzaSearchRule]). Med valet Avanza varje sökord
     * från tre tecken. Med ett katalogval bara när katalogen är hämtad utan fel och inte har någon träff på
     * sökordet – under laddning eller fel söks inget, då vet vi inte om katalogen har fonden.
     *
     * Katalogträffarna bedöms mot **hela** katalogen ([allFunds]), inte mot det valda fondbolagets lista: ett
     * sökord som ger en fond hos ett annat bolag ger ingen sökning hos Avanza.
     */
    private val avanzaSearchTerm: Flow<String?> =
        combine(choice, allFunds, query, catalogState) { choice, funds, query, catalog ->
            when (choice) {
                null -> null

                FundSearchChoice.Avanza -> AvanzaSearchRule.searchTerm(query, catalogHasHits = false)

                else -> {
                    val catalogHasHits = catalog.loading || catalog.error != null || filterCatalog(funds, query).isNotEmpty()
                    AvanzaSearchRule.searchTerm(query, catalogHasHits)
                }
            }
        }.distinctUntilChanged()

    val uiState: StateFlow<FundSearchUiState> =
        combine(visibleFunds, companies, choice, query, catalogState) { funds, companies, choice, query, catalog ->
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
                choice = choice
            )
        }.combine(riskByNameKey) { state, riskByName ->
            state.copy(
                riskLevels = state.results.mapNotNull { fund ->
                    val risk = riskByName[FundNameKey.of(fund.name)] ?: return@mapNotNull null
                    fund.fundId to risk
                }.toMap().toImmutableMap()
            )
        }.combine(combine(addedThisSession, trackedKeys) { added, tracked -> added + tracked }) { state, added ->
            state.copy(addedFundIds = added.toImmutableSet())
        }.combine(avanza) { state, avanza ->
            state.copy(avanza = avanza)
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
            is FundSearchEvent.ChoiceSelected -> onChoiceSelected(event.choice)
            is FundSearchEvent.AddFund -> addFund(event.fund)
            is FundSearchEvent.AddAvanzaHit -> addAvanzaHit(event.hit)
            is FundSearchEvent.PickAvanzaHit -> pickAvanzaHit(event.hit, event.onPicked)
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
     * ett eget tillstånd (issue #78) och dragningen är vägen ur det. Med valet Avanza söks sökordet också om.
     *
     * En pågående hämtning återanvänds i stället för att avbrytas — katalogen är ~125 kB, och
     * två parallella hämtningar vore två svar på samma fråga.
     */
    private fun refresh() {
        if (choice.value == FundSearchChoice.Avanza) retryAvanza()
        loadCatalog(pulled = true)
    }

    /**
     * "Försök igen" efter ett fel (NFR-6). Med valet Avanza söks sökordet om; med ett katalogval samma
     * hämtning som [refresh], men listan visar laddning i stället för felet medan katalogen hämtas –
     * knappen står i felvyn, inte ovanpå en lista.
     */
    private fun retry() {
        if (choice.value == FundSearchChoice.Avanza) {
            retryAvanza()
            return
        }
        if (catalogJob?.isActive == true) return
        catalogState.update { it.copy(loading = true, error = null) }
        loadCatalog(pulled = false)
    }

    private fun retryAvanza() {
        avanzaRetry.update { it + 1 }
    }

    /** Hämtningen bakom [refresh] och [retry]; [pulled] = användaren drog ned (UI-11), som får dragindikatorn. */
    private fun loadCatalog(pulled: Boolean) {
        if (catalogJob?.isActive == true) return
        catalogJob = viewModelScope.launch {
            if (pulled) catalogState.update { it.copy(refreshing = true) }
            val shownBeforeLoad = catalogState.value.error == null && visibleFunds.value.isNotEmpty()
            try {
                // Null = hämtningen misslyckades: felet visas som eget läge (issue #78), aldrig som noll träffar.
                val catalog = fundPriceRepository.fetchFundCatalog()
                allFunds.value = catalog?.funds.orEmpty()
                companies.value = catalog?.companies.orEmpty()
                if (catalog == null) {
                    catalogState.update { it.copy(loading = false, error = catalogError()) }
                    return@launch
                }
                val chosen = choice.value
                if (chosen is FundSearchChoice.Company && catalog.companies.any { it.id == chosen.id }) {
                    // Bolagets lista hämtas; går det inte visas felet, inte en tom lista (issue #78). Drog
                    // användaren ned över en lista som redan visas står den kvar (POR-3, NAV-3).
                    loadCompany(chosen.id, keepShownListOnFailure = pulled && shownBeforeLoad)
                    return@launch
                }
                // Ett sparat bolag som inte längre finns i katalogen ger förvalet (NAV-3). Sätts direkt, inte via
                // applyChoice: den väntar på katalogen, som är just den här hämtningen.
                if (chosen is FundSearchChoice.Company) choice.value = FundSearchChoice.DEFAULT
                visibleFunds.value = catalog.funds
                // Ett enda skriv: "klar" och "gick det bra" hör ihop och får aldrig observeras
                // var för sig, se CatalogState.
                catalogState.update { it.copy(loading = false, error = null) }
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
        viewModelScope.launch {
            // Senaste valet (NAV-3); Avanza om inget valts. Läses före katalogen, så Avanza aldrig väntar på den.
            choice.value = preferencesRepository.fundSearchChoice.first()
            // Första hämtningen visar listans laddning, inte dragindikatorn – den hör till en dragning (UI-11).
            loadCatalog(pulled = false)
        }
        searchAvanza()
    }

    /**
     * Sökningen hos Avanza: väntar [AvanzaSearchRule.DEBOUNCE_MILLIS] efter sista ändringen – aldrig ett
     * anrop per tangenttryck – och ett nytt sökord avbryter det förra (`collectLatest`). Försvinner
     * sökordet (för kort, katalogträff) töms träffarna direkt. Träffarna visas så fort de kom; det som
     * saknas (ISIN och risknivå) slås upp efteråt, en träff i taget, så det aldrig håller tillbaka listan.
     */
    private fun searchAvanza() {
        viewModelScope.launch {
            combine(avanzaSearchTerm, avanzaRetry) { term, attempt -> term to attempt }
                .distinctUntilChanged()
                .onEach { (term, _) ->
                    currentAvanzaTerm = term
                    // Träffar för ett annat sökord än det som gäller nu visas aldrig, inte heller medan
                    // det nya sökordet väntar på sin sökning. Ett nytt försök på samma sökord visar laddning.
                    avanza.value = AvanzaSearchState(term = term, searching = term != null)
                }
                .debounce { (term, _) -> if (term == null) 0L else AvanzaSearchRule.DEBOUNCE_MILLIS }
                .collectLatest { (term, _) ->
                    if (term == null) return@collectLatest
                    val result = instrumentSearchRepository.search(term)
                    // Sökordet kan ha bytts medan sökningen pågick: det nya når collectLatest först efter
                    // fördröjningen, så utan kontrollen skrevs träffar för ett sökord som inte längre gäller.
                    if (currentAvanzaTerm != term) return@collectLatest
                    val hits = result.getOrElse { error ->
                        avanza.value = AvanzaSearchState(term = term, error = avanzaError(error))
                        return@collectLatest
                    }
                    avanza.value = AvanzaSearchState(term = term, hits = hits.toImmutableList())
                    hits.filter { it.needsDetails }.forEach { hit ->
                        val detailed = instrumentSearchRepository.details(hit)
                        avanza.update { current ->
                            if (current.term != term) return@update current
                            current.copy(hits = current.hits.map { if (it.orderbookId == hit.orderbookId) detailed else it }.toImmutableList())
                        }
                    }
                }
        }
    }

    /**
     * Sökningen hos Avanza gick inte att göra: ett nätverksfel med fondsökens text om uppkopplingen, ett svar
     * som inte gick att tolka med en egen text om Avanza (felet mappas i repository-lagret).
     */
    private fun avanzaError(error: Throwable): UiError {
        val mapped = AppErrors.map(error)
        return when (mapped.cause) {
            DataError.Network -> mapped.withMessage(R.string.fondsok_load_failed_body)
            DataError.SourceUnreadable -> mapped.withMessage(R.string.fondsok_avanza_unreadable_body)
            else -> mapped.withMessage(R.string.fondsok_load_failed_body)
        }
    }

    private fun onQueryChange(newQuery: String) {
        query.value = newQuery
    }

    /** Användarens val – visas direkt och sparas som senaste val (NAV-3), utom i väljarläget ([picking]). */
    private fun onChoiceSelected(newChoice: FundSearchChoice) {
        applyChoice(newChoice)
        if (picking) return
        viewModelScope.launch { preferencesRepository.setFundSearchChoice(newChoice) }
    }

    /**
     * Byter lista efter [newChoice]: Avanza söker hos Avanza, "Alla fondbolag" visar hela katalogen utan
     * nytt anrop och ett fondbolag hämtar bolagets fonder. Ett katalogval innan katalogen kommit väntar på
     * den ([loadCatalog] tillämpar valet).
     */
    private fun applyChoice(newChoice: FundSearchChoice) {
        companyLoadJob?.cancel()
        choice.value = newChoice
        if (catalogJob?.isActive == true && catalogState.value.loading) return
        when (newChoice) {
            FundSearchChoice.Avanza -> Unit

            FundSearchChoice.AllCompanies -> {
                visibleFunds.value = allFunds.value
                catalogState.update { it.copy(loading = false) }
            }

            // Ett byte ovanpå en lista som visas behåller den om bolagets lista inte kommer.
            is FundSearchChoice.Company -> loadCompany(newChoice.id, keepShownListOnFailure = catalogState.value.error == null)
        }
    }

    /**
     * Hämtar fondbolagets lista. Går det inte: med [keepShownListOnFailure] står listan som redan visas kvar
     * (samma degraderingsprincip som kurscachen, POR-3); annars – när skärmen öppnas med ett sparat bolag
     * eller efter ett fel – visas felet, aldrig en tom lista som ser ut som "inga träffar" (issue #78).
     */
    private fun loadCompany(companyId: String, keepShownListOnFailure: Boolean) {
        companyLoadJob?.cancel()
        // Sätts synkront, före coroutinen: annars finns ett observerbart mellanläge med det
        // *nya* bolaget men det *gamla* bolagets fondlista — i UI:t en blink av fel lista.
        catalogState.update { it.copy(loading = true) }
        companyLoadJob = viewModelScope.launch {
            val funds = fundPriceRepository.fetchFundsForCompany(companyId)
            if (funds != null) visibleFunds.value = funds
            catalogState.update {
                it.copy(
                    loading = false,
                    error = when {
                        // Bolagets lista kom: ett tidigare katalogfel gäller inte längre den här listan.
                        funds != null -> null

                        keepShownListOnFailure -> it.error

                        else -> catalogError()
                    }
                )
            }
        }
    }

    /**
     * Lägger till en fond ur katalogen. Finns samma fond redan i appen – med samma `fundId`, eller med ISIN:et
     * som `fundId` eller `isin` (t.ex. tillagd via Avanza) – läggs ingen andra rad till; raden visas bara som
     * tillagd (issue #327).
     */
    private fun addFund(fund: Fund) {
        viewModelScope.launch {
            // Källan bär fondens ISIN på dess egen sida (TP-18) — hämta det direkt i stället
            // för att låta fonden vara utan tills ett namnbaserat förslag bekräftats i
            // Fonddetalj (TP-14/NAV-2). Bästa-försök: misslyckas uppslaget läggs fonden till ändå.
            val isin = fund.isin ?: fundPriceRepository.lookupIsin(fund.fundId)
            val tracked = trackedKeys.first()
            if (fund.fundId !in tracked && (isin == null || isin !in tracked)) {
                transactionRepository.upsertFund(fund.copy(isin = isin))
            }
            addedThisSession.value = addedThisSession.value + fund.fundId
        }
    }

    /**
     * Sparar träffen med `fundId = isin` (TP-9) och träffens instrumenttyp. En vanlig fond sparas som en
     * ISIN-matchad fond ([FundPriceRepository.findFundByIsin], namn och fondens valuta ur källan), med
     * träffens uppgifter om uppslaget inte ger något – efter guiden ([InstrumentSearchRepository.details]) om den
     * inte redan slagits upp, så valutan blir densamma på båda vägarna. Finns en fond med samma ISIN redan i appen – även under
     * ett fondlista-id – läggs ingen dubblett till; träffen visas bara som tillagd. En träff som inte kan
     * följas (inget ISIN, ETF i annan valuta) läggs aldrig till.
     */
    private fun addAvanzaHit(hit: AvanzaSearchHit) {
        val isin = hit.toFund()?.fundId ?: return
        viewModelScope.launch {
            if (isin !in trackedKeys.first()) {
                resolveAvanzaFund(hit)?.let { transactionRepository.upsertFund(it) }
            }
            addedThisSession.value = addedThisSession.value + isin
        }
    }

    /** Väljarläget: samma fond som [addAvanzaHit] hade sparat, lämnad till [onPicked] i stället för sparad. */
    private fun pickAvanzaHit(hit: AvanzaSearchHit, onPicked: (Fund) -> Unit) {
        if (hit.toFund() == null) return
        viewModelScope.launch { resolveAvanzaFund(hit)?.let(onPicked) }
    }

    /**
     * Fonden bakom en träff hos Avanza, med valutan slagen upp på ett ställe: ISIN-uppslaget, annars guiden,
     * annars träffens egna uppgifter. Null när träffen inte kan följas.
     */
    private suspend fun resolveAvanzaFund(hit: AvanzaSearchHit): Fund? {
        val fund = hit.toFund() ?: return null
        val isin = fund.fundId
        return when (hit.instrumentType) {
            InstrumentType.ETF -> fund

            InstrumentType.FUND -> fundPriceRepository.findFundByIsin(isin)
                ?.takeIf { it.instrumentType == InstrumentType.FUND }
                ?.copy(fundId = isin, isin = isin)
                ?: (if (hit.detailsLoaded) hit else instrumentSearchRepository.details(hit)).toFund()
                ?: fund
        }
    }

    /** Skapar ViewModeln för vanliga Fondsök eller väljarläget (assisted injection, `hiltViewModel` med `creationCallback`). */
    @AssistedFactory
    interface Factory {
        fun create(picking: Boolean): FundSearchViewModel
    }
}
