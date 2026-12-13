package se.kodhast.fonder.data.repository

import kotlinx.serialization.Serializable
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.domain.model.Transaction

/**
 * Filformatet för en säkerhetskopia (SET-6, issue #82) — hela backup-kontraktet (NFR-1) i en
 * serialiserbar form.
 *
 * Byggd på **domänmodellerna**, inte Room-entiteterna, med flit: entiteterna följer schemat och
 * ändras av migreringar, och filformatet ska inte tyst ändra sig med dem. Ett fält som byter
 * kolumnnamn i Room ska kräva ett medvetet beslut här, inte glida med.
 *
 * Innehåller **bara genuin användardata**. `fund_prices`, `fx_rates`, `fund_metadata` och
 * fondernas innehavsdata (`fund_exposures`/`fund_exposure_fetches`, issue #307) ligger utanför: de är
 * härledd cache som hämtas om från källan (se `FundMetadataEntity`s och `FundExposureEntity`s KDoc), och
 * skulle mångdubbla filen utan att skydda något som inte går att återskapa. Samma gräns som
 * [se.kodhast.fonder.data.datastore.PreferencesRepository.lastPriceSyncEpochMillis],
 * `fundFilterVocabulary`, `switchPlanEmptiedAtEpochMillis` (skanningen räknar fram den igen) och
 * `decisionNoticeLog` (vad den här enhetens notiser redan sagt), som medvetet inte är med.
 *
 * @param formatVersion filformatets version, [FORMAT_VERSION] när den skrevs. En fil med *högre*
 *   version avvisas av [BackupSerializer.decode] i stället för att läsas in med de fält den här
 *   versionen råkar känna igen — en delvis inläst säkerhetskopia är värre än ingen.
 * @param themeMode användarens temaval — ett val, inte cache, och därför med. Till skillnad från
 *   resten är det billigt att sätta om för hand, men gränsen går vid "härledd ur en källa".
 */
@Serializable
data class BackupPayload(
    val formatVersion: Int = FORMAT_VERSION,
    val exportedAtEpochMillis: Long,
    /**
     * Bevakade fonder. Sedan issue #304 bär varje fond även `instrumentType` (FUND/ETF) och
     * `manualFeePercent` (avgiften angiven av användaren, i procent: 0,20 % = 0.2). Båda har default
     * i [Fund] (FUND respektive null), så en äldre fil läses som vanliga fonder utan angiven avgift —
     * och en äldre app hoppar över de okända nycklarna, därför ingen ny [FORMAT_VERSION].
     */
    val funds: List<Fund> = emptyList(),
    val transactions: List<Transaction> = emptyList(),
    /**
     * Inspelade förslag, med sina sparade köpkandidater inbäddade (`SuggestionRecord.candidates`,
     * issue #239). Kandidaterna har default `emptyList()`, så en fil från före 0.85.0 läses som
     * förslag utan alternativ — och en äldre app hoppar över den okända nyckeln
     * ([BackupSerializer]: `ignoreUnknownKeys`), därför ingen ny [FORMAT_VERSION].
     */
    val suggestionRecords: List<SuggestionRecord> = emptyList(),
    /**
     * Pågående och avslutade byten med sina bevakade alternativ (ANA-12, issue #114). Genuin
     * användardata av samma skäl som [suggestionRecords]: säljdagen, beloppet, uppsättningen
     * bevakade alternativ och deras ankrade nollpunkt går inte att räkna fram ur NAV-historiken
     * i efterhand — kandidaterna ligger per definition inte i kurscachen (ANA-11). Sedan 0.67.0
     * (BYT-1) bär raden även `sellTransactionId`/`buyTransactionId`, kopplingen till den sälj-
     * respektive köptransaktion som startade och stängde bytet; fälten följer [SwitchWatch] med
     * default null, så en äldre fil läses som "okopplade bevakningar" utan att [FORMAT_VERSION]
     * höjs. Transaktions-id:n bevaras vid återställning, så länken pekar rätt efteråt. Sedan 0.71.0
     * (issue #150) bär raden även `indexOnly`, användarens filter för förslagen, och `targetLevel` kan
     * vara användarens eget val på skärmen; en äldre fil utan `indexOnly` läses som falskt (alla
     * fonder — vad den bevakningen faktiskt visade), också utan att [FORMAT_VERSION] höjs.
     */
    val switchWatches: List<SwitchWatch> = emptyList(),
    /**
     * Bytesförslag användaren avstått från på Beslut (HEM-14), per fondpar och sort. Ett val som
     * inte går att räkna fram i efterhand — tappas det dyker varje avstått förslag upp igen efter
     * en återställning. Default tom lista, så en fil skriven före 0.63.0 läses som "inga
     * avståenden" utan att [FORMAT_VERSION] höjs.
     */
    val suggestionDismissals: List<SuggestionDismissal> = emptyList(),
    val riskProfile: RiskProfile? = null,
    val accountType: AccountType? = null,
    val themeMode: ThemeMode = ThemeMode.AUTO,
    /**
     * Referensfonden användaren själv valt för Hems indexjämförelse (HEM-10, issue #102), null
     * om appen väljer. Ett **val**, inte något härlett — därför med, till skillnad från den
     * automatiskt valda blandningen (`PreferencesRepository.benchmark`), som är cache i samma
     * kategori som `fundFilterVocabulary`.
     */
    val chosenBenchmarkIsin: String? = null,
    /**
     * Bevakningstiden användaren valt för pågående byten (SET-8, issue #244), null om inget val
     * gjorts — ett **val**, därför med. Default null, så en fil från före 1.0.0 läses som
     * standardtiden utan att [FORMAT_VERSION] höjs.
     */
    val switchWatchTtlDays: Long? = null,
    /**
     * Målportföljen per fond (issue #306), null om ingen är satt — ett **val**, därför med. Default
     * null, så en fil från före målportföljen läses som "ingen målportfölj" utan att
     * [FORMAT_VERSION] höjs. Vikterna pekar på `Fund.fundId` men behöver inte ha en fond i samma
     * fil: en borttagen fond ligger kvar i målet som användaren sparade det.
     */
    val targetPortfolio: TargetPortfolio? = null,
    /**
     * Användarens val att få notiser om väntande beslut (issue #311) — ett **val**, därför med.
     * Default falskt, så en fil från före notiserna läses som "av" utan att [FORMAT_VERSION]
     * höjs. Vad som redan aviserats (`PreferencesRepository.decisionNoticeLog`) är driftstatus
     * och ligger utanför. Systemets behörighet följer aldrig med en fil: på en ny telefon kan
     * valet vara sant utan att notiser får visas.
     */
    val notificationsEnabled: Boolean = false,
    /**
     * Valet "Sök hos" i Fondsök (NAV-3, issue #327) i sin strängform
     * ([se.kodhast.fonder.domain.model.FundSearchChoice.encoded]), null om inget val gjorts — ett
     * **val**, därför med. Default null, så en fil från före valet läses som förvalet (Avanza) utan
     * att [FORMAT_VERSION] höjs; en okänd form (en nyare app) blir också förvalet vid återställning.
     */
    val fundSearchChoice: String? = null,
    /**
     * Banken användaren handlar hos, valet "Handlar hos" (SET-13, issue #308), som
     * [se.kodhast.fonder.domain.model.TradingPlatform.name], null om inget val gjorts — ett **val**, därför
     * med. Default null, så en fil från före valet läses som förvalet (Handelsbanken) utan att
     * [FORMAT_VERSION] höjs; ett okänt värde (en nyare app) blir också förvalet vid återställning.
     */
    val tradingPlatform: String? = null,
    /**
     * Reglaget Bytesförslag mot riskprofilen (SET-14, issue #352) — ett **val**, därför med. Default falskt,
     * så en fil från före reglaget läses som "av" (appens förval) utan att [FORMAT_VERSION] höjs. Markören som
     * gör en plan inaktuell när reglaget slås av (`switchPlanEmptiedAtEpochMillis`) är driftstatus och ligger utanför.
     */
    val switchPlanEnabled: Boolean = false,
    /**
     * Dagen användaren avstod ombalanseringsrådet (ANA-17, issue #351), null om inte avstått — ett **val**
     * (gäller i 30 dagar), därför med. Default null, så en fil från före rådet läses som "inte avstått" utan att
     * [FORMAT_VERSION] höjs.
     */
    val rebalanceDismissedAtEpochDay: Long? = null,
    /**
     * Innehaven utanför målet som användaren behåller (HEM-19, issue #356) — ett **val**, därför med. Default tom,
     * så en fil från före valet läses som "inga behålls" utan att [FORMAT_VERSION] höjs.
     */
    val keptOutsideTargetFundIds: List<String> = emptyList()
) {
    companion object {
        /**
         * Nuvarande filformatversion. **Höj den bara** när ett fält tas bort eller byter
         * betydelse — ett *tillagt* fält med defaultvärde läses av äldre appversioner utan
         * problem (okända nycklar ignoreras, se [BackupSerializer]).
         */
        const val FORMAT_VERSION = 1
    }
}

/** Vad en återställning faktiskt skrev — visas som kvittens, så "klart" inte betyder "tomt". */
data class RestoreSummary(
    val funds: Int,
    val transactions: Int,
    val suggestionRecords: Int,
    val switchWatches: Int = 0
)
