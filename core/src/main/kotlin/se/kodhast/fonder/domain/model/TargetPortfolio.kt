package se.kodhast.fonder.domain.model

import kotlin.math.abs
import kotlinx.serialization.Serializable

/**
 * En fonds andel i [TargetPortfolio] (issue #306). [fundId] är samma nyckel som [Fund.fundId];
 * [weight] är en andel 0..1 (70 % = 0.7).
 */
@Serializable
data class TargetWeight(
    val fundId: String,
    val weight: Double
)

/**
 * Användarens **målportfölj per fond** (issue #306): vilken andel av portföljen varje fond ska ha.
 * Till skillnad från riskprofilens målfördelning ([RiskProfile.targetAllocation], per risknivå) kan
 * den skilja två fonder på samma nivå åt.
 *
 * Ingen målportfölj alls är `null` i lagringen, aldrig en tom lista. En vikt kan peka på en fond som
 * tagits bort ur appen — målet behålls som användaren sparade det, och läsaren avgör hur en saknad
 * fond visas och räknas.
 *
 * Genuin användardata (ett val, inte härlett) — ingår därför i backup-kontraktet (NFR-1), se
 * `se.kodhast.fonder.data.repository.BackupPayload.targetPortfolio`.
 */
@Serializable
data class TargetPortfolio(
    val weights: List<TargetWeight>
) {
    /** Summan av vikterna, 1.0 för en giltig målportfölj — visas när den inte är 100 %. */
    val weightSum: Double
        get() = weights.sumOf { it.weight }

    /**
     * Sant när målportföljen går att spara och räkna på: minst en fond, ingen fond två gånger,
     * inget tomt fond-id, varje vikt större än noll (NaN och oändligt underkänns) och summan 1
     * inom [SUM_TOLERANCE].
     */
    val isValid: Boolean
        get() = weights.isNotEmpty() &&
            weights.none { it.fundId.isBlank() } &&
            weights.map { it.fundId }.toSet().size == weights.size &&
            weights.all { it.weight > 0.0 && it.weight.isFinite() } &&
            abs(weightSum - 1.0) <= SUM_TOLERANCE

    companion object {
        /**
         * Hur långt från 1 summan får ligga. Täcker flyttalsfelet i t.ex. 0.7 + 0.15 + 0.15, men
         * inte en procentenhet som fattas (0.99) — en sådan målportfölj sparas inte.
         */
        const val SUM_TOLERANCE = 1e-6
    }
}
