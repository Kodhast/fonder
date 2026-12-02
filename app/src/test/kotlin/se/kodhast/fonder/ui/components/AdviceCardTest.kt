package se.kodhast.fonder.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.ui.theme.Copper
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.fonder.ui.theme.Gain
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.theme.Spacing
import se.kodhast.ui.theme.Tone

/**
 * [AdviceCard] (HEM-13, mockup steg 3): etiketten, rubriken som rubrik, meningen, knappen och länken
 * gör var sin sak; utan knapp och länk finns inget att trycka på.
 */
@RunWith(RobolectricTestRunner::class)
class AdviceCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `knappen och lanken kor var sin atgard och rubriken ar en rubrik`() {
        var acted = 0
        var more = 0
        composeRule.setContent {
            FonderTheme {
                AdviceCard(
                    label = "Gör nu",
                    title = "Välj vilken fond du köper",
                    body = "Pengarna ligger och väntar.",
                    tone = Tone.Copper,
                    action = AdviceAction("Välj köpfond", { acted++ }),
                    more = AdviceAction("2 råd till i Beslut", { more++ })
                )
            }
        }

        composeRule.onNodeWithText("GÖR NU").assertIsDisplayed()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
        composeRule.onNodeWithText("Pengarna ligger och väntar.").assertIsDisplayed()
        composeRule.onNodeWithText("Välj köpfond").performClick()
        composeRule.onNodeWithText("2 råd till i Beslut").performClick()
        assertEquals(1, acted)
        assertEquals(1, more)
    }

    @Test
    fun `Varför fäller ut innehållet utan att knappen försvinner (Fonddetalj)`() {
        var expanded by mutableStateOf(false)
        var followed = 0
        composeRule.setContent {
            FonderTheme {
                AdviceCard(
                    label = "Rådet · steg 1 av 2",
                    labelTone = Tone.Primary,
                    title = "Byt till Sverige Småbolag B",
                    body = "Du har för mycket på risknivå 4 jämfört med ditt mål.",
                    tone = null,
                    action = AdviceAction("Följ", { followed++ }),
                    actionVariant = ButtonVariant.Outlined,
                    detailsLabel = "Varför?",
                    detailsExpanded = expanded,
                    onDetailsToggle = { expanded = !expanded },
                    details = { Text("Bytet flyttar 10 000 kr till nivå 5.") }
                )
            }
        }

        composeRule.onNodeWithText("Rådet · steg 1 av 2").assertIsDisplayed()
        composeRule.onNodeWithText("Bytet flyttar", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Varför?").performClick()
        composeRule.onNodeWithText("Bytet flyttar 10 000 kr till nivå 5.").assertIsDisplayed()
        composeRule.onNodeWithText("Följ").performClick()
        assertEquals(1, followed)
        composeRule.onNodeWithText("Varför?").performClick()
        composeRule.onNodeWithText("Bytet flyttar", substring = true).assertDoesNotExist()
    }

    @Test
    fun `lugnt besked har ingen knapp`() {
        composeRule.setContent {
            FonderTheme {
                AdviceCard(title = "Gör ingenting", body = "Inget råd väntar just nu.", tone = Tone.Gain, icon = UiR.drawable.ic_check)
            }
        }

        composeRule.onNodeWithText("Gör ingenting").assertIsDisplayed()
        composeRule.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun `skärmdump gör nu och gör ingenting`() = composeRule.captureLightAndDark("AdviceCard_variants") {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
            AdviceCard(
                label = "Gör nu",
                title = "Välj vilken fond du köper för 18 400 kr",
                body = "Du sålde Tillväxtmarknad Bred för 2 dagar sedan. Pengarna ligger och väntar.",
                tone = Tone.Copper,
                action = AdviceAction("Välj köpfond", {}),
                more = AdviceAction("2 råd till i Beslut", {})
            )
            AdviceCard(
                label = "Gör nu",
                title = "Byt Sverige Småbolag till Småbolag Index",
                body = "Samma slags fond, ca 960 kr billigare per år.",
                tone = Tone.Copper,
                action = AdviceAction("Visa rådet", {})
            )
            AdviceCard(
                title = "Gör ingenting",
                body = "Dina fonder ligger rätt mot ditt mål. Appen säger till när något behöver göras.",
                tone = Tone.Gain,
                icon = UiR.drawable.ic_check
            )
        }
    }
}
