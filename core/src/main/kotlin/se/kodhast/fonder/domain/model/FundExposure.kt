package se.kodhast.fonder.domain.model

/**
 * En post i en fonds innehavsdata ur Avanza (issue #307): ett bolag bland fondens största innehav, ett
 * land eller en bransch, med postens vikt i fonden. Härledd cache (`fund_exposures`), inte användardata.
 *
 * @param fundIsin fondens ISIN – nyckeln fonden har i cachen.
 * @param key postens identitet, som kopplar ihop samma post mellan fonder:
 *   - [ExposureKind.HOLDING]: det normaliserade bolagsnamnet (`alphabet a`, `walmart`), annars Avanzas
 *     `orderbookId`, annars ISIN. Inte `orderbookId` först: det pekar på en notering, och samma bolag har
 *     olika noteringar i fondens och ETF:ens svar (Walmart `4008` mot `1706902`); ETF-svaret saknar ISIN.
 *     Aktieslag är skilda poster. Regeln står i `AvanzaExposureParser.companyKey`.
 *   - [ExposureKind.COUNTRY]: landskoden (ISO 3166-1 alfa-2, t.ex. `US`), annars namnet.
 *   - [ExposureKind.SECTOR]: branschkoden (`TECH`, `FINANCE` …, ETF-svarets koder; fondens svenska
 *     namn översätts till samma kod), annars namnet.
 * @param name visningsnamnet ur källan (svenska för länder och branscher).
 * @param weight postens **andel** av fonden, 0–1 (0,0652 = 6,52 %) – fondens svar i procent och ETF:ens
 *   bolag som andel normaliseras båda hit. Alltid > 0.
 * @param portfolioDateEpochDay dagen källans uppgift avser (`portfolioDate`), null om den saknas.
 */
data class FundExposure(
    val fundIsin: String,
    val kind: ExposureKind,
    val key: String,
    val name: String,
    val weight: Double,
    val portfolioDateEpochDay: Long?
)

/**
 * Sorten av en [FundExposure]. Lagras som namnet i Room – byt därför aldrig namn på ett värde.
 */
enum class ExposureKind {
    /** Ett bolag bland fondens största innehav (källan ger de 25 största). */
    HOLDING,

    /** Ett land; listan täcker hela fonden. */
    COUNTRY,

    /** En bransch; listan täcker hela fonden. */
    SECTOR
}
