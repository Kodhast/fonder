package se.kodhast.fonder.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.kodhast.fonder.data.auth.AuthRepository
import se.kodhast.fonder.data.auth.AuthUser
import se.kodhast.fonder.data.auth.SignInException
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.ui.account.NetworkStatus
import se.kodhast.ui.common.UiError

/**
 * Kontot (TP-6, NAV-7): vem som är inloggad, inloggning med Google – på inloggningsskärmen före flikarna (ADR-002) –
 * och utloggning i avatarmenyn. Användardatan ligger under kontot i Firestore. Ett fel står i [error] tills det visats
 * ([onErrorShown]); ett avbrutet kontoval är inget fel och hamnar aldrig där. [online] är pluppen på avataren:
 * android-ui visar den bara inloggad (grön ansluten, grå ring utan nät).
 */
@HiltViewModel
class AccountViewModel @Inject constructor(private val auth: AuthRepository, network: NetworkStatus) : ViewModel() {

    /** Om appen har internet just nu. */
    val online: StateFlow<Boolean> = network.online

    /** Inloggad Google-användare, null utloggad – läst ur Firebase, aldrig en egen kopia. */
    val user: StateFlow<AuthUser?> = auth.currentUser.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val failure = MutableStateFlow<UiError?>(null)
    val error: StateFlow<UiError?> = failure

    private val signedOutFlag = MutableStateFlow(false)

    /** Sant efter en lyckad utloggning tills skärmen kvitterat med [onSignedOutShown]; aldrig vid start (NAV-7). */
    val signedOut: StateFlow<Boolean> = signedOutFlag

    private var signInJob: Job? = null

    private val signingInFlag = MutableStateFlow(false)

    /** Sant medan Googles kontoväljare är uppe – inloggningsskärmen visar "Loggar in …" och spärrar ett nytt tryck. */
    val signingIn: StateFlow<Boolean> = signingInFlag

    /** Loggar in med Google; [activityContext] måste vara aktivitetens. Ett andra tryck medan rutan är uppe gör inget. */
    fun signIn(activityContext: Context) {
        if (signInJob?.isActive == true) return
        failure.update { null }
        signInJob = viewModelScope.launch {
            signingInFlag.update { true }
            try {
                auth.signInWithGoogle(activityContext).onFailure { error ->
                    val cancelled = (error as? SignInException)?.reason == SignInException.Reason.CANCELLED
                    if (!cancelled) failure.update { AppErrors.map(error as? SignInException ?: DataError.SignInFailed) }
                }
            } finally {
                signingInFlag.update { false }
            }
        }
    }

    fun signOut() {
        failure.update { null }
        viewModelScope.launch {
            auth.signOut()
            signedOutFlag.update { true }
        }
    }

    fun onSignedOutShown() = signedOutFlag.update { false }

    fun onErrorShown() = failure.update { null }
}
