package se.kodhast.fonder.ui.fondsok

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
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
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.domain.model.AvanzaSearchHit
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCompany
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.InstrumentType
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
        choice = FundSearchChoice.Company("SHB"),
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
            FundSearchContent(state = FundSearchUiState(list = state, choice = FundSearchChoice.AllCompanies), onRetry = onRetry)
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

    private val nt100 = AvanzaSearchHit("9001", "Nordisk Teknik 100 UCITS ETF", InstrumentType.ETF, "IE0000NT1001", "SEK", "NT100", "Stockholmsbörsen", riskLevel = 5)
    private val alpin = AvanzaSearchHit("9002", "Alpin Världsindex UCITS ETF", InstrumentType.ETF, null, "EUR", "ALPW", "Xetra")

    private val etfState = FundSearchUiState(
        list = ListUiState.Empty,
        query = "NT100",
        companies = persistentListOf(FundCompany(id = "SHB", name = "Handelsbanken")),
        choice = FundSearchChoice.Company("SHB"),
        avanza = AvanzaSearchState(term = "NT100", hits = persistentListOf(nt100))
    )

    @Test
    fun `ETF-träffen står i ett eget kort under katalogen och läggs till med namnet`() {
        val added = mutableListOf<AvanzaSearchHit>()
        composeRule.setContent { FonderTheme { FundSearchContent(state = etfState, onAddAvanzaHit = { added += it }) } }

        composeRule.onNodeWithText("Fondkatalogen").assertIsDisplayed()
        composeRule.onNodeWithText("Inga träffar på ”NT100”.").assertIsDisplayed()
        composeRule.onNodeWithText("Fonder hos Avanza").assertIsDisplayed()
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
        composeRule.setContent { FonderTheme { FundSearchContent(state = etfState.copy(query = "Alpin", avanza = AvanzaSearchState(term = "Alpin", hits = persistentListOf(alpin)))) } }

        composeRule.onNodeWithText(
            "Handlas bara i euro på Xetra. Appen följer börshandlade fonder som handlas i kronor, så den här går inte att lägga till."
        ).assertIsDisplayed()
        composeRule.onAllNodesWithText("Lägg till").assertCountEquals(0)
    }

    @Test
    fun `utan träffar hos Avanza ser Fondsök ut som förut`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = etfState.copy(avanza = AvanzaSearchState())) } }
        composeRule.onNodeWithText("Inga fonder hittades").assertIsDisplayed()
        composeRule.onAllNodesWithText("Fondkatalogen").assertCountEquals(0)
    }

    @Test
    fun `väljarläget visar träffarna hos Avanza med Välj och lämnar fonden med ISIN (HEM-10, ANA-13)`() {
        // Före #327 visade väljarläget inga träffar hos Avanza. En vald fond eller ETF bär sitt ISIN, som
        // jämförelsefonden och Pågående bytes alternativ sparas med.
        val picked = mutableListOf<Fund>()
        composeRule.setContent { FonderTheme { FundSearchContent(state = etfState, onPickFund = { picked += it }) } }

        composeRule.onNodeWithContentDescription("Välj Nordisk Teknik 100 UCITS ETF").performClick()

        assertEquals(listOf(Fund(fundId = "IE0000NT1001", name = "Nordisk Teknik 100 UCITS ETF", isin = "IE0000NT1001", instrumentType = InstrumentType.ETF)), picked)
    }

    @Test
    fun `skärmdump av Fondsök med ETF-träff`() = composeRule.captureLightAndDark("FundSearch_etf") {
        FundSearchContent(state = etfState)
    }

    @Test
    fun `skärmdump av Fondsök med ETF i annan valuta`() = composeRule.captureLightAndDark("FundSearch_etfOtherCurrency") {
        FundSearchContent(state = etfState.copy(query = "Alpin", avanza = AvanzaSearchState(term = "Alpin", hits = persistentListOf(alpin))))
    }

    // --- Valet "Sök hos" och fonder hos Avanza (NAV-3, issue #327) ---

    private val globalIndex = AvanzaSearchHit(
        "5001", "Nordisk Global Index", InstrumentType.FUND, "SE0000NGI001", "SEK",
        riskLevel = 4, fundType = "Aktiefond", indexFund = true, region = "Global", detailsLoaded = true
    )
    private val tillvaxtmarknader = AvanzaSearchHit(
        "5002", "Nordisk Tillväxtmarknader", InstrumentType.FUND, "SE0000NTM002", "SEK",
        riskLevel = 5, fundType = "Aktiefond", indexFund = true, region = "Tillväxtmarknader", detailsLoaded = true
    )

    private val avanzaEmpty = FundSearchUiState(
        list = ListUiState.Loading,
        companies = persistentListOf(FundCompany(id = FundCompany.HANDELSBANKEN_ID, name = "Handelsbanken"), FundCompany(id = "AMF", name = "AMF Fonder")),
        choice = FundSearchChoice.Avanza
    )

    private val avanzaHits = avanzaEmpty.copy(
        query = "nordisk",
        avanza = AvanzaSearchState(term = "nordisk", hits = persistentListOf(globalIndex, tillvaxtmarknader, nt100))
    )

    @Test
    fun `med Avanza valt och utan sökord står bara anvisningen, även medan katalogen laddas`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = avanzaEmpty) } }

        // Valet läses som en knapp med etikett och värde.
        composeRule.onNodeWithContentDescription("Sök hos, Avanza").assertIsDisplayed()
        composeRule.onNodeWithText("Skriv minst tre tecken. Sökningen går till Avanza och hittar både vanliga fonder och börshandlade fonder.").assertIsDisplayed()
        composeRule.onAllNodesWithText("Inga fonder hittades").assertCountEquals(0)
        composeRule.onAllNodesWithText("Fonder hos Avanza").assertCountEquals(0)
    }

    @Test
    fun `valet Sök hos har Avanza, Handelsbanken, Alla fondbolag och sedan bolagen`() {
        val chosen = mutableListOf<FundSearchChoice>()
        composeRule.setContent { FonderTheme { FundSearchContent(state = avanzaEmpty, onChoiceSelect = { chosen += it }) } }

        composeRule.onNodeWithContentDescription("Sök hos, Avanza").performClick()
        composeRule.onNodeWithText("Handelsbanken").assertIsDisplayed()
        composeRule.onNodeWithText("Alla fondbolag").assertIsDisplayed()
        composeRule.onNodeWithText("AMF Fonder").performClick()

        assertEquals(listOf<FundSearchChoice>(FundSearchChoice.Company("AMF")), chosen)
    }

    @Test
    fun `träffarna hos Avanza står i kortet Fonder hos Avanza med fondtyp, region och Lägg till`() {
        val added = mutableListOf<AvanzaSearchHit>()
        composeRule.setContent { FonderTheme { FundSearchContent(state = avanzaHits, onAddAvanzaHit = { added += it }) } }

        composeRule.onNodeWithText("Fonder hos Avanza").assertIsDisplayed()
        composeRule.onNodeWithText("Indexfond · Global").assertIsDisplayed()
        composeRule.onNodeWithText("Indexfond · Tillväxtmarknader").assertIsDisplayed()
        composeRule.onNodeWithText("NT100 · Stockholmsbörsen · handlas i kronor").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Risknivå 4 av 7", useUnmergedTree = true).assertExists()
        // Inget katalogkort och ingen anvisning när sökningen gett träffar.
        composeRule.onAllNodesWithText("Fondkatalogen").assertCountEquals(0)

        composeRule.onNodeWithContentDescription("Lägg till Nordisk Global Index").performClick()
        assertEquals(listOf(globalIndex), added)
    }

    @Test
    fun `en fond som redan finns i appen har bock`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = avanzaHits.copy(addedFundIds = persistentSetOf("SE0000NGI001"))) } }

        composeRule.onNodeWithContentDescription("Tillagd").assertIsDisplayed()
        composeRule.onAllNodesWithContentDescription("Lägg till Nordisk Global Index").assertCountEquals(0)
    }

    @Test
    fun `en fond utan ISIN hos Avanza säger varför och kan inte läggas till, en fond som slås upp väntar`() {
        val noIsin = AvanzaSearchHit("5003", "Nordisk Dollarränta (USD)", InstrumentType.FUND, null, "SEK", detailsLoaded = true)
        val pending = AvanzaSearchHit("5004", "Nordisk Obligation", InstrumentType.FUND, null, "SEK", region = "Sverige")
        composeRule.setContent {
            FonderTheme { FundSearchContent(state = avanzaHits.copy(avanza = AvanzaSearchState(term = "nordisk", hits = persistentListOf(noIsin, pending)))) }
        }

        composeRule.onNodeWithText("Avanza har inget ISIN för fonden, så den går inte att lägga till.").assertIsDisplayed()
        composeRule.onNodeWithText("Sverige").assertIsDisplayed()
        composeRule.onAllNodesWithText("Lägg till").assertCountEquals(0)
    }

    @Test
    fun `en sökning hos Avanza utan träffar säger det i kortet`() {
        composeRule.setContent {
            FonderTheme { FundSearchContent(state = avanzaHits.copy(query = "qqzz", avanza = AvanzaSearchState(term = "qqzz"))) }
        }

        composeRule.onNodeWithText("Fonder hos Avanza").assertIsDisplayed()
        composeRule.onNodeWithText("Inga träffar på ”qqzz”.").assertIsDisplayed()
    }

    @Test
    fun `ett fel hos Avanza har egen rubrik och Försök igen`() {
        var retries = 0
        val error = AppErrors.map(DataError.Network)
        composeRule.setContent {
            FonderTheme { FundSearchContent(state = avanzaHits.copy(avanza = AvanzaSearchState(term = "nordisk", error = error)), onRetry = { retries++ }) }
        }

        composeRule.onNodeWithText("Kunde inte söka hos Avanza").assertIsDisplayed()
        composeRule.onNodeWithText("Försök igen").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun `med Avanza valt och en ETF bland träffarna står förklaringen av ETF-er under (POR-11)`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = avanzaHits) } }

        composeRule.onNodeWithText("En börshandlad fond följs med dagens slutkurs. Avgiften finns inte hos källan, så den anger du själv på fondens sida.").assertExists()
    }

    @Test
    fun `med Avanza valt utan ETF bland träffarna står ingen förklaring`() {
        composeRule.setContent { FonderTheme { FundSearchContent(state = avanzaHits.copy(avanza = AvanzaSearchState(term = "nordisk", hits = persistentListOf(globalIndex)))) } }

        composeRule.onAllNodesWithText("En börshandlad fond följs med dagens slutkurs. Avgiften finns inte hos källan, så den anger du själv på fondens sida.").assertCountEquals(0)
    }

    @Test
    fun `ett sparat fondbolag som inte kan slås upp har ett värde och går att byta till Avanza`() {
        val chosen = mutableListOf<FundSearchChoice>()
        val saved = FundSearchUiState(list = ListUiState.Loading, choice = FundSearchChoice.Company("AMF"))
        var state by mutableStateOf(saved)
        composeRule.setContent { FonderTheme { FundSearchContent(state = state, onChoiceSelect = { chosen += it }) } }

        // Katalogen laddar: bolagets namn är okänt än.
        composeRule.onNodeWithContentDescription("Sök hos, Hämtar fondbolag …").assertIsDisplayed()

        // Katalogen gick inte att hämta.
        state = saved.copy(list = ListUiState.Error(AppErrors.map(DataError.Network)))
        composeRule.onNodeWithContentDescription("Sök hos, Fondbolag").performClick()
        composeRule.onNodeWithText("Avanza").performClick()

        assertEquals(listOf<FundSearchChoice>(FundSearchChoice.Avanza), chosen)
    }

    @Test
    fun `skärmdump av Fondsök med Avanza förvalt utan sökord`() = composeRule.captureLightAndDark("FundSearch_avanzaEmpty") {
        FundSearchContent(state = avanzaEmpty)
    }

    @Test
    fun `skärmdump av Fondsök med träffar hos Avanza`() = composeRule.captureLightAndDark("FundSearch_avanza") {
        FundSearchContent(state = avanzaHits)
    }
}
