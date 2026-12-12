package se.kodhast.fonder.ui.malportfolj

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.ui.components.EtfBadge
import se.kodhast.fonder.ui.components.RiskCardSubject
import se.kodhast.fonder.ui.theme.MonoAmountStyle
import se.kodhast.ui.common.EditorEvents
import se.kodhast.ui.components.AppBottomSheet
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.AppCard
import se.kodhast.ui.components.AppDivider
import se.kodhast.ui.components.AppTextField
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.DeleteAction
import se.kodhast.ui.components.EntityEditScreen
import se.kodhast.ui.components.ItemRow
import se.kodhast.ui.components.ItemRowText
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing

@Composable
fun AndraMalportfoljScreen(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AndraMalportfoljViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    AndraMalportfoljContent(
        state = state,
        events = viewModel.events,
        onClose = onClose,
        onPercentChange = { fundId, text -> viewModel.onEvent(AndraMalportfoljEvent.PercentChanged(fundId, text)) },
        onAddFund = { viewModel.onEvent(AndraMalportfoljEvent.AddFund(it)) },
        onSave = { viewModel.onEvent(AndraMalportfoljEvent.Save) },
        onDelete = { viewModel.onEvent(AndraMalportfoljEvent.Delete) },
        onRetry = { viewModel.onEvent(AndraMalportfoljEvent.Retry) },
        modifier = modifier
    )
}

/**
 * Tillståndsdriven, testbar del av [AndraMalportfoljScreen] (SET-12) på android-ui:s `EntityEditScreen`
 * (UI-15): liten topprad med "Ändra andelar" och Spara, "Släng ändringar?" vid bakåt, sparfel som
 * snackbar, läsfel med "Försök igen" och tillbaka efter sparning. En rad per fond med andelen i hela
 * procent, summan och – när den inte är 100 % – hur mycket som saknas eller är för mycket; Spara är
 * släckt tills dess. **Lägg till fond** öppnar ett bottenark med fonderna i appen som inte redan är med.
 * Finns ett sparat mål kan det tas bort med ramens Radera, som frågar först.
 */
@Composable
fun AndraMalportfoljContent(
    state: AndraMalportfoljUiState,
    events: EditorEvents,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onPercentChange: (String, String) -> Unit = { _, _ -> },
    onAddFund: (String) -> Unit = {},
    onSave: () -> Unit = {},
    onDelete: () -> Unit = {},
    onRetry: () -> Unit = {}
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    EntityEditScreen(
        title = stringResource(R.string.malportfolj_edit_title),
        state = state.editor,
        events = events,
        onSave = onSave,
        onClose = onClose,
        modifier = modifier,
        onRetry = onRetry,
        delete = if (state.hasSavedTarget) {
            DeleteAction(
                title = stringResource(R.string.malportfolj_delete_title),
                message = stringResource(R.string.malportfolj_delete_message),
                onConfirm = onDelete
            )
        } else {
            null
        },
        horizontalMargin = Spacing.l
    ) {
        Text(
            stringResource(R.string.malportfolj_edit_intro),
            style = AppTheme.typography.body,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        AppCard(modifier = Modifier.fillMaxWidth()) {
            state.rows.forEach { row ->
                WeightRow(
                    fund = state.fund(row.fundId),
                    percentText = row.percentText,
                    onPercentChange = { onPercentChange(row.fundId, it) },
                    fieldTag = weightFieldTestTag(row.fundId)
                )
            }
            AppDivider()
            SumRow(state)
        }
        if (state.rows.any { (it.percentText.toIntOrNull() ?: 0) == 0 }) {
            ItemRowText(title = null, subtitle = stringResource(R.string.malportfolj_edit_zero_note))
        }
        AppButton(
            text = stringResource(R.string.malportfolj_add_fund),
            onClick = { picking = true },
            variant = ButtonVariant.Text,
            icon = UiR.drawable.ic_add
        )
    }

    if (picking) {
        FundPickerSheet(
            funds = state.addableFunds,
            onPick = { fundId ->
                picking = false
                onAddFund(fundId)
            },
            onDismiss = { picking = false }
        )
    }
}

/** Testtagg per fonds procentfält – texten ändras, så `onNodeWithText` hittar inte rätt fält. */
fun weightFieldTestTag(fundId: String): String = "malportfolj_weight_$fundId"

@Composable
private fun WeightRow(fund: Fund?, percentText: String, onPercentChange: (String) -> Unit, fieldTag: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.m),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs), modifier = Modifier.weight(2f)) {
            Text(fund?.name ?: stringResource(R.string.malportfolj_removed_fund), style = AppTheme.typography.body)
            if (fund?.instrumentType == InstrumentType.ETF) EtfBadge()
        }
        // En tredjedel av raden, som Riskprofilens procentfält, utan en literal bredd (regel 4).
        AppTextField(
            value = percentText,
            onValueChange = onPercentChange,
            label = stringResource(R.string.malportfolj_edit_field_label),
            suffix = "%",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f).testTag(fieldTag)
        )
    }
}

/** "Summa 100 %" – i felfärg med vad som saknas eller är för mycket när summan inte går ihop. */
@Composable
private fun SumRow(state: AndraMalportfoljUiState) {
    val color = if (state.valid) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs), modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.malportfolj_edit_sum_label), style = AppTheme.typography.body, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.format_malportfolj_sum_value, state.sumPercent), style = MonoAmountStyle.merge(AppTheme.typography.body), color = color)
        }
        if (!state.valid) {
            val diff = 100 - state.sumPercent
            val text = when {
                diff > 0 -> stringResource(R.string.format_malportfolj_sum_missing, diff)
                diff < 0 -> stringResource(R.string.format_malportfolj_sum_too_much, abs(diff))
                else -> stringResource(R.string.malportfolj_sum_error)
            }
            Text(text, style = AppTheme.typography.itemSubtitle, color = MaterialTheme.colorScheme.error)
        }
        // Samma mening som kortet Målet mot riskprofilen (HEM-20), så att den syns när man väljer.
        state.riskDeviation?.let { RiskCardSubject.TARGET.headlineRes(it) }?.let { headline ->
            Text(stringResource(headline), style = AppTheme.typography.itemSubtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Fondväljaren: fonderna i appen (innehav och bevakade) som inte redan är med i målet. */
@Composable
private fun FundPickerSheet(funds: List<Fund>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AppBottomSheet(
        title = stringResource(R.string.malportfolj_pick_title),
        onDismiss = onDismiss,
        footer = { AppButton(text = stringResource(R.string.malportfolj_pick_close), onClick = onDismiss, variant = ButtonVariant.Text) }
    ) {
        if (funds.isEmpty()) {
            ItemRowText(title = null, subtitle = stringResource(R.string.malportfolj_pick_empty))
        }
        funds.forEach { fund ->
            ItemRow(
                title = fund.name,
                onClick = { onPick(fund.fundId) },
                below = if (fund.instrumentType == InstrumentType.ETF) ({ EtfBadge() }) else null
            )
        }
    }
}
