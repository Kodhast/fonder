package se.kodhast.fonder.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.AppCard
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.CollapsibleHeader
import se.kodhast.ui.components.ExpandableContent
import se.kodhast.ui.components.InfoPill
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing
import se.kodhast.ui.theme.Tone

/** Kortets knapp: [label] på knappen, [contentDescription] när knappen behöver mer sammanhang för skärmläsaren. */
data class AdviceAction(val label: String, val onClick: () -> Unit, val contentDescription: String? = null)

/**
 * Ett råd i ett kort (HEM-13 och ANA-10, mockup "Översikt" steg 3 och "Fonddetalj" steg 4): en liten etikett
 * ("Gör nu"), rubriken, en mening och en knapp – och till vänster om knappen en textlänk vidare ("2 råd till i
 * Beslut") eller "Varför?", som fäller ut förklaringen under knappraden. Utan knapp och med [icon] blir det ett
 * lugnt besked ("Gör ingenting" med en bock i vinsttonen).
 *
 * Ett android-ui-[AppCard] i [tone] (kopparen för något att göra, [se.kodhast.fonder.ui.theme.Gain] för lugnt);
 * tonen ger texten sin färg. Utan ton (`null`, Fonddetalj) är det ett vanligt kort med meningen dämpad. Knappen är
 * fylld som standard – kortets enda fyllda knapp och det enda användaren behöver göra; [actionVariant] ger
 * Fonddetaljs konturerade Följ. Länken är en textknapp. Rubriken läses som rubrik.
 *
 * @param titleModifier på rubriken – Fonddetaljs fondnamn kopieras med långtryck (UI-16).
 * @param labelTone etiketten som ett märke i den tonen ("Rådet · steg 1 av 2" i primärtonen) i stället för
 *   versaler i kortets färg.
 * @param extra innehåll som alltid syns under meningen – Fonddetaljs skatterader i depå (ANA-15).
 * @param details det som fälls ut av [detailsLabel] ("Varför?"); läget hålls av anroparen ([detailsExpanded],
 *   [onDetailsToggle]). Utfällningsknappen läses "Hopfälld"/"Utfälld" som andra utfällbara rader (UI-3).
 */
@Composable
fun AdviceCard(
    title: String,
    body: String,
    tone: Tone?,
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    label: String? = null,
    labelTone: Tone? = null,
    @DrawableRes icon: Int? = null,
    action: AdviceAction? = null,
    actionVariant: ButtonVariant = ButtonVariant.Primary,
    more: AdviceAction? = null,
    extra: (@Composable ColumnScope.() -> Unit)? = null,
    detailsLabel: String? = null,
    detailsExpanded: Boolean = false,
    onDetailsToggle: () -> Unit = {},
    details: (@Composable ColumnScope.() -> Unit)? = null
) {
    AppCard(modifier = modifier.fillMaxWidth(), tone = tone) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            icon?.let {
                Icon(painterResource(it), contentDescription = null, modifier = Modifier.size(28.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                label?.let {
                    if (labelTone != null) {
                        InfoPill(text = it, tone = labelTone)
                    } else {
                        Text(it.uppercase(Locale.forLanguageTag("sv")), style = AppTheme.typography.pill.copy(fontWeight = FontWeight.Bold))
                    }
                }
                Text(title, style = AppTheme.typography.sectionTitle, modifier = titleModifier.semantics { heading() })
                Text(
                    body,
                    style = AppTheme.typography.body,
                    color = if (tone == null) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified
                )
                extra?.invoke(this)
                val toggle = details != null && detailsLabel != null
                if (action != null || more != null || toggle) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (toggle) {
                            // Bredden efter texten och pilen, inte hela raden: knappen står bredvid "Varför?".
                            CollapsibleHeader(expanded = detailsExpanded, onToggle = onDetailsToggle, modifier = Modifier.width(IntrinsicSize.Max)) {
                                Text(detailsLabel, style = AppTheme.typography.body.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        more?.let { AppButton(text = it.label, onClick = it.onClick, variant = ButtonVariant.Text, contentDescription = it.contentDescription) }
                        Spacer(Modifier.weight(1f))
                        action?.let { AppButton(text = it.label, onClick = it.onClick, variant = actionVariant, contentDescription = it.contentDescription) }
                    }
                }
                if (details != null) {
                    ExpandableContent(visible = detailsExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) { details() }
                    }
                }
            }
        }
    }
}
