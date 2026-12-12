package se.kodhast.fonder.ui.fond

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertEquals
import org.junit.Test
import se.kodhast.fonder.domain.usecase.FeeComparisonCalc
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc
import se.kodhast.fonder.domain.usecase.SwitchPlanResolver
import se.kodhast.fonder.testing.testAnalysis
import se.kodhast.fonder.testing.testFundMetadata
import se.kodhast.ui.common.DetailUiState

/**
 * Rådet överst i Fonddetalj (ANA-10, mockup steg 4): planens rad i planens ordning före ett billigare alternativ,
 * bara förslag som väntar, "Behåll" bara när jämförelsen inte hittade något billigare och planen inte nämner
 * fonden, och annars skälet till att inget råd ges.
 */
class FundAdviceTest {

    private val holding = FundDetail(fundName = "Global Indexfond A", isin = THIS, analysis = testAnalysis(), netInvested = 25_000.0, firstPurchaseEpochDay = 20_000)

    private fun plan(index: Int, sell: String = THIS, buy: String = OTHER, followed: Boolean = false, inProgress: Boolean = false) = SwitchPlanResolver.Suggestion(
        recordId = index.toLong(),
        planIndex = index,
        sellIsin = sell,
        buyIsin = buy,
        sellFundName = sell,
        buyFundName = buy,
        fromLevel = 4,
        toLevel = 5,
        feeDeltaPercent = -0.1,
        followed = followed,
        inProgress = inProgress
    )

    private val alternative = FeeComparisonCalc.Alternative(testFundMetadata(CHEAPER, name = "Global Index Billig", risk = 4), candidateFeePercent = 0.2, annualSavingsKr = 120.0)

    private fun state(
        detail: FundDetail = holding,
        planRows: List<SwitchPlanResolver.Suggestion> = emptyList(),
        planSize: Int = planRows.size,
        fee: FeeComparisonUiState? = null,
        recorded: Map<String, RecordedFeeSwitch> = emptyMap(),
        dismissedPlan: Int = 0,
        dismissedFee: Int = 0,
        depa: Boolean = false,
        hasTarget: Boolean = false,
        planOff: Boolean = false
    ) = FondDetaljUiState(
        fund = DetailUiState.Content(detail),
        switchPlan = persistentListOf(*planRows.toTypedArray()),
        planSize = planSize,
        feeComparison = fee,
        recordedFeeSwitches = persistentMapOf(*recorded.toList().toTypedArray()),
        dismissedPlanCount = dismissedPlan,
        dismissedFeeCount = dismissedFee,
        depa = depa,
        hasTarget = hasTarget,
        planOff = planOff
    )

    private val found = FeeComparisonUiState.Found(persistentListOf(alternative))

    @Test
    fun `planens forsta vantande rad gar fore ett billigare alternativ och bar planens numrering`() {
        val advice = state(planRows = listOf(plan(2, followed = true), plan(1)), planSize = 3, fee = found).fundAdvice()
        assertEquals(FundAdvice.Plan(plan(1), sellingThisFund = true, step = 2, steps = 3), advice)
    }

    @Test
    fun `fonden pa koparsidan ar ett rad dar fonden inte saljs`() {
        val advice = state(planRows = listOf(plan(0, sell = OTHER, buy = THIS)), planSize = 2).fundAdvice() as FundAdvice.Plan
        assertEquals(false, advice.sellingThisFund)
        assertEquals(1, advice.step)
        assertEquals(2, advice.steps)
    }

    @Test
    fun `ett billigare alternativ nar planen inte har nagot som vantar`() {
        val recorded = mapOf(CHEAPER to RecordedFeeSwitch(recordId = 7, followed = false))
        val advice = state(planRows = listOf(plan(0, inProgress = true)), fee = found, recorded = recorded).fundAdvice()
        assertEquals(FundAdvice.Fee(alternative, RecordedFeeSwitch(7, false)), advice)
    }

    @Test
    fun `behall bara nar inget ar billigare och planen inte namner fonden`() {
        assertEquals(FundAdvice.Keep, state(fee = FeeComparisonUiState.NoCheaperAlternative).fundAdvice())
        // Ett överhoppat byte är också planens: då är "inget byte föreslås" inte sant.
        assertEquals(FundAdvice.None(NoAdviceReason.DISMISSED), state(fee = FeeComparisonUiState.NoCheaperAlternative, dismissedPlan = 1).fundAdvice())
        // I depå ges ingen plan alls – där sägs skatten som förut.
        assertEquals(FundAdvice.None(NoAdviceReason.DEPA), state(fee = FeeComparisonUiState.NoCheaperAlternative, depa = true).fundAdvice())
        // En fond man inte äger kan man inte behålla.
        assertEquals(
            FundAdvice.None(NoAdviceReason.NOT_A_HOLDING),
            state(detail = holding.copy(analysis = null, netInvested = null), fee = FeeComparisonUiState.NoCheaperAlternative).fundAdvice()
        )
        // Aldrig "Behåll" ovanför en säljsignal (ANA-3).
        assertEquals(
            FundAdvice.None(NoAdviceReason.PLAN_NONE),
            state(detail = holding.copy(analysis = testAnalysis(status = FundAnalysisCalc.SignalLevel.ROD)), fee = FeeComparisonUiState.NoCheaperAlternative).fundAdvice()
        )
        assertEquals(
            FundAdvice.Keep,
            state(detail = holding.copy(analysis = testAnalysis(status = FundAnalysisCalc.SignalLevel.GUL)), fee = FeeComparisonUiState.NoCheaperAlternative).fundAdvice()
        )
    }

    @Test
    fun `ett innehav utan analys ar fortfarande ett innehav`() {
        // Kort historik eller ingen kurs: analysen saknas men fonden ägs – aldrig "ges bara för fonder du äger".
        assertEquals(FundAdvice.Hidden, state(detail = holding.copy(analysis = null)).fundAdvice())
        assertEquals(FundAdvice.Plan(plan(0), true, 1, 1), state(detail = holding.copy(analysis = null), planRows = listOf(plan(0))).fundAdvice())
    }

    @Test
    fun `utan forslag sags skalet`() {
        assertEquals(FundAdvice.None(NoAdviceReason.FEE_LOADING), state(fee = FeeComparisonUiState.Loading).fundAdvice())
        assertEquals(FundAdvice.None(NoAdviceReason.FEE_UNAVAILABLE), state(fee = FeeComparisonUiState.Unavailable).fundAdvice())
        assertEquals(FundAdvice.None(NoAdviceReason.NOT_A_HOLDING), state(detail = holding.copy(analysis = null, netInvested = null)).fundAdvice())
        assertEquals(
            FundAdvice.None(NoAdviceReason.FOLLOWED),
            state(planRows = listOf(plan(0, followed = true)), fee = FeeComparisonUiState.NoCheaperAlternative).fundAdvice()
        )
        val allFollowed = mapOf(CHEAPER to RecordedFeeSwitch(recordId = 7, followed = true))
        assertEquals(FundAdvice.None(NoAdviceReason.FOLLOWED), state(fee = found, recorded = allFollowed).fundAdvice())
        assertEquals(FundAdvice.None(NoAdviceReason.DISMISSED), state(fee = FeeComparisonUiState.Found(persistentListOf()), dismissedFee = 1).fundAdvice())
    }

    @Test
    fun `med en malportfolj sags att forslagen inte visas och ett pagaende byte star kvar (SET-12)`() {
        // ViewModeln lämnar bara pågående byten och ingen jämförelse – då är skälet målportföljen, inte "Behåll" eller inget kort.
        assertEquals(FundAdvice.None(NoAdviceReason.TARGET), state(hasTarget = true).fundAdvice())
        assertEquals(FundAdvice.None(NoAdviceReason.TARGET), state(detail = holding.copy(analysis = null, netInvested = null), hasTarget = true).fundAdvice())
        // Ett sålt byte som väntar på köp (BYT-1) är redan följt, med eller utan mål.
        assertEquals(FundAdvice.None(NoAdviceReason.FOLLOWED), state(planRows = listOf(plan(0, inProgress = true)), hasTarget = true).fundAdvice())
        // Depå/AF säger skatten som förut – planen ges inte där oavsett mål.
        assertEquals(FundAdvice.None(NoAdviceReason.DEPA), state(depa = true, hasTarget = true).fundAdvice())
    }

    @Test
    fun `med bytesforslagen av sags det i stallet for att planen inte foreslar nagot (SET-14)`() {
        // Issue #352: utan mål och med reglaget av räknas ingen plan – "planen föreslår inget" vore fel skäl.
        assertEquals(
            FundAdvice.None(NoAdviceReason.PLAN_OFF),
            state(detail = holding.copy(analysis = testAnalysis(status = FundAnalysisCalc.SignalLevel.ROD)), fee = FeeComparisonUiState.NoCheaperAlternative, planOff = true).fundAdvice()
        )
        // Ett billigare alternativ står kvar med reglaget av, och "Behåll" gäller fortfarande jämförelsen.
        assertEquals(FundAdvice.Fee(alternative, null), state(fee = found, planOff = true).fundAdvice())
        assertEquals(FundAdvice.Keep, state(fee = FeeComparisonUiState.NoCheaperAlternative, planOff = true).fundAdvice())
    }

    @Test
    fun `inget kort innan jamforelsen startat eller for en borshandlad fond utan plan`() {
        assertEquals(FundAdvice.Hidden, state().fundAdvice())
        assertEquals(FundAdvice.Hidden, state(detail = holding.copy(etf = true)).fundAdvice())
        // En ETF som planen nämner får rådet som vilken fond som helst.
        assertEquals(FundAdvice.Plan(plan(0), true, 1, 1), state(detail = holding.copy(etf = true), planRows = listOf(plan(0))).fundAdvice())
    }

    private companion object {
        const val THIS = "SE0000000001"
        const val OTHER = "SE0000000002"
        const val CHEAPER = "SE0000000003"
    }
}
