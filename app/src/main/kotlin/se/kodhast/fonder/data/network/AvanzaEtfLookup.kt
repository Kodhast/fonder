package se.kodhast.fonder.data.network

import se.kodhast.fonder.data.common.suspendRunCatching

/**
 * ETF-noteringen i kronor för [isin] ur Avanzas allmänna sök (issue #304) – det enda uppslaget av en ETF
 * på ISIN, delat av kurserna ([AvanzaPriceSource]) och fondfakta (`FundMetadataRepository`). En sökning på
 * ISIN ger bara träffar med exakt det ISIN:et ([AvanzaEtfParser]), så `market-etf` behöver inte anropas för
 * att bekräfta det.
 *
 * Null när ETF:en saknas, bara är noterad i annan valuta eller när uppslaget felar – det är en reserv för
 * fonder som fondsöket inte känner, och ett fel där ska inte se ut som ett fel för en vanlig fond. Avbrott
 * släpps igenom ([suspendRunCatching]).
 */
suspend fun AvanzaSource.findSekEtfListing(isin: String): AvanzaEtfParser.EtfListing? = suspendRunCatching {
    AvanzaEtfParser.selectSekListing(searchInstruments(isin))
}.getOrNull()
    .let { it as? AvanzaEtfParser.EtfLookup.Found }
    ?.listing
