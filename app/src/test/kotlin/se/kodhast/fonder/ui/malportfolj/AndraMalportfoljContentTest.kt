package se.kodhast.fonder.ui.malportfolj

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.domain.usecase.TargetRiskCalc
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.contracts
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.common.EditorEvents
import se.kodhast.ui.common.EditorState
import se.kodhast.ui.testing.runEditScreenContract

/**
 * Ändra andelar (SET-12) på redigeringsramen i JVM med Robolectric: ramens kontrakt (Spara först när
 * ändrat och 100 %, "Släng ändringar?", sparfel, tillbaka efter sparning), summan och vad som saknas,
 * fondväljaren, Ta bort och skärmdumpar ljust + mörkt. Mockupens påhittade fonder.
 */
@RunWith(RobolectricTestRunner::class)
class AndraMalportfoljContentTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val funds = (TestTargetPortfolio.funds + TestTargetPortfolio.outside).toImmutableList()

    private fun form(vararg percents: Pair<String, String>) = TargetPortfolioForm(percents.map { (id, text) -> TargetWeightRow(id, text) }.toImmutableList())

    private val ok = form("NGI" to "70", "NTE" to "15", "TMI" to "15")
    private val tooLittle = form("NGI" to "70", "NTE" to "15", "TMI" to "10")

    private fun editor(stored: TargetPortfolioForm = ok) = EditorState(TargetPortfolioForm(), targetPortfolioValidator, AppErrors).apply { load(stored) }

    private fun state(form: TargetPortfolioForm, hasSavedTarget: Boolean = true) = AndraMalportfoljUiState(editor = editor(form).state.value, funds = funds, hasSavedTarget = hasSavedTarget)

    @Config(qualifiers = "w390dp-h1000dp-xxhdpi")
    @Test
    fun `Andra malportfolj uppfyller redigeringsramens kontrakt`() {
        composeRule.runEditScreenContract(
            environment = contracts,
            editor = editor(),
            makeInvalid = { update(TARGET_WEIGHTS) { tooLittle } },
            makeValid = { update(TARGET_WEIGHTS) { form("NGI" to "80", "NTE" to "10", "TMI" to "10") } },
            invalidMessage = "5 % saknas. Andelarna ska bli 100 % tillsammans."
        ) { state, events, onSave, onClose ->
            AndraMalportfoljContent(AndraMalportfoljUiState(state, funds, hasSavedTarget = true), events, onClose, onSave = onSave)
        }
    }

    @Test
    fun `summan sags ut och Spara ar slackt nar den inte ar 100`() {
        composeRule.setContent { FonderTheme { AndraMalportfoljContent(state(tooLittle), EditorEvents.None, onClose = {}) } }

        composeRule.onNodeWithText("95 %", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("5 % saknas. Andelarna ska bli 100 % tillsammans.", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Spara").assertIsNotEnabled()
    }

    @Test
    fun `for mycket sags ut`() {
        composeRule.setContent { FonderTheme { AndraMalportfoljContent(state(form("NGI" to "80", "NTE" to "15", "TMI" to "15")), EditorEvents.None, onClose = {}) } }

        composeRule.onNodeWithText("10 % för mycket. Andelarna ska bli 100 % tillsammans.", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `ett procentfalt skickar fonden och texten`() {
        var changed: Pair<String, String>? = null
        composeRule.setContent {
            FonderTheme { AndraMalportfoljContent(state(ok), EditorEvents.None, onClose = {}, onPercentChange = { id, text -> changed = id to text }) }
        }

        composeRule.onNodeWithTag(weightFieldTestTag("TMI")).performTextReplacement("20")
        assertEquals("TMI" to "20", changed)
    }

    @Test
    fun `Lagg till fond visar bara fonder som inte redan ar med`() {
        var added: String? = null
        composeRule.setContent { FonderTheme { AndraMalportfoljContent(state(ok), EditorEvents.None, onClose = {}, onAddFund = { added = it }) } }

        composeRule.onNodeWithText("Lägg till fond").performClick()
        composeRule.onNodeWithText("Svensk Räntefond").performClick()
        assertEquals("SRF", added)
    }

    @Test
    fun `Ta bort fragar forst och finns bara for ett sparat mal`() {
        var deleted = 0
        composeRule.setContent { FonderTheme { AndraMalportfoljContent(state(ok), EditorEvents.None, onClose = {}, onDelete = { deleted++ }) } }

        // Ramens Radera ligger i toppradens meny och frågar först (UI-15).
        composeRule.onNodeWithContentDescription("Fler val").performClick()
        composeRule.onNodeWithText("Radera").performClick()
        composeRule.onNodeWithText("Ta bort målportföljen?").assertIsDisplayed()
        assertEquals(0, deleted)
        composeRule.onAllNodesWithText("Radera").onLast().performClick()
        assertEquals(1, deleted)
    }

    @Test
    fun `utan sparat mal finns ingen Radera`() {
        composeRule.setContent {
            FonderTheme { AndraMalportfoljContent(state(form("NGI" to "", "NTE" to "", "TMI" to ""), hasSavedTarget = false), EditorEvents.None, onClose = {}) }
        }

        composeRule.onNodeWithContentDescription("Fler val").assertDoesNotExist()
        composeRule.onNodeWithText("100 % saknas. Andelarna ska bli 100 % tillsammans.", useUnmergedTree = true).assertIsDisplayed()
    }

    @Config(qualifiers = "w390dp-h900dp-xxhdpi")
    @Test
    fun `skärmdump när summan är 100`() = composeRule.captureLightAndDark("AndraMalportfolj_ok") {
        AndraMalportfoljContent(state(ok), EditorEvents.None, onClose = {})
    }

    @Config(qualifiers = "w390dp-h900dp-xxhdpi")
    @Test
    fun `skärmdump när summan inte är 100`() = composeRule.captureLightAndDark("AndraMalportfolj_fel") {
        AndraMalportfoljContent(state(tooLittle), EditorEvents.None, onClose = {})
    }

    @Test
    fun `avviker malet fran riskprofilen star meningen under summan`() {
        val review = TargetRiskCalc.compute(mapOf("NGI" to 0.70, "NTE" to 0.15, "TMI" to 0.15), mapOf("NGI" to 6, "NTE" to 6, "TMI" to 5), mapOf(4 to 1.0))
        composeRule.setContent { FonderTheme { AndraMalportfoljContent(state(ok).copy(targetRisk = review), EditorEvents.None, onClose = {}) } }

        composeRule.onNodeWithText("Målet har mer på hög risk än din riskprofil.").performScrollTo().assertExists()
    }

    @Test
    fun `tom fondlista ger ingen krasch`() {
        val uiState = AndraMalportfoljUiState(editor = editor(TargetPortfolioForm()).state.value, funds = persistentListOf())
        composeRule.setContent {
            FonderTheme {
                AndraMalportfoljContent(uiState, EditorEvents.None, onClose = {})
            }
        }
        composeRule.onNodeWithText("Lägg till fond").performClick()
        composeRule.onNodeWithText("Alla fonder i appen finns redan i målet", substring = true).assertIsDisplayed()
    }
}
