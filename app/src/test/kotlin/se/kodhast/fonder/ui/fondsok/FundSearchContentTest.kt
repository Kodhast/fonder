package se.kodhast.fonder.ui.fondsok

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.domain.model.EtfSearchHit
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCompany
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.contracts
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.common.ListUiState
import se.kodhast.ui.testing.runListScreenContract

/**
 * Fondsök på listramen i JVM med Robolectric: ramens kontrakt (laddning, "Inga fonder hittades", fel med
 * fondsökens egen rubrik och "Försök igen", NFR-6, NAV-3), träffraderna med risknivå (UI-10) och knappen
 * med fondens namn (UI-3), och en skärmdump ljust + mörkt enligt mockupen. Påhittade fonder.
 */
@RunWith(RobolectricTestRunner::class)
class FundSearchContentTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val globalA = Fund(fundId = "1", name = "Globalfond A")
    private val hallbar = Fund(fundId = "2", name = "Global Hållbar C")
    private val tillvaxt = Fund(fundId = "3", name = "Globalfond Tillväxt")
    private val ranta = Fund(fundId = "4", name = "Global Räntefond")
    private val smabolag = Fund(fundId = "5", name = "Global Småbolag D")

    private val content = FundSearchUiState(
        list = ListUiState.Content(persistentListOf(globalA, hallbar, tillvaxt, ranta, smabolag)),
        query = "global",
        companies = persistentListOf(FundCompany(id = "SHB", name = "Handelsbanken")),
        addedFundIds = persistentSetOf(globalA.fundId),
        riskLevels = persistentMapOf(globalA.fundId to 4, hallbar.fundId to 4, tillvaxt.fundId to 5, ranta.fundId to 2)
    )

    @Test
    fun `Fondsök följer listramens kontrakt utan lägg till och med egen felrubrik`() {
        composeRule.runListScreenContract(
            environment = contracts,
            item = globalA,
            itemText = "Globalfond A",
            emptyTitle = "Inga fonder hittades",
            addLabel = null,
            errorTitle = "Kunde inte hämta fondlistan"
        ) { state, _, onRetry ->
            FundSearchContent(state = FundSearchUiState(list = state), onRetry = onRetry)
        }
    }

    @Test
    fun `träffraden visar risknivån och knappen läses med fondens namn`() {
        val added = mutableListOf<String>()
        composeRule.setContent { FonderTheme { FundSearchContent(state = content, onAddFund = { added += it.name }) } }

        composeRule.onNodeWithText("Risk 5/7").assertIsDisplayed()
        composeRule.onNodeWithText("Risk okänd").assertIsDisplayed()
        // En redan bevakad fond har en bock i stället för knappen.
        composeRule.onNodeWithContentDescription("Tillagd").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Lägg till Global Hållbar C").performClick()
        assertEquals(listOf("Global Hållbar C"), added)
    }

    @Test
    fun `träffraden har TalkBack-åtgärden Kopiera fondnamn på noden med namnet (UI-16)`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = content) } }

        val node = composeRule.onNodeWithText("Global Hållbar C").fetchSemanticsNode()
        val action = node.config[SemanticsActions.CustomActions].single { it.label == "Kopiera fondnamn" }
        composeRule.runOnUiThread { action.action() }
        composeRule.waitForIdle()

        val clipboard = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
        assertEquals("Global Hållbar C", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun `fälten står kvar när sökningen inte ger några träffar`() {
        composeRule.setContent {
            FonderTheme { FundSearchContent(state = content.copy(list = ListUiState.Empty)) }
        }
        composeRule.onNodeWithText("Sök fond").assertIsDisplayed()
        composeRule.onNodeWithText("Inga fonder hittades").assertIsDisplayed()
    }

    @Test
    fun `skärmdump av Fondsök på listramen`() = composeRule.captureLightAndDark("FundSearch_content") {
        FundSearchContent(state = content)
    }
    // --- Börshandlade fonder hos Avanza (POR-11, issue #304) ---

    private val nt100 = EtfSearchHit("9001", "Nordisk Teknik 100 UCITS ETF", "IE0000NT1001", "NT100", "SEK", "Stockholmsbörsen")
    private val alpin = EtfSearchHit("9002", "Alpin Världsindex UCITS ETF", null, "ALPW", "EUR", "Xetra")

    private val etfState = FundSearchUiState(
        list = ListUiState.Empty,
        query = "NT100",
        companies = persistentListOf(FundCompany(id = "SHB", name = "Handelsbanken")),
        etfHits = persistentListOf(nt100),
        etfRiskLevels = persistentMapOf(nt100.orderbookId to 5)
    )

    @Test
    fun `ETF-träffen står i ett eget kort under katalogen och läggs till med namnet`() {
        val added = mutableListOf<EtfSearchHit>()
        composeRule.setContent { FonderTheme { FundSearchContent(state = etfState, onAddEtf = { added += it }) } }

        composeRule.onNodeWithText("Fondkatalogen").assertIsDisplayed()
        composeRule.onNodeWithText("Inga träffar på ”NT100”.").assertIsDisplayed()
        composeRule.onNodeWithText("Börshandlade fonder hos Avanza").assertIsDisplayed()
        composeRule.onNodeWithText("NT100 · Stockholmsbörsen · handlas i kronor").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Risknivå 5 av 7", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithContentDescription("Börshandlad fond", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("En börshandlad fond följs med dagens slutkurs. Avgiften finns inte hos källan, så den anger du själv på fondens sida.").assertExists()
        // Den tomma katalogens stora tomma läge visas inte när ETF-kortet har något att visa.
        composeRule.onAllNodesWithText("Inga fonder hittades").assertCountEquals(0)

        composeRule.onNodeWithContentDescription("Lägg till Nordisk Teknik 100 UCITS ETF").performClick()
        assertEquals(listOf(nt100), added)
    }

    @Test
    fun `en tillagd ETF har bock i stället för knappen`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = etfState.copy(addedFundIds = persistentSetOf("IE0000NT1001"))) } }

        composeRule.onNodeWithContentDescription("Tillagd").assertIsDisplayed()
        composeRule.onAllNodesWithText("Lägg till").assertCountEquals(0)
    }

    @Test
    fun `ETF i annan valuta säger varför och kan inte läggas till`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = etfState.copy(query = "Alpin", etfHits = persistentListOf(alpin))) } }

        composeRule.onNodeWithText(
            "Handlas bara i euro på Xetra. Appen följer börshandlade fonder som handlas i kronor, så den här går inte att lägga till."
        ).assertIsDisplayed()
        composeRule.onAllNodesWithText("Lägg till").assertCountEquals(0)
    }

    @Test
    fun `utan ETF-träffar och i väljarläget ser Fondsök ut som förut`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = etfState.copy(etfHits = persistentListOf()), onPickFund = {}) } }
        composeRule.onNodeWithText("Inga fonder hittades").assertIsDisplayed()
        composeRule.onAllNodesWithText("Fondkatalogen").assertCountEquals(0)
    }

    @Test
    fun `väljarläget visar inga ETF-träffar`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = etfState, onPickFund = {}) } }
        composeRule.onAllNodesWithText("Nordisk Teknik 100 UCITS ETF").assertCountEquals(0)
        composeRule.onNodeWithText("Inga fonder hittades").assertIsDisplayed()
    }

    @Test
    fun `skärmdump av Fondsök med ETF-träff`() = composeRule.captureLightAndDark("FundSearch_etf") {
        FundSearchContent(state = etfState)
    }

    @Test
    fun `skärmdump av Fondsök med ETF i annan valuta`() = composeRule.captureLightAndDark("FundSearch_etfOtherCurrency") {
        FundSearchContent(state = etfState.copy(query = "Alpin", etfHits = persistentListOf(alpin)))
    }
}
