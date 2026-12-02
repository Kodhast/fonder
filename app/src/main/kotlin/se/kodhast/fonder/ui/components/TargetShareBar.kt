package se.kodhast.fonder.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.ui.components.ShareBar

/**
 * En andel mot sitt mål: android-ui:s [ShareBar] med **målstreck**, andelarna i procent med en decimal
 * ("75,2 % · mål 70,0 %") – delad av riskkortets nivåer ([RiskCard], HEM-7) och Målportföljens fonder
 * (HEM-18), så att mål mot nuläge ser ut och läses likadant överallt (regel 4). Läses som en enhet:
 * "[label]: 75,2 %, mål 70,0 %".
 *
 * @param fraction andelen nu, 0..1.
 * @param target målet, 0..1.
 * @param emphasized ritar stapeln i koppar och strecket i blått – riskkortets nivå som ligger för högt
 *   (planen säljer där). Standard är blå stapel med kopparstreck.
 */
@Composable
fun TargetShareBar(
    label: String,
    fraction: Double,
    target: Double,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false
) {
    ShareBar(
        label = label,
        fraction = fraction.toFloat(),
        value = MoneyFormat.percent(fraction),
        modifier = modifier,
        target = target.toFloat(),
        targetValue = MoneyFormat.percent(target),
        color = if (emphasized) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
        targetColor = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
    )
}
