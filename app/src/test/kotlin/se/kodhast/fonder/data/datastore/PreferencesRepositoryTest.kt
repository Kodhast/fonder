package se.kodhast.fonder.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.db.data.DataError
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.data.firestore.AppSettingsFields
import se.kodhast.fonder.data.firestore.FonderDb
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
import se.kodhast.fonder.testing.SilentAndroidLog
import se.kodhast.fonder.testing.TestFonderData
import se.kodhast.fonder.testing.testPreferences

/**
 * Riskprofilens DataStore-rundtur (SET-3, issue #68) — genuin användardata, till skillnad
 * från övriga [PreferencesRepository]-fält som är ren cache-metadata (se
 * [se.kodhast.fonder.data.repository.BackupPayload]). Ingen instrumenterad
 * DataStore krävs: [PreferenceDataStoreFactory.create] fungerar direkt i ett JVM-enhetstest.
 */
class PreferencesRepositoryTest {

    @get:Rule
    val log = SilentAndroidLog()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var repository: PreferencesRepository
    private val data = TestFonderData()

    @Before
    fun setUp() {
        dataStore = PreferenceDataStoreFactory.create(produceFile = { tempFolder.newFile("preferences_test.preferences_pb") })
        repository = testPreferences(dataStore, data)
    }

    /** Skriver `settings/app` som det ligger i Firestore – t.ex. skrivet av en äldre eller nyare app. */
    private val settingsPath get() = "users/${data.userScope.uid.value}/${FonderDb.SETTINGS.name}"

    private fun storeSettings(doc: Map<String, Any?>) {
        data.collections.store.set(settingsPath, AppSettings.ID, doc, merge = false)
    }

    private fun storedSettings(): Map<String, Any?>? = data.collections.store.documents.value[settingsPath]?.get(AppSettings.ID)

    @Test
    fun `bevakningstiden som en lasning infor en skrivning - valet, forvalet och ett otillatet varde`() = runTest {
        assertEquals(SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS, repository.currentSwitchWatchTtlDays())

        repository.setSwitchWatchTtlDays(60)
        assertEquals(60L, repository.currentSwitchWatchTtlDays())

        storeSettings(mapOf(AppSettingsFields.SWITCH_WATCH_TTL_DAYS to 5L))
        assertEquals(SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS, repository.currentSwitchWatchTtlDays())
    }

    @Test
    fun `bevakningstiden kastar i stallet for att vanta nar lyssnaren stangts eller ingen ar inloggad`() = runTest {
        data.tripBrake()
        assertEquals(DataError.TooManyCalls, runCatching { repository.currentSwitchWatchTtlDays() }.exceptionOrNull())

        data.brake.reset()
        data.userScope.uid.value = null
        assertEquals(DataError.NotSignedIn, runCatching { repository.currentSwitchWatchTtlDays() }.exceptionOrNull())
    }

    @Test
    fun `flyttens markor ar enhetens och borjar tom`() = runTest {
        assertNull(repository.roomMigrationUid())

        repository.setRoomMigrationUid("uid-a")

        assertEquals("uid-a", repository.roomMigrationUid())
        // Användarens val i Firestore rörs inte: markören hör till telefonen, inte kontot eller säkerhetskopian.
        assertNull(storedSettings())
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
    fun `en ny malfordelning ersatter den gamla helt, ocksa nivaer som inte langre finns`() = runTest {
        // Firestore slår ihop nästlade maps vid merge: nivå 3 fick inte stå kvar bredvid den nya nivå 5.
        storeSettings(mapOf("riskProfile" to mapOf("targetAllocation" to mapOf("3" to 1.0), "nytt" to 1L), "themeMode" to "DARK", "annat" to "x"))

        repository.setRiskProfile(RiskProfile(targetAllocation = mapOf(5 to 1.0)))

        assertEquals(mapOf(5 to 1.0), repository.riskProfile.first()?.targetAllocation)
        // Andra fält, också ett som den här versionen inte känner, står kvar.
        assertEquals(ThemeMode.DARK, repository.themeMode.first())
        assertEquals("x", storedSettings()?.get("annat"))
    }

    @Test
    fun `stangs lyssnaren innan valen visats far temat forvalet men formularens val inget varde`() = runTest {
        // Temat vid start väntar inte; en riskprofil som inte gått att läsa får aldrig se ut som "ingen profil" i ett
        // formulär som sedan sparas. Lyssnarna på testets schemaläggare, så att lyssnarens nya försök inte väntar på riktigt.
        val local = TestFonderData(appScope = backgroundScope)
        local.storeSettings(AppSettings(riskProfile = RiskProfile(targetAllocation = mapOf(3 to 1.0)), themeMode = ThemeMode.DARK))
        local.tripBrake()
        val repository = local.preferences(dataStore)

        assertEquals(ThemeMode.AUTO, repository.themeMode.first())
        assertNull(withTimeoutOrNull(5_000) { repository.riskProfile.first() })
        assertNull(withTimeoutOrNull(5_000) { repository.targetPortfolio.first() })
    }

    @Test
    fun `en aterstallning ersatter valen i sin helhet`() = runTest {
        repository.setRiskProfile(RiskProfile(targetAllocation = mapOf(3 to 0.5, 4 to 0.5)))
        repository.setThemeMode(ThemeMode.DARK)

        repository.replaceUserSettings(AppSettings(riskProfile = RiskProfile(targetAllocation = mapOf(6 to 1.0))))

        assertEquals(mapOf(6 to 1.0), repository.riskProfile.first()?.targetAllocation)
        assertEquals(ThemeMode.AUTO, repository.themeMode.first())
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
    fun `en profil i det gamla SET-3-formatet avkodas till en migrerad fordelning, aldrig till null`() = runTest {
        // Regressionstest för dataförlustbuggen i issue #71: en profil sparad av #68:s appversion (bara
        // targetRiskLevel, aldrig targetAllocation) måste fortsätta avkodas – också i settings/app (ADR-002).
        // DataStore-formatet täcks av LegacyUserSettingsTest.
        storeSettings(mapOf("riskProfile" to mapOf("targetRiskLevel" to 4L)))

        val loaded = repository.riskProfile.first()

        assertEquals(mapOf(4 to 1.0), loaded?.effectiveAllocation)
    }

    // --- Målportfölj per fond (issue #306) ---

    private val target = TargetPortfolio(
        listOf(TargetWeight("FOND1", 0.7), TargetWeight("FOND2", 0.15), TargetWeight("FOND3", 0.15))
    )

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
    fun `en borttagen malportfolj lases som inget mal och faltet tomms`() = runTest {
        repository.setTargetPortfolio(target)

        repository.clearTargetPortfolio()

        assertNull(repository.targetPortfolio.first())
        assertNull(storedSettings()?.get("targetPortfolio"))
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
        storeSettings(mapOf("targetPortfolio" to "inte ett objekt"))
        assertNull(repository.targetPortfolio.first())

        storeSettings(mapOf("targetPortfolio" to 42L))
        assertNull(repository.targetPortfolio.first())
    }

    @Test
    fun `ett lasbart men ogiltigt sparat varde lases som inget mal`() = runTest {
        // Summan 0,5 — kalkylatorn får aldrig räkna på ett mål som inte går att spara.
        storeSettings(mapOf("targetPortfolio" to mapOf("weights" to listOf(mapOf("fundId" to "FOND1", "weight" to 0.5)))))

        assertNull(repository.targetPortfolio.first())
    }

    @Test
    fun `ett varde med ett okant falt fran en nyare app lases anda`() = runTest {
        storeSettings(mapOf("targetPortfolio" to mapOf("weights" to listOf(mapOf("fundId" to "FOND1", "weight" to 1.0, "nytt" to true)), "annat" to 1L)))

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
        storeSettings(mapOf("switchWatchTtlDays" to 45L))

        assertEquals(SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS, repository.switchWatchTtlDays.first())
    }

    // --- Bytesförslag mot riskprofilen (SET-14, issue #352) ---

    @Test
    fun `bytesforslagen ar av innan nagot val gjorts`() = runTest {
        assertFalse(repository.switchPlanEnabled.first())
    }

    @Test
    fun `reglaget sparas av och pa utan att rora markoren for planen`() = runTest {
        // Med reglaget av döljs planen av sig själv; ett pågående byte ur den (BYT-1) ska stå kvar (#352).
        repository.setSwitchPlanEmptiedAt(1_000L)
        repository.setSwitchPlanEnabled(true)
        assertTrue(repository.switchPlanEnabled.first())

        repository.setSwitchPlanEnabled(false)
        assertFalse(repository.switchPlanEnabled.first())
        assertEquals(1_000L, repository.switchPlanEmptiedAtEpochMillis.first())
    }

    // --- Avstått ombalanseringsråd (ANA-17, issue #351) ---

    @Test
    fun `ombalanseringsradet ar inte avstatt innan nagot val gjorts`() = runTest {
        assertNull(repository.rebalanceDismissedAtEpochDay.first())
    }

    @Test
    fun `avstatt ombalanseringsrad nollstalls nar malet andras eller tas bort`() = runTest {
        repository.setTargetPortfolio(target)
        repository.setRebalanceDismissedAtEpochDay(20_790L)
        assertEquals(20_790L, repository.rebalanceDismissedAtEpochDay.first())

        // Samma mål sparat igen (Spara utan ändring): överhoppningen gäller fortfarande.
        repository.setTargetPortfolio(target)
        assertEquals(20_790L, repository.rebalanceDismissedAtEpochDay.first())

        repository.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("FOND4", 1.0))))
        assertNull(repository.rebalanceDismissedAtEpochDay.first())

        repository.setRebalanceDismissedAtEpochDay(20_791L)
        repository.clearTargetPortfolio()
        assertNull(repository.rebalanceDismissedAtEpochDay.first())
    }

    @Test
    fun `ett innehav utanfor malet kan behallas och tas med igen (issue 356)`() = runTest {
        assertEquals(emptySet<String>(), repository.keptOutsideTargetFundIds.first())
        repository.setKeptOutsideTarget("FOND9", kept = true)
        repository.setKeptOutsideTarget("FOND8", kept = true)
        repository.setKeptOutsideTarget("FOND9", kept = true)
        assertEquals(setOf("FOND8", "FOND9"), repository.keptOutsideTargetFundIds.first())
        repository.setKeptOutsideTarget("FOND9", kept = false)
        assertEquals(setOf("FOND8"), repository.keptOutsideTargetFundIds.first())
    }

    @Test
    fun `en behallen fond som laggs in i malet slapps ur listan (issue 356)`() = runTest {
        repository.setKeptOutsideTarget("FOND8", kept = true)
        repository.setKeptOutsideTarget("FOND9", kept = true)
        repository.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("FOND8", 1.0))))
        assertEquals(setOf("FOND9"), repository.keptOutsideTargetFundIds.first())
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
        storeSettings(mapOf("fundSearchChoice" to "nordnet"))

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
        storeSettings(mapOf("tradingPlatform" to "NORDNET"))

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

        val repo = testPreferences(corruptStore)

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
        val repo = testPreferences(FailingDataStore())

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
