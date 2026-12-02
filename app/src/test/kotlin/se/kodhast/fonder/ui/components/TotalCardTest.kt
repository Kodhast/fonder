package se.kodhast.fonder.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.PortfolioTotalCalc
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.ui.theme.FonderTheme

/**
 * [TotalCard] (HEM-1/POR-3, issue #191): totalresultatet är huvudtalet, årsavkastningen visas
 * först efter ett år, orealiserat står som underordnad rad och förklaringen fälls ut. Raderna har
 * vardagliga namn med facktermen under. Resultatläget (Översikten, mockup steg 3) säger "Du har
 * tjänat/tappat" och fäller ut raderna under "Mer om resultatet"; utan känt resultat visar det värdeläget.
 * Skärmdumpar ljust + mörkt för en portfölj över och under ett år och för resultatläget (skill testing-strategy).
 */
@RunWith(RobolectricTestRunner::class)
class TotalCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val matureTotal = PortfolioTotalCalc.Result(
        netDepositsKr = 113_583.33,
        totalGainKr = 9_873.45,
        totalGainFraction = 0.0869,
        moneyWeightedAnnualReturn = 0.066,
        partial = false,
        ageDays = 812
    )
    private val youngTotal = PortfolioTotalCalc.Result(
        netDepositsKr = 50_000.0,
        totalGainKr = -1_789.7,
        totalGainFraction = -0.0358,
        moneyWeightedAnnualReturn = null,
        partial = false,
        ageDays = 200
    )

    @Test
    fun `visar totalresultat arsavkastning och orealiserat som egna rader`() {
        composeRule.setContent {
            FonderTheme {
                TotalCard(totalValue = 123_456.78, totalInvested = 110_208.0, gainLoss = 13_248.0, gainLossFraction = 0.1202, total = matureTotal, navEpochDay = 20_742)
            }
        }

        composeRule.onNodeWithText(MoneyFormat.kr(123_456.78)).assertIsDisplayed()
        composeRule.onNodeWithText("Totalt sedan start").assertIsDisplayed()
        composeRule.onNodeWithText("${MoneyFormat.percentSigned(0.0869)} · ${MoneyFormat.kr(9_873.45)}").assertIsDisplayed()
        composeRule.onNodeWithText("Per år i snitt").assertIsDisplayed()
        composeRule.onNodeWithText("pengaviktad").assertIsDisplayed()
        composeRule.onNodeWithText(MoneyFormat.percentSigned(0.066)).assertIsDisplayed()
        composeRule.onNodeWithText("Om du sålde i dag").assertIsDisplayed()
        composeRule.onNodeWithText("orealiserat").assertIsDisplayed()
        composeRule.onNodeWithText("${MoneyFormat.percentSigned(0.1202)} · ${MoneyFormat.kr(13_248.0)}").assertIsDisplayed()
        composeRule.onNodeWithText("Värde per 2026-10-16").assertIsDisplayed()
    }

    @Test
    fun `arsavkastningen ersatts av Visas efter ett ar for en ung portfolj`() {
        composeRule.setContent {
            FonderTheme {
                TotalCard(totalValue = 48_210.3, totalInvested = 50_000.0, gainLoss = -1_034.7, gainLossFraction = -0.021, total = youngTotal, navEpochDay = 20_742)
            }
        }

        composeRule.onNodeWithText("Visas efter ett år").assertIsDisplayed()
        composeRule.onNodeWithText("Otillräcklig data").assertDoesNotExist()
    }

    @Test
    fun `aldre portfolj utan losning pa XIRR visar Otillracklig data`() {
        composeRule.setContent {
            FonderTheme {
                TotalCard(totalValue = 1_000.0, totalInvested = 1_000.0, gainLoss = 0.0, gainLossFraction = 0.0, total = matureTotal.copy(moneyWeightedAnnualReturn = null), navEpochDay = 20_742)
            }
        }

        composeRule.onNodeWithText("Otillräcklig data").assertIsDisplayed()
        composeRule.onNodeWithText("Visas efter ett år").assertDoesNotExist()
    }

    @Test
    fun `forklaringen falls ut fran Vad raknas in`() {
        composeRule.setContent {
            FonderTheme {
                TotalCard(totalValue = 123_456.78, totalInvested = 110_208.0, gainLoss = 13_248.0, gainLossFraction = 0.1202, total = matureTotal, navEpochDay = 20_742)
            }
        }

        composeRule.onNodeWithText("Totalt sedan start är dagens värde", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Vad räknas in?").performClick()
        composeRule.onNodeWithText("Totalt sedan start är dagens värde", substring = true).assertIsDisplayed()
    }

    @Test
    fun `saknar bara nagot innehav kurs visas Kurs saknas annu pa totalresultat och arsavkastning`() {
        composeRule.setContent {
            FonderTheme {
                TotalCard(totalValue = 60_000.0, totalInvested = 110_208.0, gainLoss = 2_000.0, gainLossFraction = 0.034, total = matureTotal.copy(partial = true, totalGainKr = null, totalGainFraction = null, moneyWeightedAnnualReturn = null), navEpochDay = 20_742)
            }
        }

        composeRule.onNodeWithText("Totalt sedan start").assertIsDisplayed()
        composeRule.onAllNodesWithText("Kurs saknas ännu").assertCountEquals(2)
        composeRule.onNodeWithText("Otillräcklig data").assertDoesNotExist()
        composeRule.onNodeWithText("Om du sålde i dag").assertIsDisplayed()
    }

    @Test
    fun `utan kurs visas nettoinvesterat och Kurs saknas annu`() {
        composeRule.setContent {
            FonderTheme {
                TotalCard(totalValue = 0.0, totalInvested = 110_208.0, gainLoss = 0.0, gainLossFraction = null, total = matureTotal.copy(partial = true, totalGainKr = null), navEpochDay = null)
            }
        }

        composeRule.onNodeWithText(MoneyFormat.kr(110_208.0)).assertIsDisplayed()
        composeRule.onNodeWithText("Kurs saknas ännu").assertIsDisplayed()
        composeRule.onNodeWithText("Totalt sedan start").assertDoesNotExist()
    }

    @Test
    fun `skärmdump över och under ett år`() = composeRule.captureLightAndDark("TotalCard_variants") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            TotalCard(totalValue = 123_456.78, totalInvested = 110_208.0, gainLoss = 13_248.0, gainLossFraction = 0.1202, total = matureTotal, navEpochDay = 20_742)
            TotalCard(totalValue = 48_210.3, totalInvested = 50_000.0, gainLoss = -1_034.7, gainLossFraction = -0.021, total = youngTotal, navEpochDay = 20_742)
        }
    }

    // --- Resultatläget (Översikten, HEM-1, mockup steg 3) ---

    @Composable
    private fun ResultCard(totalValue: Double, total: PortfolioTotalCalc.Result, gainLossFraction: Double? = 0.102) = TotalCard(
        totalValue = totalValue,
        totalInvested = 374_646.0,
        gainLoss = 38_214.0,
        gainLossFraction = gainLossFraction,
        total = total,
        navEpochDay = 20_742,
        resultHeadline = true
    )

    private val gainTotal = PortfolioTotalCalc.Result(netDepositsKr = 380_000.0, totalGainKr = 32_860.0, totalGainFraction = 0.0865, moneyWeightedAnnualReturn = 0.058, partial = false, ageDays = 790)
    private val lossTotal = PortfolioTotalCalc.Result(netDepositsKr = 100_000.0, totalGainKr = -4_120.0, totalGainFraction = -0.0412, moneyWeightedAnnualReturn = -0.021, partial = false, ageDays = 500)

    @Test
    fun `resultatlaget sager du har tjanat med vardet och det insatta som gar ihop`() {
        composeRule.setContent { FonderTheme { ResultCard(412_860.0, gainTotal) } }

        composeRule.onNodeWithText("Du har tjänat").assertIsDisplayed()
        composeRule.onNodeWithText(MoneyFormat.kr(32_860.0)).assertIsDisplayed()
        composeRule.onNodeWithText("Dina fonder är värda ${MoneyFormat.kr(412_860.0)}. Du har satt in ${MoneyFormat.kr(380_000.0)}.").assertIsDisplayed()
        composeRule.onNodeWithText("Värde per 2026-10-16").assertIsDisplayed()
        composeRule.onNodeWithText("Totalt värde").assertDoesNotExist()
        composeRule.onNodeWithText("Du har tappat").assertDoesNotExist()
    }

    @Test
    fun `resultatlaget sager du har tappat utan minustecken vid forlust`() {
        composeRule.setContent { FonderTheme { ResultCard(95_880.0, lossTotal) } }

        composeRule.onNodeWithText("Du har tappat").assertIsDisplayed()
        composeRule.onNodeWithText(MoneyFormat.kr(4_120.0)).assertIsDisplayed()
        composeRule.onNodeWithText("Dina fonder är värda ${MoneyFormat.kr(95_880.0)}. Du har satt in ${MoneyFormat.kr(100_000.0)}.").assertIsDisplayed()
    }

    @Test
    fun `mer om resultatet faller ut raderna och vad som raknas in`() {
        composeRule.setContent { FonderTheme { ResultCard(412_860.0, gainTotal) } }

        composeRule.onNodeWithText("Totalt sedan start").assertDoesNotExist()
        composeRule.onNodeWithText("Mer om resultatet").performClick()
        composeRule.onNodeWithText("Totalt sedan start").assertIsDisplayed()
        composeRule.onNodeWithText("${MoneyFormat.percentSigned(0.0865)} · ${MoneyFormat.kr(32_860.0)}").assertIsDisplayed()
        composeRule.onNodeWithText("Per år i snitt").assertIsDisplayed()
        composeRule.onNodeWithText("pengaviktad").assertIsDisplayed()
        composeRule.onNodeWithText("Om du sålde i dag").assertIsDisplayed()
        composeRule.onNodeWithText("orealiserat").assertIsDisplayed()
        composeRule.onNodeWithText("Avgifter och sålda fonder är inräknade. Skatten är inte dragen.").assertIsDisplayed()
    }

    @Test
    fun `resultatlaget utan kurs for nagot innehav visar vardet och Kurs saknas annu i stallet for ett resultat`() {
        composeRule.setContent { FonderTheme { ResultCard(60_000.0, gainTotal.copy(partial = true, totalGainKr = null, totalGainFraction = null, moneyWeightedAnnualReturn = null)) } }

        composeRule.onNodeWithText("Du har tjänat").assertDoesNotExist()
        composeRule.onNodeWithText("Du har tappat").assertDoesNotExist()
        composeRule.onNodeWithText("Totalt värde").assertIsDisplayed()
        composeRule.onNodeWithText(MoneyFormat.kr(60_000.0)).assertIsDisplayed()
        composeRule.onAllNodesWithText("Kurs saknas ännu").assertCountEquals(2)
    }

    @Test
    fun `resultatlaget utan kurs alls visar nettoinvesterat och Kurs saknas annu`() {
        composeRule.setContent { FonderTheme { ResultCard(0.0, gainTotal.copy(partial = true, totalGainKr = null), gainLossFraction = null) } }

        composeRule.onNodeWithText("Du har tjänat").assertDoesNotExist()
        composeRule.onNodeWithText(MoneyFormat.kr(374_646.0)).assertIsDisplayed()
        composeRule.onNodeWithText("Kurs saknas ännu").assertIsDisplayed()
    }

    @Test
    fun `skärmdump av resultatläget vinst och förlust`() = composeRule.captureLightAndDark("TotalCard_result") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ResultCard(412_860.0, gainTotal)
            ResultCard(95_880.0, lossTotal)
        }
    }

    @Test
    fun `skärmdump av resultatläget med mer om resultatet utfällt`() = composeRule.captureLightAndDark(
        "TotalCard_result_expanded",
        // Utan beröring: en klickning lämnar en ripple som inte ritas likadant varje gång.
        prepare = { onNodeWithText("Mer om resultatet").performSemanticsAction(SemanticsActions.OnClick) }
    ) {
        ResultCard(412_860.0, gainTotal)
    }
}
