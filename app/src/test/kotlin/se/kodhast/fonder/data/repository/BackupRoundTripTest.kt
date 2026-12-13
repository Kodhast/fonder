package se.kodhast.fonder.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.room.AppDatabase
import se.kodhast.fonder.data.room.daos.FundMetadataDao
import se.kodhast.fonder.data.room.entities.FundEntity
import se.kodhast.fonder.data.room.entities.FundExposureEntity
import se.kodhast.fonder.data.room.entities.FundMetadataEntity
import se.kodhast.fonder.data.room.entities.FundPriceEntity
import se.kodhast.fonder.data.room.entities.SuggestionDismissalEntity
import se.kodhast.fonder.data.room.entities.TransactionEntity
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.DecisionNoticeLog
import se.kodhast.fonder.domain.model.DownturnReaction
import se.kodhast.fonder.domain.model.ExposureKind
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundCompany
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.PrimaryGoal
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.RiskProfileAnswers
import se.kodhast.fonder.domain.model.SuggestionCandidate
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.SwitchWatchCandidateSource
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.domain.model.TimeHorizon
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc
import se.kodhast.fonder.testing.SilentAndroidLog
import se.kodhast.fonder.testing.TestFonderData

/**
 * Rundturen som NFR-1 (regel 1) faktiskt kräver: **backup → tömning → restore** mot användardatan i
 * Firestore (db-bibliotekets fejk, med samma codecs och dataformat som appen), Rooms cache och riktig DataStore
 * (ADR-002, #341 steg C). Tömningen däremellan är SET-1:s egen
 * "töm databasen" — hade den inte legat mitt i hade testet inte bevisat annat än att en
 * oförändrad databas är oförändrad.
 */
@RunWith(RobolectricTestRunner::class)
class BackupRoundTripTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val log = SilentAndroidLog()

    private val data = TestFonderData()
    private val store = data.store
    private lateinit var db: AppDatabase
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var preferences: PreferencesRepository
    private lateinit var backup: BackupRepository
    private lateinit var transactions: TransactionRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).allowMainThreadQueries().build()
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
            produceFile = { tempFolder.newFile("backup_roundtrip.preferences_pb") }
        )
        preferences = data.preferences(dataStore)
        backup = backupWith(db.fundMetadataDao())
        transactions = FirestoreTransactionRepository(store, RoomDeviceStorage(db, db.fundPriceDao(), db.fundExposureDao(), db.fundDao(), db.transactionDao(), db.suggestionRecordDao(), db.switchWatchDao(), db.suggestionDismissalDao()))
    }

    private fun backupWith(metadata: FundMetadataDao) = FirestoreBackupRepository(store, TradingPlatformSwitch(preferences, metadata), preferences)

    @After
    fun tearDown() = db.close()

    private suspend fun funds() = store.funds.all().map { it.value }.sortedBy { it.fundId }
    private suspend fun txs() = store.transactions.all().map { it.value }.sortedBy { it.id }
    private suspend fun records() = store.suggestionRecords.all().map { it.value }.sortedBy { it.id }
    private suspend fun dismissals() = store.suggestionDismissals.all().map { it.value }.sortedByDescending { it.dismissedAtEpochDay }
    private suspend fun watches() = store.switchWatches.all().map { it.value }.sortedBy { it.id }
    private suspend fun hasOpenForTransaction(id: Long) = FirestoreSwitchWatchRepository(store).hasOpenForTransaction(id)

    private suspend fun seed() {
        store.funds.upsert(Fund(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033", fondlistaFundId = "SHB0000442"))
        // Issue #304: en börshandlad fond med avgiften angiven av användaren (0,20 % lagras som 0.2).
        store.funds.upsert(Fund(fundId = "LU0055631609", name = "Fond B", currency = "USD", instrumentType = InstrumentType.ETF, manualFeePercent = 0.2))
        store.transactions.upsert(
            Transaction(id = 11, fundId = "SHB0000442", type = TransactionType.KOP, epochDay = 19_000, shares = 12.5, pricePerShare = 178.25, fee = 25.0, dateEstimated = true)
        )
        store.transactions.upsert(Transaction(id = 12, fundId = "SHB0000442", type = TransactionType.SALJ, epochDay = 19_500, shares = 4.0, pricePerShare = 201.5, fee = 0.0))
        // followed i alla tre lägen — fältet är ett *val*, inte en mätning, och kan inte härledas i efterhand: tappas det
        // kan facit (SET-5) aldrig skilja ett följt råd från ett bara givet.
        store.suggestionRecords.upsert(
            SuggestionRecord(
                id = 1, suggestedAtEpochDay = 19_800, planIndex = 0, sellIsin = "SE0000582033", buyIsin = "SE0001466368",
                sellNavAtSuggestion = 201.5, buyNavAtSuggestion = 95.25, switchValueKr = 4_200.0, followed = true,
                batchEpochMillis = 1_754_200_000_000,
                // Dagen båda NAV-utgångslägena gäller (issue #197) — kan inte räknas fram i efterhand.
                navEpochDay = 19_798,
                // Köpkandidaterna förslaget gavs med (issue #239) — alternativen körningen valde bland går inte att få
                // fram igen ur källan. I omvänd ordning, så rundturen prövar positionen.
                candidates = listOf(
                    SuggestionCandidate(recordId = 1, isin = "SE0000709124", name = "Alternativ två", position = 1),
                    SuggestionCandidate(
                        recordId = 1, isin = "SE0000709123", name = "Alternativ Global", position = 0, totalFee = 0.25, risk = 4,
                        category = "Globalfond", fundType = "Aktiefond", companyName = "Fondbolaget AB", developmentOneYear = 0.083
                    )
                )
            )
        )
        store.suggestionRecords.upsert(
            SuggestionRecord(
                id = 2, suggestedAtEpochDay = 19_800, planIndex = 1, sellIsin = "SE0000582033", buyIsin = "SE0004617590",
                sellNavAtSuggestion = 201.5, buyNavAtSuggestion = 55.0, switchValueKr = null, followed = false,
                batchEpochMillis = 1_754_200_000_000
            )
        )
        store.suggestionRecords.upsert(
            SuggestionRecord(
                id = 3, suggestedAtEpochDay = 19_400, planIndex = 0, sellIsin = "SE0000582033", buyIsin = "SE0005991445",
                sellNavAtSuggestion = 190.0, buyNavAtSuggestion = 70.0, switchValueKr = 1_000.0, followed = null,
                batchEpochMillis = 0,
                // Ett avgiftsbyte (issue #91): sorten avgör vilken summering raden räknas i och om Hem visar den — tappas
                // den i rundturen byter rådet betydelse.
                kind = SuggestionKind.FEE
            )
        )
        // Ett öppet och ett avslutat byte (ANA-12, issue #114). Nollpunkten (navAtStart) kan inte återskapas i efterhand —
        // kandidaten ligger inte i kurscachen (ANA-11) — och det avslutade bytet bär vad användaren faktiskt köpte. Det
        // öppna är startat ur sälj 12 (BYT-1); det avslutade saknar säljlänk (som en rad från före 0.67.0) men stängdes av
        // köp 11. Det öppna bär användarens val på skärmen (ANA-13, issue #150): en annan nivå än förslagets (4 → 2) och
        // bara indexfonder — båda val, inte härledda, och därför en del av kontraktet.
        store.switchWatches.upsert(
            SwitchWatch(
                id = 1, sellIsin = "SE0000582033", sellFundName = "Fond A", soldAtEpochDay = 19_900,
                proceedsKr = 12_500.0, targetLevel = 2, sourceRecordId = 1, indexOnly = true,
                sellTransactionId = 12,
                candidates = listOf(
                    SwitchWatchCandidate(isin = "SE0001466368", name = "Kandidat A", navAtStart = 95.25, navAtStartEpochDay = 19_900, source = SwitchWatchCandidateSource.AUTO, position = 0),
                    SwitchWatchCandidate(isin = "SE0004617590", name = "Kandidat B", source = SwitchWatchCandidateSource.MANUELL, position = 1)
                )
            )
        )
        store.switchWatches.upsert(
            SwitchWatch(
                id = 2,
                sellIsin = "SE0005991445",
                sellFundName = "Fond C",
                soldAtEpochDay = 19_500,
                closedAtEpochDay = 19_505,
                boughtIsin = "SE0001466368",
                closeReason = SwitchWatchCloseReason.KOPT,
                buyTransactionId = 11
            )
        )
        // Avstådda förslag (HEM-14) — ett val per fondpar och sort som inte går att räkna fram; tappas det dyker varje
        // avstått förslag upp igen efter återställningen.
        store.suggestionDismissals.upsert(SuggestionDismissal(sellIsin = "SE0000582033", buyIsin = "SE0004617590", kind = SuggestionKind.RISK_PLAN, dismissedAtEpochDay = 19_801))
        store.suggestionDismissals.upsert(SuggestionDismissal(sellIsin = "SE0000582033", buyIsin = "SE0005991445", kind = SuggestionKind.FEE, dismissedAtEpochDay = 19_401))
        preferences.setRiskProfile(
            RiskProfile(
                targetAllocation = mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25),
                answers = RiskProfileAnswers(TimeHorizon.SJU_TILL_15_AR, DownturnReaction.KOPER_MER, PrimaryGoal.MAXIMAL_TILLVAXT),
                targetRiskLevel = 4
            )
        )
        preferences.setAccountType(AccountType.ISK_KF)
        preferences.setThemeMode(ThemeMode.DARK)
        // Eget val av jämförelsefond (HEM-10, issue #102) — ett val, inte härledd cache, och
        // därför en del av kontraktet.
        preferences.setChosenBenchmarkIsin("SE0011527613")
        // Bevakningstiden för pågående byten (SET-8, issue #244) — ett val, inte standardtiden.
        preferences.setSwitchWatchTtlDays(60L)
        // Målportföljen per fond (issue #306) — ett val. Den tredje vikten pekar på en fond som inte
        // finns i appen (borttagen) och ska ändå följa med som användaren sparade den.
        preferences.setTargetPortfolio(TARGET)
        // Notisvalet (issue #311) — ett val, och på, så det skiljer sig från defaulten.
        preferences.setNotificationsEnabled(true)
        // Valet Sök hos i Fondsök (issue #327) — ett val, och ett fondbolag i stället för förvalet Avanza.
        preferences.setFundSearchChoice(FundSearchChoice.Company(FundCompany.HANDELSBANKEN_ID))
        // Banken användaren handlar hos (SET-13, issue #308) — ett val, och Avanza i stället för förvalet.
        preferences.setTradingPlatform(TradingPlatform.AVANZA)
        // Reglaget Bytesförslag mot riskprofilen (SET-14, issue #352) — ett val, och på i stället för förvalet.
        preferences.setSwitchPlanEnabled(true)
        // Avstått ombalanseringsråd (ANA-17, issue #351) — ett val, efter målet (som nollställer det).
        preferences.setRebalanceDismissedAtEpochDay(20_790L)
        // Ett innehav utanför målet som behålls (HEM-19, issue #356) — ett val.
        preferences.setKeptOutsideTarget("SE0000000005", kept = true)
    }

    @Test
    fun backup_tomning_restore_ger_tillbaka_all_anvandardata() = runTest {
        seed()

        val json = backup.export().getOrThrow()

        transactions.clearAll()
        store.userLists.forEach { assertTrue(it.all().isEmpty()) }
        // SET-1 rör inte inställningarna — slå av notiserna för hand, så det är återställningen
        // som bevisas sätta tillbaka valet och inte bara ett värde som aldrig ändrades.
        preferences.setNotificationsEnabled(false)
        preferences.setFundSearchChoice(FundSearchChoice.AllCompanies)
        preferences.setTradingPlatform(TradingPlatform.HANDELSBANKEN)
        preferences.setSwitchPlanEnabled(false)
        preferences.setRebalanceDismissedAtEpochDay(null)
        preferences.setKeptOutsideTarget("SE0000000005", kept = false)

        val summary = backup.restore(json).getOrThrow()

        assertEquals(
            RestoreSummary(funds = 2, transactions = 2, suggestionRecords = 3, switchWatches = 2),
            summary
        )

        val funds = funds()
        assertEquals(listOf("LU0055631609", "SHB0000442"), funds.map { it.fundId })
        assertEquals("SE0000582033", funds[1].isin)
        assertEquals("SHB0000442", funds[1].fondlistaFundId)
        assertNull(funds[0].isin)
        assertEquals("USD", funds[0].currency)
        // Instrumenttypen och den angivna avgiften (issue #304) — i båda lägena.
        assertEquals(listOf(InstrumentType.ETF, InstrumentType.FUND), funds.map { it.instrumentType })
        assertEquals(listOf(0.2, null), funds.map { it.manualFeePercent })

        val txs = txs()
        assertEquals(listOf(11L, 12L), txs.map { it.id })
        assertEquals(listOf(TransactionType.KOP, TransactionType.SALJ), txs.map { it.type })
        assertEquals(25.0, txs[0].fee, 1e-9)
        assertEquals(12.5, txs[0].shares, 1e-9)
        // IMP-2, #222: att köpdatumet uppskattades går inte att räkna fram igen efter en återställning.
        assertEquals(listOf(true, false), txs.map { it.dateEstimated })
        assertEquals(178.25, txs[0].pricePerShare, 1e-9)

        val records = records()
        assertEquals(listOf(true, false, null), records.map { it.followed })
        assertEquals(listOf(4_200.0, null, 1_000.0), records.map { it.switchValueKr })
        assertEquals(listOf(1_754_200_000_000L, 1_754_200_000_000L, 0L), records.map { it.batchEpochMillis })
        assertEquals(
            listOf(SuggestionKind.RISK_PLAN, SuggestionKind.RISK_PLAN, SuggestionKind.FEE),
            records.map { it.kind }
        )
        assertEquals(listOf(0, 1, 0), records.map { it.planIndex })
        assertEquals(listOf(19_798L, null, null), records.map { it.navEpochDay })
        assertEquals(201.5, records[0].sellNavAtSuggestion, 1e-9)
        assertEquals(95.25, records[0].buyNavAtSuggestion, 1e-9)

        // Kandidaterna (issue #239) med varje fält, i rangordning, knutna till sitt förslag.
        val withCandidates = repositoryRecords().observeHistory().first()
        val restoredCandidates = withCandidates.single { it.id == 1L }.candidates
        assertEquals(listOf("SE0000709123", "SE0000709124"), restoredCandidates.map { it.isin })
        assertEquals(listOf("Alternativ Global", "Alternativ två"), restoredCandidates.map { it.name })
        assertEquals(listOf(0, 1), restoredCandidates.map { it.position })
        assertEquals(listOf(1L, 1L), restoredCandidates.map { it.recordId })
        assertEquals(listOf(0.25, null), restoredCandidates.map { it.totalFee })
        assertEquals(listOf(4, null), restoredCandidates.map { it.risk })
        assertEquals(listOf("Globalfond", null), restoredCandidates.map { it.category })
        assertEquals(listOf("Aktiefond", null), restoredCandidates.map { it.fundType })
        assertEquals(listOf("Fondbolaget AB", null), restoredCandidates.map { it.companyName })
        assertEquals(listOf(0.083, null), restoredCandidates.map { it.developmentOneYear })
        assertTrue(withCandidates.filter { it.id != 1L }.all { it.candidates.isEmpty() })

        val dismissals = dismissals()
        assertEquals(listOf("SE0004617590", "SE0005991445"), dismissals.map { it.buyIsin })
        assertEquals(listOf(SuggestionKind.RISK_PLAN, SuggestionKind.FEE), dismissals.map { it.kind })
        assertEquals(listOf(19_801L, 19_401L), dismissals.map { it.dismissedAtEpochDay })
        assertTrue(dismissals.all { it.sellIsin == "SE0000582033" })

        val watches = watches()
        assertEquals(listOf("SE0000582033", "SE0005991445"), watches.map { it.sellIsin })
        val open = watches.first()
        assertEquals("Fond A", open.sellFundName)
        assertEquals(19_900L, open.soldAtEpochDay)
        assertEquals(12_500.0, open.proceedsKr!!, 1e-9)
        // Den valda nivån (2), inte förslagets (4), och filtret — användarens val på skärmen (#150).
        assertEquals(2, open.targetLevel)
        assertTrue(open.indexOnly)
        assertEquals(1L, open.sourceRecordId)
        assertTrue(open.isOpen)
        // Ordningen, källan och nollpunkten måste alla överleva: utan nollpunkten går
        // utvecklingen sedan säljdagen aldrig att visa igen.
        assertEquals(listOf("SE0001466368", "SE0004617590"), open.candidates.map { it.isin })
        assertEquals(listOf(95.25, null), open.candidates.map { it.navAtStart })
        assertEquals(listOf(19_900L, null), open.candidates.map { it.navAtStartEpochDay })
        assertEquals(
            listOf(SwitchWatchCandidateSource.AUTO, SwitchWatchCandidateSource.MANUELL),
            open.candidates.map { it.source }
        )

        val closed = watches.last()
        assertFalse(closed.isOpen)
        assertEquals("SE0001466368", closed.boughtIsin)
        assertEquals(SwitchWatchCloseReason.KOPT, closed.closeReason)
        assertNull(closed.proceedsKr)
        // En bevakning utan målnivå ska återställas utan nivå — den fylls bara i efterhand ur
        // källan (issue #149), aldrig av en återställning som gissar.
        assertNull(closed.targetLevel)
        assertFalse(closed.indexOnly)

        // Transaktionslänkarna (BYT-1) i båda lägena — och de pekar fortfarande rätt, eftersom
        // transaktions-id:n bevaras i återställningen.
        assertEquals(12L, open.sellTransactionId)
        assertNull(open.buyTransactionId)
        assertNull(closed.sellTransactionId)
        assertEquals(11L, closed.buyTransactionId)
        assertEquals(TransactionType.SALJ, txs.first { it.id == open.sellTransactionId }.type)
        assertEquals(TransactionType.KOP, txs.first { it.id == closed.buyTransactionId }.type)
        assertTrue(hasOpenForTransaction(12))

        val profile = preferences.riskProfile.first()
        assertEquals(mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25), profile?.targetAllocation)
        assertEquals(4, profile?.targetRiskLevel)
        assertEquals(TimeHorizon.SJU_TILL_15_AR, profile?.answers?.horizon)
        assertEquals(AccountType.ISK_KF, preferences.accountType.first())
        assertEquals(ThemeMode.DARK, preferences.themeMode.first())
        assertEquals("SE0011527613", preferences.chosenBenchmarkIsin.first())
        assertEquals(60L, preferences.switchWatchTtlDays.first())
        assertTrue(preferences.notificationsEnabled.first())
        assertEquals(FundSearchChoice.Company(FundCompany.HANDELSBANKEN_ID), preferences.fundSearchChoice.first())
        assertEquals(TradingPlatform.AVANZA, preferences.tradingPlatform.first())
        assertTrue(preferences.switchPlanEnabled.first())
        assertEquals(20_790L, preferences.rebalanceDismissedAtEpochDay.first())
        assertEquals(setOf("SE0000000005"), preferences.keptOutsideTargetFundIds.first())
        val target = preferences.targetPortfolio.first()
        assertEquals(TARGET, target)
        assertEquals(listOf("SHB0000442", "LU0055631609", "SE0009999999"), target?.weights?.map { it.fundId })
        assertEquals(listOf(0.7, 0.15, 0.15), target?.weights?.map { it.weight })
    }

    @Test
    fun en_fil_utan_malportfolj_tar_bort_en_befintlig() = runTest {
        // En fil från före issue #306 saknar nyckeln: samma formatversion, och återställningen
        // ersätter (SET-6) — ett mål satt efter att filen skrevs får inte överleva.
        seed()
        val root = Json.parseToJsonElement(backup.export().getOrThrow()).jsonObject
        val utanMal = JsonObject(root.filterKeys { it != "targetPortfolio" }).toString()
        assertFalse(utanMal.contains("targetPortfolio"))
        assertEquals(TARGET, preferences.targetPortfolio.first())

        backup.restore(utanMal).getOrThrow()

        assertNull(preferences.targetPortfolio.first())
        // Resten av inställningarna kommer tillbaka som vanligt.
        assertEquals(AccountType.ISK_KF, preferences.accountType.first())
    }

    @Test
    fun en_fil_utan_transaktionslankar_aterstalls_som_okopplade_bevakningar() = runTest {
        // En säkerhetskopia från före 0.67.0 saknar nycklarna: samma formatversion, bevakningarna
        // läses med null i länkarna — aldrig ett påhittat id, aldrig en avvisad fil.
        seed()
        val utanLankar = backup.export().getOrThrow()
            .replace(Regex(",\\s*\"sellTransactionId\": (\\d+|null)"), "")
            .replace(Regex(",\\s*\"buyTransactionId\": (\\d+|null)"), "")
        assertFalse(utanLankar.contains("TransactionId"))
        transactions.clearAll()

        val summary = backup.restore(utanLankar).getOrThrow()

        assertEquals(2, summary.switchWatches)
        val watches = watches()
        assertTrue(watches.all { it.sellTransactionId == null && it.buyTransactionId == null })
        assertEquals(listOf(12_500.0, null), watches.map { it.proceedsKr })
        assertFalse(hasOpenForTransaction(12))
    }

    @Test
    fun en_fil_utan_indexfilter_aterstalls_med_alla_fonder() = runTest {
        // En säkerhetskopia från före 0.71.0 saknar nyckeln: samma formatversion, filtret läses som
        // falskt — det bevakningen faktiskt gjorde — och målnivån följer med oförändrad.
        seed()
        val utanFilter = backup.export().getOrThrow().replace(Regex(",\\s*\"indexOnly\": (true|false)"), "")
        assertFalse(utanFilter.contains("indexOnly"))
        transactions.clearAll()

        backup.restore(utanFilter).getOrThrow()

        val watches = watches()
        assertTrue(watches.none { it.indexOnly })
        assertEquals(listOf(2, null), watches.map { it.targetLevel })
    }

    @Test
    fun en_fil_utan_eget_referensval_rensar_ett_befintligt() = runTest {
        // Återställning **ersätter**, den slår inte ihop (SET-6): ett val som inte fanns när
        // filen skrevs får inte överleva den.
        seed()
        preferences.clearChosenBenchmarkIsin()
        val utanVal = backup.export().getOrThrow()
        preferences.setChosenBenchmarkIsin("SE0099999999")

        backup.restore(utanVal).getOrThrow()

        assertNull(preferences.chosenBenchmarkIsin.first())
    }

    @Test
    fun en_fil_utan_bevakningstid_ger_standardtiden() = runTest {
        // En fil från före 1.0.0 saknar valet: återställningen ersätter (SET-6), så ett val gjort
        // efter att filen skrevs får inte överleva — standardtiden gäller (SET-8).
        seed()
        val utanTid = backup.export().getOrThrow().replace(Regex(",\\s*\"switchWatchTtlDays\": \\d+"), "")
        assertFalse(utanTid.contains("switchWatchTtlDays"))
        preferences.setSwitchWatchTtlDays(90L)

        backup.restore(utanTid).getOrThrow()

        assertNull(preferences.switchWatchTtlDaysSetting.first())
        assertEquals(SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS, preferences.switchWatchTtlDays.first())
    }

    @Test
    fun en_fil_utan_notisval_ger_notiser_av() = runTest {
        // En fil från före issue #311 saknar valet: samma formatversion, och återställningen ersätter
        // (SET-6) — ett "på" gjort efter att filen skrevs får inte överleva.
        seed()
        val utanVal = backup.export().getOrThrow().replace(Regex(",\\s*\"notificationsEnabled\": (true|false)"), "")
        assertFalse(utanVal.contains("notificationsEnabled"))
        preferences.setNotificationsEnabled(true)

        backup.restore(utanVal).getOrThrow()

        assertFalse(preferences.notificationsEnabled.first())
    }

    @Test
    fun en_fil_utan_reglaget_for_bytesforslag_ger_av() = runTest {
        // En fil från före issue #352 saknar valet: samma formatversion, och återställningen ersätter (SET-6).
        seed()
        val utanVal = backup.export().getOrThrow().replace(Regex(",\\s*\"switchPlanEnabled\": (true|false)"), "")
        assertFalse(utanVal.contains("switchPlanEnabled"))
        preferences.setSwitchPlanEnabled(true)

        backup.restore(utanVal).getOrThrow()

        assertFalse(preferences.switchPlanEnabled.first())
    }

    @Test
    fun en_fil_utan_sok_hos_val_ger_avanza() = runTest {
        // En fil från före issue #327 saknar valet: samma formatversion, och återställningen ersätter
        // (SET-6) — ett val gjort efter att filen skrevs får inte överleva, förvalet Avanza gäller.
        seed()
        val utanVal = backup.export().getOrThrow().replace(Regex(",\\s*\"fundSearchChoice\": \"[^\"]*\""), "")
        assertFalse(utanVal.contains("fundSearchChoice"))
        preferences.setFundSearchChoice(FundSearchChoice.AllCompanies)

        backup.restore(utanVal).getOrThrow()

        assertNull(preferences.fundSearchChoiceSetting.first())
        assertEquals(FundSearchChoice.Avanza, preferences.fundSearchChoice.first())
    }

    @Test
    fun en_fil_utan_bankval_ger_handelsbanken() = runTest {
        // En fil från före issue #308 saknar valet: samma formatversion, och återställningen ersätter
        // (SET-6) — förvalet Handelsbanken gäller.
        seed()
        val utanVal = backup.export().getOrThrow().replace(Regex(",\\s*\"tradingPlatform\": \"[^\"]*\""), "")
        assertFalse(utanVal.contains("tradingPlatform"))

        backup.restore(utanVal).getOrThrow()

        assertNull(preferences.tradingPlatformSetting.first())
        assertEquals(TradingPlatform.HANDELSBANKEN, preferences.tradingPlatform.first())
    }

    @Test
    fun en_aterstallning_som_byter_bank_gor_sparade_jamforelser_inaktuella() = runTest {
        // SET-13: jämförelserna i cachen prövades mot den här telefonens bank. Byter återställningen bank görs de
        // om; köpbarheten hos Handelsbanken behåller sin betydelse. Samma bank: cachen rörs inte.
        seed()
        val json = backup.export().getOrThrow()
        db.fundMetadataDao().upsert(comparedMetadata())

        backup.restore(json).getOrThrow()
        assertEquals("samma bank (Avanza) – jämförelsen står kvar", 20_789L, db.fundMetadataDao().getByIsin("SE0000582033")?.comparisonResolvedAtEpochDay)

        preferences.setTradingPlatform(TradingPlatform.HANDELSBANKEN)
        backup.restore(json).getOrThrow()

        val row = checkNotNull(db.fundMetadataDao().getByIsin("SE0000582033"))
        assertNull(row.comparisonResolvedAtEpochDay)
        assertNull(row.cheapestAlternativeIsin)
        assertEquals("[]", row.shownAlternativeIsinsJson)
        assertEquals(true, row.availableAtHandelsbanken)
    }

    @Test
    fun ett_fel_nar_jamforelserna_tomms_faller_inte_aterstallningen() = runTest {
        // Jämförelserna är härledd cache: går tömningen fel ska återställningen ändå lyckas och stegen efter köras.
        seed()
        val json = backup.export().getOrThrow()
        val failingDao = object : FundMetadataDao by db.fundMetadataDao() {
            override suspend fun clearComparisons() = throw IllegalStateException("syntetiskt fel")
        }
        val withFailingCache = backupWith(failingDao)
        preferences.setTradingPlatform(TradingPlatform.HANDELSBANKEN)
        preferences.setSwitchPlanEmptiedAt(1_000L)

        assertTrue(withFailingCache.restore(json).isSuccess)

        assertEquals(TradingPlatform.AVANZA, preferences.tradingPlatform.first())
        assertNull(preferences.switchPlanEmptiedAtEpochMillis.first())
    }

    /** En cachad fond med en sparad jämförelse och prövad köpbarhet hos Handelsbanken. */
    private fun comparedMetadata() = FundMetadataEntity(
        isin = "SE0000582033", name = "Fond A", orderbookId = "1", totalFee = 0.8, managementFee = 0.8,
        category = null, fundType = null, companyName = null, risk = 4, indexFund = false,
        startDateEpochDay = null, minimumBuy = null, tagsJson = "[]",
        availableAtHandelsbanken = true, availabilityResolvedAtEpochDay = 20_789, fetchedAtEpochDay = 20_789,
        cheapestAlternativeIsin = "SE0000709123", cheapestAlternativeFee = 0.2,
        shownAlternativeIsinsJson = "[\"SE0000709123\"]", comparisonResolvedAtEpochDay = 20_789
    )

    @Test
    fun notisloggen_ingar_inte_i_filen_och_rors_inte_av_en_aterstallning() = runTest {
        // Driftstatus (issue #311): vad den här enheten redan aviserat följer inte med filen, och en
        // återställning på samma telefon ska inte få samma sak aviserad en gång till.
        seed()
        val log = DecisionNoticeLog(lastNoticeEpochDay = 20_400L, notifiedKeys = setOf("syntetisk-nyckel"))
        preferences.setDecisionNoticeLog(log)
        val json = backup.export().getOrThrow()
        assertFalse(json.contains("syntetisk-nyckel"))
        assertFalse(json.contains("decisionNotice"))

        backup.restore(json).getOrThrow()

        assertEquals(log, preferences.decisionNoticeLog.first())
    }

    @Test
    fun en_andrad_transaktion_exporteras_och_aterstalls_med_sina_nya_varden() = runTest {
        // TRX-10, issue #312: en ändring skrivs om på plats – filen ska bära de nya värdena, inte de gamla.
        seed()
        val stored = transactions.getTransaction(12)!!
        assertTrue(transactions.updateTransaction(stored.copy(epochDay = 19_510, shares = 3.5, pricePerShare = 199.75, fee = 19.0)))

        val json = backup.export().getOrThrow()
        transactions.clearAll()
        backup.restore(json).getOrThrow()

        val restored = transactions.getTransaction(12)!!
        assertEquals(19_510L, restored.epochDay)
        assertEquals(3.5, restored.shares, 1e-9)
        assertEquals(199.75, restored.pricePerShare, 1e-9)
        assertEquals(19.0, restored.fee, 1e-9)
        assertEquals(stored.fundId, restored.fundId)
        assertEquals(stored.type, restored.type)
        // Den andra raden följer med oförändrad.
        assertEquals(178.25, transactions.getTransaction(11)!!.pricePerShare, 1e-9)
        // Bytet säljet startade har kvar kopplingen och den nya likviden (belopp − avgift).
        val watch = watches().single { it.sellTransactionId == 12L }
        assertEquals(3.5 * 199.75 - 19.0, watch.proceedsKr!!, 1e-9)
    }

    @Test
    fun restore_ersatter_befintlig_data_i_stallet_for_att_slas_ihop() = runTest {
        seed()
        val json = backup.export().getOrThrow()

        // Samma fil återställd igen, utan tömning däremellan: en sammanslagning hade dubblerat
        // varje transaktion. Det här är en återställning, inte en import (IMP-1/IMP-6).
        backup.restore(json).getOrThrow()

        assertEquals(2, funds().size)
        assertEquals(2, txs().size)
        assertEquals(3, records().size)
        assertEquals(2, dismissals().size)
    }

    @Test
    fun en_trasig_fil_lamnar_databasen_orord() = runTest {
        seed()

        val error = backup.restore("inte en sakerhetskopia").exceptionOrNull()

        assertEquals(BackupFormatException.Reason.UNREADABLE, (error as BackupFormatException).reason)
        assertEquals(2, funds().size)
        assertEquals(2, txs().size)
        assertEquals(3, records().size)
        assertEquals(AccountType.ISK_KF, preferences.accountType.first())
    }

    @Test
    fun en_aterstallning_nollstaller_tom_plan_markoren() = runTest {
        // Markören är den här enhetens skanningsstatus (cache, inte i filen): en markör nyare än den
        // återställda planens körning hade dolt en plan som aldrig räknats bort.
        seed()
        val json = backup.export().getOrThrow()
        preferences.setSwitchPlanEmptiedAt(1_754_300_000_000)

        backup.restore(json).getOrThrow()

        assertNull(preferences.switchPlanEmptiedAtEpochMillis.first())
    }

    @Test
    fun cachade_kurser_ingar_inte_i_filen_och_roras_inte_av_en_aterstallning() = runTest {
        seed()
        db.fundPriceDao().upsertAll(
            listOf(FundPriceEntity(fundId = "SHB0000442", epochDay = 19_500, nav = 201.5, currency = "SEK"))
        )
        val json = backup.export().getOrThrow()

        backup.restore(json).getOrThrow()

        // Kurscachen är härledd data som hämtas om — den ingår inte i filen och töms inte av en
        // återställning, så den återställda fonden behåller den historik som redan finns lokalt.
        assertEquals(201.5, db.fundPriceDao().getLatest("SHB0000442")!!.nav, 1e-9)
    }

    @Test
    fun innehavsdatan_ingar_inte_i_filen_och_rors_inte_av_en_aterstallning() = runTest {
        seed()
        db.fundExposureDao().replaceForFund(
            "SE0000582033",
            listOf(FundExposureEntity("SE0000582033", ExposureKind.HOLDING.name, "3323", "Apple", 0.0652, 20_787)),
            fetchedAtEpochDay = 20_789
        )
        val json = backup.export().getOrThrow()

        // Fondernas innehav, länder och branscher (issue #307) är cache ur Avanza som workern hämtar om –
        // inget av det står i filen.
        assertFalse(json.contains("Apple"))
        assertFalse(json.contains("0.0652"))

        backup.restore(json).getOrThrow()

        // Och en återställning tömmer den inte: genomlysningen har sin uppgift kvar direkt.
        val kept = db.fundExposureDao().getByIsins(listOf("SE0000582033")).single()
        assertEquals(20_789L, kept.fetch.fetchedAtEpochDay)
        assertEquals(0.0652, kept.rows.single().weight, 1e-12)
    }

    private fun repositoryRecords() = FirestoreSuggestionRecordRepository(store)

    @Test
    fun en_fil_med_ett_id_som_inte_gar_att_skriva_lamnar_allt_orort() = runTest {
        // Firestore har ingen transaktion över samlingarna: allt prövas innan något skrivs, annars hade fonderna
        // ersatts och transaktionerna fällt resten.
        seed()
        val json = backup.export().getOrThrow()
        val withZeroId = json.replaceFirst(Regex("\"id\": 11\\b"), "\"id\": 0")
        assertTrue(withZeroId != json)
        store.funds.upsert(Fund(fundId = "SE0000000777", name = "Bara här"))

        val error = backup.restore(withZeroId).exceptionOrNull()

        assertEquals(BackupFormatException.Reason.UNREADABLE, (error as BackupFormatException).reason)
        assertEquals(3, funds().size)
        assertEquals(2, txs().size)
    }

    @Test
    fun en_fil_med_tva_transaktioner_med_samma_id_aterstalls_inte() = runTest {
        seed()
        val json = backup.export().getOrThrow()
        val duplicated = json.replaceFirst(Regex("\"id\": 12\\b"), "\"id\": 11")
        assertTrue(duplicated != json)

        assertTrue(backup.restore(duplicated).isFailure)
        assertEquals(listOf(11L, 12L), txs().map { it.id })
    }

    @Test
    fun en_fil_utan_riskprofil_och_kontotyp_behaller_de_sparade() = runTest {
        // Som före ADR-002: profilen och kontotypen skrivs bara när filen har dem.
        seed()
        val root = Json.parseToJsonElement(backup.export().getOrThrow()).jsonObject
        val utan = JsonObject(root.filterKeys { it != "riskProfile" && it != "accountType" }).toString()

        backup.restore(utan).getOrThrow()

        assertEquals(mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25), preferences.riskProfile.first()?.targetAllocation)
        assertEquals(AccountType.ISK_KF, preferences.accountType.first())
    }

    @Test
    fun tomningen_tar_aven_anvandartabellerna_fran_fore_firestore() = runTest {
        // Tabellerna läses av flytten i steg D: en portfölj som tömts (SET-1) får inte komma tillbaka därifrån.
        db.fundDao().upsert(FundEntity(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033"))
        db.transactionDao().insert(TransactionEntity(id = 1, fundId = "SHB0000442", type = "KOP", epochDay = 100, shares = 1.0, pricePerShare = 1.0))
        db.suggestionDismissalDao().upsert(SuggestionDismissalEntity(sellIsin = "SE0000582033", buyIsin = "SE0004617590", kind = SuggestionKind.FEE.name, dismissedAtEpochDay = 1))
        db.fundPriceDao().upsertAll(listOf(FundPriceEntity(fundId = "SHB0000442", epochDay = 100, nav = 1.0, currency = "SEK")))

        transactions.clearAll()

        assertTrue(db.fundDao().getAll().isEmpty())
        assertTrue(db.transactionDao().getAll().isEmpty())
        assertTrue(db.suggestionDismissalDao().getAll().isEmpty())
        assertNull(db.fundPriceDao().getLatest("SHB0000442"))
    }

    private companion object {
        val TARGET = TargetPortfolio(
            listOf(
                TargetWeight(fundId = "SHB0000442", weight = 0.7),
                TargetWeight(fundId = "LU0055631609", weight = 0.15),
                TargetWeight(fundId = "SE0009999999", weight = 0.15)
            )
        )
    }
}
