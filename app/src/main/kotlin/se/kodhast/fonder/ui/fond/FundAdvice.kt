package se.kodhast.fonder.ui.fond

import se.kodhast.fonder.domain.usecase.FeeComparisonCalc
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc
import se.kodhast.fonder.domain.usecase.SwitchPlanResolver

/**
 * Rådet överst i Fonddetalj (ANA-10, mockup steg 4): **ett** förslag för fonden, eller varför det inte finns
 * något. Härlett ur [FondDetaljUiState] med [fundAdvice] – samma källor som bytesavsnittet, bara urvalet är nytt.
 */
sealed interface FundAdvice {

    /**
     * Bytesplanens rad (HEM-8) – "Byt till X" när fonden säljs, "Byt hit från Y" när den köps.
     * [step] och [steps] är planens numrering ("steg 1 av 2"), inte radens plats bland fondens rader.
     */
    data class Plan(val suggestion: SwitchPlanResolver.Suggestion, val sellingThisFund: Boolean, val step: Int, val steps: Int) : FundAdvice

    /** Ett billigare, likvärdigt alternativ (ANA-9); [recorded] är den inspelade raden Följ registrerar säljet för, om någon. */
    data class Fee(val alternative: FeeComparisonCalc.Alternative, val recorded: RecordedFeeSwitch?) : FundAdvice

    /** "Behåll fonden": jämförelsen hittade inget billigare och planen nämner inte fonden. */
    data object Keep : FundAdvice

    /** Inget förslag just nu, och [reason] säger varför. */
    data class None(val reason: NoAdviceReason) : FundAdvice

    /** Inget kort alls: en börshandlad fond utan plan (POR-11) eller ett innehav vars jämförelse inte startat – frågan är obesvarad. */
    data object Hidden : FundAdvice
}

/** Varför Fonddetalj inte har något råd – texterna är bytesavsnittets egna (ANA-10, ANA-15). */
enum class NoAdviceReason {
    /** Depå/AF: planen ges bara i ISK/KF, och ett byte kostar skatt (ANA-15). */
    DEPA,

    /** Fonden ägs inte. */
    NOT_A_HOLDING,

    /** Fondens förslag är redan följda – sålda och väntar på köp (BYT-1) eller kvitterade i Facit (SET-5). */
    FOLLOWED,

    /** Avgiftsjämförelsen pågår. */
    FEE_LOADING,

    /** Avgiftsjämförelsen gick inte att göra (ANA-4-principen). */
    FEE_UNAVAILABLE,

    /** Fondens förslag är överhoppade (HEM-14). */
    DISMISSED,

    /** En målportfölj finns (SET-12): planens förslag och billigare alternativ visas inte, som på Beslut (NAV-9). */
    TARGET,

    /** Ingen målportfölj och bytesförslagen mot riskprofilen avslagna (SET-14, #352): planen räknas inte. */
    PLAN_OFF,

    /** Planen föreslår inget för fonden och jämförelsen har inget att säga. */
    PLAN_NONE
}

/**
 * Rådet för fonden. Ordningen följer Beslut (BYT-4, Översiktens råd HEM-13): planens förslag i planens ordning
 * före ett billigare alternativ, och bara förslag som väntar – ett sålt (BYT-1) eller kvitterat (SET-5) har
 * användaren redan följt. "Behåll" bara när jämförelsen gett [FeeComparisonUiState.NoCheaperAlternative] och
 * planen inte nämner fonden, inte ens med ett överhoppat byte – aldrig i depå/AF, där planen inte ges, och bara för
 * en fond man äger och aldrig när fondens status är en säljsignal (ANA-3). Med en målportfölj (SET-12) finns bara
 * pågående byten i [FondDetaljUiState.switchPlan] och ingen jämförelse – utan ett sådant byte säger rådet att
 * förslagen inte visas, aldrig "Behåll" eller en tom yta (ANA-4).
 */
fun FondDetaljUiState.fundAdvice(): FundAdvice {
    val etfWithoutPlan = content.etf && switchPlan.isEmpty()
    val planRow = switchPlan.filter { !it.followed && !it.inProgress }.minByOrNull { it.planIndex }
    val feeComparison = feeComparison
    val alternatives = (feeComparison as? FeeComparisonUiState.Found)?.alternatives.orEmpty()
    val feeRow = alternatives.firstOrNull { recordedFeeSwitches[it.candidate.isin]?.followed != true }
    return when {
        etfWithoutPlan -> FundAdvice.Hidden

        planRow != null -> FundAdvice.Plan(
            suggestion = planRow,
            sellingThisFund = planRow.sellIsin == content.isin,
            step = planRow.planIndex + 1,
            // Planen kan inte vara kortare än raden som står i den; max skyddar mot en plan som hunnit ändras.
            steps = maxOf(planSize, planRow.planIndex + 1)
        )

        feeRow != null -> FundAdvice.Fee(feeRow, recordedFeeSwitches[feeRow.candidate.isin])

        // Aldrig "Behåll" ovanför en säljsignal (ANA-3): då säger kortet bara att planen inte föreslår något.
        feeComparison == FeeComparisonUiState.NoCheaperAlternative && switchPlan.isEmpty() && dismissedCount == 0 && !depa &&
            content.analysis.let { it != null && it.status != FundAnalysisCalc.SignalLevel.ROD } ->
            FundAdvice.Keep

        depa -> FundAdvice.None(NoAdviceReason.DEPA)

        // Ett pågående byte (BYT-1) visas som utan mål ("redan följt"); annars beskedet om målportföljen.
        hasTarget && switchPlan.isEmpty() -> FundAdvice.None(NoAdviceReason.TARGET)

        !ownsFund -> FundAdvice.None(NoAdviceReason.NOT_A_HOLDING)

        switchPlan.isNotEmpty() || alternatives.isNotEmpty() -> FundAdvice.None(NoAdviceReason.FOLLOWED)

        feeComparison == FeeComparisonUiState.Loading -> FundAdvice.None(NoAdviceReason.FEE_LOADING)

        feeComparison == FeeComparisonUiState.Unavailable -> FundAdvice.None(NoAdviceReason.FEE_UNAVAILABLE)

        dismissedCount > 0 -> FundAdvice.None(NoAdviceReason.DISMISSED)

        // Innan jämförelsen ens startat är frågan obesvarad, inte besvarad med "nej".
        feeComparison == null -> FundAdvice.Hidden

        planOff -> FundAdvice.None(NoAdviceReason.PLAN_OFF)

        else -> FundAdvice.None(NoAdviceReason.PLAN_NONE)
    }
}

/**
 * Äger användaren fonden? Analysen saknas också för ett innehav vars historik är för kort eller som saknar kurs,
 * så ägandet avgörs av det kvarvarande nettoinvesterade beloppet – annars hade "Bytesförslag ges bara för fonder du
 * äger." stått direkt under "Ditt innehav".
 */
internal val FondDetaljUiState.ownsFund: Boolean get() = content.analysis != null || content.netInvested != null
