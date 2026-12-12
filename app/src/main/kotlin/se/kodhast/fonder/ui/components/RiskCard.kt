package se.kodhast.fonder.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.PortfolioRiskCalc
import se.kodhast.fonder.domain.usecase.RiskSummary
import se.kodhast.fonder.domain.usecase.SwitchEffectCalc
import se.kodhast.ui.components.SectionCard
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing

/**
 * Riskkortet (HEM-7, issue #238, mockup C2) — delat av Översikt och Beslut (issue #240, regel 4):
 * en [SectionCard] med läget i en mening, en stapel per risknivå med **målstreck** ([TargetShareBar]) och hur
 * mycket bytesplanen flyttar. Bara nivåer som finns i målet eller innehavet visas. En nivå med minst
 * 5 procentenheter för mycket ritas i koppar med målstrecket i blått, de andra tvärtom — samma gräns
 * som planen säljer vid.
 *
 * @param portfolioRisk Översiktens snittrader: det värdeviktade snittet
 *   ([SwitchEffectCalc.Result.weightedTargetLevel] mot innehavens
 *   [PortfolioRiskCalc.Result.weightedAverageRisk], utan likviden på väg) med sitt förbehåll — en
 *   enda skalär kan inte skilja en 50/50-mix av nivå 1 och 6 från 100 % nivå 3,5, se
 *   [PortfolioRiskCalc]s precisionsanmärkning. Null = inga snittrader (Beslut, där staplarna och
 *   råden räcker).
 * @param goal målets namn ("Balanserad tillväxt") — inleder skalförklaringen med "Ditt mål är …".
 *   Null = bara skalförklaringen, som på Översikt.
 * @param footer något under kortets innehåll, t.ex. Besluts "Ändra mål".
 * @param subject vad kortet jämför med riskprofilen: innehaven (förval) eller målportföljen ([RiskCardSubject.TARGET],
 *   HEM-20, #352 C) – då heter kortet "Målet mot riskprofilen", strecket är profilen och meningen står bara när en
 *   nivå avviker.
 * @param unknownWeight målets andel (0–1) som saknar känd risknivå och inte räknas in – sägs under staplarna med
 *   [RiskCardSubject.TARGET]. Har ingen fond i målet känd nivå ritas inga staplar, bara den meningen.
 */
@Composable
fun RiskCard(
    risk: RiskSummary,
    modifier: Modifier = Modifier,
    portfolioRisk: PortfolioRiskCalc.Result? = null,
    goal: String? = null,
    subject: RiskCardSubject = RiskCardSubject.HOLDINGS,
    unknownWeight: Double = 0.0,
    footer: (@Composable () -> Unit)? = null
) {
    val effect = risk.effect
    val target = subject == RiskCardSubject.TARGET
    SectionCard(title = stringResource(if (target) R.string.target_risk_title else R.string.hem_risk_title), modifier = modifier.fillMaxWidth()) {
        effect.direction?.let { direction -> subject.headlineRes(direction) }?.let { headline ->
            Text(stringResource(headline), style = AppTheme.typography.itemTitle)
        }
        val scale = stringResource(if (target) R.string.target_risk_scale else R.string.hem_risk_scale)
        Text(
            goal?.let { stringResource(R.string.format_risk_card_goal, it) + " " + scale } ?: scale,
            style = AppTheme.typography.itemSubtitle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Spacing.xs, bottom = Spacing.xs)
        )
        // Utan någon känd nivå i målet vore varje stapel "0,0 %" – då står bara meningen om den okända andelen.
        if (!target || effect.direction != null) {
            effect.levels.forEach { level ->
                TargetShareBar(
                    label = stringResource(R.string.format_hem_risk_level, level.level),
                    fraction = level.actualFraction,
                    target = level.targetFraction,
                    emphasized = level.isOverweight,
                    targetName = if (target) stringResource(R.string.target_risk_profile_mark) else null
                )
            }
        }
        if (target && unknownWeight > 0.0) {
            Text(
                stringResource(R.string.format_target_risk_unknown, MoneyFormat.percent(unknownWeight)),
                style = AppTheme.typography.itemSubtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.xs)
            )
        }
        val toMove = effect.totalToMoveKr
        if (toMove != null && effect.direction != SwitchEffectCalc.Direction.IN_LINE) {
            // "Så är du framme" bara när planen faktiskt når målet — den kan sluta före (högst tre byten,
            // ingen köpbar kandidat, räknad mot gårdagens kurser).
            val moveRes = if (effect.reachesTargetAfterPlan == true) R.string.format_hem_risk_move else R.string.format_hem_risk_move_partial
            Text(
                stringResource(moveRes, MoneyFormat.krWhole(toMove)),
                style = AppTheme.typography.body,
                modifier = Modifier.padding(top = Spacing.xs)
            )
        }
        portfolioRisk?.let { AverageRows(effect, it) }
        footer?.invoke()
    }
}

@Composable
private fun AverageRows(effect: SwitchEffectCalc.Result, portfolioRisk: PortfolioRiskCalc.Result) = Column {
    PeriodRow(
        label = stringResource(R.string.hem_risk_target_label),
        amount = null,
        fraction = null,
        valueText = MoneyFormat.decimal(effect.weightedTargetLevel),
        modifier = Modifier.padding(top = Spacing.l)
    )
    PeriodRow(
        label = stringResource(R.string.hem_risk_actual_label),
        amount = null,
        fraction = null,
        // Innehaven själva, utan likviden på väg — det är vad etiketten och förklaringen säger.
        valueText = portfolioRisk.weightedAverageRisk?.let { MoneyFormat.decimal(it) },
        modifier = Modifier.padding(top = Spacing.xs)
    )
    Text(
        stringResource(R.string.hem_risk_explain),
        style = AppTheme.typography.itemSubtitle,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = Spacing.xs)
    )
    if (portfolioRisk.excludedCount > 0) {
        Text(
            stringResource(R.string.format_hem_risk_excluded, portfolioRisk.excludedCount),
            style = AppTheme.typography.itemSubtitle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Spacing.xs)
        )
    }
}

/** Vad [RiskCard] jämför med riskprofilen. */
enum class RiskCardSubject {
    /** Innehaven (HEM-7). */
    HOLDINGS,

    /** Målportföljen (HEM-20): riskprofilen granskar målet. */
    TARGET;

    /** Meningen för läget – för målet bara när en nivå avviker (null i linje), så att kortet inte uppmanar till något. */
    fun headlineRes(direction: SwitchEffectCalc.Direction): Int? = when (this) {
        HOLDINGS -> when (direction) {
            SwitchEffectCalc.Direction.TOO_MUCH_RISK -> R.string.hem_risk_direction_too_much
            SwitchEffectCalc.Direction.TOO_LITTLE_RISK -> R.string.hem_risk_direction_too_little
            SwitchEffectCalc.Direction.MIXED -> R.string.hem_risk_direction_mixed
            SwitchEffectCalc.Direction.IN_LINE -> R.string.hem_risk_direction_in_line
        }

        TARGET -> when (direction) {
            SwitchEffectCalc.Direction.TOO_MUCH_RISK -> R.string.target_risk_too_much
            SwitchEffectCalc.Direction.TOO_LITTLE_RISK -> R.string.target_risk_too_little
            SwitchEffectCalc.Direction.MIXED -> R.string.target_risk_mixed
            SwitchEffectCalc.Direction.IN_LINE -> null
        }
    }
}
