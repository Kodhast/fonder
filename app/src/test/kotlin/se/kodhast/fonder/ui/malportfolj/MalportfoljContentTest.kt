package se.kodhast.fonder.ui.malportfolj

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.MoveProgressCalc
import se.kodhast.fonder.domain.usecase.RebalanceGate
import se.kodhast.fonder.domain.usecase.SwitchPlanCalc
import se.kodhast.fonder.domain.usecase.TargetPortfolioSnapshot
import se.kodhast.fonder.domain.usecase.TargetRiskCalc
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.contracts
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.testing.runDetailScreenContract

/**
 * Målportfölj (SET-12, HEM-18, HEM-19) på detaljramen i JVM med Robolectric: ramens kontrakt, Ändra och
 * "Räkna på nya pengar", stapelns uppläsning, tomt läge, borttagen fond, kortet Flytten och
 * skärmdumpar ljust + mörkt. Mockupernas påhittade portföljer (#306, #309).
 */
@RunWith(RobolectricTestRunner::class)
class MalportfoljContentTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun view(
        target: TargetPortfolio? = TestTargetPortfolio.target,
        withOutside: Boolean = false,
        withoutPrice: Set<String> = emptySet()
    ): TargetPortfolioView = view(
        TargetPortfolioSnapshot.of(
            target,
            TestTargetPortfolio.funds + TestTargetPortfolio.outside,
            TestTargetPortfolio.transactions(withOutside),
            TestTargetPortfolio.prices(without = withoutPrice)
        )
    )

    private fun view(snapshot: TargetPortfolioSnapshot, pending: List<SwitchPlanCalc.PendingProceeds> = emptyList(), kept: Set<String> = emptySet()) = TargetPortfolioView(
        snapshot,
        snapshot.target?.let { snapshot.status() },
        MoveProgressCalc.compute(snapshot.target, snapshot.holdings, pending, kept)
    )

    /**
     * Mockupens flytt (#309): 84 200 kr i målet (Nordisk Global Index 59 000, Global Hållbar Index 25 200),
     * kvar att sälja Svensk Räntefond 5 000, Tillväxtmarknader Index 21 900 och Sverige Småbolag 24 700 kr,
     * och Europa Aktiefond såld för 12 000 kr den 1 december utan köp → 56 % (på väg i nämnaren).
     */
    private fun moveView(stage: MoveStage = MoveStage.MIDWAY, withoutPrice: Set<String> = emptySet(), kept: Set<String> = emptySet()): TargetPortfolioView {
        val values = when (stage) {
            MoveStage.MIDWAY -> mapOf("NGI" to 59_000.0, "GHI" to 25_200.0, "SRF" to 5_000.0, "TMI" to 21_900.0, "SSB" to 24_700.0)
            MoveStage.NEARLY -> mapOf("NGI" to 110_000.0, "GHI" to 30_300.0, "SRF" to 5_000.0)
            MoveStage.DONE -> mapOf("NGI" to 110_000.0, "GHI" to 35_300.0)
        }
        val funds = listOf(
            Fund(fundId = "NGI", name = "Nordisk Global Index"),
            Fund(fundId = "GHI", name = "Global Hållbar Index"),
            Fund(fundId = "SRF", name = "Svensk Räntefond"),
            Fund(fundId = "TMI", name = "Tillväxtmarknader Index"),
            Fund(fundId = "SSB", name = "Sverige Småbolag")
        )
        val transactions = values.map { (id, kr) -> Transaction(fundId = id, type = TransactionType.KOP, epochDay = SOLD_AT - 100, shares = 1.0, pricePerShare = kr) }
        val prices = values.filterKeys { it !in withoutPrice }.mapValues { (id, kr) -> FundPrice(id, SOLD_AT, kr) }
        val target = TargetPortfolio(listOf(TargetWeight("NGI", 0.7), TargetWeight("GHI", 0.3)))
        val pending = if (stage == MoveStage.MIDWAY) {
            val watch = SwitchWatch(id = 1, sellIsin = "SEEAF", sellFundName = "Europa Aktiefond", soldAtEpochDay = SOLD_AT, proceedsKr = 12_000.0, targetLevel = 4)
            listOf(SwitchPlanCalc.PendingProceeds(watch, level = 4, remainingKr = 12_000.0))
        } else {
            emptyList()
        }
        return view(TargetPortfolioSnapshot.of(target, funds, transactions, prices), pending, kept)
    }

    private enum class MoveStage { MIDWAY, NEARLY, DONE }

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
        composeRule.onNodeWithText("Flytten", substring = true).assertExists()
        composeRule.onNodeWithText("Svensk Räntefond", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `Flytten visar andelen beloppen det som ar pa vag och fonderna kvar att salja`() {
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(moveView())) } }

        composeRule.onNodeWithText("Flytten", substring = true).assertExists()
        composeRule.onNodeWithText("56 %", useUnmergedTree = true).assertExists()
        composeRule.onNode(hasContentDescription("Flyttat", substring = true), useUnmergedTree = true).assertExists()
        composeRule.onAllNodesWithText("Kvar att sälja", useUnmergedTree = true).assertCountEquals(2)
        composeRule.onNodeWithText(MoneyFormat.kr(51_600.0), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("På väg", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Sålt men inte köpt för än: Europa Aktiefond, ${MoneyFormat.kr(12_000.0)} den 1 december.", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Sverige Småbolag", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Äger du samma fond hos båda bankerna", substring = true).assertExists()
    }

    @Test
    fun `utan nagot pa vag visas inte raden Pa vag`() {
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(moveView(MoveStage.NEARLY))) } }

        composeRule.onNodeWithText("96 %", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("På väg", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Sålt men inte köpt", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `nar flytten ar klar visas varken kortet eller forklaringen`() {
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(moveView(MoveStage.DONE))) } }

        composeRule.onNodeWithText("Mål mot nuläge", substring = true).assertExists()
        composeRule.onNodeWithText("Flytten", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Äger du samma fond hos båda bankerna", substring = true).assertDoesNotExist()
    }

    @Test
    fun `Behall pa en fond kvar att salja skickar fonden (issue 356)`() {
        var kept: Pair<String, Boolean>? = null
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(moveView(MoveStage.NEARLY)), onKeepOutsideTarget = { id, k -> kept = id to k }) } }

        composeRule.onNodeWithText("Behåll").performScrollTo().performClick()
        assertEquals("SRF" to true, kept)
    }

    @Test
    fun `en behallen fond star i eget kort med Salj anda och flytten ar klar (issue 356)`() {
        var kept: Pair<String, Boolean>? = null
        composeRule.setContent {
            FonderTheme { MalportfoljContent(state = state(moveView(MoveStage.NEARLY, kept = setOf("SRF"))), onKeepOutsideTarget = { id, k -> kept = id to k }) }
        }

        composeRule.onNodeWithText("Flytten", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Behålls utanför målet", substring = true).performScrollTo().assertExists()
        composeRule.onNodeWithText("Svensk Räntefond", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("De här fonderna har du valt att ha kvar", substring = true).assertExists()
        composeRule.onNodeWithText("Sälj ändå").performScrollTo().performClick()
        assertEquals("SRF" to false, kept)
    }

    @Test
    fun `skärmdump med en behållen fond`() = composeRule.captureLightAndDark("Malportfolj_kept") {
        MalportfoljContent(state = state(moveView(MoveStage.NEARLY, kept = setOf("SRF"))))
    }

    @Test
    fun `en fond utan kurs i flytten namns och star kvar utan varde`() {
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(moveView(withoutPrice = setOf("TMI")))) } }

        composeRule.onNodeWithText("Kurs saknas för Tillväxtmarknader Index, så det räknas inte in än.", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText(MoneyFormat.kr(29_700.0), useUnmergedTree = true).assertExists()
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

    // --- Målet mot riskprofilen (HEM-20, #352 C) ---

    /** Mockupens granskning: nivå 4 70 %, nivå 5 15 %, nivå 6 15 % mot profilen 10/50/30/10 på nivå 3–6. */
    private val review = TargetRiskReview(
        RiskProfile(targetAllocation = mapOf(3 to 0.10, 4 to 0.50, 5 to 0.30, 6 to 0.10)),
        TargetRiskCalc.compute(mapOf("NGI" to 0.70, "NTE" to 0.15, "TMI" to 0.15), mapOf("NGI" to 4, "NTE" to 6, "TMI" to 5), mapOf(3 to 0.10, 4 to 0.50, 5 to 0.30, 6 to 0.10))!!
    )

    @Test
    fun `malet mot riskprofilen visar staplarna mot profilen meningen och Andra riskprofil`() {
        var opened = 0
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(view().copy(targetRisk = review)), onOpenRiskProfile = { opened++ }) } }

        composeRule.onNodeWithText("Målet mot riskprofilen").performScrollTo().assertExists()
        composeRule.onNodeWithText("Målet har pengarna på andra risknivåer än din riskprofil.").assertExists()
        composeRule.onNodeWithText("70,0 % · profil 50,0 %", substring = true, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Ändra riskprofil").performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `i linje med profilen star ingen mening och en okand andel sags ut`() {
        val inLine = TargetRiskReview(
            RiskProfile(targetAllocation = mapOf(4 to 1.0)),
            TargetRiskCalc.compute(mapOf("NGI" to 0.85, "NTE" to 0.15), mapOf("NGI" to 4), mapOf(4 to 1.0))!!
        )
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(view().copy(targetRisk = inLine))) } }

        composeRule.onNodeWithText("Målet mot riskprofilen").performScrollTo().assertExists()
        composeRule.onNodeWithText("Målet har", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("15,0 % av målet ligger i fonder utan känd risknivå och räknas inte.").assertExists()
    }

    @Test
    fun `har ingen fond i malet kand niva ritas inga staplar, bara den okanda andelen`() {
        val unknown = TargetRiskReview(
            RiskProfile(targetAllocation = mapOf(4 to 1.0)),
            TargetRiskCalc.compute(mapOf("NGI" to 1.0), emptyMap(), mapOf(4 to 1.0))!!
        )
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(view().copy(targetRisk = unknown))) } }

        composeRule.onNodeWithText("100,0 % av målet ligger i fonder utan känd risknivå och räknas inte.").performScrollTo().assertExists()
        composeRule.onNodeWithText("Nivå 4").assertDoesNotExist()
    }

    @Test
    fun `utan granskning finns inget kort`() {
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state()) } }

        composeRule.onNodeWithText("Målet mot riskprofilen").assertDoesNotExist()
    }

    @Config(qualifiers = "w390dp-h1400dp-xxhdpi")
    @Test
    fun `skärmdump med målet mot riskprofilen`() = composeRule.captureLightAndDark("Malportfolj_targetRisk") {
        MalportfoljContent(state = state(view().copy(targetRisk = review)))
    }

    /** Mockupens portfölj med säljrådet (ANA-17): Nordisk Global Index och Tillväxtmarknader Index utanför bandet. */
    private fun outOfBandView() = view().let { it.copy(rebalance = it.snapshot.advice(RebalanceGate(allowed = true))!!.rebalance) }

    @Test
    fun `utanfor bandet marks fonden och texten leder till Beslut`() {
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(outOfBandView())) } }

        composeRule.onAllNodesWithText("Utanför bandet", useUnmergedTree = true).assertCountEquals(2)
        composeRule.onNodeWithText(
            "Strecket visar målet. Tillväxtmarknader Index ligger utanför bandet 11,25–18,75 %. Beslut visar hur du ställer tillbaka."
        ).performScrollTo().assertExists()
        composeRule.onNodeWithText("Strecket visar målet. Fonderna i målet behöver du inte sälja: nästa insättning kan gå till dem som ligger under.")
            .assertDoesNotExist()
    }

    @Config(qualifiers = "w390dp-h1000dp-xxhdpi")
    @Test
    fun `skärmdump med en fond utanför bandet`() = composeRule.captureLightAndDark("Malportfolj_outOfBand") {
        MalportfoljContent(state = state(outOfBandView()))
    }

    @Config(qualifiers = "w390dp-h1000dp-xxhdpi")
    @Test
    fun `skärmdump med mål mot nuläge`() = composeRule.captureLightAndDark("Malportfolj_content") {
        MalportfoljContent(state = state())
    }

    @Test
    fun `utan kurs for nagot innehav visas ingen andel och ingen stapel`() {
        val all = setOf("NGI", "GHI", "SRF", "TMI", "SSB")
        composeRule.setContent { FonderTheme { MalportfoljContent(state = state(moveView(MoveStage.NEARLY, withoutPrice = all))) } }

        composeRule.onNodeWithText("Flytten", substring = true).assertExists()
        composeRule.onNodeWithText("flyttat", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("Flyttat", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Kurs saknas för Svensk Räntefond, så det räknas inte in än.", useUnmergedTree = true).assertExists()
    }

    @Config(qualifiers = "w390dp-h1000dp-xxhdpi")
    @Test
    fun `skärmdump med borttagen fond`() = composeRule.captureLightAndDark("Malportfolj_removed") {
        val target = TargetPortfolio(TestTargetPortfolio.target.weights.dropLast(1) + TargetWeight("BORTA", 0.15))
        MalportfoljContent(state = state(view(target = target)))
    }

    @Config(qualifiers = "w390dp-h1100dp-xxhdpi")
    @Test
    fun `skärmdump mitt i flytten`() = composeRule.captureLightAndDark("Malportfolj_move_midway") {
        MalportfoljContent(state = state(moveView()))
    }

    @Config(qualifiers = "w390dp-h1000dp-xxhdpi")
    @Test
    fun `skärmdump när flytten nästan är klar`() = composeRule.captureLightAndDark("Malportfolj_move_nearly") {
        MalportfoljContent(state = state(moveView(MoveStage.NEARLY)))
    }

    @Config(qualifiers = "w390dp-h1000dp-xxhdpi")
    @Test
    fun `skärmdump när flytten är klar`() = composeRule.captureLightAndDark("Malportfolj_move_done") {
        MalportfoljContent(state = state(moveView(MoveStage.DONE)))
    }

    @Test
    fun `skärmdump utan mål`() = composeRule.captureLightAndDark("Malportfolj_empty") {
        MalportfoljContent(state = state(view(target = null)))
    }

    private companion object {
        /** 2026-12-01 – Europa Aktiefond såldes då. */
        val SOLD_AT = LocalDate.of(2026, 12, 1).toEpochDay()
    }
}
