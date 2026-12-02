package se.kodhast.fonder.data.network

import java.time.LocalDate

/**
 * Rå HTTP mot avanza.se:s odokumenterade fond-API. Abstraherat bort från [AvanzaClient] så
 * [AvanzaPriceSource] kan enhetstestas med en fejk, utan riktigt nätverk (samma princip som
 * [FondlistaHtmlSource]).
 */
interface AvanzaSource {
    /** Fritextsök (accepterar både ISIN och fondnamn) — rått JSON-svar. */
    suspend fun search(query: String): String

    /** Fondens detaljvy (bl.a. ISIN, valuta och risknivå) för [orderbookId] — rått JSON-svar, tolkas av [AvanzaJsonParser.parseGuide]. */
    suspend fun fetchGuide(orderbookId: String): String

    /** Daglig kurshistorik för [orderbookId] inom [from]..[to] — rått JSON-svar. */
    suspend fun fetchChart(orderbookId: String, from: LocalDate, to: LocalDate): String

    /**
     * Sökbar fondmetadata (avgift, kategori, fondtyp, risk, se KRAVLISTA TP-21) — [requestBody]
     * är en färdig JSON-payload från [AvanzaFundListRequestBuilder]. Rått JSON-svar, 20 fonder
     * per sida (källans sidstorlek, går inte att ändra).
     */
    suspend fun fetchFundList(requestBody: String): String

    /**
     * Avanzas allmänna sök efter fonder och börshandlade fonder (som fondsöket i [search] inte hittar) på
     * ISIN, namn eller kortkod — rått JSON-svar, tolkas av [AvanzaSearchParser] (issue #304, #327).
     */
    suspend fun searchInstruments(query: String): String

    /** Detaljvyn för en ETF-notering [orderbookId] (bl.a. ISIN, kortkod och valuta) — rått JSON-svar, tolkas av [AvanzaEtfParser.parseDetails]. */
    suspend fun fetchEtf(orderbookId: String): String

    /**
     * Fondfakta för en ETF-notering [orderbookId] (`market-etf/{id}/details`: risknivå, kategori,
     * utgivare, startdatum) — rått JSON-svar, tolkas av [AvanzaEtfParser.parseFundFacts] (issue #304).
     */
    suspend fun fetchEtfDetails(orderbookId: String): String
}
