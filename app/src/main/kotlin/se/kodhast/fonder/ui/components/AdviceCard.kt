package se.kodhast.fonder.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.AppCard
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing
import se.kodhast.ui.theme.Tone

/** Kortets knapp: [label] på knappen, [contentDescription] när knappen behöver mer sammanhang för skärmläsaren. */
data class AdviceAction(val label: String, val onClick: () -> Unit, val contentDescription: String? = null)

/**
 * Ett råd i ett tonat kort (HEM-13, mockup "Översikt" steg 3): en liten etikett ("Gör nu"), rubriken, en mening
 * och en knapp – och till vänster om knappen en textlänk vidare ("2 råd till i Beslut"). Utan knapp och med
 * [icon] blir det ett lugnt besked ("Gör ingenting" med en bock i vinsttonen).
 *
 * Ett android-ui-[AppCard] i [tone] (kopparen för något att göra, [se.kodhast.fonder.ui.theme.Gain] för lugnt);
 * tonen ger texten sin färg. Knappen är fylld – kortets enda fyllda knapp och det enda användaren behöver
 * göra; länken är en textknapp. Rubriken läses som rubrik.
 */
@Composable
fun AdviceCard(
    title: String,
    body: String,
    tone: Tone,
    modifier: Modifier = Modifier,
    label: String? = null,
    @DrawableRes icon: Int? = null,
    action: AdviceAction? = null,
    more: AdviceAction? = null
) {
    AppCard(modifier = modifier.fillMaxWidth(), tone = tone) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            icon?.let {
                Icon(painterResource(it), contentDescription = null, modifier = Modifier.size(28.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                label?.let {
                    Text(it.uppercase(Locale.forLanguageTag("sv")), style = AppTheme.typography.pill.copy(fontWeight = FontWeight.Bold))
                }
                Text(title, style = AppTheme.typography.sectionTitle, modifier = Modifier.semantics { heading() })
                Text(body, style = AppTheme.typography.body)
                if (action != null || more != null) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        more?.let { AppButton(text = it.label, onClick = it.onClick, variant = ButtonVariant.Text, contentDescription = it.contentDescription) }
                        Spacer(Modifier.weight(1f))
                        action?.let { AppButton(text = it.label, onClick = it.onClick, variant = ButtonVariant.Primary, contentDescription = it.contentDescription) }
                    }
                }
            }
        }
    }
}
