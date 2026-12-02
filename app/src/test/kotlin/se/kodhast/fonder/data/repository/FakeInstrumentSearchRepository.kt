package se.kodhast.fonder.data.repository

import kotlinx.coroutines.CompletableDeferred
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.domain.model.AvanzaSearchHit

/**
 * Delad fake av [InstrumentSearchRepository] (issue #304, #327): träffar per sökord och uppslagna uppgifter
 * per träff. [searches] bokför varje sökord, så ett test kan visa att en sökning inte gjordes (eller gjordes
 * en gång); [detailCalls] varje uppslag. En spärr i [gates] håller sökningen för sitt sökord tills testet
 * släpper den, och ett sökord i [failing] ger ett nätverksfel.
 */
class FakeInstrumentSearchRepository(
    var hitsByQuery: Map<String, List<AvanzaSearchHit>> = emptyMap(),
    var riskByOrderbookId: Map<String, Int> = emptyMap(),
    var isinByOrderbookId: Map<String, String> = emptyMap()
) : InstrumentSearchRepository {

    val searches = mutableListOf<String>()

    val detailCalls = mutableListOf<String>()

    var gates: Map<String, CompletableDeferred<Unit>> = emptyMap()

    var failing: Set<String> = emptySet()

    override suspend fun search(query: String): Result<List<AvanzaSearchHit>> {
        searches += query
        gates[query]?.await()
        if (query in failing) return Result.failure(DataError.Network)
        return Result.success(hitsByQuery[query].orEmpty())
    }

    override suspend fun details(hit: AvanzaSearchHit): AvanzaSearchHit {
        detailCalls += hit.orderbookId
        return hit.copy(
            isin = hit.isin ?: isinByOrderbookId[hit.orderbookId],
            riskLevel = hit.riskLevel ?: riskByOrderbookId[hit.orderbookId],
            detailsLoaded = true
        )
    }
}
