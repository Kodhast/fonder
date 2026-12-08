package se.kodhast.fonder.ui.start

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import se.kodhast.db.data.CallBrake
import se.kodhast.db.data.UserScope
import se.kodhast.db.data.UserVersion
import se.kodhast.fonder.data.auth.AuthRepository
import se.kodhast.fonder.data.firestore.FonderDb
import se.kodhast.fonder.data.migration.MigrationState
import se.kodhast.fonder.data.migration.RoomMigration
import se.kodhast.ui.common.AuthGate

/**
 * Det som står före flikarna (ADR-002 beslut 6–7, #341 steg D): inloggningen, "Uppdatera appen" när kontots data är
 * nyare än appen, och flytten från Room. [gate] följer inloggningen direkt – den inloggade användaren är känd vid start
 * ([UserScope.uid]), så ingen laddning visas för den; versionen väntas inte in (offline först), utan bara en känd nyare
 * version stoppar appen. [migration] visas när [gate] är [AuthGate.Ready]; flikarna först vid [MigrationState.NotNeeded].
 */
@HiltViewModel
class StartViewModel @Inject constructor(
    private val auth: AuthRepository,
    userScope: UserScope,
    private val roomMigration: RoomMigration,
    private val brake: CallBrake
) : ViewModel() {

    val gate: StateFlow<AuthGate> = combine(userScope.uid, userScope.schemaVersion, ::gateOf)
        .stateIn(viewModelScope, SharingStarted.Eagerly, gateOf(userScope.uid.value, userScope.schemaVersion.value))

    val migration: StateFlow<MigrationState> = roomMigration.state

    /** Kontot som flytten skriver till, så att den som har flera Google-konton ser vilket (kan gå sönder #2). */
    val email: StateFlow<String?> = auth.currentUser.map { it?.email }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Spärren mot för många anrop har löst ut (#341 punkt 9a): banderollen visas tills den öppnas igen. */
    val brakeTripped: StateFlow<Boolean> = brake.tripped.map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), brake.tripped.value != null)

    fun onEvent(event: StartEvent) {
        when (event) {
            StartEvent.StartMigration -> roomMigration.start()
            StartEvent.RetryMigration -> roomMigration.retry()
            StartEvent.FinishMigration -> roomMigration.finish()
            StartEvent.SwitchAccount -> viewModelScope.launch { auth.signOut() }
            StartEvent.ResetBrake -> brake.reset()
        }
    }

    private companion object {
        fun gateOf(uid: String?, version: UserVersion?): AuthGate = when {
            uid == null -> AuthGate.SignedOut
            version != null && version.uid == uid && FonderDb.SCHEMA.isNewerThanApp(version.version) -> AuthGate.UpdateRequired
            else -> AuthGate.Ready
        }
    }
}

/** Händelserna före flikarna (StartViewModel). */
sealed interface StartEvent {
    /** "Spara kopia och flytta". */
    data object StartMigration : StartEvent

    /** "Försök igen" efter ett fel i flytten. */
    data object RetryMigration : StartEvent

    /** "Öppna Fonder" när flytten är klar. */
    data object FinishMigration : StartEvent

    /** "Byt konto" på flyttens första sida: loggar ut, så att inloggningen visas igen. */
    data object SwitchAccount : StartEvent

    /** "Försök igen" i spärrens banderoll. */
    data object ResetBrake : StartEvent
}
