package se.kodhast.fonder.ui.malportfolj

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import kotlin.math.abs
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.model.Holding
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.MoveProgressCalc
import se.kodhast.fonder.domain.usecase.NewMoneyCalc
import se.kodhast.fonder.domain.usecase.RiskSummary
import se.kodhast.fonder.domain.usecase.SwedishDateFormat
import se.kodhast.fonder.domain.usecase.TargetMember
import se.kodhast.fonder.domain.usecase.TargetSide
import se.kodhast.fonder.ui.components.EtfBadge
import se.kodhast.fonder.ui.components.PeriodRow
import se.kodhast.fonder.ui.components.RiskCard
import se.kodhast.fonder.ui.components.RiskCardSubject
import se.kodhast.fonder.ui.components.TargetShareBar
import se.kodhast.fonder.ui.components.copyableFundName
import se.kodhast.fonder.ui.theme.Copper
import se.kodhast.fonder.ui.theme.MonoAmountStyle
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.AppDivider
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.EmptyAction
import se.kodhast.ui.components.EmptyState
import se.kodhast.ui.components.EntityDetailScreen
import se.kodhast.ui.components.InfoPill
import se.kodhast.ui.components.ItemRow
import se.kodhast.ui.components.ItemRowText
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.SectionCard
import se.kodhast.ui.components.ShareBar
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing
import se.kodhast.ui.theme.Tone

@Composable
fun MalportfoljScreen(
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onNewMoney: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenRiskProfile: () -> Unit = {},
    viewModel: MalportfoljViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    MalportfoljContent(
        state = state,
        onBack = onBack,
        onEdit = onEdit,
        onNewMoney = onNewMoney,
        onOpenRiskProfile = onOpenRiskProfile,
        onRetry = { viewModel.onEvent(MalportfoljEvent.Retry) },
        onKeepOutsideTarget = { fundId, kept -> viewModel.onEvent(MalportfoljEvent.KeepOutsideTarget(fundId, kept)) },
        modifier = modifier
    )
}

/**
 * Tillståndsdriven, testbar del av [MalportfoljScreen] (SET-12, HEM-18) på android-ui:s detaljram:
 * liten topprad med "Målportfölj" och **Ändra**, ramens laddning och läsfel med "Försök igen" (NFR-6).
 * Per fond i målet namnet (och ETF-märket), stapeln nu med målstreck och avvikelsen i kronor; en fond som
 * tagits bort ur appen sägs ut men räknas inte. Under det kortet **Flytten** (HEM-19) när något är kvar att
 * sälja eller på väg – innehaven utanför målet står där som kvar att sälja. Utan mål ett tomt läge som
 * öppnar Ändra; finns ingen av målets fonder kvar ett tomt läge som öppnar Ändra andelar. Utan något
 * investerat i målets fonder visas bara målet per fond, ingen avvikelse.
 */
@Composable
fun MalportfoljContent(
    state: MalportfoljUiState,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    onEdit: () -> Unit = {},
    onNewMoney: () -> Unit = {},
    onOpenRiskProfile: () -> Unit = {},
    onRetry: () -> Unit = {},
    onKeepOutsideTarget: (fundId: String, kept: Boolean) -> Unit = { _, _ -> }
) {
    val hasTarget = (state.view as? DetailUiState.Content)?.value?.hasTarget == true
    EntityDetailScreen(
        state = state.view,
        header = null,
        onBack = onBack,
        modifier = modifier,
        title = stringResource(R.string.malportfolj_title),
        onRetry = onRetry,
        actions = {
            if (hasTarget) AppButton(text = stringResource(R.string.malportfolj_change), onClick = onEdit, variant = ButtonVariant.Text, compact = true)
        }
    ) { view ->
        if (view.snapshot.noFundsLeft) {
            TargetNoFundsLeftState(onEdit = onEdit)
        } else if (view.hasTarget) {
            TargetBody(view, onNewMoney, onOpenRiskProfile, onKeepOutsideTarget)
        } else {
            EmptyState(
                icon = UiR.drawable.ic_chart,
                title = stringResource(R.string.malportfolj_empty_title),
                message = stringResource(R.string.malportfolj_empty_body),
                actions = listOf(EmptyAction(stringResource(R.string.malportfolj_empty_action), onEdit, UiR.drawable.ic_edit))
            )
        }
    }
}

@Composable
private fun ColumnScope.TargetBody(
    view: TargetPortfolioView,
    onNewMoney: () -> Unit,
    onOpenRiskProfile: () -> Unit,
    onKeepOutsideTarget: (fundId: String, kept: Boolean) -> Unit
) {
    val snapshot = view.snapshot
    SectionCard(title = stringResource(R.string.malportfolj_card_title), modifier = Modifier.fillMaxWidth()) {
        when (val status = view.status) {
            is NewMoneyCalc.Status -> snapshot.members.forEachIndexed { index, member ->
                if (index > 0) AppDivider()
                // Inget investerat än (S = 0): ingen avvikelse – "På målet" på varje rad vore fel; stapeln visar målet.
                TargetFundRow(
                    member,
                    status.rows.firstOrNull { it.fundId == member.fund.fundId }?.takeIf { status.totalValueKr > 0.0 },
                    outOfBand = view.isOutOfBand(member.fund.fundId)
                )
            }

            is NewMoneyCalc.MissingPrice -> {
                Text(
                    stringResource(R.string.format_target_missing_price, status.fundIds.mapNotNull(snapshot::nameOf).joinToString()),
                    style = AppTheme.typography.body
                )
                snapshot.members.forEach { member ->
                    ItemRow(
                        title = member.fund.name,
                        subtitle = stringResource(R.string.format_malportfolj_target, MoneyFormat.percent(member.targetWeight))
                    )
                }
            }

            null -> Unit
        }
        snapshot.removedFundIds.forEach { fundId ->
            val weight = snapshot.target?.weights?.firstOrNull { it.fundId == fundId }?.weight ?: 0.0
            AppDivider()
            ItemRow(
                title = stringResource(R.string.malportfolj_removed_fund),
                subtitle = stringResource(R.string.format_malportfolj_removed_body, MoneyFormat.percent(weight))
            )
        }
    }
    // Utanför bandet (ANA-17) säger texten inte längre att inget behöver säljas – Beslut har rådet.
    val outside = view.rebalance?.outOfBand?.firstOrNull()
    ItemRowText(
        title = null,
        subtitle = if (outside == null) {
            stringResource(R.string.malportfolj_explain)
        } else {
            stringResource(R.string.format_malportfolj_explain_out_of_band, outside.fundName, MoneyFormat.percentRange(outside.bandLow, outside.bandHigh))
        }
    )

    view.move?.takeIf { view.showMove }?.let { move ->
        MoveCard(move, onKeep = { onKeepOutsideTarget(it, true) })
        ItemRowText(title = null, subtitle = stringResource(R.string.move_explain))
    }

    // Innehav utanför målet som behålls (issue #356): eget kort, även när flytten är klar, med "Sälj ändå" som ångrar.
    view.move?.kept?.takeIf { it.isNotEmpty() }?.let { kept ->
        SectionCard(title = stringResource(R.string.move_kept_title), modifier = Modifier.fillMaxWidth()) {
            kept.forEachIndexed { index, holding ->
                if (index > 0) AppDivider()
                OutsideTargetRow(holding, action = stringResource(R.string.move_sell_anyway), onAction = { onKeepOutsideTarget(holding.fund.fundId, false) })
            }
        }
        ItemRowText(title = null, subtitle = stringResource(R.string.move_kept_explain))
    }

    // Målet mot riskprofilen (HEM-20): riskkortet med målet i stället för innehaven – en upplysning, inget förslag.
    view.targetRisk?.let { review ->
        RiskCard(
            risk = RiskSummary(review.riskProfile, review.result.effect),
            subject = RiskCardSubject.TARGET,
            unknownWeight = review.result.unknownWeight,
            footer = {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    AppButton(text = stringResource(R.string.target_risk_change_profile), onClick = onOpenRiskProfile, variant = ButtonVariant.Text)
                }
            }
        )
    }

    AppButton(
        text = stringResource(R.string.malportfolj_new_money),
        onClick = onNewMoney,
        variant = ButtonVariant.Primary,
        modifier = Modifier.fillMaxWidth()
    )
}

/**
 * Kortet **Flytten** (HEM-19): andelen flyttat i hela procent med stapeln (andelen saknas när inget har
 * kurs), beloppen flyttat, kvar att sälja och – bara när något är sålt men inte köpt för – på väg med en
 * mening per sålt byte, en fond utan kurs nämnd, och sist innehaven som är kvar att sälja med sina värden.
 */
@Composable
private fun MoveCard(move: MoveProgressCalc.Result, onKeep: (fundId: String) -> Unit) {
    SectionCard(title = stringResource(R.string.move_title), modifier = Modifier.fillMaxWidth()) {
        val movedLabel = stringResource(R.string.move_moved)
        val percent = move.movedPercent
        if (percent != null) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
            ) {
                Text(
                    MoneyFormat.percentWhole(percent / 100.0),
                    style = MonoAmountStyle.merge(AppTheme.typography.bigNumber),
                    modifier = Modifier.alignByBaseline()
                )
                Text(stringResource(R.string.move_moved_caption), style = AppTheme.typography.itemSubtitle, modifier = Modifier.alignByBaseline())
            }
            ShareBar(label = movedLabel, fraction = percent / 100f, value = MoneyFormat.kr(move.movedKr))
        } else {
            PeriodRow(label = movedLabel, amount = null, fraction = null, valueText = MoneyFormat.kr(move.movedKr))
        }
        PeriodRow(label = stringResource(R.string.move_left), amount = null, fraction = null, valueText = MoneyFormat.kr(move.leftKr))
        if (move.onTheWay.isNotEmpty()) {
            PeriodRow(label = stringResource(R.string.move_on_the_way), amount = null, fraction = null, valueText = MoneyFormat.kr(move.onTheWayKr))
            move.onTheWay.forEach { sold ->
                Text(
                    stringResource(
                        R.string.format_move_on_the_way_body,
                        sold.fundName,
                        MoneyFormat.kr(sold.amountKr),
                        SwedishDateFormat.dayMonthLong(LocalDate.ofEpochDay(sold.soldAtEpochDay))
                    ),
                    style = AppTheme.typography.itemSubtitle
                )
            }
        }
        if (move.missingPriceFundNames.isNotEmpty()) {
            Text(
                stringResource(R.string.format_move_missing_price, move.missingPriceFundNames.joinToString()),
                style = AppTheme.typography.itemSubtitle
            )
        }
        if (move.left.isNotEmpty()) {
            AppDivider()
            Text(stringResource(R.string.move_left), style = AppTheme.typography.itemTitle, modifier = Modifier.semantics { heading() })
            move.left.forEach { holding ->
                OutsideTargetRow(holding, action = stringResource(R.string.move_keep), onAction = { onKeep(holding.fund.fundId) })
            }
        }
    }
}

/**
 * Ett innehav utanför målet med sitt värde och en textknapp – **Behåll** i Flytten, **Sälj ändå** bland de behållna
 * (issue #356). Värdet uteblir när kursen saknas.
 */
@Composable
private fun OutsideTargetRow(holding: Holding, action: String, onAction: () -> Unit) {
    ItemRow(
        title = holding.fund.name,
        modifier = Modifier.semantics(mergeDescendants = true) {}.copyableFundName(holding.fund.name),
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
                holding.currentValue?.let { value -> Text(MoneyFormat.kr(value), style = MonoAmountStyle.merge(AppTheme.typography.body)) }
                AppButton(text = action, onClick = onAction, variant = ButtonVariant.Text, compact = true)
            }
        }
    )
}

/**
 * En fond mot sitt mål (HEM-18): namnet med ETF-märket, stapeln "Nu" med målstreck ([TargetShareBar]) och
 * avvikelsen i kronor – läses i ett svep. [outOfBand]: fonden ligger utanför sitt band (ANA-17) – märket
 * "Utanför bandet" och stapeln i koppar.
 */
@Composable
private fun TargetFundRow(member: TargetMember, row: NewMoneyCalc.StatusRow?, outOfBand: Boolean = false) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.copyableFundName(member.fund.name)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            Text(member.fund.name, style = AppTheme.typography.itemTitle, modifier = Modifier.weight(1f, fill = false))
            if (member.fund.instrumentType == InstrumentType.ETF) EtfBadge()
            if (outOfBand) InfoPill(text = stringResource(R.string.rebalance_out_of_band), tone = Tone.Copper)
        }
        TargetShareBar(
            label = stringResource(R.string.malportfolj_bar_label),
            fraction = row?.currentWeight ?: 0.0,
            target = member.targetWeight,
            emphasized = outOfBand
        )
        row?.let {
            Text(
                deviationText(it.deviationKr),
                style = MonoAmountStyle.merge(AppTheme.typography.body),
                textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Målets fonder finns inte längre i appen (SET-12): tomt läge med vägen till Ändra andelar – delat av
 * Målportfölj och Nya pengar.
 */
@Composable
internal fun TargetNoFundsLeftState(onEdit: () -> Unit) {
    EmptyState(
        icon = UiR.drawable.ic_chart,
        title = stringResource(R.string.target_no_funds_title),
        message = stringResource(R.string.target_no_funds_body),
        actions = listOf(EmptyAction(stringResource(R.string.target_no_funds_action), onEdit, UiR.drawable.ic_edit))
    )
}

/** "10 580,00 kr över", "2 090,00 kr under" eller "På målet" – Målportfölj och Beslut (HEM-18, NAV-9). */
@Composable
fun deviationText(deviationKr: Double): String = when (TargetSide.of(deviationKr)) {
    TargetSide.OVER -> stringResource(R.string.format_target_over, MoneyFormat.kr(abs(deviationKr)))
    TargetSide.UNDER -> stringResource(R.string.format_target_under, MoneyFormat.kr(abs(deviationKr)))
    TargetSide.ON -> stringResource(R.string.target_on_target)
}
