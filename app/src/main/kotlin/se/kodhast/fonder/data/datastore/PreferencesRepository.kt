package se.kodhast.fonder.data.datastore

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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.BackupRecord
import se.kodhast.fonder.domain.model.BackupTarget
import se.kodhast.fonder.domain.model.DecisionNoticeLog
import se.kodhast.fonder.domain.model.FundFilterVocabulary
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc

@Serializable
enum class ThemeMode { LIGHT, DARK, AUTO }

/** Avkodning av sparade värden som ska tåla ett fält tillagt av en nyare appversion. */
private val lenientJson = Json { ignoreUnknownKeys = true }

/**
 * Single source of truth för app-inställningar (DataStore Preferences).
 * Läser och skriver tema-läget; utökas i takt med att inställningar tillkommer.
 */
@Singleton
class PreferencesRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>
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

    private val themeModeKey = stringPreferencesKey("theme_mode")
    private val lastPriceSyncKey = longPreferencesKey("last_price_sync_epoch_millis")
    private val fundFilterVocabularyKey = stringPreferencesKey("fund_filter_vocabulary")
    private val switchPlanEmptiedAtKey = longPreferencesKey("switch_plan_emptied_at_epoch_millis")
    private val riskProfileKey = stringPreferencesKey("risk_profile")
    private val accountTypeKey = stringPreferencesKey("account_type")
    private val switchWatchTtlDaysKey = longPreferencesKey("switch_watch_ttl_days")
    private val targetPortfolioKey = stringPreferencesKey("target_portfolio")
    private val notificationsEnabledKey = booleanPreferencesKey("notifications_enabled")
    private val fundSearchChoiceKey = stringPreferencesKey("fund_search_choice")
    private val tradingPlatformKey = stringPreferencesKey("trading_platform")
    private val decisionNoticeLastEpochDayKey = longPreferencesKey("decision_notice_last_epoch_day")
    private val decisionNoticeKeysKey = stringSetPreferencesKey("decision_notice_keys")

    /** Issue #96:s ensamma ISIN — läses fortfarande, skrivs aldrig mer. Se [benchmark]. */
    private val benchmarkIsinKey = stringPreferencesKey("benchmark_isin")
    private val benchmarkKey = stringPreferencesKey("benchmark_components")
    private val chosenBenchmarkKey = stringPreferencesKey("chosen_benchmark_isin")

    /** Före HEM-12: bara tidsstämpeln för den dygnsvisa molnbackupen. Läses som reserv, skrivs aldrig mer. Se [lastBackup]. */
    private val legacyLastDriveBackupKey = longPreferencesKey("last_drive_backup_epoch_millis")
    private val lastBackupEpochKey = longPreferencesKey("last_backup_epoch_millis")
    private val lastBackupTargetKey = stringPreferencesKey("last_backup_target")
    private val lastBackupFingerprintKey = stringPreferencesKey("last_backup_fingerprint")
    private val lastBackupTransactionCountKey = intPreferencesKey("last_backup_transaction_count")
    private val driveBackupNeedsAuthKey = booleanPreferencesKey("drive_backup_needs_auth")

    val themeMode: Flow<ThemeMode> = preferences.map { prefs ->
        prefs[themeModeKey]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
            ?: ThemeMode.AUTO
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[themeModeKey] = mode.name }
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
     * Senaste lyckade säkerhetskopia eller återställning på den här enheten (SET-7, HEM-12), null
     * om ingen gjorts. Hem jämför fingeravtrycket med dagens innehåll och påminner vid skillnad.
     *
     * **Enhetsmetadata, inte användardata** — ingår medvetet inte i backup-kontraktet (NFR-1),
     * av samma skäl som [lastPriceSyncEpochMillis]: att återställa "senast säkerhetskopierad" från
     * en annan telefon vore missvisande.
     *
     * Bakåtkompatibilitet: före HEM-12 sparades bara den dygnsvisa molnbackupens tidsstämpel. Den
     * läses som en Drive-kopia utan fingeravtryck — datumet visas, och Hem påminner tills en ny
     * kopia tagits (vilket är rätt: den automatiska kopian finns inte längre).
     */
    val lastBackup: Flow<BackupRecord?> = preferences.map { prefs ->
        prefs[lastBackupEpochKey]?.let { epoch ->
            BackupRecord(
                epochMillis = epoch,
                target = prefs[lastBackupTargetKey]?.let { runCatching { BackupTarget.valueOf(it) }.getOrNull() },
                fingerprint = prefs[lastBackupFingerprintKey],
                transactionCount = prefs[lastBackupTransactionCountKey]
            )
        } ?: prefs[legacyLastDriveBackupKey]?.let { epoch ->
            BackupRecord(epochMillis = epoch, target = BackupTarget.DRIVE, fingerprint = null, transactionCount = null)
        }
    }

    /** Sparar [record] i **en** skrivning, så Hem aldrig ser ett nytt datum med ett gammalt fingeravtryck. */
    suspend fun setLastBackup(record: BackupRecord) {
        dataStore.edit { prefs ->
            prefs[lastBackupEpochKey] = record.epochMillis
            record.target?.let { prefs[lastBackupTargetKey] = it.name } ?: prefs.remove(lastBackupTargetKey)
            record.fingerprint?.let { prefs[lastBackupFingerprintKey] = it } ?: prefs.remove(lastBackupFingerprintKey)
            record.transactionCount?.let { prefs[lastBackupTransactionCountKey] = it }
                ?: prefs.remove(lastBackupTransactionCountKey)
            prefs.remove(legacyLastDriveBackupKey)
        }
    }

    /**
     * Sant när Drive-scopet (`drive.appdata`) inte är beviljat, så Inställningar kan erbjuda
     * knappen som löser det. Sätts när en säkerhetskopiering eller återställning mot Drive
     * stoppats av just det — bara användaren kan lösa saken, i Googles egen ruta.
     * Cache-metadata, utanför backup-kontraktet (samma skäl som ovan).
     */
    val driveBackupNeedsAuth: Flow<Boolean> =
        preferences.map { prefs -> prefs[driveBackupNeedsAuthKey] ?: false }

    suspend fun setDriveBackupNeedsAuth(needsAuth: Boolean) {
        dataStore.edit { it[driveBackupNeedsAuthKey] = needsAuth }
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
    val riskProfile: Flow<RiskProfile?> = preferences.map { prefs ->
        prefs[riskProfileKey]?.let { runCatching { Json.decodeFromString(RiskProfile.serializer(), it) }.getOrNull() }
    }

    suspend fun setRiskProfile(profile: RiskProfile) {
        dataStore.edit { it[riskProfileKey] = Json.encodeToString(RiskProfile.serializer(), profile) }
    }

    /**
     * Användarens målportfölj per fond (issue #306), null om ingen är satt. Genuin användardata,
     * samma kategori som [riskProfile] — ingår i backup-kontraktet (NFR-1), se
     * [se.kodhast.fonder.data.repository.BackupPayload].
     *
     * Ett sparat värde som inte går att avkoda, eller som avkodas men inte är
     * [TargetPortfolio.isValid], läses som "ingen målportfölj" — aldrig ett undantag, aldrig en
     * målportfölj som kalkylatorn räknar fel på. Okända nycklar ignoreras, så ett värde skrivet av
     * en nyare app med ett tillagt fält fortfarande läses.
     */
    val targetPortfolio: Flow<TargetPortfolio?> = preferences.map { prefs ->
        prefs[targetPortfolioKey]
            ?.let { runCatching { lenientJson.decodeFromString(TargetPortfolio.serializer(), it) }.getOrNull() }
            ?.takeIf { it.isValid }
    }

    /** Sparar [portfolio]; en ogiltig målportfölj ([TargetPortfolio.isValid]) sparas aldrig. */
    suspend fun setTargetPortfolio(portfolio: TargetPortfolio) {
        require(portfolio.isValid) { "Ogiltig målportfölj" }
        dataStore.edit { it[targetPortfolioKey] = Json.encodeToString(TargetPortfolio.serializer(), portfolio) }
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
     */
    suspend fun clearTargetPortfolio() {
        dataStore.edit {
            if (targetPortfolioKey !in it) return@edit
            it.remove(targetPortfolioKey)
            it[switchPlanEmptiedAtKey] = System.currentTimeMillis()
        }
    }

    /**
     * Kontotypen fondinnehaven ligger i (SET-4, issue #70), null om inget val gjorts —
     * bytesplanen (HEM-8) ges då aldrig, appen gissar aldrig kontotyp. Genuin användardata,
     * samma kategori som [riskProfile] — ingår i backup-kontraktet (NFR-1), se
     * [se.kodhast.fonder.data.repository.BackupPayload].
     */
    val accountType: Flow<AccountType?> = preferences.map { prefs ->
        prefs[accountTypeKey]?.let { runCatching { AccountType.valueOf(it) }.getOrNull() }
    }

    suspend fun setAccountType(type: AccountType) {
        dataStore.edit { it[accountTypeKey] = type.name }
    }

    /**
     * Hur länge ett pågående byte bevakas efter säljdagen (SET-8, issue #244), som användaren
     * själv valt — null om inget val gjorts. Rått värde, för backupen (NFR-1): ett val som aldrig
     * gjorts ska inte skrivas in i filen som ett val. Appen läser [switchWatchTtlDays].
     */
    val switchWatchTtlDaysSetting: Flow<Long?> = preferences.map { prefs -> prefs[switchWatchTtlDaysKey] }

    /**
     * Bevakningstiden som gäller (SET-8): användarens val om det är en tillåten tid, annars
     * [SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS]. Samma gräns överallt — utgång, likvid på väg
     * (BYT-3), "dag N av X" och hur länge avslutade byten syns (BYT-4).
     */
    val switchWatchTtlDays: Flow<Long> = switchWatchTtlDaysSetting.map(SwitchWatchCalc::sanitizeTtlDays).distinctUntilChanged()

    suspend fun setSwitchWatchTtlDays(days: Long) {
        require(days in SwitchWatchCalc.ALLOWED_WATCH_TTL_DAYS) { "Otillåten bevakningstid: $days" }
        dataStore.edit { it[switchWatchTtlDaysKey] = days }
    }

    /** Tillbaka till standardtiden — återställningens väg när filen saknar ett val (SET-6 ersätter, slår inte ihop). */
    suspend fun clearSwitchWatchTtlDays() {
        dataStore.edit { it.remove(switchWatchTtlDaysKey) }
    }

    /**
     * Användarens val att få notiser om väntande beslut (issue #311), av tills användaren slår
     * på det. Ett **val**, inte driftstatus — ingår därför i backup-kontraktet (NFR-1), se
     * [se.kodhast.fonder.data.repository.BackupPayload]. Värdet säger bara vad användaren valt:
     * om systemet faktiskt tillåter notiser (`POST_NOTIFICATIONS`) avgörs av den som visar dem,
     * så en återställning till en ny telefon kan ge sant här utan att någon notis får visas.
     */
    val notificationsEnabled: Flow<Boolean> = preferences.map { prefs -> prefs[notificationsEnabledKey] ?: false }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[notificationsEnabledKey] = enabled }
    }

    /**
     * Var Fondsök letar, valet "Sök hos" (NAV-3, issue #327) i sin sparade strängform — null om
     * inget val gjorts. Rått värde, för backupen (NFR-1): ett val som aldrig gjorts ska inte skrivas
     * in i filen som ett val. Appen läser [fundSearchChoice].
     */
    val fundSearchChoiceSetting: Flow<String?> = preferences.map { prefs -> prefs[fundSearchChoiceKey] }

    /**
     * Valet "Sök hos" som gäller: användarens senaste val, annars [FundSearchChoice.DEFAULT] (Avanza).
     * Ett sparat värde som inte går att läsa ger också förvalet ([FundSearchChoice.decode]).
     */
    val fundSearchChoice: Flow<FundSearchChoice> =
        fundSearchChoiceSetting.map(FundSearchChoice::decode).distinctUntilChanged()

    suspend fun setFundSearchChoice(choice: FundSearchChoice) {
        dataStore.edit { it[fundSearchChoiceKey] = choice.encoded }
    }

    /** Tillbaka till förvalet — återställningens väg när filen saknar ett val (SET-6 ersätter, slår inte ihop). */
    suspend fun clearFundSearchChoice() {
        dataStore.edit { it.remove(fundSearchChoiceKey) }
    }

    /**
     * Banken användaren handlar hos, valet "Handlar hos" (SET-13, issue #308), i sin sparade form
     * ([TradingPlatform.name]) — null om inget val gjorts. Rått värde, för backupen (NFR-1): ett val som
     * aldrig gjorts ska inte skrivas in i filen som ett val. Appen läser [tradingPlatform].
     */
    val tradingPlatformSetting: Flow<String?> = preferences.map { prefs -> prefs[tradingPlatformKey] }

    /**
     * Banken som gäller: användarens val, annars [TradingPlatform.DEFAULT] (Handelsbanken). Ett sparat värde
     * som inte går att läsa ger också förvalet ([TradingPlatform.decode]).
     */
    val tradingPlatform: Flow<TradingPlatform> =
        tradingPlatformSetting.map(TradingPlatform::decode).distinctUntilChanged()

    suspend fun setTradingPlatform(platform: TradingPlatform) {
        dataStore.edit { it[tradingPlatformKey] = platform.name }
    }

    /** Tillbaka till förvalet — återställningens väg när filen saknar ett val (SET-6 ersätter, slår inte ihop). */
    suspend fun clearTradingPlatform() {
        dataStore.edit { it.remove(tradingPlatformKey) }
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
    val chosenBenchmarkIsin: Flow<String?> = preferences.map { prefs -> prefs[chosenBenchmarkKey] }

    suspend fun setChosenBenchmarkIsin(isin: String) {
        dataStore.edit { it[chosenBenchmarkKey] = isin }
    }

    /** Rensar det egna valet, så appens automatiska referens gäller igen. */
    suspend fun clearChosenBenchmarkIsin() {
        dataStore.edit { it.remove(chosenBenchmarkKey) }
    }

    suspend fun setBenchmark(components: List<BenchmarkComponentRef>) {
        dataStore.edit { prefs ->
            prefs[benchmarkKey] = Json.encodeToString(ListSerializer(BenchmarkComponentRef.serializer()), components)
            prefs.remove(benchmarkIsinKey)
        }
    }
}

/**
 * En sparad del av Hems referensblandning (HEM-10): fondens ISIN och dess vikt. Vikterna
 * summerar till 1,0 — se [se.kodhast.fonder.domain.usecase.IndexBenchmarkSelector.Benchmark].
 */
@Serializable
data class BenchmarkComponentRef(val isin: String, val weight: Double)
