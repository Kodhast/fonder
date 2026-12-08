package se.kodhast.fonder.ui.start

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.R
import se.kodhast.fonder.data.migration.MigrationCounts
import se.kodhast.fonder.data.migration.MigrationState
import se.kodhast.fonder.testing.captureLightAndDark
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.SignInScreen

/**
 * Skärmdumpar ljust + mörkt av det som står före flikarna (#341 steg D, mockupen
 * https://claude.ai/artifact/3sLpfJaoVgUvrhSWMQDyMj): inloggningen och flyttens lägen. Påhittad data.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val counts = MigrationCounts(funds = 7, transactions = 128, switchWatches = 3, suggestionRecords = 24, suggestionDismissals = 2, settings = 1)

    private fun content(state: MigrationState, name: String = state::class.simpleName.orEmpty()) = composeRule.captureLightAndDark("Migration_$name") {
        MigrationContent(state = state, email = "fondsparare@example.com", onStart = {}, onSwitchAccount = {}, onRetry = {}, onFinish = {})
    }

    @Test
    fun `inloggningen`() = composeRule.captureLightAndDark("SignIn") {
        SignInScreen(
            appIcon = UiR.drawable.ic_trend,
            appName = stringResource(R.string.app_name),
            welcome = stringResource(R.string.sign_in_welcome),
            note = stringResource(R.string.sign_in_note),
            busy = false,
            error = null,
            onErrorShown = {},
            onSignIn = {}
        )
    }

    @Test
    fun `före flytten`() = content(MigrationState.Needed(counts))

    @Test
    fun `under flytten`() = content(MigrationState.Running(counts, written = 112))

    @Test
    fun `klart`() = content(MigrationState.Done(counts, verified = counts, fileName = "Fonder-kopia-2026-12-08.json"))

    @Test
    fun `ingen anslutning mitt i`() = content(MigrationState.Failed(MigrationState.Reason.OFFLINE, counts, written = 112, copySaved = true))

    @Test
    fun `kontot har redan data`() = content(MigrationState.Failed(MigrationState.Reason.ACCOUNT_HAS_DATA, counts, written = 0, copySaved = true), "AccountHasData")
}
