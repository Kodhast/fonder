package se.kodhast.fonder.ui.malportfolj

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.domain.usecase.NewMoneyCalc
import se.kodhast.fonder.domain.usecase.TargetPortfolioSnapshot
import se.kodhast.fonder.domain.usecase.TargetPortfolioSource
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.common.RetrySignal
import se.kodhast.ui.common.catchAsDetailError
import se.kodhast.ui.common.restartOn

/**
 * Det Målportfölj visar: målet mot portföljen ([snapshot]) och mål mot nuläge per fond ([status],
 * HEM-18) – null utan mål.
 */
@Immutable
data class TargetPortfolioView(
    val snapshot: TargetPortfolioSnapshot,
    val status: NewMoneyCalc.StatusResult?
) {
    val hasTarget: Boolean get() = snapshot.target != null
}

/** Målportföljens läge på detaljramen – laddning, läsfel eller [TargetPortfolioView] (NFR-6). */
@Immutable
data class MalportfoljUiState(val view: DetailUiState<TargetPortfolioView> = DetailUiState.Loading)

/** Användarens handlingar på Målportfölj, till [MalportfoljViewModel.onEvent]. */
sealed interface MalportfoljEvent {
    /** "Försök igen" efter ett läsfel. */
    data object Retry : MalportfoljEvent
}

/**
 * **Målportfölj** (SET-12, HEM-18): varje fonds vikt nu mot målet, ur [TargetPortfolioSource] – samma
 * underlag som Nya pengar och Beslut. Läser bara cachen; skärmen hämtar ingenting.
 */
@HiltViewModel
class MalportfoljViewModel @Inject constructor(
    targetPortfolioSource: TargetPortfolioSource
) : ViewModel() {

    private val retrySignal = RetrySignal()

    val uiState: StateFlow<MalportfoljUiState> = targetPortfolioSource.observe()
        .map { snapshot ->
            MalportfoljUiState(DetailUiState.Content(TargetPortfolioView(snapshot, snapshot.target?.let { snapshot.status() })))
        }
        .catchAsDetailError(AppErrors) { MalportfoljUiState(it) }
        .restartOn(retrySignal)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MalportfoljUiState())

    fun onEvent(event: MalportfoljEvent) {
        when (event) {
            MalportfoljEvent.Retry -> retrySignal.retry()
        }
    }
}
