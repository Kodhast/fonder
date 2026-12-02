package se.kodhast.fonder.data.repository

import se.kodhast.fonder.domain.model.EtfSearchHit

/**
 * Delad fake av [EtfSearchRepository] (issue #304): träffar per sökord och risknivå per notering.
 * [searches] bokför varje sökord, så ett test kan visa att en sökning inte gjordes (eller gjordes en gång).
 */
class FakeEtfSearchRepository(
    var hitsByQuery: Map<String, List<EtfSearchHit>> = emptyMap(),
    var riskByOrderbookId: Map<String, Int> = emptyMap()
) : EtfSearchRepository {

    val searches = mutableListOf<String>()

    override suspend fun search(query: String): List<EtfSearchHit> {
        searches += query
        return hitsByQuery[query].orEmpty()
    }

    override suspend fun riskLevel(hit: EtfSearchHit): Int? = riskByOrderbookId[hit.orderbookId]
}
