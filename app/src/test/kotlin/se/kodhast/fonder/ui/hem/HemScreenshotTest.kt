package se.kodhast.fonder.ui.hem

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import java.time.LocalDate
import kotlin.math.sin
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.usecase.CheaperAlternative
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.OpenSwitchWatch
import se.kodhast.fonder.domain.usecase.PendingDecisions
import se.kodhast.fonder.domain.usecase.PortfolioFeeCalc
import se.kodhast.fonder.domain.usecase.PortfolioReturnSeriesCalc
import se.kodhast.fonder.domain.usecase.PortfolioRiskCalc
import se.kodhast.fonder.domain.usecase.PortfolioRiskSource
import se.kodhast.fonder.domain.usecase.PortfolioTotalCalc
import se.kodhast.fonder.domain.usecase.RiskSummary
import se.kodhast.fonder.domain.usecase.SwitchPlanResolver
import se.kodhast.fonder.domain.usecase.TargetAdvice
import se.kodhast.fonder.domain.usecase.TaxCalc
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.isDrawn
import se.kodhast.fonder.ui.components.RiskCard
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.components.ENTITY_REFRESH_TAG

/**
 * Skärmdumpar ljust + mörkt av Översikten enligt mockupen (steg 3): resultatkortet (HEM-1), rådet
 * (HEM-13) och jämförelsen mot index överst, med något att göra och när inget väntar. Påhittade belopp.
 * Här ligger också rådets fyra lägen, resultatkortets etiketter, läsfelets "Försök igen" (NFR-6) och det
 * tomma lägets tre val (HEM-15) med en skärmdump.
 */
@RunWith(RobolectricTestRunner::class)
class HemScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val start = 20_300L

    private fun curve(slope: Double) = (0L until 60L).map { day -> (start + day) to slope * day + 0.01 * sin(day / 4.0) }

    private val decisions = PendingDecisions(
        switchPlan = (0..1).map { index ->
            SwitchPlanResolver.Suggestion(
                recordId = index.toLong(), planIndex = index, sellIsin = "SE_S$index", buyIsin = "SE_K$index",
                sellFundName = "Tillväxtmarknad Bred", buyFundName = "Global Indexfond A",
                fromLevel = 6, toLevel = 4, feeDeltaPercent = -0.5
            )
        },
        cheaperAlternatives = listOf(
            CheaperAlternative(
                suggestion = SwitchPlanResolver.Suggestion(
                    recordId = 9, planIndex = 0, sellIsin = "SE_SB", buyIsin = "SE_SBI",
                    sellFundName = "Sverige Småbolag", buyFundName = "Småbolag Index",
                    fromLevel = 5, toLevel = 5, feeDeltaPercent = -1.0, switchValueKr = 96_000.0, kind = SuggestionKind.FEE
                ),
                sellFeePercent = 1.40,
                buyFeePercent = 0.40
            )
        ),
        openWatches = listOf(OpenSwitchWatch(watchId = 1, sellFundName = "Tillväxtmarknad Bred", daysWaiting = 2, candidateCount = 3, proceedsKr = 18_400.0))
    ).withSwitches(emptyList(), LocalDate.ofEpochDay(start + 59))

    private val emptyPortfolio = HemUiState(portfolio = DetailUiState.Content(HemPortfolio(hasHoldings = false)))

    @Test
    fun `lasfel visar felet i stallet for nollor (NFR-6)`() {
        composeRule.setContent {
            FonderTheme { HemContent(state = HemUiState(portfolio = DetailUiState.Error(AppErrors.map(DataError.Database)), decisions = decisions)) }
        }
        composeRule.onNodeWithText("Kunde inte hämta uppgifterna").assertExists()
        composeRule.onNodeWithText("Appens data gick inte att läsa. Lämna skärmen och försök igen.").assertExists()
        composeRule.onNodeWithText("Ingen portfölj ännu").assertDoesNotExist()
        composeRule.onNodeWithText("0,00 kr", substring = true).assertDoesNotExist()
    }

    @Test
    fun `lasfel har ingen dragning, bara Forsok igen (NFR-6, UI-11)`() {
        // En dragning vid läsfel hade hämtat kurser i stället för att läsa om översikten.
        composeRule.setContent {
            FonderTheme { HemContent(state = HemUiState(portfolio = DetailUiState.Error(AppErrors.map(DataError.Database)))) }
        }
        composeRule.onNodeWithTag(ENTITY_REFRESH_TAG).assertDoesNotExist()
        composeRule.onNodeWithText("Försök igen").assertExists()
    }

    @Test
    fun `avgiftskortet sager hamtar medan fondfakta slas upp (NAV-6)`() {
        val unknownFees = PortfolioFeeCalc.Result(totalAnnualFeeKr = 0.0, byHolding = emptyList(), unknownFeeCount = 2)
        var metadataWorking by mutableStateOf(true)
        composeRule.setContent {
            FonderTheme {
                HemContent(
                    state = HemUiState(
                        portfolio = DetailUiState.Content(HemPortfolio(hasHoldings = true, feeSummary = unknownFees)),
                        metadataWorking = metadataWorking
                    )
                )
            }
        }
        composeRule.onNodeWithText("Hämtar avgifterna …").performScrollTo().assertIsDisplayed()
        metadataWorking = false
        composeRule.onNodeWithText("Hämtar avgifterna …").assertDoesNotExist()
    }

    @Test
    fun `lasfelets Forsok igen laser om oversikten (NFR-6)`() {
        var retries = 0
        composeRule.setContent {
            FonderTheme { HemContent(state = HemUiState(portfolio = DetailUiState.Error(AppErrors.map(DataError.Database))), onRetry = { retries++ }) }
        }
        composeRule.onNodeWithText("Försök igen").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun `tomt lage har tre vagar framat och aterstall gar till sakerhetskopian (HEM-15)`() {
        var opened = ""
        composeRule.setContent {
            FonderTheme {
                HemContent(
                    state = emptyPortfolio,
                    onWatchFund = { opened += "bevaka;" },
                    onImportHoldings = { opened += "import;" },
                    onOpenBackup = { opened += "backup;" }
                )
            }
        }
        composeRule.onNodeWithText("Ingen portfölj ännu").assertIsDisplayed()
        composeRule.onNodeWithText("Bevaka en fond").performScrollTo().performClick()
        composeRule.onNodeWithText("Importera innehav").performScrollTo().performClick()
        composeRule.onNodeWithText("Återställ från säkerhetskopia").performScrollTo().performClick()
        assertEquals("bevaka;import;backup;", opened)
    }

    @Test
    fun `skarmdump av Oversikten utan innehav`() = composeRule.captureLightAndDark("HemScreen_tom") {
        HemContent(state = emptyPortfolio)
    }

    // --- Rådet (HEM-13, mockup steg 3): det första som väntar, en knapp, länken när fler väntar ---

    private fun contentState(decisions: PendingDecisions, risk: RiskSummary? = null) = HemUiState(portfolio = DetailUiState.Content(HemPortfolio(hasHoldings = true, risk = risk)), decisions = decisions)

    private fun rows(decisions: PendingDecisions) = decisions.withSwitches(emptyList(), LocalDate.ofEpochDay(start + 59))

    @Test
    fun `ett salt byte ar radet och knappen oppnar bevakningen och lanken Beslut`() {
        var watchOpened: Long? = null
        var beslutOpened = 0
        composeRule.setContent {
            FonderTheme { HemContent(state = contentState(decisions), onOpenSwitchWatch = { watchOpened = it }, onOpenBeslut = { beslutOpened++ }) }
        }

        composeRule.onNodeWithText("GÖR NU").assertExists()
        composeRule.onNodeWithText("Välj vilken fond du köper för ${MoneyFormat.krWhole(18_400.0)}").assertExists()
        composeRule.onNodeWithText("Du sålde Tillväxtmarknad Bred för 2 dagar sedan. Pengarna ligger och väntar.").assertExists()
        // Bara ett råd: planens förslag och det billigare alternativet ligger i Beslut.
        composeRule.onNodeWithText("Byt ", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Välj köpfond").performScrollTo().performClick()
        assertEquals(1L, watchOpened)
        composeRule.onNodeWithText("3 råd till i Beslut").performScrollTo().performClick()
        assertEquals(1, beslutOpened)
    }

    @Test
    fun `salt i dag utan kant belopp och inget mer som vantar har ingen lank`() {
        val soldToday = rows(PendingDecisions(openWatches = listOf(OpenSwitchWatch(watchId = 5, sellFundName = "Energi Norden", daysWaiting = 0, candidateCount = 2))))
        composeRule.setContent { FonderTheme { HemContent(state = contentState(soldToday)) } }

        composeRule.onNodeWithText("Välj vilken fond du köper").assertExists()
        composeRule.onNodeWithText("Du sålde Energi Norden i dag. Pengarna ligger och väntar.").assertExists()
        composeRule.onNodeWithText("råd till i Beslut", substring = true).assertDoesNotExist()
    }

    @Test
    fun `salt for en dag sedan ar singular`() {
        val soldYesterday = rows(PendingDecisions(openWatches = listOf(OpenSwitchWatch(watchId = 5, sellFundName = "Energi Norden", daysWaiting = 1, candidateCount = 2))))
        composeRule.setContent { FonderTheme { HemContent(state = contentState(soldYesterday)) } }

        composeRule.onNodeWithText("Du sålde Energi Norden för 1 dag sedan. Pengarna ligger och väntar.").assertExists()
    }

    @Test
    fun `planens forslag ar radet nar inget ar salt och Visa radet oppnar Beslut`() {
        var beslutOpened = 0
        val plan = rows(
            PendingDecisions(
                switchPlan = listOf(
                    // Kvitterat i Facit: väntar inte, så nästa förslag är rådet.
                    decisions.switchPlan[0].copy(followed = true),
                    decisions.switchPlan[1].copy(sellFundName = "Energi Norden", buyFundName = "Räntefond Kort", switchValueKr = 12_500.0)
                )
            )
        )
        composeRule.setContent { FonderTheme { HemContent(state = contentState(plan), onOpenBeslut = { beslutOpened++ }) } }

        composeRule.onNodeWithText("Byt Energi Norden till Räntefond Kort").assertExists()
        composeRule.onNodeWithText("Flytta ${MoneyFormat.kr(12_500.0)}. Då kommer du närmare ditt mål.").assertExists()
        composeRule.onNodeWithText("råd till i Beslut", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Visa rådet").performScrollTo().performClick()
        assertEquals(1, beslutOpened)
    }

    @Test
    fun `ett billigare alternativ namner besparingen per ar`() {
        val cheaper = rows(PendingDecisions(cheaperAlternatives = decisions.cheaperAlternatives))
        composeRule.setContent { FonderTheme { HemContent(state = contentState(cheaper)) } }

        composeRule.onNodeWithText("Byt Sverige Småbolag till Småbolag Index").assertExists()
        val savings = decisions.cheaperAlternatives.single().annualSavingsKr!!
        composeRule.onNodeWithText("Samma slags fond, ca ${MoneyFormat.krWhole(savings)} billigare per år.").assertExists()
        composeRule.onNodeWithText("Visa rådet").assertExists()
    }

    @Test
    fun `inget vantar och portfoljen ligger i linje med malet ger Gor ingenting`() {
        val inLine = PortfolioRiskSource.summary(
            PortfolioRiskSource.RiskBase(RiskProfile(targetAllocation = mapOf(3 to 0.5, 4 to 0.5)), mapOf(3 to 48.0, 4 to 52.0), emptyMap()),
            emptyList()
        )!!
        composeRule.setContent { FonderTheme { HemContent(state = contentState(PendingDecisions(), risk = inLine)) } }

        composeRule.onNodeWithText("Gör ingenting").assertExists()
        composeRule.onNodeWithText("Dina fonder ligger rätt mot ditt mål. Appen säger till när något behöver göras.").assertExists()
        composeRule.onNodeWithText("GÖR NU").assertDoesNotExist()
        composeRule.onNodeWithText("Visa rådet").assertDoesNotExist()
    }

    @Test
    fun `inget vantar men portfoljen ligger inte i linje sager bara att inget rad vantar`() {
        composeRule.setContent { FonderTheme { HemContent(state = contentState(PendingDecisions(), risk = risk)) } }

        composeRule.onNodeWithText("Gör ingenting").assertExists()
        composeRule.onNodeWithText("Inget råd väntar just nu. Appen säger till när något behöver göras.").assertExists()
        composeRule.onNodeWithText("ligger rätt mot ditt mål", substring = true).assertDoesNotExist()
    }

    @Test
    fun `utan riskprofil sager Gor ingenting bara att inget rad vantar`() {
        composeRule.setContent { FonderTheme { HemContent(state = contentState(PendingDecisions())) } }

        composeRule.onNodeWithText("Inget råd väntar just nu. Appen säger till när något behöver göras.").assertExists()
    }

    @Test
    fun `med en malportfolj och inget salt byte visar radet vart nasta insattning ska`() {
        var beslutOpened = 0
        val advice = TargetAdvice(nextFundName = "Tillväxtmarknader Index", nextUnderKr = 8490.0)
        composeRule.setContent {
            FonderTheme { HemContent(state = contentState(PendingDecisions(targetAdvice = advice)), onOpenBeslut = { beslutOpened++ }) }
        }

        composeRule.onNodeWithText("Sätt nästa insättning i Tillväxtmarknader Index.").assertExists()
        composeRule.onNodeWithText("Gör ingenting").assertDoesNotExist()
        composeRule.onNodeWithText("GÖR NU").assertDoesNotExist()
        composeRule.onNodeWithText("Visa rådet").performScrollTo().performClick()
        assertEquals(1, beslutOpened)
    }

    @Test
    fun `ett salt byte gar fore malportfoljens rad`() {
        val advice = TargetAdvice(nextFundName = "Tillväxtmarknader Index", nextUnderKr = 8490.0)
        val sold = rows(PendingDecisions(openWatches = decisions.openWatches, targetAdvice = advice))
        composeRule.setContent { FonderTheme { HemContent(state = contentState(sold)) } }

        composeRule.onNodeWithText("GÖR NU").assertExists()
        composeRule.onNodeWithText("Sätt nästa insättning i Tillväxtmarknader Index.").assertDoesNotExist()
    }

    @Test
    fun `utan malportfolj och bytesforslag ar radet att satta en malportfolj`() {
        var setOpened = 0
        composeRule.setContent {
            FonderTheme {
                HemContent(
                    state = contentState(PendingDecisions(targetAdvice = TargetAdvice(noTarget = true))),
                    onSetTargetPortfolio = { setOpened++ }
                )
            }
        }

        composeRule.onNodeWithText("GÖR NU").assertExists()
        composeRule.onNodeWithText("Bestäm hur du vill fördela ditt sparande.").assertExists()
        composeRule.onNodeWithText("Gör ingenting").assertDoesNotExist()
        composeRule.onNodeWithText("Sätt målportfölj").performScrollTo().performClick()
        assertEquals(1, setOpened)
    }

    @Test
    fun `skarmdump av radet att satta en malportfolj`() = composeRule.captureLightAndDark("HemScreen_noTarget") {
        HemContent(state = contentState(PendingDecisions(targetAdvice = TargetAdvice(noTarget = true))))
    }

    @Test
    fun `ett salt byte gar fore radet att satta en malportfolj`() {
        val sold = rows(PendingDecisions(openWatches = decisions.openWatches, targetAdvice = TargetAdvice(noTarget = true)))
        composeRule.setContent { FonderTheme { HemContent(state = contentState(sold)) } }

        composeRule.onNodeWithText("GÖR NU").assertExists()
        composeRule.onNodeWithText("Bestäm hur du vill fördela ditt sparande.").assertDoesNotExist()
    }

    @Test
    fun `utanfor bandet ar radet att stalla tillbaka med summan att salja`() {
        // ANA-17, mockup R3: samma rubrik som Beslut, en kortare mening.
        var beslutOpened = 0
        val advice = TargetAdvice(nextFundName = "Tillväxtmarknader Index", nextUnderKr = 8490.0, rebalance = TestTargetPortfolio.rebalance)
        composeRule.setContent {
            FonderTheme { HemContent(state = contentState(PendingDecisions(targetAdvice = advice)), onOpenBeslut = { beslutOpened++ }) }
        }

        composeRule.onNodeWithText("GÖR NU").assertExists()
        composeRule.onNodeWithText("Ställ tillbaka portföljen till målet.").assertExists()
        composeRule.onNodeWithText("Nordisk Global Index ligger utanför bandet 65–75 %. Sälj ${MoneyFormat.kr(13_800.0)} och köp i 2 andra fonder.").assertExists()
        composeRule.onNodeWithText("Sätt nästa insättning i Tillväxtmarknader Index.").assertDoesNotExist()
        composeRule.onNodeWithText("Visa rådet").performScrollTo().performClick()
        assertEquals(1, beslutOpened)
    }

    // --- Resultatkortet (HEM-1, mockup steg 3) ---

    private fun resultState(value: Double, netDeposits: Double, gain: Double?, partial: Boolean = false) = HemUiState(
        portfolio = DetailUiState.Content(
            HemPortfolio(
                hasHoldings = true,
                totalInvested = netDeposits,
                totalValue = value,
                totalGainLoss = value - netDeposits,
                totalGainLossFraction = 0.01,
                total = PortfolioTotalCalc.Result(netDepositsKr = netDeposits, totalGainKr = gain, totalGainFraction = null, moneyWeightedAnnualReturn = null, partial = partial, ageDays = 100)
            )
        )
    )

    @Test
    fun `resultatkortet sager du har tjanat eller tappat efter totalresultatets tecken`() {
        var state by mutableStateOf(resultState(412_860.0, 380_000.0, 32_860.0))
        composeRule.setContent { FonderTheme { HemContent(state = state) } }

        composeRule.onNodeWithText("Du har tjänat").assertExists()
        composeRule.onNodeWithText("Dina fonder är värda ${MoneyFormat.kr(412_860.0)}. Du har satt in ${MoneyFormat.kr(380_000.0)}.").assertExists()
        state = resultState(95_880.0, 100_000.0, -4_120.0)
        composeRule.onNodeWithText("Du har tappat").assertExists()
        composeRule.onNodeWithText(MoneyFormat.kr(4_120.0)).assertExists()
        composeRule.onNodeWithText("Du har tjänat").assertDoesNotExist()
    }

    @Test
    fun `saknas kurs for nagot innehav visas inget resultat utan Kurs saknas annu`() {
        composeRule.setContent { FonderTheme { HemContent(state = resultState(60_000.0, 50_000.0, gain = null, partial = true)) } }

        composeRule.onNodeWithText("Du har", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Totalt värde").assertExists()
        composeRule.onAllNodesWithText("Kurs saknas ännu").assertCountEquals(2)
    }

    @Test
    fun `översikten med rådet och jämförelsen`() = composeRule.captureLightAndDark(
        "HemScreen_oversikt",
        ready = { isDrawn(hasContentDescription("Avkastningsdiagram", substring = true)) }
    ) {
        HemContent(
            state = HemUiState(
                portfolio = DetailUiState.Content(
                    HemPortfolio(
                        hasHoldings = true,
                        totalInvested = 374_646.0,
                        totalValue = 412_860.0,
                        totalGainLoss = 38_214.0,
                        totalGainLossFraction = 0.102,
                        total = PortfolioTotalCalc.Result(netDepositsKr = 380_000.0, totalGainKr = 32_860.0, totalGainFraction = 0.0865, moneyWeightedAnnualReturn = 0.058, partial = false, ageDays = 790),
                        navEpochDay = start + 59,
                        returnSeries = PortfolioReturnSeriesCalc.Result(points = curve(0.002), partial = false),
                        benchmarkSeries = BenchmarkSeries(fundName = "Global Index", points = curve(0.0015).toImmutableList()),
                        purchaseEpochDays = persistentListOf(start + 20)
                    )
                ),
                decisions = decisions
            )
        )
    }

    @Test
    fun `översikten när inget väntar`() = composeRule.captureLightAndDark(
        "HemScreen_lugn",
        ready = { isDrawn(hasContentDescription("Avkastningsdiagram", substring = true)) }
    ) {
        HemContent(
            state = HemUiState(
                portfolio = DetailUiState.Content(
                    HemPortfolio(
                        hasHoldings = true,
                        totalInvested = 98_000.0,
                        totalValue = 95_880.0,
                        totalGainLoss = -2_120.0,
                        totalGainLossFraction = -0.0216,
                        total = PortfolioTotalCalc.Result(netDepositsKr = 100_000.0, totalGainKr = -4_120.0, totalGainFraction = -0.0412, moneyWeightedAnnualReturn = null, partial = false, ageDays = 200),
                        navEpochDay = start + 59,
                        returnSeries = PortfolioReturnSeriesCalc.Result(points = curve(-0.0005), partial = false),
                        benchmarkSeries = BenchmarkSeries(fundName = "Global Index", points = curve(0.0003).toImmutableList()),
                        purchaseEpochDays = persistentListOf(start + 20)
                    )
                )
            )
        )
    }

    // --- Schablonskatt i ISK/KF (HEM-16, issue #199) ---

    /** Mockupens värden: snittunderlag 500 000 kr, 300 000 kr skattefritt → ca 2 130 kr, värde per 2026-10-20 (samma år som skatten). */
    private val iskPortfolio = HemUiState(
        portfolio = DetailUiState.Content(
            HemPortfolio(
                hasHoldings = true,
                totalInvested = 450_000.0,
                totalValue = 512_340.0,
                totalGainLoss = 62_340.0,
                totalGainLossFraction = 0.139,
                total = PortfolioTotalCalc.Result(netDepositsKr = 450_000.0, totalGainKr = 62_340.0, totalGainFraction = 0.139, moneyWeightedAnnualReturn = 0.061, partial = false, ageDays = 800),
                navEpochDay = LocalDate.of(2026, 10, 20).toEpochDay(),
                iskTax = TaxCalc.iskTax(2026, listOf(480_000.0, 495_000.0, 510_000.0, 515_000.0), 0.0)
            )
        )
    )

    @Test
    fun `isk-kortet visar schablonskatten med underlag och formel (HEM-16)`() {
        composeRule.setContent { FonderTheme { HemContent(state = iskPortfolio) } }
        // Skatten står under "Mer om resultatet" (mockup steg 3).
        composeRule.onNodeWithText("Schablonskatt 2026").assertDoesNotExist()
        composeRule.onNodeWithText("Mer om resultatet").performClick()
        composeRule.onNodeWithText("Schablonskatt 2026").assertExists()
        composeRule.onNodeWithText("ca ${MoneyFormat.krWhole(-2_130.0)}").assertExists()
        composeRule.onNodeWithText("snittunderlag ${MoneyFormat.krWhole(500_000.0)} · ${MoneyFormat.krWhole(300_000.0)} skattefritt").assertExists()
        composeRule.onNodeWithText("Schablonskatt = (snittunderlag − ${MoneyFormat.krWhole(300_000.0)}) × 3,55 % × 30 %.", substring = true).assertExists()
    }

    @Test
    fun `utan isk-skatt visas ingen schablonskatterad (HEM-16)`() {
        composeRule.setContent { FonderTheme { HemContent(state = HemUiState(portfolio = DetailUiState.Content(HemPortfolio(hasHoldings = true, totalValue = 1_000.0, totalGainLossFraction = 0.0)))) } }
        composeRule.onNodeWithText("Schablonskatt", substring = true).assertDoesNotExist()
    }

    @Test
    fun `skarmdump av totalkortet med schablonskatt i ISK`() = composeRule.captureLightAndDark(
        "HemScreen_isk",
        // Utan beröring: en klickning lämnar en ripple som inte ritas likadant varje gång.
        prepare = { onNodeWithText("Mer om resultatet").performSemanticsAction(SemanticsActions.OnClick) }
    ) {
        HemContent(state = iskPortfolio)
    }

    // --- Riskkortet (HEM-7, issue #238, mockup C2) ---

    /** Mockupens påhittade läge: mål 20/35/45 på nivå 2–4, för mycket på 4 och 5, planen flyttar 17 000 kr. */
    private val risk = PortfolioRiskSource.summary(
        PortfolioRiskSource.RiskBase(
            riskProfile = RiskProfile(targetAllocation = mapOf(2 to 0.20, 3 to 0.35, 4 to 0.45)),
            valueByLevelKr = mapOf(2 to 8_000.0, 3 to 26_000.0, 4 to 52_000.0, 5 to 14_000.0),
            pendingProceedsByLevel = emptyMap()
        ),
        listOf(
            SwitchPlanResolver.Suggestion(
                recordId = 1, planIndex = 0, sellIsin = "SE_S", buyIsin = "SE_K", sellFundName = "Sverige Småbolag",
                buyFundName = "Räntefond Kort", fromLevel = 5, toLevel = 2, feeDeltaPercent = -1.1, switchValueKr = 12_500.0
            ),
            SwitchPlanResolver.Suggestion(
                recordId = 2, planIndex = 1, sellIsin = "SE_E", buyIsin = "SE_R", sellFundName = "Energi Norden",
                buyFundName = "Räntefond Bred", fromLevel = 4, toLevel = 3, feeDeltaPercent = -0.2, switchValueKr = 4_500.0
            )
        )
    )!!

    private val riskPortfolioRisk = PortfolioRiskCalc.Result(weightedAverageRisk = 3.72, includedValueKr = 100_000.0, excludedCount = 0)

    @Test
    fun `riskkortet visar laget en stapel per niva med mal och summan att flytta`() {
        composeRule.setContent { FonderTheme { RiskCard(risk = risk, portfolioRisk = riskPortfolioRisk) } }
        composeRule.onNodeWithText("Du har mer risk än ditt mål").assertExists()
        composeRule.onNodeWithText("Flytta ca ${MoneyFormat.krWhole(17_000.0)} så är du framme.").assertExists()
        composeRule.onNode(hasContentDescription("Nivå 4: ${MoneyFormat.percent(0.52)}, mål ${MoneyFormat.percent(0.45)}")).assertExists()
        composeRule.onNode(hasContentDescription("Nivå 5: ${MoneyFormat.percent(0.14)}, mål ${MoneyFormat.percent(0.0)}")).assertExists()
        // Nivåer utan mål och innehav visas inte.
        composeRule.onNode(hasContentDescription("Nivå 1", substring = true)).assertDoesNotExist()
    }

    @Test
    fun `riskkortet i linje namner ingen summa att flytta`() {
        val inLine = PortfolioRiskSource.summary(
            PortfolioRiskSource.RiskBase(RiskProfile(targetAllocation = mapOf(3 to 0.5, 4 to 0.5)), mapOf(3 to 48.0, 4 to 52.0), emptyMap()),
            emptyList()
        )!!
        composeRule.setContent { FonderTheme { RiskCard(risk = inLine, portfolioRisk = riskPortfolioRisk) } }
        composeRule.onNodeWithText("Du ligger i linje med ditt mål").assertExists()
        composeRule.onNodeWithText("Flytta ca", substring = true).assertDoesNotExist()
    }

    @Test
    fun `riskkortet sager nar planen inte racker hela vagen`() {
        val partial = PortfolioRiskSource.summary(
            PortfolioRiskSource.RiskBase(RiskProfile(targetAllocation = mapOf(2 to 0.5, 4 to 0.5)), mapOf(2 to 30_000.0, 4 to 70_000.0), emptyMap()),
            listOf(
                SwitchPlanResolver.Suggestion(
                    recordId = 1, planIndex = 0, sellIsin = "SE_S", buyIsin = "SE_K", sellFundName = "S",
                    buyFundName = "K", fromLevel = 4, toLevel = 2, feeDeltaPercent = 0.0, switchValueKr = 10_000.0
                )
            )
        )!!
        composeRule.setContent { FonderTheme { RiskCard(risk = partial, portfolioRisk = riskPortfolioRisk) } }
        composeRule.onNodeWithText("Bytesplanen flyttar ca ${MoneyFormat.krWhole(10_000.0)}. Det räcker inte hela vägen till målet.").assertExists()
        composeRule.onNodeWithText("så är du framme", substring = true).assertDoesNotExist()
    }

    @Test
    fun `skarmdump av riskkortet`() = composeRule.captureLightAndDark("HemScreen_riskkort") {
        RiskCard(risk = risk, portfolioRisk = riskPortfolioRisk)
    }
}
