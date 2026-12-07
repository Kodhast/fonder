package se.kodhast.fonder.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.datastore.LegacyUserSettings.Companion.ACCOUNT_TYPE
import se.kodhast.fonder.data.datastore.LegacyUserSettings.Companion.CHOSEN_BENCHMARK
import se.kodhast.fonder.data.datastore.LegacyUserSettings.Companion.FUND_SEARCH_CHOICE
import se.kodhast.fonder.data.datastore.LegacyUserSettings.Companion.NOTIFICATIONS_ENABLED
import se.kodhast.fonder.data.datastore.LegacyUserSettings.Companion.RISK_PROFILE
import se.kodhast.fonder.data.datastore.LegacyUserSettings.Companion.SWITCH_WATCH_TTL_DAYS
import se.kodhast.fonder.data.datastore.LegacyUserSettings.Companion.TARGET_PORTFOLIO
import se.kodhast.fonder.data.datastore.LegacyUserSettings.Companion.THEME_MODE
import se.kodhast.fonder.data.datastore.LegacyUserSettings.Companion.TRADING_PLATFORM
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.ThemeMode

/**
 * Valen i DataStore-formatet före ADR-002 – källan för flytten till Firestore (#341 steg D). Fallen är de som
 * `PreferencesRepositoryTest` hade för DataStore-läsningen: samma tolkning ska gälla när valen flyttas.
 */
class LegacyUserSettingsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var legacy: LegacyUserSettings

    @Before
    fun setUp() {
        dataStore = PreferenceDataStoreFactory.create(produceFile = { tempFolder.newFile("legacy.preferences_pb") })
        legacy = LegacyUserSettings(dataStore)
    }

    @Test
    fun `utan sparade val blir det inga val`() = runTest {
        assertEquals(AppSettings(), legacy.read())
    }

    @Test
    fun `varje val lases ur sin nyckel`() = runTest {
        dataStore.edit {
            it[RISK_PROFILE] = """{"targetAllocation":{"3":0.4,"5":0.6}}"""
            it[ACCOUNT_TYPE] = "ISK_KF"
            it[THEME_MODE] = "DARK"
            it[CHOSEN_BENCHMARK] = "SE0000000001"
            it[SWITCH_WATCH_TTL_DAYS] = 60L
            it[TARGET_PORTFOLIO] = """{"weights":[{"fundId":"FOND1","weight":0.7},{"fundId":"FOND2","weight":0.3}]}"""
            it[NOTIFICATIONS_ENABLED] = true
            it[FUND_SEARCH_CHOICE] = "avanza"
            it[TRADING_PLATFORM] = "AVANZA"
        }

        val read = legacy.read()

        assertEquals(mapOf(3 to 0.4, 5 to 0.6), read.riskProfile?.targetAllocation)
        assertEquals(AccountType.ISK_KF, read.accountType)
        assertEquals(ThemeMode.DARK, read.themeMode)
        assertEquals("SE0000000001", read.chosenBenchmarkIsin)
        assertEquals(60L, read.switchWatchTtlDays)
        assertEquals(TargetPortfolio(listOf(TargetWeight("FOND1", 0.7), TargetWeight("FOND2", 0.3))), read.targetPortfolio)
        assertEquals(true, read.notificationsEnabled)
        assertEquals("avanza", read.fundSearchChoice)
        assertEquals("AVANZA", read.tradingPlatform)
    }

    @Test
    fun `en profil i det aldre formatet med bara en risknivå lases`() = runTest {
        dataStore.edit { it[RISK_PROFILE] = """{"targetRiskLevel":4}""" }

        assertEquals(mapOf(4 to 1.0), legacy.read().riskProfile?.effectiveAllocation)
    }

    @Test
    fun `en trasig eller ogiltig malportfolj blir inget mal`() = runTest {
        dataStore.edit { it[TARGET_PORTFOLIO] = """{"weights":[{"fundId":"FOND1","wei""" }
        assertNull(legacy.read().targetPortfolio)

        dataStore.edit { it[TARGET_PORTFOLIO] = "inte json alls" }
        assertNull(legacy.read().targetPortfolio)

        // Summan 0,5 – får aldrig flyttas som ett mål.
        dataStore.edit { it[TARGET_PORTFOLIO] = """{"weights":[{"fundId":"FOND1","weight":0.5}]}""" }
        assertNull(legacy.read().targetPortfolio)
    }

    @Test
    fun `en malportfolj med ett okant falt fran en nyare app lases anda`() = runTest {
        dataStore.edit { it[TARGET_PORTFOLIO] = """{"weights":[{"fundId":"FOND1","weight":1.0,"nytt":true}],"annat":1}""" }

        assertEquals(TargetPortfolio(listOf(TargetWeight("FOND1", 1.0))), legacy.read().targetPortfolio)
    }

    @Test
    fun `okanda namn och trasiga varden blir inget val, rattexterna flyttas som de ar`() = runTest {
        dataStore.edit {
            it[RISK_PROFILE] = "{"
            it[ACCOUNT_TYPE] = "PENSION"
            it[THEME_MODE] = "SEPIA"
            it[FUND_SEARCH_CHOICE] = "nordnet"
            it[TRADING_PLATFORM] = "NORDNET"
            it[SWITCH_WATCH_TTL_DAYS] = 45L
        }

        val read = legacy.read()

        assertNull(read.riskProfile)
        assertNull(read.accountType)
        assertNull(read.themeMode)
        // Texterna och tiden tolkas av PreferencesRepository vid läsning – flytten bevarar det användaren sparat.
        assertEquals("nordnet", read.fundSearchChoice)
        assertEquals("NORDNET", read.tradingPlatform)
        assertEquals(45L, read.switchWatchTtlDays)
    }

    @Test
    fun `en fil som inte gar att lasa ger inga val`() = runTest {
        val failing = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow { throw IOException("trasig fil") }
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = throw IOException("trasig fil")
        }

        assertEquals(AppSettings(), LegacyUserSettings(failing).read())
    }
}
