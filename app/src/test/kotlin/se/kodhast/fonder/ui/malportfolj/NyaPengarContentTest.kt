package se.kodhast.fonder.ui.malportfolj

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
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
 * Nya pengar (ANA-16) på detaljramen i JVM med Robolectric: ramens kontrakt, köpen och fördelningen ur
 * mockupen, ETF:ens hela andelar och resten, felen i beloppet, saknad kurs, tomt läge och skärmdumpar
 * ljust + mörkt.
 */
@RunWith(RobolectricTestRunner::class)
class NyaPengarContentTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun view(amount: String = "10 000", target: TargetPortfolio? = TestTargetPortfolio.target, withoutPrice: Set<String> = emptySet()) = NewMoneyView.of(
        TargetPortfolioSnapshot.of(target, TestTargetPortfolio.funds, TestTargetPortfolio.transactions(), TestTargetPortfolio.prices(without = withoutPrice)),
        amount
    )

    private fun state(view: NewMoneyView = view()) = NyaPengarUiState(DetailUiState.Content(view))

    @Test
    fun `Nya pengar foljer detaljramens kontrakt`() {
        composeRule.runDetailScreenContract(
            environment = contracts,
            value = view(),
            valueText = "Köp så här",
            editable = false
        ) { state, onRetry, _, onBack ->
            NyaPengarContent(state = NyaPengarUiState(state), onBack = onBack, onRetry = onRetry)
        }
    }

    @Test
    fun `kop sa har med ETF-andelar och var resten tog vagen`() {
        composeRule.setContent { FonderTheme { NyaPengarContent(state = state()) } }

        composeRule.onNodeWithText(MoneyFormat.kr(8_683.60), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("ca " + MoneyFormat.kr(1_316.40), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("2 andelar à " + MoneyFormat.kr(658.20) + ".", substring = true, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Ligger längst under målet.", substring = true, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Ligger över målet.", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("71,7 % · mål 70,0 %", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText(
            "Appen föreslår aldrig att du säljer. ETF:en köps i hela andelar, så ${MoneyFormat.kr(483.60)} gick till Tillväxtmarknader Index i stället.",
            useUnmergedTree = true
        ).assertExists()
    }

    @Test
    fun `beloppsfaltet skickar texten`() {
        var text: String? = null
        composeRule.setContent { FonderTheme { NyaPengarContent(state = state(view(amount = "")), onAmountChange = { text = it }) } }

        composeRule.onNodeWithText("Skriv ett belopp", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(NEW_MONEY_AMOUNT_TAG).performTextReplacement("5 000")
        assertEquals("5 000", text)
    }

    @Test
    fun `ogiltigt belopp sags ut`() {
        composeRule.setContent { FonderTheme { NyaPengarContent(state = state(view(amount = "-5"))) } }
        composeRule.onNodeWithText("Ange ett belopp större än 0 kr.", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `for stort belopp sags ut`() {
        composeRule.setContent { FonderTheme { NyaPengarContent(state = state(view(amount = "999 999 999 999"))) } }
        composeRule.onNodeWithText("Beloppet är för stort", substring = true, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Köp så här").assertDoesNotExist()
    }

    @Test
    fun `saknad kurs sags ut med fondens namn`() {
        composeRule.setContent { FonderTheme { NyaPengarContent(state = state(view(withoutPrice = setOf("NTE")))) } }
        composeRule.onNodeWithText("Kurs saknas för Nordisk Teknik 100 UCITS ETF", substring = true).assertExists()
        composeRule.onNodeWithText("Köp så här").assertDoesNotExist()
    }

    @Test
    fun `utan mal leder det tomma laget till Malportfolj`() {
        var opened = 0
        composeRule.setContent { FonderTheme { NyaPengarContent(state = state(view(target = null)), onOpenTarget = { opened++ }) } }

        composeRule.onNodeWithText("Ingen målportfölj än").assertIsDisplayed()
        composeRule.onNodeWithText("Visa målportföljen").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `finns ingen av malets fonder kvar leder det tomma laget till Andra andelar`() {
        var edits = 0
        val target = TargetPortfolio(listOf(TargetWeight("BORTA1", 0.5), TargetWeight("BORTA2", 0.5)))
        composeRule.setContent { FonderTheme { NyaPengarContent(state = state(view(target = target)), onEditTarget = { edits++ }) } }

        composeRule.onNodeWithText("Fonderna i målet finns inte längre.").assertIsDisplayed()
        composeRule.onNodeWithText("Köp så här").assertDoesNotExist()
        composeRule.onNodeWithText("ETF:en köps i hela andelar", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Ändra andelar").performClick()
        assertEquals(1, edits)
    }

    @Config(qualifiers = "w390dp-h1100dp-xxhdpi")
    @Test
    fun `skärmdump med köpen`() = composeRule.captureLightAndDark("NyaPengar_content") {
        NyaPengarContent(state = state())
    }

    @Test
    fun `skärmdump utan mål`() = composeRule.captureLightAndDark("NyaPengar_empty") {
        NyaPengarContent(state = state(view(target = null)))
    }
}
