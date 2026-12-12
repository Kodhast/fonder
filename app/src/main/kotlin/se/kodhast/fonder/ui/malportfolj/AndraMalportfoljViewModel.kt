package se.kodhast.fonder.ui.malportfolj

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import se.kodhast.fonder.R
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.usecase.SwitchEffectCalc
import se.kodhast.fonder.domain.usecase.TargetPortfolioSnapshot
import se.kodhast.fonder.domain.usecase.TargetPortfolioSource
import se.kodhast.fonder.domain.usecase.TargetRiskCalc
import se.kodhast.fonder.domain.usecase.TargetRiskSource
import se.kodhast.fonder.worker.FundPriceRefreshScheduler
import se.kodhast.ui.common.EditorEvents
import se.kodhast.ui.common.EditorLoader
import se.kodhast.ui.common.EditorState
import se.kodhast.ui.common.EditorUiState
import se.kodhast.ui.common.Validator

/** En fonds rad i Ändra andelar: fonden och andelen i hela procent som text (tomt = 0). */
@Immutable
data class TargetWeightRow(val fundId: String, val percentText: String = "")

/** Formulärvärdet i Ändra andelar – det [EditorState] håller. */
@Immutable
data class TargetPortfolioForm(val rows: ImmutableList<TargetWeightRow> = persistentListOf()) {
    /** Summan av andelarna i hela procent; ett tomt fält räknas som 0. */
    val sumPercent: Int get() = rows.sumOf { it.percentText.toIntOrNull() ?: 0 }

    /** Målportföljen som sparas: raderna med en andel över 0, i formulärets ordning. */
    fun toTargetPortfolio(): TargetPortfolio = TargetPortfolio(
        rows.mapNotNull { row -> row.percentText.toIntOrNull()?.takeIf { it > 0 }?.let { TargetWeight(row.fundId, it / 100.0) } }
    )
}

/** Fältnamnet i [EditorState] – andelarna är ett fält. */
internal const val TARGET_WEIGHTS = "weights"

/** Hur många siffror ett procentfält tar (100 är störst). */
private const val PERCENT_MAX_DIGITS = 3

/** Valideringen: andelarna ska bli exakt 100 % tillsammans, med minst en fond (SET-12). En gång för ViewModel:n och testerna. */
internal val targetPortfolioValidator = Validator<TargetPortfolioForm> { form ->
    if (form.toTargetPortfolio().isValid) emptyMap() else mapOf(TARGET_WEIGHTS to R.string.malportfolj_sum_error)
}

/**
 * Det Ändra andelar visar: formuläret ([editor], det `EntityEditScreen` läser – laddning, läsfel,
 * sparning, sparfel, ändrat och giltigt), fonderna i appen ([funds], för namnen och fondväljaren) och om
 * ett mål redan är sparat ([hasSavedTarget] – då kan det tas bort).
 */
@Immutable
data class AndraMalportfoljUiState(
    val editor: EditorUiState<TargetPortfolioForm> = EditorUiState(TargetPortfolioForm(), loading = true),
    val funds: ImmutableList<Fund> = persistentListOf(),
    val hasSavedTarget: Boolean = false,
    /** Andelarna mot riskprofilen (HEM-20, #352 C) – null utan riskprofil eller utan andelar. */
    val targetRisk: TargetRiskCalc.Result? = null
) {
    val rows: ImmutableList<TargetWeightRow> get() = editor.value.rows
    val sumPercent: Int get() = editor.value.sumPercent

    /** Andelarna går ihop till 100 % – summaraden och dess förklaring följer den, inte sparningens läge. */
    val valid: Boolean get() = editor.value.toTargetPortfolio().isValid

    /** Målet avviker från riskprofilen och summan går ihop – då står meningen under summan, där man väljer. */
    val riskDeviation: SwitchEffectCalc.Direction? get() = targetRisk?.takeIf { valid && it.deviates }?.effect?.direction

    /** Fonder i appen som inte redan finns i målet – fondväljarens val. */
    val addableFunds: ImmutableList<Fund> get() = funds.filter { fund -> rows.none { it.fundId == fund.fundId } }.toImmutableList()

    fun fund(fundId: String): Fund? = funds.firstOrNull { it.fundId == fundId }
}

/** Användarens handlingar i Ändra andelar, till [AndraMalportfoljViewModel.onEvent]. */
sealed interface AndraMalportfoljEvent {
    /** Andelen i procent för en fond. */
    data class PercentChanged(val fundId: String, val percentText: String) : AndraMalportfoljEvent

    /** Lägger till en fond i målet, utan andel. */
    data class AddFund(val fundId: String) : AndraMalportfoljEvent

    /** Sparar målet; rader med 0 tas bort. */
    data object Save : AndraMalportfoljEvent

    /** Tar bort hela målportföljen. */
    data object Delete : AndraMalportfoljEvent

    /** "Försök igen" efter ett läsfel. */
    data object Retry : AndraMalportfoljEvent
}

/**
 * **Ändra andelar** (SET-12): en rad per fond med andelen i hela procent, Spara bara när summan är
 * exakt 100 %, och "Ta bort" för hela målet. Första gången förifylls raderna med innehaven, utan andelar.
 * Bara fonder som finns i appen kan läggas till. Formuläret är android-ui:s [EditorState] med
 * [EditorLoader], som Riskprofilen.
 */
@HiltViewModel
class AndraMalportfoljViewModel @Inject constructor(
    private val preferences: PreferencesRepository,
    targetPortfolioSource: TargetPortfolioSource,
    private val scheduler: FundPriceRefreshScheduler,
    targetRiskSource: TargetRiskSource
) : ViewModel() {

    private val editor = EditorState(
        initial = TargetPortfolioForm(),
        validator = targetPortfolioValidator,
        errors = AppErrors,
        loading = true
    )

    /** Ramens kvittering av sparat och sparfel. */
    val events: EditorEvents get() = editor

    private val loader = EditorLoader(editor, viewModelScope, read = { suspendRunCatching { targetPortfolioSource.observe().first().toForm() } })

    val uiState: StateFlow<AndraMalportfoljUiState> = combine(
        editor.state,
        targetPortfolioSource.observe().onStart { emit(TargetPortfolioSnapshot()) }.catch { emit(TargetPortfolioSnapshot()) },
        preferences.targetPortfolio.catch { emit(null) },
        targetRiskSource.observeContext()
    ) { form, snapshot, saved, risk ->
        AndraMalportfoljUiState(
            editor = form,
            funds = snapshot.funds.toImmutableList(),
            hasSavedTarget = saved != null,
            targetRisk = risk?.review(form.value.toTargetPortfolio())
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AndraMalportfoljUiState())

    fun onEvent(event: AndraMalportfoljEvent) {
        when (event) {
            is AndraMalportfoljEvent.PercentChanged -> onPercentChanged(event.fundId, event.percentText)
            is AndraMalportfoljEvent.AddFund -> addFund(event.fundId)
            AndraMalportfoljEvent.Save -> save()
            AndraMalportfoljEvent.Delete -> delete()
            AndraMalportfoljEvent.Retry -> loader.retry()
        }
    }

    private fun onPercentChanged(fundId: String, percentText: String) {
        val digits = percentText.filter(Char::isDigit).take(PERCENT_MAX_DIGITS)
        editor.update(TARGET_WEIGHTS) { form ->
            form.copy(rows = form.rows.map { if (it.fundId == fundId) it.copy(percentText = digits) else it }.toImmutableList())
        }
    }

    private fun addFund(fundId: String) = editor.update(TARGET_WEIGHTS) { form ->
        if (form.rows.any { it.fundId == fundId }) form else form.copy(rows = (form.rows + TargetWeightRow(fundId)).toImmutableList())
    }

    private fun save() {
        viewModelScope.launch {
            // Inställningarna är lokala: ett skrivfel är aldrig "kunde inte nå källan".
            editor.save { form -> suspendRunCatching({ DataError.Unknown }) { preferences.setTargetPortfolio(form.toTargetPortfolio()) } }
        }
    }

    /**
     * Tar bort målet och begär en ny bytesplan: planen som spelades in före målet är inaktuell
     * ([PreferencesRepository.clearTargetPortfolio]), så förslagen kommer tillbaka med omräkningen.
     */
    private fun delete() {
        viewModelScope.launch {
            editor.run {
                suspendRunCatching({ DataError.Unknown }) {
                    preferences.clearTargetPortfolio()
                    scheduler.triggerSwitchPlanScan(force = false)
                }
            }
        }
    }
}

/**
 * Formuläret ur det sparade målet (andelarna i hela procent, [TargetPortfolio.wholePercents]), eller första gången innehaven utan andelar
 * – så att man bara behöver fylla i procenten.
 */
private fun TargetPortfolioSnapshot.toForm(): TargetPortfolioForm {
    val saved = target
    val rows = if (saved != null) {
        // Hela procent som blir exakt 100 även när vikterna inte är det (1/3 var ur en säkerhetskopia) –
        // annars spärrades Spara utan att användaren ändrat något.
        saved.weights.zip(saved.wholePercents()) { weight, percent -> TargetWeightRow(weight.fundId, percent.toString()) }
    } else {
        holdings.map { TargetWeightRow(it.fund.fundId) }
    }
    return TargetPortfolioForm(rows.toImmutableList())
}
