package se.kodhast.fonder.ui.beslut

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import se.kodhast.fonder.R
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
 * ligger på målet; saknas en kurs säger det vilken.
 */
@Composable
fun TargetAdviceCard(
    advice: TargetAdvice,
    onOpenNewMoney: () -> Unit,
    onOpenTargetPortfolio: () -> Unit,
    modifier: Modifier = Modifier
) {
    SectionCard(title = stringResource(R.string.beslut_target_title), modifier = modifier.fillMaxWidth()) {
        val next = advice.nextFundName
        when {
            advice.missingPriceFundNames.isNotEmpty() -> Text(
                stringResource(R.string.format_target_missing_price, advice.missingPriceFundNames.joinToString()),
                style = AppTheme.typography.body
            )

            next != null -> {
                Text(stringResource(R.string.format_beslut_target_next, next), style = AppTheme.typography.itemTitle)
                Text(
                    stringResource(R.string.beslut_target_next_body),
                    style = AppTheme.typography.itemSubtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            else -> {
                Text(stringResource(R.string.beslut_target_on_target), style = AppTheme.typography.itemTitle)
                Text(
                    stringResource(R.string.beslut_target_on_target_body),
                    style = AppTheme.typography.itemSubtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        advice.deviations.forEach { deviation ->
            PeriodRow(label = deviation.fundName, amount = null, fraction = null, valueText = deviationText(deviation.deviationKr))
        }
        AppButton(
            text = stringResource(R.string.malportfolj_new_money),
            onClick = onOpenNewMoney,
            variant = ButtonVariant.Primary,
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
