package se.kodhast.fonder.ui.malportfolj

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.NewMoneyAmount
import se.kodhast.fonder.domain.usecase.NewMoneyCalc
import se.kodhast.fonder.domain.usecase.TargetSide
import se.kodhast.fonder.ui.components.EtfBadge
import se.kodhast.fonder.ui.components.PeriodRow
import se.kodhast.fonder.ui.components.copyableFundName
import se.kodhast.fonder.ui.theme.MonoAmountStyle
import se.kodhast.ui.components.AppDivider
import se.kodhast.ui.components.AppTextField
import se.kodhast.ui.components.EmptyAction
import se.kodhast.ui.components.EmptyState
import se.kodhast.ui.components.EntityDetailScreen
import se.kodhast.ui.components.ItemRow
import se.kodhast.ui.components.ItemRowText
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.SectionCard
import se.kodhast.ui.theme.AppTheme

/** Testtaggen på beloppsfältet. */
const val NEW_MONEY_AMOUNT_TAG = "nya_pengar_amount"

@Composable
fun NyaPengarScreen(
    onBack: () -> Unit,
    onOpenTarget: () -> Unit,
    onEditTarget: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NyaPengarViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    NyaPengarContent(
        state = state,
        onBack = onBack,
        onOpenTarget = onOpenTarget,
        onEditTarget = onEditTarget,
        onAmountChange = { viewModel.onEvent(NyaPengarEvent.AmountChanged(it)) },
        onRetry = { viewModel.onEvent(NyaPengarEvent.Retry) },
        modifier = modifier
    )
}

/**
 * Tillståndsdriven, testbar del av [NyaPengarScreen] (ANA-16) på android-ui:s detaljram: beloppet, kortet
 * **Köp så här** (fond och belopp, för en ETF "ca" och antalet hela andelar), kortet **Fördelning efter
 * köpen** och att appen aldrig föreslår sälj – och vart en ETF-rest tog vägen. Utan mål ett tomt läge som
 * leder till Målportfölj; finns ingen av målets fonder kvar ett tomt läge som leder till Ändra andelar;
 * saknas en kurs sägs vilken fond det gäller.
 */
@Composable
fun NyaPengarContent(
    state: NyaPengarUiState,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    onOpenTarget: () -> Unit = {},
    onEditTarget: () -> Unit = {},
    onAmountChange: (String) -> Unit = {},
    onRetry: () -> Unit = {}
) {
    EntityDetailScreen(
        state = state.view,
        header = null,
        onBack = onBack,
        // Ramen har ingen egen imePadding: fältet och svaret ska synas ovanför tangentbordet.
        modifier = modifier.imePadding(),
        title = stringResource(R.string.nya_pengar_title),
        onRetry = onRetry
    ) { view ->
        if (!view.hasTarget) {
            EmptyState(
                icon = UiR.drawable.ic_chart,
                title = stringResource(R.string.malportfolj_empty_title),
                message = stringResource(R.string.nya_pengar_empty_body),
                actions = listOf(EmptyAction(stringResource(R.string.nya_pengar_empty_action), onOpenTarget))
            )
            return@EntityDetailScreen
        }
        if (view.noFundsLeft) {
            TargetNoFundsLeftState(onEdit = onEditTarget)
            return@EntityDetailScreen
        }
        AppTextField(
            value = view.amountText,
            onValueChange = onAmountChange,
            label = stringResource(R.string.nya_pengar_amount_label),
            suffix = stringResource(R.string.unit_kr),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            error = when (view.amount) {
                NewMoneyAmount.Parsed.Invalid -> stringResource(R.string.nya_pengar_amount_invalid)
                NewMoneyAmount.Parsed.TooLarge -> stringResource(R.string.format_nya_pengar_amount_too_large, MoneyFormat.kr(NewMoneyAmount.MAX_KR))
                else -> null
            },
            modifier = Modifier.fillMaxWidth().testTag(NEW_MONEY_AMOUNT_TAG)
        )
        val missing = view.missingPrice
        val allocation = view.allocation
        when {
            missing != null -> Text(
                stringResource(R.string.format_nya_pengar_missing_price, missing.fundIds.map(view::name).joinToString()),
                style = AppTheme.typography.body
            )

            allocation != null -> AllocationCards(view, allocation)

            view.amount == NewMoneyAmount.Parsed.Empty -> ItemRowText(title = null, subtitle = stringResource(R.string.nya_pengar_hint))
        }
    }
}

@Composable
private fun ColumnScope.AllocationCards(view: NewMoneyView, allocation: NewMoneyCalc.Allocation) {
    SectionCard(title = stringResource(R.string.nya_pengar_buy_title), modifier = Modifier.fillMaxWidth()) {
        view.buys.forEachIndexed { index, buy ->
            if (index > 0) AppDivider()
            BuyRow(view, buy)
        }
    }
    SectionCard(title = stringResource(R.string.nya_pengar_after_title), modifier = Modifier.fillMaxWidth()) {
        allocation.buys.forEach { buy ->
            PeriodRow(
                label = view.name(buy.fundId),
                amount = null,
                fraction = null,
                valueText = buy.weightAfter?.let { stringResource(R.string.format_nya_pengar_after, MoneyFormat.percent(it), MoneyFormat.percent(buy.targetWeight)) }
            )
        }
    }
    val recipient = allocation.redistributedToFundId
    val note = when {
        allocation.redistributedKr > 0.0 && recipient != null ->
            stringResource(R.string.format_nya_pengar_never_sell_redistributed, MoneyFormat.kr(allocation.redistributedKr), view.name(recipient))

        allocation.leftoverKr > 0.0 -> stringResource(R.string.format_nya_pengar_never_sell_leftover, MoneyFormat.kr(allocation.leftoverKr))

        else -> stringResource(R.string.nya_pengar_never_sell)
    }
    ItemRowText(title = null, subtitle = note)
}

/**
 * Ett köp: fonden (med ETF-märket) och beloppet; för en ETF "ca" och "2 andelar à 658,20 kr.", på den
 * fond som låg längst under målet "Ligger längst under målet." och på ett köp på 0 kr över målet "Ligger
 * över målet.". Läses i ett svep.
 */
@Composable
private fun BuyRow(view: NewMoneyView, buy: NewMoneyCalc.Buy) {
    val name = view.name(buy.fundId)
    val etf = view.funds[buy.fundId]?.instrumentType == InstrumentType.ETF
    val shares = buy.shares
    val price = view.sharePrices[buy.fundId]
    val notes = listOfNotNull(
        if (shares != null && shares > 0 && price != null) pluralStringResource(R.plurals.format_nya_pengar_shares, shares.toInt(), shares.toInt(), MoneyFormat.kr(price)) else null,
        when {
            buy.fundId == view.furthestBelowFundId -> stringResource(R.string.nya_pengar_furthest_below)
            buy.buyKr == 0.0 && TargetSide.of(buy.deviationBeforeKr) == TargetSide.OVER -> stringResource(R.string.nya_pengar_over_target)
            else -> null
        }
    )
    val amount = MoneyFormat.kr(buy.buyKr)
    ItemRow(
        title = name,
        modifier = Modifier.semantics(mergeDescendants = true) {}.copyableFundName(name),
        subtitle = notes.joinToString(" ").ifEmpty { null },
        below = if (etf) ({ EtfBadge() }) else null,
        trailing = {
            Text(
                if (etf && buy.buyKr > 0.0) stringResource(R.string.format_nya_pengar_approx, amount) else amount,
                style = MonoAmountStyle.merge(AppTheme.typography.body)
            )
        }
    )
}
