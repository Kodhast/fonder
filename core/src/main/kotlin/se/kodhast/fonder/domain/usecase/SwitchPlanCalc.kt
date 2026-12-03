package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import kotlin.math.ceil
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.Holding
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * Rangordnad bytesplan mot riskprofilens målfördelning (SET-3/#71) — HEM-8, issue #70. Ren,
 * testbar domänlogik: nätverksanrop, källfrågor och budgeterad köpbarhetsverifiering sköts av
 * [se.kodhast.fonder.data.repository.FundMetadataRepository.findSwitchCandidates].
 *
 * Beräkningen är **girig och sekventiell**: föreslå bästa bytet, simulera att det genomförts,
 * räkna om gapet, föreslå nästa — annars kan två byten fylla samma hink och tillsammans skjuta
 * över målet. Säljkandidaten tas ur den mest **överviktade** nivån (högst avgift bland flera
 * innehav på samma nivå), köpkandidaten ur den mest **underviktade** — bland
 * ISIN-verifierat köpbara fonder (redan filtrerat och **avkastningsrangordnat** av
 * repository-lagret, se [se.kodhast.fonder.data.repository.FundMetadataRepository.findSwitchCandidates]):
 * översta kvartilen på 12-månadersavkastning, därefter lägst avgift (se issue #70/#72 för
 * underlaget — riskjustering och kortare/längre lookback-fönster testades och gav ingen
 * förbättring).
 *
 * Varje byte **storleksbestäms till gapet**, inte till hela positionen ([Switch.sellValueKr]):
 * det minsta av positionens värde, underviktens underskott och överviktens överskott. Utan den
 * begränsningen kunde ett enda byte skjuta rakt förbi målet — en 10 pp avvikelse med ett stort
 * innehav på den överviktade nivån blev 50 pp åt andra hållet, och nästa byte sålde tillbaka
 * (issue #75, punkt 1). Den sekventiella omräkningen ovan skyddade bara mot att *två* byten
 * fyllde samma hink, aldrig mot att *ett* gjorde det. En delvis såld position ligger kvar med
 * sitt återstående värde och kan användas till en annan underviktad nivå.
 *
 * Fördelningen räknas mot portföljens **klassificerade** värde — innehav med känd risknivå och
 * känd kurs — precis som [PortfolioRiskCalc.valueByLevel] och [SwitchEffectCalc], så planen och riskkortet ovanför
 * den beskriver samma procenttal. Ett innehav som saknar avgiftsuppgift räknas med i sin nivås
 * vikt men kan inte väljas som säljkandidat (avgiften avgör vilken position som säljs).
 *
 * Ingen plan ges (tom lista) om ingen nivå avviker minst [MIN_GAP_PP], eller om ingen
 * kvalificerad köp-/säljkandidat finns för den mest avvikande nivån.
 *
 * **Avstådda par** (HEM-14): ett avstått byte Sälj X → Köp Y tas ur kandidatmängden innan den
 * giriga loopen, så planen numreras 1..n utan luckor i stället för att ett avstått steg lämnar
 * ett hål som nästa byte räknats fram under antagandet att det gjorts.
 *
 * **Likvid som väntar på köp** (BYT-3, issue #144): ett sälj som gjorts men vars pengar ännu inte
 * köpt nästa fond räknas som värde på bevakningens målnivå ([pendingProceedsByLevel]) — i både
 * nämnaren och nivåns vikt — så ett gap som redan är finansierat inte fyller ett nytt sälj.
 * Likviden kan inte säljas: den är inte en position.
 */
object SwitchPlanCalc {

    /** En köpkandidat på [metadata]s risknivå, med källans 12-månadersavkastning ([twelveMonthReturn], t.ex. 0.083 = 8,3 %). */
    data class Candidate(val metadata: FundMetadata, val twelveMonthReturn: Double)

    /**
     * Utfallet av en kandidatsökning på en nivå (issue #149) — [candidates] är de verifierat
     * köpbara, [lookupFailed] sant när minst en prövad kandidats köpbarhet inte gick att avgöra
     * (katalogen kunde inte hämtas). Skiljer en tom lista som betyder "inga köpbara" från en
     * som betyder "vi vet inte" — två olika besked till användaren. [platform] är banken köpbarheten
     * prövades mot (SET-13, issue #308) — Pågående bytes tomläge nämner den, inte den aktuella inställningen.
     */
    data class CandidateSearch(
        val candidates: List<Candidate>,
        val lookupFailed: Boolean,
        val platform: TradingPlatform = TradingPlatform.DEFAULT
    )

    /**
     * Ett enskilt föreslaget byte: sälj [sellValueKr] ur [sellFund]s position, köp [buyIsin] för
     * samma belopp. [sellValueKr] är **inte** nödvändigtvis hela positionen — den är begränsad
     * till gapet, se klassens KDoc — så beloppet måste visas för användaren; annars är rådet
     * tvetydigt ("sälj fonden" ≠ "sälj för 4 000 kr"). [feeDelta] = köpkandidatens avgift minus
     * säljfondens (positivt = dyrare). [alternatives] är de upp till [MAX_ALTERNATIVES] kandidaterna
     * närmast efter köpfonden i samma rangordning ([rankBuyCandidates]) — det infokortet visar
     * (issue #239).
     */
    data class Switch(
        val sellFund: Fund,
        val sellValueKr: Double,
        val buyIsin: String,
        val buyName: String,
        val fromLevel: Int,
        val toLevel: Int,
        val feeDelta: Double,
        val alternatives: List<Candidate> = emptyList()
    )

    /**
     * Under den här avvikelsen (procentenheter av portföljens totala värde) ges inget förslag
     * alls — signalen är inte precis nog för finjustering av en portfölj som redan är
     * någorlunda i linje med målet.
     */
    const val MIN_GAP_PP = 5.0

    /**
     * Tak på antal byten per plan — inte av matematiska skäl utan beteendemässiga: byten är
     * gratis i ISK skattemässigt, inte beteendemässigt (Barber & Odean 2000: den mest aktiva
     * femtedelen småsparare underpresterade ~6,5 pp/år). En rangordnad lista där man kan
     * stanna efter det första bytet är medvetet vald framför en stor omplacering.
     */
    const val MAX_SWITCHES_PER_PLAN = 3

    /**
     * Antal andra köpkandidater som sparas med varje byte (issue #239) — infokortet på Beslut visar
     * tre alternativ på samma risknivå (beslut i #237).
     */
    const val MAX_ALTERNATIVES = 3

    /**
     * Hur gammal en inspelad plan får vara för att fortfarande visas (HEM-8). Samma princip som
     * HEM-6:s [FundMetadataFreshness.COMPARISON_TTL_DAYS] — *"ett gammalt råd är fel på ett sätt
     * gammal avgiftsdata inte är"* — men snävare: ett bytesförslag är prissatt mot portföljen
     * som den såg ut den dagen, och den rör sig varje handelsdag. Backstopen kör var 12:e timme,
     * så en plan som är äldre än så här betyder att den inte kommit fram på över en vecka
     * (inget nät, batterioptimering, appen inte öppnad) — då är "ingen plan" ärligare än ett
     * inaktuellt "Sälj X → Köp Y" (issue #75, punkt 5).
     */
    const val PLAN_TTL_DAYS = 7L

    /**
     * Ett innehav vars risknivå går att avgöra — alltså med i fördelningen. [feePercent] null
     * betyder att fonden **inte** kan väljas som säljkandidat (avgiften avgör vilken position på
     * nivån som säljs, och ingår i [Switch.feeDelta]), men värdet räknas ändå med i nivåns vikt.
     */
    private data class Position(val holding: Holding, val isin: String, val level: Int, val feePercent: Double?, val valueKr: Double)

    /**
     * Nivåerna som är underviktade med minst [MIN_GAP_PP] — alltså de enda [plan] någonsin
     * kommer att köpa på. Räknas ur redan känd data (innehav + cachad metadata), **utan
     * nätverk**, så anroparen kan hämta köpkandidater bara för dem: en källfråga plus
     * budgeterad köpbarhetsverifiering per nivå är dyrt, och en femnivåfördelning gav tidigare
     * 5 frågor och upp till 50 verifieringar var 12:e timme för nivåer planen ändå aldrig
     * skulle röra (issue #75, punkt 4).
     *
     * Att titta på **utgångsläget** räcker: ett byte storleksbestäms till min(under, över), så
     * den sålda nivån kan aldrig sjunka under sitt eget mål och därmed aldrig bli underviktad
     * av ett byte. Mängden underviktade nivåer kan alltså bara krympa under den giriga loopen,
     * aldrig växa.
     *
     * @param unassignedKr värde som hör till portföljen men inte till någon nivå än — likviden ur
     *   ett sälj vars målnivå ska väljas ([preselectTargetLevel]). Räknas i nämnaren, aldrig i en
     *   nivås vikt. Planen själv skickar aldrig något här.
     */
    fun underweightedLevels(
        holdings: List<Holding>,
        metadataByIsin: Map<String, FundMetadata>,
        targetAllocation: Map<Int, Double>,
        pendingProceedsByLevel: Map<Int, Double> = emptyMap(),
        unassignedKr: Double = 0.0
    ): List<Int> = underweightedGaps(holdings, metadataByIsin, targetAllocation, pendingProceedsByLevel, unassignedKr).map { it.level }

    /** En underviktad nivå och hur mycket den saknar, i procentenheter av portföljen. */
    data class LevelGap(val level: Int, val gapPp: Double)

    /** [underweightedLevels] med gapen — största först. Den enda platsen regeln står. */
    private fun underweightedGaps(
        holdings: List<Holding>,
        metadataByIsin: Map<String, FundMetadata>,
        targetAllocation: Map<Int, Double>,
        pendingProceedsByLevel: Map<Int, Double>,
        unassignedKr: Double
    ): List<LevelGap> {
        if (targetAllocation.isEmpty()) return emptyList()
        val positions = positionsOf(holdings, metadataByIsin)
        val levelValues = levelValuesOf(positions, pendingProceedsByLevel)
        val totalValueKr = levelValues.values.sum() + unassignedKr.coerceAtLeast(0.0)
        if (totalValueKr <= 0.0) return emptyList()

        return gapsPp(targetAllocation, levelValues, totalValueKr)
            .filterValues { it >= MIN_GAP_PP }
            .entries
            .sortedByDescending { it.value }
            .map { LevelGap(it.key, it.value) }
    }

    /**
     * Nivån riskprofilen saknar mest på för en bevakning med likviden [proceedsKr] — regel 2 i
     * [preselectTargetLevel], med gapet (issue #150): skärmen säger *varför* nivån är förvald
     * ("9 procentenheter för lite där") och vad profilen hade valt när användaren valt annat.
     * Likviden räknas i portföljens total men på ingen nivå; null utan profil eller utan någon nivå
     * underviktad minst [MIN_GAP_PP].
     */
    fun profileSuggestion(
        holdings: List<Holding>,
        metadataByIsin: Map<String, FundMetadata>,
        targetAllocation: Map<Int, Double>,
        proceedsKr: Double?,
        pendingProceedsByLevel: Map<Int, Double> = emptyMap()
    ): LevelGap? = underweightedGaps(holdings, metadataByIsin, targetAllocation, pendingProceedsByLevel, unassignedKr = proceedsKr ?: 0.0).firstOrNull()

    /**
     * Förvald målnivå för en bevakning (SLD-5/BYT-2, ANA-13, issue #150) — nivån appens förslag
     * hämtas för och likviden räknas på (BYT-3) tills användaren väljer en annan på skärmen. **Den
     * enda platsen regeln står**; säljet ([RecordTransaction]) och skärmen som fyller i en saknad
     * nivå (`SwitchWatchViewModel`) anropar den båda.
     *
     * 1. Startad ur bytesplanen: planradens [planToLevel], oförändrad — raden *är* svaret.
     * 2. Fristående med riskprofil: nivån profilen saknar mest på ([profileSuggestion], räknad med
     *    säljets egen likvid bara i portföljens total).
     * 3. Utan profil, eller utan någon nivå som är underviktad minst [MIN_GAP_PP]: säljfondens egen
     *    nivå [sellLevel] — det närmaste "något likvärdigt" utan ett mål att mäta mot.
     *
     * Null när inget av det ger en nivå — då föreslås inget, en gissad nivå hade gett alternativ på
     * fel risk (ANA-4-principen).
     */
    fun preselectTargetLevel(planToLevel: Int?, profileSuggestion: LevelGap?, sellLevel: Int?): Int? = planToLevel ?: profileSuggestion?.level ?: sellLevel

    /**
     * Innehav vars risknivå går att avgöra. Se [plan] för varför avgiften **inte** krävs här:
     * den behövs bara för att välja säljkandidat, inte för att räkna med värdet i nivåns vikt.
     */
    private fun positionsOf(holdings: List<Holding>, metadataByIsin: Map<String, FundMetadata>): List<Position> = holdings.mapNotNull { holding ->
        val isin = holding.fund.isin ?: return@mapNotNull null
        val value = holding.currentValue ?: return@mapNotNull null
        val metadata = metadataByIsin[isin] ?: return@mapNotNull null
        val level = metadata.risk ?: return@mapNotNull null
        Position(holding, isin, level, metadata.totalFee, value)
    }

    /** Nivåernas värde ur innehaven plus likviden som väntar på köp (BYT-3). */
    private fun levelValuesOf(positions: List<Position>, pendingProceedsByLevel: Map<Int, Double>): MutableMap<Int, Double> {
        val values = positions.groupBy { it.level }.mapValuesTo(mutableMapOf()) { (_, p) -> p.sumOf { it.valueKr } }
        pendingProceedsByLevel.forEach { (level, kr) -> if (kr > 0.0) values[level] = (values[level] ?: 0.0) + kr }
        return values
    }

    /**
     * Likvid som väntar på köp, per målnivå (BYT-3, issue #144): för varje öppen bevakning med
     * känt belopp, känd målnivå och en säljtransaktion som finns — inte utgången — beloppet minus
     * de köp som redan gjorts för det. Ett köp **sedan säljdagen** i en bevakad kandidat, i
     * källförslagets köpfond eller i en fond på målnivån förbrukar likviden (köpets belopp
     * inklusive avgift).
     *
     * Ett köp förbrukas **högst en gång totalt**: bevakningarna gås igenom äldst först (säljdag,
     * sedan id), köpen i tidsordning, och ett köp som tagits av en bevakning är borta för nästa —
     * även när två bevakningar har samma målnivå. Ett köp större än det som återstår förbrukas
     * helt; överskottet förs inte vidare. Likviden kan alltså bara räknas **för lågt**, aldrig
     * dubbelt: en underräkning ger på sin höjd ett förslag för ett gap som redan är fyllt, en
     * dubbelräkning hade dolt ett gap som finns.
     *
     * Ett köp som redan **avslutat** en bevakning (dess `buyTransactionId`, öppen eller stängd)
     * är det bytets pengar och förbrukar aldrig en annan bevaknings likvid — annars räknades den
     * öppna bevakningen för lågt och planen föreslog ett nytt sälj för ett gap som är fyllt.
     *
     * Bevakningar utan känd säljtransaktion ("Bevaka alternativ" ur ett förslag) räknas inte —
     * utan transaktion är pengarna inte bevisligen fria. Fonder utan ISIN kan inte matchas.
     *
     * @param watches **alla** bevakningar, även stängda — de stängdas köptransaktioner undantas
     *   från förbrukningen; bara öppna, inte utgångna räknas som likvid.
     * @param buyIsinByRecordId källförslagens köpfond per rad-id, se [SwitchTransitions.suggestFor].
     * @param metadataByIsin risknivå per ISIN för "fond på målnivån" — de innehav som finns;
     *   en köpt fond som saknas här matchas bara som kandidat eller föreslagen fond.
     * @param ttlDays bevakningstiden (SET-8) — en äldre öppen bevakning räknas inte som likvid.
     *
     * Summan per nivå av [pendingProceeds], utan flyttöversiktens målfondsundantag – en regel, en loop.
     */
    fun pendingProceedsByLevel(
        watches: List<SwitchWatch>,
        transactions: List<Transaction>,
        funds: List<Fund>,
        buyIsinByRecordId: Map<Long, String>,
        metadataByIsin: Map<String, FundMetadata>,
        today: LocalDate,
        ttlDays: Long
    ): Map<Int, Double> = pendingProceeds(watches, transactions, funds, buyIsinByRecordId, metadataByIsin, today, ttlDays)
        .groupingBy { it.level }
        .fold(0.0) { sum, pending -> sum + pending.remainingKr }

    /**
     * En bevaknings likvid som väntar på köp (BYT-3): det som återstår av [SwitchWatch.proceedsKr] efter
     * köpen som förbrukat den, på bevakningens målnivå [level].
     */
    data class PendingProceeds(val watch: SwitchWatch, val level: Int, val remainingKr: Double)

    /**
     * Likviden som väntar på köp **per bevakning**, äldst först (säljdag, sedan id) – BYT-3:s regel,
     * som [pendingProceedsByLevel] summerar per nivå. Bara bevakningar med något kvar.
     *
     * @param alsoConsumingFundIds fonder vars köp **dessutom** får förbruka det som återstår – bara
     *   flyttöversikten (HEM-19) sätter dem, till målportföljens fonder. Det görs i ett **andra pass**
     *   efter BYT-3: först tar varje bevakning sina egna köp (kandidat, föreslagen fond, målnivå), sedan
     *   förbrukar de köp i fonderna som ingen bevakning tagit det som återstår, äldsta bevakning först
     *   och varje köp högst en gång. Ett köp som hör till en senare bevakning tas alltså aldrig av en
     *   äldre bara för att det ligger i målet. Tom (standard) = BYT-3 som den är.
     */
    fun pendingProceeds(
        watches: List<SwitchWatch>,
        transactions: List<Transaction>,
        funds: List<Fund>,
        buyIsinByRecordId: Map<Long, String>,
        metadataByIsin: Map<String, FundMetadata>,
        today: LocalDate,
        ttlDays: Long,
        alsoConsumingFundIds: Set<String> = emptySet()
    ): List<PendingProceeds> {
        val transactionIds = transactions.mapTo(mutableSetOf()) { it.id }
        val isinByFundId = funds.associate { it.fundId to it.isin }
        val purchases = transactions
            .filter { it.type == TransactionType.KOP }
            .sortedWith(compareBy({ it.epochDay }, { it.id }))
        val consumed = watches.mapNotNullTo(mutableSetOf()) { it.buyTransactionId }

        // Pass 1: BYT-3 – varje bevakning sina egna köp.
        val open = watches
            .filter { it.isOpen && !SwitchWatchCalc.isExpired(it, today, ttlDays) }
            .filter { it.sellTransactionId != null && it.sellTransactionId in transactionIds }
            .sortedWith(compareBy({ it.soldAtEpochDay }, { it.id }))
            .mapNotNull { watch ->
                val level = watch.targetLevel ?: return@mapNotNull null
                var remaining = watch.proceedsKr ?: return@mapNotNull null
                if (remaining <= 0.0) return@mapNotNull null
                val expectedIsins = watch.candidates.mapTo(mutableSetOf()) { it.isin }
                watch.sourceRecordId?.let { buyIsinByRecordId[it] }?.let { expectedIsins += it }
                remaining -= consume(purchases, consumed, watch, remaining) { purchase ->
                    val isin = isinByFundId[purchase.fundId]
                    isin != null && (isin in expectedIsins || metadataByIsin[isin]?.risk == level)
                }
                PendingProceeds(watch, level, remaining)
            }

        // Pass 2: köp i [alsoConsumingFundIds] som ingen bevakning tagit, äldsta bevakning först.
        val result = if (alsoConsumingFundIds.isEmpty()) {
            open
        } else {
            open.map { pending ->
                if (pending.remainingKr <= 0.0) return@map pending
                val used = consume(purchases, consumed, pending.watch, pending.remainingKr) { it.fundId in alsoConsumingFundIds }
                pending.copy(remainingKr = pending.remainingKr - used)
            }
        }
        return result.filter { it.remainingKr > 0.0 }
    }

    /**
     * Förbrukar köp sedan [watch]s säljdag som [matches] och ingen tagit, i tidsordning, tills [remainingKr]
     * är slut (ett köp större än resten förbrukas helt). Lägger dem i [consumed]; returnerar beloppet.
     */
    private fun consume(
        purchases: List<Transaction>,
        consumed: MutableSet<Long>,
        watch: SwitchWatch,
        remainingKr: Double,
        matches: (Transaction) -> Boolean
    ): Double {
        var used = 0.0
        for (purchase in purchases) {
            if (used >= remainingKr) break
            if (purchase.id in consumed || purchase.epochDay < watch.soldAtEpochDay || !matches(purchase)) continue
            consumed += purchase.id
            used += purchase.amount + purchase.fee
        }
        return used
    }

    /**
     * Avvikelse per nivå i procentenheter av [totalValueKr] — positiv = underviktad. Delad med
     * [SwitchEffectCalc], så riskkortets läge och planen mäter gapen på samma sätt.
     */
    internal fun gapsPp(
        targetAllocation: Map<Int, Double>,
        levelValues: Map<Int, Double>,
        totalValueKr: Double
    ): Map<Int, Double> = (targetAllocation.keys + levelValues.keys).associateWith { level ->
        ((targetAllocation[level] ?: 0.0) * totalValueKr - (levelValues[level] ?: 0.0)) / totalValueKr * 100.0
    }

    /**
     * Bytena rangordnade så att bara det första ensamt är en giltig handling — se klassens KDoc.
     *
     * @param excludedPairs avstådda byten som (säljISIN, köpISIN) (HEM-14) — tas ur
     *   kandidatmängden innan loopen, så listan blir 1..n utan luckor.
     * @param pendingProceedsByLevel likvid som väntar på köp per målnivå (BYT-3,
     *   [pendingProceedsByLevel]) — räknas som värde på nivån men kan aldrig säljas.
     */
    fun plan(
        holdings: List<Holding>,
        metadataByIsin: Map<String, FundMetadata>,
        candidates: List<Candidate>,
        targetAllocation: Map<Int, Double>,
        excludedPairs: Set<Pair<String, String>> = emptySet(),
        pendingProceedsByLevel: Map<Int, Double> = emptyMap()
    ): List<Switch> {
        if (targetAllocation.isEmpty()) return emptyList()

        // Klassificerbart = känd risknivå och känt värde. Avgiften krävs bara för att *sälja*.
        // Tidigare föll ett innehav utan känd `totalFee` ur hela beräkningen, alltså även ur
        // nämnaren och ur sin egen nivås vikt — en perfekt balanserad 50/50-portfölj där ena
        // fonden saknade avgift såg då ut som 0/100 och fick ett byte som gjorde den 75/25
        // (issue #75). Nämnaren är portföljens klassificerade värde, samma som
        // [SwitchEffectCalc] använder, så procenttalen i planen och i
        // riskkortet ovanför beskriver samma fördelning.
        val positions = positionsOf(holdings, metadataByIsin)
        // Likviden på väg (BYT-3) väger på sin målnivå och i nämnaren, men ligger inte i sellSlots.
        val levelValues = levelValuesOf(positions, pendingProceedsByLevel)
        val totalValueKr = levelValues.values.sum()
        if (totalValueKr <= 0.0) return emptyList()

        val sellSlots = positions.filter { it.feePercent != null }.toMutableList()
        val usedBuyIsins = positions.mapTo(mutableSetOf()) { it.isin }
        val switches = mutableListOf<Switch>()

        while (switches.size < MAX_SWITCHES_PER_PLAN) {
            val gapsPp = gapsPp(targetAllocation, levelValues, totalValueKr)
            val underEntry = gapsPp.filterValues { it >= MIN_GAP_PP }.maxByOrNull { it.value } ?: break
            val overEntry = gapsPp.filter { it.key != underEntry.key && it.value <= -MIN_GAP_PP }.minByOrNull { it.value } ?: break

            // Bara positioner med känd avgift kan säljas — ligger hela överviktens värde i en
            // fond utan avgiftsuppgift ges ingen plan alls, hellre än ett byte på en gissning.
            // Dyrast först; ett avstått par (HEM-14) är inte ett alternativ för just den säljfonden,
            // så saknar den dyraste en kandidat prövas nästa position på nivån — planen numreras om
            // 1..n i stället för att tömmas av ett avstående.
            val match = sellSlots
                .filter { it.level == overEntry.key }
                .sortedByDescending { it.feePercent!! }
                .firstNotNullOfOrNull { slot ->
                    val excludedForSell = excludedPairs.filter { it.first == slot.isin }.mapTo(mutableSetOf()) { it.second }
                    rankBuyCandidates(candidates, underEntry.key, usedBuyIsins + excludedForSell)
                        .takeIf { it.isNotEmpty() }
                        ?.let { slot to it }
                } ?: break
            val (sellSlot, ranked) = match
            val buyCandidate = ranked.first()

            // Storleksbestäm bytet till gapet — se klassens KDoc. Båda gapen är uttryckta i
            // procentenheter av portföljen, så de räknas om till kronor mot samma total.
            val underShortfallKr = underEntry.value / 100.0 * totalValueKr
            val overExcessKr = -overEntry.value / 100.0 * totalValueKr
            val switchValueKr = minOf(sellSlot.valueKr, underShortfallKr, overExcessKr)
            if (switchValueKr <= 0.0) break

            switches += Switch(
                sellFund = sellSlot.holding.fund,
                sellValueKr = switchValueKr,
                buyIsin = buyCandidate.metadata.isin,
                buyName = buyCandidate.metadata.name,
                fromLevel = sellSlot.level,
                toLevel = underEntry.key,
                feeDelta = buyCandidate.metadata.totalFee!! - sellSlot.feePercent!!,
                alternatives = ranked.drop(1).take(MAX_ALTERNATIVES)
            )
            usedBuyIsins += buyCandidate.metadata.isin

            // Såldes hela positionen är slotten förbrukad; annars ligger resten kvar och kan
            // fylla en annan underviktad nivå i en senare iteration.
            val remainingKr = sellSlot.valueKr - switchValueKr
            if (remainingKr <= 0.0) {
                sellSlots.remove(sellSlot)
            } else {
                sellSlots[sellSlots.indexOf(sellSlot)] = sellSlot.copy(valueKr = remainingKr)
            }
            levelValues[sellSlot.level] = (levelValues[sellSlot.level] ?: 0.0) - switchValueKr
            levelValues[underEntry.key] = (levelValues[underEntry.key] ?: 0.0) + switchValueKr
        }

        return switches
    }

    /**
     * Nivåns köpkandidater i bytesplanens rangordning (issue #239): **översta kvartilen** på
     * [Candidate.twelveMonthReturn] sorterad på lägst avgift, därefter resten i avkastningsordning.
     * Det första elementet är köpfonden planen väljer, de följande dess alternativ — en och samma
     * funktion, så valet och alternativen inte kan glida isär. Lika avgift inom kvartilen avgörs av
     * avkastningen (stabil sortering), lika avkastning av ordningen in.
     *
     * Regeln förutsätter att [candidates] är nivåns **avkastningsrangordnade** köpbara fonder; hämtas
     * de i avgiftsordning blir avkastningen bara en särskiljare mellan de billigaste och den uppmätta
     * kanten uteblir (issue #75, punkt 3). Kandidater utan avgift, på en annan nivå eller i
     * [excludeIsins] tas inte med.
     */
    fun rankBuyCandidates(candidates: List<Candidate>, level: Int, excludeIsins: Set<String>): List<Candidate> {
        val atLevel = candidates.filter { it.metadata.risk == level && it.metadata.isin !in excludeIsins && it.metadata.totalFee != null }
        if (atLevel.isEmpty()) return emptyList()
        val sortedByReturn = atLevel.sortedByDescending { it.twelveMonthReturn }
        val quartileCount = ceil(sortedByReturn.size * 0.25).toInt().coerceAtLeast(1)
        return sortedByReturn.take(quartileCount).sortedBy { it.metadata.totalFee!! } + sortedByReturn.drop(quartileCount)
    }
}
