package se.kodhast.fonder.ui.malportfolj

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.usecase.NewMoneyAmount
import se.kodhast.fonder.domain.usecase.NewMoneyCalc
import se.kodhast.fonder.domain.usecase.TargetPortfolioSnapshot
import se.kodhast.fonder.domain.usecase.TargetPortfolioSource
import se.kodhast.fonder.domain.usecase.buysLargestFirst
import se.kodhast.fonder.domain.usecase.furthestBelowFundId
import se.kodhast.ui.common.DetailUiState
import se.kodhast.ui.common.RetrySignal
import se.kodhast.ui.common.catchAsDetailError
import se.kodhast.ui.common.restartOn

/**
 * Det Nya pengar visar (ANA-16): beloppet som skrivits, hur det tolkats och – med ett mål och ett
 * giltigt belopp – fördelningen ur [NewMoneyCalc.allocate]. Fonderna i målet ([funds]) ger namnen och
 * ETF-märket.
 *
 * @param noFundsLeft ingen av målets fonder finns kvar i appen – inget räknas, skärmen leder till Ändra andelar.
 * @param missingPrice fonder i målet utan kurs – sägs ut även innan ett belopp skrivits.
 * @param allocation fördelningen, null utan giltigt belopp eller när en kurs saknas.
 * @param buys köpen i visningsordning ([buysLargestFirst]).
 * @param furthestBelowFundId fonden som låg längst under målet före köpen ([furthestBelowFundId]).
 */
@Immutable
data class NewMoneyView(
    val hasTarget: Boolean = false,
    val noFundsLeft: Boolean = false,
    val amountText: String = "",
    val amount: NewMoneyAmount.Parsed = NewMoneyAmount.Parsed.Empty,
    val funds: ImmutableMap<String, Fund> = persistentMapOf(),
    /** Kursen en ETF köps till i hela andelar, per fond. */
    val sharePrices: ImmutableMap<String, Double> = persistentMapOf(),
    val missingPrice: NewMoneyCalc.MissingPrice? = null,
    val allocation: NewMoneyCalc.Allocation? = null,
    val buys: ImmutableList<NewMoneyCalc.Buy> = persistentListOf(),
    val furthestBelowFundId: String? = null
) {
    fun name(fundId: String): String = funds[fundId]?.name.orEmpty()

    companion object {
        /** Vyn ur målet och fältets text – en gång för ViewModel:n och skärmtesterna. */
        fun of(snapshot: TargetPortfolioSnapshot, amountText: String): NewMoneyView {
            val parsed = NewMoneyAmount.parse(amountText)
            val funds = snapshot.members.associate { it.fund.fundId to it.fund }.toImmutableMap()
            if (snapshot.target == null) return NewMoneyView(hasTarget = false, amountText = amountText, amount = parsed)
            if (snapshot.noFundsLeft) return NewMoneyView(hasTarget = true, noFundsLeft = true, amountText = amountText, amount = parsed)
            val result = snapshot.allocate((parsed as? NewMoneyAmount.Parsed.Amount)?.kr ?: 0.0)
            val allocation = (result as? NewMoneyCalc.Allocation)?.takeIf { parsed is NewMoneyAmount.Parsed.Amount }
            return NewMoneyView(
                hasTarget = true,
                amountText = amountText,
                amount = parsed,
                funds = funds,
                sharePrices = snapshot.members.mapNotNull { m -> m.position.wholeSharePrice?.let { m.fund.fundId to it } }.toMap().toImmutableMap(),
                missingPrice = result as? NewMoneyCalc.MissingPrice,
                allocation = allocation,
                buys = allocation?.buysLargestFirst.orEmpty().toImmutableList(),
                furthestBelowFundId = allocation?.furthestBelowFundId
            )
        }
    }
}

/** Nya pengars läge på detaljramen – laddning, läsfel eller [NewMoneyView] (NFR-6). */
@Immutable
data class NyaPengarUiState(val view: DetailUiState<NewMoneyView> = DetailUiState.Loading)

/** Användarens handlingar på Nya pengar, till [NyaPengarViewModel.onEvent]. */
sealed interface NyaPengarEvent {
    /** Beloppsfältets text. */
    data class AmountChanged(val text: String) : NyaPengarEvent

    /** "Försök igen" efter ett läsfel. */
    data object Retry : NyaPengarEvent
}

/**
 * **Nya pengar** (ANA-16): fördelar ett belopp mot målportföljen så att fonden längst under målet fylls
 * först, aldrig med sälj. Räknar bara – ingenting sparas. Underlaget är [TargetPortfolioSource], samma
 * som Målportfölj och Beslut; bara cachen läses.
 */
@HiltViewModel
class NyaPengarViewModel @Inject constructor(
    targetPortfolioSource: TargetPortfolioSource
) : ViewModel() {

    private val retrySignal = RetrySignal()
    private val amountText = MutableStateFlow("")

    val uiState: StateFlow<NyaPengarUiState> = combine(targetPortfolioSource.observe(), amountText) { snapshot, text ->
        NyaPengarUiState(DetailUiState.Content(NewMoneyView.of(snapshot, text)))
    }
        .catchAsDetailError(AppErrors) { NyaPengarUiState(it) }
        .restartOn(retrySignal)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NyaPengarUiState())

    fun onEvent(event: NyaPengarEvent) {
        when (event) {
            is NyaPengarEvent.AmountChanged -> amountText.value = event.text
            NyaPengarEvent.Retry -> retrySignal.retry()
        }
    }
}
