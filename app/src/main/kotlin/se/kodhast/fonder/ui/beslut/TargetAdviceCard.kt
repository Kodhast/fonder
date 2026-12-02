package se.kodhast.fonder.ui.beslut

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import se.kodhast.fonder.R
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.TargetAdvice
import se.kodhast.fonder.ui.components.PeriodRow
import se.kodhast.fonder.ui.malportfolj.deviationText
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.SectionCard
import se.kodhast.ui.theme.AppTheme

/**
 * Besluts kort **Mot målportföljen** (NAV-9, SET-12): vilken fond nästa insättning ska till – den som
 * ligger längst under målet – att inget behöver säljas, avvikelsen per fond i kronor och vägarna till
 * Nya pengar (ANA-16) och Målportfölj (HEM-18). Ligger ingen under målet säger kortet att portföljen
 * ligger på målet; saknas en kurs säger det vilken. Är inget investerat i målets fonder säger det att nästa
 * insättning fördelas enligt målet och visar målet per fond; finns ingen av målets fonder kvar leder det
 * till Ändra andelar i stället för till Nya pengar.
 *
 * @param secondaryAction kortets knapp i sekundär stil – när en såld rad väntar på köp och dess "Välj
 *   köpfond" är det brådskande (D-3: en primärknapp per skärm). Annars primär.
 */
@Composable
fun TargetAdviceCard(
    advice: TargetAdvice,
    onOpenNewMoney: () -> Unit,
    onOpenTargetPortfolio: () -> Unit,
    onEditTargetPortfolio: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryAction: Boolean = false
) {
    SectionCard(title = stringResource(R.string.beslut_target_title), modifier = modifier.fillMaxWidth()) {
        val next = advice.nextFundName
        when {
            advice.noFundsLeft -> AdviceText(R.string.target_no_funds_title, R.string.target_no_funds_body)

            advice.missingPriceFundNames.isNotEmpty() -> Text(
                stringResource(R.string.format_target_missing_price, advice.missingPriceFundNames.joinToString()),
                style = AppTheme.typography.body
            )

            advice.nothingInvested -> AdviceText(R.string.beslut_target_first_deposit, R.string.beslut_target_first_deposit_body)

            next != null -> AdviceText(stringResource(R.string.format_beslut_target_next, next), stringResource(R.string.beslut_target_next_body))

            else -> AdviceText(R.string.beslut_target_on_target, R.string.beslut_target_on_target_body)
        }
        advice.deviations.forEach { deviation ->
            PeriodRow(
                label = deviation.fundName,
                amount = null,
                fraction = null,
                // Inget investerat: bara målet – "På målet" på varje rad vore fel.
                valueText = if (advice.nothingInvested) {
                    stringResource(R.string.format_malportfolj_target, MoneyFormat.percent(deviation.targetWeight))
                } else {
                    deviationText(deviation.deviationKr)
                }
            )
        }
        AppButton(
            text = stringResource(if (advice.noFundsLeft) R.string.target_no_funds_action else R.string.malportfolj_new_money),
            onClick = if (advice.noFundsLeft) onEditTargetPortfolio else onOpenNewMoney,
            variant = if (secondaryAction) ButtonVariant.Outlined else ButtonVariant.Primary,
            modifier = Modifier.fillMaxWidth()
        )
        AppButton(
            text = stringResource(R.string.beslut_target_show),
            onClick = onOpenTargetPortfolio,
            variant = ButtonVariant.Text,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ColumnScope.AdviceText(@StringRes title: Int, @StringRes body: Int) = AdviceText(stringResource(title), stringResource(body))

/** Rådet i en mening och förklaringen under (NAV-9). */
@Composable
private fun ColumnScope.AdviceText(title: String, body: String) {
    Text(title, style = AppTheme.typography.itemTitle)
    Text(body, style = AppTheme.typography.itemSubtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
