package se.kodhast.fonder.ui.jamforelse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.usecase.ChartPeriodFilter
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.ui.components.PeriodRow
import se.kodhast.fonder.ui.components.SelectableRow
import se.kodhast.fonder.ui.diagram.ChartPeriodSelector
import se.kodhast.fonder.ui.diagram.ChartSeries
import se.kodhast.fonder.ui.diagram.ChartValueAxis
import se.kodhast.fonder.ui.diagram.FundLineChart
import se.kodhast.fonder.ui.facit.FacitSummaryRows
import se.kodhast.fonder.ui.facit.hasSummary
import se.kodhast.fonder.ui.navigation.PickedFundEffect
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.AppDivider
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.EmptyAction
import se.kodhast.ui.components.EmptyState
import se.kodhast.ui.components.EntityDetailScreen
import se.kodhast.ui.components.FieldError
import se.kodhast.ui.components.ItemRow
import se.kodhast.ui.components.ItemRowText
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.SectionCard
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing

@Composable
fun JamforelseScreen(
    onBack: () -> Unit,
    onOpenFacit: () -> Unit,
    onPickCustom: () -> Unit,
    onAddTransaction: () -> Unit,
    pickedCustom: Fund?,
    onPickedCustomAcknowledge: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: JamforelseViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Fonden från Fondsöks valläge tas emot här, där ViewModel:en ligger kvar och kan visa ett fel (FundPick).
    PickedFundEffect(
        fund = pickedCustom,
        onPick = { viewModel.onEvent(JamforelseEvent.ChooseCustom(it)) },
        onAcknowledge = onPickedCustomAcknowledge
    )
    JamforelseContent(
        state = state,
        onBack = onBack,
        onSelectPeriod = { viewModel.onEvent(JamforelseEvent.SelectPeriod(it)) },
        onSelectReference = { viewModel.onEvent(JamforelseEvent.SelectReference(it)) },
        onPickCustom = onPickCustom,
        onClearCustom = { viewModel.onEvent(JamforelseEvent.ClearCustom) },
        onOpenFacit = onOpenFacit,
        onAddTransaction = onAddTransaction,
        onRetry = { viewModel.onEvent(JamforelseEvent.Retry) },
        modifier = modifier
    )
}

/**
 * Tillståndsdriven, testbar del av [JamforelseScreen] (issue #359) på android-ui:s detaljram med liten topprad.
 * Periodvalet överst styr både raderna och diagrammet. Kortet **Mot andra sätt att spara** har en valbar rad per
 * referens med skillnaden i kronor och procentenheter; den valda ritas i diagrammet under. Sist **Facit för
 * byten**. Utan transaktioner ett tomt läge; laddning och läsfel med "Försök igen" är ramens (NFR-6).
 */
@Composable
fun JamforelseContent(
    state: JamforelseUiState,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    onSelectPeriod: (ChartPeriodFilter.Period) -> Unit = {},
    onSelectReference: (ReferenceKind) -> Unit = {},
    onPickCustom: () -> Unit = {},
    onClearCustom: () -> Unit = {},
    onOpenFacit: () -> Unit = {},
    onAddTransaction: () -> Unit = {},
    onRetry: () -> Unit = {}
) {
    EntityDetailScreen(
        state = state.view,
        header = null,
        onBack = onBack,
        modifier = modifier,
        title = stringResource(R.string.jamforelse_title),
        onRetry = onRetry
    ) { view ->
        if (!view.hasTransactions) {
            EmptyState(
                icon = UiR.drawable.ic_chart,
                title = stringResource(R.string.jamforelse_empty_title),
                message = stringResource(R.string.jamforelse_empty_body),
                actions = listOf(EmptyAction(stringResource(R.string.transaktioner_add), onAddTransaction, UiR.drawable.ic_add))
            )
            return@EntityDetailScreen
        }
        ChartPeriodSelector(period = state.period, onSelect = onSelectPeriod, modifier = Modifier.fillMaxWidth())
        ReferencesCard(view, state, onSelectReference, onPickCustom, onClearCustom)
        ChartCard(view, state)
        FacitCard(view, onOpenFacit)
    }
}

@Composable
private fun ReferencesCard(
    view: JamforelseView,
    state: JamforelseUiState,
    onSelectReference: (ReferenceKind) -> Unit,
    onPickCustom: () -> Unit,
    onClearCustom: () -> Unit
) {
    SectionCard(title = stringResource(R.string.jamforelse_refs_title), modifier = Modifier.fillMaxWidth()) {
        val portfolioReturn = view.portfolioReturn
        if (portfolioReturn == null) {
            ItemRowText(title = null, subtitle = stringResource(R.string.hem_return_chart_insufficient))
            return@SectionCard
        }
        Text(
            stringResource(
                R.string.format_jamforelse_intro,
                MoneyFormat.percentSigned(portfolioReturn),
                // En portfölj yngre än perioden mäts sedan första köpet – "senaste året" vore då fel.
                stringResource(periodPhrase(if (view.coversPeriod) state.period else ChartPeriodFilter.Period.ALLT))
            ),
            style = AppTheme.typography.body
        )
        val chartKind = state.chartRow?.kind
        Column(modifier = Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            view.rows.forEach { row ->
                ReferenceRowItem(row, selected = row.kind == chartKind, onClick = { onSelectReference(row.kind) })
                if (row.kind == ReferenceKind.EGET) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs, Alignment.End)) {
                        AppButton(text = stringResource(R.string.jamforelse_custom_change), onClick = onPickCustom, variant = ButtonVariant.Text)
                        AppButton(text = stringResource(R.string.jamforelse_custom_remove), onClick = onClearCustom, variant = ButtonVariant.Text)
                    }
                }
            }
        }
        if (view.rows.none { it.kind == ReferenceKind.EGET }) {
            AppButton(
                text = stringResource(R.string.jamforelse_custom_add),
                onClick = onPickCustom,
                variant = ButtonVariant.Outlined,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (state.customPickFailed) FieldError(stringResource(R.string.jamforelse_custom_pick_failed))
        ItemRowText(title = null, subtitle = stringResource(R.string.jamforelse_explain))
        if (view.partial) ItemRowText(title = null, subtitle = stringResource(R.string.period_partial_data))
    }
}

/**
 * En referens som valbar rad: [PeriodRow] med kronorna som huvudvärde (plus = dina fonder gick bättre, i
 * vinstfärg), procentenheterna under, och fonden med sin egen avkastning under etiketten. Saknas värdet står
 * orsaken där siffran annars stått (ANA-4), och raden går inte att välja.
 */
@Composable
private fun ReferenceRowItem(row: ReferenceRow, selected: Boolean, onClick: () -> Unit) {
    val value = row.value as? ReferenceValue.Available
    val label = stringResource(referenceLabel(row.kind))
    val valueText = value?.let { MoneyFormat.krSigned(it.differenceKr) }
    val insufficient = when (row.value) {
        ReferenceValue.Fetching -> stringResource(R.string.jamforelse_fetching)
        ReferenceValue.MissingHistory -> stringResource(R.string.jamforelse_missing_history)
        ReferenceValue.Unavailable -> stringResource(R.string.jamforelse_unavailable)
        is ReferenceValue.Available -> null
    }
    val fund = row.fundName?.let { name ->
        value?.let { stringResource(R.string.format_jamforelse_fund_return, name, MoneyFormat.percentSigned(it.referenceReturn)) } ?: name
    }
    val points = value?.let { stringResource(R.string.format_jamforelse_points, MoneyFormat.pointsSigned(it.differenceFraction)) }
    val owned = if (row.ownedMostly) stringResource(R.string.jamforelse_owned_mostly) else null
    SelectableRow(
        selected = selected,
        onClick = onClick,
        // En nod per rad: referensen, skillnaden i kronor och procentenheter, fonden och upplysningen, i läsordning.
        description = listOfNotNull(label, valueText ?: insufficient, points, fund, owned).joinToString(", "),
        enabled = row.selectable
    ) {
        Column(modifier = Modifier.weight(1f)) {
            PeriodRow(
                label = label,
                amount = null,
                fraction = null,
                valueText = valueText,
                valueTone = value?.differenceKr,
                insufficientText = insufficient,
                supportingLabel = fund,
                supportingValue = points
            )
            owned?.let { ItemRowText(title = null, subtitle = it) }
        }
    }
}

@Composable
private fun ChartCard(view: JamforelseView, state: JamforelseUiState) {
    if (view.portfolioPoints.isEmpty()) return
    val row = state.chartRow
    val reference = row?.value as? ReferenceValue.Available
    SectionCard(
        title = stringResource(row?.let { chartTitle(it.kind) } ?: R.string.hem_return_chart_title),
        modifier = Modifier.fillMaxWidth()
    ) {
        FundLineChart(
            points = view.portfolioPoints,
            purchaseEpochDays = view.purchaseEpochDays,
            primaryLabel = stringResource(R.string.jamforelse_chart_series_portfolio),
            comparisonSeries = if (row != null && reference != null) {
                listOf(ChartSeries("${stringResource(referenceLabel(row.kind))} · ${row.fundName.orEmpty()}", reference.points))
            } else {
                emptyList()
            },
            valueAxis = ChartValueAxis.PROCENT,
            fixedPeriod = state.period
        )
        ItemRowText(title = null, subtitle = stringResource(R.string.jamforelse_chart_explain))
    }
}

@Composable
private fun FacitCard(view: JamforelseView, onOpenFacit: () -> Unit) {
    SectionCard(title = stringResource(R.string.jamforelse_facit_title), modifier = Modifier.fillMaxWidth()) {
        if (view.facit.hasSummary) {
            ItemRowText(title = null, subtitle = stringResource(R.string.jamforelse_facit_body))
            FacitSummaryRows(view.facit, feeExplain = false)
            AppDivider()
            ItemRow(title = stringResource(R.string.jamforelse_facit_open), navigates = true, onClick = onOpenFacit)
        } else {
            ItemRowText(title = null, subtitle = stringResource(R.string.jamforelse_facit_empty))
        }
    }
}

private fun referenceLabel(kind: ReferenceKind): Int = when (kind) {
    ReferenceKind.RANTA -> R.string.jamforelse_ref_ranta
    ReferenceKind.SVERIGE -> R.string.jamforelse_ref_sverige
    ReferenceKind.VARLD -> R.string.jamforelse_ref_varld
    ReferenceKind.EGET -> R.string.jamforelse_ref_eget
}

private fun chartTitle(kind: ReferenceKind): Int = when (kind) {
    ReferenceKind.RANTA -> R.string.jamforelse_chart_ranta
    ReferenceKind.SVERIGE -> R.string.jamforelse_chart_sverige
    ReferenceKind.VARLD -> R.string.jamforelse_chart_varld
    ReferenceKind.EGET -> R.string.jamforelse_chart_eget
}

private fun periodPhrase(period: ChartPeriodFilter.Period): Int = when (period) {
    ChartPeriodFilter.Period.EN_MANAD -> R.string.jamforelse_period_1man
    ChartPeriodFilter.Period.TRE_MANADER -> R.string.jamforelse_period_3man
    ChartPeriodFilter.Period.ETT_AR -> R.string.jamforelse_period_1ar
    ChartPeriodFilter.Period.TRE_AR -> R.string.jamforelse_period_3ar
    ChartPeriodFilter.Period.FEM_AR -> R.string.jamforelse_period_5ar
    ChartPeriodFilter.Period.ALLT -> R.string.jamforelse_period_allt
}
