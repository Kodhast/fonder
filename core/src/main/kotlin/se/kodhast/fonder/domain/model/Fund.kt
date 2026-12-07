package se.kodhast.fonder.domain.model

import kotlinx.serialization.Serializable

/**
 * En fond i användarens bevakning/portfölj.
 *
 * Identitet: [fundId] är normalt fondlista-plattformens egen kod (t.ex. "SHB0000627").
 * Fonder som matchats enbart via ISIN (`FundPriceRepository.findFundByIsin`, TP-13/TP-14)
 * saknar en sådan kod och får i stället **ISIN:et självt** som [fundId].
 *
 * [isin] är ett separat, valfritt attribut (saknas för fonder tillagda via fondsök tills
 * ett bekräftats — se [se.kodhast.fonder.domain.usecase] och `FondDetaljViewModel`) som
 * används för att hämta full kurshistorik sedan köpdatum från ISIN-baserade källor
 * (Avanza m.fl., se KRAVLISTA TP-14).
 *
 * [fondlistaFundId] är fondlista-plattformens kod för en fond vars [fundId] är ett ISIN —
 * uppslagen i efterhand via namnkandidat + ISIN-verifiering (issue #39). Den används
 * **bara** som nyckel vid kurshämtning; fondens identitet och transaktionernas koppling
 * följer fortfarande [fundId]. Null betyder "inte uppslaget, eller finns inte i katalogen".
 * Härledd cache-data: går den förlorad slås den bara upp igen.
 *
 * [instrumentType] skiljer en börshandlad fond (ETF) från en vanlig fond (issue #304), så att texter
 * och uppslag kan skilja dem åt. Standard [InstrumentType.FUND]: varje fond från före fältet var en
 * vanlig fond, eftersom ETF:er inte gick att lägga till.
 *
 * [manualFeePercent] är fondens årliga avgift **angiven av användaren**, i samma enhet som källans
 * `FundMetadata.totalFee` och `MoneyFormat.feePercent`: en procentsiffra, så 0,20 % lagras som `0.2`
 * (inte `0.002`). Null = inte angiven. Används bara där källan saknar avgift — källans avgift går
 * alltid före (issue #304). Användardata, därför med i säkerhetskopian.
 */
@Serializable
data class Fund(
    val fundId: String,
    val name: String,
    val currency: String = "SEK",
    val isin: String? = null,
    val fondlistaFundId: String? = null,
    val instrumentType: InstrumentType = InstrumentType.FUND,
    val manualFeePercent: Double? = null
)

/**
 * Vilken sorts instrument en [Fund] är (issue #304). Lagras som namnet (`"FUND"`, `"ETF"`) i Room och
 * i säkerhetskopian — byt därför aldrig namn på ett värde.
 */
enum class InstrumentType : StoredByName {
    /** Vanlig fond med daglig NAV-handel via fondbolaget. */
    FUND,

    /** Börshandlad fond (Exchange Traded Fund) med börskurs. */
    ETF
}
