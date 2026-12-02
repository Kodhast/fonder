package se.kodhast.fonder.ui.malportfolj

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.TargetPortfolioSnapshot
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.contracts
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.testing.runDetailScreenContract

/**
 * Målportfölj (SET-12, HEM-18) på detaljramen i JVM med Robolectric: ramens kontrakt, Ändra och
 * "Räkna på nya pengar", stapelns uppläsning, tomt läge, borttagen fond, innehav utanför målet och
 * skärmdumpar ljust + mörkt. Mockupens påhittade portfölj.
 */
@RunWith(RobolectricTestRunner::class)
class MalportfoljContentTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun view(
        target: TargetPortfolio? = TestTargetPortfolio.target,
        withOutside: Boolean = false,
        withoutPrice: Set<String> = emptySet()
    ): TargetPortfolioView {
        val snapshot = TargetPortfolioSnapshot.of(
            target,
            TestTargetPortfolio.funds + TestTargetPortfolio.outside,
            TestTargetPortfolio.transactions(withOutside),
            TestTargetPortfolio.prices(without = withoutPrice)
        )
        return TargetPortfolioView(snapshot, snapshot.target?.let { snapshot.status() })
    }

    private fun state(view: TargetPortfolioView = view()) = MalportfoljUiState(DetailUiState.Content(view))

    @Test
    fun `Malportfolj foljer detaljramens kontrakt`() {
        composeRule.runDetailScreenContract(
            environment = contracts,
            value = view(),
            valueText = "Nordisk Global Index",
            editable = false
        ) { state, onRetry, _, onBack ->
            MalportfoljContent(state = MalportfoljUiState(state), onBack = onBack, onRetry = onRetry)
        }
    }

    @Test
    fun `stapeln lases som nu mot malet och avvikelsen i kronor`() {
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state()) } }

        composeRule.onNode(hasContentDescription("Nu: 75,2 %, mål 70,0 %", substring = true), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText(MoneyFormat.kr(10_580.0) + " över", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText(MoneyFormat.kr(8_490.0) + " under", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Nordisk Teknik 100 UCITS ETF", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `Andra och Rakna pa nya pengar oppnar sina skarmar`() {
        var edits = 0
        var newMoney = 0
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(), onEdit = { edits++ }, onNewMoney = { newMoney++ }) } }

        composeRule.onNodeWithText("Ändra").performClick()
        composeRule.onNodeWithText("Räkna på nya pengar").performScrollTo().performClick()

        assertEquals(1, edits)
        assertEquals(1, newMoney)
    }

    @Test
    fun `utan mal leder det tomma laget till Andra`() {
        var edits = 0
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(view(target = null)), onEdit = { edits++ }) } }

        composeRule.onNodeWithText("Ingen målportfölj än").assertIsDisplayed()
        composeRule.onNodeWithText("Ändra").assertDoesNotExist()
        composeRule.onNodeWithText("Sätt en målportfölj").performClick()
        assertEquals(1, edits)
    }

    @Test
    fun `en borttagen fond och innehav utanfor malet sags ut`() {
        val target = TargetPortfolio(TestTargetPortfolio.target.weights.dropLast(1) + TargetWeight("BORTA", 0.15))
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(view(target = target, withOutside = true))) } }

        composeRule.onNodeWithText("Fonden finns inte längre").assertExists()
        composeRule.onNodeWithText("Mål 15,0 % · räknas inte").assertExists()
        composeRule.onNodeWithText("Utanför målet", substring = true).assertExists()
        composeRule.onNodeWithText("Svensk Räntefond", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `finns ingen av malets fonder kvar leder skarmen till Andra andelar`() {
        var edits = 0
        val target = TargetPortfolio(listOf(TargetWeight("BORTA1", 0.6), TargetWeight("BORTA2", 0.4)))
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(view(target = target)), onEdit = { edits++ }) } }

        composeRule.onNodeWithText("Fonderna i målet finns inte längre.").assertIsDisplayed()
        composeRule.onNodeWithText("Räkna på nya pengar").assertDoesNotExist()
        composeRule.onNodeWithText("Ändra andelar").performClick()
        assertEquals(1, edits)
    }

    @Test
    fun `utan nagot investerat visas malet men ingen avvikelse`() {
        val snapshot = TargetPortfolioSnapshot.of(TestTargetPortfolio.target, TestTargetPortfolio.funds, emptyList(), TestTargetPortfolio.prices())
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(TargetPortfolioView(snapshot, snapshot.status()))) } }

        composeRule.onNode(hasContentDescription("Nu: 0,0 %, mål 70,0 %", substring = true), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("På målet", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `saknad kurs sags ut med fondens namn`() {
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(view(withoutPrice = setOf("TMI")))) } }

        composeRule.onNodeWithText("Kurs saknas för Tillväxtmarknader Index", substring = true).assertExists()
    }

    @Config(qualifiers = "w390dp-h1000dp-xxhdpi")
    @Test
    fun `skärmdump med mål mot nuläge`() = composeRule.captureLightAndDark("Malportfolj_content") {
        MalportfoljContent(state = state())
    }

    @Config(qualifiers = "w390dp-h1300dp-xxhdpi")
    @Test
    fun `skärmdump med borttagen fond och innehav utanför målet`() = composeRule.captureLightAndDark("Malportfolj_outside") {
        val target = TargetPortfolio(TestTargetPortfolio.target.weights.dropLast(1) + TargetWeight("BORTA", 0.15))
        MalportfoljContent(state = state(view(target = target, withOutside = true)))
    }

    @Test
    fun `skärmdump utan mål`() = composeRule.captureLightAndDark("Malportfolj_empty") {
        MalportfoljContent(state = state(view(target = null)))
    }
}
