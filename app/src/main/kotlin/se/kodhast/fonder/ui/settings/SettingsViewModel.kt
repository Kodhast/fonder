package se.kodhast.fonder.ui.settings

import android.app.PendingIntent
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import se.kodhast.fonder.data.common.AppErrors
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.BackupFormatException
import se.kodhast.fonder.data.repository.BackupRepository
import se.kodhast.fonder.data.repository.BackupStatusRepository
import se.kodhast.fonder.data.repository.DriveBackupRepository
import se.kodhast.fonder.data.repository.DriveResult
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.RestoreSummary
import se.kodhast.fonder.data.repository.TradingPlatformSwitch
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.BackupRecord
import se.kodhast.fonder.domain.model.BackupTarget
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc
import se.kodhast.fonder.worker.FundPriceRefreshScheduler
import se.kodhast.ui.common.UiError

/**
 * Utfallet av en export eller återställning (SET-6) — en **händelse** som kvitteras bort, aldrig
 * ett bestående tillstånd (samma lärdom som "databasen tömd", issue #78).
 */
sealed interface BackupMessage {
    data object Exported : BackupMessage
    data class Restored(val summary: RestoreSummary) : BackupMessage

    /** Molnbackupen lyckades (SET-7). */
    data object DriveSaved : BackupMessage

    /** Ingen kopia fanns i Drive att återställa från. */
    data object DriveEmpty : BackupMessage

    /**
     * Exporten, återställningen eller Drive misslyckades — orsaken (`DataError.BackupExportFailed`,
     * `BackupUnsupportedVersion`/`BackupUnreadable` för "nyare app" respektive "trasig fil",
     * `DriveSignedOut`/`DriveFailed`) och texten kommer ur den enda felmappningen (NFR-6), så
     * olika åtgärder för användaren får olika besked.
     */
    data class Failed(val error: UiError) : BackupMessage
}

@Immutable
data class SettingsUiState(
    val themeMode: ThemeMode = ThemeMode.AUTO,
    val databaseCleared: Boolean = false,
    /** Epoch-millisekunder för senaste lyckade kursuppdatering, null om ingen skett än (SET-2, issue #27). */
    val lastPriceSyncEpochMillis: Long? = null,
    /** Kontotypen fondinnehaven ligger i, null om inget val gjorts (SET-4, issue #70) — styr om bytesplanen (HEM-8) ges alls. */
    val accountType: AccountType? = null,
    /** Bevakningstiden för pågående byten (SET-8, issue #244). */
    val switchWatchTtlDays: Long = SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS,
    /** Banken användaren handlar hos (SET-13, issue #308) — köpbarheten för bytesförslagen prövas mot den. */
    val tradingPlatform: TradingPlatform = TradingPlatform.DEFAULT,
    /** Sant medan en export eller återställning pågår — knapparna släcks, se [SettingsViewModel.export] (SET-6, issue #82). */
    val backupInProgress: Boolean = false,
    val backupMessage: BackupMessage? = null,
    /**
     * Namnet på den referens användaren själv valt för Hems indexjämförelse (HEM-10, issue
     * #102), null när appens automatiska blandning gäller. Namnet läses ur metadatacachen —
     * går det inte att slå upp visas ISIN:et, så raden aldrig ser tom ut för ett gjort val.
     */
    val chosenBenchmarkName: String? = null,
    /**
     * Sant när den senast valda fonden inte gick att använda: katalogens träffar saknar ISIN,
     * och utan ISIN kan kursen varken hämtas eller cachas. Raden säger det i stället för att
     * tyst behålla den gamla referensen.
     */
    val benchmarkPickFailed: Boolean = false,
    /** Senaste lyckade säkerhetskopia eller återställning, till Drive eller fil — null om ingen gjorts (SET-7, HEM-12). */
    val lastBackup: BackupRecord? = null,
    /** Sant när Drive-scopet saknas — kortet erbjuder då knappen som löser det (SET-7). */
    val driveBackupNeedsAuth: Boolean = false,
    /**
     * Reglaget Notiser (issue #311): inställningen **och** behörigheten. En återställd backup på en ny
     * telefon (inställningen på, ingen behörighet) visar av, utan att något skrivs.
     */
    val notificationsOn: Boolean = false,
    /** Användaren nekade behörigheten — raden säger hur man tillåter notiser i systemet. */
    val notificationsBlocked: Boolean = false
)

/** Referensvalets del av tillståndet — se [SettingsViewModel.uiState] för varför den combine:as in separat. */
private data class BenchmarkState(val chosenName: String? = null, val pickFailed: Boolean = false)

/** Behörigheten att visa notiser som skärmen senast läste, och om användaren just nekat den (issue #311). */
private data class NotificationPermission(val granted: Boolean = false, val denied: Boolean = false)

/** Backup-delen av tillståndet, hållen för sig så [SettingsViewModel.uiState] kan `combine`:a in den. */
private data class BackupState(
    val inProgress: Boolean = false,
    val message: BackupMessage? = null,
    val lastBackup: BackupRecord? = null,
    val driveNeedsAuth: Boolean = false
)

/** Användarens handlingar på Inställningar, till [SettingsViewModel.onEvent]. */
sealed interface SettingsEvent {
    /** Temat: system, ljust eller mörkt. */
    data class SetThemeMode(val mode: ThemeMode) : SettingsEvent

    /** Fonden som referens för Hems indexjämförelse (HEM-10). */
    data class ChooseBenchmark(val fund: Fund) : SettingsEvent

    /** Rensar det egna referensvalet. */
    data object ClearBenchmark : SettingsEvent

    /** Kontotypen (SET-4). */
    data class SetAccountType(val type: AccountType) : SettingsEvent

    /** Användaren valde bevakningstid för pågående byten (SET-8). */
    data class SetSwitchWatchTtl(val days: Long) : SettingsEvent

    /** Banken användaren handlar hos (SET-13). */
    data class SetTradingPlatform(val platform: TradingPlatform) : SettingsEvent

    /** Tömmer hela databasen (SET-1). */
    data object ClearDatabase : SettingsEvent

    /** Kvitterar "databasen tömd"-meddelandet. */
    data object ClearedMessageDismissed : SettingsEvent

    /** Exporterar säkerhetskopian; [write] skriver JSON:en dit användaren valt (SET-6). */
    data class Export(val write: suspend (String) -> Unit) : SettingsEvent

    /** Återställer från en säkerhetskopia som [read] läser (SET-6). */
    data class Restore(val read: suspend () -> String?) : SettingsEvent

    /** Kvitterar backup-meddelandet. */
    data object BackupMessageDismissed : SettingsEvent

    /** Säkerhetskopierar till Drive nu (SET-7). */
    data class BackupToDrive(val onNeedsAuthorization: (PendingIntent) -> Unit) : SettingsEvent

    /** Återställer från den senaste kopian i Drive (SET-7). */
    data class RestoreFromDrive(val onNeedsAuthorization: (PendingIntent) -> Unit) : SettingsEvent

    /** Användaren har kommit tillbaka från Googles ruta för Drive-tillåtelsen. */
    data object DriveAuthorizationResolved : SettingsEvent

    /** Reglaget Notiser (issue #311). Slås det på har skärmen redan sett till att behörigheten finns. */
    data class SetNotificationsEnabled(val enabled: Boolean) : SettingsEvent

    /** Skärmen läste behörigheten att visa notiser — vid varje återkomst till skärmen och efter systemets fråga. */
    data class NotificationPermissionChecked(val granted: Boolean) : SettingsEvent

    /** Användaren nekade behörigheten i systemets fråga: reglaget slås av och raden säger hur man tillåter. */
    data object NotificationPermissionDenied : SettingsEvent
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val preferences: PreferencesRepository,
    private val transactionRepository: TransactionRepository,
    private val fundPriceRefreshScheduler: FundPriceRefreshScheduler,
    private val backupRepository: BackupRepository,
    private val fundPriceRepository: FundPriceRepository,
    private val fundMetadataRepository: FundMetadataRepository,
    private val driveBackupRepository: DriveBackupRepository,
    private val backupStatusRepository: BackupStatusRepository,
    private val tradingPlatformSwitch: TradingPlatformSwitch
) : ViewModel() {

    private val databaseCleared = MutableStateFlow(false)
    private val backupProgress = MutableStateFlow(BackupState())

    /**
     * "Senaste säkerhetskopia" bor i DataStore och inte i [backupProgress]: Hems påminnelse
     * (HEM-12) läser samma post, och en lokal spegling hade kunnat visa ett annat datum här än
     * det Hem räknar med.
     */
    private val backupState: Flow<BackupState> = combine(
        backupProgress,
        backupStatusRepository.lastBackup,
        preferences.driveBackupNeedsAuth
    ) { progress, lastBackup, needsAuth ->
        progress.copy(lastBackup = lastBackup, driveNeedsAuth = needsAuth)
    }
    private var backupJob: Job? = null
    private val benchmarkPickFailed = MutableStateFlow(false)
    private val notificationPermission = MutableStateFlow(NotificationPermission())

    /**
     * Egen gren, inte en sjätte flöde i combinen nedan: `combine` tar högst fem, och
     * referensvalet har ingenting med tema, backup eller kontotyp att göra — det ska inte kunna
     * räkna om resten av inställningarna bara för att ett namn slogs upp.
     */
    private val benchmarkState: Flow<BenchmarkState> =
        combine(preferences.chosenBenchmarkIsin, benchmarkPickFailed) { isin, failed ->
            BenchmarkState(
                chosenName = isin?.let { fundMetadataRepository.cachedMetadataFor(listOf(it))[it]?.name ?: it },
                pickFailed = failed
            )
        }

    val uiState: StateFlow<SettingsUiState> =
        combine(
            preferences.themeMode,
            databaseCleared,
            preferences.lastPriceSyncEpochMillis,
            preferences.accountType,
            backupState
        ) { themeMode, cleared, lastSync, accountType, backup ->
            SettingsUiState(
                themeMode = themeMode,
                databaseCleared = cleared,
                lastPriceSyncEpochMillis = lastSync,
                accountType = accountType,
                backupInProgress = backup.inProgress,
                backupMessage = backup.message,
                lastBackup = backup.lastBackup,
                driveBackupNeedsAuth = backup.driveNeedsAuth
            )
        }.combine(combine(preferences.switchWatchTtlDays, preferences.tradingPlatform, ::Pair)) { state, (ttlDays, platform) ->
            state.copy(switchWatchTtlDays = ttlDays, tradingPlatform = platform)
        }.combine(benchmarkState) { state, benchmark ->
            state.copy(
                chosenBenchmarkName = benchmark.chosenName,
                benchmarkPickFailed = benchmark.pickFailed
            )
        }.combine(combine(preferences.notificationsEnabled, notificationPermission, ::Pair)) { state, (enabled, permission) ->
            state.copy(
                notificationsOn = enabled && permission.granted,
                notificationsBlocked = permission.denied && !permission.granted
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = SettingsUiState()
        )

    fun onEvent(event: SettingsEvent) {
        when (event) {
            is SettingsEvent.SetThemeMode -> setThemeMode(event.mode)
            is SettingsEvent.ChooseBenchmark -> chooseBenchmark(event.fund)
            SettingsEvent.ClearBenchmark -> clearBenchmark()
            is SettingsEvent.SetAccountType -> setAccountType(event.type)
            is SettingsEvent.SetSwitchWatchTtl -> setSwitchWatchTtl(event.days)
            is SettingsEvent.SetTradingPlatform -> setTradingPlatform(event.platform)
            SettingsEvent.ClearDatabase -> clearDatabase()
            SettingsEvent.ClearedMessageDismissed -> onClearedMessageDismissed()
            is SettingsEvent.Export -> export(event.write)
            is SettingsEvent.Restore -> restore(event.read)
            SettingsEvent.BackupMessageDismissed -> onBackupMessageDismissed()
            is SettingsEvent.BackupToDrive -> backupToDrive(event.onNeedsAuthorization)
            is SettingsEvent.RestoreFromDrive -> restoreFromDrive(event.onNeedsAuthorization)
            SettingsEvent.DriveAuthorizationResolved -> onDriveAuthorizationResolved()
            is SettingsEvent.SetNotificationsEnabled -> setNotificationsEnabled(event.enabled)
            is SettingsEvent.NotificationPermissionChecked -> onNotificationPermissionChecked(event.granted)
            SettingsEvent.NotificationPermissionDenied -> onNotificationPermissionDenied()
        }
    }

    /**
     * Sparar reglaget Notiser (issue #311). Systemets fråga om behörighet ställs av skärmen innan
     * reglaget slås på — aldrig härifrån och aldrig vid appstart.
     */
    private fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setNotificationsEnabled(enabled) }
    }

    private fun onNotificationPermissionChecked(granted: Boolean) {
        notificationPermission.update { NotificationPermission(granted = granted, denied = it.denied && !granted) }
    }

    /** Nekad behörighet: inställningen slås av, så bakgrundskörningen inte försöker, och raden säger varför. */
    private fun onNotificationPermissionDenied() {
        notificationPermission.update { NotificationPermission(granted = false, denied = true) }
        viewModelScope.launch { preferences.setNotificationsEnabled(false) }
    }

    private fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { preferences.setThemeMode(mode) }
    }

    /**
     * Sparar [fund] som referens för Hems indexjämförelse (HEM-10, issue #102). Katalogens
     * träffar saknar ISIN, så det slås upp när det behövs — hela jämförelsekedjan är
     * ISIN-nycklad, från kurscachen till skuggportföljen.
     *
     * Går ISIN:et inte att slå upp **sparas ingenting** och raden säger varför: ett sparat
     * fond-id som inget annat lager kan använda hade gett ett val som såg gjort ut men aldrig
     * gav en kurva.
     *
     * Ett sparat val startar en skanning direkt, samma princip som en ändrad riskprofil gör för
     * bytesplanen (issue #88) — annars hade den valda fondens historik dröjt till nästa
     * backstop, alltså upp till ett halvt dygn.
     */
    private var benchmarkJob: Job? = null

    private fun chooseBenchmark(fund: Fund) {
        // Ett nytt val avbryter ett pågående: ETF-uppslaget går över nätet och fick annars skriva över ett senare val.
        benchmarkJob?.cancel()
        benchmarkJob = viewModelScope.launch {
            val isin = fund.isin ?: fundPriceRepository.lookupIsin(fund.fundId)
            if (isin == null) {
                benchmarkPickFailed.value = true
                return@launch
            }
            benchmarkPickFailed.value = false
            // En ETF som inte bevakas finns inte i metadatacachen, och namnet läses bara därifrån: slå upp den
            // innan valet sparas, annars visas valet med sitt ISIN.
            // Uppslaget är bara för namnet: går det fel sparas valet ändå.
            suspendRunCatching {
                if (fund.instrumentType == InstrumentType.ETF && fundMetadataRepository.cachedMetadataFor(listOf(isin)).isEmpty()) {
                    fundMetadataRepository.cacheEtfFacts(isin)
                }
            }
            preferences.setChosenBenchmarkIsin(isin)
            fundPriceRefreshScheduler.triggerBenchmarkScan()
        }
    }

    /** Rensar det egna valet — appens automatiska referens (issue #101) gäller då igen. */
    private fun clearBenchmark() {
        benchmarkJob?.cancel()
        benchmarkJob = viewModelScope.launch {
            benchmarkPickFailed.value = false
            preferences.clearChosenBenchmarkIsin()
            fundPriceRefreshScheduler.triggerBenchmarkScan()
        }
    }

    /**
     * Sparar kontotypen (SET-4) och, vid byte **till** ISK/KF, ber om en omräkning av
     * bytesplanen (HEM-8, issue #88): SET-4-gaten gör att ingen plan alls ges i depå/AF, så
     * det är först i och med bytet hit som en plan kan finnas — utan triggern dröjer den till
     * nästa backstop, upp till 12 timmar bort.
     *
     * Bara vid faktiskt byte: att välja samma kontotyp igen ska inte kosta en skanning. Byte
     * *till* depå/AF triggar ingenting alls — där ges ingen plan att räkna om.
     */
    private fun setAccountType(type: AccountType) {
        viewModelScope.launch {
            // En läsning som kastar i stället för att vänta för evigt; går valen inte att läsa eller spara (spärren,
            // rules) sparas inget, och orsaken visas på ett ställe (spärrens banderoll).
            suspendRunCatching {
                val previous = preferences.currentAccountType()
                preferences.setAccountType(type)
                if (type == AccountType.ISK_KF && previous != AccountType.ISK_KF) {
                    fundPriceRefreshScheduler.triggerSwitchPlanScan()
                }
            }
        }
    }

    /**
     * Sparar bevakningstiden (SET-8) och, vid ett faktiskt byte, begär en omräkning: bakgrundskörningen
     * stänger då öppna byten som passerat den nya tiden och räknar om likviden på väg (BYT-3) — annars
     * hade Beslut och planen visat olika gränser tills nästa schemalagda körning.
     */
    private fun setSwitchWatchTtl(days: Long) {
        if (days !in SwitchWatchCalc.ALLOWED_WATCH_TTL_DAYS) return
        viewModelScope.launch {
            // Som setAccountType: en läsning som kastar, och inget sparat om valen inte går att läsa eller skriva.
            suspendRunCatching {
                if (preferences.currentSwitchWatchTtlDays() == days) return@suspendRunCatching
                preferences.setSwitchWatchTtlDays(days)
                fundPriceRefreshScheduler.triggerSwitchPlanScan()
            }
        }
    }

    /**
     * Sparar banken (SET-13, issue #308) och, vid ett faktiskt byte, gör sparade jämförelser mot billigare
     * alternativ inaktuella — de prövades mot den gamla bankens utbud — och begär en omräkning av bytesplanen
     * (HEM-8), vars kandidater också prövas mot banken. Samma bank igen kostar ingenting, men valet sparas
     * ändå: ett uttryckligt val av förvalet ska stå kvar om förvalet en dag ändras.
     *
     * Bankvalet och tömningen görs under [TradingPlatformSwitch]s lås, så att ingen jämförelse mot den gamla
     * banken hinner sparas efter tömningen. Stegen körs [NonCancellable]: lämnar användaren skärmen mitt i får
     * banken inte stå sparad utan att bytesplanen räknas om.
     */
    private fun setTradingPlatform(platform: TradingPlatform) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                if (tradingPlatformSwitch.switchTo(platform)) fundPriceRefreshScheduler.triggerSwitchPlanScan()
            }
        }
    }

    /**
     * Tömmer hela databasen (fonder, transaktioner, cachade kurser) — irreversibelt, se SET-1.
     * Tom-markören för bytesplanen (HEM-8) nollställs med: den pekar på en körning som inte
     * längre finns, och hade annars dolt den första planen efter en nystart tills nästa tomma körning.
     * Loggen över visade notiser (issue #311) töms av samma skäl: nycklarna pekar på förslag och
     * byten som inte längre finns. Notisvalet är en inställning, inte data, och står kvar.
     */
    private fun clearDatabase() {
        viewModelScope.launch {
            transactionRepository.clearAll()
            preferences.clearSwitchPlanEmptiedAt()
            preferences.clearDecisionNoticeLog()
            databaseCleared.update { true }
        }
    }

    /**
     * Kvitterar "databasen tömd"-meddelandet. Tömningen är en **händelse**, inte ett
     * tillstånd: utan kvittering låg flaggan kvar sann för ViewModel:ens livstid, och eftersom
     * uiState är `WhileSubscribed` kom meddelandet tillbaka vid varje rotation och vid varje
     * återbesök i Inställningar efter fem sekunder (issue #78).
     */
    private fun onClearedMessageDismissed() {
        databaseCleared.update { false }
    }

    /**
     * Exporterar hela backup-kontraktet och lämnar JSON:en till [write], som skriver den dit
     * användaren valt (SET-6). Filen och `Uri`:n hör hemma i skärmen — ViewModel:en känner bara
     * till strängen, precis som [se.kodhast.fonder.data.repository.BackupRepository] gör.
     *
     * Misslyckas [write] (I/O-fel, användaren valde en plats appen inte får skriva till) räknas
     * det som ett misslyckat export, inte som ett tyst lyckat.
     */
    private fun export(write: suspend (String) -> Unit) {
        if (backupJob?.isActive == true) return
        backupJob = viewModelScope.launch {
            backupProgress.update { it.copy(inProgress = true, message = null) }
            val result = backupRepository.export().mapCatching { json ->
                write(json)
                json
            }
            result.onSuccess { json -> recordBackup(json, BackupTarget.FILE) }
            backupProgress.update {
                it.copy(
                    inProgress = false,
                    message = if (result.isSuccess) BackupMessage.Exported else exportFailed()
                )
            }
        }
    }

    /**
     * Läser en säkerhetskopia via [read] och **ersätter** kontraktets data med den (SET-6).
     * [read] ger null när filen inte gick att läsa alls — samma utfall som en trasig fil.
     *
     * Spärrad mot dubbeltryck av samma skäl som importflödena (issue #75): en återställning ger
     * ingen synlig återkoppling förrän den är klar, och två samtidiga skulle skriva samma rader
     * två gånger.
     */
    private fun restore(read: suspend () -> String?) {
        if (backupJob?.isActive == true) return
        backupJob = viewModelScope.launch {
            backupProgress.update { it.copy(inProgress = true, message = null) }
            val json = runCatching { read() }.getOrNull()
            val message = if (json == null) {
                BackupMessage.Failed(AppErrors.map(DataError.BackupUnreadable))
            } else {
                restoreMessage(json, BackupTarget.FILE)
            }
            backupProgress.update { it.copy(inProgress = false, message = message) }
        }
    }

    /**
     * Återställer [json] och — när det lyckas — antecknar att enhetens data nu är lika med en
     * kopia på [target], så Hem inte påminner om en ändring som bara är återställningen själv
     * (HEM-12). Delad av fil- och Drive-återställningen.
     */
    private suspend fun restoreMessage(json: String, target: BackupTarget): BackupMessage = backupRepository.restore(json).fold(
        onSuccess = {
            recordBackup(json, target)
            BackupMessage.Restored(it)
        },
        onFailure = { error ->
            // Bara formatfelen skiljer "nyare app" från "trasig fil"; allt annat är en fil som
            // inte gick att läsa.
            BackupMessage.Failed(AppErrors.map(if (error is BackupFormatException) error else DataError.BackupUnreadable))
        }
    )

    /**
     * Antecknar en lyckad kopia (SET-7, HEM-12) ur exakt den sträng som skrevs eller lästes. Ett fel här får inte göra den lyckade kopian
     * till ett misslyckande i användarens ögon — värsta utfallet är att Hem påminner en gång för
     * mycket.
     */
    private suspend fun recordBackup(json: String, target: BackupTarget) {
        runCatching { backupStatusRepository.recordBackup(json, target) }
    }

    /** Kvitterar backup-meddelandet — en händelse, inte ett tillstånd (samma princip som [onClearedMessageDismissed]). */
    private fun onBackupMessageDismissed() {
        backupProgress.update { it.copy(message = null) }
    }

    /**
     * Säkerhetskopierar till Drive nu (SET-7) — det enda sättet, det finns ingen automatisk
     * körning (HEM-12). Kör i förgrunden så användaren får ett kvitto direkt.
     *
     * [onNeedsAuthorization] får den `PendingIntent` som måste startas från aktiviteten när
     * `drive.appdata` inte är beviljat. Den vägen kan inte gå via tillståndet: en `PendingIntent`
     * är en engångsåtgärd, inte något som ska ligga kvar och kunna spelas upp vid rotation.
     */
    private fun backupToDrive(onNeedsAuthorization: (PendingIntent) -> Unit) {
        if (backupJob?.isActive == true) return
        backupJob = viewModelScope.launch {
            backupProgress.update { it.copy(inProgress = true, message = null) }
            val message = backupRepository.export().fold(
                onSuccess = { json ->
                    val upload = driveBackupRepository.upload(json)
                    if (upload is DriveResult.Success) recordBackup(json, BackupTarget.DRIVE)
                    driveMessage(upload, onNeedsAuthorization)
                },
                onFailure = { exportFailed() }
            )
            backupProgress.update { it.copy(inProgress = false, message = message) }
        }
    }

    /**
     * Återställer från den senaste kopian i Drive (SET-7). **Ersätter** data, precis som
     * filåterställningen — anropas därför bara bakom samma bekräftelsedialog.
     */
    private fun restoreFromDrive(onNeedsAuthorization: (PendingIntent) -> Unit) {
        if (backupJob?.isActive == true) return
        backupJob = viewModelScope.launch {
            backupProgress.update { it.copy(inProgress = true, message = null) }
            val download = driveBackupRepository.downloadLatest()
            val message = if (download is DriveResult.Success) {
                restoreMessage(download.value, BackupTarget.DRIVE)
            } else {
                driveMessage(download, onNeedsAuthorization)
            }
            backupProgress.update { it.copy(inProgress = false, message = message) }
        }
    }

    /**
     * Översätter ett [DriveResult] till ett meddelande, och lämnar ifrån sig
     * auktoriseringsintentet på vägen. `NeedsAuthorization` ger **inget** felmeddelande —
     * användaren möts av Googles ruta i stället, och en röd rad bakom den vore förvirrande.
     */
    private suspend fun driveMessage(
        result: DriveResult<*>,
        onNeedsAuthorization: (PendingIntent) -> Unit
    ): BackupMessage? = when (result) {
        is DriveResult.Success -> BackupMessage.DriveSaved

        DriveResult.NoBackupFound -> BackupMessage.DriveEmpty

        // Ingen inloggad och ett fel från Drive är olika åtgärder — orsaken skiljer dem (NFR-6).
        DriveResult.NoAccount, is DriveResult.Error -> BackupMessage.Failed(AppErrors.map(DataError.of(result) ?: DataError.DriveFailed))

        is DriveResult.NeedsAuthorization -> {
            preferences.setDriveBackupNeedsAuth(true)
            onNeedsAuthorization(result.pendingIntent)
            null
        }
    }

    /**
     * Kvitterar att Drive-auktoriseringen är löst. Anropas när användaren kommit tillbaka från
     * Googles ruta — utfallet där rapporteras inte tillförlitligt, så flaggan rensas och nästa
     * körning får avgöra. Ett kvarliggande "behöver tillåtelse" efter ett beviljande vore värre
     * än ett som dyker upp igen.
     */
    private fun onDriveAuthorizationResolved() {
        viewModelScope.launch { preferences.setDriveBackupNeedsAuth(false) }
    }

    /** Exporten gick inte att skapa eller skriva — samma besked oavsett orsak (SET-6). */
    private fun exportFailed(): BackupMessage = BackupMessage.Failed(AppErrors.map(DataError.BackupExportFailed))
}
