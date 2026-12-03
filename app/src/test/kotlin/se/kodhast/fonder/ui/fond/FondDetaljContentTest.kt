package se.kodhast.fonder.ui.fond

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import kotlin.math.sin
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.usecase.FeeComparisonCalc
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc
import se.kodhast.fonder.domain.usecase.ManualFee
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.SwitchPlanResolver
import se.kodhast.fonder.domain.usecase.TaxCalc
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.contracts
import se.kodhast.fonder.testing.isDrawn
import se.kodhast.fonder.testing.testAnalysis
import se.kodhast.fonder.testing.testFundMetadata
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.components.ENTITY_REFRESH_TAG
import se.kodhast.ui.testing.runDetailScreenContract

/**
 * Fonddetalj på detaljramen i JVM med Robolectric: ramens kontrakt (laddning, läsfel med "Försök igen",
 * "finns inte längre" utan knapp, innehåll med tillbakapil, NFR-6), fondens namn i toppraden (NAV-2),
 * dra ned för att uppdatera (UI-11) och skärmdumpar ljust + mörkt av innehåll, laddning och fel enligt
 * mockupen. Innehavskortet och rådet (ANA-10, mockup steg 4) i sina lägen. Påhittade fonder och kurser.
 */
@RunWith(RobolectricTestRunner::class)
class FondDetaljContentTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val end = LocalDate.of(2026, 10, 9).toEpochDay()

    /** Tre månaders påhittade kurser kring 300 kr med en svag uppåttrend, senaste först (som ViewModeln levererar). */
    private val prices = (0L until 90L).map { day ->
        FundPrice(fundId = FUND_ID, epochDay = end - 89 + day, nav = 300.0 + 0.4 * day + 4 * sin(day / 3.0), currency = "SEK")
    }.sortedByDescending { it.epochDay }.toImmutableList()

    /** Mockupens innehav (steg 4): köpt för 30 000 kr, värt 34 250 kr den 9 oktober. */
    private val fund = FundDetail(
        fundName = "Global Indexfond A",
        isin = "SE0000000001",
        prices = prices,
        firstPurchaseEpochDay = end - 60,
        netInvested = 30_000.0,
        holdingValue = 34_250.0,
        holdingNavEpochDay = end,
        purchaseEpochDays = persistentListOf(end - 60),
        analysis = testAnalysis(navDay = LocalDate.ofEpochDay(end), status = FundAnalysisCalc.SignalLevel.GRON)
    )

    private val suggestion = SwitchPlanResolver.Suggestion(
        planIndex = 0,
        sellIsin = "SE0000000001",
        sellFundName = "Global Indexfond A",
        buyIsin = "SE0000000002",
        buyFundName = "Sverige Småbolag B",
        fromLevel = 4,
        toLevel = 5,
        switchValueKr = 10_000.0,
        feeDeltaPercent = -0.1,
        recordId = 1L
    )

    private val content = FondDetaljUiState(
        fund = DetailUiState.Content(fund),
        riskLevel = 4,
        switchPlan = persistentListOf(suggestion),
        planSize = 2,
        feeComparison = FeeComparisonUiState.NoCheaperAlternative
    )

    /** Planens steg 2 där fonden är köpsidan: pengarna kommer från Energi Norden. */
    private val buyStep = suggestion.copy(
        planIndex = 1,
        recordId = 2,
        sellIsin = "SE0000000009",
        sellFundName = "Energi Norden",
        buyIsin = "SE0000000001",
        buyFundName = "Global Indexfond A",
        fromLevel = 6,
        toLevel = 4
    )

    /** Samma innehav med förlust: köpt för 30 000 kr, värt 27 600 kr. */
    private val lossContent = content.copy(fund = DetailUiState.Content(fund.copy(holdingValue = 27_600.0)))

    /** En bevakad fond som inte ägs: inget innehav, ingen analys, ingen jämförelse. */
    private val watchedContent = FondDetaljUiState(
        fund = DetailUiState.Content(fund.copy(firstPurchaseEpochDay = null, netInvested = null, holdingValue = null, holdingNavEpochDay = null, analysis = null)),
        riskLevel = 4
    )

    /** Inget i planen, inget billigare: "Behåll fonden". */
    private val keepContent = content.copy(switchPlan = persistentListOf(), planSize = 0)

    private val cheaper = FeeComparisonCalc.Alternative(
        candidate = testFundMetadata("SE0000000003", name = "Global Index Billig", risk = 4),
        candidateFeePercent = 0.2,
        annualSavingsKr = 120.0
    )

    /** Planen nämner inte fonden, men ett billigare alternativ med inspelad rad finns. */
    private val feeContent = keepContent.copy(
        feeComparison = FeeComparisonUiState.Found(persistentListOf(cheaper)),
        recordedFeeSwitches = persistentMapOf("SE0000000003" to RecordedFeeSwitch(recordId = 7, followed = false))
    )

    /** Rådet är planens steg 1; under Varför? ligger steg 2 (fonden köps), ett billigare alternativ och ett överhoppat förslag. */
    private val whyContent = content.copy(
        switchPlan = persistentListOf(suggestion, buyStep),
        feeComparison = FeeComparisonUiState.Found(persistentListOf(cheaper)),
        dismissedPlanCount = 1
    )

    @Test
    fun `Fonddetalj följer detaljramens kontrakt utan Redigera`() {
        composeRule.runDetailScreenContract(
            environment = contracts,
            value = fund,
            valueText = "Global Indexfond A",
            editable = false
        ) { state, onRetry, _, onBack ->
            FondDetaljContent(state = FondDetaljUiState(fund = state), onBack = onBack, onRetry = onRetry)
        }
    }

    @Test
    fun `toppraden visar Fond medan fonden laddas och sedan fondens namn (NAV-2)`() {
        var state by mutableStateOf(FondDetaljUiState())
        composeRule.setContent { FonderTheme { FondDetaljContent(state = state) } }
        composeRule.onNodeWithText("Fond").assertIsDisplayed()

        state = content
        composeRule.onNodeWithText("Global Indexfond A").assertIsDisplayed()
        composeRule.onNodeWithText("Fond").assertDoesNotExist()
        // Innehavskortet med märkningarna överst, rådet under det.
        composeRule.onNodeWithText("Ditt innehav").assertIsDisplayed()
        composeRule.onNodeWithText("Risk 4/7").assertIsDisplayed()
        composeRule.onNodeWithText("Byt till Sverige Småbolag B").assertIsDisplayed()
    }

    @Test
    fun `fondnamnet i toppraden har TalkBack-åtgärden Kopiera fondnamn, inte Fond medan den laddas (UI-16)`() {
        var state by mutableStateOf(FondDetaljUiState())
        composeRule.setContent { FonderTheme { FondDetaljContent(state = state) } }
        val loading = composeRule.onNode(hasText("Fond") and isHeading()).fetchSemanticsNode()
        assertFalse(SemanticsActions.CustomActions in loading.config)

        state = content
        val title = composeRule.onNode(hasText("Global Indexfond A") and isHeading()).fetchSemanticsNode()
        val action = title.config[SemanticsActions.CustomActions].single { it.label == "Kopiera fondnamn" }
        composeRule.runOnUiThread { action.action() }
        composeRule.waitForIdle()

        val clipboard = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
        assertEquals("Global Indexfond A", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun `läsfel visar ramens fel med Försök igen i stället för en tom fond (NFR-6)`() {
        var retries = 0
        composeRule.setContent {
            FonderTheme {
                FondDetaljContent(
                    state = FondDetaljUiState(fund = DetailUiState.Error(AppErrors.map(DataError.Database))),
                    onRetry = { retries++ }
                )
            }
        }
        composeRule.onNodeWithText("Kunde inte hämta uppgifterna").assertIsDisplayed()
        composeRule.onNodeWithText("Appens data gick inte att läsa. Lämna skärmen och försök igen.").assertIsDisplayed()
        composeRule.onNodeWithText("Ingen kurshistorik", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Försök igen").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun `en fond utan kurshistorik visar det tomma läget under toppraden`() {
        composeRule.setContent {
            FonderTheme { FondDetaljContent(state = FondDetaljUiState(fund = DetailUiState.Content(fund.copy(prices = persistentListOf())))) }
        }
        composeRule.onNodeWithText("Ingen kurshistorik än").assertIsDisplayed()
        composeRule.onNodeWithText("Ingen kurshistorik hämtad än för den här fonden.").assertIsDisplayed()
        // Fondens namn står bara i toppraden, inte en gång till som det tomma lägets rubrik.
        composeRule.onAllNodesWithText("Global Indexfond A").assertCountEquals(1)
        composeRule.onNodeWithContentDescription("Tillbaka").assertIsDisplayed()
    }

    @Test
    fun `dra ned hämtar om fondens kurs (UI-11)`() {
        var refreshes = 0
        composeRule.setContent { FonderTheme { FondDetaljContent(state = content, onRefresh = { refreshes++ }) } }
        composeRule.onNodeWithTag(ENTITY_REFRESH_TAG).performTouchInput { swipeDown() }
        composeRule.waitForIdle()
        assertEquals(1, refreshes)
    }

    @Test
    @Config(qualifiers = "w390dp-h1400dp-xxhdpi")
    fun `skärmdump av Fonddetalj på detaljramen`() = composeRule.captureLightAndDark(
        "FondDetalj_content",
        ready = { isDrawn(hasContentDescription("Kursdiagram", substring = true)) }
    ) {
        FondDetaljContent(state = content)
    }

    @Test
    @Config(qualifiers = "w390dp-h800dp-xxhdpi")
    fun `skärmdump av Fonddetalj under laddning`() = composeRule.captureLightAndDark("FondDetalj_loading", animated = true) {
        FondDetaljContent(state = FondDetaljUiState())
    }

    @Test
    @Config(qualifiers = "w390dp-h800dp-xxhdpi")
    fun `skärmdump av Fonddetaljs läsfel`() = composeRule.captureLightAndDark("FondDetalj_error") {
        FondDetaljContent(state = FondDetaljUiState(fund = DetailUiState.Error(AppErrors.map(DataError.Database))))
    }

    // --- Innehavskortet (POR-6, ANA-10, mockup steg 4) ---

    @Test
    fun `innehavskortet visar värdet, vinsten sedan första köpet och vad den köptes för`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = content) } }
        composeRule.onNodeWithText("Ditt innehav").assertIsDisplayed()
        composeRule.onNodeWithText(MoneyFormat.kr(34_250.0)).assertIsDisplayed()
        composeRule.onNodeWithText("${MoneyFormat.krSigned(4_250.0)} · ${MoneyFormat.percentSigned(4_250.0 / 30_000.0)} sedan första köpet").assertIsDisplayed()
        composeRule.onNodeWithText("Köpt för ${MoneyFormat.kr(30_000.0)} · första köp 2026-08-10 · värde per 2026-10-09").assertIsDisplayed()
        // Dagens "Första köp … · Inköpsvärde …" är ersatt av raden ovan.
        composeRule.onNodeWithText("Inköpsvärde", substring = true).assertDoesNotExist()
    }

    @Test
    fun `innehavskortet visar en förlust med minustecken`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = lossContent) } }
        composeRule.onNodeWithText(MoneyFormat.kr(27_600.0)).assertIsDisplayed()
        composeRule.onNodeWithText("${MoneyFormat.krSigned(-2_400.0)} · ${MoneyFormat.percentSigned(-0.08)} sedan första köpet").assertIsDisplayed()
    }

    @Test
    fun `utan kurs säger innehavskortet Kurs saknas ännu och inget värde per`() {
        val noPrice = content.copy(fund = DetailUiState.Content(fund.copy(holdingValue = null, holdingNavEpochDay = null)))
        composeRule.setContent { FonderTheme { FondDetaljContent(state = noPrice) } }
        composeRule.onNodeWithText("Ditt innehav").assertIsDisplayed()
        composeRule.onNodeWithText("Kurs saknas ännu").assertIsDisplayed()
        composeRule.onNodeWithText("sedan första köpet", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Köpt för ${MoneyFormat.kr(30_000.0)} · första köp 2026-08-10").assertIsDisplayed()
    }

    @Test
    fun `en bevakad fond utan innehav har märkningarna men inget innehavskort`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = watchedContent) } }
        composeRule.onNodeWithText("Risk 4/7").assertIsDisplayed()
        composeRule.onNodeWithText("Ditt innehav").assertDoesNotExist()
        composeRule.onNodeWithText("Köpt för", substring = true).assertDoesNotExist()
    }

    // --- Rådet (ANA-10, mockup steg 4) ---

    @Test
    fun `rådet för en fond som säljs är planens steg med Följ`() {
        var followed: SwitchPlanResolver.Suggestion? = null
        composeRule.setContent { FonderTheme { FondDetaljContent(state = content, onFollow = { followed = it }) } }
        composeRule.onNodeWithText("Rådet · steg 1 av 2").assertIsDisplayed()
        composeRule.onNodeWithText("Byt till Sverige Småbolag B").assertIsDisplayed()
        composeRule.onNodeWithText("Du har för mycket på risknivå 4 jämfört med ditt mål.").assertIsDisplayed()
        // Förklaringen ligger bakom Varför?.
        composeRule.onNodeWithText("Belopp:", substring = true).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Följ: sälj Global Indexfond A, köp Sverige Småbolag B").performClick()
        assertEquals(suggestion, followed)
    }

    @Test
    fun `rådet för en fond som köps säger varifrån pengarna kommer`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = content.copy(switchPlan = persistentListOf(buyStep))) } }
        composeRule.onNodeWithText("Rådet · steg 2 av 2").assertIsDisplayed()
        composeRule.onNodeWithText("Byt hit från Energi Norden").assertIsDisplayed()
        composeRule.onNodeWithText("Du har för lite på risknivå 4 jämfört med ditt mål.").assertIsDisplayed()
    }

    @Test
    fun `ett billigare alternativ är rådet när planen inte nämner fonden`() {
        var followedRecord: Long? = null
        composeRule.setContent { FonderTheme { FondDetaljContent(state = feeContent, onFollowFee = { followedRecord = it }) } }
        composeRule.onNodeWithText("Rådet").assertIsDisplayed()
        composeRule.onNodeWithText("Byt till Global Index Billig").assertIsDisplayed()
        composeRule.onNodeWithText("Samma slags fond, ca ${MoneyFormat.krWhole(120.0)} billigare per år.").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Följ: byt till det billigare alternativet Global Index Billig").performClick()
        assertEquals(7L, followedRecord)
    }

    @Test
    fun `behåll fonden när inget är billigare och planen inte nämner den`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = keepContent) } }
        composeRule.onNodeWithText("Behåll fonden").assertIsDisplayed()
        composeRule.onNodeWithText("Inget byte föreslås, och den är bland de billigaste av sitt slag.").assertIsDisplayed()
        composeRule.onNodeWithText("Varför?").assertDoesNotExist()
        composeRule.onNodeWithText("Följ").assertDoesNotExist()
    }

    @Test
    fun `inget råd säger varför – här att jämförelsen inte gick att göra`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = keepContent.copy(feeComparison = FeeComparisonUiState.Unavailable)) } }
        composeRule.onNodeWithText("Inget råd för den här fonden just nu").assertIsDisplayed()
        composeRule.onNodeWithText("Kunde inte jämföras — fonden saknar ISIN eller känd avgift.").assertIsDisplayed()
        composeRule.onNodeWithText("Behåll fonden").assertDoesNotExist()
        // Under Varför? står planens besked, men skälet upprepas inte.
        composeRule.onNodeWithText("Varför?").performClick()
        composeRule.onNodeWithText("Riskprofilens bytesplan föreslår inget byte", substring = true).assertExists()
        composeRule.onAllNodesWithText("Kunde inte jämföras", substring = true).assertCountEquals(1)
    }

    @Test
    fun `en fond man inte äger får inget råd och säger att förslag bara ges för innehav`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = watchedContent) } }
        composeRule.onNodeWithText("Inget råd för den här fonden just nu").assertIsDisplayed()
        composeRule.onNodeWithText("Bytesförslag ges bara för fonder du äger.").assertIsDisplayed()
        composeRule.onNodeWithText("Varför?").assertDoesNotExist()
    }

    @Test
    fun `Varför fäller ut förklaringen, övriga förslag och reservationen – Följ står kvar`() {
        val expanded = mutableListOf<String>()
        composeRule.setContent { FonderTheme { FondDetaljContent(state = whyContent, onSuggestionExpand = { expanded += it }) } }
        composeRule.onNodeWithText("Varför?").performClick()

        composeRule.onNodeWithText("Belopp: ${MoneyFormat.kr(10_000.0)}", substring = true).assertExists()
        composeRule.onNodeWithText("Rätt cirka 3 gånger av 4", substring = true).assertExists()
        composeRule.onNodeWithText("Förslagen nedan kommer från din riskprofil", substring = true).assertExists()
        composeRule.onNodeWithText("2. Byt hit från Energi Norden").assertExists()
        composeRule.onNodeWithText("Billigare alternativ", ignoreCase = true).assertExists()
        composeRule.onNodeWithText("Global Index Billig").assertExists()
        composeRule.onNodeWithText("1 förslag du hoppat över visas inte här", substring = true).assertExists()
        // Jämförelsediagrammet för rådets fond hämtas först nu (ANA-11).
        assertEquals(listOf("SE0000000002"), expanded)
        composeRule.onNodeWithContentDescription("Följ: sälj Global Indexfond A, köp Sverige Småbolag B").assertIsDisplayed()

        composeRule.onNodeWithText("Varför?").performClick()
        composeRule.onNodeWithText("Belopp:", substring = true).assertDoesNotExist()
    }

    @Test
    fun `avgiftsjämförelsen säger banken den räknades mot (SET-13)`() {
        var state by mutableStateOf(whyContent)
        composeRule.setContent { FonderTheme { FondDetaljContent(state = state) } }
        composeRule.onNodeWithText("Varför?").performClick()
        composeRule.onNodeWithText("verifierat köpbara hos Handelsbanken.", substring = true).assertExists()
        composeRule.onNodeWithText("Avanzas fondlista", substring = true).assertDoesNotExist()

        // Hos Avanza: banken i texten och vad "köpbar" betyder där (en fond kan vara stängd för köp) – inget "verifierat".
        state = whyContent.copy(tradingPlatform = TradingPlatform.AVANZA)
        composeRule.onNodeWithText("köpbara hos Avanza.", substring = true).assertExists()
        composeRule.onNodeWithText("verifierat köpbara", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Listan visar inte om en fond är stängd för köp", substring = true).assertExists()
    }

    @Test
    fun `Varför läses som Hopfälld och Utfälld (UI-3)`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = whyContent) } }
        val why = hasText("Varför?")
        composeRule.onNode(hasStateDescription("Hopfälld") and hasAnyDescendant(why), useUnmergedTree = true).performClick()
        composeRule.onNode(hasStateDescription("Utfälld") and hasAnyDescendant(why), useUnmergedTree = true).assertExists()
    }

    @Test
    fun `förklaringen av förslagen står bara när det finns förslag under den`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = feeContent) } }
        composeRule.onNodeWithText("Varför?").performClick()
        composeRule.onNodeWithText("Förslagen nedan kommer från din riskprofil", substring = true).assertDoesNotExist()
    }

    @Test
    fun `behåll aldrig ovanför en säljsignal (ANA-3)`() {
        val red = keepContent.copy(fund = DetailUiState.Content(content.content.copy(analysis = testAnalysis(status = FundAnalysisCalc.SignalLevel.ROD))))
        composeRule.setContent { FonderTheme { FondDetaljContent(state = red) } }
        composeRule.onNodeWithText("Behåll fonden").assertDoesNotExist()
        composeRule.onNodeWithText("Inget råd för den här fonden just nu").assertExists()
    }

    @Test
    @Config(qualifiers = "w390dp-h1800dp-xxhdpi")
    fun `skärmdump av Fonddetalj med Varför utfällt`() = composeRule.captureLightAndDark(
        "FondDetalj_why",
        ready = { isDrawn(hasContentDescription("Kursdiagram", substring = true)) },
        // Utan beröring: en klickning lämnar en ripple som inte ritas likadant varje gång.
        prepare = { onNodeWithText("Varför?").performSemanticsAction(SemanticsActions.OnClick) }
    ) {
        FondDetaljContent(state = whyContent)
    }

    @Test
    @Config(qualifiers = "w390dp-h1400dp-xxhdpi")
    fun `skärmdump av Fonddetalj med rådet Behåll fonden`() = composeRule.captureLightAndDark(
        "FondDetalj_keep",
        ready = { isDrawn(hasContentDescription("Kursdiagram", substring = true)) }
    ) {
        FondDetaljContent(state = keepContent)
    }

    // --- Skatt på ett byte i depå/AF (ANA-15, issue #199) ---

    /** Mockupens innehav: värt 40 500 kr mot anskaffningsvärdet 25 000 kr → vinst 15 500 kr. */
    private val depaContent = FondDetaljUiState(
        fund = DetailUiState.Content(fund.copy(netInvested = 25_000.0, holdingValue = 40_500.0)),
        riskLevel = 4,
        feeComparison = FeeComparisonUiState.NoCheaperAlternative,
        switchTax = TaxCalc.switchTax(value = 40_500.0, costBasis = 25_000.0),
        depa = true
    )

    @Test
    fun `depa visar skatten pa ett byte i stallet for att planen inte foreslar nagot`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = depaContent) } }
        val tax = depaContent.switchTax!!
        composeRule.onNodeWithText("Riskprofilens bytesplan ges bara i ISK/KF. I en depå kostar ett byte skatt på vinsten:").assertExists()
        composeRule.onNodeWithText("Skatt om du byter allt").assertExists()
        composeRule.onNodeWithText("vinst ${MoneyFormat.krWhole(15_500.0)} × 30 %").assertExists()
        composeRule.onNodeWithText("ca ${MoneyFormat.krWhole(-4_650.0)}").assertExists()
        composeRule.onNodeWithText("Skatt per ${MoneyFormat.krWhole(10_000.0)} som byts").assertExists()
        composeRule.onNodeWithText("ca ${MoneyFormat.krWhole(-tax.taxPerExampleAmount)}").assertExists()
        composeRule.onNodeWithText("Riskprofilens bytesplan föreslår inget", substring = true).assertDoesNotExist()
    }

    @Test
    fun `depa med ett billigare alternativ visar rådet och skatten under Varför (ANA-15)`() {
        val state = depaContent.copy(
            feeComparison = FeeComparisonUiState.Found(persistentListOf(cheaper)),
            recordedFeeSwitches = persistentMapOf("SE0000000003" to RecordedFeeSwitch(recordId = 7, followed = false))
        )
        composeRule.setContent { FonderTheme { FondDetaljContent(state = state) } }
        composeRule.onNodeWithText("Byt till Global Index Billig").assertIsDisplayed()
        composeRule.onNodeWithText("Skatt om du byter allt").assertDoesNotExist()
        composeRule.onNodeWithText("Varför?").performClick()
        composeRule.onNodeWithText("Skatt om du byter allt").assertExists()
        composeRule.onNodeWithText("vinst ${MoneyFormat.krWhole(15_500.0)} × 30 %").assertExists()
    }

    @Test
    fun `med en malportfolj sager radet att forslagen inte visas i stallet for att sta tomt (SET-12)`() {
        // SET-12/ANA-4: samma besked som Beslut, aldrig "Behåll fonden" eller inget kort. ViewModeln lämnar ingen plan och ingen jämförelse.
        composeRule.setContent {
            FonderTheme { FondDetaljContent(state = content.copy(switchPlan = persistentListOf(), feeComparison = null, hasTarget = true)) }
        }
        composeRule.onNodeWithText("Inget råd för den här fonden just nu").assertIsDisplayed()
        composeRule.onNodeWithText("Förslag på fondbyten visas inte när du har en målportfölj", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Behåll fonden").assertDoesNotExist()
        composeRule.onNodeWithText("Riskprofilens bytesplan föreslår inget", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Varför?").assertDoesNotExist()
    }

    @Test
    fun `med en malportfolj star ett pagaende byte kvar under Varfor med beskedet om malet (SET-12, BYT-1)`() {
        val sold = suggestion.copy(inProgress = true)
        composeRule.setContent {
            FonderTheme { FondDetaljContent(state = content.copy(switchPlan = persistentListOf(sold), feeComparison = null, hasTarget = true)) }
        }
        composeRule.onNodeWithText("Inget råd för den här fonden just nu").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Följ: sälj Global Indexfond A, köp Sverige Småbolag B").assertDoesNotExist()
        composeRule.onNodeWithText("Varför?").performClick()
        composeRule.onNodeWithText("Sverige Småbolag B", substring = true).assertExists()
        composeRule.onNodeWithText("Förslag på fondbyten visas inte när du har en målportfölj", substring = true).assertExists()
    }

    @Test
    fun `depa utan kant varde sager att planen bara ges i ISK och visar ingen skatt`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = depaContent.copy(switchTax = null, depa = true)) } }
        composeRule.onNodeWithText("Riskprofilens bytesplan ges bara i ISK/KF.").assertExists()
        composeRule.onNodeWithText("Skatt om du byter allt").assertDoesNotExist()
        composeRule.onNodeWithText("Riskprofilens bytesplan föreslår inget", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w390dp-h1400dp-xxhdpi")
    fun `skärmdump av Fonddetalj i depå med skatten på ett byte`() = composeRule.captureLightAndDark(
        "FondDetalj_depa",
        ready = { isDrawn(hasContentDescription("Kursdiagram", substring = true)) }
    ) {
        FondDetaljContent(state = depaContent)
    }

    // --- Börshandlad fond och avgift angiven av användaren (POR-11, issue #304) ---

    private val etfContent = FondDetaljUiState(
        fund = DetailUiState.Content(
            fund.copy(fundName = "Nordisk Teknik 100 UCITS ETF", isin = "IE0000NT1001", holdingValue = 19_500.0, etf = true)
        ),
        riskLevel = 5,
        feeStatus = ManualFee.Status.Unknown
    )

    private val etfManualFee = etfContent.copy(feeStatus = ManualFee.Status.Manual(percent = 0.2, annualFeeKr = 39.0))

    @Test
    fun `ETF visar märkningen, Avgift okänd och slutkursraden men inget bytesavsnitt`() {
        val events = mutableListOf<FondDetaljEvent>()
        composeRule.setContent { FonderTheme { FondDetaljContent(state = etfContent, onFeeEvent = { events += it }) } }

        composeRule.onNodeWithText("Risk 5/7").assertIsDisplayed()
        composeRule.onNodeWithText("ETF").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Börshandlad fond", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Avgift okänd").assertIsDisplayed()
        composeRule.onNodeWithText("Räknas inte in i avgifterna på Översikt.").assertIsDisplayed()
        composeRule.onNodeWithText("Kursen är dagens slutkurs på börsen. Billigare alternativ jämförs inte för börshandlade fonder.").assertExists()
        composeRule.onNodeWithText("Ska du byta?").assertDoesNotExist()

        composeRule.onNodeWithText("Ange avgift").performClick()
        assertEquals(listOf<FondDetaljEvent>(FondDetaljEvent.FeeDialogOpened), events)
    }

    @Test
    fun `angiven avgift visas med årskostnaden och Ändra`() {
        val events = mutableListOf<FondDetaljEvent>()
        composeRule.setContent { FonderTheme { FondDetaljContent(state = etfManualFee, onFeeEvent = { events += it }) } }

        composeRule.onNodeWithText("Avgift ${MoneyFormat.feePercent(0.2)}").assertIsDisplayed()
        composeRule.onNodeWithText("Angiven av dig · ca ${MoneyFormat.krWhole(39.0)} per år").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Ändra avgift").performClick()
        assertEquals(listOf<FondDetaljEvent>(FondDetaljEvent.FeeDialogOpened), events)
    }

    @Test
    fun `angiven avgift utan känt värde utelämnar kronorna`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = etfContent.copy(feeStatus = ManualFee.Status.Manual(0.2, null))) } }
        composeRule.onNodeWithText("Angiven av dig").assertIsDisplayed()
    }

    @Test
    fun `en vanlig fond har ingen avgiftsrad och NAV i ordlistan`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = content) } }
        composeRule.onNodeWithText("Avgift okänd").assertDoesNotExist()
        composeRule.onNodeWithText("ETF").assertDoesNotExist()
        composeRule.onNodeWithText("Så funkar analysen").performScrollTo().performClick()
        composeRule.onNodeWithText("NAV (fondkurs)").assertExists()
    }

    @Test
    fun `ETF säger Kurs i ordlistan i stället för NAV`() {
        composeRule.setContent { FonderTheme { FondDetaljContent(state = etfContent) } }
        composeRule.onNodeWithText("Så funkar analysen").performScrollTo().performClick()
        composeRule.onNodeWithText("Kurs (slutkurs)").assertExists()
        composeRule.onNodeWithText("NAV (fondkurs)").assertDoesNotExist()
    }

    @Test
    fun `dialogen Ange avgift skickar texten och Spara till ViewModeln och visar fälttexten`() {
        val events = mutableListOf<FondDetaljEvent>()
        composeRule.setContent {
            FonderTheme { FondDetaljContent(state = etfContent.copy(feeDialog = FeeDialogState(text = "150", invalid = true)), onFeeEvent = { events += it }) }
        }

        composeRule.onNodeWithText("Den årliga avgiften står i fondens faktablad, ofta som TER eller ”förvaltningsavgifter och andra kostnader”.").assertIsDisplayed()
        composeRule.onNodeWithText("Ange en avgift mellan 0 och 100 %.").assertIsDisplayed()
        composeRule.onNodeWithText("Spara").performClick()
        composeRule.onNodeWithText("Avbryt").performClick()
        assertEquals(listOf(FondDetaljEvent.FeeSaved, FondDetaljEvent.FeeDialogDismissed), events)
    }

    @Test
    @Config(qualifiers = "w390dp-h1400dp-xxhdpi")
    fun `skärmdump av Fonddetalj för en ETF med okänd avgift`() = composeRule.captureLightAndDark(
        "FondDetalj_etfFeeUnknown",
        ready = { isDrawn(hasContentDescription("Kursdiagram", substring = true)) }
    ) {
        FondDetaljContent(state = etfContent)
    }

    @Test
    @Config(qualifiers = "w390dp-h1400dp-xxhdpi")
    fun `skärmdump av Fonddetalj för en ETF med angiven avgift`() = composeRule.captureLightAndDark(
        "FondDetalj_etfFeeManual",
        ready = { isDrawn(hasContentDescription("Kursdiagram", substring = true)) }
    ) {
        FondDetaljContent(state = etfManualFee)
    }

    @Test
    @Config(qualifiers = "w390dp-h800dp-xxhdpi")
    fun `skärmdump av dialogen Ange avgift`() = composeRule.captureLightAndDark("FondDetalj_feeDialog", screen = true) {
        FondDetaljContent(state = etfContent.copy(feeDialog = FeeDialogState(text = "0,20")))
    }

    private companion object {
        const val FUND_ID = "SHB0000442"
    }
}
