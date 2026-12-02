package se.kodhast.fonder.ui.transaktioner

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.SwedishDateFormat
import se.kodhast.fonder.domain.usecase.SwedishNumberFormat
import se.kodhast.fonder.domain.usecase.SwitchOption
import se.kodhast.fonder.ui.navigation.TransactionFormKey
import se.kodhast.fonder.ui.theme.Filled
import se.kodhast.fonder.ui.theme.MonoAmountStyle
import se.kodhast.ui.common.DateFormat
import se.kodhast.ui.common.EditorEvents
import se.kodhast.ui.common.ListUiState
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.AppCard
import se.kodhast.ui.components.AppSegmentedChoice
import se.kodhast.ui.components.AppTextField
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.DateField
import se.kodhast.ui.components.EmptyAction
import se.kodhast.ui.components.EmptyContent
import se.kodhast.ui.components.EntityEditScreen
import se.kodhast.ui.components.EntityListScreen
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.SelectField
import se.kodhast.ui.components.TopBarSize
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing
import se.kodhast.ui.theme.Tone

@Composable
fun TransactionFormScreen(
    formKey: TransactionFormKey,
    onClose: () -> Unit,
    onWatchFund: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TransactionFormViewModel = hiltViewModel<TransactionFormViewModel, TransactionFormViewModel.Factory> { it.create(formKey) }
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    TransactionFormContent(
        state = state,
        events = viewModel.events,
        onClose = onClose,
        onWatchFund = onWatchFund,
        onFundSelect = { viewModel.onEvent(TransactionFormEvent.FundSelected(it)) },
        onTypeChange = { viewModel.onEvent(TransactionFormEvent.TypeChange(it)) },
        onDateChange = { viewModel.onEvent(TransactionFormEvent.DateChange(it)) },
        onSharesTextChange = { viewModel.onEvent(TransactionFormEvent.SharesTextChange(it)) },
        onPriceTextChange = { viewModel.onEvent(TransactionFormEvent.PriceTextChange(it)) },
        onFeeTextChange = { viewModel.onEvent(TransactionFormEvent.FeeTextChange(it)) },
        onSwitchSelect = { viewModel.onEvent(TransactionFormEvent.SwitchSelected(it)) },
        onSellAll = { viewModel.onEvent(TransactionFormEvent.SellAll) },
        onSave = { viewModel.onEvent(TransactionFormEvent.Save) },
        onRetry = { viewModel.onEvent(TransactionFormEvent.Retry) },
        modifier = modifier
    )
}

/** Formulärets rubrik (NAV-4, BYT-2, TRX-10): "Ny transaktion", "Säljet"/"Köpet" förifyllt, "Ändra sälj"/"Ändra köp" i ändringsläget. */
@StringRes
internal fun TransactionFormUiState.titleRes(): Int = when {
    editing && type == TransactionType.SALJ -> R.string.transaktionsform_title_edit_sale
    editing -> R.string.transaktionsform_title_edit_buy
    !prefilled -> R.string.transaktionsform_title
    type == TransactionType.SALJ -> R.string.transaktionsform_title_sale
    else -> R.string.transaktionsform_title_buy
}

/**
 * Tillståndsdriven, testbar del av [TransactionFormScreen] (NAV-4, BYT-2) — inget ViewModel/Hilt-beroende.
 * Ramen är android-ui:s `EntityEditScreen` (UI-15): liten topprad med rubriken och Spara ("Spara säljet"
 * förifyllt från Följ), "Släng ändringar?" vid bakåt med osparade ändringar, sparfel som snackbar,
 * läsfel med "Försök igen" ([onRetry]) och tillbaka efter lyckad sparning ([onClose]). Ramen lägger
 * 16 dp mellan fälten.
 *
 * Från Följ står förslaget överst och fond och typ är låsta; bytesväljaren ligger sist, med en
 * förklaring medan en fråga utan förval är obesvarad. Vid sälj står innehavet under antalet med
 * "Sälj alla andelar" ([onSellAll], TRX-5). Utan bevakade fonder visas i stället ett tomt läge med
 * "Bevaka en fond" ([onWatchFund], TRX-6).
 *
 * I ändringsläget (TRX-10) är fond och typ låsta, sparknappen heter "Spara ändringen" och
 * bytesväljaren visas inte. Hör transaktionen till ett byte står det överst, i samma kort som Följs
 * förslag, och datumet är låst med skälet under. Ett sälj som ändringen gör översålt sägs under antalet.
 */
@Composable
fun TransactionFormContent(
    state: TransactionFormUiState,
    events: EditorEvents,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onWatchFund: () -> Unit = {},
    onFundSelect: (Fund) -> Unit = {},
    onTypeChange: (TransactionType) -> Unit = {},
    onDateChange: (LocalDate) -> Unit = {},
    onSharesTextChange: (String) -> Unit = {},
    onPriceTextChange: (String) -> Unit = {},
    onFeeTextChange: (String) -> Unit = {},
    onSwitchSelect: (SwitchOption) -> Unit = {},
    onSellAll: () -> Unit = {},
    onSave: () -> Unit = {},
    onRetry: () -> Unit = {}
) {
    val title = stringResource(state.titleRes())
    if (state.noFunds) {
        NoFunds(title, state.fundLookupFailed, onClose, onWatchFund, modifier)
        return
    }
    val editor = state.editor
    EntityEditScreen(
        title = title,
        state = editor,
        events = events,
        onSave = onSave,
        onClose = onClose,
        modifier = modifier,
        saveLabel = stringResource(state.saveLabelRes()),
        onRetry = onRetry,
        formError = if (state.linkFailed) stringResource(R.string.transaktionsform_link_failed) else null,
        horizontalMargin = Spacing.l
    ) {
        state.followIntro?.let { intro -> IntroCard(followIntroText(intro)) }
        if (state.linkedToSwitch) {
            IntroCard(stringResource(if (state.type == TransactionType.SALJ) R.string.transaktionsform_edit_linked_sale else R.string.transaktionsform_edit_linked_buy))
        }

        SelectField(
            label = stringResource(R.string.transaktionsform_fund_label),
            options = state.funds,
            selected = state.selectedFund,
            optionLabel = { it.name },
            onSelect = { fund -> fund?.let(onFundSelect) },
            enabled = !state.fundLocked,
            error = when {
                state.fundLookupFailed -> stringResource(R.string.transaktionsform_fund_not_found)
                else -> editor.errorFor(TRANSACTION_FUND)?.let { stringResource(it) }
            }
        )

        val types = TransactionType.entries
        val typeLabels = types.map { type -> stringResource(type.labelRes()) }
        if (state.typeLocked) {
            // Förifyllt från Följ (BYT-2): typen går inte att ändra, så den visas som ett låst fält – som fonden.
            SelectField(
                label = stringResource(R.string.transaktionsform_type_label),
                options = types,
                selected = state.type,
                optionLabel = { type -> typeLabels[types.indexOf(type)] },
                onSelect = {},
                enabled = false
            )
        } else {
            AppSegmentedChoice(
                options = typeLabels,
                selectedIndex = types.indexOf(state.type),
                onSelect = { onTypeChange(types[it]) }
            )
        }

        if (state.linkedToSwitch) {
            // Datumet styr bytet (TRX-10): visas som ett låst fält – som fonden – med skälet under.
            SelectField(
                label = stringResource(R.string.transaktionsform_date_label),
                options = listOf(state.date),
                selected = state.date,
                optionLabel = { DateFormat.display(it.toKotlinLocalDate()) },
                onSelect = {},
                supportingText = stringResource(R.string.transaktionsform_date_locked),
                enabled = false
            )
        } else {
            DateField(
                label = stringResource(R.string.transaktionsform_date_label),
                date = state.date.toKotlinLocalDate(),
                onDateChange = { onDateChange(it.toJavaLocalDate()) }
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                AppTextField(
                    value = state.sharesText,
                    onValueChange = onSharesTextChange,
                    label = stringResource(R.string.transaktionsform_shares_label),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    error = sharesErrorText(state),
                    modifier = Modifier.weight(1f)
                )
                val priceError = editor.errorFor(TRANSACTION_PRICE)
                AppTextField(
                    value = state.priceText,
                    onValueChange = onPriceTextChange,
                    label = stringResource(R.string.transaktionsform_price_label),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    error = priceError?.let { stringResource(it) },
                    modifier = Modifier.weight(1f)
                )
            }
            state.prefillAmountKr?.let { amount ->
                Text(
                    stringResource(R.string.format_transaktionsform_prefill_note, MoneyFormat.kr(amount)),
                    style = AppTheme.typography.itemSubtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            state.ownedShares?.let { owned -> OwnedSharesRow(owned, onSellAll) }
        }

        val feeError = editor.errorFor(TRANSACTION_FEE)
        AppTextField(
            value = state.feeText,
            onValueChange = onFeeTextChange,
            label = stringResource(R.string.transaktionsform_fee_label),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            error = feeError?.let { stringResource(it) }
        )

        state.switchField?.let { field ->
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                SwitchDecisionField(field = field, fundName = state.selectedFund?.name, onSelect = onSwitchSelect)
                if (state.blockedBySwitch) {
                    Text(
                        stringResource(R.string.transaktionsform_save_blocked),
                        style = AppTheme.typography.itemSubtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** Sparknappen: "Spara säljet" förifyllt från Följ, "Spara ändringen" i ändringsläget (TRX-10), annars "Spara". */
@StringRes
private fun TransactionFormUiState.saveLabelRes(): Int = when {
    editing -> R.string.transaktionsform_save_edit
    prefilled && type == TransactionType.SALJ -> R.string.transaktionsform_save_sale
    else -> R.string.save
}

/** Infokortet överst: Följs förslag (BYT-2) eller bytet den ändrade transaktionen hör till (TRX-10). */
@Composable
private fun IntroCard(text: String) {
    AppCard(tone = Tone.Filled, modifier = Modifier.fillMaxWidth()) {
        Text(text, style = AppTheme.typography.body)
    }
}

/**
 * Felet under antalet; ett sälj som ändringen gör översålt (TRX-10) med säljets dag och hur många
 * andelar det saknas.
 */
@Composable
private fun sharesErrorText(state: TransactionFormUiState): String? {
    val error = state.editor.errorFor(TRANSACTION_SHARES) ?: return null
    val negative = state.negativeHolding
    return when {
        error != R.string.format_transaktionsform_error_negative_holding -> stringResource(error)
        negative != null -> stringResource(error, SwedishDateFormat.dayMonthYear(LocalDate.ofEpochDay(negative.epochDay)), SwedishNumberFormat.formatShares(negative.overshootShares))
        else -> stringResource(R.string.transaktionsform_error_oversell)
    }
}

/** Innehavet vid sälj och "Sälj alla andelar" (TRX-5); utan andelar finns inget att sälja och ingen knapp. */
@Composable
private fun OwnedSharesRow(owned: Double, onSellAll: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            stringResource(R.string.format_transaktionsform_owned, SwedishNumberFormat.formatShares(owned)),
            style = MonoAmountStyle.merge(AppTheme.typography.itemSubtitle),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        if (owned > 0.0) {
            AppButton(stringResource(R.string.transaktionsform_sell_all), onSellAll, variant = ButtonVariant.Outlined)
        }
    }
}

/**
 * Inga bevakade fonder att välja bland (TRX-6): listramens tomma läge med liten topprad och bakåt, utan Spara –
 * det finns inget att spara – och vägen till fondsök.
 */
@Composable
private fun NoFunds(title: String, fundLookupFailed: Boolean, onClose: () -> Unit, onWatchFund: () -> Unit, modifier: Modifier = Modifier) {
    EntityListScreen<Unit>(
        title = title,
        state = ListUiState.Empty,
        empty = EmptyContent(
            icon = UiR.drawable.ic_search,
            title = stringResource(R.string.transaktionsform_no_funds_title),
            message = stringResource(if (fundLookupFailed) R.string.transaktionsform_fund_not_found_no_funds else R.string.transaktionsform_no_funds_body),
            actions = listOf(EmptyAction(stringResource(R.string.transaktionsform_watch_fund), onWatchFund))
        ),
        add = null,
        key = { it },
        modifier = modifier,
        onBack = onClose,
        topBarSize = TopBarSize.Small
    ) {}
}

@Composable
private fun followIntroText(intro: FollowIntro): String {
    val amount = intro.amountKr ?: return stringResource(R.string.format_transaktionsform_follow_no_amount, intro.buyFundName)
    return when (val planIndex = intro.planIndex) {
        null -> stringResource(R.string.format_transaktionsform_follow_cheaper, MoneyFormat.kr(amount), intro.buyFundName)
        else -> stringResource(R.string.format_transaktionsform_follow_plan, planIndex + 1, MoneyFormat.kr(amount), intro.buyFundName)
    }
}
