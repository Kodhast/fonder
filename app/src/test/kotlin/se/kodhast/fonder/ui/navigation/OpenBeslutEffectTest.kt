package se.kodhast.fonder.ui.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Ett tryck på notisen om väntande beslut (issue #311) väljer fliken Beslut och kvitteras — en gång,
 * så att begäran inte spelas upp igen.
 */
@RunWith(RobolectricTestRunner::class)
class OpenBeslutEffectTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `begaran valjer Beslut och kvitteras en gang`() {
        val backStack = appBackStack()
        var openBeslut by mutableStateOf(false)
        var handled = 0
        composeRule.setContent {
            OpenBeslutEffect(openBeslut, backStack) {
                handled++
                openBeslut = false
            }
        }
        composeRule.waitForIdle()
        assertEquals(OversiktKey, backStack.currentTab)
        assertEquals(0, handled)

        openBeslut = true
        composeRule.waitForIdle()

        assertEquals(BeslutKey, backStack.currentTab)
        assertEquals(1, handled)
    }
}
