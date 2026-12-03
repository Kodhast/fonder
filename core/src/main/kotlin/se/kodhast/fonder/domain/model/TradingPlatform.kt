package se.kodhast.fonder.domain.model

/**
 * Banken användaren handlar fonder hos (SET-13, issue #308) — en för hela appen. Styr mot vilket utbud
 * köpbarheten för bytesförslagen prövas: billigare alternativ (ANA-9), bytesplanen (HEM-8) och Pågående
 * byte (ANA-13).
 *
 * - [HANDELSBANKEN]: kandidaten ISIN-verifieras i fondlista-katalogen (TP-21), som före valet fanns.
 * - [AVANZA]: kandidaten är köpbar om den finns i Avanzas egen fondlista (`fund-guide/list`), som
 *   kandidaterna redan hämtas ur — ingen fråga mot fondlista.
 *
 * Valet sparas som [name] i DataStore och i säkerhetskopian (NFR-1, SET-6). Namnen är en del av
 * backup-kontraktet: byt aldrig namn på ett värde, lägg bara till nya.
 */
enum class TradingPlatform {
    HANDELSBANKEN,
    AVANZA;

    companion object {
        /** Förvalet: Handelsbanken, så att inget ändras för den som inte väljer. */
        val DEFAULT: TradingPlatform = HANDELSBANKEN

        /**
         * Läser tillbaka ett sparat [name]. Null eller ett okänt värde (t.ex. från en nyare app) ger
         * [DEFAULT] — aldrig ett undantag, så ett trasigt värde aldrig fäller en skärm eller en återställning.
         */
        fun decode(value: String?): TradingPlatform = entries.firstOrNull { it.name == value } ?: DEFAULT
    }
}
