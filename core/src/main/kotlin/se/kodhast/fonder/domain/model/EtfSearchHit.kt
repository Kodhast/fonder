package se.kodhast.fonder.domain.model

/**
 * En börshandlad fond (ETF) ur Avanzas allmänna sök, som Fondsök visar under katalogens träffar
 * (issue #304, POR-11). En ETF har en notering per marknadsplats; träffen är den notering appen kan
 * följa – den i kronor – eller, när ETF:en bara handlas i andra valutor, den första av dem.
 *
 * @property orderbookId noteringens id hos källan – nyckeln för risknivån ur detaljvyn.
 * @property isin ETF:ens ISIN, känt för en notering i kronor (fonden sparas med `fundId = isin`).
 *   Null för en träff som inte kan läggas till.
 * @property shortName kortkoden ("XNAS"), null om källan inte har någon.
 * @property currency noteringens valuta ("SEK", "EUR" …).
 * @property marketPlace marknadsplatsen ("Stockholmsbörsen", "Xetra"), null om okänd.
 */
data class EtfSearchHit(
    val orderbookId: String,
    val name: String,
    val isin: String?,
    val shortName: String?,
    val currency: String,
    val marketPlace: String?
) {
    /** Noteringen är i kronor och har ett ISIN – den kan läggas till och följas. */
    val tradable: Boolean get() = isin != null && currency.equals(SEK, ignoreCase = true)

    private companion object {
        const val SEK = "SEK"
    }
}
