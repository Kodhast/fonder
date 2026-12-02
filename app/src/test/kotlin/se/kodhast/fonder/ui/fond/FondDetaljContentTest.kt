package se.kodhast.fonder.ui.fond

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import kotlin.math.sin
import kotlinx.collections.immutable.persistentListOf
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
import se.kodhast.fonder.domain.usecase.ManualFee
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.SwitchPlanResolver
import se.kodhast.fonder.domain.usecase.TaxCalc
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.contracts
import se.kodhast.fonder.testing.isDrawn
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.components.ENTITY_REFRESH_TAG
import se.kodhast.ui.testing.runDetailScreenContract

/**
 * Fonddetalj på detaljramen i JVM med Robolectric: ramens kontrakt (laddning, läsfel med "Försök igen",
 * "finns inte längre" utan knapp, innehåll med tillbakapil, NFR-6), fondens namn i toppraden (NAV-2),
 * dra ned för att uppdatera (UI-11) och skärmdumpar ljust + mörkt av innehåll, laddning och fel enligt
 * mockupen. Påhittade fonder och kurser.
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

    private val fund = FundDetail(
        fundName = "Global Indexfond A",
        isin = "SE0000000001",
        prices = prices,
        firstPurchaseEpochDay = end - 60,
        netInvested = 25_000.0,
        purchaseEpochDays = persistentListOf(end - 60)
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
        feeComparison = FeeComparisonUiState.NoCheaperAlternative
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
        // Märkningarna och utgångsläget står kvar överst i innehållet.
        composeRule.onNodeWithText("Risk 4/7").assertIsDisplayed()
        composeRule.onNodeWithText("Första köp", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Ska du byta?").assertIsDisplayed()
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

    // --- Skatt på ett byte i depå/AF (ANA-15, issue #199) ---

    /** Mockupens innehav: värt 40 500 kr mot anskaffningsvärdet 25 000 kr → vinst 15 500 kr. */
    private val depaContent = FondDetaljUiState(
        fund = DetailUiState.Content(fund.copy(holdingValue = 40_500.0)),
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
    fun `med en malportfolj sager bytesavsnittet att forslagen inte visas i stallet for att sta tomt`() {
        // SET-12/ANA-4: samma besked som Beslut, inte rubrik och förklaring följt av ingenting.
        composeRule.setContent {
            FonderTheme { FondDetaljContent(state = content.copy(switchPlan = persistentListOf(), feeComparison = null, hasTarget = true)) }
        }
        composeRule.onNodeWithText("Förslag på fondbyten visas inte när du har en målportfölj", substring = true).assertExists()
        composeRule.onNodeWithText("Riskprofilens bytesplan föreslår inget", substring = true).assertDoesNotExist()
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
