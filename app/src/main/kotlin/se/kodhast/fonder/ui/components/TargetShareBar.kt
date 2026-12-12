package se.kodhast.fonder.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import se.kodhast.fonder.R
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
 * @param targetName vad strecket är när det inte är ett mål – "profil" i Målet mot riskprofilen (HEM-20): då står
 *   "70,0 % · profil 50,0 %" och läses så. Null = "mål".
 * @param emphasized ritar stapeln i koppar och strecket i blått – riskkortets nivå som ligger för högt
 *   (planen säljer där). Standard är blå stapel med kopparstreck.
 */
@Composable
fun TargetShareBar(
    label: String,
    fraction: Double,
    target: Double,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    targetName: String? = null
) {
    ShareBar(
        label = label,
        fraction = fraction.toFloat(),
        // android-ui:s text säger alltid "mål"; ett annat namn på strecket skrivs i värdet, och strecket ritas ändå.
        value = targetName?.let { stringResource(R.string.format_share_named_target, MoneyFormat.percent(fraction), it, MoneyFormat.percent(target)) }
            ?: MoneyFormat.percent(fraction),
        modifier = modifier,
        target = target.toFloat(),
        targetValue = if (targetName == null) MoneyFormat.percent(target) else null,
        color = if (emphasized) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
        targetColor = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
    )
}
