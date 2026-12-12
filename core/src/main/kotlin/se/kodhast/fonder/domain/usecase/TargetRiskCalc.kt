package se.kodhast.fonder.domain.usecase

/**
 * Målportföljen mot riskprofilen (HEM-20, issue #352 C): målets vikter summerade per fondens risknivå
 * ([se.kodhast.fonder.domain.model.FundMetadata.risk]) mot riskprofilens målfördelning, med riskkortets
 * jämförelse ([SwitchEffectCalc]: samma nivåer, samma 5 pp-gräns och samma läge i en mening). Riskprofilen
 * **granskar** målet – ingen fond föreslås.
 *
 * En fond utan känd risknivå (ingen metadata, en ETF utan nivå, en fond som inte finns i appen) räknas inte
 * in på någon nivå: andelarna räknas på målets kända del, och den okända delen redovisas för sig ([Result.unknownWeight]),
 * aldrig som en gissad nivå (ANA-4). Samma nämnare som [PortfolioRiskCalc.valueByLevel].
 */
object TargetRiskCalc {

    data class Result(
        /** Nivåerna och läget; [SwitchEffectCalc.Result.direction] är null när ingen fond i målet har känd nivå. */
        val effect: SwitchEffectCalc.Result,
        /** Målets andel (0–1) på fonder utan känd risknivå. */
        val unknownWeight: Double
    ) {
        /** Någon nivå avviker minst [SwitchPlanCalc.MIN_GAP_PP] från riskprofilen – då säger kortet det i en mening. */
        val deviates: Boolean get() = effect.direction != null && effect.direction != SwitchEffectCalc.Direction.IN_LINE
    }

    /**
     * @param weights målets vikt per fond (fond-id → andel 0–1); vikter på noll eller under räknas inte.
     * @param riskByFundId fondens risknivå, null eller saknad = okänd.
     * @param profileAllocation riskprofilens målfördelning ([se.kodhast.fonder.domain.model.RiskProfile.effectiveAllocation]).
     * @return null utan målfördelning eller utan vikter – då finns inget att granska.
     */
    fun compute(weights: Map<String, Double>, riskByFundId: Map<String, Int?>, profileAllocation: Map<Int, Double>): Result? {
        val positive = weights.filterValues { it > 0.0 }
        val total = positive.values.sum()
        if (total <= 0.0) return null
        val byLevel = mutableMapOf<Int, Double>()
        var unknown = 0.0
        positive.forEach { (fundId, weight) ->
            val level = riskByFundId[fundId]
            if (level == null) unknown += weight else byLevel[level] = (byLevel[level] ?: 0.0) + weight
        }
        val effect = SwitchEffectCalc.compute(byLevel, emptyMap(), profileAllocation, emptyList()) ?: return null
        return Result(effect, unknownWeight = unknown / total)
    }
}
