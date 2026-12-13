package se.kodhast.fonder.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/**
 * Schemalägger [FundPriceUpdateWorker] från appens tre triggers (issue #27, TP-17), koalescerade
 * till samma WorkManager-mekanism i stället för tre oberoende ad hoc-lösningar:
 *
 * - [scheduleOnLaunch] — billig launch-gate vid appstart. Bär det verkliga färskhetsvärdet
 *   (garanterar färsk data när användaren faktiskt öppnar appen); gör inget nätverksanrop om
 *   ingen fond är inaktuell ([FundPriceUpdateWorker.refreshAll]s egen gate).
 * - [scheduleBackstop] — gles periodisk körning för när appen inte öppnas alls. Robustare än en
 *   självköande one-time-kedja (som kan brytas av force-stop), och lika billig som launch-gaten
 *   tack vare samma staleness-gate.
 * - [triggerManualRefresh] — den manuella "Uppdatera nu"-knappen (SET-2), forcerar en uppdatering
 *   och ersätter (`REPLACE`) allt som väntar under samma unika namn.
 * - [triggerSwitchPlanScan] — bytesplanen på begäran (HEM-8, issue #88), när dess indata just
 *   ändrats eller användaren bett om det.
 *
 * [observeRunningWork] driver bakgrundsindikatorerna (NAV-6): sidhuvudets prickar via
 * [observeIsRunning], och korten via varje skärms egna flaggor. Den är **sorterad per sorts
 * jobb**, inte ett enda booleskt "något kör": ett kort ska snurra när just dess data bearbetas.
 */
interface FundPriceRefreshScheduler {
    fun scheduleOnLaunch()
    fun scheduleBackstop()
    fun triggerManualRefresh()

    /**
     * Räknar om bytesplanen (HEM-8) på begäran i stället för att vänta på backstopen — vid
     * sparad riskprofil (SET-3), byte till ISK/KF (SET-4) eller knappen på Hems riskkort
     * (issue #88). Planens enda användarstyrda indata är just de två inställningarna, så det
     * är också de enda ögonblick då den är inaktuell per definition.
     *
     * Kör **utanför** [triggerManualRefresh]s unika namn: den manuella knappen ersätter
     * (`REPLACE`) allt som väntar där och skulle annars kunna avbryta en pågående skanning
     * mitt i — och tvärtom. Upprepade anrop koalesceras (`KEEP`), så två snabba sparningar
     * eller tryck aldrig ger två parallella (dyra) skanningar.
     *
     * `KEEP` tappar en begäran som görs **medan** skanningen kör — och sedan issue #143 begärs
     * den också efter varje Avstå och Ångra (HEM-14). Därför antecknas tidpunkten för varje
     * begäran ([switchPlanScanRequestedSince]), och workern räknar om planen **en gång till** i
     * slutet av samma körning om en begäran kommit in efter att jobbet började. Inga kedjade
     * jobb (`APPEND_OR_REPLACE` hade gett en skanning per tryck), högst en omräkning extra, och
     * indatan den räknar på är den senaste. Sedan issue #144 begärs den också efter varje transaktion
     * (`RecordTransaction`, BYT-3) — en import begär en gång.
     *
     * @param force hämta **alla** bevakade fonders kurser först (användarens uttryckliga "Räkna
     *   om", #88). Annars hämtas bara inaktuella kurser (`isPriceStale`, samma princip som
     *   importen): ett avstående ändrar inte kurserna, och en forcerad hämtning per tryck hade
     *   kostat ett nätverksanrop per fond i onödan.
     */
    fun triggerSwitchPlanScan(force: Boolean = false)

    /**
     * Den senaste begäran om en bytesplansskanning som gjorts **efter** [epochMillis] (strikt —
     * begäran som startade jobbet räknas inte), eller null. Workerns fråga när skanningen är klar:
     * kom en begäran in under tiden räknas planen om en gång till, forcerat om någon begäran under
     * tiden var det (`KEEP` hade annars nedgraderat en forcerad begäran till den köade icke-forcerade).
     */
    fun switchPlanScanRequestedSince(epochMillis: Long): SwitchPlanScanRequest?

    /**
     * Sant om en **forcerad** begäran ([triggerSwitchPlanScan] med `force`) gjorts som ingen
     * körning ännu tagit — och markerar den som tagen. Workern frågar i början av en begärd
     * skanning: kom "Räkna om" medan ett icke-forcerat jobb redan **väntade** tappade `KEEP`
     * den, och jobbet hade annars kört utan att hämta alla kurser. Tas även av
     * [switchPlanScanRequestedSince] när den rapporterar `force`. Minnet är per process —
     * efter processdöd bär det köade jobbets egen indata flaggan.
     */
    fun takeForcedSwitchPlanRequest(): Boolean

    /**
     * Köar **en** uppföljande skanning efter den som kör, från workern själv när en begäran kom in
     * efter dess sista koll. `APPEND_OR_REPLACE` under samma unika namn: hängs efter det pågående
     * jobbet i stället för att tappas av `KEEP`, och eftersom bara den avslutande körningen köar
     * (högst en gång) blir det aldrig en kedja — nästa körning gör sin egen koll.
     */
    fun enqueueSwitchPlanFollowUp(force: Boolean)

    /**
     * Väljer och hämtar hem Jämförelses referensfonder (HEM-10, HEM-21) på begäran i stället för att
     * vänta på backstopen. Anropas av [se.kodhast.fonder.ui.jamforelse.JamforelseViewModel] när en
     * referens saknas — utan den vägen fanns ingen jämförelse alls förrän en backstop-körning råkat
     * passera, alltså upp till ett halvt dygn efter installation eller uppgradering.
     *
     * Kostnaden bärs **en gång**: valen sparas, och nästa körning hoppar direkt till att hålla
     * kurserna färska. Eget unikt arbetsnamn med `KEEP`, av samma skäl som [triggerSwitchPlanScan] —
     * den manuella knappen (SET-2) ersätter allt som väntar under sitt namn och skulle annars
     * kunna avbryta hämtningen mitt i. Med [afterRunning] (ett nytt eget val) köas i stället en
     * uppföljare efter en skanning som redan kör: den läste valet innan det sparades och hade
     * aldrig hämtat den nya fondens kurser.
     */
    fun triggerBenchmarkScan(afterRunning: Boolean = false)

    /** Sant medan en skanning från [triggerBenchmarkScan] väntar eller kör – inte backstopens (Jämförelses "Hämtar …"). */
    fun observeBenchmarkScanPending(): Flow<Boolean>

    /**
     * Avregistrerar jobb som tidigare versioner schemalade men som inte finns längre — i dag den
     * dygnsvisa molnbackupen (SET-7, borttagen till förmån för manuell kopia). Anropas vid varje
     * appstart: en uppgraderad installation har annars kvar ett periodiskt jobb vars worker-klass saknas, och WorkManager försöker köra det för evigt.
     * Att avbryta ett namn som inte finns kostar ingenting.
     */
    fun cancelRetiredWork()

    /**
     * Vilka sorters bakgrundsjobb som kör **just nu**. Tom mängd i vila.
     *
     * Backstopen (`PERIODIC_WORK_NAME`) bär tre saker samtidigt — kursuppdatering,
     * bytesplansskanning och referensfondsval (se [scheduleBackstop]s `KEY_SCAN_*`) — och
     * rapporteras därför som alla tre. Ett kort som väntar på bytesplanen ska snurra även när
     * planen räknas om inuti backstopen, inte bara när knappen på riskkortet startat en egen
     * skanning.
     */
    fun observeRunningWork(): Flow<Set<BackgroundWork>>

    /** Sant om något jobb alls kör — chromets bakgrundsindikator (NAV-6). */
    fun observeIsRunning(): Flow<Boolean> = observeRunningWork().map { it.isNotEmpty() }
}

/** En begäran om bytesplansskanning — se [FundPriceRefreshScheduler.switchPlanScanRequestedSince]. */
data class SwitchPlanScanRequest(val epochMillis: Long, val force: Boolean)

/**
 * De sorters bakgrundsarbete ett kort kan vänta på (NAV-6). Enum, inte fritt strängnamn: varje
 * kort binder sin snurra till exakt de sorter som skriver dess data, och den kopplingen ska
 * gå att läsa i typen.
 */
enum class BackgroundWork {
    /** Kursuppdatering — NAV, historik och det som räknas ur dem (TP-17). */
    PRICE_REFRESH,

    /** Bytesplansskanningen (HEM-8) — kandidater, köpbarhet och facit-inspelningen. */
    SWITCH_PLAN_SCAN,

    /** Val och hämtning av Hems referensfond (HEM-10). */
    BENCHMARK_SCAN
}

@Singleton
class WorkManagerFundPriceRefreshScheduler @Inject constructor(
    @ApplicationContext context: Context
) : FundPriceRefreshScheduler {

    private val workManager = WorkManager.getInstance(context)

    private val networkConstraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    override fun scheduleOnLaunch() {
        val request = OneTimeWorkRequestBuilder<FundPriceUpdateWorker>()
            .setConstraints(networkConstraints)
            .build()
        workManager.enqueueUniqueWork(ONE_TIME_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    override fun scheduleBackstop() {
        val request = PeriodicWorkRequestBuilder<FundPriceUpdateWorker>(BACKSTOP_INTERVAL_HOURS, TimeUnit.HOURS)
            // Bara backstopen fyller inkrementellt på billigare-alternativ-jämförelsen (HEM-6,
            // issue #61), bytesplanens facit (HEM-8, issue #70), Hems referensfond (HEM-10,
            // issue #96) och fondernas innehavsdata (issue #307) — aldrig launch-gaten eller den
            // manuella knappen, se FundPriceUpdateWorker.KEY_SCAN_COMPARISONS/KEY_SCAN_SWITCH_PLAN/
            // KEY_SCAN_BENCHMARK/KEY_SCAN_EXPOSURES.
            .setInputData(
                workDataOf(
                    FundPriceUpdateWorker.KEY_SCAN_COMPARISONS to true,
                    FundPriceUpdateWorker.KEY_SCAN_SWITCH_PLAN to true,
                    FundPriceUpdateWorker.KEY_SCAN_BENCHMARK to true,
                    FundPriceUpdateWorker.KEY_SCAN_EXPOSURES to true
                )
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .setConstraints(networkConstraints)
            .build()
        // UPDATE (inte KEEP): befintliga installationer har redan ett 24h-jobb schemalagt under
        // samma namn (före issue #27) — UPDATE gör att det nya, glesare intervallet faktiskt slår
        // igenom vid uppgradering i stället för att det gamla jobbet lever kvar för evigt.
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    override fun triggerManualRefresh() {
        val request = OneTimeWorkRequestBuilder<FundPriceUpdateWorker>()
            .setInputData(workDataOf(FundPriceUpdateWorker.KEY_FORCE to true))
            .setConstraints(networkConstraints)
            .build()
        workManager.enqueueUniqueWork(ONE_TIME_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    /** Senaste begäran om en bytesplansskanning, senaste **forcerade**, och den forcerade som senast togs av en körning. */
    private val lastSwitchPlanRequestAt = AtomicLong(0)
    private val lastForcedSwitchPlanRequestAt = AtomicLong(0)
    private val takenForcedSwitchPlanRequestAt = AtomicLong(0)

    override fun triggerSwitchPlanScan(force: Boolean) {
        val now = System.currentTimeMillis()
        lastSwitchPlanRequestAt.set(now)
        if (force) lastForcedSwitchPlanRequestAt.set(now)
        workManager.enqueueUniqueWork(SWITCH_PLAN_WORK_NAME, ExistingWorkPolicy.KEEP, switchPlanScanRequest(force))
    }

    override fun switchPlanScanRequestedSince(epochMillis: Long): SwitchPlanScanRequest? {
        val last = lastSwitchPlanRequestAt.get()
        if (last <= epochMillis) return null
        return SwitchPlanScanRequest(last, force = takeForcedSwitchPlanRequestAfter(epochMillis))
    }

    override fun takeForcedSwitchPlanRequest(): Boolean = takeForcedSwitchPlanRequestAfter(0)

    /** Tar den senaste forcerade begäran om den är strikt efter [epochMillis] och ännu inte tagen. */
    private fun takeForcedSwitchPlanRequestAfter(epochMillis: Long): Boolean {
        val forcedAt = lastForcedSwitchPlanRequestAt.get()
        if (forcedAt <= epochMillis || forcedAt <= takenForcedSwitchPlanRequestAt.get()) return false
        takenForcedSwitchPlanRequestAt.set(forcedAt)
        return true
    }

    override fun enqueueSwitchPlanFollowUp(force: Boolean) {
        workManager.enqueueUniqueWork(SWITCH_PLAN_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, switchPlanScanRequest(force))
    }

    /** Begäran som köas av [triggerSwitchPlanScan] och [enqueueSwitchPlanFollowUp] — `internal` så instrumenttestet kan läsa dess indata. */
    internal fun switchPlanScanRequest(force: Boolean): OneTimeWorkRequest = OneTimeWorkRequestBuilder<FundPriceUpdateWorker>()
        // Utan force hämtar `refreshAll` bara inaktuella kurser och rapporterar en färsk cache
        // som lyckad — vilket är rätt: skanningen räknar då på kurser som redan är dagens.
        // "Räkna om" (#88) forcerar, så facit mäter mot kursen *vid* förslagstillfället även
        // när användaren uttryckligen vill ha en ny plan.
        .setInputData(
            workDataOf(
                FundPriceUpdateWorker.KEY_FORCE to force,
                FundPriceUpdateWorker.KEY_SCAN_SWITCH_PLAN to true,
                FundPriceUpdateWorker.KEY_RESCAN_ON_REQUEST to true
            )
        )
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
        .setConstraints(networkConstraints)
        .build()

    override fun triggerBenchmarkScan(afterRunning: Boolean) {
        val request = OneTimeWorkRequestBuilder<FundPriceUpdateWorker>()
            // Forcerad kursuppdatering: referensfonden väljs och hämtas på användarens begäran
            // (Hem utan vald referens), och kurvan den jämförs mot ska vara dagens — inte vad som
            // råkade ligga i cachen.
            .setInputData(
                workDataOf(
                    FundPriceUpdateWorker.KEY_FORCE to true,
                    FundPriceUpdateWorker.KEY_SCAN_BENCHMARK to true
                )
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .setConstraints(networkConstraints)
            .build()
        val policy = if (afterRunning) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
        workManager.enqueueUniqueWork(BENCHMARK_WORK_NAME, policy, request)
    }

    override fun cancelRetiredWork() {
        RETIRED_WORK_NAMES.forEach(workManager::cancelUniqueWork)
    }

    override fun observeRunningWork(): Flow<Set<BackgroundWork>> = combine(
        workManager.getWorkInfosForUniqueWorkFlow(ONE_TIME_WORK_NAME),
        workManager.getWorkInfosForUniqueWorkFlow(PERIODIC_WORK_NAME),
        workManager.getWorkInfosForUniqueWorkFlow(SWITCH_PLAN_WORK_NAME),
        workManager.getWorkInfosForUniqueWorkFlow(BENCHMARK_WORK_NAME)
    ) { oneTime, periodic, switchPlan, benchmark ->
        buildSet {
            if (oneTime.isRunning()) add(BackgroundWork.PRICE_REFRESH)
            // Backstopen bär alla tre skanningarna, se observeRunningWork i gränssnittet.
            if (periodic.isRunning()) {
                add(BackgroundWork.PRICE_REFRESH)
                add(BackgroundWork.SWITCH_PLAN_SCAN)
                add(BackgroundWork.BENCHMARK_SCAN)
            }
            // Skanningarna kör kursuppdateringens worker med KEY_FORCE, alltså uppdateras
            // kurserna på riktigt även här — kurskorten ska snurra med.
            if (switchPlan.isRunning()) {
                add(BackgroundWork.SWITCH_PLAN_SCAN)
                add(BackgroundWork.PRICE_REFRESH)
            }
            if (benchmark.isRunning()) {
                add(BackgroundWork.BENCHMARK_SCAN)
                add(BackgroundWork.PRICE_REFRESH)
            }
        }
    }

    override fun observeBenchmarkScanPending(): Flow<Boolean> = workManager.getWorkInfosForUniqueWorkFlow(BENCHMARK_WORK_NAME)
        .map { infos -> infos.any { !it.state.isFinished } }

    private fun List<WorkInfo>.isRunning(): Boolean = any { it.state == WorkInfo.State.RUNNING }

    companion object {
        internal const val ONE_TIME_WORK_NAME = "fonder_price_refresh"
        internal const val PERIODIC_WORK_NAME = "fonder_daily_price_update"

        /** Eget unikt namn för bytesplansskanningen — se [FundPriceRefreshScheduler.triggerSwitchPlanScan]. */
        internal const val SWITCH_PLAN_WORK_NAME = "fonder_switch_plan_scan"

        /** Eget unikt namn för referensfondsskanningen — se [FundPriceRefreshScheduler.triggerBenchmarkScan]. */
        internal const val BENCHMARK_WORK_NAME = "fonder_benchmark_scan"
        private const val BACKSTOP_INTERVAL_HOURS = 12L

        /**
         * Unika namn som tidigare versioner använde och som [cancelRetiredWork] avregistrerar:
         * den dygnsvisa molnbackupen och dess "kör nu" (SET-7). Namnen får aldrig
         * återanvändas för något nytt — det skulle avbrytas vid varje appstart.
         */
        internal const val RETIRED_DRIVE_BACKUP_WORK_NAME = "fonder_drive_backup"
        internal const val RETIRED_DRIVE_BACKUP_NOW_WORK_NAME = "fonder_drive_backup_now"
        private val RETIRED_WORK_NAMES = listOf(RETIRED_DRIVE_BACKUP_WORK_NAME, RETIRED_DRIVE_BACKUP_NOW_WORK_NAME)
    }
}
