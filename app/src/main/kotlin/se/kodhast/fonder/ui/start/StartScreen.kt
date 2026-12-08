package se.kodhast.fonder.ui.start

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import se.kodhast.fonder.R
import se.kodhast.fonder.data.migration.MigrationState
import se.kodhast.fonder.ui.settings.AccountViewModel
import se.kodhast.ui.components.AuthGateHost
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.SignInScreen
import se.kodhast.ui.components.UpdateRequiredScreen

/** Releasesidan som "Hämta senaste versionen" öppnar när kontots data är nyare än appen. */
private const val RELEASES_URL = "https://github.com/Kodhast/fonder/releases/latest"

/**
 * Allt som står före flikarna (TP-6, ADR-002 beslut 6–7): inloggningen (android-ui:s [SignInScreen], mockupens läge 1),
 * "Uppdatera appen" och flytten från Room ([MigrationContent]). [content] – flikarna – visas först när användaren är
 * inloggad och inget återstår att flytta. ViewModels från aktiviteten, så att inloggningen och flytten överlever en
 * rotation.
 */
@Composable
fun StartGate(
    modifier: Modifier = Modifier,
    viewModel: StartViewModel = hiltViewModel(),
    accountViewModel: AccountViewModel = hiltViewModel(),
    content: @Composable () -> Unit
) {
    val gate by viewModel.gate.collectAsStateWithLifecycle()
    val migration by viewModel.migration.collectAsStateWithLifecycle()
    val email by viewModel.email.collectAsStateWithLifecycle()
    val signingIn by accountViewModel.signingIn.collectAsStateWithLifecycle()
    val signInError by accountViewModel.error.collectAsStateWithLifecycle()
    val context = LocalContext.current

    AuthGateHost(
        gate = gate,
        modifier = modifier,
        signIn = {
            SignInScreen(
                appIcon = UiR.drawable.ic_trend,
                appName = stringResource(R.string.app_name),
                welcome = stringResource(R.string.sign_in_welcome),
                note = stringResource(R.string.sign_in_note),
                busy = signingIn,
                error = signInError,
                onErrorShown = accountViewModel::onErrorShown,
                onSignIn = { accountViewModel.signIn(context) }
            )
        },
        updateRequired = {
            UpdateRequiredScreen(
                message = stringResource(R.string.update_required_message),
                note = stringResource(R.string.update_required_note),
                releasesUrl = RELEASES_URL
            )
        }
    ) {
        if (migration == MigrationState.NotNeeded) {
            content()
        } else {
            MigrationContent(
                state = migration,
                email = email,
                onStart = { viewModel.onEvent(StartEvent.StartMigration) },
                onSwitchAccount = { viewModel.onEvent(StartEvent.SwitchAccount) },
                onRetry = { viewModel.onEvent(StartEvent.RetryMigration) },
                onFinish = { viewModel.onEvent(StartEvent.FinishMigration) }
            )
        }
    }
}
