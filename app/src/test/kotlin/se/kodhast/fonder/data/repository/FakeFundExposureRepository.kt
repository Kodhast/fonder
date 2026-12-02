package se.kodhast.fonder.data.repository

import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundExposure

/**
 * In-memory-fake av [FundExposureRepository] (issue #307) – den delade fake:n för läsare av
 * innehavsdatan (genomlysningen) och för workern. [exposures] är cachen: ISIN saknas = aldrig hämtad,
 * tom lista = hämtad utan uppgift. [refreshIfStale] hämtar ingenting, den antecknar anropet.
 */
open class FakeFundExposureRepository(
    val exposures: MutableStateFlow<Map<String, List<FundExposure>>> = MutableStateFlow(emptyMap())
) : FundExposureRepository {

    /** Ett [refreshIfStale]-anrop: fonderna i den ordning de kom, och budgeten. */
    data class RefreshCall(val funds: List<Fund>, val limit: Int, val today: LocalDate)

    val refreshCalls = mutableListOf<RefreshCall>()

    override fun observeExposures(): Flow<Map<String, List<FundExposure>>> = exposures

    override suspend fun exposuresFor(isins: Collection<String>): Map<String, List<FundExposure>> = exposures.value.filterKeys { it in isins }

    /** Antecknar anropet och svarar med hur många fonder med ISIN som hade prövats inom [limit]. */
    override suspend fun refreshIfStale(funds: List<Fund>, limit: Int, today: LocalDate): Int {
        refreshCalls += RefreshCall(funds, limit, today)
        return minOf(funds.mapNotNull { it.isin }.distinct().size, limit)
    }
}
