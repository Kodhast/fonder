package se.kodhast.fonder.domain.usecase

import se.kodhast.fonder.domain.model.Fund

/**
 * Matchar en importerad rad (Excel-innehav eller PDF-avräkningsnota) mot en fond i appen, i
 * prioritetsordning (se KRAVLISTA TP-13/TP-14/TP-18) — delad mellan
 * `ImportHoldingsViewModel` och `ImportOrdersViewModel` (regel 4, ingen dubblerad
 * matchningslogik):
 * 1. Redan bevakad fond med samma ISIN — undviker dubbletter vid upprepad import eller om
 *    fonden redan bekräftats manuellt i Fonddetalj. En bevakad fond **utan** ISIN (tillagd via
 *    Fondsök) vars namn liknar radens prövas också här, verifierad mot ISIN via [lookupIsin] –
 *    så att ett sälj hamnar på fonden som äger andelarna även när katalogen inte gick att hämta.
 * 2. Namnträff i fondlista-katalogen, **verifierad mot ISIN** via [lookupIsin]: stämmer en
 *    kandidats ISIN med radens är träffen exakt, och fonden får ett riktigt `FundId` i
 *    stället för att identifieras med sitt ISIN (som steg 3 ger). Katalogen täcker sedan
 *    issue #37 hela plattformen, inte bara Handelsbankens egna fonder, så steget träffar
 *    numera även andra fondbolags fonder. Flera rankade kandidater prövas i turordning (se
 *    [FundNameMatcher.rankedMatches]) — en andelsklassfamilj kan göra att fel syskonfond
 *    rankas högst trots att en suffixlös basfond är den rätta träffen — men bara upp till
 *    [MAX_ISIN_VERIFICATIONS], eftersom varje verifiering är en sidhämtning per importrad.
 *    Verifieras ingen tar steg 3/4 vid.
 * 3. Exakt ISIN-träff via [findFundByIsin] – men har en bevakad fond utan ISIN exakt samma
 *    namn ([FundNameKey]) som Avanzas fond eller radens blir det den bevakade, inte en ny fond
 *    med ISIN:et som `FundId` vid sidan av den. Ett sälj på en sådan dubblett lämnade det
 *    riktiga innehavet kvar. Ett bara likt namn räcker inte: det kan vara en syskonandelsklass. (Avanza m.fl.) — täcker fonder som saknas i
 *    fondlista-katalogen och undviker fel andelsklass som ren namnmatchning kan råka ut för.
 * 4. [FundNameMatcher]s namnträff som sista utväg — en bevakad fond utan ISIN före
 *    katalogens kandidat, overifierad och därför med sin ursprungliga (osäkra) konfidens.
 */
object ImportFundMatcher {

    /** Tak på antal ISIN-verifierade namnkandidater i steg 2 — se KDoc:en ovan. */
    private const val MAX_ISIN_VERIFICATIONS = 5

    suspend fun match(
        isin: String,
        fundName: String,
        fundCompanyName: String?,
        catalogFunds: List<Fund>,
        trackedFunds: List<Fund>,
        findFundByIsin: suspend (String) -> Fund?,
        lookupIsin: suspend (String) -> String? = { null }
    ): FundNameMatcher.Match? {
        trackedFunds.firstOrNull { it.isin == isin }?.let { return FundNameMatcher.Match(it, 1.0) }

        // Varje fondsida slås upp högst en gång; svaret avgör också om en overifierad träff duger.
        val looked = mutableMapOf<String, String?>()
        val lookup: suspend (String) -> String? = { fundId -> looked.getOrPut(fundId) { lookupIsin(fundId) } }

        val trackedMatches = FundNameMatcher.rankedMatches(fundName, trackedFunds.filter { it.isin == null }, fundCompanyName)
        verifiedMatch(trackedMatches, isin, lookup)?.let { return it }

        val rankedMatches = FundNameMatcher.rankedMatches(fundName, catalogFunds, fundCompanyName)
        verifiedMatch(rankedMatches, isin, lookup)?.let { return it }

        // En bevakad fond vars sida visade ett annat ISIN är en annan andelsklass, aldrig en träff.
        val unverifiedTracked = trackedFunds.filter { it.isin == null && looked[it.fundId] == null }

        findFundByIsin(isin)?.let { found ->
            // Avanzas namn för just det här ISIN:et, exakt lika en bevakad fonds: samma fond, ingen dubblett.
            val keys = setOf(FundNameKey.of(found.name), FundNameKey.of(fundName))
            unverifiedTracked.firstOrNull { FundNameKey.of(it.name) in keys }?.let { return FundNameMatcher.Match(it.copy(isin = isin), 1.0) }
            return FundNameMatcher.Match(found, 1.0)
        }
        return trackedMatches.firstOrNull { it.fund in unverifiedTracked } ?: rankedMatches.firstOrNull()
    }

    /** Första av högst [MAX_ISIN_VERIFICATIONS] rankade kandidater vars fondsida bär [isin]. */
    private suspend fun verifiedMatch(
        rankedMatches: List<FundNameMatcher.Match>,
        isin: String,
        lookupIsin: suspend (String) -> String?
    ): FundNameMatcher.Match? = rankedMatches
        .take(MAX_ISIN_VERIFICATIONS)
        .firstOrNull { lookupIsin(it.fund.fundId) == isin }
        ?.let { FundNameMatcher.Match(it.fund.copy(isin = isin), 1.0) }
}
