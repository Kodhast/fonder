package se.kodhast.fonder.ui.transaktioner

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.MoneyFormat
import se.kodhast.fonder.domain.usecase.RealizedGainCalculator
import se.kodhast.fonder.domain.usecase.TaxCalc
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.testing.contracts
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.fonder.ui.theme.GainLight
import se.kodhast.fonder.ui.theme.LossLight
import se.kodhast.ui.common.ListUiState
import se.kodhast.ui.common.toListUiState
import se.kodhast.ui.testing.runListScreenContract

/**
 * Fliken Händelser i JVM med Robolectric: listramens kontrakt (laddning, tomt med "Ny transaktion" och
 * "Importera avräkningsnota", fel med "Försök igen", NFR-6, TRX-7), filterraden (TRX-3), kortet med årets
 * realiserade resultat (TRX-4), säljraden med vinst, förlust och osäkert resultat (SLD-1/SLD-2), det
 * uppskattade datumet med förklaring och rättning (TRX-9), och
 * skärmdumpar ljust + mörkt i "Alla", "Sälj" och utan transaktioner enligt mockupen. Radernas utfällning, bevakning och radering testas
 * instrumenterat i `androidTest/…/ui/transaktioner/TransaktionerScreenTest`.
 */
@RunWith(RobolectricTestRunner::class)
class TransaktionerScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun day(month: Int, dayOfMonth: Int, year: Int = 2026) = LocalDate.of(year, month, dayOfMonth).toEpochDay()

    /** Mockupens lista med påhittade fonder: ett sälj med vinst, ett med förlust, ett osäkert och några köp. */
    private val transactions = listOf(
        Transaction(id = 9, fundId = "SB", type = TransactionType.SALJ, epochDay = day(10, 2), shares = 100.0, pricePerShare = 300.0),
        Transaction(id = 8, fundId = "GI", type = TransactionType.KOP, epochDay = day(9, 25), shares = 10.0, pricePerShare = 200.0),
        Transaction(id = 7, fundId = "TM", type = TransactionType.SALJ, epochDay = day(9, 1), shares = 50.0, pricePerShare = 90.0, fee = 20.0),
        Transaction(id = 6, fundId = "RF", type = TransactionType.SALJ, epochDay = day(8, 20), shares = 30.0, pricePerShare = 35.0),
        Transaction(id = 5, fundId = "RF", type = TransactionType.KOP, epochDay = day(8, 12), shares = 10.0, pricePerShare = 100.0),
        Transaction(id = 4, fundId = "GI", type = TransactionType.KOP, epochDay = day(7, 25), shares = 10.0, pricePerShare = 200.0),
        Transaction(id = 3, fundId = "TM", type = TransactionType.KOP, epochDay = day(3, 4), shares = 50.0, pricePerShare = 100.0),
        Transaction(id = 2, fundId = "SB", type = TransactionType.KOP, epochDay = day(5, 10, year = 2024), shares = 100.0, pricePerShare = 278.6)
    )

    private val names = mapOf("SB" to "Sverige Småbolag", "GI" to "Global Indexfond A", "TM" to "Tillväxtmarknad Bred", "RF" to "Räntefond Kort")

    /** Radens titelrad (bibliotekets `Foldout`), som bär klicket och läget; texten är radens `ItemRow` under den. */
    private fun rowHeader(text: String, state: String? = null): SemanticsMatcher {
        // Raden utan datumkolumn slås ihop till en nod med texten själv (1.12.4); en ättling räcker också.
        val header = hasClickAction() and (hasText(text, substring = true) or hasAnyDescendant(hasText(text, substring = true)))
        return if (state == null) header else header and hasStateDescription(state)
    }

    private fun state(filter: HandelseFilter = HandelseFilter.ALLA): TransaktionerUiState {
        val sales = RealizedGainCalculator.compute(transactions)
        val salesById = sales.associateBy { it.transactionId }
        return TransaktionerUiState(
            list = transactions.map { tx -> TransaktionRad(transaction = tx, fundName = names.getValue(tx.fundId), sale = salesById[tx.id]) }.toListUiState(),
            filter = filter,
            yearRealized = RealizedGainCalculator.totalForYear(sales, 2026),
            totalRealized = RealizedGainCalculator.total(sales)
        )
    }

    /** Samma lista i depå/AF (TRX-8): skatten på årets vinst efter kvittning och schablonintäkten på 250 000 kr den 1 januari. */
    private fun depaState(): TransaktionerUiState = state().copy(
        depa = true,
        yearRealizedTax = TaxCalc.realizedTax(RealizedGainCalculator.compute(transactions), 2026),
        standardIncomeTax = TaxCalc.StandardIncomeTax(valueAtYearStart = 250_000.0, tax = TaxCalc.fundStandardIncomeTax(250_000.0))
    )

    @Test
    fun `Händelser följer listramens kontrakt utan lägg till men med vägarna till första transaktionen`() {
        val row = TransaktionRad(transaction = transactions.first(), fundName = "Sverige Småbolag")
        composeRule.runListScreenContract(
            environment = contracts,
            item = row,
            itemText = "Sverige Småbolag",
            emptyTitle = "Inga transaktioner",
            addLabel = null,
            emptyActions = listOf("Ny transaktion", "Importera avräkningsnota")
        ) { state, _, onRetry ->
            TransaktionerContent(state = TransaktionerUiState(list = state), onRetry = onRetry)
        }
    }

    @Test
    fun `det tomma lägets knappar öppnar formuläret och avräkningsnotan och filtret står kvar`() {
        var opened = ""
        composeRule.setContent {
            FonderTheme {
                TransaktionerContent(
                    state = TransaktionerUiState(list = ListUiState.Empty),
                    onNewTransaction = { opened += "ny;" },
                    onImportOrders = { opened += "import;" }
                )
            }
        }
        composeRule.onNode(hasText("Alla") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).assertIsDisplayed()
        composeRule.onNodeWithText("Ny transaktion").performClick()
        composeRule.onNodeWithText("Importera avräkningsnota").performClick()
        assertEquals("ny;import;", opened)
    }

    @Test
    fun `ett filter utan träffar visar sitt eget tomma läge utan knappar`() {
        val onlyBuys = transactions.filter { it.type == TransactionType.KOP }
            .map { TransaktionRad(transaction = it, fundName = names.getValue(it.fundId)) }
        composeRule.setContent {
            FonderTheme { TransaktionerContent(state = TransaktionerUiState(list = onlyBuys.toListUiState(), filter = HandelseFilter.SALJ)) }
        }
        composeRule.onNodeWithText("Inga sälj ännu").assertIsDisplayed()
        composeRule.onNodeWithText("Ny transaktion").assertDoesNotExist()
    }

    @Test
    fun `filterraden har Alla Kop och Salj och ett val rapporteras`() {
        var selected: HandelseFilter? = null
        composeRule.setContent { FonderTheme { TransaktionerContent(state = state(), onFilterSelect = { selected = it }) } }

        // Etiketterna "Köp"/"Sälj" står även i radernas undertext – filtret är radiovalen.
        fun choice(label: String) = composeRule.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        choice("Alla").assertIsSelected()
        choice("Köp").assertIsDisplayed()
        choice("Sälj").performClick()

        assertEquals(HandelseFilter.SALJ, selected)
    }

    @Test
    fun `raderna har en etikett per manad och dagen forst i undertexten utan datumkolumn`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = state()) } }

        // En etikett per månad, även när månaden har flera rader (september: ett köp och ett sälj).
        composeRule.onAllNodesWithText("Oktober 2026").assertCountEquals(1)
        composeRule.onAllNodesWithText("September 2026").assertCountEquals(1)
        composeRule.onNodeWithText("2 okt · Sälj · vinst +2", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("25 sep · Köp", substring = true).assertIsDisplayed()
        // Den gamla datumkolumnen finns inte kvar.
        composeRule.onAllNodesWithText("2026-10-02").assertCountEquals(0)
    }

    @Test
    fun `kortet visar arets realiserade resultat och saljraderna resultatet i undertexten`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = state()) } }

        composeRule.onNodeWithText("Realiserat resultat i år").assertIsDisplayed()
        // 30 000 − 27 860 = 2 140 kr vinst.
        composeRule.onNodeWithText("Sälj · vinst +2", substring = true).assertIsDisplayed()
        // 4 500 − 20 − 5 000 = −520 kr förlust.
        composeRule.onNodeWithText("Sälj · förlust −520,00 kr", substring = true).assertIsDisplayed()
        // 30 andelar sålda men bara 10 köpta: osäkert, i text (SLD-2).
        composeRule.onNodeWithText("· osäkert", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Osäkert — något sälj saknar matchande köp i historiken.").assertIsDisplayed()
        // Totalen sedan start står bara i säljfiltret.
        composeRule.onNodeWithText("Totalt realiserat resultat").assertDoesNotExist()
    }

    @Test
    fun `saljets resultat i undertexten har vinstens eller forlustens farg och resten ingen`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = state(HandelseFilter.SALJ)) } }

        /** Undertextens färgade delar som (text, färg). */
        fun coloured(subtitle: String): List<Pair<String, Color>> {
            val text = composeRule.onNodeWithText(subtitle, substring = true, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsProperties.Text].single()
            // Beloppen har hårda mellanslag; jämför med vanliga.
            return text.spanStyles.map { text.text.substring(it.start, it.end).replace('\u00A0', ' ').replace('\u202F', ' ') to it.item.color }
        }
        assertEquals(listOf("vinst +2 140 kr" to GainLight), coloured("2 okt · Sälj"))
        assertEquals(listOf("förlust −520,00 kr" to LossLight), coloured("1 sep · Sälj"))
        // Ett osäkert resultat färgas också, men inte "· osäkert" efter det (SLD-2).
        assertEquals(listOf("vinst +50,00 kr" to GainLight), coloured("20 aug · Sälj"))
    }

    @Test
    fun `en saljrad laser upp om den ar ihopfalld eller utfalld`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = state(HandelseFilter.SALJ)) } }

        composeRule.onNode(rowHeader("Sälj · förlust −520,00 kr", "Hopfälld")).assertExists().performClick()
        composeRule.onNode(rowHeader("Sälj · förlust −520,00 kr", "Utfälld")).assertExists()
    }

    @Test
    fun `saljfiltret visar totalen sedan start och kopfiltret inget realiserat resultat`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = state(HandelseFilter.SALJ)) } }
        composeRule.onNodeWithText("Totalt realiserat resultat").assertIsDisplayed()
        composeRule.onNodeWithText("Global Indexfond A").assertDoesNotExist()
    }

    @Test
    fun `kopfiltret visar inget realiserat resultat`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = state(HandelseFilter.KOP)) } }
        composeRule.onNodeWithText("Realiserat resultat i år").assertDoesNotExist()
        composeRule.onNodeWithText("Sälj · vinst", substring = true).assertDoesNotExist()
    }

    @Test
    fun `listan renderas lat – rad 200 komponeras forst nar man skrollat dit`() {
        // Ett månadssparande ger hundratals transaktioner; de ska inte komponeras i förväg.
        val many = (1..300).map { n ->
            TransaktionRad(
                transaction = Transaction(id = n.toLong(), fundId = "F$n", type = TransactionType.KOP, epochDay = day(1, 1) - n, shares = 1.0, pricePerShare = 100.0),
                fundName = "Fond nr $n"
            )
        }
        composeRule.setContent {
            FonderTheme { TransaktionerContent(state = TransaktionerUiState(list = many.toListUiState())) }
        }

        composeRule.onNodeWithText("Fond nr 1").assertIsDisplayed()
        composeRule.onNodeWithText("Fond nr 200").assertDoesNotExist()

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Fond nr 200"))
        composeRule.onNodeWithText("Fond nr 200").assertIsDisplayed()
        composeRule.onNodeWithText("Fond nr 1").assertDoesNotExist()
    }

    @Test
    fun `skärmdump av Händelser i Alla`() = composeRule.captureLightAndDark("HandelserScreen_alla") {
        TransaktionerContent(state = state())
    }

    @Test
    fun `skärmdump av Händelser i Sälj`() = composeRule.captureLightAndDark("HandelserScreen_salj") {
        TransaktionerContent(state = state(HandelseFilter.SALJ))
    }

    @Test
    fun `skärmdump av Händelser utan transaktioner`() = composeRule.captureLightAndDark("HandelserScreen_tomt") {
        TransaktionerContent(state = TransaktionerUiState(list = ListUiState.Empty))
    }

    // --- Uppskattat datum (TRX-9, issue #222) ---

    /** Senaste först som i DAO:n: ett sälj, ett importerat köp med uppskattat datum och ett vanligt köp. */
    private val estimatedTransactions = listOf(
        Transaction(id = 11, fundId = "SB", type = TransactionType.SALJ, epochDay = day(2, 10), shares = 10.0, pricePerShare = 300.0),
        Transaction(id = 12, fundId = "GI", type = TransactionType.KOP, epochDay = day(3, 14, year = 2025), shares = 42.0, pricePerShare = 184.5, dateEstimated = true),
        Transaction(id = 10, fundId = "SB", type = TransactionType.KOP, epochDay = day(1, 5, year = 2024), shares = 20.0, pricePerShare = 270.0)
    )

    private fun estimatedState(): TransaktionerUiState {
        val sales = RealizedGainCalculator.compute(estimatedTransactions).associateBy { it.transactionId }
        return TransaktionerUiState(
            list = estimatedTransactions.map { tx -> TransaktionRad(transaction = tx, fundName = names.getValue(tx.fundId), sale = sales[tx.id]) }.toListUiState()
        )
    }

    @Test
    fun `ett uppskattat datum märks i undertexten och bara på den raden`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = estimatedState()) } }
        composeRule.onNodeWithText("Köp · uppskattat datum", substring = true).assertIsDisplayed()
        composeRule.onAllNodes(hasText("uppskattat datum", substring = true)).assertCountEquals(1)
    }

    @Test
    fun `ett osäkert sälj med uppskattat datum får båda tilläggen`() {
        val tx = Transaction(id = 1, fundId = "RF", type = TransactionType.SALJ, epochDay = day(2, 1), shares = 10.0, pricePerShare = 100.0, dateEstimated = true)
        val sale = RealizedGainCalculator.compute(listOf(tx)).single()
        composeRule.setContent {
            FonderTheme { TransaktionerContent(state = TransaktionerUiState(list = listOf(TransaktionRad(tx, "Räntefond Kort", sale)).toListUiState())) }
        }
        composeRule.onNodeWithText("· osäkert · uppskattat datum", substring = true).assertIsDisplayed()
        // Bara resultatet är färgat, inte tilläggen efter det.
        val text = composeRule.onNodeWithText("· osäkert · uppskattat datum", substring = true, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].single()
        val span = text.spanStyles.single()
        val coloured = text.text.substring(span.start, span.end)
        assertTrue(coloured, coloured.startsWith("vinst") || coloured.startsWith("förlust"))
        assertTrue(coloured, coloured.endsWith("kr"))
    }

    @Test
    fun `utfälld rad med uppskattat datum förklarar det och rättas med Ändra`() {
        var edited: Long? = null
        composeRule.setContent {
            FonderTheme { TransaktionerContent(state = estimatedState(), onEditTransaction = { edited = it }) }
        }
        composeRule.onNodeWithText("Importen uppskattade datumet", substring = true).assertDoesNotExist()

        composeRule.onNodeWithText("Köp · uppskattat datum", substring = true).performClick()
        composeRule.onNodeWithText("Importen uppskattade datumet", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("rätta det med Ändra", substring = true).assertIsDisplayed()
        // Datumrättningen i raden är borta (TRX-9 → TRX-10): Ändra är enda vägen.
        composeRule.onNodeWithContentDescription("Rätta datum", substring = true).assertDoesNotExist()

        composeRule.onNodeWithText("Ändra").performClick()
        assertEquals(12L, edited)
    }

    @Test
    fun `utfällt köp med känt datum har ingen förklaring men Ändra`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = estimatedState()) } }
        // Det vanliga köpet i Sverige Småbolag (det andra köpet är det uppskattade).
        composeRule.onNode(hasClickAction() and hasStateDescription("Hopfälld") and hasAnyDescendant(hasText("Sverige Småbolag")) and hasAnyDescendant(hasText("5 jan · Köp")), useUnmergedTree = true).performClick()
        composeRule.onNode(hasClickAction() and hasStateDescription("Utfälld") and hasAnyDescendant(hasText("Sverige Småbolag")) and hasAnyDescendant(hasText("5 jan · Köp")), useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Importen uppskattade datumet", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Ändra").assertIsDisplayed()
    }

    @Test
    fun `Ändra står före Radera i det utfällda och bara där`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = estimatedState()) } }
        composeRule.onNodeWithText("Ändra").assertDoesNotExist()

        composeRule.onNodeWithText("Köp · uppskattat datum", substring = true).performClick()
        val edit = composeRule.onNodeWithText("Ändra").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val delete = composeRule.onNodeWithText("Radera").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Ändra ska stå före Radera", edit.right <= delete.left)
    }

    // --- Radera en rad (TRX-2, android-ui #118) ---

    @Test
    fun `Radera står sist i det utfällda och frågar innan transaktionen raderas`() {
        var deleted: Long? = null
        composeRule.setContent { FonderTheme { TransaktionerContent(state = estimatedState(), onDeleteTransaction = { deleted = it }) } }
        composeRule.onNodeWithText("Radera").assertDoesNotExist()

        composeRule.onNodeWithText("Köp · uppskattat datum", substring = true).performClick()
        composeRule.onNodeWithText("Radera").performClick()
        composeRule.onNodeWithText("Radera transaktion?").assertIsDisplayed()
        assertEquals(null, deleted)
        composeRule.onAllNodesWithText("Radera")[1].performClick()

        assertEquals(12L, deleted)
    }

    @Test
    fun `svep åt vänster frågar i samma dialog och Avbryt raderar inget`() {
        var deleted: Long? = null
        composeRule.setContent { FonderTheme { TransaktionerContent(state = estimatedState(), onDeleteTransaction = { deleted = it }) } }

        composeRule.onNodeWithText("Köp · uppskattat datum", substring = true).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Radera transaktion?").assertIsDisplayed()
        composeRule.onNodeWithText("Avbryt").performClick()

        assertEquals(null, deleted)
        composeRule.onNodeWithText("Radera transaktion?").assertDoesNotExist()
    }

    @Test
    fun `långtryck raderar inte och frågar inte`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = estimatedState()) } }

        composeRule.onNodeWithText("Köp · uppskattat datum", substring = true).performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Radera transaktion?").assertDoesNotExist()
    }

    @Test
    fun `skärmdump av Händelser utfälld med Radera`() = composeRule.captureLightAndDark(
        "HandelserScreen_radera",
        prepare = { onNode(rowHeader("Sälj · förlust")).performSemanticsAction(SemanticsActions.OnClick) }
    ) {
        TransaktionerContent(state = state(HandelseFilter.SALJ))
    }

    @Test
    fun `skärmdump av Händelser med uppskattat datum`() = composeRule.captureLightAndDark("HandelserScreen_uppskattat") {
        TransaktionerContent(state = estimatedState())
    }

    @Test
    fun `skärmdump av Händelser med uppskattat datum utfällt`() = composeRule.captureLightAndDark(
        "HandelserScreen_uppskattat_utfalld",
        prepare = {
            // Semantikens klick, inte ett tryck: ett tryck lämnar plattformens ripple (med slumpat
            // brusmönster) kvar i bilden, olika mellan körningar.
            onNode(rowHeader("Köp · uppskattat datum")).performSemanticsAction(SemanticsActions.OnClick)
        }
    ) {
        TransaktionerContent(state = estimatedState())
    }

    // --- Ungefärlig skatt i depå/AF (TRX-8, issue #199) ---

    @Test
    fun `depa visar vinster och forluster, skatten och schablonintakten med forklaring`() {
        val state = depaState()
        composeRule.setContent { FonderTheme { TransaktionerContent(state = state) } }
        val tax = state.yearRealizedTax
        composeRule.onNodeWithText("vinster ${MoneyFormat.krWhole(tax.gains)} · förluster ${MoneyFormat.krWhole(tax.losses)}").assertIsDisplayed()
        composeRule.onNodeWithText("Varav skatt").assertIsDisplayed()
        composeRule.onNodeWithText("30 % på vinst efter kvittning").assertIsDisplayed()
        composeRule.onNodeWithText("ca ${MoneyFormat.krWhole(-tax.tax)}").assertIsDisplayed()
        composeRule.onNodeWithText("Schablonintäkt fonder").assertIsDisplayed()
        composeRule.onNodeWithText("0,4 % av ${MoneyFormat.krWhole(250_000.0)} den 1 januari, skatt 30 %").assertIsDisplayed()
        composeRule.onNodeWithText("ca ${MoneyFormat.krWhole(-300.0)}").assertIsDisplayed()
        composeRule.onNodeWithText("Ungefärlig skatt för att du ska se storleksordningen.", substring = true).assertIsDisplayed()
    }

    @Test
    fun `isk visar ingen skatt i arskortet`() {
        composeRule.setContent { FonderTheme { TransaktionerContent(state = state()) } }
        composeRule.onNodeWithText("Varav skatt").assertDoesNotExist()
        composeRule.onNodeWithText("Schablonintäkt fonder").assertDoesNotExist()
        composeRule.onNodeWithText("vinster", substring = true).assertDoesNotExist()
    }

    @Test
    fun `skärmdump av Händelser i depå med skatt`() = composeRule.captureLightAndDark("HandelserScreen_depa") {
        TransaktionerContent(state = depaState())
    }
}
