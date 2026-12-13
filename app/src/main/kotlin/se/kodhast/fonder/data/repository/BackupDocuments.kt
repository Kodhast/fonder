package se.kodhast.fonder.data.repository

import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.data.firestore.UserData
import se.kodhast.fonder.domain.model.ThemeMode

/**
 * Säkerhetskopian som Firestore-data och tillbaka (ADR-002, #341): samma gräns, fält för fält – samlingarna som de är
 * och resten av [BackupPayload] som dokumentet `settings/app` ([AppSettings]). Flytten från Room och importen från fil
 * skriver [toUserData] med `UserCollections.write` (steg D); exporten läser tillbaka med [toBackupPayload].
 *
 * Rundturen ger samma payload med två medvetna skillnader, båda som i dag vid en återställning från fil: listorna kommer
 * i dokument-id-ordning, och kandidaternas Room-radid (`SwitchWatchCandidate.id`, `SuggestionCandidate.id`) lagras inte
 * (`SwitchWatchCodec`). `BackupDocumentsTest` håller resten lika.
 */
fun BackupPayload.toUserData(): UserData = UserData(
    funds = funds,
    transactions = transactions,
    switchWatches = switchWatches,
    suggestionRecords = suggestionRecords,
    suggestionDismissals = suggestionDismissals,
    settings = AppSettings(
        riskProfile = riskProfile,
        accountType = accountType,
        themeMode = themeMode,
        chosenBenchmarkIsin = chosenBenchmarkIsin,
        switchWatchTtlDays = switchWatchTtlDays,
        targetPortfolio = targetPortfolio,
        notificationsEnabled = notificationsEnabled,
        fundSearchChoice = fundSearchChoice,
        tradingPlatform = tradingPlatform,
        switchPlanEnabled = switchPlanEnabled,
        rebalanceDismissedAtEpochDay = rebalanceDismissedAtEpochDay,
        keptOutsideTargetFundIds = keptOutsideTargetFundIds
    )
)

/** [UserData] som säkerhetskopia; ett tema som inte är valt (eller okänt, från en nyare app) blir [ThemeMode.AUTO], som i filen. */
fun UserData.toBackupPayload(exportedAtEpochMillis: Long): BackupPayload = BackupPayload(
    exportedAtEpochMillis = exportedAtEpochMillis,
    funds = funds,
    transactions = transactions,
    suggestionRecords = suggestionRecords,
    switchWatches = switchWatches,
    suggestionDismissals = suggestionDismissals,
    riskProfile = settings.riskProfile,
    accountType = settings.accountType,
    themeMode = settings.themeMode ?: ThemeMode.AUTO,
    chosenBenchmarkIsin = settings.chosenBenchmarkIsin,
    switchWatchTtlDays = settings.switchWatchTtlDays,
    targetPortfolio = settings.targetPortfolio,
    notificationsEnabled = settings.notificationsEnabled,
    fundSearchChoice = settings.fundSearchChoice,
    tradingPlatform = settings.tradingPlatform,
    switchPlanEnabled = settings.switchPlanEnabled,
    rebalanceDismissedAtEpochDay = settings.rebalanceDismissedAtEpochDay,
    keptOutsideTargetFundIds = settings.keptOutsideTargetFundIds
)
