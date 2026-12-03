package se.kodhast.fonder.data.repository

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.data.datastore.ThemeMode
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.DownturnReaction
import se.kodhast.fonder.domain.model.Fund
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
import se.kodhast.fonder.domain.model.TimeHorizon
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * Filformatet för säkerhetskopian (SET-6, issue #82). Rent JVM-test utan Android: hela
 * formatkontraktet ligger i [BackupSerializer], så rundturen kan bevisas utan emulator.
 */
class BackupSerializerTest {

    /**
     * En payload där **varje** fält är ifyllt med ett värde som skiljer sig från defaulten, och
     * där de nullbara fälten dessutom förekommer i båda lägena. Ett fält som tappas i
     * serialiseringen syns då som en skillnad, inte som ett råkat likadant defaultvärde.
     */
    private fun fullPayload() = BackupPayload(
        exportedAtEpochMillis = 1_754_300_000_000,
        chosenBenchmarkIsin = "SE0011527613",
        switchWatchTtlDays = 60L,
        notificationsEnabled = true,
        fundSearchChoice = FundSearchChoice.Company("4711").encoded,
        tradingPlatform = TradingPlatform.AVANZA.name,
        funds = listOf(
            Fund(fundId = "SHB0000442", name = "Fond A", currency = "SEK", isin = "SE0000582033", fondlistaFundId = "SHB0000442"),
            // Issue #304: en börshandlad fond med avgiften angiven av användaren (0,20 %). Fond A har
            // standardvärdena, så båda lägena finns i filen.
            Fund(
                fundId = "LU0055631609",
                name = "Fond utan koder",
                currency = "USD",
                isin = null,
                fondlistaFundId = null,
                instrumentType = InstrumentType.ETF,
                manualFeePercent = 0.2
            )
        ),
        transactions = listOf(
            Transaction(id = 7, fundId = "SHB0000442", type = TransactionType.KOP, epochDay = 19_000, shares = 12.5, pricePerShare = 178.25, fee = 25.0, dateEstimated = true),
            Transaction(id = 8, fundId = "SHB0000442", type = TransactionType.SALJ, epochDay = 19_500, shares = 4.0, pricePerShare = 201.5, fee = 0.0)
        ),
        suggestionRecords = listOf(
            SuggestionRecord(
                id = 3, suggestedAtEpochDay = 19_800, planIndex = 0,
                sellIsin = "SE0000582033", buyIsin = "SE0001466368",
                sellNavAtSuggestion = 201.5, buyNavAtSuggestion = 95.25,
                switchValueKr = 4_200.0, followed = true, batchEpochMillis = 1_754_200_000_000,
                navEpochDay = 19_798,
                candidates = listOf(
                    SuggestionCandidate(
                        id = 21, recordId = 3, isin = "SE0000709123", name = "Alternativ Global", position = 0,
                        totalFee = 0.25, risk = 4, category = "Globalfond", fundType = "Aktiefond",
                        companyName = "Fondbolaget AB", developmentOneYear = 0.083
                    ),
                    SuggestionCandidate(id = 22, recordId = 3, isin = "SE0000709124", name = "Alternativ utan fakta", position = 1)
                )
            ),
            SuggestionRecord(
                id = 4, suggestedAtEpochDay = 19_800, planIndex = 1,
                sellIsin = "SE0000582033", buyIsin = "SE0004617590",
                sellNavAtSuggestion = 201.5, buyNavAtSuggestion = 55.0,
                switchValueKr = null, followed = false, batchEpochMillis = 1_754_200_000_000
            ),
            SuggestionRecord(
                id = 5, suggestedAtEpochDay = 19_400, planIndex = 0,
                sellIsin = "SE0000582033", buyIsin = "SE0005991445",
                sellNavAtSuggestion = 190.0, buyNavAtSuggestion = 70.0,
                switchValueKr = 1_000.0, followed = null, batchEpochMillis = 0,
                kind = SuggestionKind.FEE
            )
        ),
        switchWatches = listOf(
            SwitchWatch(
                id = 2,
                sellIsin = "SE0000582033",
                sellFundName = "Fond A",
                soldAtEpochDay = 19_900,
                proceedsKr = 12_500.0,
                targetLevel = 4,
                sourceRecordId = 3,
                // Startad ur säljtransaktion 8 (BYT-1); inget köp än.
                sellTransactionId = 8,
                buyTransactionId = null,
                // Användaren har valt bara indexfonder (ANA-13, issue #150).
                indexOnly = true,
                candidates = listOf(
                    SwitchWatchCandidate(
                        id = 5,
                        watchId = 2,
                        isin = "SE0001466368",
                        name = "Kandidat A",
                        navAtStart = 95.25,
                        navAtStartEpochDay = 19_900,
                        source = SwitchWatchCandidateSource.AUTO,
                        position = 0
                    ),
                    SwitchWatchCandidate(
                        id = 6,
                        watchId = 2,
                        isin = "SE0004617590",
                        name = "Kandidat B",
                        navAtStart = null,
                        navAtStartEpochDay = null,
                        source = SwitchWatchCandidateSource.MANUELL,
                        position = 1
                    )
                )
            ),
            SwitchWatch(
                id = 3,
                sellIsin = "SE0005991445",
                sellFundName = "Fond C",
                soldAtEpochDay = 19_500,
                proceedsKr = null,
                targetLevel = null,
                sourceRecordId = null,
                closedAtEpochDay = 19_505,
                boughtIsin = "SE0001466368",
                closeReason = SwitchWatchCloseReason.KOPT,
                // Från före 0.67.0: säljet okänt, köpet kvitterat med transaktion 7.
                sellTransactionId = null,
                buyTransactionId = 7
            )
        ),
        suggestionDismissals = listOf(
            SuggestionDismissal(sellIsin = "SE0000582033", buyIsin = "SE0001466368", dismissedAtEpochDay = 19_810),
            SuggestionDismissal(sellIsin = "SE0000582033", buyIsin = "SE0005991445", kind = SuggestionKind.FEE, dismissedAtEpochDay = 19_420)
        ),
        riskProfile = RiskProfile(
            targetAllocation = mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25),
            answers = RiskProfileAnswers(
                horizon = TimeHorizon.SJU_TILL_15_AR,
                reaction = DownturnReaction.KOPER_MER,
                goal = PrimaryGoal.MAXIMAL_TILLVAXT
            ),
            targetRiskLevel = 4
        ),
        accountType = AccountType.ISK_KF,
        themeMode = ThemeMode.DARK,
        // Issue #306: den tredje vikten pekar på en fond som inte finns i filen (borttagen) — målet
        // ska ändå följa med som användaren sparade det.
        targetPortfolio = TargetPortfolio(
            listOf(
                TargetWeight(fundId = "SHB0000442", weight = 0.7),
                TargetWeight(fundId = "LU0055631609", weight = 0.15),
                TargetWeight(fundId = "SE0009999999", weight = 0.15)
            )
        )
    )

    @Test
    fun `full rundtur bevarar varje falt`() {
        val original = fullPayload()

        val restored = BackupSerializer.decode(BackupSerializer.encode(original)).getOrThrow()

        assertEquals(original, restored)
    }

    @Test
    fun `followed bevaras i alla tre lagen och switchValueKr som null`() {
        // Det är den enda kolumnen i suggestion_records som är ett *val* och inte en mätning —
        // tappas den kan facit (SET-5) aldrig skilja ett följt råd från ett bara givet.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()

        assertEquals(listOf(true, false, null), restored.suggestionRecords.map { it.followed })
        assertEquals(listOf(4_200.0, null, 1_000.0), restored.suggestionRecords.map { it.switchValueKr })
        assertEquals(listOf(1_754_200_000_000, 1_754_200_000_000, 0), restored.suggestionRecords.map { it.batchEpochMillis })
        // Sorten måste följa med (issue #91): utan den går ett återställt `followed` inte att
        // tolka, eftersom de två sorterna mäts var för sig i facit.
        assertEquals(
            listOf(SuggestionKind.RISK_PLAN, SuggestionKind.RISK_PLAN, SuggestionKind.FEE),
            restored.suggestionRecords.map { it.kind }
        )
    }

    @Test
    fun `en fil utan kind lases som bytesplansbyten`() {
        // Filer skrivna före issue #91 saknar nyckeln helt. Defaulten är den enda rimliga
        // tolkningen — varje rad som fanns då var ett bytesplansbyte — och en återställning ska
        // aldrig avvisa filen eller gissa något annat.
        val utanKind = BackupSerializer.encode(fullPayload())
            .replace(Regex(",\\s*\"kind\": \"[A-Z_]+\""), "")

        val restored = BackupSerializer.decode(utanKind).getOrThrow()

        assertEquals(3, restored.suggestionRecords.size)
        assertTrue(restored.suggestionRecords.all { it.kind == SuggestionKind.RISK_PLAN })
    }

    @Test
    fun `riskprofilens malfordelning och legacy-falt overlever bada`() {
        // targetRiskLevel är #68:s gamla skalärmodell och läses fortfarande som fallback —
        // tappas det i backupen försvinner en gammal profil spårlöst vid en återställning.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()

        assertEquals(mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25), restored.riskProfile?.targetAllocation)
        assertEquals(4, restored.riskProfile?.targetRiskLevel)
        assertEquals(TimeHorizon.SJU_TILL_15_AR, restored.riskProfile?.answers?.horizon)
    }

    @Test
    fun `tom payload ar en giltig rundtur`() {
        val empty = BackupPayload(exportedAtEpochMillis = 1)

        val restored = BackupSerializer.decode(BackupSerializer.encode(empty)).getOrThrow()

        assertEquals(empty, restored)
        assertNull(restored.riskProfile)
        assertNull(restored.accountType)
        assertNull(restored.targetPortfolio)
    }

    @Test
    fun `malportfoljen overlever och en aldre fil utan den lases som inget mal`() {
        // Issue #306: ett val, därför i kontraktet. Vikterna och deras ordning följer med, också en
        // vikt vars fond inte finns i filen.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()
        assertEquals(fullPayload().targetPortfolio, restored.targetPortfolio)
        assertEquals(listOf("SHB0000442", "LU0055631609", "SE0009999999"), restored.targetPortfolio?.weights?.map { it.fundId })
        assertEquals(listOf(0.7, 0.15, 0.15), restored.targetPortfolio?.weights?.map { it.weight })

        // En fil från före målportföljen saknar nyckeln: samma formatversion, inget mål — aldrig en
        // avvisad fil.
        val root = Json.parseToJsonElement(BackupSerializer.encode(fullPayload())).jsonObject
        val utanMal = JsonObject(root.filterKeys { it != "targetPortfolio" }).toString()
        assertFalse(utanMal.contains("targetPortfolio"))
        val old = BackupSerializer.decode(utanMal).getOrThrow()
        assertNull(old.targetPortfolio)
        assertEquals(fullPayload().copy(targetPortfolio = null), old)
        assertEquals(BackupPayload.FORMAT_VERSION, old.formatVersion)
    }

    /**
     * Vaktpost mot **tyst fältförlust**: läggs ett fält till i någon av modellerna utan att
     * tänka på backupen går det här testet sönder, i stället för att fältet försvinner ur varje
     * framtida säkerhetskopia utan att någon märker det (regel 1). Uppdatera nyckelmängden
     * medvetet — och se till att fältet faktiskt hör hemma i kontraktet.
     *
     * Medvetet **utan** nyckel: cachetabellerna `fund_prices`, `fx_rates`, `fund_metadata` och fondernas
     * innehavsdata `fund_exposures`/`fund_exposure_fetches` (issue #307) — hämtas om från källan, töms inte
     * av en återställning (`BackupRoundTripTest.innehavsdatan_ingar_inte_i_filen_och_rors_inte_av_en_aterstallning`).
     */
    @Test
    fun `formatets falt ar last — ett nytt falt maste tas med medvetet`() {
        val root = Json.parseToJsonElement(BackupSerializer.encode(fullPayload())).jsonObject

        assertEquals(
            setOf(
                "formatVersion", "exportedAtEpochMillis", "funds", "transactions",
                "suggestionRecords", "switchWatches", "suggestionDismissals", "riskProfile", "accountType",
                "themeMode", "chosenBenchmarkIsin", "switchWatchTtlDays", "notificationsEnabled", "targetPortfolio",
                "fundSearchChoice", "tradingPlatform"
            ),
            root.keys
        )
        assertEquals(setOf("weights"), root.getValue("targetPortfolio").jsonObject.keys)
        assertEquals(
            setOf("fundId", "weight"),
            root.getValue("targetPortfolio").jsonObject.getValue("weights").jsonArray.first().jsonObject.keys
        )
        assertEquals(
            setOf("sellIsin", "buyIsin", "kind", "dismissedAtEpochDay"),
            root.getValue("suggestionDismissals").jsonArray.first().jsonObject.keys
        )
        assertEquals(
            setOf("fundId", "name", "currency", "isin", "fondlistaFundId", "instrumentType", "manualFeePercent"),
            root.getValue("funds").jsonArray.first().jsonObject.keys
        )
        assertEquals(
            setOf("id", "fundId", "type", "epochDay", "shares", "pricePerShare", "fee", "dateEstimated"),
            root.getValue("transactions").jsonArray.first().jsonObject.keys
        )
        assertEquals(
            setOf(
                "id", "suggestedAtEpochDay", "planIndex", "sellIsin", "buyIsin",
                "sellNavAtSuggestion", "buyNavAtSuggestion", "switchValueKr", "followed",
                "batchEpochMillis", "kind", "navEpochDay", "candidates"
            ),
            root.getValue("suggestionRecords").jsonArray.first().jsonObject.keys
        )
        assertEquals(
            setOf(
                "id", "recordId", "isin", "name", "position", "totalFee", "risk", "category", "fundType",
                "companyName", "developmentOneYear"
            ),
            root.getValue("suggestionRecords").jsonArray.first().jsonObject
                .getValue("candidates").jsonArray.first().jsonObject.keys
        )
        assertEquals(
            setOf(
                "id", "sellIsin", "sellFundName", "soldAtEpochDay", "proceedsKr", "targetLevel",
                "sourceRecordId", "closedAtEpochDay", "boughtIsin", "closeReason", "candidates",
                "sellTransactionId", "buyTransactionId", "indexOnly"
            ),
            root.getValue("switchWatches").jsonArray.first().jsonObject.keys
        )
        assertEquals(
            setOf("id", "watchId", "isin", "name", "navAtStart", "navAtStartEpochDay", "source", "position"),
            root.getValue("switchWatches").jsonArray.first().jsonObject
                .getValue("candidates").jsonArray.first().jsonObject.keys
        )
        assertEquals(
            setOf("targetAllocation", "answers", "targetRiskLevel"),
            root.getValue("riskProfile").jsonObject.keys
        )
    }

    @Test
    fun `kopplingen till salj- och koptransaktionen overlever i bada lagen`() {
        // BYT-1: länken är det som gör bytet till ett objekt — tappas den är bevakningen bara en
        // bevakning igen, och dedupen per sälj slutar fungera efter en återställning.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()

        assertEquals(listOf(8L, null), restored.switchWatches.map { it.sellTransactionId })
        assertEquals(listOf(null, 7L), restored.switchWatches.map { it.buyTransactionId })
        // Länkarna pekar på transaktioner som finns i samma fil.
        val transactionIds = restored.transactions.map { it.id }.toSet()
        assertTrue(restored.switchWatches.mapNotNull { it.sellTransactionId }.all { it in transactionIds })
        assertTrue(restored.switchWatches.mapNotNull { it.buyTransactionId }.all { it in transactionIds })
    }

    @Test
    fun `en fil utan transaktionslankar lases som okopplade bevakningar`() {
        // Filer skrivna före 0.67.0 saknar nycklarna helt: samma formatversion, fälten läses som
        // null — aldrig ett påhittat id, aldrig en avvisad fil.
        val utanLankar = BackupSerializer.encode(fullPayload())
            .replace(Regex(",\\s*\"sellTransactionId\": (\\d+|null)"), "")
            .replace(Regex(",\\s*\"buyTransactionId\": (\\d+|null)"), "")
        assertFalse(utanLankar.contains("TransactionId"))

        val restored = BackupSerializer.decode(utanLankar).getOrThrow()

        assertEquals(2, restored.switchWatches.size)
        assertTrue(restored.switchWatches.all { it.sellTransactionId == null && it.buyTransactionId == null })
        assertEquals(BackupPayload.FORMAT_VERSION, restored.formatVersion)
    }

    @Test
    fun `bevakningstiden overlever och en aldre fil utan den lases som inget val`() {
        // SET-8 (issue #244): ett val, därför i kontraktet. En fil från före 1.0.0 saknar nyckeln
        // helt — samma formatversion, och återställningen ger då standardtiden.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()
        assertEquals(60L, restored.switchWatchTtlDays)

        val utanTid = BackupSerializer.encode(fullPayload()).replace(Regex(",\\s*\"switchWatchTtlDays\": \\d+"), "")
        assertFalse(utanTid.contains("switchWatchTtlDays"))
        assertNull(BackupSerializer.decode(utanTid).getOrThrow().switchWatchTtlDays)
    }

    @Test
    fun `notisvalet overlever och en aldre fil utan det lases som av`() {
        // Issue #311: ett val, därför i kontraktet. En fil från före notiserna saknar nyckeln helt —
        // samma formatversion, och valet läses som av (default), aldrig en avvisad fil.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()
        assertTrue(restored.notificationsEnabled)

        val utanVal = BackupSerializer.encode(fullPayload()).replace(Regex(",\\s*\"notificationsEnabled\": (true|false)"), "")
        assertFalse(utanVal.contains("notificationsEnabled"))
        val gammal = BackupSerializer.decode(utanVal).getOrThrow()
        assertFalse(gammal.notificationsEnabled)
        assertEquals(BackupPayload.FORMAT_VERSION, gammal.formatVersion)
    }

    @Test
    fun `Sok hos-valet overlever och en aldre fil utan det lases som inget val`() {
        // Issue #327: ett val, därför i kontraktet. En fil från före valet saknar nyckeln helt —
        // samma formatversion, och återställningen ger då förvalet (Avanza).
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()
        assertEquals("company:4711", restored.fundSearchChoice)
        assertEquals(FundSearchChoice.Company("4711"), FundSearchChoice.decode(restored.fundSearchChoice))

        val utanVal = BackupSerializer.encode(fullPayload()).replace(Regex(",\\s*\"fundSearchChoice\": \"[^\"]*\""), "")
        assertFalse(utanVal.contains("fundSearchChoice"))
        val gammal = BackupSerializer.decode(utanVal).getOrThrow()
        assertNull(gammal.fundSearchChoice)
        assertEquals(FundSearchChoice.Avanza, FundSearchChoice.decode(gammal.fundSearchChoice))
        assertEquals(BackupPayload.FORMAT_VERSION, gammal.formatVersion)
    }

    @Test
    fun `Handlar hos-valet overlever och en aldre fil utan det lases som Handelsbanken`() {
        // SET-13, issue #308: ett val, därför i kontraktet. En fil från före valet saknar nyckeln helt —
        // samma formatversion, och återställningen ger då förvalet (Handelsbanken).
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()
        assertEquals("AVANZA", restored.tradingPlatform)
        assertEquals(TradingPlatform.AVANZA, TradingPlatform.decode(restored.tradingPlatform))

        val utanVal = BackupSerializer.encode(fullPayload()).replace(Regex(",\\s*\"tradingPlatform\": \"[^\"]*\""), "")
        assertFalse(utanVal.contains("tradingPlatform"))
        val gammal = BackupSerializer.decode(utanVal).getOrThrow()
        assertNull(gammal.tradingPlatform)
        assertEquals(TradingPlatform.HANDELSBANKEN, TradingPlatform.decode(gammal.tradingPlatform))
        assertEquals(BackupPayload.FORMAT_VERSION, gammal.formatVersion)

        // En bank från en nyare app läses, och blir förvalet vid återställningen – aldrig en avvisad fil.
        val nyare = BackupSerializer.decode(BackupSerializer.encode(fullPayload().copy(tradingPlatform = "NORDNET"))).getOrThrow()
        assertEquals(TradingPlatform.HANDELSBANKEN, TradingPlatform.decode(nyare.tradingPlatform))
    }

    @Test
    fun `det uppskattade kopdatumet overlever och en aldre fil utan markeringen lases som kant datum`() {
        // IMP-2, issue #222: markeringen kan inte räknas fram igen — efter en återställning vet
        // ingen längre vilka datum importen gissade. En fil från före markeringen saknar nyckeln:
        // samma formatversion, datumen lästa som kända, aldrig en avvisad fil.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()
        assertEquals(listOf(true, false), restored.transactions.map { it.dateEstimated })

        val utanMarkering = BackupSerializer.encode(fullPayload()).replace(Regex(",\\s*\"dateEstimated\": (true|false)"), "")
        assertFalse(utanMarkering.contains("dateEstimated"))
        val old = BackupSerializer.decode(utanMarkering).getOrThrow()
        assertTrue(old.transactions.none { it.dateEstimated })
        assertEquals(listOf(19_000L, 19_500L), old.transactions.map { it.epochDay })
        assertEquals(BackupPayload.FORMAT_VERSION, old.formatVersion)
    }

    @Test
    fun `instrumenttypen och den angivna avgiften overlever och en aldre fil utan dem lases som fonder utan avgift`() {
        // Issue #304: avgiften är användarens egen inmatning och går inte att hämta igen; typen avgör
        // texter och uppslag. Avgiften lagras i procent (0,20 % = 0.2), som källans totalFee.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()
        assertEquals(listOf(InstrumentType.FUND, InstrumentType.ETF), restored.funds.map { it.instrumentType })
        assertEquals(listOf(null, 0.2), restored.funds.map { it.manualFeePercent })

        // En fil från före #304 saknar nycklarna: samma formatversion, vanliga fonder utan
        // angiven avgift — aldrig en avvisad fil, aldrig en påhittad avgift.
        val utanFalten = BackupSerializer.encode(fullPayload())
            .replace(Regex(",\\s*\"instrumentType\": \"[A-Z]+\""), "")
            .replace(Regex(",\\s*\"manualFeePercent\": ([0-9.]+|null)"), "")
        assertFalse(utanFalten.contains("instrumentType") || utanFalten.contains("manualFeePercent"))
        val old = BackupSerializer.decode(utanFalten).getOrThrow()
        assertEquals(fullPayload().utanInstrumentfalten(), old)
        assertEquals(BackupPayload.FORMAT_VERSION, old.formatVersion)

        // Den incheckade filen från en tidigare version (#253) läses likadant.
        val fil = checkNotNull(javaClass.getResource("/backup/fore-paketbytet-253.json")).readText()
        val fromFile = BackupSerializer.decode(fil).getOrThrow().funds
        assertTrue(fromFile.all { it.instrumentType == InstrumentType.FUND && it.manualFeePercent == null })
    }

    @Test
    fun `malnivan och indexfiltret overlever och en aldre fil utan filtret lases som alla fonder`() {
        // Issue #150: nivån och filtret är användarens val på skärmen. En fil från före 0.71.0 saknar
        // nyckeln — samma formatversion, filtret falskt, aldrig en avvisad fil.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()
        assertEquals(listOf(true, false), restored.switchWatches.map { it.indexOnly })
        assertEquals(listOf(4, null), restored.switchWatches.map { it.targetLevel })

        val utanFilter = BackupSerializer.encode(fullPayload()).replace(Regex(",\\s*\"indexOnly\": (true|false)"), "")
        assertFalse(utanFilter.contains("indexOnly"))
        val old = BackupSerializer.decode(utanFilter).getOrThrow()
        assertTrue(old.switchWatches.none { it.indexOnly })
        assertEquals(listOf(4, null), old.switchWatches.map { it.targetLevel })
        assertEquals(BackupPayload.FORMAT_VERSION, old.formatVersion)
    }

    @Test
    fun `ett pagaende byte overlever med nollpunkt, kalla och avslut`() {
        // Nollpunkten (navAtStart) kan inte återskapas i efterhand: kandidaten ligger inte i
        // kurscachen (ANA-11), så tappas den går utvecklingen sedan säljdagen aldrig att visa igen.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()

        val open = restored.switchWatches.first { it.isOpen }
        assertEquals(listOf(95.25, null), open.candidates.map { it.navAtStart })
        assertEquals(listOf(19_900L, null), open.candidates.map { it.navAtStartEpochDay })
        assertEquals(
            listOf(SwitchWatchCandidateSource.AUTO, SwitchWatchCandidateSource.MANUELL),
            open.candidates.map { it.source }
        )
        assertEquals(listOf(0, 1), open.candidates.map { it.position })
        assertEquals(3L, open.sourceRecordId)

        val closed = restored.switchWatches.first { !it.isOpen }
        assertEquals("SE0001466368", closed.boughtIsin)
        assertEquals(SwitchWatchCloseReason.KOPT, closed.closeReason)
    }

    @Test
    fun `forslagets kandidater overlever och en aldre fil utan dem lases som inga alternativ`() {
        // Issue #239: alternativen en körning valde bland kan inte räknas fram i efterhand. En fil från
        // före 0.85.0 saknar nyckeln — tillagt fält med default, så FORMAT_VERSION höjs inte.
        val payload = fullPayload()
        val restored = BackupSerializer.decode(BackupSerializer.encode(payload)).getOrThrow()
        assertEquals(payload.suggestionRecords.map { it.candidates }, restored.suggestionRecords.map { it.candidates })
        assertEquals(2, restored.suggestionRecords.first().candidates.size)

        val root = Json.parseToJsonElement(BackupSerializer.encode(payload)).jsonObject
        val records = root.getValue("suggestionRecords").jsonArray.map { JsonObject(it.jsonObject - "candidates") }
        val utanKandidater = JsonObject(root + ("suggestionRecords" to JsonArray(records))).toString()
        val old = BackupSerializer.decode(utanKandidater).getOrThrow()
        assertTrue(old.suggestionRecords.all { it.candidates.isEmpty() })
        assertEquals(payload.suggestionRecords.map { it.buyIsin }, old.suggestionRecords.map { it.buyIsin })
        // Bevakningarnas kandidater har en egen nyckel och påverkas inte.
        assertEquals(payload.switchWatches.map { it.candidates }, old.switchWatches.map { it.candidates })
        assertEquals(BackupPayload.FORMAT_VERSION, old.formatVersion)
    }

    @Test
    fun `nav-dagen overlever och en fil utan den lases som okand dag`() {
        // Issue #197: dagen båda NAV-utgångslägena gäller kan inte räknas fram i efterhand. En fil
        // skriven före 0.81.0 saknar nyckeln — tillagt fält med default null, så FORMAT_VERSION höjs inte
        // och raden mäts från förslagsdagen som förut.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()
        assertEquals(listOf(19_798L, null, null), restored.suggestionRecords.map { it.navEpochDay })

        val utanNavDag = BackupSerializer.encode(fullPayload()).replace(Regex(",\\s*\"navEpochDay\": (\\d+|null)"), "")
        assertFalse(utanNavDag.contains("navEpochDay"))
        val old = BackupSerializer.decode(utanNavDag).getOrThrow()
        assertTrue(old.suggestionRecords.all { it.navEpochDay == null })
        assertEquals(listOf(19_800L, 19_800L, 19_400L), old.suggestionRecords.map { it.navBaseEpochDay })
        assertEquals(BackupPayload.FORMAT_VERSION, old.formatVersion)
    }

    @Test
    fun `en fil utan switchWatches lases som inga pagaende byten`() {
        // Filer skrivna före issue #114 saknar nyckeln helt. Fältet är tillagt med default, så
        // FORMAT_VERSION höjs inte — en äldre fil ska läsas, inte avvisas.
        val root = Json.parseToJsonElement(BackupSerializer.encode(fullPayload())).jsonObject
        val utanBevakningar = JsonObject(root.filterKeys { it != "switchWatches" }).toString()

        val restored = BackupSerializer.decode(utanBevakningar).getOrThrow()

        assertTrue(restored.switchWatches.isEmpty())
        assertEquals(3, restored.suggestionRecords.size)
    }

    @Test
    fun `avstaenden overlever med par, sort och datum`() {
        // HEM-14: ett val som inte går att räkna fram — tappas det kommer varje avstått förslag
        // tillbaka efter en återställning.
        val restored = BackupSerializer.decode(BackupSerializer.encode(fullPayload())).getOrThrow()

        assertEquals(
            listOf(
                SuggestionDismissal("SE0000582033", "SE0001466368", SuggestionKind.RISK_PLAN, 19_810),
                SuggestionDismissal("SE0000582033", "SE0005991445", SuggestionKind.FEE, 19_420)
            ),
            restored.suggestionDismissals
        )
    }

    @Test
    fun `en fil utan suggestionDismissals lases som inga avstaenden`() {
        // Filer skrivna före 0.63.0 saknar nyckeln. Tillagt fält med default — FORMAT_VERSION
        // höjs inte, och filen ska läsas, inte avvisas.
        val root = Json.parseToJsonElement(BackupSerializer.encode(fullPayload())).jsonObject
        val utanAvstaenden = JsonObject(root.filterKeys { it != "suggestionDismissals" }).toString()

        val restored = BackupSerializer.decode(utanAvstaenden).getOrThrow()

        assertTrue(restored.suggestionDismissals.isEmpty())
        assertEquals(3, restored.suggestionRecords.size)
        assertEquals(2, restored.switchWatches.size)
    }

    @Test
    fun `ett avstaende utan kind lases som bytesplansbyte`() {
        // Tolerant mot ett saknat fält inne i listan: defaulten är bytesplanen, som Beslut visar.
        val root = Json.parseToJsonElement(BackupSerializer.encode(fullPayload())).jsonObject
        val dismissals = root.getValue("suggestionDismissals").jsonArray
            .map { JsonObject(it.jsonObject.filterKeys { key -> key != "kind" }) }
        val utanKind = JsonObject(root + ("suggestionDismissals" to JsonArray(dismissals))).toString()

        val restored = BackupSerializer.decode(utanKind).getOrThrow()

        assertEquals(2, restored.suggestionDismissals.size)
        assertTrue(restored.suggestionDismissals.all { it.kind == SuggestionKind.RISK_PLAN })
    }

    @Test
    fun `nyare formatversion avvisas i stallet for att lasas delvis`() {
        val fromNewerApp = BackupSerializer.encode(fullPayload())
            .replace("\"formatVersion\": ${BackupPayload.FORMAT_VERSION}", "\"formatVersion\": ${BackupPayload.FORMAT_VERSION + 1}")

        val error = BackupSerializer.decode(fromNewerApp).exceptionOrNull()

        assertTrue(error is BackupFormatException)
        assertEquals(BackupFormatException.Reason.UNSUPPORTED_VERSION, (error as BackupFormatException).reason)
        assertEquals(BackupPayload.FORMAT_VERSION + 1, error.fileVersion)
    }

    @Test
    fun `okanda nycklar ignoreras sa en fil fran en nyare app med samma version gar att lasa`() {
        val withExtraField = BackupSerializer.encode(fullPayload())
            .replaceFirst("{", "{\n  \"nagotHelt Nytt\": 42,")

        val restored = BackupSerializer.decode(withExtraField).getOrThrow()

        assertEquals(fullPayload(), restored)
    }

    @Test
    fun `trunkerad fil ger fel utan payload`() {
        val truncated = BackupSerializer.encode(fullPayload()).take(120)

        val error = BackupSerializer.decode(truncated).exceptionOrNull()

        assertEquals(BackupFormatException.Reason.UNREADABLE, (error as BackupFormatException).reason)
    }

    @Test
    fun `helt annan json ger fel i stallet for en tom payload`() {
        // Utan versionskontrollen hade en godtycklig JSON-fil avkodats till en payload med bara
        // defaultvärden — alltså en "lyckad" återställning som tömmer all data.
        val error = BackupSerializer.decode("""{"nagot": "annat"}""").exceptionOrNull()

        assertEquals(BackupFormatException.Reason.UNREADABLE, (error as BackupFormatException).reason)
    }

    @Test
    fun `skrap som inte ens ar json ger fel`() {
        val error = BackupSerializer.decode("inte json alls").exceptionOrNull()

        assertEquals(BackupFormatException.Reason.UNREADABLE, (error as BackupFormatException).reason)
    }

    @Test
    fun `tom fil ger fel`() {
        val error = BackupSerializer.decode("").exceptionOrNull()

        assertEquals(BackupFormatException.Reason.UNREADABLE, (error as BackupFormatException).reason)
    }

    /**
     * En fil skriven av appen **före** bytet av kodpaket till `se.kodhast.fonder` (fonder #253),
     * genererad med [BackupSerializer] på `master` före bytet ur samma [fullPayload]. Formatet bär
     * inga klassnamn (ingen polymorf serialisering), så paketbytet får inte tappa något: filen ska
     * läsas till exakt samma payload som i dag.
     *
     * Filen är historisk och ändras aldrig. Fält som lagts till i kontraktet efter den saknas i
     * filen och läses som sin default ([FIELDS_AFTER_253]) — det är just det äldre filer ska göra.
     */
    @Test
    fun `en fil fran fore paketbytet lases utan att nagot tappas`() {
        val text = checkNotNull(javaClass.getResource("/backup/fore-paketbytet-253.json")).readText()
        // Filen är äldre än fondens instrumenttyp och angivna avgift (#304) och valet Notiser (#311) och målportföljen (#306): de
        // läses som standardvärden, och de nycklarna är de enda som skiljer dagens kodning från filen. Likaså valet Sök hos (#327)
        // och valet Handlar hos (#308).
        val expected = fullPayload().utanInstrumentfalten().copy(
            notificationsEnabled = false,
            targetPortfolio = null,
            fundSearchChoice = null,
            tradingPlatform = null
        )

        assertFalse("filen får inte bära klassnamn", text.contains("se.partee71") || text.contains("se.kodhast"))
        assertEquals(expected, BackupSerializer.decode(text).getOrThrow())
        val encodedToday = Json.parseToJsonElement(BackupSerializer.encode(expected)).jsonObject.utanFondnycklar(INSTRUMENT_KEYS)
        assertEquals(Json.parseToJsonElement(text), JsonObject(encodedToday - FIELDS_AFTER_253))
    }

    /** [fullPayload] som den läses ur en fil från före #304: fonderna med standardvärdena för de nya fälten. */
    private fun BackupPayload.utanInstrumentfalten() = copy(funds = funds.map { it.copy(instrumentType = InstrumentType.FUND, manualFeePercent = null) })

    private fun JsonObject.utanFondnycklar(keys: Set<String>) = JsonObject(
        this + ("funds" to JsonArray(getValue("funds").jsonArray.map { fund -> JsonObject(fund.jsonObject.filterKeys { it !in keys }) }))
    )

    private companion object {
        /** Fondens nycklar som tillkom i issue #304 – saknas i filer skrivna före den. */
        val INSTRUMENT_KEYS = setOf("instrumentType", "manualFeePercent")

        /** Toppnivåfält som tillkommit efter filen i testet ovan, alla med default. */
        val FIELDS_AFTER_253 = setOf("notificationsEnabled", "targetPortfolio", "fundSearchChoice", "tradingPlatform")
    }
}
