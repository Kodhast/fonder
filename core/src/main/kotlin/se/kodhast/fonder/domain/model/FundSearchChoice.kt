package se.kodhast.fonder.domain.model

/**
 * Var Fondsök letar (NAV-3, issue #327): valet "Sök hos". [Avanza] är förvalt — både innan
 * användaren valt något och när ett sparat värde inte går att läsa.
 *
 * Valet sparas som en sträng ([encoded]/[decode]) i DataStore och i säkerhetskopian (NFR-1, SET-6).
 * Strängformen är en del av backup-kontraktet: ändra aldrig en befintlig form, lägg bara till nya.
 */
sealed interface FundSearchChoice {

    /** Strängformen som sparas — läses tillbaka med [decode]. */
    val encoded: String

    /** Alla fonder hos Avanza (förval). */
    data object Avanza : FundSearchChoice {
        override val encoded: String = AVANZA
    }

    /** Hela fondlista-katalogen, alla fondbolag. */
    data object AllCompanies : FundSearchChoice {
        override val encoded: String = ALL
    }

    /** Ett fondbolag i fondlista-katalogen; [id] är [FundCompany.id] (t.ex. [FundCompany.HANDELSBANKEN_ID]). */
    data class Company(val id: String) : FundSearchChoice {
        override val encoded: String get() = COMPANY_PREFIX + id
    }

    companion object {
        val DEFAULT: FundSearchChoice = Avanza

        private const val AVANZA = "avanza"
        private const val ALL = "all"
        private const val COMPANY_PREFIX = "company:"

        /**
         * Läser tillbaka [encoded]. Null, en okänd form (t.ex. från en nyare app) eller ett bolag utan
         * id ger [DEFAULT] — aldrig ett undantag, så ett trasigt värde aldrig fäller Fondsök eller en
         * återställning.
         */
        fun decode(value: String?): FundSearchChoice = when {
            value == null -> DEFAULT
            value == AVANZA -> Avanza
            value == ALL -> AllCompanies
            value.startsWith(COMPANY_PREFIX) -> companyOrDefault(value.removePrefix(COMPANY_PREFIX))
            else -> DEFAULT
        }

        private fun companyOrDefault(id: String): FundSearchChoice = if (id.isBlank()) DEFAULT else Company(id)
    }
}
