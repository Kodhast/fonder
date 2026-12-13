package se.kodhast.fonder.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.LocalDate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import se.kodhast.db.data.UserScope
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.datastore.BenchmarkComponentRef
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.firestore.FonderStore
import se.kodhast.fonder.data.migration.MigrationState
import se.kodhast.fonder.data.migration.RoomMigration
import se.kodhast.fonder.data.repository.FundExposureRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.SuggestionDismissalRepository
import se.kodhast.fonder.data.repository.SuggestionRecordRepository
import se.kodhast.fonder.data.repository.SwitchWatchRepository
import se.kodhast.fonder.data.repository.TransactionRepository
import se.kodhast.fonder.data.repository.isPriceStale
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.Holding
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.SuggestionCandidate
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.usecase.DecisionNoticePlanner
import se.kodhast.fonder.domain.usecase.FundAnalysisCalc
import se.kodhast.fonder.domain.usecase.FundMetadataFreshness
import se.kodhast.fonder.domain.usecase.IndexBenchmarkSelector
import se.kodhast.fonder.domain.usecase.PendingDecisions
import se.kodhast.fonder.domain.usecase.PendingDecisionsSource
import se.kodhast.fonder.domain.usecase.PortfolioCalc
import se.kodhast.fonder.domain.usecase.PortfolioExposureCalc
import se.kodhast.fonder.domain.usecase.SuggestionDismissals
import se.kodhast.fonder.domain.usecase.SwitchOutcomeCalc
import se.kodhast.fonder.domain.usecase.SwitchPlanCalc
import se.kodhast.fonder.domain.usecase.SwitchPlanInputs
import se.kodhast.fonder.domain.usecase.SwitchRow
import se.kodhast.fonder.domain.usecase.SwitchWatchCalc

/**
 * Uppdaterar kurser för alla fonder användaren bevakar (se issue #3), handelsdagsmedvetet sedan
 * issue #27/TP-17 — koalescerad av [se.kodhast.fonder.worker.FundPriceRefreshScheduler] mellan
 * appstart (launch-gate), en gles periodisk backstop och en manuell "Uppdatera nu"-knapp.
 *
 * Fyller sedan issue #61 även på den persisterade billigare-alternativ-jämförelsen (ANA-9/HEM-6)
 * inkrementellt, [KEY_SCAN_COMPARISONS] satt — se [scanComparisons]. Ingen ny worker eller
 * schemaläggare: den här itererar redan alla bevakade fonder på ett schema som redan är
 * koalescerat, så jämförelsen rider med i stället för att duplicera den mekaniken.
 *
 * Räknar sedan issue #70 även fram bytesplanen (HEM-8) och spelar in dess facit,
 * [KEY_SCAN_SWITCH_PLAN] satt — se [scanSwitchPlan]. Samma princip: rider med på det redan
 * koalescerade schemat i stället för en egen mekanism.
 *
 * Säger sedan issue #311 till med en notis när ett beslut väntar, sist efter en lyckad planskanning —
 * se [notifyDecisions] och [DecisionNotifier]. Inget eget schema: notisen rider med här.
 *
 * Fyller sedan issue #307 på fondernas innehav, länder och branscher (genomlysningen), [KEY_SCAN_EXPOSURES]
 * satt — se [scanExposures]. Samma princip: backstopens schema, en liten budget per körning.
 */
@HiltWorker
class FundPriceUpdateWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val transactionRepository: TransactionRepository,
    private val fundPriceRepository: FundPriceRepository,
    private val fundMetadataRepository: FundMetadataRepository,
    private val fundExposureRepository: FundExposureRepository,
    private val preferencesRepository: PreferencesRepository,
    private val suggestionRecordRepository: SuggestionRecordRepository,
    private val switchWatchRepository: SwitchWatchRepository,
    private val suggestionDismissalRepository: SuggestionDismissalRepository,
    private val scheduler: FundPriceRefreshScheduler,
    private val pendingDecisionsSource: PendingDecisionsSource,
    private val decisionNotifier: DecisionNotifier,
    private val userScope: UserScope,
    private val store: FonderStore,
    private val roomMigration: RoomMigration
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = when (userDataGate(userScope, roomMigration, store)) {
        UserDataGate.SKIP -> Result.success()

        UserDataGate.RETRY -> Result.retry()

        // Lyssnarna hålls igång hela körningen: workerns många `first()` får då listan som redan visats, också efter en
        // kursuppdatering som tagit längre än lyssnarens minut utan läsare.
        UserDataGate.RUN -> store.keepingListeners { work() }
    }

    private suspend fun work(): Result {
        val scanSwitchPlan = inputData.getBoolean(KEY_SCAN_SWITCH_PLAN, false)
        // Bara den begärda skanningen kör under det unika namn vars KEEP tappar en begäran
        // som kommer medan den kör eller väntar; backstopen blockerar inte en ny begäran.
        val rescanIfRequested = inputData.getBoolean(KEY_RESCAN_ON_REQUEST, false)
        // Tas **före** kursuppdateringen: en begäran som KEEP tappar medan refreshAll kör ska
        // också fångas av omkollen i runScans.
        val startedAt = System.currentTimeMillis()
        // En forcerad begäran ("Räkna om") som kom medan ett icke-forcerat jobb redan **väntade**
        // tappades av KEEP före startedAt — schemaläggaren minns den tills ett jobb tar den.
        val requestedForce = scanSwitchPlan && rescanIfRequested && scheduler.takeForcedSwitchPlanRequest()
        val force = inputData.getBoolean(KEY_FORCE, false) || requestedForce
        val success = refreshAll(transactionRepository, fundPriceRepository, force)
        if (success) preferencesRepository.setLastPriceSyncEpochMillis(System.currentTimeMillis())

        runScans(
            refreshSucceeded = success,
            refreshForced = force,
            scanComparisons = inputData.getBoolean(KEY_SCAN_COMPARISONS, false),
            scanSwitchPlan = scanSwitchPlan,
            scanBenchmark = inputData.getBoolean(KEY_SCAN_BENCHMARK, false),
            scanExposures = inputData.getBoolean(KEY_SCAN_EXPOSURES, false),
            rescanIfRequested = rescanIfRequested,
            startedAt = startedAt,
            switchPlanScanRequestedSince = scheduler::switchPlanScanRequestedSince,
            enqueueSwitchPlanFollowUp = scheduler::enqueueSwitchPlanFollowUp,
            transactionRepository = transactionRepository,
            fundPriceRepository = fundPriceRepository,
            fundMetadataRepository = fundMetadataRepository,
            preferencesRepository = preferencesRepository,
            suggestionRecordRepository = suggestionRecordRepository,
            switchWatchRepository = switchWatchRepository,
            suggestionDismissalRepository = suggestionDismissalRepository,
            fundExposureRepository = fundExposureRepository,
            decisionNotice = DecisionNoticeHooks(
                pendingDecisions = { pendingDecisionsSource.observe().first() },
                canPost = decisionNotifier::canPost,
                post = decisionNotifier::post
            )
        )

        return if (success) Result.success() else Result.retry()
    }

    /** Om en körning får läsa användardatan ([userDataGate]). */
    internal enum class UserDataGate {
        /** Inloggad, flytten klar eller onödig, och varje samling har visat sin lista. */
        RUN,

        /** Inget att göra nu (utloggad, eller flytten från Room väntar på användaren): `Result.success()`, nästa körning tar det. */
        SKIP,

        /** Datan gick inte att läsa i tid (offline utan cache, spärren, rules) eller flyttens kontroll stannade: `Result.retry()` med backoff. */
        RETRY
    }

    companion object {
        /** Hur länge en körning väntar på flyttens kontroll och på att samlingarna visat sina listor. */
        internal val USER_DATA_WAIT = 30.seconds

        /**
         * Grinden före varje körning (ADR-002 beslut 6–7, #341 steg D):
         *
         * - **Utloggad** finns ingen portfölj att uppdatera kurser eller räkna planer för – [UserDataGate.SKIP].
         * - **Flytten från Room** måste vara klar eller onödig ([MigrationState.NotNeeded]). Före flytten är Firestore tomt
         *   eller halvskrivet, och en plan räknad på det hade spelat in förslag och notiser för en portfölj som inte finns.
         *   Kontrollen ([MigrationState.Checking]) väntas in i högst [wait] – den är lokal när flytten redan gjorts.
         *   Stannade kontrollen (t.ex. offline en natt) görs den om här ([RoomMigration.recheck]), så att kursuppdateringen
         *   inte står still tills någon trycker "Försök igen"; utan nät ger det [UserDataGate.RETRY]. Väntar flytten på
         *   användaren (behövs, pågår, klar men inte öppnad, stannad eller kontot har redan data) – [UserDataGate.SKIP].
         * - **Varje samling** ska ha visat sin lista ([FonderStore.awaitLoaded]) inom [wait]; annars [UserDataGate.RETRY]. Så
         *   hänger aldrig workerns `first()` på en lyssnare som stängts innan den visat något.
         */
        internal suspend fun userDataGate(
            userScope: UserScope,
            migration: RoomMigration,
            store: FonderStore,
            wait: Duration = USER_DATA_WAIT
        ): UserDataGate {
            if (userScope.uid.value == null) return UserDataGate.SKIP
            suspend fun settled() = withTimeoutOrNull(wait) { migration.state.first { it != MigrationState.Checking } }
            var state = settled() ?: return UserDataGate.RETRY
            if (state is MigrationState.Failed) {
                migration.recheck()
                state = settled() ?: return UserDataGate.RETRY
            }
            return when {
                // Utan nät görs det om med backoff; övriga fel väntar på användaren (flytten, "Kontot används redan").
                state is MigrationState.Failed -> if (state.reason == MigrationState.Reason.OFFLINE) UserDataGate.RETRY else UserDataGate.SKIP

                state != MigrationState.NotNeeded -> UserDataGate.SKIP

                store.awaitLoaded(wait) -> UserDataGate.RUN

                else -> UserDataGate.RETRY
            }
        }

        /** Input-data-nyckel för att forcera en uppdatering, bypassar staleness-gaten (manuell knapp, SET-2). */
        const val KEY_FORCE = "force"

        /**
         * Input-data-nyckel som slår på [scanComparisons] — satt **bara** av
         * [FundPriceRefreshScheduler.scheduleBackstop] (var 12:e timme), aldrig av launch-gaten
         * eller den manuella "Uppdatera nu"-knappen. En jämförelseskanning kan kosta upp till
         * ~50 hämtningar per innehav (ISIN-uppslag + kandidatfråga + köpbarhetsverifiering) —
         * att lägga den på launch-gaten hade gjort appstart dyr, exakt det HEM-5 (#60) redan
         * vägrade göra.
         */
        const val KEY_SCAN_COMPARISONS = "scan_comparisons"

        /**
         * Input-data-nyckel som slår på [scanSwitchPlan] (HEM-8, issue #70) — satt av
         * [FundPriceRefreshScheduler.scheduleBackstop] och, sedan issue #88, av
         * [FundPriceRefreshScheduler.triggerSwitchPlanScan] när planens indata just ändrats
         * (riskprofil SET-3, kontotyp SET-4) eller användaren bett om en omräkning.
         *
         * Fortfarande **aldrig** av launch-gaten eller den manuella "Uppdatera nu"-knappen, av
         * samma skäl som [KEY_SCAN_COMPARISONS]: en plan kräver en källfråga plus budgeterad
         * köpbarhetsverifiering per underviktad nivå, och båda de triggarna löper ofta. De två
         * vägar som finns är i stället glesa (var 12:e timme) respektive uttryckligen begärda.
         */
        const val KEY_SCAN_SWITCH_PLAN = "scan_switch_plan"

        /**
         * Input-data-nyckel satt bara av [FundPriceRefreshScheduler.triggerSwitchPlanScan]: körningen
         * är den begärda skanningen, vars `KEEP` tappar begäranden som görs medan den kör — se
         * `rescanIfRequested` i [runScans].
         */
        const val KEY_RESCAN_ON_REQUEST = "rescan_on_request"

        /**
         * Planskanningen körs en i taget i processen: backstopen och en begärd skanning kan annars
         * köra samtidigt (olika unika arbetsnamn), båda läsa dagens inspelning och båda spela in
         * samma par. Samma process räcker — WorkManager kör appens jobb i den.
         */
        private val switchPlanScanMutex = Mutex()

        /**
         * Input-data-nyckel som slår på [scanBenchmark] (HEM-10, issue #96) — satt bara av
         * [FundPriceRefreshScheduler.scheduleBackstop], av samma skäl som de två ovan: valet av
         * referensfond kostar en källfråga, och hämtningen av dess historik är en full backfill
         * sedan portföljens första köp. Hem ska aldrig betala det när skärmen öppnas.
         */
        const val KEY_SCAN_BENCHMARK = "scan_benchmark"

        /**
         * Input-data-nyckel som slår på [scanExposures] (issue #307) — satt bara av
         * [FundPriceRefreshScheduler.scheduleBackstop], av samma skäl som de tre ovan: innehavsdatan
         * ändras månadsvis, och skärmen som visar den läser bara cachen. Aldrig launch-gaten, den
         * manuella knappen eller en begärd planskanning.
         */
        const val KEY_SCAN_EXPOSURES = "scan_exposures"

        private const val TAG = "FundPriceUpdateWorker"

        /**
         * Högst så här många fonder får sin innehavsdata hämtad per körning (issue #307). Varje fond
         * kostar ett eller två anrop (id-uppslaget sparas oftast in via fondmetadatans cache). Med
         * backstopen var 12:e timme och sju dygns TTL är en portfölj på tolv fonder fylld inom ett
         * och ett halvt dygn och kostar sedan i snitt under två fonder per dygn.
         */
        internal const val MAX_EXPOSURE_FETCHES_PER_RUN = 4

        /**
         * Högst så här många innehav jämförs per körning — inkrementell ifyllnad i stället för
         * en engångsskanning, så en normalstor portfölj är genomsökt inom några dygns
         * bakgrundskörningar utan en dyr engångs-burst. Störst innehavsvärde (mest potential)
         * prioriteras, se [scanComparisons].
         */
        private const val MAX_COMPARISONS_PER_RUN = 2

        /**
         * Högst så här många köpkandidat-NAV fylls på per körning för facit (SET-5, issue #80),
         * nyast förslag först — se [scanOutcomeNavs]. Samma inkrementella princip som
         * [MAX_COMPARISONS_PER_RUN], men lite generösare: varje ISIN kostar ett uppslag plus en
         * kort kursuppdatering, inte en hel kandidatsökning med köpbarhetsverifiering.
         */
        private const val MAX_OUTCOME_NAVS_PER_RUN = 4

        /**
         * Högst så här många avgiftsbyten spelas in i facit per körning (ANA-9/SET-5, issue
         * #93), störst innehavsvärde först. Varje inspelning kostar ett NAV-uppslag för
         * kandidaten, precis som [MAX_OUTCOME_NAVS_PER_RUN] — men ett innehav kan visa upp till
         * tre alternativ, så budgeten räknas i **rader**, inte i innehav. Redan inspelade rader
         * (dedup per dygn och sort) drar ingen budget: då hinner de innehav som ligger längre
         * ner i värdeordningen med i samma körning i stället för att stängas ute av dem som
         * redan är klara.
         */
        private const val MAX_FEE_RECORDINGS_PER_RUN = 6

        /**
         * Högst så här många kandidat-NAV fylls på per körning för pågående byten (ANA-12/HEM-11,
         * issue #114). Satt till [se.kodhast.fonder.domain.usecase.SwitchWatchCalc.MAX_CANDIDATES]
         * med flit, till skillnad från [MAX_OUTCOME_NAVS_PER_RUN]s inkrementella ifyllnad: Hems
         * kort pekar ut vilket alternativ som gått bäst, och en halvfylld cache hade utsett en
         * ledare bland de kandidater som råkade hinna med — ett svar som ser lika säkert ut men
         * är fel. En bevakning är dessutom kortlivad (bevakningstiden, SET-8, standard 30 dygn) och normalt ensam.
         */
        private const val MAX_WATCH_NAVS_PER_RUN = SwitchWatchCalc.MAX_CANDIDATES

        /**
         * Hur långt bak [refreshCandidate] hämtar historik för en köpkandidat, och hur långt bak
         * [resolveSameDayNavs] letar efter en dag då både säljfonden och kandidaten har en kurs.
         * Fönstret ska bara vara långt nog att överleva helger och röda dagar, inte backfilla en
         * historik appen ändå aldrig haft för fonden.
         */
        private const val BUY_NAV_LOOKBACK_DAYS = 30L

        /**
         * Kör de begärda skanningarna — men **bara** efter en lyckad kursuppdatering.
         *
         * Misslyckades [refreshSucceeded] läser skanningarna ur en cache workern precis bevisat
         * att den inte kunde uppdatera, och [scanSwitchPlan] skriver då en `SuggestionRecord`
         * vars NAV-utgångsläge är flera dagar gammalt — ett korrumperat facit som inte går att
         * rätta i efterhand, och hela poängen med tabellen är att mäta utfallet mot NAV *vid
         * förslagstillfället* (HEM-8). Körningen returnerar dessutom `Result.retry()` i det läget,
         * så hela skanningen inklusive dess källfrågor skulle köras om vid varje backoff-försök
         * (issue #75). Ren logik utan `CoroutineWorker`-beroende, av samma skäl som [refreshAll].
         *
         * **Undantaget är planskanningen efter en icke-forcerad uppdatering** ([refreshForced]
         * falskt): den hämtar bara inaktuella fonder, och en fond som avregistrerats hos källan är
         * inaktuell för alltid — hade misslyckandet stoppat planen räknades den aldrig om, trots
         * att alla innehav som *finns* har dagens kurs i cachen. Planen räknas då på cachen;
         * ett innehav helt utan kurs faller ur fördelningen och gör en tom plan icke-bevislig
         * (`conclusive`), så tom-markören är skyddad. Facit-ifyllnaden och bevakningarna
         * väntar som förut.
         */
        internal suspend fun runScans(
            refreshSucceeded: Boolean,
            /** Hämtade uppdateringen **alla** kurser (användarens "Räkna om")? Då gäller vakten fullt ut. */
            refreshForced: Boolean = false,
            scanComparisons: Boolean,
            scanSwitchPlan: Boolean,
            scanBenchmark: Boolean = false,
            /** Fyll på innehavsdatan ([scanExposures], issue #307) — kräver [fundExposureRepository]. */
            scanExposures: Boolean = false,
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            fundMetadataRepository: FundMetadataRepository,
            preferencesRepository: PreferencesRepository,
            suggestionRecordRepository: SuggestionRecordRepository,
            switchWatchRepository: SwitchWatchRepository,
            suggestionDismissalRepository: SuggestionDismissalRepository,
            /** Innehavsdatans cache (issue #307) — null: ingen genomlysning (testerna som inte gäller den). */
            fundExposureRepository: FundExposureRepository? = null,
            /**
             * Räkna om planen en gång till, **sist i körningen**, om en begäran
             * ([FundPriceRefreshScheduler.triggerSwitchPlanScan]) kommit in efter [startedAt] —
             * den begäran tappades av `KEEP`, oavsett om den kom under kursuppdateringen,
             * planskanningen eller de skanningar som följer; var någon av dem forcerad hämtas
             * kurserna först. Kom en begäran in efter den kollen köas **en** uppföljare
             * ([FundPriceRefreshScheduler.enqueueSwitchPlanFollowUp]), som gör sin egen koll.
             *
             * Fönstret mellan den sista kollen och att jobbet returnerar (några millisekunder,
             * utan I/O) täcks inte: en begäran just där tappas av KEEP och fångas först av nästa
             * begäran eller av backstopen (≤ 12 h). Accepterat — att stänga det hade krävt att
             * schemaläggaren själv höll kö, för ett fall som kräver två tryck inom samma
             * millisekunder.
             */
            rescanIfRequested: Boolean = false,
            now: () -> Long = System::currentTimeMillis,
            /** När jobbet började — tas i `doWork` **före** kursuppdateringen, så att begäranden under den också fångas. */
            startedAt: Long = now(),
            switchPlanScanRequestedSince: (epochMillis: Long) -> SwitchPlanScanRequest? = { null },
            enqueueSwitchPlanFollowUp: (force: Boolean) -> Unit = {},
            /** Notisen om väntande beslut (issue #311) — null: ingen notis (testerna som inte gäller den). */
            decisionNotice: DecisionNoticeHooks? = null
        ) {
            if (!refreshSucceeded) {
                if (scanSwitchPlan && !refreshForced) {
                    scanSwitchPlan(
                        transactionRepository,
                        fundPriceRepository,
                        fundMetadataRepository,
                        preferencesRepository,
                        suggestionRecordRepository,
                        suggestionDismissalRepository,
                        switchWatchRepository
                    )
                    // Planen räknades på cachen; en bevakning som snart går ut ska aviseras även när källan
                    // är nere (BYT-6). Läget läses ur samma cache som Beslut visar.
                    if (decisionNotice != null) notifyDecisions(preferencesRepository, decisionNotice)
                }
                return
            }
            if (scanComparisons) {
                scanComparisons(
                    transactionRepository,
                    fundPriceRepository,
                    fundMetadataRepository,
                    suggestionRecordRepository,
                    // Med en målportfölj visas inga billigare alternativ (NAV-9, ANA-10) – och ett råd som
                    // aldrig visats spelas inte in i Facit (SET-5).
                    recordFees = preferencesRepository.targetPortfolio.first() == null
                )
            }
            if (scanSwitchPlan) {
                scanSwitchPlan(
                    transactionRepository,
                    fundPriceRepository,
                    fundMetadataRepository,
                    preferencesRepository,
                    suggestionRecordRepository,
                    suggestionDismissalRepository,
                    switchWatchRepository
                )
                scanOutcomeNavs(transactionRepository, fundPriceRepository, suggestionRecordRepository)
                scanSwitchWatches(transactionRepository, fundPriceRepository, switchWatchRepository, preferencesRepository.switchWatchTtlDays.first())
            }
            if (scanBenchmark) {
                scanBenchmark(transactionRepository, fundPriceRepository, fundMetadataRepository, preferencesRepository)
            }
            if (scanSwitchPlan && rescanIfRequested) {
                rescanIfRequested(
                    now = now,
                    startedAt = startedAt,
                    switchPlanScanRequestedSince = switchPlanScanRequestedSince,
                    enqueueSwitchPlanFollowUp = enqueueSwitchPlanFollowUp,
                    transactionRepository = transactionRepository,
                    fundPriceRepository = fundPriceRepository,
                    fundMetadataRepository = fundMetadataRepository,
                    preferencesRepository = preferencesRepository,
                    suggestionRecordRepository = suggestionRecordRepository,
                    switchWatchRepository = switchWatchRepository,
                    suggestionDismissalRepository = suggestionDismissalRepository
                )
            }
            // Sist, och bara efter en planskanning: läget läses efter skanningarna, så ett byte
            // som just stängts eller ett förslag som just försvunnit aldrig aviseras (issue #311).
            if (scanSwitchPlan && decisionNotice != null) notifyDecisions(preferencesRepository, decisionNotice)
            // Innehavsdatan (#307) allra sist och isolerad: den är bara cache för genomlysningen, så den får
            // varken fördröja omräkningen och notisen eller fälla körningen (och ge en retry som hämtar alla
            // kurser igen). Ett fel per fond loggas och räknas i repositoryt; ett fel som fäller hela skanningen
            // (t.ex. läsningen av innehaven) loggas här – utan fonduppgifter – och allt prövas nästa backstop.
            if (scanExposures && fundExposureRepository != null) {
                suspendRunCatching { scanExposures(transactionRepository, fundPriceRepository, fundExposureRepository) }
                    .onFailure { Log.w(TAG, "Innehavsdatan kunde inte fyllas på – försöker nästa körning") }
            }
        }

        /** Omräkningen sist i [runScans] — se `rescanIfRequested` där. */
        private suspend fun rescanIfRequested(
            now: () -> Long,
            startedAt: Long,
            switchPlanScanRequestedSince: (epochMillis: Long) -> SwitchPlanScanRequest?,
            enqueueSwitchPlanFollowUp: (force: Boolean) -> Unit,
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            fundMetadataRepository: FundMetadataRepository,
            preferencesRepository: PreferencesRepository,
            suggestionRecordRepository: SuggestionRecordRepository,
            switchWatchRepository: SwitchWatchRepository,
            suggestionDismissalRepository: SuggestionDismissalRepository
        ) {
            val checkedAt = now()
            switchPlanScanRequestedSince(startedAt)?.let { request ->
                // Samma vakt som första nivån: en forcerad hämtning som misslyckas får inte spela
                // in facit mot gamla kurser — begäran lämnas till en uppföljare, vars eget
                // misslyckande ger `Result.retry()` med backoff.
                if (request.force && !refreshAll(transactionRepository, fundPriceRepository, force = true)) {
                    enqueueSwitchPlanFollowUp(true)
                    return
                }
                scanSwitchPlan(
                    transactionRepository,
                    fundPriceRepository,
                    fundMetadataRepository,
                    preferencesRepository,
                    suggestionRecordRepository,
                    suggestionDismissalRepository,
                    switchWatchRepository
                )
            }
            switchPlanScanRequestedSince(checkedAt)?.let { request -> enqueueSwitchPlanFollowUp(request.force) }
        }

        /**
         * Notisen om ett väntande beslut (issue #311): läget ur [pendingDecisions] (samma källa som
         * Beslut och flikmärket), dagens datum och loggen över vad som redan sagts till
         * [DecisionNoticePlanner], som svarar med högst en notis.
         *
         * Gör **ingenting** när notiser är avslagna eller behörigheten saknas — loggen skrivs inte
         * och inställningen rörs inte, så en återställd backup på en ny telefon (inställningen på,
         * ingen behörighet) inte tappar valet. Loggen skrivs bara när notisen faktiskt visades
         * eller inget skulle visas; en notis som systemet vägrade sägs igen nästa körning.
         */
        internal suspend fun notifyDecisions(preferencesRepository: PreferencesRepository, hooks: DecisionNoticeHooks) {
            if (!preferencesRepository.notificationsEnabled.first() || !hooks.canPost()) return
            val pending = hooks.pendingDecisions()
            val log = preferencesRepository.decisionNoticeLog.first()
            val plan = DecisionNoticePlanner.plan(noticeInput(pending), log, hooks.today())
            val shown = plan.notice?.let(hooks.post) ?: true
            if (shown && plan.log != log) preferencesRepository.setDecisionNoticeLog(plan.log)
        }

        /**
         * [DecisionNoticePlanner.Input] ur läget på Beslut. Förslagen är de rader listan "Byten" räknar
         * som väntande ([SwitchRow.Suggested.waiting]) — ett pågående eller kvitterat förslag aviseras inte — och ett
         * säljråd mot målportföljen som inte är avstått (ANA-17).
         */
        internal fun noticeInput(pending: PendingDecisions) = DecisionNoticePlanner.Input(
            proposalKeys = pending.switches.active
                .filterIsInstance<SwitchRow.Suggested>()
                .filter { it.waiting }
                .mapTo(mutableSetOf()) { row ->
                    val suggestion = row.suggestion
                    if (row.cheaper != null) {
                        DecisionNoticePlanner.feeKey(suggestion.sellIsin, suggestion.buyIsin)
                    } else {
                        DecisionNoticePlanner.planKey(suggestion.sellIsin, suggestion.buyIsin)
                    }
                }
                .apply { if (pending.targetAdvice?.rebalanceWaiting == true) add(DecisionNoticePlanner.REBALANCE_KEY) },
            waitingCount = pending.count,
            watches = pending.openWatches.map { DecisionNoticePlanner.Watch(it.watchId, it.daysWaiting) },
            ttlDays = pending.watchTtlDays
        )

        /**
         * Väljer och håller Jämförelsens referenser färska (issue #359: världsindex, räntan,
         * Stockholmsbörsen och det egna valet; förut Hems indexjämförelse, HEM-10/#96) — fonder appen aldrig ägt, som därför inte nås av [refreshAll]. Samma väg som
         * [scanOutcomeNavs] använder: kurserna cachas under ISIN:et som fondnyckel
         * (`findFundByIsin` ger per kontrakt `Fund.fundId == isin`, TP-13/TP-14).
         *
         * Valet görs **en gång** och sparas sedan
         * ([se.kodhast.fonder.data.datastore.PreferencesRepository.benchmark]). Att välja om
         * vid varje körning hade låtit en katalogändring byta referensfond bakom ryggen på
         * användaren och rita om hela jämförelsekurvan utan att något hänt i portföljen — och
         * kostat en källfråga i onödan varje gång. Sedan issue #101 är referensen dessutom en
         * viktad blandning, se [resolveBenchmark].
         *
         * Utan transaktioner finns ingen portfölj att jämföra och ingen historikhorisont att
         * hämta mot: då görs ingenting alls, inte ens valet.
         */
        internal suspend fun scanBenchmark(
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            fundMetadataRepository: FundMetadataRepository,
            preferencesRepository: PreferencesRepository
        ) {
            val transactions = transactionRepository.observeTransactions().first()
            if (transactions.isEmpty()) return

            // Jämförelse (issue #359) visar världsindex, räntan, Stockholmsbörsen och det egna valet
            // (issue #102) bredvid varandra, så alla hålls färska – det egna valet ersätter inte längre
            // appens. Varje referens väljs en gång och sparas; det egna valet kostar ingen källfråga.
            val world = preferencesRepository.benchmark.first().ifEmpty {
                resolveBenchmark(transactionRepository, fundPriceRepository, fundMetadataRepository)
                    ?.also { preferencesRepository.setBenchmark(it) }
                    .orEmpty()
            }
            val firstPurchase = transactions.minOf { it.epochDay }
            val stored = preferencesRepository.singleReferences.first()
            val singles = IndexBenchmarkSelector.Kind.entries.mapNotNull { kind ->
                stored[kind] ?: IndexBenchmarkSelector
                    .selectSingle(kind, fundMetadataRepository.query(IndexBenchmarkSelector.queryFor(kind)), firstPurchase)
                    ?.isin
                    ?.also { preferencesRepository.setSingleReference(kind, it) }
            }
            val chosen = preferencesRepository.chosenBenchmarkIsin.first()
            val isins = (world.map { it.isin } + singles + listOfNotNull(chosen)).distinct()
            if (isins.isEmpty()) return

            // Sedan portföljens första köp: Jämförelsens period "Allt" speglar *varje*
            // insättning, och en kortare period behöver bara en del av samma historik.
            val since = LocalDate.ofEpochDay(firstPurchase)
            isins.forEach { isin ->
                fundPriceRepository.refreshSince(isin, isin, since)
            }
        }

        /**
         * Väljer referensblandningen (HEM-10, issue #101) — aktieandelen ur portföljens egen
         * fondtypsfördelning (POR-9), och sedan en billig indexfond per behövd del.
         *
         * Två källfrågor i stället för en, men bara den **första** gången: valet sparas, och
         * nästa körning hoppar direkt till att hålla kurserna färska. Räntefrågan hoppas över
         * helt för en ren aktieportfölj, som är normalfallet.
         */
        private suspend fun resolveBenchmark(
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            fundMetadataRepository: FundMetadataRepository
        ): List<BenchmarkComponentRef>? {
            val funds = transactionRepository.observeFunds().first()
            val holdings = PortfolioCalc.computeHoldings(funds, transactionRepository.observeTransactions().first())
            if (holdings.isEmpty()) return null

            val prices = fundPriceRepository.observeLatestPrices(holdings.map { it.fund.fundId }).first()
            val enriched = PortfolioCalc.withCurrentValue(holdings, prices)
            val metadataByIsin = fundMetadataRepository.metadataFor(enriched.mapNotNull { it.fund.isin })
            val exposure = PortfolioExposureCalc.compute(enriched, metadataByIsin)
            val split = IndexBenchmarkSelector.exposureSplit(exposure.byType)

            val equityCandidates = fundMetadataRepository.query(IndexBenchmarkSelector.EQUITY_QUERY)
            val bondCandidates = if (1.0 - split.equityShare >= IndexBenchmarkSelector.MIN_COMPONENT_WEIGHT) {
                fundMetadataRepository.query(IndexBenchmarkSelector.BOND_QUERY)
            } else {
                emptyList()
            }

            val benchmark = IndexBenchmarkSelector.select(equityCandidates, bondCandidates, split.equityShare) ?: return null
            return benchmark.components.map { BenchmarkComponentRef(isin = it.metadata.isin, weight = it.weight) }
        }

        /**
         * Fyller på fondernas innehav, länder och branscher (genomlysningen, issue #307) för de fonder
         * portföljen **äger** — en såld eller bara bevakad fond hör inte till vad portföljen äger. Störst
         * innehavsvärde först, så de fonder som väger mest i genomlysningen fylls först; ett innehav utan
         * kurs kommer sist. Högst [MAX_EXPOSURE_FETCHES_PER_RUN] fonder per körning, och bara de vars
         * uppgift saknas eller är äldre än TTL:en ([FundExposureRepository.refreshIfStale]) — en färsk
         * cache kostar inget anrop.
         *
         * Till källan går bara fondens id, aldrig andelar eller belopp: värdet används bara för ordningen.
         *
         * @return antalet fonder som prövades mot källan.
         */
        internal suspend fun scanExposures(
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            fundExposureRepository: FundExposureRepository,
            today: LocalDate = LocalDate.now()
        ): Int {
            val funds = transactionRepository.observeFunds().first().filter { it.isin != null }
            if (funds.isEmpty()) return 0
            val holdings = PortfolioCalc.computeHoldings(funds, transactionRepository.observeTransactions().first())
            if (holdings.isEmpty()) return 0
            val prices = fundPriceRepository.observeLatestPrices(holdings.map { it.fund.fundId }).first()
            val byValue = PortfolioCalc.withCurrentValue(holdings, prices).sortedByDescending { it.currentValue ?: -1.0 }
            return fundExposureRepository.refreshIfStale(byValue.map { it.fund }, MAX_EXPOSURE_FETCHES_PER_RUN, today)
        }

        /**
         * Håller kurscachen färsk för de **köpkandidater** facit (SET-5, issue #80) ska
         * utvärderas mot — fonder appen aldrig ägt och som därför inte nås av [refreshAll].
         * Utan den här ifyllnaden hade facit-skärmen behövt hämta dem själv vid varje öppning,
         * och en historik på hundratals förslag gör den kostnaden orimlig (samma skäl som
         * lägger HEM-6/HEM-8 här i stället för på skärmen).
         *
         * Gated av [KEY_SCAN_SWITCH_PLAN], inte av en egen nyckel: det är samma HEM-8-familj,
         * samma budgetresonemang och samma backstop — en till input-nyckel hade bara gett två
         * flaggor som alltid sätts ihop.
         *
         * Säljsidan hoppas över: den är per definition en bevakad fond, vars kurs [refreshAll]
         * redan uppdaterat under fondens *egen* fundId. Att hämta den igen via ISIN-vägen hade
         * kostat ett nätverksanrop till och lagt en dubblettrad i cachen under en annan nyckel.
         *
         * Nyast först och högst [MAX_OUTCOME_NAVS_PER_RUN] per körning — samma inkrementella
         * princip som [scanComparisons]. En lång historik blir därför komplett över några dygns
         * bakgrundskörningar i stället för i en dyr engångs-burst.
         */
        internal suspend fun scanOutcomeNavs(
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            suggestionRecordRepository: SuggestionRecordRepository,
            today: LocalDate = LocalDate.now()
        ) {
            val history = suggestionRecordRepository.observeHistory().first()
            if (history.isEmpty()) return

            val trackedIsins = transactionRepository.observeFunds().first().mapNotNull { it.isin }.toSet()
            val targets = history.map { it.buyIsin }
                .filterNot { it in trackedIsins }
                .distinct()
                .take(MAX_OUTCOME_NAVS_PER_RUN)

            targets.forEach { isin -> refreshCandidate(isin, fundPriceRepository, today) }
        }

        /**
         * Håller pågående byten (ANA-12, issue #114) aktuella: stänger utgångna bevakningar och
         * fyller på kandidaternas senast kända NAV, så Hems kort (HEM-11) kan peka ut ledaren
         * **utan nätverk** när skärmen ritas.
         *
         * Gated av [KEY_SCAN_SWITCH_PLAN], inte av en egen nyckel — samma familj, samma
         * budgetresonemang och samma backstop som [scanOutcomeNavs].
         *
         * Kurserna cachas under ISIN:et som fondnyckel, precis som facits köpsida: det är samma
         * sorts fond (en appen aldrig ägt) och samma väg in. Det motsäger inte ANA-11 —
         * *diagrammets* historik hämtas fortfarande utan att cachas — men en enskild senaste kurs
         * måste finnas lokalt för att kortet ska kunna säga något alls i vila.
         *
         * Redan bevakade fonder hoppas över: deras kurs uppdateras redan av [refreshAll] under
         * fondens egen `fundId`, och en hämtning till hade lagt en dubblettrad under en annan nyckel.
         */
        internal suspend fun scanSwitchWatches(
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            switchWatchRepository: SwitchWatchRepository,
            ttlDays: Long,
            today: LocalDate = LocalDate.now()
        ) {
            switchWatchRepository.expireStale(today, ttlDays)

            val open = switchWatchRepository.observeOpen().first()
            if (open.isEmpty()) return

            val trackedIsins = transactionRepository.observeFunds().first().mapNotNull { it.isin }.toSet()
            open.flatMap { watch -> watch.candidates.map { it.isin } }
                .filterNot { it in trackedIsins }
                .distinct()
                .take(MAX_WATCH_NAVS_PER_RUN)
                .forEach { isin -> refreshCandidate(isin, fundPriceRepository, today) }
        }

        /**
         * Ren logik utan `CoroutineWorker`-beroende, så den kan enhetstestas direkt (issue:
         * kodgranskning fann att den dagliga uppdateringen aldrig hämtade kurser för
         * ISIN-matchade fonder, se KRAVLISTA TP-14 — [FundPriceRepository.refresh] nycklas på
         * Handelsbankens FundId, som ISIN-matchade fonder saknar).
         *
         * Fonder med känt ISIN ([se.kodhast.fonder.domain.model.Fund.isin] != null, t.ex.
         * fonder från andra fondbolag matchade via [FundPriceRepository.findFundByIsin])
         * uppdateras via [FundPriceRepository.refreshSince] i stället för [FundPriceRepository.refresh]
         * — annars nås de aldrig av den dagliga uppdateringen (samma gren som
         * `FondDetaljViewModel`/`ImportHoldingsViewModel` redan använder).
         *
         * @param force hoppar över [isPriceStale]-gaten och uppdaterar alla bevakade fonder,
         *   oavsett om cachen redan är aktuell (TP-17, den manuella "Uppdatera nu"-knappen, SET-2).
         *   Annars uppdateras bara fonder vars cachade kurs faktiskt är inaktuell — gör den
         *   periodiska backstopen billig (inget nätverksanrop när kursen redan är färsk).
         * @return true om det inte finns några bevakade fonder, om ingen fond var inaktuell, eller
         *   om minst en fonds uppdatering lyckades — false bara om samtliga (inaktuella) fonder
         *   misslyckades (troligen ett tillfälligt nätverksfel), så [CoroutineWorker.Result.retry]
         *   kan användas i stället för att vänta på nästa schemalagda körning.
         */
        internal suspend fun refreshAll(
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            force: Boolean = false
        ): Boolean {
            val funds = transactionRepository.observeFunds().first()
            if (funds.isEmpty()) return true

            val targets = if (force) funds else funds.filter { fundPriceRepository.isPriceStale(it.fundId) }
            if (targets.isEmpty()) return true

            val earliestPurchaseByFund = transactionRepository.observeTransactions().first()
                .groupBy { it.fundId }
                .mapValues { (_, txs) -> LocalDate.ofEpochDay(txs.minOf { it.epochDay }) }

            var anySuccess = false
            val today = LocalDate.now()
            targets.forEach { fund ->
                val isin = fund.isin
                // Samma horisont som Hem, Portfölj och Fonddetalj läser analysen från (issue
                // #214): första transaktionen eller tre år bakåt, det som ligger tidigast — även för en
                // bevakad men aldrig köpt fond, vars snittlinje och signaler också handlar om
                // fondens kurs. Repositoryt backfillar bara när cachen inte redan når dit (TP-18).
                val since = FundAnalysisCalc.analysisHistoryStart(earliestPurchaseByFund[fund.fundId], today)
                // Villkoret är **bara** `isin != null`. Med ett extra villkor på köphistorik föll
                // en fond vars fundId *är* dess ISIN (findFundByIsin-vägen, TP-13/TP-14) men som
                // saknar transaktioner ner i else-grenen, där `refresh` frågar fondlista med
                // ISIN:et som fondnyckel utan ISIN-fallback — samma dödläge som issue #75 punkt 2
                // beskrev, och fonden fick aldrig någon kurs. `refreshSince` når fonden via
                // ISIN-kedjan även när den saknar plattformskod.
                val success = if (isin != null) {
                    fundPriceRepository.refreshSince(fund.fundId, isin, since)
                } else {
                    fundPriceRepository.refresh(fund.fundId, since)
                }
                if (success) anySuccess = true
            }
            return anySuccess
        }

        /**
         * Fyller inkrementellt på den persisterade billigare-alternativ-jämförelsen (ANA-9/HEM-6,
         * issue #61) **och** spelar in de visade alternativen i facit (SET-5, issue #91/#93).
         * Innehav utan ISIN kan aldrig jämföras (samma princip som [PortfolioFeeCalc.compute]s
         * `unknownFeeCount`) och utelämnas, liksom ETF:er (issue #304). Ren logik utan `CoroutineWorker`-beroende, samma
         * mönster som [refreshAll].
         *
         * De två passen har **skilda urval**, och det är hela poängen (issue #93):
         *
         * - *Omskanningen* är dyr (källfråga + budgeterad köpbarhetsverifiering) och gäller
         *   därför bara innehav vars jämförelse hunnit bli inaktuell — högst
         *   [MAX_COMPARISONS_PER_RUN] per körning, störst värde först.
         * - *Inspelningen* gäller **alla** innehav med ett sparat jämförelseresultat, oavsett
         *   vem som räknade fram det. Fondkortet kör samma jämförelse vid varje skärmöppning och
         *   stämplar då `comparisonResolvedAtEpochDay`, så hängde inspelningen på omskanningens
         *   urval blev just de fonder användaren tittar på permanent överhoppade — kvitteringen
         *   dök aldrig upp för dem. Ett råd spelas in för att det **gavs**, inte för att det
         *   råkade räknas om här.
         *
         * [se.kodhast.fonder.data.repository.FundMetadataRepository.suggestCheaperAlternatives]
         * gör själva jämförelsen (och skriver resultatet) och degraderar redan tyst vid nätverksfel
         * — inget här behöver fånga fel för att undvika en krascha-worker.
         */
        internal suspend fun scanComparisons(
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            fundMetadataRepository: FundMetadataRepository,
            suggestionRecordRepository: SuggestionRecordRepository,
            today: LocalDate = LocalDate.now(),
            /** Körnings-id som grupperar den här skanningens rader — se [SuggestionRecord.batchEpochMillis]. */
            batchEpochMillis: Long = System.currentTimeMillis(),
            /**
             * Spela in de visade alternativen i facit — falskt med en målportfölj (SET-12), då inga
             * billigare alternativ visas. Jämförelsen räknas och sparas ändå.
             */
            recordFees: Boolean = true
        ) {
            // En ETF kan aldrig jämföras (källans avgift och taggar saknas, issue #304): den tas inte
            // med, så den varken kostar uppslag eller tar en av körningens MAX_COMPARISONS_PER_RUN platser.
            val funds = transactionRepository.observeFunds().first().filter { it.isin != null && it.instrumentType != InstrumentType.ETF }
            if (funds.isEmpty()) return

            val holdings = PortfolioCalc.computeHoldings(funds, transactionRepository.observeTransactions().first())
            if (holdings.isEmpty()) return

            val prices = fundPriceRepository.observeLatestPrices(holdings.map { it.fund.fundId }).first()
            val withValue = PortfolioCalc.withCurrentValue(holdings, prices)
            val metadataByIsin = fundMetadataRepository.metadataFor(holdings.mapNotNull { it.fund.isin })

            val comparable = withValue
                .filter { it.fund.isin != null && it.currentValue != null }
                .sortedByDescending { it.currentValue }

            val rescanTargets = comparable
                .filter { holding ->
                    val resolvedAt = metadataByIsin[holding.fund.isin]?.comparisonResolvedAtEpochDay
                    resolvedAt == null || FundMetadataFreshness.isStale(resolvedAt, today, FundMetadataFreshness.COMPARISON_TTL_DAYS)
                }
                .take(MAX_COMPARISONS_PER_RUN)

            // Omskanningens färska svar går före den sparade listan: metadataByIsin lästes innan
            // den här körningen skrev något, och ska inte spela in gårdagens kandidater.
            val rescanned = rescanTargets.associate { holding ->
                val sellIsin = holding.fund.isin!!
                val alternatives = fundMetadataRepository.suggestCheaperAlternatives(sellIsin, holding.currentValue!!)
                sellIsin to alternatives?.map { it.candidate.isin }
            }

            if (!recordFees) return
            recordFeeSwitches(
                comparable = comparable,
                shownIsinsFor = { sellIsin ->
                    // null i `rescanned` = jämförelsen kunde inte göras just nu (fonden saknar
                    // känd avgift eller källan svarade inte). Då spelas inget in för den — men
                    // den sparade listan får inte heller läsas, för den hör till ett resultat
                    // körningen just försökte ersätta.
                    if (sellIsin in rescanned) {
                        rescanned[sellIsin].orEmpty()
                    } else {
                        metadataByIsin[sellIsin]?.shownAlternativeIsins.orEmpty()
                    }
                },
                prices = prices,
                fundPriceRepository = fundPriceRepository,
                suggestionRecordRepository = suggestionRecordRepository,
                today = today,
                batchEpochMillis = batchEpochMillis
            )
        }

        /**
         * Spelar in avgiftsbytena (ANA-9) i facit (SET-5, issue #91) — samma tabell och samma
         * utgångsläge som bytesplanens rader, men med [SuggestionKind.FEE] så de två sorterna
         * kan mätas var för sig och Hems bytesplan aldrig ser dem.
         *
         * **Varje visat alternativ** får en egen rad (issue #93), inte bara det billigaste: de
         * tre alternativen är varandras alternativ, och vilket som helst kan vara det användaren
         * faktiskt byter till. Spelades bara det översta in gick de andra två aldrig att
         * kvittera, och facit kunde inte mäta ett byte som faktiskt gjordes.
         *
         * Skillnaden mot ett riskplansbyte är beloppet: ett avgiftsbyte avser **hela**
         * positionen (man byter andelsklass/fond, inte en del av den), medan planens byte
         * storleksbestäms till gapet (issue #75).
         *
         * Saknas endera NAV — eller ett NAV-par från **samma dag** ([resolveSameDayNavs], issue #197) —
         * spelas raden **inte** in. Utfallet mäts mot just de kurserna ([SwitchOutcomeCalc]), så en
         * halv rad vore en rad som aldrig kan utvärderas — och den skulle ändå räknas i "antal givna råd".
         */
        private suspend fun recordFeeSwitches(
            comparable: List<Holding>,
            shownIsinsFor: (String) -> List<String>,
            prices: Map<String, FundPrice>,
            fundPriceRepository: FundPriceRepository,
            suggestionRecordRepository: SuggestionRecordRepository,
            today: LocalDate,
            batchEpochMillis: Long
        ) {
            var budget = MAX_FEE_RECORDINGS_PER_RUN
            for (holding in comparable) {
                if (budget == 0) return
                val sellIsin = holding.fund.isin ?: continue
                val sellPrice = prices[holding.fund.fundId] ?: continue

                for (buyIsin in shownIsinsFor(sellIsin)) {
                    if (budget == 0) return
                    // Dedupen först: en redan inspelad rad ska varken kosta ett nätverksanrop
                    // eller ta en plats i budgeten från ett innehav som ännu inte hunnit med.
                    if (suggestionRecordRepository.hasRecordedToday(sellIsin, buyIsin, today.toEpochDay(), SuggestionKind.FEE)) continue
                    val nav = resolveSameDayNavs(holding.fund.fundId, sellPrice, buyIsin, fundPriceRepository, today) ?: continue

                    suggestionRecordRepository.record(
                        SuggestionRecord(
                            suggestedAtEpochDay = today.toEpochDay(),
                            // Ingen girig, sekventiell plan finns för ett avgiftsbyte — platsen
                            // är meningslös här och räknas därför inte i facits `byPlanIndex`
                            // (SET-5). Alternativens inbördes ordning bärs av listan i
                            // `fund_metadata`, inte av den här kolumnen.
                            planIndex = 0,
                            sellIsin = sellIsin,
                            buyIsin = buyIsin,
                            sellNavAtSuggestion = nav.sellNav,
                            buyNavAtSuggestion = nav.buyNav,
                            switchValueKr = holding.currentValue,
                            batchEpochMillis = batchEpochMillis,
                            kind = SuggestionKind.FEE,
                            navEpochDay = nav.epochDay
                        )
                    )
                    budget--
                }
            }
        }

        /**
         * Räknar fram bytesplanen (SwitchPlanCalc, HEM-8/issue #70) och spelar in varje nytt
         * byte i facit ([SuggestionRecordRepository]) — ren logik utan `CoroutineWorker`-
         * beroende, samma mönster som [refreshAll]/[scanComparisons]. Ingen plan alls utan
         * kontotyp ISK/KF (SET-4) eller utan satt riskprofil (SET-3/#71) — appen gissar aldrig
         * någotdera — och ingen med en målportfölj (SET-12), då Beslut inte visar planförslag, eller med reglaget
         * Bytesförslag mot riskprofilen av (SET-14, förvalet).
         *
         * Sedan issue #143 tas aktiva avståenden (HEM-14) ur kandidatmängden innan den giriga
         * loopen, och sedan issue #144 räknas **likvid som väntar på köp** (BYT-3,
         * [SwitchPlanCalc.pendingProceedsByLevel]) som värde på bevakningens målnivå — därför kan
         * planen räknas om efter varje transaktion ([se.kodhast.fonder.domain.usecase.RecordTransaction])
         * utan att föreslå nästa sälj för ett gap som ett sälj redan finansierat.
         *
         * Skanningen körs efter varje avstående och ångrat avstående, alltså flera gånger per
         * dygn, och inspelningen är därför **per plan**: ett par som redan spelats in i dag
         * **flyttas** till den nya körningen ([SuggestionRecordRepository.commitBatch]) i stället
         * för att spelas in igen — facit (SET-5) räknar varje råd en gång per dag, och den senaste
         * körningen är ändå komplett från `planIndex 0`. Bara nya par kostar ett NAV-uppslag. Ger
         * omräkningen en **tom** plan spelas inget in; i stället sätts
         * [PreferencesRepository.setSwitchPlanEmptiedAt], som gör den senast inspelade körningen
         * inaktuell — annars stod "Sälj X" kvar i upp till `PLAN_TTL_DAYS` efter att bytet gjorts.
         * Markören sätts **bara när planen bevisligen är tom** ur känd data (ingen nivå avviker,
         * eller allt är avstått) — inte när metadata eller kandidater saknas för att källan inte
         * svarade; då lämnas den inspelade planen orörd, som förut.
         *
         * Flytt och inspelning görs **atomärt**. Kan steg 0 inte spelas in (kandidatens NAV gick inte
         * att lösa upp) skrivs ingenting och den gamla körningen rörs inte alls — en ny körning utan
         * steg 0 hade fått Beslut att visa ingen plan. Kan ett **senare** steg inte spelas in hoppas
         * bara det över; de följande stegen skrivs ändå med sin egen `planIndex` (rangen i planen),
         * så facit inte tappar dem. Beslut visar ändå bara det obrutna prefixet
         * ([se.kodhast.fonder.domain.usecase.SwitchPlanResolver]), så luckan blir aldrig ett råd.
         *
         * Köpkandidatens NAV ([Holding.currentValue] finns bara för redan bevakade fonder)
         * löses upp här, inte i [se.kodhast.fonder.ui.hem.HemViewModel] — precis den
         * nätverkskostnaden (ISIN-uppslag + kursuppdatering för en fond appen aldrig ägt) är
         * skälet till att facit-inspelningen ligger på backstopen och inte körs live vid varje
         * öppning av Hem, se [KEY_SCAN_SWITCH_PLAN].
         */
        internal suspend fun scanSwitchPlan(
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            fundMetadataRepository: FundMetadataRepository,
            preferencesRepository: PreferencesRepository,
            suggestionRecordRepository: SuggestionRecordRepository,
            suggestionDismissalRepository: SuggestionDismissalRepository,
            switchWatchRepository: SwitchWatchRepository,
            /**
             * Dagens datum och körnings-id:t ([SuggestionRecord.batchEpochMillis]) läses **inuti**
             * låset: en skanning som väntat på en annan ska skriva med ett id som är nyare än
             * den förras, annars blev den nyaste planen den som visas som äldst — och ett
             * datum från före midnatt hade dedupat mot fel dag.
             */
            calendar: () -> LocalDate = LocalDate::now,
            clock: () -> Long = System::currentTimeMillis
        ) = switchPlanScanMutex.withLock {
            val today = calendar()
            val batchEpochMillis = clock()
            if (preferencesRepository.accountType.first() != AccountType.ISK_KF) return@withLock
            // Med en målportfölj (SET-12) visas inga planförslag (NAV-9) – ett förslag som aldrig visats
            // spelas inte in i Facit (SET-5). Planen som spelades in före målet visas aldrig igen – den görs
            // inaktuell när målet tas bort (PreferencesRepository.clearTargetPortfolio) – men facit gallras
            // som vanligt, annars växte det obegränsat så länge målet finns.
            // Reglaget Bytesförslag mot riskprofilen (SET-14) av – förval: ingen plan räknas, inga kandidater söks och inget
            // spelas in. Facit mäter redan inspelade rader vidare (scanOutcomeNavs) och gallras som vanligt.
            if (preferencesRepository.targetPortfolio.first() != null || !preferencesRepository.switchPlanEnabled.first()) {
                suggestionRecordRepository.prune(today)
                return@withLock
            }
            val riskProfile = preferencesRepository.riskProfile.first() ?: return@withLock
            val targetAllocation = riskProfile.effectiveAllocation
            if (targetAllocation.isEmpty()) return@withLock

            val plan = computeSwitchPlan(
                transactionRepository,
                fundPriceRepository,
                fundMetadataRepository,
                suggestionDismissalRepository,
                suggestionRecordRepository,
                switchWatchRepository,
                targetAllocation,
                today,
                preferencesRepository.switchWatchTtlDays.first()
            )
            if (plan.switches.isEmpty()) {
                // Tom plan: bytet är gjort eller behovet borta. Går inte att spela in som rader —
                // markören gör den senaste körningen inaktuell för resolvern. Men bara när tomheten
                // är ett svar ur känd data; saknas indata lämnas den inspelade planen i fred.
                if (plan.conclusive) preferencesRepository.setSwitchPlanEmptiedAt(batchEpochMillis)
                suggestionRecordRepository.prune(today)
                return@withLock
            }

            // Bestäm först vad som kan skrivas — allt utom de steg som saknar NAV, och ingenting utan
            // steg 0 — och skriv sedan allt i en transaktion.
            val recordedToday = suggestionRecordRepository.observeRecent(SuggestionKind.RISK_PLAN, today.toEpochDay()).first()
            val moves = mutableListOf<SuggestionRecordRepository.BatchMove>()
            val inserts = mutableListOf<SuggestionRecord>()
            for ((index, switch) in plan.switches.withIndex()) {
                // Utan steg 0 skrivs ingen körning alls; ett senare steg som inte går att spela in
                // hoppas över, och resten av planen behåller sina platser.
                val sellIsin = switch.sellFund.isin ?: if (index == 0) break else continue

                // Samma par redan inspelat i dag → flytta raden till den här körningen (nyaste om flera).
                val existing = recordedToday
                    .filter { it.sellIsin == sellIsin && it.buyIsin == switch.buyIsin }
                    .maxWithOrNull(compareBy({ it.batchEpochMillis }, { it.id }))
                // Kandidaterna följer den här körningen, även för en flyttad rad (issue #239).
                val candidates = suggestionCandidatesOf(switch)
                if (existing != null) {
                    moves += SuggestionRecordRepository.BatchMove(existing.id, batchEpochMillis, index, switch.sellValueKr, candidates)
                    continue
                }

                // Säljfondens NAV läses direkt ur kurscachen. Att härleda det som
                // `currentValue / netShares` gav exakt samma tal via en division som krävde en
                // nollvakt och införde flyttalsfel utan vinst (issue #75, punkt 9).
                // Båda kurserna från samma dag (issue #197): säljfondens senaste kurs kan vara gårdagens
                // när köpkandidatens just hämtats, och då mätte facit två olika perioder.
                val sellPrice = plan.prices[switch.sellFund.fundId] ?: if (index == 0) break else continue
                val nav = resolveSameDayNavs(switch.sellFund.fundId, sellPrice, switch.buyIsin, fundPriceRepository, today)
                    ?: if (index == 0) break else continue

                inserts += SuggestionRecord(
                    suggestedAtEpochDay = today.toEpochDay(),
                    planIndex = index,
                    sellIsin = sellIsin,
                    buyIsin = switch.buyIsin,
                    sellNavAtSuggestion = nav.sellNav,
                    buyNavAtSuggestion = nav.buyNav,
                    switchValueKr = switch.sellValueKr,
                    batchEpochMillis = batchEpochMillis,
                    navEpochDay = nav.epochDay,
                    candidates = candidates
                )
            }
            if (moves.isNotEmpty() || inserts.isNotEmpty()) {
                suggestionRecordRepository.commitBatch(moves, inserts)
                // En icke-tom körning är skriven: markören från en tidigare tom körning får inte
                // dölja den — resolvern jämför annars två väggklocke-id:n, och en klocka som
                // ställts bakåt hade gömt den nya planen tills färskhetsgränsen.
                preferencesRepository.clearSwitchPlanEmptiedAt()
            }

            // Tak mot obegränsad tillväxt — se SuggestionRecordRepository.prune. Körs efter
            // inspelningen, så dagens rader aldrig kan falla offer för sin egen gallring.
            suggestionRecordRepository.prune(today)
        }

        /**
         * Bytets alternativ ([SwitchPlanCalc.Switch.alternatives]) som sparade kandidater (HEM-8,
         * issue #239) — fondens fakta kopieras ur kandidatens metadata nu, så infokortet visar
         * fonden som den såg ut när rådet gavs.
         */
        private fun suggestionCandidatesOf(switch: SwitchPlanCalc.Switch): List<SuggestionCandidate> = switch.alternatives.mapIndexed { position, candidate ->
            val metadata = candidate.metadata
            SuggestionCandidate(
                isin = metadata.isin,
                name = metadata.name,
                position = position,
                totalFee = metadata.totalFee,
                risk = metadata.risk,
                category = metadata.category,
                fundType = metadata.fundType,
                companyName = metadata.companyName,
                developmentOneYear = candidate.twelveMonthReturn
            )
        }

        /**
         * Den framräknade planen och kurserna den räknades på. [conclusive] skiljer "ingen plan"
         * ur känd data från "kunde inte räkna": saknas metadata för ett innehav eller kandidater
         * för en underviktad nivå kan källan ha varit nere, och en tom plan då är inget svar.
         */
        private class ComputedPlan(val switches: List<SwitchPlanCalc.Switch>, val prices: Map<String, FundPrice>, val conclusive: Boolean)

        private suspend fun computeSwitchPlan(
            transactionRepository: TransactionRepository,
            fundPriceRepository: FundPriceRepository,
            fundMetadataRepository: FundMetadataRepository,
            suggestionDismissalRepository: SuggestionDismissalRepository,
            suggestionRecordRepository: SuggestionRecordRepository,
            switchWatchRepository: SwitchWatchRepository,
            targetAllocation: Map<Int, Double>,
            today: LocalDate,
            ttlDays: Long
        ): ComputedPlan {
            val none = ComputedPlan(emptyList(), emptyMap(), conclusive = true)
            // Innehav, kurser, metadata och likviden som väntar på köp (BYT-3) — samma läsväg som
            // målnivåns förval (SwitchPlanInputs), så de två aldrig mäter gapen olika.
            val inputs = SwitchPlanInputs.load(
                transactionRepository,
                fundPriceRepository,
                switchWatchRepository,
                suggestionRecordRepository,
                today,
                ttlDays,
                metadataFor = fundMetadataRepository::metadataFor
            )
            if (inputs.holdings.isEmpty()) return none
            val withValue = inputs.holdings
            val prices = inputs.prices
            val heldIsins = inputs.heldIsins
            val metadataByIsin = inputs.metadataByIsin
            val pendingProceeds = inputs.pendingProceedsByLevel

            // Avstådda par (HEM-14) — ur cachen, inget nätverk.
            val excludedPairs = SuggestionDismissals.activeKeys(suggestionDismissalRepository.observeAll().first(), today)
                .filter { it.kind == SuggestionKind.RISK_PLAN }
                .mapTo(mutableSetOf()) { it.sellIsin to it.buyIsin }

            // Bara **underviktade** nivåer, inte varje nivå i målfördelningen: gapen räknas ur
            // redan känd data utan nätverk, medan varje nivå kostar en källfråga plus upp till
            // MAX_SWITCH_VERIFICATION_ATTEMPTS köpbarhetsuppslag. En femnivåfördelning gav
            // tidigare 5 frågor och upp till 50 verifieringar var 12:e timme, för nivåer planen
            // ändå aldrig skulle röra — i strid med den budget KEY_SCAN_SWITCH_PLAN
            // dokumenterar (issue #75, punkt 4).
            // Bevisligen tomt kräver att varje innehav kunde klassificeras (risknivå) och värderas
            // — ett saknat svar från källan eller en saknad kurs gör ett innehav oklassificerat,
            // och gapen är då räknade på en halv portfölj. Avgiften krävs **inte**: ett innehav
            // utan avgift räknas med i sin nivås vikt (SwitchPlanCalc, #75), så gapen är riktiga;
            // det kan bara inte säljas, och en fond som saknar avgift i källan är ett bestående
            // läge — hade det hållit markören tillbaka stod en gammal plan kvar för alltid.
            val metadataComplete = heldIsins.all { metadataByIsin[it]?.risk != null } && withValue.all { it.currentValue != null }

            val levels = SwitchPlanCalc.underweightedLevels(withValue, metadataByIsin, targetAllocation, pendingProceeds)
            if (levels.isEmpty()) return ComputedPlan(emptyList(), prices, conclusive = metadataComplete)
            val candidatesByLevel = levels.associateWith { level ->
                fundMetadataRepository.findSwitchCandidates(level, excludeIsins = heldIsins)
            }
            return ComputedPlan(
                SwitchPlanCalc.plan(withValue, metadataByIsin, candidatesByLevel.values.flatten(), targetAllocation, excludedPairs, pendingProceeds),
                prices,
                // En nivå utan en enda kandidat kan lika gärna vara en källa som inte svarade.
                conclusive = metadataComplete && candidatesByLevel.values.none { it.isEmpty() }
            )
        }

        /**
         * Fyller på en köpkandidats kurser via samma ISIN-uppslagskedja som importflödena
         * (TP-13/TP-14) och returnerar fonden — vars `fundId` är kursernas nyckel i cachen — eller
         * null om källan inte kan slå upp den.
         *
         * **[FundPriceRepository.refreshSince], inte [FundPriceRepository.refresh]:** en
         * köpkandidat är per definition en fond appen aldrig ägt, så den saknar Handelsbankens
         * FundId och har ISIN:et som identitet ([FundPriceRepository.findFundByIsin]). `refresh`
         * frågar fondlista med `fundId` rakt av och skulle alltså skicka ISIN:et som fondnyckel
         * — det ger aldrig någon kurs, och hela facit-inspelningen föll tyst på den raden (issue
         * #75, punkt 2). `refreshSince` går via ISIN-källkedjan, som är byggd just för fonder
         * utan plattformskod.
         */
        private suspend fun refreshCandidate(isin: String, fundPriceRepository: FundPriceRepository, today: LocalDate): Fund? {
            val fund = fundPriceRepository.findFundByIsin(isin) ?: return null
            fundPriceRepository.refreshSince(fund.fundId, isin, today.minusDays(BUY_NAV_LOOKBACK_DAYS))
            return fund
        }

        /**
         * NAV-utgångsläget för ett nytt förslag (SET-5, issue #197): säljfondens och köpkandidatens
         * kurs från **samma dag** — den senaste dag båda har en kurs i cachen, inom fönstret
         * `[today − BUY_NAV_LOOKBACK_DAYS, today]`. Dagen blir alltså aldrig mer än
         * [BUY_NAV_LOOKBACK_DAYS] dagar före förslagsdagen och aldrig efter den: ett utgångsläge
         * från en månad före rådet, eller en kurs daterad i framtiden, mäter inte rådet. Säljfondens senaste kurs
         * ([sellLatest], ur [refreshAll]s cache) kan vara gårdagens medan köpkandidatens just hämtats;
         * två kurser från olika dagar mäter två olika perioder, och facit hade fått fel tecken i en
         * volatil vecka. Null = ingen gemensam dag, och då spelas förslaget inte in.
         */
        private suspend fun resolveSameDayNavs(
            sellFundId: String,
            sellLatest: FundPrice,
            buyIsin: String,
            fundPriceRepository: FundPriceRepository,
            today: LocalDate
        ): SwitchOutcomeCalc.SameDayNav? {
            val buyFund = refreshCandidate(buyIsin, fundPriceRepository, today) ?: return null
            val buyLatest = fundPriceRepository.latestPrice(buyFund.fundId) ?: return null
            val todayEpochDay = today.toEpochDay()
            val from = todayEpochDay - BUY_NAV_LOOKBACK_DAYS
            SwitchOutcomeCalc.latestCommonNav(listOf(sellLatest), listOf(buyLatest), from)
                ?.takeIf { it.epochDay <= todayEpochDay }
                ?.let { return it }
            val to = minOf(sellLatest.epochDay, buyLatest.epochDay, todayEpochDay)
            if (to < from) return null
            return SwitchOutcomeCalc.latestCommonNav(
                fundPriceRepository.priceHistory(sellFundId, from, to),
                fundPriceRepository.priceHistory(buyFund.fundId, from, to)
            )
        }
    }
}

/**
 * Det [FundPriceUpdateWorker.runScans] behöver för notisen om väntande beslut (issue #311), som
 * funktioner — så körningen förblir testbar utan `CoroutineWorker` och utan Android.
 */
class DecisionNoticeHooks(
    /** Läget på Beslut ([PendingDecisionsSource]), läst **efter** skanningarna. */
    val pendingDecisions: suspend () -> PendingDecisions,
    /** Får appen visa notiser ([DecisionNotifier.canPost]). */
    val canPost: () -> Boolean,
    /** Visar notisen ([DecisionNotifier.post]); sant om den lämnades till systemet. */
    val post: (DecisionNoticePlanner.Notice) -> Boolean,
    val today: () -> LocalDate = LocalDate::now
)
