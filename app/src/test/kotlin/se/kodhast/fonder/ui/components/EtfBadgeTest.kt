package se.kodhast.fonder.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.theme.Spacing

/** Märkningen "ETF" (POR-11, issue #304): förkortningen syns, och läses ut som "Börshandlad fond" (UI-3). */
@RunWith(RobolectricTestRunner::class)
class EtfBadgeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `ETF syns och läses som Börshandlad fond`() {
        composeRule.setContent { FonderTheme { EtfBadge() } }

        composeRule.onNodeWithText("ETF", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Börshandlad fond").assertIsDisplayed()
    }

    @Test
    fun `skärmdump bredvid risknivån`() = composeRule.captureLightAndDark("EtfBadge_default") {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            RiskBadge(level = 5)
            EtfBadge()
        }
    }
}
