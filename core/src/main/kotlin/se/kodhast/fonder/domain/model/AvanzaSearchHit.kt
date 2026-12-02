package se.kodhast.fonder.domain.model

/**
 * En fond eller börshandlad fond (ETF) ur Avanzas allmänna sök, som Fondsök visar i kortet "Fonder hos
 * Avanza" (issue #304, #327; NAV-3, POR-11, TP-22).
 *
 * - **Vanlig fond** ([InstrumentType.FUND]): en träff per fond. ISIN och risknivå finns inte i söksvaret;
 *   de läses ur fondlistan eller fondens guide ([detailsLoaded] säger att uppslaget är gjort). En fond i
 *   annan valuta än kronor går att följa – Avanzas kurser är alltid i kronor (TP-14).
 * - **ETF** ([InstrumentType.ETF]): en ETF har en notering per marknadsplats; träffen är den notering appen
 *   kan följa – den i kronor – eller, när ETF:en bara handlas i andra valutor, den första av dem.
 *
 * @property orderbookId träffens id hos källan – nyckeln för uppslaget av ISIN och risknivå.
 * @property isin fondens ISIN (fonden sparas med `fundId = isin`). Null tills det slagits upp, eller när
 *   källan inte har något – då kan träffen inte läggas till.
 * @property currency för en ETF noteringens valuta ("SEK", "EUR" …); för en fond den valuta källan visar.
 * @property shortName ETF:ens kortkod ("XNAS"), null för en fond och när källan inte har någon.
 * @property marketPlace ETF:ens marknadsplats ("Stockholmsbörsen", "Xetra"), null för en fond och om okänd.
 * @property riskLevel risknivå 1–7, null = okänd (UI-10).
 * @property fundType fondtypen ur källans taggar ("Aktiefond"), null om okänd.
 * @property indexFund källan märker fonden som indexfond.
 * @property region fondens region ur källans taggar ("Global"), null om okänd.
 * @property detailsLoaded uppslaget av ISIN och risknivå är gjort (lyckat eller inte) – en fond utan ISIN
 *   efter uppslaget går inte att lägga till.
 */
data class AvanzaSearchHit(
    val orderbookId: String,
    val name: String,
    val instrumentType: InstrumentType,
    val isin: String?,
    val currency: String,
    val shortName: String? = null,
    val marketPlace: String? = null,
    val riskLevel: Int? = null,
    val fundType: String? = null,
    val indexFund: Boolean = false,
    val region: String? = null,
    val detailsLoaded: Boolean = false
) {
    /**
     * Träffen kan läggas till och följas: den har ett ISIN, och en ETF är dessutom noterad i kronor
     * (börskursen i annan valuta räknas inte om).
     */
    val tradable: Boolean
        get() = isin != null && (instrumentType == InstrumentType.FUND || currency.equals(SEK, ignoreCase = true))

    /** ISIN eller risknivå återstår att slå upp: en fond före uppslaget, en ETF i kronor utan känd risknivå. */
    val needsDetails: Boolean
        get() = !detailsLoaded &&
            when (instrumentType) {
                InstrumentType.FUND -> isin == null || riskLevel == null
                InstrumentType.ETF -> tradable && riskLevel == null
            }

    /** Fonden att spara eller välja: `fundId = isin` (TP-9) och träffens typ; null när den inte kan läggas till. */
    fun toFund(): Fund? {
        val isin = isin ?: return null
        if (!tradable) return null
        return Fund(fundId = isin, name = name, currency = currency, isin = isin, instrumentType = instrumentType)
    }

    private companion object {
        const val SEK = "SEK"
    }
}
