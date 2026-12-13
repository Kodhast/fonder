package se.kodhast.fonder.data.firestore

import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.ThemeMode

/**
 * Dokumentet `settings/app` (ADR-002): användarens val, det i säkerhetskopian (`BackupPayload`) som inte är en samling.
 * Samma fält, typer och betydelse som där; `null` = inget val, som i filen.
 *
 * Dokumentet delas av alla val, så en skrivning av ett val skriver de andra som de lästes. Ett enumvärde som den här
 * versionen inte känner till (en nyare app) läses därför som `null` och bevaras i [unknownAccountType] respektive
 * [unknownThemeMode], som skrivs tillbaka oförändrade så länge fältet inte fått ett nytt val. [fundSearchChoice] och
 * [tradingPlatform] lagras redan som text och bevaras som de är.
 *
 * @param themeMode `null` = inget val; appen visar då [ThemeMode.AUTO], som `BackupPayload.themeMode`.
 */
data class AppSettings(
    val riskProfile: RiskProfile? = null,
    val accountType: AccountType? = null,
    val themeMode: ThemeMode? = null,
    val chosenBenchmarkIsin: String? = null,
    val switchWatchTtlDays: Long? = null,
    val targetPortfolio: TargetPortfolio? = null,
    val notificationsEnabled: Boolean = false,
    val fundSearchChoice: String? = null,
    val tradingPlatform: String? = null,
    /** Bytesförslag mot riskprofilen (SET-14, #352) – saknat fält = av, som för en befintlig användare. */
    val switchPlanEnabled: Boolean = false,
    /** Dagen användaren avstod ombalanseringsrådet (ANA-17, #351); `null` = inte avstått. Gäller i 30 dagar. */
    val rebalanceDismissedAtEpochDay: Long? = null,
    /** Innehav utanför målet som användaren behåller (HEM-19, #356): räknas inte som kvar att sälja. Saknat fält = inga. */
    val keptOutsideTargetFundIds: List<String> = emptyList(),
    val unknownAccountType: String? = null,
    val unknownThemeMode: String? = null
) {
    companion object {
        /** Dokumentets enda id i samlingen `settings` (rules: `docId == 'app'`). */
        const val ID = "app"
    }
}
