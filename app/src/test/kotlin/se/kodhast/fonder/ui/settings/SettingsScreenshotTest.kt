package se.kodhast.fonder.ui.settings

import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.testing.captureLightAndDark

/**
 * Skärmdump ljust + mörkt av Inställningar: grupperna överst (konto, utseende, portfölj).
 * Vaktar kortens kontur, rubriker och knappar (UI-13).
 */
@RunWith(RobolectricTestRunner::class)
class SettingsScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** Påhittad data; Avanza vald i raden Handlar hos (SET-13) så att valet syns. */
    private val state = SettingsUiState(
        accountType = AccountType.ISK_KF,
        tradingPlatform = TradingPlatform.AVANZA,
        chosenBenchmarkName = "Global Indexfond A"
    )

    @Test
    fun `skärmdump av korten överst`() = composeRule.captureLightAndDark("SettingsScreen_top", animated = true) {
        SettingsContent(state = state)
    }
}
