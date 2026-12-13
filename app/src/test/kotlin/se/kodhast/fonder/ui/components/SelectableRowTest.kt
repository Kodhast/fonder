package se.kodhast.fonder.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.ui.theme.FonderTheme

/** [SelectableRow] (issue #359): hela raden är en radioknapp, minst 56 dp, och en rad utan värde går inte att välja. */
@RunWith(RobolectricTestRunner::class)
class SelectableRowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val isRadio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    private var clicks = 0

    private fun setRows() = composeRule.setContent {
        FonderTheme {
            var selected by remember { mutableIntStateOf(0) }
            Column(Modifier.selectableGroup()) {
                listOf("Ränta" to 9_870.0, "Stockholmsbörsen" to -1_240.0).forEachIndexed { index, (label, kr) ->
                    SelectableRow(selected = selected == index, onClick = { selected = index }, description = "$label, ${MoneyFormat.krSigned(kr)}") {
                        PeriodRow(label = label, amount = kr, fraction = null, modifier = Modifier.weight(1f))
                    }
                }
                SelectableRow(selected = false, onClick = { clicks++ }, description = "Världsindex, Historiken räcker inte", enabled = false) {
                    PeriodRow(label = "Världsindex", amount = null, fraction = null, modifier = Modifier.weight(1f))
                }
            }
        }
    }

    private fun row(label: String) = composeRule.onNode(isRadio and hasContentDescription(label, substring = true))

    @Test
    fun `raden ar en radioknapp med etiketten och ett tryck valjer den`() {
        setRows()

        row("Ränta").assertIsSelected().assertHeightIsAtLeast(56.dp)
        row("Stockholmsbörsen").assertIsNotSelected().performClick()

        row("Stockholmsbörsen").assertIsSelected()
        row("Ränta").assertIsNotSelected()
        // Radioknappen är bara bild och innehållet läses i radens beskrivning – en nod per rad, inte två.
        assertEquals(3, composeRule.onAllNodes(isRadio).fetchSemanticsNodes().size)
        composeRule.onAllNodesWithText("Ränta").assertCountEquals(0)
        row("Ränta").assert(hasContentDescription("Ränta, ${MoneyFormat.krSigned(9_870.0)}"))
    }

    @Test
    fun `en rad utan nagot att valja visas men gar inte att trycka pa`() {
        setRows()

        row("Världsindex").assertIsNotEnabled().performClick()

        assertEquals(0, clicks)
    }

    @Test
    fun `skarmdump av valbara rader`() = composeRule.captureLightAndDark("SelectableRow_default") {
        Column(Modifier.selectableGroup()) {
            SelectableRow(selected = true, onClick = {}, description = "Ränta") {
                PeriodRow(label = "Ränta", amount = 9_870.0, fraction = null, supportingLabel = "Avanza Ränta Kort · +2,1 %", supportingValue = "+5,5 procentenheter", modifier = Modifier.weight(1f))
            }
            SelectableRow(selected = false, onClick = {}, description = "Stockholmsbörsen") {
                PeriodRow(label = "Stockholmsbörsen", amount = -1_240.0, fraction = null, supportingLabel = "Sverige Index · +9,3 %", supportingValue = "−1,7 procentenheter", modifier = Modifier.weight(1f))
            }
            SelectableRow(selected = false, onClick = {}, description = "Världsindex", enabled = false) {
                PeriodRow(label = "Världsindex", amount = null, fraction = null, insufficientText = "Historiken räcker inte", modifier = Modifier.weight(1f))
            }
        }
    }
}
