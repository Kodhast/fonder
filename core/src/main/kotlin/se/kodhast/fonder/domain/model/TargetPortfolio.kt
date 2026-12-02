package se.kodhast.fonder.domain.model

import kotlin.math.abs
import kotlin.math.floor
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

    /**
     * Vikterna i **hela procent** som tillsammans blir exakt 100 – formuläret i Ändra andelar (SET-12) visar
     * ett sparat mål så. Största-rest-metoden: varje vikt avrundas nedåt och de procentenheter som fattas
     * går till raderna med störst rest (vid lika rest den största vikten, sedan den första), så att t.ex.
     * tre fonder med en tredjedel var blir 34 + 33 + 33 och inte 33 + 33 + 33 = 99. Bara meningsfull för
     * ett giltigt mål ([isValid]).
     *
     * Varje positiv vikt får **minst 1 %**, taget från den största raden (den första vid lika): en liten
     * giltig vikt (0,4 % ur en säkerhetskopia) hade annars blivit 0, och Spara tar bort rader med 0 – fonden
     * hade försvunnit ur målet utan att användaren rört den. Summan är fortfarande 100.
     */
    fun wholePercents(): List<Int> {
        val exact = weights.map { it.weight * 100.0 }
        val floors = exact.map { floor(it).toInt() }.toMutableList()
        val missing = 100 - floors.sum()
        exact.indices
            .sortedWith(compareByDescending<Int> { exact[it] - floors[it] }.thenByDescending { exact[it] }.thenBy { it })
            .take(missing.coerceIn(0, floors.size))
            .forEach { floors[it] += 1 }
        for (index in floors.indices) {
            if (floors[index] > 0 || weights[index].weight <= 0.0) continue
            val largest = floors.indices.maxByOrNull { floors[it] } ?: break
            if (floors[largest] <= 1) break
            floors[largest] -= 1
            floors[index] = 1
        }
        return floors
    }

    companion object {
        /**
         * Hur långt från 1 summan får ligga. Täcker flyttalsfelet i t.ex. 0.7 + 0.15 + 0.15, men
         * inte en procentenhet som fattas (0.99) — en sådan målportfölj sparas inte.
         */
        const val SUM_TOLERANCE = 1e-6
    }
}
