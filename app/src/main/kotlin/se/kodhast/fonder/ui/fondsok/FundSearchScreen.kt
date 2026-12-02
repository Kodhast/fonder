package se.kodhast.fonder.ui.fondsok

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.collections.immutable.toImmutableList
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.model.AvanzaSearchHit
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCompany
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.ui.components.EtfBadge
import se.kodhast.fonder.ui.components.RiskBadge
import se.kodhast.fonder.ui.components.copyableFundName
import se.kodhast.ui.common.ListUiState
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.AppTextField
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.EmptyContent
import se.kodhast.ui.components.EntityListScreen
import se.kodhast.ui.components.ItemRow
import se.kodhast.ui.components.ItemRowText
import se.kodhast.ui.components.ListGroup
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.SelectField
import se.kodhast.ui.components.TopBarSize
import se.kodhast.ui.theme.Spacing

/**
 * Fondsök (NAV-3) på android-ui:s listram `EntityListScreen` – med [title] och [onBack] i ramens lilla
 * topprad, eftersom samma skärm är bevakningens "Bevaka ny fond", jämförelsefondens väljare (HEM-10) och
 * Pågående bytes eget alternativ (ANA-13).
 */
@Composable
fun FundSearchScreen(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onPickFund: ((Fund) -> Unit)? = null,
    viewModel: FundSearchViewModel = hiltViewModel<FundSearchViewModel, FundSearchViewModel.Factory> { it.create(picking = onPickFund != null) }
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    FundSearchContent(
        state = state,
        title = title,
        onBack = onBack,
        onQueryChange = { viewModel.onEvent(FundSearchEvent.QueryChange(it)) },
        onChoiceSelect = { viewModel.onEvent(FundSearchEvent.ChoiceSelected(it)) },
        onAddFund = { viewModel.onEvent(FundSearchEvent.AddFund(it)) },
        onAddAvanzaHit = { viewModel.onEvent(FundSearchEvent.AddAvanzaHit(it)) },
        onRefresh = { viewModel.onEvent(FundSearchEvent.Refresh) },
        onRetry = { viewModel.onEvent(FundSearchEvent.Retry) },
        onPickFund = onPickFund,
        onPickAvanzaHit = onPickFund?.let { pick -> { hit -> viewModel.onEvent(FundSearchEvent.PickAvanzaHit(hit, pick)) } },
        modifier = modifier
    )
}

/**
 * Tillståndsdriven, testbar del av [FundSearchScreen] — inget ViewModel/Hilt-beroende. "Sök hos" och
 * sökfält står fast under toppraden i alla lägen (ramens `filter`); träffarna står som rader i ett kort
 * med risknivån under namnet (UI-10). Laddning, "Inga fonder hittades" och fel med "Försök igen"
 * ([onRetry]) är ramens lägen (NFR-6), och dra ned hämtar om (UI-11, [onRefresh]). Ingen lägg
 * till-knapp – varje träff har sin egen.
 *
 * - **Avanza** (förvalt, issue #327): utan sökord på minst tre tecken bara anvisningen under sökfältet;
 *   annars kortet "Fonder hos Avanza" med vanliga fonder och ETF:er, "Inga träffar på …" när sökningen inte
 *   gav något och felet "Kunde inte söka hos Avanza". Förklaringen av ETF:er står under när en ETF finns bland
 *   träffarna (POR-11).
 * - **Katalogval**: katalogens träffar. Har Avanza träffar när katalogen saknar dem
 *   ([FundSearchUiState.avanzaHits], POR-11) delas listan i två grupper: "Fondkatalogen" (med "Inga träffar
 *   på …") och "Fonder hos Avanza", med förklaringen av ETF:er under när en ETF finns bland träffarna.
 *
 * I väljarläget ([onPickFund]) är allt detsamma utom raden: "Välj" i stället för "Lägg till".
 */
@Composable
fun FundSearchContent(
    state: FundSearchUiState,
    title: String = stringResource(R.string.fondsok_title),
    onBack: () -> Unit = {},
    onQueryChange: (String) -> Unit = {},
    onChoiceSelect: (FundSearchChoice) -> Unit = {},
    onAddFund: (Fund) -> Unit = {},
    onAddAvanzaHit: (AvanzaSearchHit) -> Unit = {},
    /**
     * Satt = skärmen är en **väljare** (HEM-10, issue #102): raden erbjuder "Välj" i stället för
     * "Lägg till", och en redan bevakad fond visar ingen bock — den bocken betyder "finns i din
     * bevakning", vilket är irrelevant när man pekar ut en jämförelsefond. Null = normalläget,
     * lägg till i bevakningen.
     */
    onPickFund: ((Fund) -> Unit)? = null,
    /** Väljarläget för en träff hos Avanza: ViewModeln slår upp fondens valuta först. Null = träffen lämnas som den är. */
    onPickAvanzaHit: ((AvanzaSearchHit) -> Unit)? = null,
    onRefresh: () -> Unit = {},
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val avanzaMode = state.choice == FundSearchChoice.Avanza
    // Med ett katalogval är Avanza en reserv: bara träffar visas, aldrig sökningens laddning eller fel.
    val showAvanzaGroup = !avanzaMode && state.avanzaHits.isNotEmpty()
    val noHitsText = stringResource(R.string.format_fondsok_catalog_no_hits, state.query.trim())
    val catalogGroup = ListGroup(title = stringResource(R.string.fondsok_group_catalog), showCount = false, emptyText = noHitsText)
    val avanzaGroup = ListGroup(title = stringResource(R.string.fondsok_group_avanza), showCount = false, emptyText = noHitsText)
    val avanzaSearched = avanzaMode && state.avanza.term != null && !state.avanza.searching && state.avanza.error == null
    val groups = when {
        avanzaSearched -> listOf(avanzaGroup)
        showAvanzaGroup -> listOf(catalogGroup, avanzaGroup)
        else -> emptyList()
    }
    // Förklaringen av ETF:er hör till träffarna hos Avanza – i båda lägena där de visas (POR-11).
    val showEtfExplain = (showAvanzaGroup || avanzaSearched) && state.avanzaHits.any { it.instrumentType == InstrumentType.ETF }
    EntityListScreen(
        title = title,
        state = when {
            state.choice == null -> ListUiState.Loading
            avanzaMode -> state.avanza.toSearchRows()
            showAvanzaGroup -> catalogRowsWithAvanza(state)
            else -> state.list.toSearchRows()
        },
        empty = EmptyContent(
            icon = UiR.drawable.ic_search,
            title = stringResource(R.string.fondsok_empty_title),
            message = stringResource(R.string.fondsok_empty_body)
        ),
        add = null,
        key = { it.key },
        modifier = modifier,
        onRetry = onRetry,
        onBack = onBack,
        filter = { SearchFields(state, onChoiceSelect, onQueryChange) },
        topBarSize = TopBarSize.Small,
        refreshing = state.refreshing,
        onRefresh = onRefresh,
        // Nätverksfel och "inga träffar" är skilda lägen (issue #78) – felet säger vilken lista som inte kom.
        errorTitle = stringResource(if (avanzaMode) R.string.fondsok_avanza_failed_title else R.string.fondsok_load_failed_title),
        group = if (groups.isEmpty()) null else ({ row -> if (row is SearchRow.Catalog) catalogGroup else avanzaGroup }),
        // Grupperna står kvar även utan träffar – de säger då "Inga träffar på …".
        groups = groups,
        footer = if (showEtfExplain) ({ ItemRowText(title = null, subtitle = stringResource(R.string.fondsok_etf_explain)) }) else null
    ) { row ->
        val actionLabelRes = if (onPickFund == null) R.string.add else R.string.fondsok_pick
        when (row) {
            is SearchRow.Catalog -> FundResultRow(
                fund = row.fund,
                added = onPickFund == null && row.fund.fundId in state.addedFundIds,
                riskLevel = state.riskLevels[row.fund.fundId],
                actionLabelRes = actionLabelRes,
                onAction = { onPickFund?.invoke(row.fund) ?: onAddFund(row.fund) }
            )

            is SearchRow.Avanza -> AvanzaResultRow(
                hit = row.hit,
                added = onPickFund == null && row.hit.isin != null && row.hit.isin in state.addedFundIds,
                actionLabelRes = actionLabelRes,
                onAction = {
                    when {
                        onPickFund == null -> onAddAvanzaHit(row.hit)
                        onPickAvanzaHit != null -> onPickAvanzaHit(row.hit)
                        else -> row.hit.toFund()?.let(onPickFund)
                    }
                }
            )
        }
    }
}

/** En rad i Fondsöks lista: en fond ur katalogen eller en fond/ETF hos Avanza (NAV-3, POR-11). */
private sealed interface SearchRow {
    val key: String

    data class Catalog(val fund: Fund) : SearchRow {
        override val key: String get() = fund.fundId
    }

    data class Avanza(val hit: AvanzaSearchHit) : SearchRow {
        override val key: String get() = "avanza:" + hit.orderbookId
    }
}

/** Katalogens läge som rader – samma lägen som förut när inga träffar hos Avanza visas. */
private fun ListUiState<Fund>.toSearchRows(): ListUiState<SearchRow> = when (this) {
    is ListUiState.Content -> ListUiState.Content(items.map { SearchRow.Catalog(it) }.toImmutableList())
    is ListUiState.Error -> ListUiState.Error(error)
    ListUiState.Empty -> ListUiState.Empty
    ListUiState.Loading -> ListUiState.Loading
}

/**
 * Sökningen hos Avanza som rader: laddning medan den väntar eller pågår, felet, och annars träffarna (kanske
 * inga – gruppen säger då "Inga träffar på …"). Utan sökord inga rader: anvisningen står under sökfältet.
 */
private fun AvanzaSearchState.toSearchRows(): ListUiState<SearchRow> = when {
    searching -> ListUiState.Loading
    error != null -> ListUiState.Error(error)
    else -> ListUiState.Content(hits.map { SearchRow.Avanza(it) }.toImmutableList())
}

/** Katalogens träffar (kanske inga) följda av träffarna hos Avanza – alltid innehåll, grupperna säger resten. */
private fun catalogRowsWithAvanza(state: FundSearchUiState): ListUiState<SearchRow> = ListUiState.Content((state.results.map { SearchRow.Catalog(it) } + state.avanzaHits.map { SearchRow.Avanza(it) }).toImmutableList())

/**
 * "Sök hos" och sökord – ramens `filter`, fast i alla lägen. Valen i ordning: Avanza, Handelsbanken, Alla
 * fondbolag och sedan katalogens övriga bolag (NAV-3). Utan hämtad katalog finns Avanza och Alla fondbolag; ett
 * sparat fondbolag visas då som "Hämtar fondbolag …" medan katalogen laddas och annars som "Fondbolag", och går
 * att byta som vanligt.
 */
@Composable
private fun SearchFields(state: FundSearchUiState, onChoiceSelect: (FundSearchChoice) -> Unit, onQueryChange: (String) -> Unit) {
    val avanzaLabel = stringResource(R.string.fondsok_source_avanza)
    val allaFondbolag = stringResource(R.string.fondsok_company_all)
    val handelsbanken = state.companies.firstOrNull { it.id == FundCompany.HANDELSBANKEN_ID }
    val options = buildList {
        add(FundSearchChoice.Avanza)
        handelsbanken?.let { add(FundSearchChoice.Company(it.id)) }
        add(FundSearchChoice.AllCompanies)
        state.companies.filter { it != handelsbanken }.forEach { add(FundSearchChoice.Company(it.id)) }
    }
    val companyNames = state.companies.associate { it.id to it.name }
    val unknownCompany = stringResource(if (state.loading) R.string.fondsok_company_loading else R.string.fondsok_company_unknown)
    val showHint = state.choice == FundSearchChoice.Avanza && state.avanza.term == null
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        SelectField(
            label = stringResource(R.string.fondsok_source_label),
            options = options,
            selected = state.choice,
            optionLabel = { choice ->
                when (choice) {
                    FundSearchChoice.Avanza -> avanzaLabel

                    FundSearchChoice.AllCompanies -> allaFondbolag

                    is FundSearchChoice.Company -> companyNames[choice.id] ?: unknownCompany

                    // Valet läses fortfarande – listan visar laddning.
                    null -> ""
                }
            },
            onSelect = { choice -> choice?.let(onChoiceSelect) }
        )
        AppTextField(
            value = state.query,
            onValueChange = onQueryChange,
            label = stringResource(R.string.fondsok_label),
            helper = if (showHint) stringResource(R.string.fondsok_avanza_hint) else null,
            // Fondnamn skrivs som de står i katalogen – ingen versal i början som bibliotekets standard.
            keyboardOptions = KeyboardOptions.Default
        )
    }
}

/**
 * En träffrad i fondsök — namn, risknivå (UI-10, issue #85) och lägg till-knapp. Risknivån är
 * en delad [RiskBadge] (regel 4) och skrivs ut som okänd när metadatacachen inte känner fonden;
 * en rad helt utan märkning hade sett ut som en fond där risken inte gällde. Knappen läses med
 * fondens namn ("Lägg till Globalfond A"), så att TalkBack skiljer raderna åt (UI-3).
 */
@Composable
private fun FundResultRow(
    fund: Fund,
    added: Boolean,
    riskLevel: Int?,
    actionLabelRes: Int,
    onAction: () -> Unit
) {
    val actionLabel = stringResource(actionLabelRes)
    ItemRow(
        title = fund.name,
        // Raden slås ihop till en nod (som FundFactsRow) så att TalkBack-åtgärden Kopiera fondnamn
        // hamnar på noden som läser namnet; knappen är klickbar och förblir en egen nod (UI-16).
        modifier = Modifier.semantics(mergeDescendants = true) {}.copyableFundName(fund.name),
        below = { RiskBadge(level = riskLevel) },
        trailing = {
            if (added) {
                Icon(painterResource(UiR.drawable.ic_check), contentDescription = stringResource(R.string.fondsok_added))
            } else {
                AppButton(
                    text = actionLabel,
                    onClick = onAction,
                    variant = ButtonVariant.Text,
                    contentDescription = stringResource(R.string.format_fondsok_action, actionLabel, fund.name)
                )
            }
        }
    )
}

/**
 * En fond eller ETF hos Avanza (NAV-3, POR-11): namn, risknivå (och [EtfBadge] för en ETF) under namnet,
 * och fondtyp och region för en fond respektive var en ETF handlas. En träff som kan följas har samma
 * "Lägg till"/"Välj"/bock som katalogens rader. En ETF som bara handlas i annan valuta och en fond som
 * saknar ISIN hos Avanza visas dämpade, utan knapp, med varför de inte går att lägga till; en fond vars
 * ISIN ännu slås upp har ingen knapp än.
 */
@Composable
private fun AvanzaResultRow(hit: AvanzaSearchHit, added: Boolean, actionLabelRes: Int, onAction: () -> Unit) {
    val actionLabel = stringResource(actionLabelRes)
    val explained = !hit.tradable && (hit.instrumentType == InstrumentType.ETF || hit.detailsLoaded)
    ItemRow(
        title = hit.name,
        modifier = Modifier.semantics(mergeDescendants = true) {}.copyableFundName(hit.name),
        subtitle = avanzaSubtitle(hit),
        inactive = explained,
        below = {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                if (!explained) RiskBadge(level = hit.riskLevel)
                if (hit.instrumentType == InstrumentType.ETF) EtfBadge()
            }
        },
        trailing = when {
            !hit.tradable -> null

            added -> ({ Icon(painterResource(UiR.drawable.ic_check), contentDescription = stringResource(R.string.fondsok_added)) })

            else -> (
                {
                    AppButton(
                        text = actionLabel,
                        onClick = onAction,
                        variant = ButtonVariant.Text,
                        contentDescription = stringResource(R.string.format_fondsok_action, actionLabel, hit.name)
                    )
                }
                )
        }
    )
}

/**
 * En fond: "Indexfond · Global" (fondtyp när den inte är en indexfond), eller att ISIN saknas. En ETF:
 * "NT100 · Stockholmsbörsen · handlas i kronor", eller varför en ETF i annan valuta inte kan läggas till.
 */
@Composable
private fun avanzaSubtitle(hit: AvanzaSearchHit): String? {
    if (hit.instrumentType == InstrumentType.FUND) {
        if (hit.isin == null && hit.detailsLoaded) return stringResource(R.string.fondsok_no_isin)
        val kind = if (hit.indexFund) stringResource(R.string.fondsok_index_fund) else hit.fundType
        return listOfNotNull(kind, hit.region).joinToString(" · ").ifEmpty { null }
    }
    if (!hit.tradable) {
        val currency = currencyName(hit.currency)
        return hit.marketPlace?.let { stringResource(R.string.format_fondsok_etf_other_currency_at, currency, it) }
            ?: stringResource(R.string.format_fondsok_etf_other_currency, currency)
    }
    return listOfNotNull(hit.shortName, hit.marketPlace, stringResource(R.string.fondsok_etf_traded_in_sek)).joinToString(" · ")
}

/** Valutan i ord för de vanliga noteringsvalutorna ("euro"), annars koden ("CHF"). */
@Composable
private fun currencyName(code: String): String = when (code.uppercase()) {
    "EUR" -> stringResource(R.string.currency_eur)
    "USD" -> stringResource(R.string.currency_usd)
    "NOK" -> stringResource(R.string.currency_nok)
    "DKK" -> stringResource(R.string.currency_dkk)
    "GBP" -> stringResource(R.string.currency_gbp)
    else -> code.uppercase()
}
