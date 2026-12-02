package se.kodhast.fonder.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.PortfolioTotalCalc
import se.kodhast.fonder.domain.usecase.ResultHeadline
import se.kodhast.fonder.ui.theme.MonoAmountStyle
import se.kodhast.fonder.ui.theme.ReturnColors
import se.kodhast.ui.components.AppCard
import se.kodhast.ui.components.Foldout
import se.kodhast.ui.components.SectionCard
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing

/**
 * Portföljens totalkort (HEM-1/POR-3) — **en** komponent för Översikt och Innehav (regel 4, skill
 * `shared-ui-components`); tar primitiver och [PortfolioTotalCalc.Result], inte en skärms tillstånd.
 *
 * Raderna har vardagliga namn med facktermen dämpad under (Mats beslut 2026-12-02): **Totalt sedan start**
 * (totalresultatet: realiserat + orealiserat − avgifter, kr + %), **Per år i snitt** · *pengaviktad* (XIRR)
 * och **Om du sålde i dag** · *orealiserat* (på de andelar som finns kvar).
 *
 * Två lägen:
 * - **Värdeläget** (standard, Innehav): rubriken "Totalt värde", värdet stort, de tre raderna, "Värde per
 *   <datum>" (POR-7) och den utfällbara förklaringen "Vad räknas in?".
 * - **Resultatläget** ([resultHeadline], Översikt, mockup steg 3): utan rubrik "Du har tjänat"/"Du har tappat",
 *   resultatet stort i vinst- eller förlustfärgen utan tecken, "Dina fonder är värda V. Du har satt in I."
 *   ([ResultHeadline] – talen går ihop), "Värde per <datum>" och raden **Mer om resultatet**, som fäller ut
 *   de tre raderna, [afterTotalResult], [footer] och vad som räknas in.
 *
 * Årsavkastningen visas först när portföljen är minst ett år gammal ([PortfolioTotalCalc.ANNUALIZE_MIN_DAYS])
 * — dessförinnan "Visas efter ett år", aldrig en årstakt extrapolerad ur några månader.
 *
 * Saknar **alla** innehav kurs visas nettoinvesterat och "Kurs saknas ännu" i stället för ett felaktigt värde
 * (POR-3) — [gainLossFraction] är då null. Saknar bara **något** innehav kurs räknas orealiserat på de kända,
 * men totalresultat och årsavkastning visar "Kurs saknas ännu" ([total] är partiell). I båda fallen visar
 * även resultatläget värdeläget: inget påhittat resultat.
 *
 * @param gainLoss orealiserat resultat på kvarvarande andelar ([se.kodhast.fonder.domain.usecase.PortfolioCalc.totalGainLoss]).
 * @param total totalresultat och pengaviktad avkastning över alla transaktioner, även helt sålda fonder.
 * @param resultHeadline resultatläget (Översikt). False = värdeläget, som förut.
 * @param afterTotalResult rader efter totalresultatet — Översiktens schablonskatt i ISK/KF (HEM-16, en
 *   [ApproxTaxRow]); i resultatläget efter de tre raderna i det utfällda. Null = inga.
 * @param footer rader längst ned i kortet (i resultatläget i det utfällda) — schablonskattens förklaring (HEM-16).
 */
@Composable
fun TotalCard(
    totalValue: Double,
    totalInvested: Double,
    gainLoss: Double,
    gainLossFraction: Double?,
    total: PortfolioTotalCalc.Result,
    navEpochDay: Long?,
    modifier: Modifier = Modifier,
    resultHeadline: Boolean = false,
    afterTotalResult: (@Composable ColumnScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null
) {
    val headline = if (resultHeadline && gainLossFraction != null) ResultHeadline.of(totalValue, total) else null
    if (headline != null) {
        ResultCard(headline, gainLoss, gainLossFraction!!, total, navEpochDay, afterTotalResult, footer, modifier)
        return
    }
    SectionCard(title = stringResource(R.string.portfolj_total_value), modifier = modifier.fillMaxWidth()) {
        if (gainLossFraction != null) {
            Text(MoneyFormat.kr(totalValue), style = MonoAmountStyle.merge(AppTheme.typography.bigNumber))
            TotalRow(total, total.totalGainKr, Modifier.padding(top = Spacing.xs))
            afterTotalResult?.invoke(this)
            AnnualRow(total)
            UnrealizedRow(gainLoss, gainLossFraction)
            ValueAsOfRow(navEpochDay = navEpochDay, modifier = Modifier.padding(top = 2.dp))
            ExpandableInfoRow(explanation = stringResource(R.string.total_explain)) {
                Text(
                    stringResource(R.string.total_what_counts),
                    style = AppTheme.typography.itemSubtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Text(MoneyFormat.kr(totalInvested), style = MonoAmountStyle.merge(AppTheme.typography.bigNumber))
            Text(
                stringResource(R.string.portfolj_price_missing),
                style = AppTheme.typography.itemSubtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        footer?.invoke(this)
    }
}

/** Resultatläget (HEM-1, mockup steg 3): resultatet i ord och tal, värdet och det insatta, resten utfällbart. */
@Composable
private fun ResultCard(
    headline: ResultHeadline,
    gainLoss: Double,
    gainLossFraction: Double,
    total: PortfolioTotalCalc.Result,
    navEpochDay: Long?,
    afterTotalResult: (@Composable ColumnScope.() -> Unit)?,
    footer: (@Composable ColumnScope.() -> Unit)?,
    modifier: Modifier = Modifier
) {
    AppCard(modifier = modifier.fillMaxWidth()) {
        // Etikett och belopp läses som en nod, så att riktningen ("tjänat"/"tappat") aldrig skiljs från beloppet (UI-3).
        Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
            Text(
                stringResource(if (headline.isLoss) R.string.total_headline_loss else R.string.total_headline_gain),
                style = AppTheme.typography.itemTitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Utan tecken: orden säger riktningen, färgen förstärker (UI-3).
            Text(
                MoneyFormat.kr(abs(headline.gainKr)),
                style = MonoAmountStyle.merge(AppTheme.typography.bigNumber),
                color = ReturnColors.forAmount(headline.gainKr)
            )
        }
        val value = MoneyFormat.kr(headline.valueKr)
        Text(
            headline.depositedKr?.let { stringResource(R.string.format_total_headline_value_deposited, value, MoneyFormat.kr(it)) }
                ?: stringResource(R.string.format_total_headline_value, value),
            style = MonoAmountStyle.merge(AppTheme.typography.body),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ValueAsOfRow(navEpochDay = navEpochDay, modifier = Modifier.padding(top = Spacing.xs))
        Foldout(title = stringResource(R.string.total_more), contentSpacing = Spacing.xs) {
            TotalRow(total, headline.gainKr)
            AnnualRow(total)
            UnrealizedRow(gainLoss, gainLossFraction)
            afterTotalResult?.invoke(this)
            footer?.invoke(this)
            Text(
                stringResource(R.string.total_what_counts_short),
                style = AppTheme.typography.itemSubtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.xs)
            )
        }
    }
}

/** "Totalt sedan start" – totalresultatet i kr och %; "Kurs saknas ännu" när ett innehav saknar kurs. */
@Composable
private fun TotalRow(total: PortfolioTotalCalc.Result, amount: Double?, modifier: Modifier = Modifier) {
    PeriodRow(
        label = stringResource(R.string.total_result),
        amount = amount,
        fraction = total.totalGainFraction,
        modifier = modifier,
        insufficientText = if (total.partial) stringResource(R.string.portfolj_price_missing) else null
    )
}

/** "Per år i snitt" med facktermen "pengaviktad" dämpad under. */
@Composable
private fun AnnualRow(total: PortfolioTotalCalc.Result) {
    PeriodRow(
        label = stringResource(R.string.total_money_weighted_return),
        amount = null,
        fraction = total.moneyWeightedAnnualReturn,
        insufficientText = when {
            total.partial -> stringResource(R.string.portfolj_price_missing)
            total.youngerThanYear -> stringResource(R.string.total_shown_after_a_year)
            else -> null
        },
        supportingLabel = stringResource(R.string.total_money_weighted_term)
    )
}

/** "Om du sålde i dag" med facktermen "orealiserat" dämpad under – underordnad rad, utan vinst/förlust-färg. */
@Composable
private fun UnrealizedRow(gainLoss: Double, gainLossFraction: Double) {
    PeriodRow(
        label = stringResource(R.string.total_unrealized),
        amount = gainLoss,
        fraction = gainLossFraction,
        muted = true,
        supportingLabel = stringResource(R.string.total_unrealized_term)
    )
}
