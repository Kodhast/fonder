package se.kodhast.fonder.data.datastore

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import se.kodhast.db.data.DataError
import se.kodhast.db.data.UserScope
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.data.firestore.AppSettingsFields
import se.kodhast.fonder.data.firestore.FonderStore
import se.kodhast.fonder.data.firestore.SharedCollection
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.BackupRecord
import se.kodhast.fonder.domain.model.DecisionNoticeLog
import se.kodhast.fonder.domain.model.FundFilterVocabulary
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.usecase.IndexBenchmarkSelector
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc

/**
 * Appens inställningar, på två ställen (ADR-002, #341 steg C):
 *
 * - **Användarens val** – riskprofil, kontotyp, tema, vald referens, bevakningstid, målportfölj, notiser, "Sök hos"
 *   och "Handlar hos" – ligger i Firestore i dokumentet `settings/app` ([AppSettings]), samma gräns som säkerhetskopian.
 *   Varje val skrivs för sig med merge ([SharedCollection.merge]): bara det fältet, utan att läsa först, så att det
 *   fungerar offline och aldrig skriver tillbaka ett annat val (eller en nyare apps okända svar) från en gammal kopia.
 *   Utloggad läses förvalen ([AppSettings]), och ett val som görs då sparas inte – det finns ingen användare att
 *   spara det hos.
 * - **Enhetens egen status** – senaste kurssynk, säkerhetskopiornas status, ordförrådet, referensblandningen,
 *   tom-plan-markören och notisloggen – ligger kvar i DataStore och följer aldrig med till en annan telefon.
 *
 * De gamla DataStore-nycklarna för användarens val läses inte längre här; flytten till Firestore (steg D) läser dem
 * med [LegacyUserSettings].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class PreferencesRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
    private val store: FonderStore,
    private val userScope: UserScope
) {
    /**
     * Alla läsningar går via det här flödet i stället för `dataStore.data` direkt: en oläsbar
     * inställningsfil ska ge **standardvärden**, inte ett undantag som kastas in i varje
     * prenumerant. `ReplaceFileCorruptionHandler` i `StorageModule` täcker en trasig fil på disk,
     * men ett I/O-fel vid läsningen (t.ex. under en Auto Backup-återställning) kan fortfarande
     * nå hit — och `MainViewModel.themeMode` samlas i `viewModelScope`, där ett undantag
     * annars låser appen på splash-skärmen.
     */
    private val preferences: Flow<Preferences> = dataStore.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    private val lastPriceSyncKey = longPreferencesKey("last_price_sync_epoch_millis")
    private val fundFilterVocabularyKey = stringPreferencesKey("fund_filter_vocabulary")
    private val switchPlanEmptiedAtKey = longPreferencesKey("switch_plan_emptied_at_epoch_millis")
    private val decisionNoticeLastEpochDayKey = longPreferencesKey("decision_notice_last_epoch_day")
    private val decisionNoticeKeysKey = stringSetPreferencesKey("decision_notice_keys")

    /** Issue #96:s ensamma ISIN — läses fortfarande, skrivs aldrig mer. Se [benchmark]. */
    private val benchmarkIsinKey = stringPreferencesKey("benchmark_isin")
    private val benchmarkKey = stringPreferencesKey("benchmark_components")
    private val singleReferenceKeys = mapOf(
        IndexBenchmarkSelector.Kind.SHORT_RATE to stringPreferencesKey("reference_short_rate_isin"),
        IndexBenchmarkSelector.Kind.SWEDEN_EQUITY to stringPreferencesKey("reference_sweden_isin")
    )

    private val lastBackupEpochKey = longPreferencesKey("last_backup_epoch_millis")

    /** Var kopian togs: "DRIVE" eller "FILE" fram till #341 steg E, sedan skrivs nyckeln inte. Se [lastBackup]. */
    private val lastBackupTargetKey = stringPreferencesKey("last_backup_target")

    /**
     * Nycklar som inte läses längre, tas bort vid nästa kopia: Drive-backupens (SET-7, struken i #341 steg E) och
     * påminnelsens fingeravtryck och antal (HEM-12, struken efter #341).
     */
    private val retiredBackupKeys = listOf(
        longPreferencesKey("last_drive_backup_epoch_millis"),
        booleanPreferencesKey("drive_backup_needs_auth"),
        stringPreferencesKey("last_backup_fingerprint"),
        intPreferencesKey("last_backup_transaction_count")
    )
    private val roomMigrationUidKey = stringPreferencesKey("room_migration_uid")

    /**
     * Användarens val i `settings/app` – förvalen ([AppSettings]) när ingen är inloggad eller dokumentet inte finns än.
     * Delar samlingens lyssnare ([FonderStore.settings]). Stängs lyssnaren innan den visat valen kommer inget värde:
     * ett formulär (riskprofilen, målportföljen) får aldrig visas med förvalen och sedan spara dem över användarens val.
     */
    private val settings: Flow<AppSettings> = settingsOr { store.settings.observe(AppSettings.ID).map { it ?: AppSettings() } }

    /** Som [settings], men förvalen gäller också när lyssnaren stängts innan den visat valen – för temat vid start. */
    private val startupSettings: Flow<AppSettings> = settingsOr { store.settings.observeOr(AppSettings.ID, AppSettings()) }

    private fun settingsOr(signedIn: () -> Flow<AppSettings>): Flow<AppSettings> = userScope.uid
        .flatMapLatest { uid -> if (uid == null) flowOf(AppSettings()) else signedIn() }
        .distinctUntilChanged()

    /**
     * Skriver bara [field] ur [value] i `settings/app` (merge, ingen läsning). Utloggad sparas valet inte: det finns
     * ingen användare att spara det hos, och inloggningen (steg D) står före alla skärmar som gör val.
     */
    private suspend fun writeSetting(field: String, value: AppSettings) = writeSettings(setOf(field), value)

    /** Som [writeSetting], för flera fält i samma skrivning. */
    private suspend fun writeSettings(fields: Set<String>, value: AppSettings) {
        if (signedIn()) store.settings.merge(value, fields.mapTo(mutableSetOf()) { listOf(it) })
    }

    /** Om någon är inloggad; annars loggas att valet inte sparades. */
    private fun signedIn(): Boolean = (userScope.uid.value != null).also { if (!it) Log.w(TAG, "Ett val gjordes utan inloggning och sparades inte") }

    /** Valt tema; [ThemeMode.AUTO] när inget val gjorts (eller valet kommer från en nyare app), som `BackupPayload.themeMode`. */
    val themeMode: Flow<ThemeMode> = startupSettings.map { it.themeMode ?: ThemeMode.AUTO }.distinctUntilChanged()

    suspend fun setThemeMode(mode: ThemeMode) {
        writeSetting(AppSettingsFields.THEME_MODE, AppSettings(themeMode = mode))
    }

    /**
     * Tidpunkten (epoch-millisekunder) för senaste lyckade kursuppdatering, null om ingen
     * uppdatering skett än — visas som "Senast uppdaterad" i Inställningar (SET-2, issue #27).
     * Ren cache-metadata, ingår medvetet inte i backup-kontraktet (se issue #27).
     */
    val lastPriceSyncEpochMillis: Flow<Long?> = preferences.map { prefs -> prefs[lastPriceSyncKey] }

    suspend fun setLastPriceSyncEpochMillis(epochMillis: Long) {
        dataStore.edit { it[lastPriceSyncKey] = epochMillis }
    }

    /**
     * Användaren som den här telefonens Room-data flyttades till (#341 steg D, ADR-002 beslut 7), eller `null` om flytten
     * inte gjorts här. Satt för **något** konto görs ingen flytt till, eftersom Room bara flyttas en gång per telefon; ett
     * annat konto börjar tomt.
     *
     * Enhetens status, inte ett val, och därför medvetet **inte** i säkerhetskopian (`BackupPayload`, samma princip som
     * [lastPriceSyncEpochMillis]): markören gäller just den här telefonens Room-tabeller. Följde den med en fil till en
     * annan telefon hade den telefonens egen Room-data aldrig flyttats. Android Auto Backup tar däremot med den – men
     * då tillsammans med Room-filen den gäller (`backup_rules.xml`).
     */
    suspend fun roomMigrationUid(): String? = preferences.first()[roomMigrationUidKey]

    suspend fun setRoomMigrationUid(uid: String) {
        dataStore.edit { it[roomMigrationUidKey] = uid }
    }

    /**
     * Senaste lyckade säkerhetskopia till fil eller återställning från fil på den här enheten
     * (SET-6), null om ingen gjorts. Inställningar visar datumet.
     *
     * **Enhetsmetadata, inte användardata** — ingår medvetet inte i backup-kontraktet (NFR-1),
     * av samma skäl som [lastPriceSyncEpochMillis]: att återställa "senast säkerhetskopierad" från
     * en annan telefon vore missvisande.
     *
     * En kopia till Google Drive (målet `DRIVE`, eller bara tidsstämpeln från före HEM-12) räknas
     * inte sedan #341 steg E: appen kan inte längre läsa den, så den skyddar inget i appens ögon.
     */
    val lastBackup: Flow<BackupRecord?> = preferences.map { prefs ->
        prefs[lastBackupEpochKey]
            ?.takeUnless { prefs[lastBackupTargetKey] == RETIRED_DRIVE_TARGET }
            ?.let(::BackupRecord)
    }

    /** Sparar [record] och tar bort nycklar som inte läses längre. */
    suspend fun setLastBackup(record: BackupRecord) {
        dataStore.edit { prefs ->
            prefs[lastBackupEpochKey] = record.epochMillis
            prefs.remove(lastBackupTargetKey)
            retiredBackupKeys.forEach { prefs.remove(it) }
        }
    }

    /**
     * Senast kända filtervokabulär för fondmetadata-frågor (KRAVLISTA TP-21) — vilka
     * fondtyper/regioner/branscher/fondbolag/risknivåer källan faktiskt känner till just nu.
     * Byggs enbart ur källans eget svar ([se.kodhast.fonder.data.network.AvanzaFundListParser]),
     * aldrig hårdkodad. Tom vokabulär om ingen fråga körts än. Ren cache-metadata, ingår
     * medvetet inte i backup-kontraktet (samma princip som [lastPriceSyncEpochMillis]).
     */
    val fundFilterVocabulary: Flow<FundFilterVocabulary> = preferences.map { prefs ->
        prefs[fundFilterVocabularyKey]
            ?.let { runCatching { Json.decodeFromString(FundFilterVocabulary.serializer(), it) }.getOrNull() }
            ?: FundFilterVocabulary()
    }

    suspend fun setFundFilterVocabulary(vocabulary: FundFilterVocabulary) {
        dataStore.edit { it[fundFilterVocabularyKey] = Json.encodeToString(FundFilterVocabulary.serializer(), vocabulary) }
    }

    /**
     * Körnings-id (`batchEpochMillis`) för den senaste bytesplansskanning som gav en **tom** plan
     * (HEM-8, issue #143), null om ingen gjort det. En tom plan går inte att spela in som rader i
     * `suggestion_records`, så utan markören hade den senast inspelade (icke-tomma) körningen
     * fortsatt visas som "senaste planen" i upp till `PLAN_TTL_DAYS` efter att bytet gjorts.
     * [se.kodhast.fonder.domain.usecase.SwitchPlanResolver.resolve] visar bara en körning som är
     * nyare än markören.
     *
     * **Härledd cache, inte användardata** — skanningen räknar fram den igen vid nästa körning
     * (backstop, transaktion, avstående), och ingår därför medvetet inte i backup-kontraktet
     * (samma princip som [lastPriceSyncEpochMillis]). En återställning (SET-6) **nollställer**
     * markören ([clearSwitchPlanEmptiedAt]): den hör till den här enhetens egen skanning, och en
     * markör som råkar vara nyare än den återställda planens körning hade annars dolt en plan som
     * aldrig räknats bort — planen gäller tills nästa skanning säger något annat.
     *
     * Sätts också när en målportfölj tas bort (SET-12, [clearTargetPortfolio]): med ett mål räknas ingen
     * plan, och den senast inspelade får inte komma tillbaka när målet tas bort.
     */
    val switchPlanEmptiedAtEpochMillis: Flow<Long?> = preferences.map { prefs -> prefs[switchPlanEmptiedAtKey] }

    suspend fun setSwitchPlanEmptiedAt(batchEpochMillis: Long) {
        dataStore.edit { it[switchPlanEmptiedAtKey] = batchEpochMillis }
    }

    suspend fun clearSwitchPlanEmptiedAt() {
        dataStore.edit { it.remove(switchPlanEmptiedAtKey) }
    }

    /**
     * Användarens riskprofil (SET-3, issue #68), null om ingen är satt. Till skillnad från
     * [lastPriceSyncEpochMillis]/[fundFilterVocabulary] är det här **genuin användardata** —
     * inte härledd ur någon källa — och ingår därför i backup-kontraktet (NFR-1), se
     * [se.kodhast.fonder.data.repository.BackupPayload].
     */
    val riskProfile: Flow<RiskProfile?> = settings.map { it.riskProfile }.distinctUntilChanged()

    /**
     * Sparar [profile] i sin helhet. En merge räcker inte: Firestore slår ihop nästlade maps, så en risknivå som inte
     * längre finns i målfördelningen hade stått kvar ([replaceFields]).
     */
    suspend fun setRiskProfile(profile: RiskProfile) {
        if (signedIn()) replaceFields(AppSettings(riskProfile = profile), setOf(AppSettingsFields.RISK_PROFILE))
    }

    /**
     * Användarens målportfölj per fond (issue #306), null om ingen är satt. Genuin användardata,
     * samma kategori som [riskProfile] — ingår i backup-kontraktet (NFR-1), se
     * [se.kodhast.fonder.data.repository.BackupPayload].
     *
     * Ett sparat värde som inte går att avkoda, eller som avkodas men inte är
     * [TargetPortfolio.isValid], läses som "ingen målportfölj" — aldrig ett undantag, aldrig en
     * målportfölj som kalkylatorn räknar fel på.
     */
    val targetPortfolio: Flow<TargetPortfolio?> = settings.map { it.targetPortfolio?.takeIf(TargetPortfolio::isValid) }.distinctUntilChanged()

    /**
     * Sparar [portfolio]; en ogiltig målportfölj ([TargetPortfolio.isValid]) sparas aldrig. Ett avstått
     * ombalanseringsråd ([rebalanceDismissedAtEpochDay], ANA-17) gällde det gamla målet och nollställs i samma skrivning –
     * men inte när samma mål sparas igen (Spara utan ändring i Ändra andelar), för då gäller överhoppningen fortfarande.
     * En behållen fond ([keptOutsideTargetFundIds], issue #356) som läggs in i målet släpps ur listan i samma skrivning,
     * så att den inte blir behållen igen om den senare tas ur målet.
     */
    suspend fun setTargetPortfolio(portfolio: TargetPortfolio) = keptLock.withLock {
        require(portfolio.isValid) { "Ogiltig målportfölj" }
        val fields = if (targetPortfolio.first() == portfolio) setOf(AppSettingsFields.TARGET_PORTFOLIO) else TARGET_AND_DISMISSAL
        val kept = keptOutsideTargetFundIds.first()
        val stillKept = kept - portfolio.weights.mapTo(mutableSetOf()) { it.fundId }
        val keptFields = if (stillKept != kept) setOf(AppSettingsFields.KEPT_OUTSIDE_TARGET_FUND_IDS) else emptySet()
        writeSettings(fields + keptFields, AppSettings(targetPortfolio = portfolio, keptOutsideTargetFundIds = stillKept.sorted()))
    }

    /**
     * Tar bort målportföljen — "ingen målportfölj" lagras som en saknad nyckel, aldrig som en tom lista.
     *
     * Med ett mål räknas ingen bytesplan (SET-12), så den senast inspelade planen fryser. Fanns ett mål
     * görs den därför inaktuell i samma skrivning ([switchPlanEmptiedAtEpochMillis] = nu): en plan räknad
     * före eller under målet får aldrig visas efteråt, och förslagen kommer tillbaka först med nästa
     * omräkning, som anroparen begär. Här och inte i anroparna, så att varje väg – Ändra andelar och
     * återställningen – får med det. Inte när målet sparas: medan målet finns döljs förslagen ändå, och
     * den frusna planen behövs för att Fonddetalj ska kunna visa ett pågående byte ur den (ANA-10, BYT-1).
     *
     * Målet ligger i Firestore och markören på enheten, så de skrivs efter varandra: först markören, så att en plan
     * aldrig kan visas utan mål även om skrivningen av målet skulle utebli.
     */
    suspend fun clearTargetPortfolio() {
        if (userScope.uid.value == null) return
        if (store.settings.get(AppSettings.ID)?.targetPortfolio == null) return
        dataStore.edit { it[switchPlanEmptiedAtKey] = System.currentTimeMillis() }
        writeSettings(TARGET_AND_DISMISSAL, AppSettings(targetPortfolio = null))
    }

    /**
     * Dagen användaren avstod ombalanseringsrådet (ANA-17, issue #351), null om inte avstått. Rådet döljs i
     * [se.kodhast.fonder.domain.usecase.RebalanceCalc.DISMISS_DAYS] dagar därefter. Ett **val**, ingår i
     * backup-kontraktet (NFR-1); nollställs när målportföljen ändras eller tas bort.
     */
    val rebalanceDismissedAtEpochDay: Flow<Long?> = settings.map { it.rebalanceDismissedAtEpochDay }.distinctUntilChanged()

    suspend fun setRebalanceDismissedAtEpochDay(epochDay: Long?) {
        writeSetting(AppSettingsFields.REBALANCE_DISMISSED_AT_EPOCH_DAY, AppSettings(rebalanceDismissedAtEpochDay = epochDay))
    }

    /**
     * Innehaven utanför målet som användaren behåller (HEM-19, issue #356): de räknas inte som kvar att sälja i Flytten,
     * så att en fond man har kvar med flit inte spärrar säljrådet (ANA-17). Gäller bara med ett mål; en fond som sedan
     * läggs in i målet räknas som i målet. Tom = inga.
     */
    val keptOutsideTargetFundIds: Flow<Set<String>> = settings.map { it.keptOutsideTargetFundIds.toSet() }.distinctUntilChanged()

    /**
     * Behåller [fundId] utanför målet ([kept] = true) eller tar med den i flytten igen ("Sälj ändå"). Läsning och
     * skrivning av listan sker under [keptLock], så att två snabba tryck på olika fonder inte skriver över varandra.
     */
    suspend fun setKeptOutsideTarget(fundId: String, kept: Boolean) = keptLock.withLock {
        val current = keptOutsideTargetFundIds.first()
        val next = if (kept) current + fundId else current - fundId
        if (next != current) writeSetting(AppSettingsFields.KEPT_OUTSIDE_TARGET_FUND_IDS, AppSettings(keptOutsideTargetFundIds = next.sorted()))
    }

    private val keptLock = Mutex()

    /**
     * Kontotypen fondinnehaven ligger i (SET-4, issue #70), null om inget val gjorts —
     * bytesplanen (HEM-8) ges då aldrig, appen gissar aldrig kontotyp. Genuin användardata,
     * samma kategori som [riskProfile] — ingår i backup-kontraktet (NFR-1), se
     * [se.kodhast.fonder.data.repository.BackupPayload].
     */
    val accountType: Flow<AccountType?> = settings.map { it.accountType }.distinctUntilChanged()

    /** [accountType] som en läsning inför en skrivning, som [currentSwitchWatchTtlDays]: kastar i stället för att vänta. */
    suspend fun currentAccountType(): AccountType? = store.settings.get(AppSettings.ID)?.accountType

    suspend fun setAccountType(type: AccountType) {
        writeSetting(AppSettingsFields.ACCOUNT_TYPE, AppSettings(accountType = type))
    }

    /**
     * Hur länge ett pågående byte bevakas efter säljdagen (SET-8, issue #244), som användaren
     * själv valt — null om inget val gjorts. Rått värde, för backupen (NFR-1): ett val som aldrig
     * gjorts ska inte skrivas in i filen som ett val. Appen läser [switchWatchTtlDays].
     */
    val switchWatchTtlDaysSetting: Flow<Long?> = settings.map { it.switchWatchTtlDays }.distinctUntilChanged()

    /**
     * Bevakningstiden som gäller (SET-8): användarens val om det är en tillåten tid, annars
     * [SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS]. Samma gräns överallt — utgång, likvid på väg
     * (BYT-3), "dag N av X" och hur länge avslutade byten syns (BYT-4).
     */
    val switchWatchTtlDays: Flow<Long> = switchWatchTtlDaysSetting.map(SwitchWatchCalc::sanitizeTtlDays).distinctUntilChanged()

    /**
     * Riskprofilen som en läsning ur den delade lyssnarens senaste `settings/app`, som [currentSwitchWatchTtlDays]: kastar
     * (utloggad, nekad läsning, spärren) i stället för att vänta, så att Riskprofilen visar läsfelet med Försök igen (NFR-6).
     */
    suspend fun currentRiskProfile(): RiskProfile? = store.settings.get(AppSettings.ID)?.riskProfile

    /**
     * [switchWatchTtlDays] som en läsning inför en skrivning: ur den delade lyssnarens senaste `settings/app`
     * ([SharedCollection.get]). Kastar ([DataError.NotSignedIn], felet som stängde lyssnaren) i stället för att vänta
     * för evigt på ett flöde som aldrig ger något – en bakgrundskörning eller en import får ett fel, inte ett häng.
     */
    suspend fun currentSwitchWatchTtlDays(): Long = SwitchWatchCalc.sanitizeTtlDays(store.settings.get(AppSettings.ID)?.switchWatchTtlDays)

    suspend fun setSwitchWatchTtlDays(days: Long) {
        require(days in SwitchWatchCalc.ALLOWED_WATCH_TTL_DAYS) { "Otillåten bevakningstid: $days" }
        writeSetting(AppSettingsFields.SWITCH_WATCH_TTL_DAYS, AppSettings(switchWatchTtlDays = days))
    }

    /** Tillbaka till standardtiden (inget val sparat). */
    suspend fun clearSwitchWatchTtlDays() {
        writeSetting(AppSettingsFields.SWITCH_WATCH_TTL_DAYS, AppSettings(switchWatchTtlDays = null))
    }

    /**
     * Användarens val att få notiser om väntande beslut (issue #311), av tills användaren slår
     * på det. Ett **val**, inte driftstatus — ingår därför i backup-kontraktet (NFR-1), se
     * [se.kodhast.fonder.data.repository.BackupPayload]. Värdet säger bara vad användaren valt:
     * om systemet faktiskt tillåter notiser (`POST_NOTIFICATIONS`) avgörs av den som visar dem,
     * så en återställning till en ny telefon kan ge sant här utan att någon notis får visas.
     */
    val notificationsEnabled: Flow<Boolean> = settings.map { it.notificationsEnabled }.distinctUntilChanged()

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        writeSetting(AppSettingsFields.NOTIFICATIONS_ENABLED, AppSettings(notificationsEnabled = enabled))
    }

    /**
     * Reglaget Bytesförslag mot riskprofilen (SET-14, issue #352): bytesplanen (HEM-8) räknas och visas bara när det
     * är på. Av som förval – även för en befintlig användare, vars `settings/app` saknar fältet. Ett **val**, ingår i
     * backup-kontraktet (NFR-1).
     */
    val switchPlanEnabled: Flow<Boolean> = settings.map { it.switchPlanEnabled }.distinctUntilChanged()

    /**
     * Sparar reglaget. Ingen markör ([switchPlanEmptiedAtEpochMillis]) skrivs: med reglaget av visas ingen plan ändå
     * (PendingDecisionsSource, Fonddetalj, workern), och ett pågående byte ur planen (BYT-1) ska stå kvar. Slås det
     * på igen gäller planens vanliga färskhetsgräns ([se.kodhast.fonder.domain.usecase.SwitchPlanCalc.PLAN_TTL_DAYS]),
     * och anroparen begär en ny omräkning.
     */
    suspend fun setSwitchPlanEnabled(enabled: Boolean) {
        if (!signedIn()) return
        writeSetting(AppSettingsFields.SWITCH_PLAN_ENABLED, AppSettings(switchPlanEnabled = enabled))
    }

    /**
     * Var Fondsök letar, valet "Sök hos" (NAV-3, issue #327) i sin sparade strängform — null om
     * inget val gjorts. Rått värde, för backupen (NFR-1): ett val som aldrig gjorts ska inte skrivas
     * in i filen som ett val. Appen läser [fundSearchChoice].
     */
    val fundSearchChoiceSetting: Flow<String?> = settings.map { it.fundSearchChoice }.distinctUntilChanged()

    /**
     * Valet "Sök hos" som gäller: användarens senaste val, annars [FundSearchChoice.DEFAULT] (Avanza).
     * Ett sparat värde som inte går att läsa ger också förvalet ([FundSearchChoice.decode]).
     */
    val fundSearchChoice: Flow<FundSearchChoice> =
        fundSearchChoiceSetting.map(FundSearchChoice::decode).distinctUntilChanged()

    suspend fun setFundSearchChoice(choice: FundSearchChoice) {
        writeSetting(AppSettingsFields.FUND_SEARCH_CHOICE, AppSettings(fundSearchChoice = choice.encoded))
    }

    /** Tillbaka till förvalet (inget val sparat). */
    suspend fun clearFundSearchChoice() {
        writeSetting(AppSettingsFields.FUND_SEARCH_CHOICE, AppSettings(fundSearchChoice = null))
    }

    /**
     * Banken användaren handlar hos, valet "Handlar hos" (SET-13, issue #308), i sin sparade form
     * ([TradingPlatform.name]) — null om inget val gjorts. Rått värde, för backupen (NFR-1): ett val som
     * aldrig gjorts ska inte skrivas in i filen som ett val. Appen läser [tradingPlatform].
     */
    val tradingPlatformSetting: Flow<String?> = settings.map { it.tradingPlatform }.distinctUntilChanged()

    /**
     * Banken som gäller: användarens val, annars [TradingPlatform.DEFAULT] (Handelsbanken). Ett sparat värde
     * som inte går att läsa ger också förvalet ([TradingPlatform.decode]).
     */
    val tradingPlatform: Flow<TradingPlatform> =
        tradingPlatformSetting.map(TradingPlatform::decode).distinctUntilChanged()

    suspend fun setTradingPlatform(platform: TradingPlatform) {
        writeSetting(AppSettingsFields.TRADING_PLATFORM, AppSettings(tradingPlatform = platform.name))
    }

    /** Tillbaka till förvalet (inget val sparat). */
    suspend fun clearTradingPlatform() {
        writeSetting(AppSettingsFields.TRADING_PLATFORM, AppSettings(tradingPlatform = null))
    }

    /**
     * Vad notiserna om väntande beslut redan sagt (issue #311): dagen för den senaste notisen och
     * nycklarna för det som aviserats. Tom logg om ingen notis visats.
     *
     * **Driftstatus, inte användardata** — samma kategori som [switchPlanEmptiedAtEpochMillis] och
     * medvetet utanför backup-kontraktet (NFR-1): loggen hör till den här enhetens egna notiser.
     * Efter en återställning på en ny telefon kan en notis därför komma en gång till. En
     * återställning på samma telefon lämnar loggen orörd — det som redan sagts här ska inte
     * sägas igen. "Töm databasen" (SET-1) rensar den ([clearDecisionNoticeLog]).
     */
    val decisionNoticeLog: Flow<DecisionNoticeLog> = preferences.map { prefs ->
        DecisionNoticeLog(
            lastNoticeEpochDay = prefs[decisionNoticeLastEpochDayKey],
            notifiedKeys = prefs[decisionNoticeKeysKey] ?: emptySet()
        )
    }

    /** Sparar [log] i **en** skrivning, så dagen och nycklarna aldrig hamnar ur takt med varandra. */
    suspend fun setDecisionNoticeLog(log: DecisionNoticeLog) {
        dataStore.edit { prefs ->
            log.lastNoticeEpochDay?.let { prefs[decisionNoticeLastEpochDayKey] = it }
                ?: prefs.remove(decisionNoticeLastEpochDayKey)
            if (log.notifiedKeys.isEmpty()) {
                prefs.remove(decisionNoticeKeysKey)
            } else {
                prefs[decisionNoticeKeysKey] = log.notifiedKeys
            }
        }
    }

    /**
     * Tömmer loggen — "töm databasen" (SET-1): nycklarna pekar på förslag och byten som inte
     * längre finns, och hade annars tystat samma läge i en portfölj som byggs upp på nytt.
     */
    suspend fun clearDecisionNoticeLog() {
        dataStore.edit { prefs ->
            prefs.remove(decisionNoticeLastEpochDayKey)
            prefs.remove(decisionNoticeKeysKey)
        }
    }

    /**
     * Referensblandningen portföljens avkastning jämförs mot (HEM-10) — tom lista tills
     * bakgrundsjobbet hunnit välja. Valet görs av
     * [se.kodhast.fonder.domain.usecase.IndexBenchmarkSelector] ur källans katalog och sparas
     * här av just det skälet: hade det härletts på nytt vid varje läsning kunde referensen
     * bytas så fort katalogen ändrades, och jämförelsekurvan hade ritats om utan att något
     * hänt i portföljen.
     *
     * **Härledd cache-metadata, inte ett användarval** — samma kategori som
     * [lastPriceSyncEpochMillis]/[fundFilterVocabulary] och därför medvetet utanför
     * backup-kontraktet (NFR-1): går den förlorad väljs samma fonder ut igen ur samma katalog.
     * Den dagen användaren själv får välja referens (issue #102) blir det ett annat, genuint
     * fält som ska in i kontraktet.
     */
    val benchmark: Flow<List<BenchmarkComponentRef>> = preferences.map { prefs ->
        val stored = prefs[benchmarkKey]
            ?.let { runCatching { Json.decodeFromString(ListSerializer(BenchmarkComponentRef.serializer()), it) }.getOrNull() }
        // Bakåtkompatibilitet: issue #96 sparade ett ensamt ISIN. Det läses som en
        // enkomponentsblandning i stället för att kastas — annars hade uppgraderingen tappat
        // referensfonden och tvingat fram en ny källfråga och en full backfill i onödan.
        stored ?: prefs[benchmarkIsinKey]?.let { listOf(BenchmarkComponentRef(isin = it, weight = 1.0)) } ?: emptyList()
    }

    /**
     * ISIN för den referens **användaren själv valt** (HEM-10, issue #102), null om inget val
     * gjorts — då används appens automatiska blandning ([benchmark]).
     *
     * Skilt fält från [benchmark] med flit: annars gick det inte att skilja "användaren valde X"
     * från "appen råkade välja X", och nästa bakgrundsskanning hade kunnat skriva över ett
     * medvetet val. Samma distinktion som SET-3 gör mellan enkätens förslag och den sparade
     * fördelningen.
     *
     * Till skillnad från [benchmark] är det här **genuin användardata** — ett val, inte något
     * härlett — och ingår därför i backup-kontraktet (NFR-1), se
     * [se.kodhast.fonder.data.repository.BackupPayload].
     */
    val chosenBenchmarkIsin: Flow<String?> = settings.map { it.chosenBenchmarkIsin }.distinctUntilChanged()

    suspend fun setChosenBenchmarkIsin(isin: String) {
        writeSetting(AppSettingsFields.CHOSEN_BENCHMARK_ISIN, AppSettings(chosenBenchmarkIsin = isin))
    }

    /** Rensar det egna valet, så appens automatiska referens gäller igen. */
    suspend fun clearChosenBenchmarkIsin() {
        writeSetting(AppSettingsFields.CHOSEN_BENCHMARK_ISIN, AppSettings(chosenBenchmarkIsin = null))
    }

    /**
     * Ersätter alla användarens val med [settings] i **en** skrivning – återställningens väg (SET-6 ersätter, slår inte
     * ihop). Fält som en nyare app lagt till står kvar.
     */
    suspend fun replaceUserSettings(settings: AppSettings) {
        if (userScope.uid.value == null) throw DataError.NotSignedIn
        replaceFields(settings, AppSettingsFields.ALL)
    }

    /**
     * Skriver [fields] ur [value] i sin helhet: i ett befintligt dokument ersätts varje fält ([SharedCollection.replace]),
     * annars skapas dokumentet med bara dem. Bara `merge` (djup) eller `upsert` (också djup merge) hade lämnat kvar
     * nycklar i en nästlad map som inte längre finns – riskprofilens målfördelning. Fält utanför [fields] står kvar.
     */
    private suspend fun replaceFields(value: AppSettings, fields: Set<String>) = store.locked {
        if (store.settings.get(AppSettings.ID) != null) {
            store.settings.replace(value, fields)
        } else {
            store.settings.merge(value, fields.mapTo(mutableSetOf()) { listOf(it) })
        }
    }

    suspend fun setBenchmark(components: List<BenchmarkComponentRef>) {
        dataStore.edit { prefs ->
            prefs[benchmarkKey] = Json.encodeToString(ListSerializer(BenchmarkComponentRef.serializer()), components)
            prefs.remove(benchmarkIsinKey)
        }
    }

    /**
     * Jämförelsens enkla referenser (issue #359) – räntan och Stockholmsbörsen, en fond var, tom tills
     * bakgrundsjobbet valt. Samma sorts **härledda cache** som [benchmark], av samma skäl valda en gång och
     * sparade här, och lika medvetet utanför backup-kontraktet (NFR-1): går de förlorade väljs samma fonder
     * igen ur samma katalog.
     */
    val singleReferences: Flow<Map<IndexBenchmarkSelector.Kind, String>> = preferences.map { prefs ->
        singleReferenceKeys.mapNotNull { (kind, key) -> prefs[key]?.let { kind to it } }.toMap()
    }

    suspend fun setSingleReference(kind: IndexBenchmarkSelector.Kind, isin: String) {
        dataStore.edit { prefs -> prefs[singleReferenceKeys.getValue(kind)] = isin }
    }

    private companion object {
        const val TAG = "PreferencesRepository"
        const val RETIRED_DRIVE_TARGET = "DRIVE"
        val TARGET_AND_DISMISSAL = setOf(AppSettingsFields.TARGET_PORTFOLIO, AppSettingsFields.REBALANCE_DISMISSED_AT_EPOCH_DAY)
    }
}

/**
 * En sparad del av Hems referensblandning (HEM-10): fondens ISIN och dess vikt. Vikterna
 * summerar till 1,0 — se [se.kodhast.fonder.domain.usecase.IndexBenchmarkSelector.Benchmark].
 */
@Serializable
data class BenchmarkComponentRef(val isin: String, val weight: Double)
