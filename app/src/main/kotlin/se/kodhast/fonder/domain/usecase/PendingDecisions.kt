package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.data.repository.FundPriceRepository
import se.kodhast.fonder.data.repository.SuggestionRecordRepository
import se.kodhast.fonder.data.repository.SwitchWatchRepository
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.SuggestionDismissal
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch

/**
 * Ett öppet pågående byte, redo för visning (ANA-12, NAV-9) — den enda vägen tillbaka till
 * bevakningen när man lämnat skärmen.
 *
 * Ledaren räknas ur **cachade** kurser (fyllda budgeterat av bakgrundskörningen), aldrig ur ett
 * nätverksanrop: Beslut och Översikten ska rendera direkt, och den dyra hämtningen hör hemma på
 * bevakningens egen skärm. Är ingen kandidat utvärderad än är [leaderName] null, och det sägs ut i
 * stället för att en tom rad läses som "inget har hänt".
 */
data class OpenSwitchWatch(
    val watchId: Long,
    val sellFundName: String,
    val daysWaiting: Long,
    val candidateCount: Int,
    val leaderName: String? = null,
    val leaderChangeFraction: Double? = null,
    /** Likviden som väntar på köp, null när beloppet inte är känt (då nämns det inte). */
    val proceedsKr: Double? = null,
    /** Förslaget bevakningen startades ur ([SwitchWatch.sourceRecordId]), null för en fristående. */
    val sourceRecordId: Long? = null,
    /** Källförslagets fondpar (sälj → köp) — matchar samma byte i en senare inspelning av planen. */
    val sourcePair: Pair<String, String>? = null,
    /** Källförslagets sort, null när bevakningen är fristående eller förslaget inte finns kvar. */
    val sourceKind: SuggestionKind? = null
)

/**
 * Det som väntar på ett beslut (NAV-9, HEM-13): bytesplanen (HEM-8) och de billigare alternativen
 * (ANA-9), båda utan avstådda förslag (HEM-14), och de öppna pågående bytena (ANA-12). En källa för
 * fliken Beslut, Översiktens råd och flikradens kopparmärke, så de tre aldrig kan visa
 * olika antal. Med en målportfölj (SET-12) ersätts förslagen av [targetAdvice].
 */
data class PendingDecisions(
    /**
     * Den senast inspelade planen, resolvad med [SwitchPlanResolver] — tom utan ISK/KF eller med en
     * för gammal plan — **utan** de byten användaren avstått från (HEM-14).
     */
    val switchPlan: List<SwitchPlanResolver.Suggestion> = emptyList(),
    /**
     * Planens byten som användaren avstått från och som fortfarande gäller ([SuggestionDismissals]).
     * Räknas inte i [count]; Beslut listar dem längst ned så ett avstående kan ångras. Hämtas ur
     * den **senaste inspelningen per par** ([DismissedPlanSource]), inte ur den visade planen: ett
     * avstått par tas ur planen vid nästa omräkning (HEM-8/HEM-14), och raden att ångra ska finnas kvar ändå.
     */
    val dismissedSuggestions: List<SwitchPlanResolver.Suggestion> = emptyList(),
    /** De inspelade billigare alternativen ([CheaperAlternatives]) utan de avstådda. */
    val cheaperAlternatives: List<CheaperAlternative> = emptyList(),
    /** Billigare alternativ användaren avstått från — som [dismissedSuggestions]. */
    val dismissedCheaperAlternatives: List<CheaperAlternative> = emptyList(),
    /** Öppna bevakningar som inte passerat [watchTtlDays], i repositoriets ordning. */
    val openWatches: List<OpenSwitchWatch> = emptyList(),
    /**
     * Säljfonder som redan har en öppen bevakning, **även** utgångna — styr om ett kvitterat byte
     * erbjuder "Bevaka alternativ". Planradens [SwitchPlanResolver.Suggestion.inProgress] sätts
     * inte härifrån utan av bevakningens källförslag, se [PendingDecisionsSource]. En utgången bevakning visas inte bland de väntande men blockerar en ny för samma
     * sälj tills bakgrundskörningen stängt den; annars hade samma byte fått två rader.
     */
    val watchedSellIsins: Set<String> = emptySet(),
    /**
     * Listan "Byten" (BYT-4) byggd av [SwitchRows.build] ur fälten ovan och de nyligen stängda
     * bevakningarna — sätts av [PendingDecisionsSource] med [withSwitches]. Antalen nedan läser
     * den, så Beslut, Översiktens råd och flikmärket aldrig kan visa olika.
     */
    val switches: SwitchRows = SwitchRows(),
    /**
     * Bevakningstiden (SET-8) listan räknades med — "dag N av X" på en Sålt-rad och hur länge
     * avslutade byten syns (BYT-4) läser den härifrån, så texten och urvalet aldrig går isär.
     */
    val watchTtlDays: Long = SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS,
    /**
     * Rådet mot målportföljen (SET-12, NAV-9). Utan mål är det [TargetAdvice.noTarget] ("sätt en målportfölj") när
     * bytesförslagen mot riskprofilen är av (SET-14, förvalet) och null när de är på. Med ett mål satt är [switchPlan],
     * [dismissedSuggestions], [cheaperAlternatives] och [dismissedCheaperAlternatives] tomma: appen
     * föreslår inga byten bort från ett mål användaren valt. Öppna bevakningar och sålda byten står kvar.
     * Rådet om nästa insättning räknas **inte** i [count] – det är en riktning, inget beslut som väntar. Ett säljråd
     * utanför bandet som inte är avstått ([TargetAdvice.rebalanceWaiting], ANA-17) räknas däremot som ett.
     */
    val targetAdvice: TargetAdvice? = null
) {
    /** Planens byten som väntar på ett beslut — se [SwitchRows.proposedCount]. */
    val openSwitchCount: Int get() = switches.proposedCount

    /** Billigare alternativ som väntar på ett beslut — se [SwitchRows.feeCount]. */
    val openCheaperAlternativeCount: Int get() = switches.feeCount

    /** Sålda byten som väntar på köp — se [SwitchRows.soldCount]. */
    val soldCount: Int get() = switches.soldCount

    /** Antalet på Beslut-flikens märke och i Översiktens råd: Föreslaget + Avgift + Sålt + ett väntande säljråd (ANA-17). */
    val count: Int get() = switches.waitingCount + if (targetAdvice?.rebalanceWaiting == true) 1 else 0

    /** Ingenting väntar på Beslut — listan "Byten" är tom (den hopfällda sektionen kan ha rader). */
    val isEmpty: Boolean get() = switches.isEmpty

    /** Samma beslut med [switches] byggd ur fälten och [closedWatches] — enda vägen till listan. */
    fun withSwitches(closedWatches: List<SwitchWatch>, today: LocalDate): PendingDecisions = copy(switches = SwitchRows.build(this, closedWatches, today))
}

/**
 * Läser [PendingDecisions] ur repositorierna — **bara cachen**, aldrig nätverket. Fondnamn, avgifter
 * och risknivåer slås upp med [FundMetadataRepository.cachedMetadataFor]: köpkandidaterna cachades
 * när bakgrundskörningen spelade in förslagen och säljfonderna är innehav, så uppslaget ger samma
 * förslag som förut utan att märket i flikraden kan utlösa en hämtning.
 *
 * Kontotypen läses **i** flödet (inte med `first()`), så SET-4-gaten följer en ändring i
 * Inställningar direkt (issue #75). De billigare alternativen gatas inte på kontotypen — det gör
 * inte ANA-9 heller.
 *
 * De avstådda planbytena kommer ur [DismissedPlanSource] (senaste raden per avstått par, riktad
 * fråga), inte ur den visade planen, och de pågående raderna märks av [InProgressSwitches] — båda
 * delade med Fonddetalj, så de två skärmarna aldrig säger olika om samma rad.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PendingDecisionsSource @Inject constructor(
    private val preferencesRepository: PreferencesRepository,
    private val suggestionRecordRepository: SuggestionRecordRepository,
    private val switchWatchRepository: SwitchWatchRepository,
    private val fundPriceRepository: FundPriceRepository,
    private val fundMetadataRepository: FundMetadataRepository,
    private val dismissedPlanSource: DismissedPlanSource,
    private val inProgressSwitches: InProgressSwitches,
    private val targetPortfolioSource: TargetPortfolioSource
) {

    /**
     * Med en målportfölj (SET-12) töms bytesplanen och de billigare alternativen, även de avstådda, och
     * [PendingDecisions.targetAdvice] sätts – räknat ur cachen ([TargetPortfolioSource], aldrig nätet).
     * Med ett mål spelas inga förslag in, och planen som spelades in före målet görs inaktuell när målet
     * tas bort ([se.kodhast.fonder.data.datastore.PreferencesRepository.clearTargetPortfolio]). Tas målet bort
     * kommer förslagen därför tillbaka först med nästa omräkning (som Ändra andelar begär), aldrig som den
     * gamla planen. Billigare alternativ som spelades in före målet visas igen inom sin färskhetsgräns.
     */
    fun observe(): Flow<PendingDecisions> = preferencesRepository.switchWatchTtlDays.flatMapLatest { ttlDays ->
        val closedSince = LocalDate.now().minusDays(ttlDays).toEpochDay()
        combine(
            suggestions(),
            switchWatches(ttlDays),
            switchWatchRepository.observeClosedSince(closedSince),
            targetPortfolioSource.observeAdvice()
        ) { resolved, watches, closed, advice ->
            // Med ett mål ersätter rådet alla bytesförslag; utan mål (rådet "sätt en målportfölj") står de billigare
            // alternativen kvar – planen är då redan tom, se suggestions().
            val shown = if (advice?.hasTarget == true) Resolved(emptyList(), emptyList(), emptyList(), emptyList()) else resolved
            PendingDecisions(
                switchPlan = watches.inProgress.mark(shown.plan),
                dismissedSuggestions = shown.dismissedPlan,
                // Billigare alternativ följer samma livscykel som planen (BYT-4): ett sålt är pågående.
                cheaperAlternatives = shown.cheaper.map { it.copy(suggestion = it.suggestion.copy(inProgress = watches.inProgress.marks(it.suggestion))) },
                dismissedCheaperAlternatives = shown.dismissedCheaper,
                openWatches = watches.visible,
                watchedSellIsins = watches.sellIsins,
                watchTtlDays = ttlDays,
                targetAdvice = advice
            ).withSwitches(closedWatches = watches.expired + closed, today = LocalDate.now())
        }
    }

    /** Förslagen resolvade mot samma metadatauppslag, redan delade i visade och avstådda (HEM-14). */
    private class Resolved(
        val plan: List<SwitchPlanResolver.Suggestion>,
        val dismissedPlan: List<SwitchPlanResolver.Suggestion>,
        val cheaper: List<CheaperAlternative>,
        val dismissedCheaper: List<CheaperAlternative>
    )

    private class SuggestionInput(
        val accountType: AccountType?,
        val emptiedAtEpochMillis: Long?,
        val batch: List<SuggestionRecord>,
        val feeRecords: List<SuggestionRecord>,
        val dismissedPlan: List<SwitchPlanResolver.Suggestion>,
        val dismissals: List<SuggestionDismissal>
    )

    /** Bytesplanen och de billigare alternativen, resolvade mot samma metadatauppslag. */
    private fun suggestions(): Flow<Resolved> {
        val feeSince = LocalDate.now().minusDays(CheaperAlternatives.TTL_DAYS).toEpochDay()
        val planGate = combine(
            preferencesRepository.accountType,
            preferencesRepository.switchPlanEmptiedAtEpochMillis,
            preferencesRepository.switchPlanEnabled
        ) { type, emptied, enabled -> Triple(type, emptied, enabled) }
        return combine(
            planGate,
            suggestionRecordRepository.observeLatestBatch(),
            suggestionRecordRepository.observeRecent(SuggestionKind.FEE, feeSince),
            dismissedPlanSource.observe()
        ) { (accountType, emptiedAt, planEnabled), batch, feeRecords, dismissedPlan ->
            // Reglaget av (SET-14): ingen plan och inga avstådda planbyten – en plan inspelad före #352, eller innan
            // reglaget slogs av, visas aldrig. Avståendena behövs ändå för de billigare alternativen.
            SuggestionInput(
                accountType,
                emptiedAt,
                if (planEnabled) batch else emptyList(),
                feeRecords,
                if (planEnabled) dismissedPlan.suggestions else emptyList(),
                dismissedPlan.dismissals
            )
        }
            .mapLatest { input ->
                val today = LocalDate.now()
                val isins = (input.batch + input.feeRecords).flatMap { listOf(it.sellIsin, it.buyIsin) }
                val metadata = fundMetadataRepository.cachedMetadataFor(isins)

                val plan = SwitchPlanResolver.resolve(input.accountType, input.batch, metadata, today, input.emptiedAtEpochMillis)
                val (visible, _) = SuggestionDismissals.partition(plan, input.dismissals, today)
                val dismissedPlan = input.dismissedPlan

                val cheaper = CheaperAlternatives.resolve(input.feeRecords, metadata, today)
                val (visibleCheaper, dismissedCheaper) = SuggestionDismissals.partition(cheaper, input.dismissals, today) { it.suggestion }
                Resolved(visible, dismissedPlan, visibleCheaper, dismissedCheaper)
            }
    }

    /** De öppna bevakningarna som Beslut visar, och vilka planrader de gör pågående — ur **en** läsning av tabellen. */
    private class Watches(
        val visible: List<OpenSwitchWatch>,
        /** Öppna bevakningar som passerat bevakningstiden (SET-8) — Utgånget tills bakgrundskörningen stänger dem. */
        val expired: List<SwitchWatch>,
        /** Säljfonder med öppen bevakning, **även** utgångna — se [PendingDecisions.watchedSellIsins]. */
        val sellIsins: Set<String>,
        val inProgress: InProgressSwitches.Keys
    )

    private fun switchWatches(ttlDays: Long): Flow<Watches> = switchWatchRepository.observeOpen().flatMapLatest { watches ->
        val today = LocalDate.now()
        val sellIsins = watches.mapTo(mutableSetOf()) { it.sellIsin }
        val (expired, visible) = watches.partition { SwitchWatchCalc.isExpired(it, today, ttlDays) }
        val inProgress = inProgressSwitches.keysFor(watches, today, ttlDays)
        if (visible.isEmpty()) return@flatMapLatest inProgress.map { Watches(emptyList(), expired, sellIsins, it) }

        val candidateIsins = visible.flatMap { watch -> watch.candidates.map { it.isin } }.distinct()
        combine(fundPriceRepository.observeLatestPrices(candidateIsins), inProgress) { prices, keys ->
            Watches(visible = visible.map { it.toOpen(prices, today, keys) }, expired = expired, sellIsins = sellIsins, inProgress = keys)
        }
    }

    private fun SwitchWatch.toOpen(prices: Map<String, FundPrice>, today: LocalDate, keys: InProgressSwitches.Keys): OpenSwitchWatch {
        val leader = SwitchWatchCalc.ranked(
            candidates.map { candidate ->
                SwitchWatchCalc.outcome(
                    candidate = candidate,
                    latestNav = prices[candidate.isin]?.nav,
                    proceedsKr = proceedsKr,
                    soldAtEpochDay = soldAtEpochDay
                )
            }
        ).firstOrNull { it.isEvaluated }
        return OpenSwitchWatch(
            watchId = id,
            sellFundName = sellFundName,
            daysWaiting = SwitchWatchCalc.daysWaiting(this, today),
            candidateCount = candidates.size,
            leaderName = leader?.candidate?.name,
            leaderChangeFraction = leader?.changeFraction,
            proceedsKr = proceedsKr,
            sourceRecordId = sourceRecordId,
            sourcePair = sourceRecordId?.let { keys.sources[it] }?.let { it.sellIsin to it.buyIsin },
            sourceKind = sourceRecordId?.let { keys.sources[it] }?.kind
        )
    }
}
