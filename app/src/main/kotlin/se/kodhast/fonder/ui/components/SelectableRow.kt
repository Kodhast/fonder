package se.kodhast.fonder.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import se.kodhast.ui.theme.Spacing

/**
 * En valbar rad (issue #359): radioval till vänster och valfritt innehåll – typiskt en [PeriodRow] – i resten av
 * bredden. Den valda raden tonas i `secondaryContainer`. Hela raden är tryckytan och **en** nod med rollen
 * radioknapp som läser [description] (UI-3): innehållets egen semantik tas bort, annars blev en [PeriodRow] – som
 * är en egen nod – ett andra fokusstopp och radioknappen saknade etikett. Föräldern lägger
 * `Modifier.selectableGroup()` på listan så skärmläsaren säger "1 av 4".
 *
 * För val där varje alternativ bär ett eget värde (Jämförelsens referenser). Korta val utan värden är
 * `AppSegmentedChoice` eller `ChoiceChips` (shared-ui-components).
 *
 * @param description det skärmläsaren läser för raden – det innehållet visar, i läsordning.
 * @param enabled en rad utan något att välja (referensen saknar historik) visas men går inte att trycka på.
 */
@Composable
fun SelectableRow(
    selected: Boolean,
    onClick: () -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = MinHeight)
            .clip(Shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(end = Spacing.m, top = Spacing.xs, bottom = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Radioknappen är bara bild: raden bär klicket och semantiken, annars blir det två noder per rad.
        Box(modifier = Modifier.padding(start = Spacing.xs)) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
        }
        Row(modifier = Modifier.weight(1f).clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

private val Shape = RoundedCornerShape(16.dp)

/** Minsta tryckyta, som android-ui:s rader (48 dp + luft). */
private val MinHeight = 56.dp
