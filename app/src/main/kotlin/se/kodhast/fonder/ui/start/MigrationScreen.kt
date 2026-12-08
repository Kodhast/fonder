package se.kodhast.fonder.ui.start

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import se.kodhast.fonder.R
import se.kodhast.fonder.data.migration.MigrationCounts
import se.kodhast.fonder.data.migration.MigrationState
import se.kodhast.fonder.ui.theme.Gain
import se.kodhast.ui.components.AccountRow
import se.kodhast.ui.components.AppButton
import se.kodhast.ui.components.AppLoading
import se.kodhast.ui.components.AppProgress
import se.kodhast.ui.components.ButtonVariant
import se.kodhast.ui.components.EmptyAction
import se.kodhast.ui.components.EmptyState
import se.kodhast.ui.components.R as UiR
import se.kodhast.ui.components.SectionCard
import se.kodhast.ui.components.ValueRow
import se.kodhast.ui.theme.AppTheme
import se.kodhast.ui.theme.Spacing
import se.kodhast.ui.theme.Tone

/**
 * Flytten från Room i hela skärmen (#341 steg D, mockupen https://claude.ai/artifact/3sLpfJaoVgUvrhSWMQDyMj, lägena
 * 2–5): vad som flyttas och till vilket konto, förloppet, kontrollen efteråt och felen. Ingen "Inte nu": appen visar
 * inte Room-datan som om den vore aktuell (kan gå sönder #4), så flikarna kommer först efter flytten. Tillståndslös;
 * [MigrationState.NotNeeded] ritar inget (anroparen visar flikarna).
 */
@Composable
fun MigrationContent(
    state: MigrationState,
    email: String?,
    onStart: () -> Unit,
    onSwitchAccount: () -> Unit,
    onRetry: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (state) {
        MigrationState.Checking, MigrationState.NotNeeded -> AppLoading(modifier.fillMaxSize())

        is MigrationState.Needed -> MigrationStart(state.counts, email, onStart, onSwitchAccount, modifier)

        is MigrationState.Running -> {
            val progress = stringResource(R.string.format_migration_progress, state.written, state.counts.total)
            val doneProgress = stringResource(R.string.format_migration_progress, state.counts.total, state.counts.total)
            EmptyState(
                icon = UiR.drawable.ic_cloud_upload,
                title = stringResource(R.string.migration_running_title),
                message = stringResource(R.string.migration_running_body),
                modifier = modifier,
                fullScreen = true,
                action = {
                    AppProgress(
                        done = state.written,
                        total = state.counts.total,
                        label = { _, _ -> progress },
                        doneLabel = { _ -> doneProgress },
                        celebrate = false
                    )
                }
            )
        }

        is MigrationState.Done -> MigrationDone(state, onFinish, modifier)

        is MigrationState.Failed -> MigrationFailed(state, onRetry, onFinish, modifier)
    }
}

/** Läge 2: vad som flyttas, till vilket konto, och knappen som sparar kopian och flyttar. */
@Composable
private fun MigrationStart(counts: MigrationCounts, email: String?, onStart: () -> Unit, onSwitchAccount: () -> Unit, modifier: Modifier = Modifier) {
    MigrationPage(modifier) {
        Text(stringResource(R.string.migration_title), style = AppTheme.typography.screenTitle)
        Text(stringResource(R.string.migration_body), style = AppTheme.typography.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionCard(title = stringResource(R.string.migration_account_title), modifier = Modifier.fillMaxWidth()) {
            AccountRow(name = null, email = email, photoUrl = null)
            AppButton(text = stringResource(R.string.migration_switch_account), onClick = onSwitchAccount, variant = ButtonVariant.Text)
        }
        SectionCard(title = stringResource(R.string.migration_moved_title), modifier = Modifier.fillMaxWidth()) {
            countRows(counts).forEach { (label, count) -> ValueRow(label = stringResource(label), value = count.toString()) }
        }
        Spacer(Modifier.weight(1f))
        Text(stringResource(R.string.migration_not_moved_note), style = AppTheme.typography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AppButton(text = stringResource(R.string.migration_start), onClick = onStart, modifier = Modifier.fillMaxWidth(), variant = ButtonVariant.Primary)
    }
}

/** Läge 4: allt läst tillbaka och räknat, och var kopian ligger. */
@Composable
private fun MigrationDone(state: MigrationState.Done, onFinish: () -> Unit, modifier: Modifier = Modifier) {
    MigrationPage(modifier) {
        Text(stringResource(R.string.migration_done_title), style = AppTheme.typography.screenTitle)
        Text(stringResource(R.string.migration_done_body), style = AppTheme.typography.body, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionCard(title = stringResource(R.string.migration_verified_title), modifier = Modifier.fillMaxWidth()) {
            countRows(state.counts).zip(countRows(state.verified)).forEach { (row, checked) ->
                val (label, expected) = row
                val verified = checked.second
                ValueRow(
                    label = stringResource(label),
                    value = stringResource(R.string.format_migration_done_count, verified, expected),
                    valueTone = Tone.Gain.takeIf { verified == expected }
                )
            }
        }
        Text(stringResource(R.string.format_migration_copy_file, state.fileName), style = AppTheme.typography.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        AppButton(text = stringResource(R.string.migration_open_app), onClick = onFinish, modifier = Modifier.fillMaxWidth(), variant = ButtonVariant.Primary)
    }
}

/** Läge 5: felet, vad som redan är gjort och "Försök igen". */
@Composable
private fun MigrationFailed(state: MigrationState.Failed, onRetry: () -> Unit, onFinish: () -> Unit, modifier: Modifier = Modifier) {
    val (title, message) = when (state.reason) {
        MigrationState.Reason.OFFLINE -> R.string.migration_offline_title to offlineMessage(state)
        MigrationState.Reason.COPY_FAILED -> R.string.migration_copy_failed_title to stringResource(R.string.migration_copy_failed_body)
        MigrationState.Reason.VERIFY_FAILED -> R.string.migration_verify_failed_title to stringResource(R.string.migration_verify_failed_body)
        MigrationState.Reason.FAILED -> R.string.migration_failed_title to stringResource(R.string.migration_failed_body)
        MigrationState.Reason.ACCOUNT_HAS_DATA -> R.string.migration_account_has_data_title to stringResource(R.string.migration_account_has_data_body)
    }
    // Kontot har redan data: att försöka igen ger samma svar, så vägen vidare är att öppna appen utan att flytta.
    val action = if (state.reason == MigrationState.Reason.ACCOUNT_HAS_DATA) {
        EmptyAction(stringResource(R.string.migration_open_without_moving), onFinish)
    } else {
        EmptyAction(stringResource(R.string.migration_retry), onRetry)
    }
    EmptyState(
        icon = if (state.reason == MigrationState.Reason.OFFLINE) UiR.drawable.ic_wifi_off else UiR.drawable.ic_warning,
        title = stringResource(title),
        message = message,
        modifier = modifier,
        fullScreen = true,
        isError = true,
        actions = listOf(action)
    )
}

@Composable
private fun offlineMessage(state: MigrationState.Failed): String {
    val total = state.counts?.total ?: 0
    return when {
        !state.copySaved -> stringResource(R.string.migration_offline_check)
        state.written in 1..<total -> stringResource(R.string.format_migration_offline_partly, state.written, total)
        else -> stringResource(R.string.migration_offline_copy_saved)
    }
}

/** En skrollbar sida i hela skärmen med luft mellan delarna och huvudknappen längst ned. */
@Composable
private fun MigrationPage(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.xl, vertical = Spacing.l),
        verticalArrangement = Arrangement.spacedBy(Spacing.l),
        content = content
    )
}

/** Raderna i samma ordning som i mockupen och markörens `counts`. */
private fun countRows(counts: MigrationCounts): List<Pair<Int, Int>> = listOf(
    R.string.migration_row_funds to counts.funds,
    R.string.migration_row_transactions to counts.transactions,
    R.string.migration_row_switch_watches to counts.switchWatches,
    R.string.migration_row_suggestion_records to counts.suggestionRecords,
    R.string.migration_row_suggestion_dismissals to counts.suggestionDismissals,
    R.string.migration_row_settings to counts.settings
)
