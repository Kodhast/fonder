package se.kodhast.fonder.testing

/**
 * Trimmat svar från Avanzas `search/filtered-search` för XNAS (`IE00BMFKG444`, verifierat live 2026-12-02):
 * noteringen på Xetra i EUR före den på Stockholmsbörsen i SEK. Delas av testerna av ETF-sökningen och
 * ETF-metadatan (issue #304), så fixturen finns på ett ställe.
 */
const val XNAS_SEARCH_HITS = """
{"hits":[
    {"type":"EXCHANGE_TRADED_FUND","title":"Xtrackers NASDAQ 100 UCITS ETF 1C (XNAS)","orderBookId":"1233192","price":{"currency":"EUR"},"marketPlaceName":"Xetra"},
    {"type":"EXCHANGE_TRADED_FUND","title":"Xtrackers NASDAQ 100 UCITS ETF 1C (XNAS)","orderBookId":"2143396","price":{"currency":"SEK"},"marketPlaceName":"Stockholmsbörsen"}
]}
"""

/** Samma ETF bara noterad i euro (Xetra) – ingen notering i kronor. */
const val XNAS_SEARCH_HITS_EUR_ONLY = """
{"hits":[
    {"type":"EXCHANGE_TRADED_FUND","title":"Xtrackers NASDAQ 100 UCITS ETF 1C (XNAS)","orderBookId":"1233192","price":{"currency":"EUR"},"marketPlaceName":"Xetra"}
]}
"""
