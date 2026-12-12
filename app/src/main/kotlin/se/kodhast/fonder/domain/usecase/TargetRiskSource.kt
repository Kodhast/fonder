package se.kodhast.fonder.domain.usecase

import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.TargetPortfolio

/**
 * Underlaget för att granska målportföljen mot riskprofilen (HEM-20, issue #352 C): riskprofilen och varje fonds
 * risknivå i appen. Metadatan slås upp med [FundMetadataRepository.cachedMetadataFor] och aldrig mot nätet –
 * Målportfölj och Ändra andelar hämtar ingenting (samma princip som [CachedRiskBaseSource]). En fond vars nivå
 * inte är cachad räknas som okänd ([TargetRiskCalc]).
 */
data class TargetRiskContext(val riskProfile: RiskProfile, val riskByFundId: Map<String, Int?>) {

    /**
     * Granskningen av [target] – null när det inte finns något att granska. En fond som inte längre finns i appen
     * räknas inte alls (Mål mot nuläge säger redan att den är borttagen, HEM-18), bara en med okänd nivå sägs ut.
     */
    fun review(target: TargetPortfolio): TargetRiskCalc.Result? = TargetRiskCalc.compute(
        target.weights.filter { it.fundId in riskByFundId }.associate { it.fundId to it.weight },
        riskByFundId,
        riskProfile.effectiveAllocation
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
class TargetRiskSource @Inject constructor(
    private val preferencesRepository: PreferencesRepository,
    private val transactionRepository: TransactionRepository,
    private val fundMetadataRepository: FundMetadataRepository
) {

    /**
     * Null utan riskprofil – då finns inget att granska mot och kortet uteblir. Granskningen är en upplysning: null
     * medan den läses och när cachen inte går att läsa, aldrig ett läsfel för skärmen – nästa ändring av profilen
     * eller fonderna läser om den.
     */
    fun observeContext(): Flow<TargetRiskContext?> = combine(preferencesRepository.riskProfile, transactionRepository.observeFunds()) { profile, funds ->
        profile to funds
    }.mapLatest { (profile, funds) ->
        if (profile == null || profile.effectiveAllocation.isEmpty()) return@mapLatest null
        suspendRunCatching { fundMetadataRepository.cachedMetadataFor(funds.mapNotNull { it.isin }) }.getOrNull()?.let { metadata ->
            TargetRiskContext(profile, funds.associate { fund -> fund.fundId to fund.isin?.let { metadata[it]?.risk } })
        }
    }.onStart { emit(null) }.catch { emit(null) }.distinctUntilChanged()
}
