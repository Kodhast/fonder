package se.kodhast.fonder.ui.portfolj

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import java.time.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.LookThroughEntry
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.LookThroughFund
import se.kodhast.fonder.domain.usecase.PortfolioLookThroughCalc.Status
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.ui.theme.FonderTheme

/**
 * Kortet "Vad fonderna äger" på Innehav (POR-13, POR-14, issue #307) i JVM med Robolectric: lägesbytet, raden
 * "Samma bolag i flera fonder", notisen för en fond utan uppgift, den utfällda förklaringen, textlägena och
 * skärmdumpar ljust + mörkt enligt mockupen. Påhittade fonder, vikter och värden; bolagsnamnen är verkliga.
 */
@RunWith(RobolectricTestRunner::class)
class LookThroughCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun e(key: String, name: String, weight: Double) = LookThroughEntry(key, name, weight)

    private val date = LocalDate.of(2026, 10, 31)

    private val global = LookThroughFund(
        fundId = "GLOB",
        name = "Nordisk Global Index",
        valueKr = 120_000.0,
        holdings = listOf(
            e("nvidia", "Nvidia", 0.050), e("apple", "Apple", 0.046), e("microsoft", "Microsoft", 0.041),
            e("amazon", "Amazon", 0.026), e("alphabet a", "Alphabet A", 0.020), e("meta", "Meta Platforms", 0.017),
            e("tsmc", "TSMC", 0.012), e("broadcom", "Broadcom", 0.012), e("tesla", "Tesla", 0.010),
            e("jpmorgan", "JPMorgan Chase", 0.009), e("eli lilly", "Eli Lilly", 0.008), e("visa", "Visa", 0.007),
            e("exxon", "Exxon Mobil", 0.006), e("unitedhealth", "UnitedHealth", 0.005), e("nestle", "Nestlé", 0.005)
        ),
        countries = listOf(
            e("US", "USA", 0.66),
            e("JP", "Japan", 0.055),
            e("GB", "Storbritannien", 0.035),
            e("CN", "Kina", 0.03),
            e("FR", "Frankrike", 0.028),
            e("CA", "Kanada", 0.027),
            e("CH", "Schweiz", 0.024),
            e("DE", "Tyskland", 0.022)
        ),
        sectors = listOf(
            e("TECH", "Teknik", 0.27),
            e("FINANCE", "Finans", 0.16),
            e("CONSUMER_CYCLIC", "Konsument, cyklisk", 0.11),
            e("HEALTH_CARE", "Sjukvård", 0.10),
            e("INDUSTRY", "Industri", 0.10),
            e("COMMUNICATIONS", "Kommunikation", 0.08),
            e("CONSUMER_STABLE", "Konsument, stabil", 0.06),
            e("ENERGY", "Energi", 0.04)
        ),
        portfolioDate = date
    )

    private val tech = LookThroughFund(
        fundId = "TEKN",
        name = "Nordisk Teknik 100 UCITS ETF",
        valueKr = 60_000.0,
        holdings = listOf(
            e("nvidia", "Nvidia", 0.095), e("apple", "Apple", 0.085), e("microsoft", "Microsoft", 0.08),
            e("amazon", "Amazon", 0.055), e("broadcom", "Broadcom", 0.05), e("meta", "Meta Platforms", 0.045),
            e("alphabet a", "Alphabet A", 0.035), e("tesla", "Tesla", 0.03), e("netflix", "Netflix", 0.025),
            e("costco", "Costco", 0.025), e("amd", "AMD", 0.02), e("cisco", "Cisco", 0.015)
        ),
        countries = listOf(e("US", "USA", 0.97), e("NL", "Nederländerna", 0.02), e("CN", "Kina", 0.01)),
        sectors = listOf(e("TECH", "Teknik", 0.62), e("COMMUNICATIONS", "Kommunikation", 0.16), e("CONSUMER_CYCLIC", "Konsument, cyklisk", 0.13), e("HEALTH_CARE", "Sjukvård", 0.05)),
        portfolioDate = date
    )

    private val emerging = LookThroughFund(
        fundId = "TILL",
        name = "Nordisk Tillväxtmarknader",
        valueKr = 30_000.0,
        holdings = listOf(
            e("tsmc", "TSMC", 0.11), e("tencent", "Tencent", 0.05), e("samsung electronics", "Samsung Electronics", 0.035),
            e("alibaba", "Alibaba", 0.03), e("hdfc bank", "HDFC Bank", 0.015), e("reliance", "Reliance Industries", 0.014),
            e("nvidia", "Nvidia", 0.012), e("meituan", "Meituan", 0.012), e("infosys", "Infosys", 0.01)
        ),
        countries = listOf(e("CN", "Kina", 0.27), e("IN", "Indien", 0.19), e("TW", "Taiwan", 0.18), e("KR", "Sydkorea", 0.10), e("BR", "Brasilien", 0.05), e("ZA", "Sydafrika", 0.03)),
        sectors = listOf(e("TECH", "Teknik", 0.24), e("FINANCE", "Finans", 0.23), e("CONSUMER_CYCLIC", "Konsument, cyklisk", 0.13), e("COMMUNICATIONS", "Kommunikation", 0.09), e("INDUSTRY", "Industri", 0.07)),
        portfolioDate = date
    )

    private val shortTerm = LookThroughFund(
        fundId = "KORT",
        name = "Nordisk Korträntefond",
        valueKr = 45_000.0,
        holdings = null,
        countries = null,
        sectors = null,
        portfolioDate = null
    )

    private val available = Status.Available(PortfolioLookThroughCalc.compute(listOf(global, tech, emerging)))
    private val withMissingAndOld = Status.Available(
        PortfolioLookThroughCalc.compute(listOf(global.copy(portfolioDate = LocalDate.of(2026, 6, 30)), tech, shortTerm))
    )

    private fun show(status: Status, stale: Boolean = false) {
        composeRule.setContent { FonderTheme { LookThroughCard(status = status, stale = stale) } }
    }

    @Test
    fun `bolag ar forvalt med raden for samma bolag i flera fonder (POR-13, POR-14)`() {
        show(available)
        composeRule.onNodeWithText("Vad fonderna äger").assertIsDisplayed()
        composeRule.onNodeWithText("Störst i din portfölj, räknat genom fonderna.").assertIsDisplayed()
        composeRule.onNodeWithText("Samma bolag i flera fonder").assertExists()
        composeRule.onNodeWithText("Nordisk Global Index och Nordisk Teknik 100 UCITS ETF", substring = true).assertExists()
        composeRule.onNodeWithText("minst 22 %").assertExists()
        composeRule.onNodeWithText("Uppgifter per 2026-10-31").assertExists()
    }

    @Test
    fun `en bolagsrad lases som namn och andel, stapeln ar dekor`() {
        show(available)
        val node = composeRule.onNodeWithContentDescription("Nvidia, ", substring = true).fetchSemanticsNode()
        val description = node.config[SemanticsProperties.ContentDescription].single()
        assertTrue(description, Regex("""Nvidia, \d+,\d %""").matches(description))
        assertFalse(node.config.contains(SemanticsProperties.ProgressBarRangeInfo))
    }

    @Test
    fun `lander och branscher visar fem storsta och Ovriga i hela procent`() {
        show(available)
        composeRule.onNodeWithText("Länder").performClick()
        composeRule.onNodeWithContentDescription("USA, ", substring = true).assertExists()
        composeRule.onNodeWithContentDescription("Övriga länder, ", substring = true).assertExists()
        composeRule.onNodeWithText("Samma bolag i flera fonder").assertDoesNotExist()
        composeRule.onNodeWithText("Branscher").performClick()
        composeRule.onNodeWithContentDescription("Teknik, ", substring = true).assertExists()
        composeRule.onNodeWithContentDescription("Övriga branscher, ", substring = true).assertExists()
    }

    @Test
    fun `fond utan uppgift star i notisen och gammal uppgift marks (POR-13)`() {
        show(withMissingAndOld, stale = true)
        composeRule.onNodeWithText("Uppgift saknas för Nordisk Korträntefond (20 % av portföljen). Den räknas inte med.").assertExists()
        composeRule.onNodeWithText("Uppgifter per 2026-06-30 · äldre än 100 dagar").assertExists()
    }

    @Test
    fun `en fond som vantar pa forsta hamtningen star pa egen rad, inte i notisen`() {
        val result = PortfolioLookThroughCalc.compute(listOf(global, tech, shortTerm))
        show(Status.Available(result, pending = listOf(PortfolioLookThroughCalc.MissingFund("KORT", "Nordisk Korträntefond", 0.2))))
        composeRule.onNodeWithText("Uppgifter för Nordisk Korträntefond är inte hämtade än.").assertExists()
        composeRule.onNodeWithText("Uppgift saknas", substring = true).assertDoesNotExist()
    }

    @Test
    fun `forklaringen falls ut med tackningen per fond`() {
        show(available)
        composeRule.onNodeWithText("Kända bolag per fond", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Hur räknas det?").performClick()
        composeRule.onNodeWithText("Kända bolag per fond: Nordisk Global Index 27 %, Nordisk Teknik 100 UCITS ETF 56 %, Nordisk Tillväxtmarknader 29 %.", substring = true).assertExists()
        composeRule.onNodeWithText("Bara fondernas 25 största bolag är kända", substring = true).assertExists()
    }

    @Test
    fun `aldrig hamtat och ingen uppgift sags i text, utan innehav visas inget kort`() {
        var status: Status by mutableStateOf(Status.NotFetched)
        composeRule.setContent { FonderTheme { LookThroughCard(status = status, stale = false) } }
        composeRule.onNodeWithText("Uppgifter om fondernas innehav hämtas i bakgrunden, oftast inom ett dygn.").assertExists()
        composeRule.onNodeWithText("Bolag").assertDoesNotExist()
        status = Status.Unavailable
        composeRule.onNodeWithText("Uppgifter om fondernas innehav saknas för dina fonder.").assertExists()
        status = Status.NoHoldings
        composeRule.onNodeWithText("Vad fonderna äger").assertDoesNotExist()
    }

    @Test
    fun `skärmdump av genomlysningen, bolag`() = composeRule.captureLightAndDark("PortfoljLookThrough_bolag") {
        LookThroughCard(status = available, stale = false)
    }

    @Test
    fun `skärmdump av genomlysningen, länder`() = composeRule.captureLightAndDark("PortfoljLookThrough_lander", prepare = { onNodeWithText("Länder").performSemanticsAction(SemanticsActions.OnClick) }) {
        LookThroughCard(status = available, stale = false)
    }

    @Test
    fun `skärmdump av genomlysningen, branscher`() = composeRule.captureLightAndDark("PortfoljLookThrough_branscher", prepare = { onNodeWithText("Branscher").performSemanticsAction(SemanticsActions.OnClick) }) {
        LookThroughCard(status = available, stale = false)
    }

    @Test
    fun `skärmdump av genomlysningen, fond saknas och gammal uppgift`() = composeRule.captureLightAndDark("PortfoljLookThrough_saknas_gammal") {
        LookThroughCard(status = withMissingAndOld, stale = true)
    }
}
