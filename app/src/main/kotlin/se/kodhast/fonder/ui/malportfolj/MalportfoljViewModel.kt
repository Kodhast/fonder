package se.kodhast.fonder.ui.malportfolj

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.usecase.MoveProgressCalc
import se.kodhast.fonder.domain.usecase.NewMoneyCalc
import se.kodhast.fonder.domain.usecase.RebalanceAdvice
import se.kodhast.fonder.domain.usecase.TargetPortfolioSnapshot
import se.kodhast.fonder.domain.usecase.TargetPortfolioSource
import se.kodhast.fonder.domain.usecase.TargetRiskCalc
import se.kodhast.fonder.domain.usecase.TargetRiskSource
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.common.RetrySignal
import se.kodhast.ui.common.catchAsDetailError
import se.kodhast.ui.common.restartOn

/**
 * Det Målportfölj visar: målet mot portföljen ([snapshot]), mål mot nuläge per fond ([status],
 * HEM-18) och hur långt flytten har kommit ([move], HEM-19) – båda null utan mål.
 */
@Immutable
data class TargetPortfolioView(
    val snapshot: TargetPortfolioSnapshot,
    val status: NewMoneyCalc.StatusResult?,
    val move: MoveProgressCalc.Result? = null,
    /** Målet mot riskprofilen (HEM-20, #352 C) – null utan mål eller utan riskprofil; då uteblir kortet. */
    val targetRisk: TargetRiskReview? = null,
    /**
     * Säljrådet utanför bandet (ANA-17), samma som Beslut – null när inget ges eller rådet är överhoppat;
     * fonderna utanför märks bara när rådet väntar, så att skärmen inte pekar till ett råd Beslut inte visar.
     */
    val rebalance: RebalanceAdvice? = null
) {
    val hasTarget: Boolean get() = snapshot.target != null

    /** Kortet Flytten visas bara när något är kvar att sälja eller på väg (HEM-19). */
    val showMove: Boolean get() = move?.inProgress == true

    /** Fonderna utanför bandet, märkta i raden (ANA-17). */
    fun isOutOfBand(fundId: String): Boolean = rebalance?.outOfBand?.any { it.fundId == fundId } == true
}

/** Granskningen av målet ([TargetRiskCalc]) med riskprofilen den gjordes mot, för kortets text och staplar. */
@Immutable
data class TargetRiskReview(val riskProfile: RiskProfile, val result: TargetRiskCalc.Result)

/** Målportföljens läge på detaljramen – laddning, läsfel eller [TargetPortfolioView] (NFR-6). */
@Immutable
data class MalportfoljUiState(val view: DetailUiState<TargetPortfolioView> = DetailUiState.Loading)

/** Användarens handlingar på Målportfölj, till [MalportfoljViewModel.onEvent]. */
sealed interface MalportfoljEvent {
    /** "Försök igen" efter ett läsfel. */
    data object Retry : MalportfoljEvent

    /** **Behåll** ([kept] = true) eller **Sälj ändå** för ett innehav utanför målet (HEM-19, issue #356). */
    data class KeepOutsideTarget(val fundId: String, val kept: Boolean) : MalportfoljEvent
}

/**
 * **Målportfölj** (SET-12, HEM-18, HEM-19): varje fonds vikt nu mot målet, ur [TargetPortfolioSource] – samma
 * underlag som Nya pengar och Beslut – flytten, med likviden på väg, och säljrådet utanför bandet (ANA-17), alla ur
 * samma [se.kodhast.fonder.domain.usecase.TargetAdviceReading]. Läser bara cachen; skärmen hämtar ingenting.
 */
@HiltViewModel
class MalportfoljViewModel @Inject constructor(
    targetPortfolioSource: TargetPortfolioSource,
    targetRiskSource: TargetRiskSource,
    private val preferencesRepository: PreferencesRepository
) : ViewModel() {

    private val retrySignal = RetrySignal()

    // Likviden räknas på samma läsning av transaktionerna som innehaven, så ett nytt köp aldrig står både som flyttat och på väg.
    val uiState: StateFlow<MalportfoljUiState> = combine(
        targetPortfolioSource.observeAdviceReading(),
        targetRiskSource.observeContext()
    ) { reading, risk ->
        val snapshot = reading.snapshot
        val view = TargetPortfolioView(
            snapshot = snapshot,
            status = snapshot.target?.let { snapshot.status() },
            move = reading.move,
            targetRisk = snapshot.target?.let { target ->
                risk?.let { ctx -> ctx.review(target)?.let { TargetRiskReview(ctx.riskProfile, it) } }
            },
            rebalance = reading.advice?.rebalance?.takeUnless { it.dismissed }
        )
        MalportfoljUiState(DetailUiState.Content(view))
    }
        .catchAsDetailError(AppErrors) { MalportfoljUiState(it) }
        .restartOn(retrySignal)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MalportfoljUiState())

    fun onEvent(event: MalportfoljEvent) {
        when (event) {
            MalportfoljEvent.Retry -> retrySignal.retry()

            // Ett skrivfel får inte fälla appen: valet syns inte ändrat, och användaren kan trycka igen.
            is MalportfoljEvent.KeepOutsideTarget -> viewModelScope.launch {
                suspendRunCatching { preferencesRepository.setKeptOutsideTarget(event.fundId, event.kept) }
            }
        }
    }
}
