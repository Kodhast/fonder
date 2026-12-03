package se.kodhast.fonder.testing

/**
 * Svar från Avanzas `fund-guide/guide/{id}` i samma form som det live-verifierade 2026-12-02 (issue #307),
 * trimmat och med påhittad fond: vikterna `y` i **procent**, bolagen med `orderbookId` och ISIN, länderna
 * med landskod, branscherna med svenska namn. En post utan `orderbookId` (onoterat innehav) har bara ISIN.
 */
const val FUND_GUIDE_WITH_EXPOSURES = """
{"name":"Testfond Global Index","isin":"SE0000000001","currency":"SEK","risk":4,"portfolioDate":"2026-11-30",
 "holdingChartData":[
    {"name":"Apple","y":6.52,"type":"HOLDING_TYPE_EQUITY","currency":"USD","countryCode":"US","isin":"US0378331005","orderbookId":"3323"},
    {"name":"Microsoft","y":4.65,"type":"HOLDING_TYPE_EQUITY","currency":"USD","countryCode":"US","isin":"US5949181045","orderbookId":"3873"},
    {"name":"Walmart","y":0.84,"type":"HOLDING_TYPE_EQUITY","currency":"USD","countryCode":"US","isin":"US9311421039","orderbookId":"4008"},
    {"name":"Onoterat Bolag","y":0.5,"type":"HOLDING_TYPE_EQUITY","currency":"SEK","countryCode":"SE","isin":"SE0000000099","orderbookId":null}
 ],
 "countryChartData":[
    {"name":"USA","y":72.38,"type":"","currency":"","countryCode":"US","isin":null,"orderbookId":null},
    {"name":"Japan","y":5.92,"type":"","currency":"","countryCode":"JP","isin":null,"orderbookId":null}
 ],
 "sectorChartData":[
    {"name":"Teknik","y":30.16,"type":"","currency":"","countryCode":null,"isin":null,"orderbookId":null},
    {"name":"Konsument, cyklisk","y":10.42,"type":"","currency":"","countryCode":null,"isin":null,"orderbookId":null}
 ]}
"""

/**
 * Svar från Avanzas `market-etf/{id}/details` i samma form som det live-verifierade 2026-12-02 (issue
 * #307), trimmat: bolagen i `fundExposures` med `exposure` som **andel**, men länder och branscher som
 * objekt med `updated` och `exposures`, där `weight` är **procent**. Bolagen saknar ISIN. Apple har samma
 * `orderbookId` som i [FUND_GUIDE_WITH_EXPOSURES], Walmart ett annat (Xetra-noteringen, som live).
 */
const val ETF_DETAILS_WITH_EXPOSURES = """
{"category":"Aktieindex","subCategory":"Nasdaq-100","issuer":"Testutgivaren","riskScore":"FOUR","portfolioDate":"2026-10-31",
 "fundExposures":[
    {"orderbookId":"3323","name":"Apple","exposure":0.0817884,"instrumentType":"STOCK","countryCode":"US","hasPosition":false},
    {"orderbookId":"4478","name":"NVIDIA","exposure":0.0801965,"instrumentType":"STOCK","countryCode":"US","hasPosition":false},
    {"orderbookId":"1706902","name":"Walmart","exposure":0.0269678,"instrumentType":"STOCK","countryCode":"DE","hasPosition":false}
 ],
 "countryExposures":{"updated":"2026-10-15","exposures":[
    {"countryCode":"US","countryName":"USA","weight":97.279828},
    {"countryCode":"CA","countryName":"Kanada","weight":1.054644}
 ]},
 "sectorExposures":{"updated":"2026-10-15","exposures":[
    {"sector":"TECH","weight":57.90305},
    {"sector":"CONSUMER_CYCLIC","weight":11.028306}
 ]}}
"""

/** Fondens guide för en räntefond: svaret finns, men utan innehav, länder och branscher. */
const val FUND_GUIDE_WITHOUT_EXPOSURES = """{"name":"Testfond Ränta","isin":"SE0000000002","currency":"SEK","risk":2,"holdingChartData":[],"countryChartData":[],"sectorChartData":[]}"""
