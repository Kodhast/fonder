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
import se.kodhast.fonder.domain.model.EtfSearchHit
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCompany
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
        onCompanySelect = { viewModel.onEvent(FundSearchEvent.CompanySelected(it)) },
        onAddFund = { viewModel.onEvent(FundSearchEvent.AddFund(it)) },
        onAddEtf = { viewModel.onEvent(FundSearchEvent.AddEtf(it)) },
        onRefresh = { viewModel.onEvent(FundSearchEvent.Refresh) },
        onRetry = { viewModel.onEvent(FundSearchEvent.Retry) },
        onPickFund = onPickFund,
        modifier = modifier
    )
}

/**
 * Tillståndsdriven, testbar del av [FundSearchScreen] — inget ViewModel/Hilt-beroende. Fondbolag och
 * sökfält står fast under toppraden i alla lägen (ramens `filter`); träffarna står som rader i ett kort
 * med risknivån under namnet (UI-10). Laddning, "Inga fonder hittades" och fel med "Försök igen"
 * ([onRetry]) är ramens lägen (NFR-6), och dra ned hämtar om katalogen (UI-11, [onRefresh]). Ingen lägg
 * till-knapp – varje träff har sin egen.
 *
 * Har Avanza börshandlade fonder för sökordet ([FundSearchUiState.etfHits], POR-11) delas listan i två
 * grupper: "Fondkatalogen" (med "Inga träffar på …" när den är tom) och "Börshandlade fonder hos Avanza",
 * med förklaringen under. Utan ETF-träffar – och i väljarläget ([onPickFund]) – ser Fondsök ut som förut.
 */
@Composable
fun FundSearchContent(
    state: FundSearchUiState,
    title: String = stringResource(R.string.fondsok_title),
    onBack: () -> Unit = {},
    onQueryChange: (String) -> Unit = {},
    onCompanySelect: (FundCompany?) -> Unit = {},
    onAddFund: (Fund) -> Unit = {},
    onAddEtf: (EtfSearchHit) -> Unit = {},
    /**
     * Satt = skärmen är en **väljare** (HEM-10, issue #102): raden erbjuder "Välj" i stället för
     * "Lägg till", och en redan bevakad fond visar ingen bock — den bocken betyder "finns i din
     * bevakning", vilket är irrelevant när man pekar ut en jämförelsefond. Null = normalläget,
     * lägg till i bevakningen.
     */
    onPickFund: ((Fund) -> Unit)? = null,
    onRefresh: () -> Unit = {},
    onRetry: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // Väljarläget (jämförelsefond, Pågående bytes alternativ) tar bara fonder ur katalogen.
    val showEtfs = onPickFund == null && state.etfHits.isNotEmpty()
    val catalogGroup = ListGroup(
        title = stringResource(R.string.fondsok_group_catalog),
        showCount = false,
        emptyText = stringResource(R.string.format_fondsok_catalog_no_hits, state.query.trim())
    )
    val etfGroup = ListGroup(title = stringResource(R.string.fondsok_group_etf), showCount = false)
    EntityListScreen(
        title = title,
        state = if (showEtfs) searchRowsWithEtfs(state) else state.list.toSearchRows(),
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
        filter = { SearchFields(state, onCompanySelect, onQueryChange) },
        topBarSize = TopBarSize.Small,
        refreshing = state.refreshing,
        onRefresh = onRefresh,
        // Nätverksfel och "inga träffar" är skilda lägen (issue #78) – felet säger att det är listan som inte kom.
        errorTitle = stringResource(R.string.fondsok_load_failed_title),
        group = if (showEtfs) ({ row -> if (row is SearchRow.Catalog) catalogGroup else etfGroup }) else null,
        // Grupperna står kvar även när katalogen saknar träff – den säger då "Inga träffar på …".
        groups = if (showEtfs) listOf(catalogGroup, etfGroup) else emptyList(),
        footer = if (showEtfs) ({ ItemRowText(title = null, subtitle = stringResource(R.string.fondsok_etf_explain)) }) else null
    ) { row ->
        when (row) {
            is SearchRow.Catalog -> FundResultRow(
                fund = row.fund,
                added = onPickFund == null && row.fund.fundId in state.addedFundIds,
                riskLevel = state.riskLevels[row.fund.fundId],
                actionLabelRes = if (onPickFund == null) R.string.add else R.string.fondsok_pick,
                onAction = { onPickFund?.invoke(row.fund) ?: onAddFund(row.fund) }
            )

            is SearchRow.Etf -> EtfResultRow(
                hit = row.hit,
                added = row.hit.isin in state.addedFundIds,
                riskLevel = state.etfRiskLevels[row.hit.orderbookId],
                onAdd = { onAddEtf(row.hit) }
            )
        }
    }
}

/** En rad i Fondsöks lista: en fond ur katalogen eller en börshandlad fond hos Avanza (POR-11). */
private sealed interface SearchRow {
    val key: String

    data class Catalog(val fund: Fund) : SearchRow {
        override val key: String get() = fund.fundId
    }

    data class Etf(val hit: EtfSearchHit) : SearchRow {
        override val key: String get() = "etf:" + hit.orderbookId
    }
}

/** Katalogens läge som rader – samma lägen som förut när inga ETF-träffar visas. */
private fun ListUiState<Fund>.toSearchRows(): ListUiState<SearchRow> = when (this) {
    is ListUiState.Content -> ListUiState.Content(items.map { SearchRow.Catalog(it) }.toImmutableList())
    is ListUiState.Error -> ListUiState.Error(error)
    ListUiState.Empty -> ListUiState.Empty
    ListUiState.Loading -> ListUiState.Loading
}

/** Katalogens träffar (kanske inga) följda av ETF-träffarna – alltid innehåll, grupperna säger resten. */
private fun searchRowsWithEtfs(state: FundSearchUiState): ListUiState<SearchRow> = ListUiState.Content((state.results.map { SearchRow.Catalog(it) } + state.etfHits.map { SearchRow.Etf(it) }).toImmutableList())

/** Fondbolag och sökord – ramens `filter`, fast i alla lägen. */
@Composable
private fun SearchFields(state: FundSearchUiState, onCompanySelect: (FundCompany?) -> Unit, onQueryChange: (String) -> Unit) {
    val allaFondbolag = stringResource(R.string.fondsok_company_all)
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        SelectField(
            label = stringResource(R.string.fondsok_company_label),
            options = state.companies,
            selected = state.selectedCompany,
            optionLabel = { it.name },
            onSelect = onCompanySelect,
            placeholder = allaFondbolag,
            clearOptionLabel = allaFondbolag
        )
        AppTextField(
            value = state.query,
            onValueChange = onQueryChange,
            label = stringResource(R.string.fondsok_label),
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
 * En börshandlad fond hos Avanza (POR-11): namn, risknivå och [EtfBadge] under namnet, och var den handlas.
 * En notering i kronor har samma "Lägg till"/bock som katalogens rader; en ETF som bara handlas i annan
 * valuta visas dämpad, utan knapp, med varför den inte går att lägga till.
 */
@Composable
private fun EtfResultRow(hit: EtfSearchHit, added: Boolean, riskLevel: Int?, onAdd: () -> Unit) {
    val addLabel = stringResource(R.string.add)
    ItemRow(
        title = hit.name,
        modifier = Modifier.semantics(mergeDescendants = true) {}.copyableFundName(hit.name),
        subtitle = etfSubtitle(hit),
        inactive = !hit.tradable,
        below = {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                if (hit.tradable) RiskBadge(level = riskLevel)
                EtfBadge()
            }
        },
        trailing = when {
            !hit.tradable -> null

            added -> ({ Icon(painterResource(UiR.drawable.ic_check), contentDescription = stringResource(R.string.fondsok_added)) })

            else -> (
                {
                    AppButton(
                        text = addLabel,
                        onClick = onAdd,
                        variant = ButtonVariant.Text,
                        contentDescription = stringResource(R.string.format_fondsok_action, addLabel, hit.name)
                    )
                }
                )
        }
    )
}

/** "NT100 · Stockholmsbörsen · handlas i kronor", eller varför en ETF i annan valuta inte kan läggas till. */
@Composable
private fun etfSubtitle(hit: EtfSearchHit): String {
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
