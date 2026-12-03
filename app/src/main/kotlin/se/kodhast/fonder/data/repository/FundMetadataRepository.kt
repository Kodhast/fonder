package se.kodhast.fonder.data.repository

import android.util.Log
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import se.kodhast.fonder.data.common.suspendRunCatching
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.network.AvanzaEtfParser
import se.kodhast.fonder.data.network.AvanzaFundListParser
import se.kodhast.fonder.data.network.AvanzaFundListRequestBuilder
import se.kodhast.fonder.data.network.AvanzaSource
import se.kodhast.fonder.data.network.findSekEtfListing
import se.kodhast.fonder.data.room.daos.FundMetadataDao
import se.kodhast.fonder.data.room.entities.FundAlternativeIsinsCodec
import se.kodhast.fonder.data.room.entities.FundMetadataEntity
import se.kodhast.fonder.domain.model.FundFilterVocabulary
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundScreenQuery
import se.kodhast.fonder.domain.model.FundScreenSortDirection
import se.kodhast.fonder.domain.model.InstrumentType
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.usecase.FeeComparisonCalc
import se.kodhast.fonder.domain.usecase.FundMetadataFreshness
import se.kodhast.fonder.domain.usecase.FundNameKey
import se.kodhast.fonder.domain.usecase.FundNameMatcher
import se.kodhast.fonder.domain.usecase.FundScreenFilter
import se.kodhast.fonder.domain.usecase.SwitchPlanCalc

/**
 * Kontrakt för fondmetadata (avgift, kategori, fondtyp, risk, se KRAVLISTA TP-21) — sökbart
 * via Avanzas odokumenterade fond-API (samma källa som TP-14), skrivs igenom till en lokal
 * cache som samma fråga kan besvaras ur offline (ÖV-6). Rent datalager, ingen UI ännu — se
 * issue #57.
 */
interface FundMetadataRepository {
    /**
     * Kör [query] mot källan och skriver igenom resultatet till cachen. Nätverksfel eller ett
     * ur funktion oduglig källa (fel/tomt svar) faller tillbaka på att filtrera den lokala
     * cachen med samma semantik ([FundScreenFilter]) — krascha aldrig, degradera till cache
     * (samma princip som [FundPriceRepository]).
     */
    suspend fun query(query: FundScreenQuery): List<FundMetadata>

    /**
     * Köpbarhet hos banken användaren handlar hos (SET-13, issue #308) för en fond som redan finns i
     * cachen (via [isin]) — null om svaret är okänt. Banken läses ur
     * [PreferencesRepository.tradingPlatform] vid varje anrop.
     *
     * - **Handelsbanken:** null om fonden inte är känd sedan tidigare (ingen namn/ISIN att slå upp
     *   med). Verifierar en namnkandidat i fondlista-katalogen mot [isin] (samma princip som
     *   `ImportFundMatcher`, TP-13) i stället för att lita på namnmatchning ensam (andelsklassfamiljer,
     *   issue #45). Resultatet (träff eller miss) cachas med en egen TTL ([FundMetadataFreshness]) — så
     *   samma fond inte slås upp om vid varje anrop. En bevakad ETF ([InstrumentType.ETF], issue #304)
     *   prövas aldrig: den handlas på börsen, inte via fondlista-katalogen, och svaret är null (okänt)
     *   utan nätanrop.
     * - **Avanza:** sant för en fond vars rad i cachen hämtats ur Avanza **i dag** — utan något nätanrop och
     *   utan fondlista. Kandidaterna kommer ur Avanzas fondlista (`fund-guide/list`), som skriver raden med
     *   dagens datum, så en kandidat ur källans svar är alltid köpbar. Varje rad i cachen kommer från Avanza
     *   (fondlistan, eller för en bevakad ETF Avanzas notering i kronor). En saknad rad, eller en från en
     *   tidigare dag (kandidater ur cachen när källan inte svarar), är null: okänt, inte nej.
     *   Svaret cachas inte — det följer av källan, och `availableAtHandelsbanken` behåller sin betydelse.
     *   Fondlistan säger inte om en fond är stängd för köp; en sådan räknas ändå som köpbar.
     */
    suspend fun resolveAvailability(isin: String): Boolean?

    /** Senast kända filtervokabulär, se [se.kodhast.fonder.data.datastore.PreferencesRepository.fundFilterVocabulary]. */
    fun observeFilterVocabulary(): Flow<FundFilterVocabulary>

    /**
     * Föreslår billigare, ISIN-verifierat köpbara alternativ till innehavet med [isin]
     * (ANA-9, issue #59) — se [FeeComparisonCalc] för matchningsregeln (identisk
     * exponering, strikt lägre avgift). [holdingValue] är innehavets nuvarande värde
     * (netShares × senaste NAV), används för att räkna årsbesparingen i kronor.
     *
     * Null om [isin] inte kan slås upp i källans universum eller saknar känd avgift —
     * inget att jämföra med (UI visar "kunde inte jämföras"). Null också när ingen kandidat
     * verifierades och minst en kandidats köpbarhet var okänd (källan svarade inte), och när
     * banken (SET-13) byttes medan jämförelsen pågick: inget av det sparas. Tom lista om inga
     * kvalificerade, köpbara alternativ hittades. Köpbarheten verifieras budgeterat (ett
     * fåtal kandidater visas, ett begränsat antal prövas) och kan därför ta flera
     * nätverksanrop — körs asynkront, blockerar aldrig UI.
     *
     * Null utan nätanrop för en bevakad ETF ([InstrumentType.ETF], issue #304): jämförelsen kräver
     * källans avgift och dimension-taggar, som en ETF inte har.
     */
    suspend fun suggestCheaperAlternatives(isin: String, holdingValue: Double): List<FeeComparisonCalc.Alternative>?

    /**
     * Fondmetadata för [isins] (HEM-5, issue #60) — cache-först: en färsk cachad rad
     * (yngre än [FundMetadataFreshness.FEE_TTL_DAYS]) kostar inget nätanrop, en saknad eller
     * inaktuell rad hämtas om. Isin som inte kan slås upp i källans universum saknas i
     * resultatkartan — anroparen ska räkna det innehavet som "okänd avgift", aldrig gissa.
     *
     * En bevakad ETF ([InstrumentType.ETF], issue #304) finns inte i fondlistan (`fund-guide/list`)
     * och slås i stället upp via ETF-sökningen och detaljvyn `market-etf/{id}/details`
     * ([AvanzaEtfParser.parseFundFacts]): risknivå, kategori och utgivare, men ingen avgift. Raden
     * cachas med samma TTL som fondernas, så en ETF kostar två anrop per TTL-period. Går
     * uppslaget inte skrivs ingen rad (en inaktuell rad behålls), och nästa anrop försöker igen.
     */
    suspend fun metadataFor(isins: List<String>): Map<String, FundMetadata>

    /**
     * Som [metadataFor], men **enbart ur cachen** — läser aldrig nätverket, ens för en saknad
     * eller inaktuell rad (SET-5/facit, issue #80). Facit slår upp fondnamn för varje inspelat
     * förslag, och historiken kan innehålla hundratals ISIN: en cache-först-läsning hade blivit
     * en burst av uppslag varje gång skärmen öppnas, exakt den kostnad HEM-5/HEM-8 redan lagt
     * på bakgrundsworkerns backstop. Saknas raden utelämnas ISIN:et ur kartan — anroparen ska
     * visa det som okänt, aldrig gissa.
     */
    suspend fun cachedMetadataFor(isins: List<String>): Map<String, FundMetadata>

    /**
     * Slår upp ETF:en [isin] i ETF-sökningen och detaljvyn och skriver raden till cachen, som [metadataFor] gör
     * för en **bevakad** ETF – för en ETF som inte bevakas, t.ex. en vald jämförelsefond (HEM-10), så att
     * [cachedMetadataFor] känner dess namn. Null – och ingen rad – om den inte går att slå upp.
     */
    suspend fun cacheEtfFacts(isin: String): FundMetadata? = null

    /**
     * Risknivå per **normaliserat fondnamn** ([FundNameKey]) ur cachen, aldrig nätverket
     * (UI-10, issue #85). Finns för fondsök, vars träffar kommer ur fondlista-katalogen och
     * saknar ISIN (`HandelsbankenHtmlParser.parseFundCatalog`) — utan ett ISIN att slå upp är
     * namnet den enda kopplingen till metadatan.
     *
     * Bara cachen, av samma skäl som [cachedMetadataFor]: katalogen är ~1500 fonder, och ett
     * nätverksuppslag per rad vore en burst varje gång listan filtreras om. Fonder som inte
     * hunnit hamna i cachen saknas därför i kartan och visas som okänd risk — cachen fylls på
     * av innehavens (HEM-5/POR-9) och bytesplanens (HEM-8) egna uppslag över tid.
     */
    suspend fun cachedRiskByFundName(): Map<String, Int>

    /**
     * Kända risknivåer på källans skala (TP-21, SET-3/issue #68) — unionen av senast kända
     * filtervokabulär ([se.kodhast.fonder.data.datastore.PreferencesRepository.fundFilterVocabulary],
     * som bara fylls av Fondsök/ANA-9:s frågeflöden och därför kan vara tom för en användare
     * som aldrig öppnat dem) och de redan cachade fondernas egen `risk` (fylld redan av
     * HEM-5/POR-9:s [metadataFor]-anrop, mer pålitligt populerad för en användare med
     * innehav). Läser aldrig nätverket. Tom lista om ingen fondmetadata alls hämtats än —
     * aldrig en hårdkodad skala.
     */
    suspend fun knownRiskLevels(): List<Int>

    /**
     * Köpkandidater på [level] för bytesplanen (HEM-8, issue #70) — samma
     * köpbarhetsverifieringsmekanik som [suggestCheaperAlternatives]/ANA-9 (issue #59): frågar
     * källan för risknivån **sorterad på högst 12-månadersavkastning** (källans sida rymmer
     * bara 20 träffar, TP-21 — sorteringen avgör därför vilken ände av nivån som blir synlig,
     * se issue #75), behåller bara kandidater med känd [FundMetadata.developmentOneYear]
     * (annars ingen signal att rangordna på, se [SwitchPlanCalc]) och känd avgift, och
     * ISIN-verifierar köpbarhet budgeterat. Resultatet är rangordnat på avkastning, fallande.
     * [excludeIsins] hoppas över innan verifiering (redan sålda/köpta i samma plan, eller
     * redan innehavda fonder). Tom lista om inga kvalificerade, köpbara kandidater hittades —
     * aldrig en gissad kandidat.
     */
    suspend fun findSwitchCandidates(level: Int, excludeIsins: Set<String>): List<SwitchPlanCalc.Candidate>

    /**
     * Som [findSwitchCandidates], men säger också om köpbarhetsuppslaget misslyckades
     * ([SwitchPlanCalc.CandidateSearch.lookupFailed], issue #149) — bevakningsskärmen (ANA-13)
     * skiljer "inga köpbara på nivån" från "det gick inte att kontrollera".
     *
     * Med [indexOnly] (bevakningens filter, ANA-13, issue #150) innehåller svaret bara indexfonder
     * ([FundMetadata.indexFund]) — aldrig en fond utanför filtret; finns ingen ges
     * [SwitchPlanCalc.CandidateSearch] utan kandidater. Hur poolen hämtas är implementationens sak
     * ([AvanzaFundMetadataRepository.searchSwitchCandidates] filtrerar före verifieringen och bläddrar).
     *
     * Defaulten finns bara för testfakes som inte driver det beteendet: den har ingen pool att
     * filtrera i, utan sållar [findSwitchCandidates] svar i efterhand, och den kan inte se uppslagen
     * och svarar därför aldrig "misslyckades".
     */
    suspend fun searchSwitchCandidates(level: Int, excludeIsins: Set<String>, indexOnly: Boolean = false): SwitchPlanCalc.CandidateSearch = SwitchPlanCalc.CandidateSearch(
        findSwitchCandidates(level, excludeIsins).filter { !indexOnly || it.metadata.indexFund },
        lookupFailed = false
    )
}

@Singleton
class AvanzaFundMetadataRepository internal constructor(
    private val source: AvanzaSource,
    private val dao: FundMetadataDao,
    private val preferencesRepository: PreferencesRepository,
    private val fundPriceRepository: FundPriceRepository,
    private val transactionRepository: TransactionRepository,
    private val platformSwitch: TradingPlatformSwitch,
    /** Dagens datum – fast i testerna, så att "hämtad i dag" och TTL:erna inte beror på klockan. */
    private val today: () -> LocalDate
) : FundMetadataRepository {

    @Inject
    constructor(
        source: AvanzaSource,
        dao: FundMetadataDao,
        preferencesRepository: PreferencesRepository,
        fundPriceRepository: FundPriceRepository,
        transactionRepository: TransactionRepository,
        platformSwitch: TradingPlatformSwitch
    ) : this(source, dao, preferencesRepository, fundPriceRepository, transactionRepository, platformSwitch, LocalDate::now)

    /**
     * ISIN för de bevakade fonder som är ETF:er (issue #304) — läses ur fonderna vid behov, aldrig
     * cachat, så en nyss tillagd ETF räknas direkt. Bara bevakade fonder bär en instrumenttyp; ett
     * okänt ISIN (en kandidat ur fondlistan) är aldrig en ETF här.
     */
    private suspend fun etfIsins(): Set<String> = transactionRepository.observeFunds().first()
        .filter { it.instrumentType == InstrumentType.ETF }
        .mapNotNullTo(mutableSetOf()) { it.isin }

    /**
     * Senast kända `totalNoFunds` för en **obefiltrerad** fråga — baslinjen som avslöjar om
     * källan tyst slutat respektera ett kategoriskt filter (samma antal träffar som
     * obefiltrerat, se KRAVLISTA TP-21). I minnet bara (som `cachedCatalog` i
     * [HandelsbankenFundPriceRepository]) — nollställs vid processomstart, vilket bara gör att
     * den allra första filtrerade frågan i en ny process inte kan avslöja tystnaden, ingen
     * korrekthetsrisk.
     */
    private var lastKnownUnfilteredTotal: Int? = null

    override fun observeFilterVocabulary(): Flow<FundFilterVocabulary> = preferencesRepository.fundFilterVocabulary

    override suspend fun query(query: FundScreenQuery): List<FundMetadata> = queryPage(query).funds

    /** En sida ur [query], med om den kom från källan ([live]) eller ur cachen. */
    private class Page(val funds: List<FundMetadata>, val live: Boolean)

    /**
     * [query] med svarets ursprung. [storeVocabulary] false för följdsidor i en bläddring: varje
     * sida bär samma vokabulär, och den skrivs till DataStore en gång, inte per sida.
     */
    private suspend fun queryPage(query: FundScreenQuery, storeVocabulary: Boolean = true): Page {
        val live = fetchLive(query) ?: return Page(offlineQuery(query), live = false)

        if (live.funds.isNotEmpty()) {
            dao.upsertAll(live.funds.map { it.toEntityPreservingDerivedState() })
        }
        if (storeVocabulary && live.vocabulary.filters.isNotEmpty()) {
            preferencesRepository.setFundFilterVocabulary(live.vocabulary)
        }

        if (!query.hasCategoricalFilters()) {
            // Bara en fråga helt utan filter (varken kategoriskt, avgiftstak eller fritext) speglar
            // hela universumet — en maxTotalFee-only fråga (t.ex. FeeComparisonCalc.candidateQuery
            // för ett innehav utan egna dimension-taggar) har redan en verifierat respekterad
            // avgränsning och skulle annars förorena baslinjen med sitt eget, mindre antal.
            if (query.maxTotalFee == null && query.nameContains == null) {
                lastKnownUnfilteredTotal = live.totalNoFunds
            }
            return Page(live.funds, live = true)
        }

        val baseline = lastKnownUnfilteredTotal
        if (baseline != null && live.totalNoFunds == baseline) {
            Log.w(TAG, "Källan verkar ha ignorerat filtret (samma antal träffar som obefiltrerat) — filtrerar lokalt")
            return Page(offlineQuery(query), live = false)
        }
        return Page(live.funds, live = true)
    }

    private suspend fun fetchLive(query: FundScreenQuery): AvanzaFundListParser.ParsedFundListPage? = runCatching {
        val payload = AvanzaFundListRequestBuilder.buildPayload(query)
        AvanzaFundListParser.parse(source.fetchFundList(payload))
    }.onFailure { e ->
        Log.w(TAG, "Kunde inte hämta fondmetadata, faller tillbaka på cachen", e)
    }.getOrNull()

    private suspend fun offlineQuery(query: FundScreenQuery): List<FundMetadata> = FundScreenFilter.apply(dao.getAll().map { it.toDomain() }, query)

    /**
     * En färsk [FundMetadata] från källan bär aldrig köpbarhet eller jämförelseresultat (de
     * sätts bara av [resolveAvailability] respektive [suggestCheaperAlternatives])
     * — utan den här sammanslagningen skulle varje ny livehämtning tyst nollställa redan
     * uppslagen köpbarhet/jämförelse för en fond som råkar dyka upp i resultatet igen, i strid
     * med att "både träff och miss cachas" (TP-21) och att en persisterad jämförelse (HEM-6,
     * issue #61) ska överleva tills den blir inaktuell — inte tills nästa oberoende livehämtning.
     */
    private suspend fun FundMetadata.toEntityPreservingDerivedState(): FundMetadataEntity {
        val existing = dao.getByIsin(isin)
        return FundMetadataEntity.fromDomain(this, fetchedAtEpochDay = today().toEpochDay()).copy(
            availableAtHandelsbanken = existing?.availableAtHandelsbanken,
            availabilityResolvedAtEpochDay = existing?.availabilityResolvedAtEpochDay,
            cheapestAlternativeIsin = existing?.cheapestAlternativeIsin,
            cheapestAlternativeFee = existing?.cheapestAlternativeFee,
            shownAlternativeIsinsJson = existing?.shownAlternativeIsinsJson ?: "[]",
            comparisonResolvedAtEpochDay = existing?.comparisonResolvedAtEpochDay
        )
    }

    override suspend fun resolveAvailability(isin: String): Boolean? = resolveAvailability(isin, preferencesRepository.tradingPlatform.first())

    /**
     * Köpbarheten mot [platform] — jämförelsen och kandidatsökningen läser banken **en** gång och prövar varje
     * kandidat mot samma bank, också om valet ändras medan de pågår.
     */
    private suspend fun resolveAvailability(isin: String, platform: TradingPlatform): Boolean? = when (platform) {
        TradingPlatform.HANDELSBANKEN -> resolveHandelsbankenAvailability(isin)
        TradingPlatform.AVANZA -> resolveAvanzaAvailability(isin)
    }

    /** Avanza: en rad som Avanza gett i dag är en fond Avanza säljer — se [resolveAvailability]. Inget nätanrop. */
    private suspend fun resolveAvanzaAvailability(isin: String): Boolean? {
        val cached = dao.getByIsin(isin) ?: return null
        return true.takeIf { cached.fetchedAtEpochDay == today().toEpochDay() }
    }

    private suspend fun resolveHandelsbankenAvailability(isin: String): Boolean? {
        val cached = dao.getByIsin(isin) ?: return null

        val resolvedAt = cached.availabilityResolvedAtEpochDay
        if (cached.availableAtHandelsbanken != null && resolvedAt != null &&
            !FundMetadataFreshness.isStale(resolvedAt, today())
        ) {
            return cached.availableAtHandelsbanken
        }

        // En ETF handlas på börsen, inte via fondlista-katalogen: inget att pröva (issue #304).
        if (isin in etfIsins()) return null

        // Null = katalogen gick inte att hämta. Då är svaret okänt, inte "nej": skriv ingen
        // cache, så nästa körning försöker igen i stället för att låsa fast en påhittad miss
        // i AVAILABILITY_TTL_DAYS dygn.
        val available = resolveViaFondlistaCatalog(cached.name, isin) ?: return null
        dao.upsert(
            cached.copy(
                availableAtHandelsbanken = available,
                availabilityResolvedAtEpochDay = today().toEpochDay()
            )
        )
        return available
    }

    /**
     * ISIN-verifierar upp till [MAX_ISIN_VERIFICATIONS] rankade namnkandidater i
     * Handelsbankens fondlista-katalog mot [isin] — samma princip som
     * `HandelsbankenFundPriceRepository.resolveFondlistaFundId`/`ImportFundMatcher` (regel 4).
     * Ren namnmatchning räcker inte: en andelsklassfamilj kan rangordna fel syskonfond högst
     * (issue #45), så bara en ISIN-bekräftad träff räknas som köpbar.
     *
     * **Null när katalogen inte kunde hämtas** — ett obesvarat "vet inte", skilt från ett
     * verifierat `false`. Tidigare gav en tom katalog vid nätverksfel ett `false` som såg
     * auktoritativt ut, cachades i 30 dygn och tyst slog ut både ANA-9 och hela bytesplanen.
     *
     * Samma gäller två andra sätt att inte få svar (issue #153): en katalog **utan fonder** (källan
     * listar ~1500, så en tom lista är ett svar som inte kom fram, t.ex. en brandväggskontroll) och
     * en fondsida vars ISIN inte gick att läsa. Bara när varje prövad kandidat gav ett ISIN, och
     * inget var [isin], är svaret ett verifierat `false`.
     */
    private suspend fun resolveViaFondlistaCatalog(fundName: String, isin: String): Boolean? {
        val catalog = fundPriceRepository.fetchFundCatalog() ?: return null
        if (catalog.funds.isEmpty()) return null
        var unknown = false
        for (match in FundNameMatcher.rankedMatches(fundName, catalog.funds).take(MAX_ISIN_VERIFICATIONS)) {
            when (fundPriceRepository.lookupIsin(match.fund.fundId)) {
                isin -> return true
                null -> unknown = true
                else -> Unit
            }
        }
        return if (unknown) null else false
    }

    override suspend fun suggestCheaperAlternatives(isin: String, holdingValue: Double): List<FeeComparisonCalc.Alternative>? {
        // En ETF saknar källans avgift och taggar — jämförelsen kan aldrig göras (issue #304).
        if (isin in etfIsins()) return null
        // Banken läses en gång: hela jämförelsen prövas mot samma utbud (SET-13).
        val platform = preferencesRepository.tradingPlatform.first()
        val held = findByIsin(isin) ?: return null
        if (held.totalFee == null) return null

        val candidates = query(FeeComparisonCalc.candidateQuery(held))
        val ranked = FeeComparisonCalc.rank(held, candidates, holdingValue)

        val verified = mutableListOf<FeeComparisonCalc.Alternative>()
        var unknown = false
        for (alternative in ranked.take(MAX_VERIFICATION_ATTEMPTS)) {
            if (verified.size >= MAX_VERIFIED_ALTERNATIVES) break
            when (resolveAvailability(alternative.candidate.isin, platform)) {
                true -> verified += alternative
                null -> unknown = true
                false -> Unit
            }
        }
        // Ingen verifierad och minst en okänd: köpbarheten gick inte att kontrollera (källan eller katalogen
        // svarade inte). Det är "kunde inte jämföras", inte "redan bland de billigaste" – och sparas inte, så
        // nästa körning försöker igen i stället för att låsa fast ett påhittat svar (samma regel som
        // lookupFailed i searchSwitchCandidates).
        if (verified.isEmpty() && unknown) return null
        // Bytte användaren bank medan jämförelsen pågick gäller den fel utbud (SET-13): den sparas inte och
        // returneras inte, så bakgrundsskanningen inte spelar in den gamla bankens alternativ i Facit. Kontrollen
        // och skrivningen sker under bankbytets lås, så inget byte hinner emellan.
        return platformSwitch.whileStill(platform) {
            persistComparisonResult(isin, verified)
            verified
        }
    }

    /**
     * Sparar resultatet av en jämförelse för portföljens samlade besparingspotential
     * (HEM-6, issue #61) — [shown] är redan rankad på störst besparing (samma sak som lägst
     * avgift, eftersom `annualSavingsKr` är monotont avtagande i kandidatens avgift för ett
     * givet innehav och värde), så det första elementet är det billigaste verifierade
     * alternativet. Kronbesparingen sparas medvetet inte — bara avgiften, så den kan räknas om
     * ur innehavets aktuella värde vid visning i stället för att bli fel så fort NAV rör sig.
     * Tom [shown] (ingen kandidat kvalificerade eller verifierades) sparas som "jämfört, inget
     * billigare hittades" — skilt från att aldrig ha jämförts alls, se
     * [FundMetadata.comparisonResolvedAtEpochDay].
     *
     * **Hela** listan sparas, inte bara det billigaste (issue #93): alternativen är varandras
     * alternativ och vilket som helst av dem kan vara det användaren faktiskt byter till, så
     * facit måste kunna spela in vart och ett som ett givet råd (SET-5). HEM-6 läser fortsatt
     * bara `cheapestAlternative*`.
     */
    private suspend fun persistComparisonResult(isin: String, shown: List<FeeComparisonCalc.Alternative>) {
        val cached = dao.getByIsin(isin) ?: return
        val best = shown.firstOrNull()
        dao.upsert(
            cached.copy(
                cheapestAlternativeIsin = best?.candidate?.isin,
                cheapestAlternativeFee = best?.candidateFeePercent,
                shownAlternativeIsinsJson = FundAlternativeIsinsCodec.encode(shown.map { it.candidate.isin }),
                comparisonResolvedAtEpochDay = today().toEpochDay()
            )
        )
    }

    /**
     * Slår upp en enskild fonds metadata exakt via ISIN (källans `name`-filter accepterar
     * ett ISIN och ger då en enda träff, TP-21) — medvetet **inte** via [query]: dess
     * offline-fallback matchar [FundScreenQuery.nameContains] mot fondens **namn**
     * ([FundScreenFilter]), inte ISIN, och dess baslinjelogik för "källan ignorerar
     * filtret tyst" är bara meningsfull för kategoriska frågor — ett ISIN-uppslag skulle
     * annars förorena [lastKnownUnfilteredTotal] med totalen för en enda fond. Faller
     * tillbaka på cachen direkt vid nätverksfel, precis som [query].
     *
     * Returnerar alltid den **lagrade** raden, aldrig livesvaret rakt av: källan känner inte
     * till appens härledda fält ([FundMetadata.availableAtHandelsbanken],
     * `cheapestAlternative*`, [FundMetadata.comparisonResolvedAtEpochDay]), så ett livesvar
     * bär dem alltid som null. [toEntityPreservingDerivedState] bevarar dem i databasen —
     * men returnerades livesvaret tappades de ändå på vägen ut, och HEM-6 rapporterade
     * "0 av N jämförda" trots en färsk sparad jämförelse.
     */
    private suspend fun findByIsin(isin: String): FundMetadata? {
        val live = fetchLive(FundScreenQuery(nameContains = isin))
        if (live != null && live.funds.isNotEmpty()) {
            dao.upsertAll(live.funds.map { it.toEntityPreservingDerivedState() })
        }
        return dao.getByIsin(isin)?.toDomain()
    }

    override suspend fun metadataFor(isins: List<String>): Map<String, FundMetadata> {
        val currentDay = today()
        val result = mutableMapOf<String, FundMetadata>()
        // Läses först när en rad behöver hämtas — en helt färsk cache rör inte fonderna.
        var etfIsins: Set<String>? = null
        for (isin in isins.distinct()) {
            val cached = dao.getByIsin(isin)
            val metadata = if (cached != null && !FundMetadataFreshness.isStale(cached.fetchedAtEpochDay, currentDay, FundMetadataFreshness.FEE_TTL_DAYS)) {
                cached.toDomain()
            } else if (isin in (etfIsins ?: etfIsins().also { etfIsins = it })) {
                // Fondlistan har inga ETF:er (verifierat 2026-12-02) — ett anrop dit vore bortkastat.
                findEtfByIsin(isin) ?: cached?.toDomain()
            } else {
                findByIsin(isin)
            }
            if (metadata != null) result[isin] = metadata
        }
        return result
    }

    /**
     * Fondfakta för ETF:en [isin] ur ETF-sökningen och detaljvyn (issue #304), skriven till cachen
     * med bevarat härlett tillstånd ([toEntityPreservingDerivedState]). Null — och ingen rad — om
     * ETF:en saknar notering i kronor, svaret inte går att tolka eller ett anrop felar; aldrig en
     * krasch. Bara noteringen i kronor används, samma som för kurserna (`AvanzaPriceSource`).
     */
    private suspend fun findEtfByIsin(isin: String): FundMetadata? {
        val listing = source.findSekEtfListing(isin) ?: return null
        val facts = suspendRunCatching { AvanzaEtfParser.parseFundFacts(source.fetchEtfDetails(listing.orderbookId), isin, listing) }
            .onFailure { Log.w(TAG, "Kunde inte hämta ETF-fakta för $isin", it) }
            .getOrNull() ?: return null
        dao.upsert(facts.toEntityPreservingDerivedState())
        return dao.getByIsin(isin)?.toDomain()
    }

    override suspend fun cacheEtfFacts(isin: String): FundMetadata? = findEtfByIsin(isin)

    override suspend fun cachedMetadataFor(isins: List<String>): Map<String, FundMetadata> {
        val distinct = isins.distinct()
        if (distinct.isEmpty()) return emptyMap()
        // Ingen färskhetsgate här, till skillnad från metadataFor: en inaktuell rad är fortfarande
        // rätt *namn* på fonden, och namnet är allt facit behöver. Att kasta den och hämta om vore
        // just nätverkskostnaden metoden finns för att undvika.
        return dao.getByIsins(distinct).associate { it.isin to it.toDomain() }
    }

    override suspend fun cachedRiskByFundName(): Map<String, Int> = // Sista raden vinner vid namnkollision (andelsklasser med identiskt normaliserat namn).
        // Ett godtyckligt men konsekvent val: alternativet vore att utelämna kollisioner helt,
        // men två andelsklasser av samma fond har i praktiken samma risknivå — det är den
        // siffran som visas, oavsett vilken rad den lästes ur.
        dao.getKnownRisks().associate { FundNameKey.of(it.name) to it.risk }

    override suspend fun knownRiskLevels(): List<Int> {
        // Källans egen `type`-sträng för risk-dimensionen är "risk" (verifierat live
        // 2026-08-01, samma `filterCounts`-svar som TP-21 i övrigt bygger vokabulären ur).
        val fromVocabulary = preferencesRepository.fundFilterVocabulary.first().filters[RISK_VOCABULARY_KEY].orEmpty().mapNotNull { it.toIntOrNull() }
        val fromCache = dao.getAll().mapNotNull { it.risk }
        return (fromVocabulary + fromCache).distinct().sorted()
    }

    override suspend fun findSwitchCandidates(level: Int, excludeIsins: Set<String>): List<SwitchPlanCalc.Candidate> = searchSwitchCandidates(level, excludeIsins).candidates

    /**
     * Med [indexOnly] (issue #150) sållas fonder som inte är indexfonder bort **före** rangordning
     * och köpbarhetsverifiering, så budgeten inte går åt till fonder filtret ändå tar bort. Källan
     * har inget verifierat filter för indexfonder ([FundScreenQuery] saknar det, TP-21), och en
     * enda sida är nivåns 20 bästa på 1-årsavkastning — där är indexfonderna oftast inte. Därför
     * bläddras nivån med `startIndex`, högst [MAX_INDEX_PAGES] sidor, tills poolen räcker till
     * verifieringsbudgeten, sidan är sista (kort) eller inte gav något nytt (en källa som
     * ignorerar `startIndex` ger samma sida igen). En följdsida som inte kom från källan (cachen
     * svarade i stället) avbryter bläddringen och används inte — cachens sida 2 är inte källans —
     * och räcker förslagen då inte ges [SwitchPlanCalc.CandidateSearch.lookupFailed]. Svarar cachen
     * redan på första sidan sållas hela den cachade nivån på indexfonder innan sidan tas.
     * Filtervokabulären skrivs bara av första sidan. Utan filtret hämtas en sida, som förut.
     */
    override suspend fun searchSwitchCandidates(level: Int, excludeIsins: Set<String>, indexOnly: Boolean): SwitchPlanCalc.CandidateSearch {
        // Banken läses en gång: varje kandidat prövas mot samma utbud (SET-13).
        val platform = preferencesRepository.tradingPlatform.first()
        val pool = mutableListOf<FundMetadata>()
        val seen = mutableSetOf<String>()
        var unsorted = false
        var pagingCut = false
        for (page in 0 until if (indexOnly) MAX_INDEX_PAGES else 1) {
            // Källans sida är hårt låst till 20 träffar (TP-21), så sorteringen avgör *vilken ände*
            // av nivån som ens blir synlig. Tidigare hämtades den billigaste änden, varpå
            // SwitchPlanCalcs kvartilregel bara kunde särskilja de billigaste fonderna inbördes och
            // den uppmätta avkastningskanten (#72) aldrig applicerades — issue #75, punkt 3.
            val pageQuery = FundScreenQuery(
                risk = listOf(level.toString()),
                sortField = SORT_FIELD_DEVELOPMENT_ONE_YEAR,
                sortDirection = FundScreenSortDirection.DESCENDING,
                startIndex = page * FundScreenFilter.PAGE_SIZE
            )
            val fetched = queryPage(pageQuery, storeVocabulary = page == 0)
            if (page > 0 && !fetched.live) {
                // Källan svarade inte på en följdsida — det som inte hittats är okänt, inte "inga".
                pagingCut = true
                break
            }
            // Svarade cachen redan på första sidan med filtret på: hela den cachade nivån sållas på
            // indexfonder **innan** sidan tas — cachens topp 20 på avkastning är sällan indexfonder.
            val results = if (!fetched.live && indexOnly) {
                FundScreenFilter.apply(dao.getAll().map { it.toDomain() }.filter { it.indexFund }, pageQuery)
            } else {
                fetched.funds
            }
            if (!results.isSortedByOneYearDescending()) unsorted = true
            val fresh = results.filter { seen.add(it.isin) }
            pool += fresh.filter {
                it.isin !in excludeIsins && it.developmentOneYear != null && it.totalFee != null && (!indexOnly || it.indexFund)
            }
            if (!fetched.live || results.size < FundScreenFilter.PAGE_SIZE || fresh.isEmpty() || pool.size >= MAX_SWITCH_VERIFICATION_ATTEMPTS) break
        }
        // Rangordna om lokalt oavsett vad källan gav: ett okänt sortField ignoreras tyst av
        // källan ("fail open", samma verifierade beteende som filtren i [query]), och då vore
        // sidan sorterad på något helt annat utan att något syntes.
        val eligible = pool.sortedByDescending { it.developmentOneYear }
        if (unsorted) {
            Log.w(TAG, "Källan verkar ha ignorerat sorteringen på $SORT_FIELD_DEVELOPMENT_ONE_YEAR — rangordnar kandidaterna lokalt")
        }

        val verified = mutableListOf<SwitchPlanCalc.Candidate>()
        var lookupFailed = false
        for (metadata in eligible.take(MAX_SWITCH_VERIFICATION_ATTEMPTS)) {
            if (verified.size >= MAX_SWITCH_CANDIDATES) break
            when (resolveAvailability(metadata.isin, platform)) {
                true -> verified += SwitchPlanCalc.Candidate(metadata, metadata.developmentOneYear!!)

                // Null = okänt, inte "nej" (se resolveAvailability) — räknas
                // fortfarande bort, men utfallet säger att det inte gick att kontrollera.
                null -> lookupFailed = true

                false -> Unit
            }
        }
        // En avbruten bläddring som inte gav fulla förslag säger "gick inte att kontrollera" (Försök
        // igen), aldrig tyst "inga köpbara indexfonder".
        if (pagingCut && verified.size < MAX_SWITCH_CANDIDATES) lookupFailed = true
        return SwitchPlanCalc.CandidateSearch(verified, lookupFailed, platform)
    }

    /**
     * Sant om sidan faktiskt kom avkastningssorterad (fallande) från källan — rader utan känd
     * `developmentOneYear` hoppas över, de säger inget om ordningen. Bara en signal till loggen:
     * rangordningen görs lokalt ändå, se [findSwitchCandidates].
     */
    private fun List<FundMetadata>.isSortedByOneYearDescending(): Boolean {
        val known = mapNotNull { it.developmentOneYear }
        return known.zipWithNext().all { (first, second) -> first >= second }
    }

    private companion object {
        const val TAG = "FundMetadataRepository"
        const val MAX_ISIN_VERIFICATIONS = 5
        const val MAX_VERIFIED_ALTERNATIVES = 3
        const val MAX_VERIFICATION_ATTEMPTS = 10
        const val RISK_VOCABULARY_KEY = "risk"

        /**
         * Källans sorteringsnyckel för 12-månadersavkastning — samma namn som fältet i svaret
         * ([AvanzaFundListParser]). En **transportnyckel**, i samma kategori som filternamnen i
         * [se.kodhast.fonder.data.network.AvanzaFundListRequestBuilder]: skulle källan inte
         * känna igen den ignoreras den tyst, vilket [findSwitchCandidates] både loggar och
         * kompenserar för genom att rangordna lokalt. Delas med [FundScreenFilter], som
         * sorterar på samma nyckel när frågan besvaras ur cachen (ÖV-6).
         */
        const val SORT_FIELD_DEVELOPMENT_ONE_YEAR = FundScreenFilter.SORT_FIELD_DEVELOPMENT_ONE_YEAR

        /** Tak på antal verifierat köpbara kandidater per risknivå (HEM-8, issue #70) — samma budgetprincip som ANA-9. */
        const val MAX_SWITCH_CANDIDATES = 5

        /** Tak på antal prövade kandidater innan verifieringen ger upp för nivån, även om inga bekräftas. */
        const val MAX_SWITCH_VERIFICATION_ATTEMPTS = 10

        /**
         * Tak på antal sidor (à [FundScreenFilter.PAGE_SIZE]) som bläddras på en nivå med
         * indexfiltret (issue #150) — 100 fonder, långt fler än en nivå brukar ha, och aldrig mer än
         * fem källfrågor för ett val på skärmen.
         */
        const val MAX_INDEX_PAGES = 5
    }
}
