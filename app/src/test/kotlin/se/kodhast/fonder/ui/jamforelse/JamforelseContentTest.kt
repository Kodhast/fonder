package se.kodhast.fonder.ui.jamforelse

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.domain.usecase.ChartPeriodFilter
import se.kodhast.fonder.domain.usecase.FacitSnapshot
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.SwitchOutcomeCalc
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.contracts
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.testing.runDetailScreenContract

/**
 * Jämförelse (issue #359): detaljramens kontrakt, raderna som radioval, det egna valet och Facit-kortet, och
 * skärmdumpar ljust + mörkt av mockupens lägen (ifylld, referens utan historik, tom). Påhittad data.
 */
@RunWith(RobolectricTestRunner::class)
class JamforelseContentTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val start = 20_400L

    /** En kurva över 60 dagar som slutar på [end] (andel), nollställd i början. */
    private fun curve(end: Double) = (0..60).map { start + it to end * it / 60.0 }.toImmutableList()

    private fun available(kr: Double, points: Double, reference: Double) = ReferenceValue.Available(
        points = curve(reference),
        referenceReturn = reference,
        differenceFraction = points,
        differenceKr = kr
    )

    private val rows = persistentListOf(
        ReferenceRow(ReferenceKind.RANTA, "Ränta Kort Index", available(kr = 9_870.0, points = 0.055, reference = 0.021)),
        ReferenceRow(ReferenceKind.SVERIGE, "Sverige Index", available(kr = -1_240.0, points = -0.017, reference = 0.093)),
        ReferenceRow(ReferenceKind.VARLD, "Global Index A", available(kr = 2_310.0, points = 0.012, reference = 0.064))
    )

    private val facit = FacitSnapshot(
        planAllSummary = SwitchOutcomeCalc.Summary(betterCount = 3, evaluatedCount = 5, totalCount = 6, medianExcessReturn = 0.012, totalExcessKr = 1_840.0),
        planFollowedSummary = SwitchOutcomeCalc.Summary(betterCount = 2, evaluatedCount = 3, totalCount = 3, medianExcessReturn = 0.018, totalExcessKr = 1_210.0)
    )

    private fun view(rows: List<ReferenceRow> = this.rows, facit: FacitSnapshot = this.facit) = JamforelseView(
        hasTransactions = true,
        portfolioPoints = curve(0.076),
        portfolioReturn = 0.076,
        coversPeriod = true,
        purchaseEpochDays = persistentListOf(start + 20),
        rows = rows.toImmutableList(),
        facit = facit
    )

    private fun state(view: JamforelseView = view(), selected: ReferenceKind = ReferenceKind.RANTA) = JamforelseUiState(view = DetailUiState.Content(view), selected = selected)

    private val isRadio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    private fun row(label: String) = composeRule.onNode(isRadio and hasContentDescription(label, substring = true))

    @Test
    fun `Jamforelse foljer detaljramens kontrakt`() {
        composeRule.runDetailScreenContract(
            environment = contracts,
            value = view(),
            valueText = "Mot andra sätt att spara",
            editable = false
        ) { state, onRetry, _, onBack ->
            JamforelseContent(state = JamforelseUiState(view = state), onBack = onBack, onRetry = onRetry)
        }
    }

    @Test
    fun `raderna visar kronor forst och procentenheter under, och ett tryck valjer referensen`() {
        val chosen = mutableListOf<ReferenceKind>()
        composeRule.setContent { FonderTheme { JamforelseContent(state = state(), onSelectReference = { chosen += it }) } }

        row("Ränta").assertIsSelected()
        // En nod per rad som läser kronorna före procentenheterna och fonden (UI-3).
        row("Ränta").assert(
            hasContentDescription("Ränta, ${MoneyFormat.krSigned(9_870.0)}, ${MoneyFormat.pointsSigned(0.055)} procentenheter, Ränta Kort Index · ${MoneyFormat.percentSigned(0.021)}")
        )
        row("Stockholmsbörsen").performScrollTo().performClick()

        assertEquals(listOf(ReferenceKind.SVERIGE), chosen)
    }

    @Test
    fun `en referens utan historik sager varfor och gar inte att valja`() {
        val missing = rows.toMutableList().apply { set(0, ReferenceRow(ReferenceKind.RANTA, "Ränta Kort Index", ReferenceValue.MissingHistory)) }
        composeRule.setContent { FonderTheme { JamforelseContent(state = state(view(rows = missing))) } }

        row("Ränta").assert(hasContentDescription("Saknar historik så långt tillbaka", substring = true)).assertIsNotEnabled()
        // Diagrammet ritar första valbara raden i stället.
        row("Stockholmsbörsen").assertIsSelected()
    }

    @Test
    fun `utan eget val finns knappen for det, med ett eget val Byt fond och Ta bort`() {
        var picks = 0
        var clears = 0
        val withCustom = rows + ReferenceRow(ReferenceKind.EGET, "Teknik Global", available(kr = -3_020.0, points = -0.031, reference = 0.107))
        composeRule.setContent {
            FonderTheme { JamforelseContent(state = state(view(rows = withCustom)), onPickCustom = { picks++ }, onClearCustom = { clears++ }) }
        }

        composeRule.onNodeWithText("Jämför med en egen fond").assertDoesNotExist()
        composeRule.onNodeWithText("Byt fond").performScrollTo().performClick()
        composeRule.onNodeWithText("Ta bort").performScrollTo().performClick()

        assertEquals(1, picks)
        assertEquals(1, clears)
    }

    @Test
    fun `knappen for eget val oppnar valet och facit-raden oppnar Facit`() {
        var picks = 0
        var facitOpened = 0
        composeRule.setContent {
            FonderTheme { JamforelseContent(state = state(), onPickCustom = { picks++ }, onOpenFacit = { facitOpened++ }) }
        }

        composeRule.onNodeWithText("Jämför med en egen fond").performScrollTo().performClick()
        composeRule.onNodeWithText("Alla förslag i Facit").performScrollTo().performClick()

        assertEquals(1, picks)
        assertEquals(1, facitOpened)
    }

    @Test
    fun `utan facit sager kortet att det kommer`() {
        composeRule.setContent { FonderTheme { JamforelseContent(state = state(view(facit = FacitSnapshot()))) } }

        composeRule.onNodeWithText("Inget facit än", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Alla förslag i Facit").assertDoesNotExist()
    }

    @Test
    fun `utan transaktioner leder det tomma laget till Ny transaktion`() {
        var added = 0
        composeRule.setContent {
            FonderTheme { JamforelseContent(state = JamforelseUiState(view = DetailUiState.Content(JamforelseView())), onAddTransaction = { added++ }) }
        }

        composeRule.onNodeWithText("Inget att jämföra än").assertIsDisplayed()
        composeRule.onNodeWithText("Ny transaktion").performClick()

        assertEquals(1, added)
    }

    @Test
    fun `en egen fond utan ISIN ger ett fel under knappen`() {
        composeRule.setContent { FonderTheme { JamforelseContent(state = state().copy(customPickFailed = true)) } }

        composeRule.onNodeWithText("Fonden saknar ISIN", substring = true).performScrollTo().assertIsDisplayed()
    }

    // --- Skärmdumpar (mockupens lägen) ---

    private val chartReady: androidx.compose.ui.test.junit4.ComposeContentTestRule.() -> Boolean = {
        onAllNodes(hasContentDescription("Avkastningsdiagram", substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun `skarmdump ifylld`() = composeRule.captureLightAndDark("JamforelseScreen_filled", screen = true, ready = chartReady) {
        JamforelseContent(state = state().copy(period = ChartPeriodFilter.Period.ETT_AR))
    }

    @Test
    fun `skarmdump referens utan historik`() = composeRule.captureLightAndDark("JamforelseScreen_missing", screen = true, ready = chartReady) {
        val missing = rows.toMutableList().apply { set(0, ReferenceRow(ReferenceKind.RANTA, "Ränta Kort Index", ReferenceValue.MissingHistory)) }
        JamforelseContent(state = state(view(rows = missing)))
    }

    @Test
    fun `skarmdump tom`() = composeRule.captureLightAndDark("JamforelseScreen_empty", screen = true) {
        JamforelseContent(state = JamforelseUiState(view = DetailUiState.Content(JamforelseView())))
    }
}
