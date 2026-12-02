package se.kodhast.fonder.data.network

import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.IsinFundInfo
import se.kodhast.fonder.domain.model.IsinPricePoint

/**
 * ISIN-baserad kurskälla mot avanza.se (se KRAVLISTA TP-14). Slår upp fondens `orderbookId`
 * (+ valuta) via sök/guide-anropen, hämtar sedan daglig kurshistorik för det ID:t eller
 * exponerar namn/valuta direkt ([findFund], för fonder utanför Handelsbankens katalog, se
 * TP-13). Ett fel i något steg ger tomt resultat (aldrig en krasch) — anroparen
 * (`FundPriceRepository`) provar nästa källa i fallback-kedjan eller behåller cachen.
 *
 * **Börshandlade fonder (ETF:er, issue #304):** fondsöket ger inga träffar för en ETF. Då — och
 * bara då — slås ISIN:et upp i Avanzas allmänna sök ([AvanzaEtfParser]), och noteringen i kronor
 * används; kursanropet är detsamma som för fonder och ger noteringens dagliga slutkurser. En ETF
 * utan notering i kronor ger ingen träff. Ett fel i ETF-steget ger tomt/null i stället för att
 * kastas vidare: det är en reserv för fonder som fondsöket inte känner, och ett avbrott där ska
 * inte se ut som ett fel för en vanlig fond som helt enkelt inte finns hos källan.
 */
@Singleton
class AvanzaPriceSource @Inject constructor(
    private val source: AvanzaSource
) : IsinPriceHistorySource {

    /**
     * Chart-svaret är **alltid i kronor** — värdet för en svensk sparare — oavsett fondens
     * egen valuta. Verifierat 2026-07-28: CPR Invest Global Gold Mines (USD-fond) hade NAV
     * 193,48 USD hos fondlista samma dag som Avanza gav 1878,75; kvoten är växelkursen. För
     * rena SEK-fonder är talen identiska hos båda källorna.
     *
     * Punkterna märks därför [FundPrice.VALUE_CURRENCY], inte valutan ur `guide` (som är
     * fondens egen och tidigare sattes här — en felmärkning som inte märktes så länge allt
     * ändå var kronor, men som gör det omöjligt att sålla bort kurser i fel valuta, issue #41).
     *
     * Av samma skäl hämtas `guide` **inte** här: valutan används inte, men anropet kunde fälla
     * hela kurshämtningen. Svarade källan 500/404 på `/guide` medan `/chart` var friskt kastade
     * `fetchHistory` i stället för att lämna kursdatan, och fonden slutade uppdateras på grund
     * av en endpoint vars svar ändå kastades bort. Bara [findFund] behöver valutan.
     */
    override suspend fun fetchHistory(isin: String, from: LocalDate, to: LocalDate): List<IsinPricePoint> {
        val orderbookId = AvanzaJsonParser.findByIsin(source.search(isin), isin)?.orderbookId
            ?: sekEtfListing(isin)?.orderbookId
            ?: return emptyList()
        return AvanzaJsonParser.parseChart(
            source.fetchChart(orderbookId, from, to),
            FundPrice.VALUE_CURRENCY
        )
    }

    override suspend fun suggestIsin(fundName: String): String? = AvanzaJsonParser.bestMatch(source.search(fundName))?.isin

    /** För en ETF är valutan noteringens (alltid kronor, se [sekEtfListing]) och typen [InstrumentType.ETF]. */
    override suspend fun findFund(isin: String): IsinFundInfo? {
        val match = AvanzaJsonParser.findByIsin(source.search(isin), isin)
        if (match != null) {
            val currency = AvanzaJsonParser.parseCurrency(source.fetchGuide(match.orderbookId)) ?: "SEK"
            return IsinFundInfo(name = match.name, currency = currency)
        }
        val etf = sekEtfListing(isin) ?: return null
        return IsinFundInfo(name = etf.name, currency = etf.currency, instrumentType = InstrumentType.ETF)
    }

    /**
     * ETF-noteringen i kronor för [isin], eller null om ETF:en saknas, bara är noterad i annan
     * valuta eller om uppslaget felar. En sökning på ISIN ger bara träffar med exakt det ISIN:et
     * (se [AvanzaEtfParser]), så `market-etf` behöver inte anropas för att bekräfta det — ett
     * extra anrop som annars kunde fälla kurshämtningen.
     */
    private suspend fun sekEtfListing(isin: String): AvanzaEtfParser.EtfListing? = suspendRunCatching {
        AvanzaEtfParser.selectSekListing(source.searchInstruments(isin))
    }.getOrNull()
        .let { it as? AvanzaEtfParser.EtfLookup.Found }
        ?.listing
}
