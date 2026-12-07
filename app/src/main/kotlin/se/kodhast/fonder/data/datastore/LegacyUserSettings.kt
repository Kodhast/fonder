package se.kodhast.fonder.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.ThemeMode

/** Avkodning av sparade värden som ska tåla ett fält tillagt av en nyare appversion. */
private val lenientJson = Json { ignoreUnknownKeys = true }

/**
 * Användarens val som de låg i DataStore före ADR-002 – källan för flytten till Firestore (#341 steg D), som skriver
 * dem till `settings/app` tillsammans med Room-tabellerna. Bara läsning: appen läser och skriver valen i Firestore
 * ([PreferencesRepository]), och nycklarna lämnas orörda tills Room-tabellerna tas bort (steg F).
 *
 * Samma tolkning som DataStore-läsningen hade: ett värde som inte går att avkoda är inget val, och en målportfölj som
 * inte är giltig är ingen målportfölj.
 */
@Singleton
class LegacyUserSettings @Inject constructor(
    private val dataStore: DataStore<Preferences>
) {
    suspend fun read(): AppSettings {
        val prefs = dataStore.data.catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }.first()
        return AppSettings(
            riskProfile = prefs[RISK_PROFILE]?.let { runCatching { Json.decodeFromString(RiskProfile.serializer(), it) }.getOrNull() },
            accountType = prefs[ACCOUNT_TYPE]?.let { runCatching { AccountType.valueOf(it) }.getOrNull() },
            themeMode = prefs[THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() },
            chosenBenchmarkIsin = prefs[CHOSEN_BENCHMARK],
            switchWatchTtlDays = prefs[SWITCH_WATCH_TTL_DAYS],
            targetPortfolio = prefs[TARGET_PORTFOLIO]
                ?.let { runCatching { lenientJson.decodeFromString(TargetPortfolio.serializer(), it) }.getOrNull() }
                ?.takeIf { it.isValid },
            notificationsEnabled = prefs[NOTIFICATIONS_ENABLED] ?: false,
            fundSearchChoice = prefs[FUND_SEARCH_CHOICE],
            tradingPlatform = prefs[TRADING_PLATFORM]
        )
    }

    /** Nycklarna som `PreferencesRepository` använde före ADR-002. */
    internal companion object {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val RISK_PROFILE = stringPreferencesKey("risk_profile")
        val ACCOUNT_TYPE = stringPreferencesKey("account_type")
        val SWITCH_WATCH_TTL_DAYS = longPreferencesKey("switch_watch_ttl_days")
        val TARGET_PORTFOLIO = stringPreferencesKey("target_portfolio")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val FUND_SEARCH_CHOICE = stringPreferencesKey("fund_search_choice")
        val TRADING_PLATFORM = stringPreferencesKey("trading_platform")
        val CHOSEN_BENCHMARK = stringPreferencesKey("chosen_benchmark_isin")
    }
}
