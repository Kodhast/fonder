package se.kodhast.fonder.domain.usecase

/**
 * När Fondsök frågar Avanza (issue #304, #327; NAV-3, POR-11): med valet Avanza alltid, med ett katalogval
 * bara när katalogen inte har någon träff – och i båda fallen bara när sökordet är minst
 * [MIN_QUERY_LENGTH] tecken – ett ISIN, en kortkod ("XNAS") eller en del av ett namn. Ett kortare sökord ger
 * för många och för slumpmässiga träffar för att vara värt ett nätanrop. Ett ISIN skickas med versaler, så
 * "ie00bmfkg444" hittar samma fond.
 */
object AvanzaSearchRule {

    /** Kortaste sökord som skickas till källan. */
    const val MIN_QUERY_LENGTH = 3

    /** Väntetid efter sista tangenttrycket innan sökningen görs, i millisekunder. */
    const val DEBOUNCE_MILLIS = 500L

    private val ISIN = Regex("^[A-Za-z]{2}[A-Za-z0-9]{9}[0-9]$")

    /**
     * Sökordet som ska skickas till källan, eller null när ingen sökning ska göras: katalogen har
     * träffar ([catalogHasHits]; alltid false med valet Avanza) eller [query] är kortare än
     * [MIN_QUERY_LENGTH] efter trimning.
     */
    fun searchTerm(query: String, catalogHasHits: Boolean): String? {
        if (catalogHasHits) return null
        val trimmed = query.trim()
        if (trimmed.length < MIN_QUERY_LENGTH) return null
        return if (ISIN.matches(trimmed)) trimmed.uppercase() else trimmed
    }
}
