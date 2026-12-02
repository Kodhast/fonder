package se.kodhast.fonder.ui.facit

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.usecase.FacitRad
import se.kodhast.fonder.domain.usecase.FacitSummary
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.SwitchOutcomeCalc
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.contracts
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.testing.runListScreenContract

/**
 * Skärmdump ljust + mörkt av Facit (SET-5): summeringskortet med träffandel, horisontband och plats i planen
 * (issue #197) och raderna som utfällbara kort med mätdagen, en av dem kvitterad som genomförd och en ej
 * utvärderad. Påhittade fonder och kurser; vaktar kortens kontur och radernas luft (UI-13).
 */
@RunWith(RobolectricTestRunner::class)
class FacitScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    /**
     * En rad vars säljfond gått [sellNow] % och köpfond [buyNow] % (kurs 100 vid förslaget), mätt [days] dagar
     * efter förslaget på samma dag för båda — eller ej utvärderad när [days] är null (issue #197).
     */
    private fun outcomeRow(
        id: Long,
        names: Pair<String, String>,
        sellNow: Double,
        buyNow: Double,
        followed: Boolean,
        kind: SuggestionKind,
        days: Long? = 30,
        planIndex: Int = 0
    ) = SuggestionRecord(
        id = id, suggestedAtEpochDay = 20_300, planIndex = planIndex, sellIsin = "SE_S$id", buyIsin = "SE_K$id",
        sellNavAtSuggestion = 100.0, buyNavAtSuggestion = 100.0, switchValueKr = 25_000.0 * id, followed = followed, kind = kind,
        navEpochDay = 20_300
    ).let { record ->
        FacitRad(
            recordId = id, kind = kind, planIndex = record.planIndex, suggestedAtEpochDay = record.suggestedAtEpochDay,
            sellFundName = names.first, buyFundName = names.second, switchValueKr = record.switchValueKr, followed = followed,
            outcome = SwitchOutcomeCalc.evaluate(record, days?.let { SwitchOutcomeCalc.SameDayNav(20_300 + it, 100.0 + sellNow, 100.0 + buyNow) })
        )
    }

    private val state = FacitUiState().withFacit(
        FacitSummary.summarize(
            listOf(
                outcomeRow(1, "Tillväxtmarknad Bred" to "Global Indexfond A", sellNow = -2.0, buyNow = 4.5, followed = true, kind = SuggestionKind.RISK_PLAN, days = 240),
                outcomeRow(2, "Sverige Småbolag" to "Småbolag Index", sellNow = 3.0, buyNow = 3.4, followed = false, kind = SuggestionKind.FEE, days = 21),
                outcomeRow(3, "Europa Aktiv" to "Europa Index", sellNow = 1.2, buyNow = 0.4, followed = false, kind = SuggestionKind.RISK_PLAN, days = 4, planIndex = 1),
                outcomeRow(4, "Räntefond Kort" to "Global Hållbar", sellNow = 0.0, buyNow = 0.0, followed = false, kind = SuggestionKind.RISK_PLAN, days = null, planIndex = 2)
            )
        )
    )

    @Test
    fun `Facit följer listramens kontrakt (NFR-6)`() {
        val row = state.rows.first()
        composeRule.runListScreenContract(
            environment = contracts,
            item = row,
            itemText = "${row.sellFundName} → ${row.buyFundName}",
            emptyTitle = "Inget facit än",
            addLabel = null,
            errorTitle = "Kunde inte visa innehållet"
        ) { list, _, onRetry ->
            FacitContent(state = FacitUiState(list = list), onRetry = onRetry)
        }
    }

    @Test
    fun `skärmdump av summeringen och raderna`() = composeRule.captureLightAndDark("FacitScreen_rader") {
        FacitContent(state = state)
    }

    @Test
    fun `en rad fälls ut från rubriken, som läses som knapp med läget`() {
        composeRule.setContent { FonderTheme { FacitContent(state = state) } }
        val header = hasText("Europa Aktiv → Europa Index", substring = true) and hasClickAction()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(header)
        // Ihopfällt syns meravkastningen (radens mätdag, 4 dagar) men inte detaljerna (beloppet).
        composeRule.onNodeWithText("· 4 dagar", substring = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("Belopp:", substring = true).assertCountEquals(0)

        composeRule.onNode(header)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Hopfälld"))
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.onNode(header).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Utfälld"))
        composeRule.onAllNodesWithText("Belopp:", substring = true).assertCountEquals(1)
    }

    @Test
    fun `ett genomfört byte med registrerat sälj visar det verkliga beloppet`() {
        // Issue #317: kronorna räknas på säljets likvid, och den utfällda raden säger det.
        val sold = outcomeRow(5, "Sverige Aktiv" to "Sverige Index", sellNow = 1.0, buyNow = 2.0, followed = true, kind = SuggestionKind.RISK_PLAN)
            .copy(saleProceedsKr = 29_981.0)
        composeRule.setContent { FonderTheme { FacitContent(state = FacitUiState().withFacit(FacitSummary.summarize(listOf(sold)))) } }
        val header = hasText("Sverige Aktiv → Sverige Index", substring = true) and hasClickAction()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(header)
        composeRule.onNode(header).performClick()

        composeRule.onNodeWithText("Sålt för ${MoneyFormat.kr(29_981.0)}").assertExists()
        composeRule.onAllNodesWithText("Belopp:", substring = true).assertCountEquals(0)
    }
}
