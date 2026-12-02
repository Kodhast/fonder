package se.kodhast.fonder.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.ui.theme.Spacing

/**
 * Andel mot mål (HEM-7, HEM-18): stapeln med målstreck läses som en enhet med etikett, andel och mål
 * (UI-3) – riskkortets nivåer och Målportföljens fonder ritar samma rad.
 */
@RunWith(RobolectricTestRunner::class)
class TargetShareBarTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `stapeln lases som etikett andel och mal`() {
        composeRule.setContent { FonderTheme { TargetShareBar(label = "Nu", fraction = 0.752, target = 0.70) } }

        composeRule.onNode(hasContentDescription("Nu: 75,2 %, mål 70,0 %")).assertExists()
    }

    @Test
    fun `skärmdump vanlig och framhävd`() = composeRule.captureLightAndDark("TargetShareBar_default") {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
            TargetShareBar(label = "Nu", fraction = 0.108, target = 0.15)
            TargetShareBar(label = "Nivå 4", fraction = 0.52, target = 0.45, emphasized = true)
        }
    }
}
