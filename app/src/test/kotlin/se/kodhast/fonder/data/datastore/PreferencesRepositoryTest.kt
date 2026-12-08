package se.kodhast.fonder.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.DecisionNoticeLog
import se.kodhast.fonder.domain.model.DownturnReaction
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.PrimaryGoal
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.RiskProfileAnswers
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.domain.model.TimeHorizon
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc

/**
 * Riskprofilens DataStore-rundtur (SET-3, issue #68) — genuin användardata, till skillnad
 * från övriga [PreferencesRepository]-fält som är ren cache-metadata (se
 * [se.kodhast.fonder.data.repository.BackupPayload]). Ingen instrumenterad
 * DataStore krävs: [PreferenceDataStoreFactory.create] fungerar direkt i ett JVM-enhetstest.
 */
class PreferencesRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var repository: PreferencesRepository

    @Before
    fun setUp() {
        dataStore = PreferenceDataStoreFactory.create(produceFile = { tempFolder.newFile("preferences_test.preferences_pb") })
        repository = PreferencesRepository(dataStore)
    }

    @Test
    fun `riskProfile ar null innan nagon profil sparats`() = runTest {
        assertNull(repository.riskProfile.first())
    }

    @Test
    fun `riskProfile med svar rundturar genom DataStore`() = runTest {
        val profile = RiskProfile(
            targetRiskLevel = 4,
            answers = RiskProfileAnswers(TimeHorizon.SJU_TILL_15_AR, DownturnReaction.GOR_INGET, PrimaryGoal.BALANSERAD)
        )

        repository.setRiskProfile(profile)

        assertEquals(profile, repository.riskProfile.first())
    }

    @Test
    fun `profil satt direkt utan enkat overlever rundturen och blandas inte ihop med ingen profil`() {
        runTest {
            val profile = RiskProfile(targetRiskLevel = 2, answers = null)

            repository.setRiskProfile(profile)

            val loaded = repository.riskProfile.first()
            assertEquals(2, loaded?.targetRiskLevel)
            assertNull(loaded?.answers)
            // Skilt tillstånd från "aldrig satt" — en satt profil utan enkätsvar är fortfarande en satt profil.
            assertEquals(profile, loaded)
        }
    }

    @Test
    fun `en ny sparning ersatter den gamla profilen`() = runTest {
        repository.setRiskProfile(RiskProfile(targetRiskLevel = 2))
        repository.setRiskProfile(RiskProfile(targetRiskLevel = 5, answers = RiskProfileAnswers(TimeHorizon.OVER_15_AR, DownturnReaction.KOPER_MER, PrimaryGoal.MAXIMAL_TILLVAXT)))

        val loaded = repository.riskProfile.first()

        assertEquals(5, loaded?.targetRiskLevel)
    }

    @Test
    fun `en malfordelning rundturar genom DataStore`() = runTest {
        val profile = RiskProfile(
            targetAllocation = mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25),
            answers = RiskProfileAnswers(TimeHorizon.SJU_TILL_15_AR, DownturnReaction.GOR_INGET, PrimaryGoal.BALANSERAD)
        )

        repository.setRiskProfile(profile)

        assertEquals(profile, repository.riskProfile.first())
        assertEquals(mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25), repository.riskProfile.first()?.effectiveAllocation)
    }

    @Test
    fun `en rastext sparad i det gamla SET-3-formatet avkodas till en migrerad fordelning, aldrig till null`() = runTest {
        // Regressionstest för dataförlustbuggen i issue #71: RiskProfile.riskProfile sväljer
        // avkodningsfel tyst (runCatching { … }.getOrNull()) — en profil sparad av #68:s app-
        // version (bara targetRiskLevel, aldrig targetAllocation) måste fortsätta avkodas.
        val riskProfileKey = stringPreferencesKey("risk_profile")
        dataStore.edit { it[riskProfileKey] = """{"targetRiskLevel":4}""" }

        val loaded = repository.riskProfile.first()

        assertEquals(mapOf(4 to 1.0), loaded?.effectiveAllocation)
    }

    // --- Målportfölj per fond (issue #306) ---

    private val target = TargetPortfolio(
        listOf(TargetWeight("FOND1", 0.7), TargetWeight("FOND2", 0.15), TargetWeight("FOND3", 0.15))
    )
    private val targetPortfolioKey = stringPreferencesKey("target_portfolio")

    @Test
    fun `targetPortfolio ar null innan nagot mal sparats`() = runTest {
        assertNull(repository.targetPortfolio.first())
    }

    @Test
    fun `en malportfolj rundturar genom DataStore med vikterna i ordning`() = runTest {
        repository.setTargetPortfolio(target)

        assertEquals(target, repository.targetPortfolio.first())
    }

    @Test
    fun `en ny sparning ersatter den gamla malportfoljen`() = runTest {
        repository.setTargetPortfolio(target)
        val annan = TargetPortfolio(listOf(TargetWeight("FOND4", 1.0)))

        repository.setTargetPortfolio(annan)

        assertEquals(annan, repository.targetPortfolio.first())
    }

    @Test
    fun `en borttagen malportfolj lases som inget mal och nyckeln forsvinner`() = runTest {
        repository.setTargetPortfolio(target)

        repository.clearTargetPortfolio()

        assertNull(repository.targetPortfolio.first())
        assertNull(dataStore.data.first()[targetPortfolioKey])
    }

    @Test
    fun `att ta bort malet gor den inspelade bytesplanen inaktuell`() = runTest {
        // SET-12: med ett mål räknas ingen plan, så den senast inspelade (körning 1 000) fryser – den får
        // inte visas när målet tas bort. Att spara målet rör inte markören (ett pågående byte ur planen visas).
        repository.setSwitchPlanEmptiedAt(1_000)
        repository.setTargetPortfolio(target)
        assertEquals(1_000L, repository.switchPlanEmptiedAtEpochMillis.first())

        val beforeClear = System.currentTimeMillis()
        repository.clearTargetPortfolio()

        assertTrue(repository.switchPlanEmptiedAtEpochMillis.first()!! >= beforeClear)
    }

    @Test
    fun `att ta bort ett mal som inte finns ror inte bytesplanen`() = runTest {
        repository.setSwitchPlanEmptiedAt(1_000)

        repository.clearTargetPortfolio()

        assertEquals(1_000L, repository.switchPlanEmptiedAtEpochMillis.first())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `en ogiltig malportfolj sparas aldrig`() = runTest {
        repository.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("FOND1", 0.5))))
    }

    @Test
    fun `ett trasigt sparat varde lases som inget mal i stallet for att krascha`() = runTest {
        dataStore.edit { it[targetPortfolioKey] = """{"weights":[{"fundId":"FOND1","wei""" }
        assertNull(repository.targetPortfolio.first())

        dataStore.edit { it[targetPortfolioKey] = "inte json alls" }
        assertNull(repository.targetPortfolio.first())
    }

    @Test
    fun `ett lasbart men ogiltigt sparat varde lases som inget mal`() = runTest {
        // Summan 0,5 — kalkylatorn får aldrig räkna på ett mål som inte går att spara.
        dataStore.edit { it[targetPortfolioKey] = """{"weights":[{"fundId":"FOND1","weight":0.5}]}""" }

        assertNull(repository.targetPortfolio.first())
    }

    @Test
    fun `ett varde med ett okant falt fran en nyare app lases anda`() = runTest {
        dataStore.edit {
            it[targetPortfolioKey] = """{"weights":[{"fundId":"FOND1","weight":1.0,"nytt":true}],"annat":1}"""
        }

        assertEquals(TargetPortfolio(listOf(TargetWeight("FOND1", 1.0))), repository.targetPortfolio.first())
    }

    // --- Kontotyp (SET-4, issue #70) ---

    @Test
    fun `accountType ar null innan nagot val gjorts`() = runTest {
        assertNull(repository.accountType.first())
    }

    @Test
    fun `accountType rundturar genom DataStore`() = runTest {
        repository.setAccountType(AccountType.ISK_KF)

        assertEquals(AccountType.ISK_KF, repository.accountType.first())
    }

    @Test
    fun `en ny sparning ersatter den gamla kontotypen`() = runTest {
        repository.setAccountType(AccountType.DEPA_AF)
        repository.setAccountType(AccountType.ISK_KF)

        assertEquals(AccountType.ISK_KF, repository.accountType.first())
    }

    // --- Bevakningstid för pågående byten (SET-8, issue #244) ---

    @Test
    fun `bevakningstiden ar standardtiden innan nagot val gjorts`() = runTest {
        assertNull(repository.switchWatchTtlDaysSetting.first())
        assertEquals(SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS, repository.switchWatchTtlDays.first())
    }

    @Test
    fun `bevakningstiden rundturar och kan nollstallas`() = runTest {
        repository.setSwitchWatchTtlDays(60L)
        assertEquals(60L, repository.switchWatchTtlDays.first())
        assertEquals(60L, repository.switchWatchTtlDaysSetting.first())

        repository.clearSwitchWatchTtlDays()
        assertNull(repository.switchWatchTtlDaysSetting.first())
        assertEquals(SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS, repository.switchWatchTtlDays.first())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `en otillaten bevakningstid sparas aldrig`() = runTest {
        repository.setSwitchWatchTtlDays(45L)
    }

    @Test
    fun `ett okant sparat varde lases som standardtiden`() = runTest {
        // En fil skriven av en nyare version, eller ett trasigt värde, ska inte ge ett godtyckligt fönster.
        dataStore.edit { it[longPreferencesKey("switch_watch_ttl_days")] = 45L }

        assertEquals(SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS, repository.switchWatchTtlDays.first())
    }

    // --- Notiser om väntande beslut (issue #311) ---

    @Test
    fun `notiser ar av innan nagot val gjorts`() = runTest {
        assertFalse(repository.notificationsEnabled.first())
    }

    @Test
    fun `notisvalet rundturar och kan slas av igen`() = runTest {
        repository.setNotificationsEnabled(true)
        assertTrue(repository.notificationsEnabled.first())

        repository.setNotificationsEnabled(false)
        assertFalse(repository.notificationsEnabled.first())
    }

    @Test
    fun `notisloggen ar tom innan nagon notis visats`() = runTest {
        assertEquals(DecisionNoticeLog(), repository.decisionNoticeLog.first())
    }

    @Test
    fun `notisloggen rundturar och en ny sparning ersatter den gamla`() = runTest {
        repository.setDecisionNoticeLog(DecisionNoticeLog(lastNoticeEpochDay = 20_400L, notifiedKeys = setOf("a", "b")))
        assertEquals(DecisionNoticeLog(20_400L, setOf("a", "b")), repository.decisionNoticeLog.first())

        // Ersätter, slår inte ihop: en nyckel som planeraren släppt ska inte ligga kvar.
        repository.setDecisionNoticeLog(DecisionNoticeLog(lastNoticeEpochDay = 20_401L, notifiedKeys = setOf("c")))
        assertEquals(DecisionNoticeLog(20_401L, setOf("c")), repository.decisionNoticeLog.first())

        // Tillbaka till tom — ingen dag och inga nycklar blir kvar.
        repository.setDecisionNoticeLog(DecisionNoticeLog())
        assertEquals(DecisionNoticeLog(), repository.decisionNoticeLog.first())
    }

    @Test
    fun `notisloggen kan tommas utan att rora notisvalet`() = runTest {
        repository.setNotificationsEnabled(true)
        repository.setDecisionNoticeLog(DecisionNoticeLog(lastNoticeEpochDay = 20_400L, notifiedKeys = setOf("a")))

        repository.clearDecisionNoticeLog()

        assertEquals(DecisionNoticeLog(), repository.decisionNoticeLog.first())
        assertTrue(repository.notificationsEnabled.first())
    }

    // --- Valet "Sök hos" i Fondsök (NAV-3, issue #327) ---

    @Test
    fun `Sok hos ar Avanza innan nagot val gjorts`() = runTest {
        assertNull(repository.fundSearchChoiceSetting.first())
        assertEquals(FundSearchChoice.Avanza, repository.fundSearchChoice.first())
    }

    @Test
    fun `Sok hos rundturar for varje val och kan nollstallas`() = runTest {
        listOf(FundSearchChoice.AllCompanies, FundSearchChoice.Company("4711"), FundSearchChoice.Avanza).forEach { choice ->
            repository.setFundSearchChoice(choice)
            assertEquals(choice, repository.fundSearchChoice.first())
            assertEquals(choice.encoded, repository.fundSearchChoiceSetting.first())
        }

        repository.clearFundSearchChoice()
        assertNull(repository.fundSearchChoiceSetting.first())
        assertEquals(FundSearchChoice.Avanza, repository.fundSearchChoice.first())
    }

    @Test
    fun `ett okant sparat Sok hos-varde lases som Avanza`() = runTest {
        // Ett värde från en nyare app eller ett trasigt värde ska ge förvalet, inte ett undantag.
        dataStore.edit { it[stringPreferencesKey("fund_search_choice")] = "nordnet" }

        assertEquals(FundSearchChoice.Avanza, repository.fundSearchChoice.first())
    }

    // --- Handlar hos (SET-13, issue #308) ---

    @Test
    fun `Handlar hos ar Handelsbanken innan nagot val gjorts`() = runTest {
        assertNull(repository.tradingPlatformSetting.first())
        assertEquals(TradingPlatform.HANDELSBANKEN, repository.tradingPlatform.first())
    }

    @Test
    fun `Handlar hos rundturar for varje val och kan nollstallas`() = runTest {
        listOf(TradingPlatform.AVANZA, TradingPlatform.HANDELSBANKEN).forEach { platform ->
            repository.setTradingPlatform(platform)
            assertEquals(platform, repository.tradingPlatform.first())
            assertEquals(platform.name, repository.tradingPlatformSetting.first())
        }

        repository.clearTradingPlatform()
        assertNull(repository.tradingPlatformSetting.first())
        assertEquals(TradingPlatform.HANDELSBANKEN, repository.tradingPlatform.first())
    }

    @Test
    fun `ett okant sparat Handlar hos-varde lases som Handelsbanken`() = runTest {
        dataStore.edit { it[stringPreferencesKey("trading_platform")] = "NORDNET" }

        assertEquals(TradingPlatform.HANDELSBANKEN, repository.tradingPlatform.first())
        // Det råa värdet står kvar – säkerhetskopian skriver det användaren (eller en nyare app) sparat.
        assertEquals("NORDNET", repository.tradingPlatformSetting.first())
    }

    // --- Trasig inställningsfil ---

    @Test
    fun `en korrupt installningsfil ger standardvarden i stallet for ett undantag`() = runTest {
        // Filen ingår i Android Auto Backup och kan komma trunkerad tillbaka vid en
        // återställning. Utan `corruptionHandler` (StorageModule) kastar `data` en
        // CorruptionException in i MainViewModel.themeMode, och eftersom MainActivity håller
        // kvar splash-skärmen tills temat lästs startade appen aldrig igen.
        val corruptFile = tempFolder.newFile("corrupt.preferences_pb")
        corruptFile.writeBytes(byteArrayOf(0x42, 0x00, 0x13, 0x37, 0x7F))
        val corruptStore = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { corruptFile }
        )

        val repo = PreferencesRepository(corruptStore)

        assertEquals(ThemeMode.AUTO, repo.themeMode.first())
        assertNull(repo.riskProfile.first())
        assertNull(repo.accountType.first())
        assertNull(repo.targetPortfolio.first())
        // Och den återställda filen går att skriva till igen.
        repo.setAccountType(AccountType.ISK_KF)
        assertEquals(AccountType.ISK_KF, repo.accountType.first())
    }

    @Test
    fun `ett IO-fel vid lasning ger standardvarden i stallet for att kastas vidare`() = runTest {
        // Sista skyddet: även om filen inte är korrupt kan själva läsningen fela (t.ex. under
        // en pågående återställning). Flödena får aldrig kasta — de samlas i viewModelScope.
        val repo = PreferencesRepository(FailingDataStore())

        assertEquals(ThemeMode.AUTO, repo.themeMode.first())
        assertNull(repo.riskProfile.first())
        assertNull(repo.accountType.first())
        assertNull(repo.targetPortfolio.first())
        assertNull(repo.lastPriceSyncEpochMillis.first())
        assertFalse(repo.notificationsEnabled.first())
        assertEquals(FundSearchChoice.Avanza, repo.fundSearchChoice.first())
        assertEquals(DecisionNoticeLog(), repo.decisionNoticeLog.first())
    }
}

/** DataStore vars läsning alltid felar — se testet ovan. */
private class FailingDataStore : DataStore<Preferences> {
    override val data: Flow<Preferences> = flow { throw IOException("kunde inte läsa inställningarna") }

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = throw IOException("kunde inte skriva inställningarna")
}
