package se.kodhast.fonder.ui.imports

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.time.LocalDate
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.ImportSkippedRows
import se.kodhast.fonder.domain.model.ImportedOrderTransaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.SwitchDecision
import se.kodhast.fonder.domain.usecase.SwitchOption
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.fonder.ui.transaktioner.SwitchFieldUi
import se.kodhast.fonder.ui.transaktioner.SwitchOptionLabel
import se.kodhast.fonder.ui.transaktioner.SwitchOptionUi

/**
 * Granskningen av avräkningsnotorna med bytesväljaren per rad (IMP-6/BYT-2, issue #144): säljen
 * före köpen, ett köp som avslutar bytet en säljrad ovan startar, och skärmdump ljust + mörkt
 * enligt mockupen "Importera avräkningsnotor – granskning". Avanzas export med en rad som redan finns
 * och överhoppade rader (IMP-10, IMP-11, issue #305). Påhittade fonder.
 */
@RunWith(RobolectricTestRunner::class)
class ImportOrdersScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val none = SwitchOptionUi(SwitchOption.Decide(SwitchDecision.None), SwitchOptionLabel.NoSwitch)
    private val standalone = SwitchOptionUi(SwitchOption.Decide(SwitchDecision.Standalone), SwitchOptionLabel.Standalone)
    private val planRow = SwitchOptionUi(
        SwitchOption.Decide(SwitchDecision.ForSuggestion(42, 4)),
        SwitchOptionLabel.PlanRow(0, "Swedbank Robur Ny Teknik", "Länsförsäkringar Global Indexnära")
    )
    private val fromSaleRow = SwitchOptionUi(
        SwitchOption.Decide(SwitchDecision.ClosesWatchOfEntry(0)),
        SwitchOptionLabel.SaleRow("Swedbank Robur Ny Teknik")
    )

    private fun row(name: String, isin: String, type: TransactionType, day: Int, shares: Double, price: Double, field: SwitchFieldUi) = ImportOrderRowUiState(
        transaction = ImportedOrderTransaction(
            isin = isin, fundCompanyName = "Fondbolaget", fundName = name, type = type,
            epochDay = LocalDate.of(2026, 10, day).toEpochDay(), shares = shares, pricePerShare = price,
            amount = shares * price, sourceFileName = "nota-$day.pdf"
        ),
        matchedFund = Fund(fundId = isin, name = name, isin = isin),
        matchConfidence = 1.0,
        date = LocalDate.of(2026, 10, day),
        sharesText = shares.toString(),
        priceText = price.toString(),
        switchField = field
    )

    private val state = ImportOrdersUiState(
        filesSelected = true,
        switchReady = true,
        rows = persistentListOf(
            row(
                "Swedbank Robur Ny Teknik",
                "SE0000000101",
                TransactionType.SALJ,
                10,
                22.716,
                810.0,
                SwitchFieldUi(TransactionType.SALJ, persistentListOf(none, standalone, planRow), selected = planRow)
            ),
            row(
                "Spiltan Aktiefond Investmentbolag",
                "SE0000000102",
                TransactionType.SALJ,
                10,
                31.0,
                412.5,
                SwitchFieldUi(TransactionType.SALJ, persistentListOf(none, standalone), selected = none)
            ),
            row(
                "Länsförsäkringar Global Indexnära",
                "SE0000000103",
                TransactionType.KOP,
                13,
                41.9649,
                438.46,
                SwitchFieldUi(TransactionType.KOP, persistentListOf(none, fromSaleRow), selected = fromSaleRow)
            )
        )
    )

    @Composable
    private fun Review(state: ImportOrdersUiState) = ImportOrdersContent(
        state = state,
        onFundOverride = { _, _ -> },
        onIncludedChange = { _, _ -> },
        onDateChange = { _, _ -> },
        onSharesTextChange = { _, _ -> },
        onPriceTextChange = { _, _ -> },
        onSwitchSelect = { _, _ -> },
        onImport = {}
    )

    @Test
    fun `varje rad har sin bytesfraga och ett kop kan avsluta bytet saljraden ovan startar`() {
        composeRule.setContent { FonderTheme { Review(state) } }

        composeRule.onNodeWithText(
            "Säljen importeras före köpen, så ett köp kan höra till ett byte som ett sälj i samma import startar."
        ).assertIsDisplayed()
        composeRule.onNode(hasContentDescription("Byte, Byte 1 · Sälj Swedbank Robur Ny Teknik → Köp Länsförsäkringar Global Indexnära"))
            .assertExists()
        composeRule.onNodeWithText("Importera 3 transaktioner").assertIsEnabled()
    }

    @Test
    fun `en obesvarad fraga slacker importen`() {
        val unanswered = state.copy(
            rows = state.rows.mapIndexed { index, row ->
                if (index == 2) row.copy(switchField = row.switchField!!.copy(selected = null)) else row
            }.toImmutableList()
        )
        composeRule.setContent { FonderTheme { Review(unanswered) } }

        composeRule.onNodeWithText("Importera 3 transaktioner").assertIsNotEnabled()
    }

    @Config(qualifiers = "w390dp-h2400dp-xxhdpi")
    @Test
    fun `skärmdump granskning med bytesväljare`() = composeRule.captureLightAndDark("ImportOrders_review") {
        Review(state)
    }

    @Test
    fun `ett läsfel visas under importens rubrik och Försök igen öppnar filväljaren igen (NFR-6)`() {
        var picks = 0
        composeRule.setContent {
            FonderTheme {
                ImportOrdersContent(
                    state = ImportOrdersUiState(filesSelected = true, error = AppErrors.map(DataError.ImportNoTransactions)),
                    onFundOverride = { _, _ -> },
                    onIncludedChange = { _, _ -> },
                    onDateChange = { _, _ -> },
                    onSharesTextChange = { _, _ -> },
                    onPriceTextChange = { _, _ -> },
                    onSwitchSelect = { _, _ -> },
                    onImport = {},
                    onPick = { picks++ }
                )
            }
        }

        // Rubriken står både i toppraden och som felets rubrik.
        composeRule.onAllNodesWithText("Importera transaktioner").assertCountEquals(2)
        composeRule.onNodeWithText("Försök igen").performClick()

        assertEquals(1, picks)
    }

    /** Avanzas export: två köp, det första redan inskrivet för hand, och rader som hoppades över. */
    private val avanzaState = ImportOrdersUiState(
        filesSelected = true,
        switchReady = true,
        skippedRows = persistentListOf(ImportSkippedRows("transaktioner.xlsx", mapOf("Insättning" to 2, "Utdelning" to 1), unreadable = 1)),
        rows = persistentListOf(
            row(
                "Testfond Global Index A",
                "SE0000000301",
                TransactionType.KOP,
                3,
                87.2519,
                123.45,
                SwitchFieldUi(TransactionType.KOP, persistentListOf(none, standalone), selected = none)
            ).let { it.copy(transaction = it.transaction.copy(sourceFileName = "transaktioner.xlsx"), included = false, alreadyExists = true) },
            row(
                "Exempelfonden Sverige",
                "SE0000000303",
                TransactionType.KOP,
                5,
                12.5,
                200.0,
                SwitchFieldUi(TransactionType.KOP, persistentListOf(none, standalone), selected = none)
            ).let { it.copy(transaction = it.transaction.copy(sourceFileName = "transaktioner.xlsx", sourceRow = 3)) }
        )
    )

    @Test
    fun `en rad som redan finns ar bortvald och markt och overhoppade rader redovisas per typ (IMP-10, IMP-11)`() {
        composeRule.setContent { FonderTheme { Review(avanzaState) } }

        composeRule.onNodeWithText("Finns redan bland transaktionerna").assertIsDisplayed()
        composeRule.onNode(hasText("Testfond Global Index A") and isToggleable()).assertIsOff()
        composeRule.onNode(hasText("Exempelfonden Sverige") and isToggleable()).assertIsOn()
        composeRule.onNodeWithText(
            "Hoppades över i transaktioner.xlsx: Insättning (2), Utdelning (1), 1 köp eller sälj som inte gick att läsa"
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Importera 1 transaktioner").assertIsEnabled()
    }

    @Config(qualifiers = "w390dp-h2400dp-xxhdpi")
    @Test
    fun `skärmdump dubblettrad och överhoppade rader`() = composeRule.captureLightAndDark("ImportOrders_duplicate") {
        Review(avanzaState)
    }

    @Test
    fun `en fil med bara overhoppade rader sager det och redovisar raderna i stallet for ett lasfel (IMP-7)`() {
        val onlySkipped = ImportOrdersUiState(
            filesSelected = true,
            switchReady = true,
            skippedRows = persistentListOf(
                ImportSkippedRows("transaktioner.xlsx", mapOf("Insättning" to 2), unreadable = 0, otherCurrencyByType = mapOf("Köp" to 1))
            )
        )
        var picks = 0
        composeRule.setContent {
            FonderTheme {
                ImportOrdersContent(
                    state = onlySkipped,
                    onFundOverride = { _, _ -> },
                    onIncludedChange = { _, _ -> },
                    onDateChange = { _, _ -> },
                    onSharesTextChange = { _, _ -> },
                    onPriceTextChange = { _, _ -> },
                    onSwitchSelect = { _, _ -> },
                    onImport = {},
                    onPick = { picks++ }
                )
            }
        }

        composeRule.onNodeWithText("Inga köp eller sälj kunde importeras.").assertIsDisplayed()
        composeRule.onNodeWithText("Hoppades över i transaktioner.xlsx: Insättning (2), Köp i annan valuta (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Försök igen").assertDoesNotExist()
        composeRule.onNodeWithText("Välj andra filer").performClick()
        assertEquals(1, picks)
    }
}
