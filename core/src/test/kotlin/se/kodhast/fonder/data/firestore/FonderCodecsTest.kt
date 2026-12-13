package se.kodhast.fonder.data.firestore

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.DocumentRules
import se.kodhast.db.schema.SafeIds
import se.kodhast.db.testing.FakeCollections
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.DownturnReaction
import se.kodhast.fonder.domain.model.Fund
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
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * Codecs för Fonders samlingar (ADR-002, #341 steg B): facit ur `tools/db/test/fixtures/documents.json`, rundtur med
 * varje fält satt och tolerans för saknade, `null`, felaktiga och okända fält och enumvärden. Påhittad data.
 */
class FonderCodecsTest {

    @Test
    fun `fixturen avkodas och kodas till exakt samma dokument och id i varje samling`() {
        for (collection in FonderDb.COLLECTIONS) {
            val (id, data) = FirestoreFixture.document(collection.name)
            val (encoded, encodedId) = reencode(collection, id, data)
            assertEquals(collection.name, data, encoded)
            assertEquals(collection.name, id, encodedId)
        }
    }

    @Test
    fun `fixturen har varje falt satt, aven i kandidaterna och installningarnas objekt`() {
        fun nulls(value: Any?, path: String): List<String> = when (value) {
            null -> listOf(path)
            is Map<*, *> -> value.flatMap { (key, nested) -> nulls(nested, "$path.$key") }
            is List<*> -> value.flatMapIndexed { i, nested -> nulls(nested, "$path[$i]") }
            else -> emptyList()
        }
        for (collection in FonderDb.COLLECTIONS) {
            val (_, data) = FirestoreFixture.document(collection.name)
            assertEquals(emptyList<String>(), nulls(data, collection.name))
        }
    }

    @Test
    fun `samlingstabellen skriver fixturen precis som den star och laser tillbaka samma data`() = runTest {
        val fake = FakeCollections(schema = FonderDb.SCHEMA)
        val collections = UserCollections(fake)
        val data = fixtureData()

        collections.write(data).getOrThrow()

        val uid = checkNotNull(fake.scope.uid.value)
        for (collection in FonderDb.COLLECTIONS) {
            val (id, expected) = FirestoreFixture.document(collection.name)
            assertEquals(collection.name, expected, fake.store.read(FonderDb.PATHS.collection(uid, collection.name), id))
        }
        assertEquals(data, collections.read().getOrThrow())
    }

    @Test
    fun `varje falt overlever kodning och avkodning, nullbara i bada lagena`() {
        assertRoundTrip(
            FundCodec,
            Fund(fundId = "SE0000000001", name = "Testfonden", currency = "EUR", isin = "SE0000000001", fondlistaFundId = "1234", instrumentType = InstrumentType.ETF, manualFeePercent = 0.35),
            Fund(fundId = "X1", name = "Bara namnet")
        )
        assertRoundTrip(
            TransactionCodec,
            Transaction(id = 17, fundId = "SE0000000001", type = TransactionType.SALJ, epochDay = 20_400, shares = 1.5, pricePerShare = 100.25, fee = 9.5, dateEstimated = true),
            Transaction(id = SafeIds.MAX_SAFE, fundId = "X1", type = TransactionType.KOP, epochDay = 1, shares = 1.0, pricePerShare = 1.0)
        )
        assertRoundTrip(SwitchWatchCodec, FULL_WATCH, SwitchWatch(id = 4, sellIsin = "SE0000000001", sellFundName = "Testfonden", soldAtEpochDay = 20_401))
        assertRoundTrip(SuggestionRecordCodec, FULL_RECORD, FULL_RECORD.copy(id = 10, switchValueKr = null, followed = null, navEpochDay = null, candidates = emptyList()))
        assertRoundTrip(
            SuggestionDismissalCodec,
            SuggestionDismissal(sellIsin = "SE0000000001", buyIsin = "SE0000000002", kind = SuggestionKind.FEE, dismissedAtEpochDay = 20_400),
            SuggestionDismissal(sellIsin = "SE0000000001", buyIsin = "SE0000000003", dismissedAtEpochDay = 1)
        )
        assertRoundTrip(AppSettingsCodec, FULL_SETTINGS, AppSettings(), FULL_SETTINGS.copy(riskProfile = RiskProfile(), targetPortfolio = TargetPortfolio(emptyList())))
    }

    @Test
    fun `AppSettingsFields ALL ar exakt falten codecen skriver`() {
        // En återställning ersätter ALL; ett fält som saknas där hade stått kvar från före återställningen.
        assertEquals(AppSettingsFields.ALL, AppSettingsCodec.encode(AppSettingsCodec.keyed(FULL_SETTINGS)).keys)
    }

    @Test
    fun `saknade falt ger modellens default`() {
        assertEquals(
            listOf(
                Fund(fundId = "SE0000000001", name = ""),
                Transaction(id = 17, fundId = "", type = TransactionType.KOP, epochDay = 0, shares = 0.0, pricePerShare = 0.0),
                SwitchWatch(id = 3, sellIsin = "", sellFundName = "", soldAtEpochDay = 0),
                SuggestionRecord(id = 9, suggestedAtEpochDay = 0, planIndex = 0, sellIsin = "", buyIsin = "", sellNavAtSuggestion = 0.0, buyNavAtSuggestion = 0.0),
                SuggestionDismissal(sellIsin = "", buyIsin = "", dismissedAtEpochDay = 0),
                AppSettings()
            ),
            FonderDb.COLLECTIONS.map { decodeFixture(it) { emptyMap() } }
        )
    }

    @Test
    fun `null, fel typ och okanda falt laser som saknat`() {
        for (collection in FonderDb.COLLECTIONS) {
            val missing = decodeFixture(collection) { emptyMap() }
            assertEquals(collection.name, missing, decodeFixture(collection) { data -> data.mapValues { null } })
            // En lista med tal: fel typ för varje fält, även listan med fond-id (keptOutsideTargetFundIds, där en lista med text är rätt).
            assertEquals(collection.name, missing, decodeFixture(collection) { data -> data.mapValues { listOf(17L) } })
            assertEquals(collection.name, decodeFixture(collection) { it }, decodeFixture(collection) { it + ("faltFranNyareApp" to mapOf("x" to 1L)) })
        }
    }

    @Test
    fun `ett okant enumvarde fran en nyare app laser som modellens default`() {
        val unknown = "NYTT_VARDE"
        fun <T> decoded(collection: FonderCollection<T>, field: String): T = decodeFixture(collection) { it + (field to unknown) }
        assertEquals(InstrumentType.FUND, decoded(FonderDb.FUNDS, "instrumentType").instrumentType)
        assertEquals(TransactionType.KOP, decoded(FonderDb.TRANSACTIONS, "type").type)
        assertNull(decoded(FonderDb.SWITCH_WATCHES, "closeReason").closeReason)
        assertEquals(SuggestionKind.RISK_PLAN, decoded(FonderDb.SUGGESTION_RECORDS, "kind").kind)
        assertEquals(SuggestionKind.RISK_PLAN, decoded(FonderDb.SUGGESTION_DISMISSALS, "kind").kind)
        assertNull(decoded(FonderDb.SETTINGS, "accountType").accountType)
        assertNull(decoded(FonderDb.SETTINGS, "themeMode").themeMode)
        val (id, watch) = FirestoreFixture.document(FonderDb.SWITCH_WATCHES.name)
        val candidate = (watch.getValue("candidates") as List<*>).single() as Doc
        val withUnknownSource = watch + ("candidates" to listOf(candidate + ("source" to unknown)))
        assertEquals(SwitchWatchCandidateSource.AUTO, SwitchWatchCodec.decode(id, withUnknownSource).value.candidates.single().source)
    }

    @Test
    fun `installningarna skriver tillbaka ett okant enumvarde tills ett nytt val gors`() {
        val (id, data) = FirestoreFixture.document(FonderDb.SETTINGS.name)
        val fromNewerApp = data + mapOf("accountType" to "IPS", "themeMode" to "SVART")

        val read = AppSettingsCodec.decode(id, fromNewerApp)

        assertEquals(fromNewerApp, AppSettingsCodec.encode(read.copy(value = read.value.copy(notificationsEnabled = true))))
        val chosen = AppSettingsCodec.encode(read.copy(value = read.value.copy(themeMode = ThemeMode.DARK, accountType = AccountType.DEPA_AF)))
        assertEquals("DARK", chosen["themeMode"])
        assertEquals("DEPA_AF", chosen["accountType"])
    }

    @Test
    fun `bytesforslagen mot riskprofilen ar av nar faltet saknas, som for en aldre app eller en befintlig anvandare`() {
        val (id, data) = FirestoreFixture.document(FonderDb.SETTINGS.name)
        assertTrue(AppSettingsCodec.decode(id, data).value.switchPlanEnabled)
        assertFalse(AppSettingsCodec.decode(id, data - "switchPlanEnabled").value.switchPlanEnabled)
        assertEquals(false, AppSettingsCodec.encode(AppSettingsCodec.decode(id, data - "switchPlanEnabled"))["switchPlanEnabled"])
    }

    @Test
    fun `ombalanseringsradet ar inte avstatt nar faltet saknas`() {
        val (id, data) = FirestoreFixture.document(FonderDb.SETTINGS.name)
        assertEquals(20_790L, AppSettingsCodec.decode(id, data).value.rebalanceDismissedAtEpochDay)
        assertNull(AppSettingsCodec.decode(id, data - "rebalanceDismissedAtEpochDay").value.rebalanceDismissedAtEpochDay)
    }

    @Test
    fun `inga innehav behalls utanfor malet nar faltet saknas`() {
        val (id, data) = FirestoreFixture.document(FonderDb.SETTINGS.name)
        assertEquals(listOf("SE0000000005"), AppSettingsCodec.decode(id, data).value.keptOutsideTargetFundIds)
        assertEquals(emptyList<String>(), AppSettingsCodec.decode(id, data - "keptOutsideTargetFundIds").value.keptOutsideTargetFundIds)
    }

    @Test
    fun `riskprofilens svar med ett okant eller saknat varde laser som inga svar, resten av profilen star kvar`() {
        val (id, data) = FirestoreFixture.document(FonderDb.SETTINGS.name)
        val profile = data.getValue("riskProfile") as Doc
        for (answers in listOf(mapOf("horizon" to "ALLTID", "reaction" to "GOR_INGET", "goal" to "BEVARA"), mapOf("horizon" to "OVER_15_AR"))) {
            val read = AppSettingsCodec.decode(id, data + ("riskProfile" to profile + ("answers" to answers))).value.riskProfile
            assertNull(read?.answers)
            assertEquals(mapOf(4 to 0.6, 6 to 0.4), read?.targetAllocation)
        }
    }

    @Test
    fun `malfordelningen lagras med risknivan som text och okanda nycklar hoppas over`() {
        val encoded = RiskProfileCodec.encode(RiskProfile(targetAllocation = mapOf(1 to 0.5, 7 to 0.5))) as Doc
        assertEquals(mapOf("1" to 0.5, "7" to 0.5), encoded["targetAllocation"])
        val read = RiskProfileCodec.decode(mapOf("targetAllocation" to mapOf("3" to 1L, "8" to 0.5, "x" to 0.5)))
        assertEquals(mapOf(3 to 1.0), read?.targetAllocation)
        assertNull(RiskProfileCodec.decode("hög"))
        assertNull(TargetPortfolioCodec.decode(listOf("fel")))
    }

    @Test
    fun `numeriska id ar 1 till 2^53-1 som text och ett ogiltigt id laser som 0`() {
        assertEquals("9007199254740991", LongIds.text(SafeIds.MAX_SAFE))
        assertThrows(IllegalArgumentException::class.java) { LongIds.text(0) }
        assertThrows(IllegalArgumentException::class.java) { TransactionCodec.idOf(Transaction(fundId = "X", type = TransactionType.KOP, epochDay = 1, shares = 1.0, pricePerShare = 1.0)) }
        for (id in FirestoreFixture.validLongIds) assertEquals(id, LongIds.text(LongIds.parse(id)))
        for (id in FirestoreFixture.invalidLongIds) assertEquals(id, 0L, LongIds.parse(id))
    }

    @Test
    fun `avstaendets id byggs av sort och fondpar, ar giltigt och skiljer alla par at`() {
        assertEquals(
            FirestoreFixture.document(FonderDb.SUGGESTION_DISMISSALS.name).first,
            SuggestionDismissalCodec.idOf(SuggestionDismissal("SE0000000001", "SE0000000002", SuggestionKind.FEE, 1))
        )
        fun id(sell: String, buy: String, kind: SuggestionKind = SuggestionKind.RISK_PLAN) = SuggestionDismissalCodec.idOf(SuggestionDismissal(sell, buy, kind, 1))
        assertNotEquals(id("A_B", "C"), id("A", "B_C"))
        assertNotEquals(id("A%5FB", "C"), id("A_B", "C"))
        assertNotEquals(id("A", "B"), id("A", "B", SuggestionKind.FEE))
        for (odd in listOf(id("A/B", "C"), id("__", "__"), id(".", "."))) {
            assertTrue(odd, DocumentRules.isValidId(odd) && FonderRules.isValidId(FonderDb.SUGGESTION_DISMISSALS.name, odd))
        }
        assertFalse(FonderRules.isValidId(FonderDb.SETTINGS.name, "annat"))
    }

    private fun <T> assertRoundTrip(codec: KeyedCodec<T>, vararg values: T) {
        for (value in values) {
            val keyed = codec.keyed(value)
            assertEquals(keyed, codec.decode(keyed.id, codec.encode(keyed)))
        }
    }

    private fun <T> reencode(collection: FonderCollection<T>, id: String, data: Doc): Pair<Doc, String> {
        val decoded = collection.codec.decode(id, data)
        return collection.codec.encode(decoded) to collection.codec.idOf(decoded.value)
    }

    /** Samlingens fixturdokument ändrat med [change], avkodat. */
    private fun <T> decodeFixture(collection: FonderCollection<T>, change: (Doc) -> Doc): T {
        val (id, data) = FirestoreFixture.document(collection.name)
        return collection.codec.decode(id, change(data)).value
    }

    private fun fixtureData(): UserData = UserData(
        funds = listOf(decodeFixture(FonderDb.FUNDS) { it }),
        transactions = listOf(decodeFixture(FonderDb.TRANSACTIONS) { it }),
        switchWatches = listOf(decodeFixture(FonderDb.SWITCH_WATCHES) { it }),
        suggestionRecords = listOf(decodeFixture(FonderDb.SUGGESTION_RECORDS) { it }),
        suggestionDismissals = listOf(decodeFixture(FonderDb.SUGGESTION_DISMISSALS) { it }),
        settings = decodeFixture(FonderDb.SETTINGS) { it }
    )

    private companion object {
        /** Kandidaterna läses med Room-radid 0 och förälderns id (`SwitchWatchCodec`), så de skrivs så här. */
        val FULL_WATCH = SwitchWatch(
            id = 3, sellIsin = "SE0000000001", sellFundName = "Testfonden", soldAtEpochDay = 20_401, proceedsKr = 12_345.67, targetLevel = 2,
            sourceRecordId = 9, closedAtEpochDay = 20_430, boughtIsin = "SE0000000002", closeReason = SwitchWatchCloseReason.AVBRUTEN,
            candidates = listOf(
                SwitchWatchCandidate(watchId = 3, isin = "SE0000000002", name = "Kandidat A", navAtStart = 99.5, navAtStartEpochDay = 20_401, source = SwitchWatchCandidateSource.MANUELL, position = 1),
                SwitchWatchCandidate(watchId = 3, isin = "SE0000000003", name = "Kandidat B", position = 0)
            ),
            sellTransactionId = 17, buyTransactionId = 18, indexOnly = true
        )

        val FULL_RECORD = SuggestionRecord(
            id = 9, suggestedAtEpochDay = 20_399, planIndex = 2, sellIsin = "SE0000000001", buyIsin = "SE0000000002", sellNavAtSuggestion = 100.5,
            buyNavAtSuggestion = 98.25, switchValueKr = 5_000.5, followed = false, batchEpochMillis = 1_762_000_000_000, kind = SuggestionKind.FEE,
            navEpochDay = 20_398,
            candidates = listOf(
                SuggestionCandidate(recordId = 9, isin = "SE0000000002", name = "Alternativ", position = 0, totalFee = 0.2, risk = 4, category = "Global", fundType = "Indexfond", companyName = "Testbolaget", developmentOneYear = 0.123),
                SuggestionCandidate(recordId = 9, isin = "SE0000000003", name = "Utan fakta", position = 1)
            )
        )

        val FULL_SETTINGS = AppSettings(
            riskProfile = RiskProfile(
                targetAllocation = mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25),
                answers = RiskProfileAnswers(TimeHorizon.SJU_TILL_15_AR, DownturnReaction.KOPER_MER, PrimaryGoal.MAXIMAL_TILLVAXT),
                targetRiskLevel = 4
            ),
            accountType = AccountType.DEPA_AF,
            themeMode = ThemeMode.DARK,
            chosenBenchmarkIsin = "SE0000000002",
            switchWatchTtlDays = 60,
            targetPortfolio = TargetPortfolio(listOf(TargetWeight("SE0000000001", 0.7), TargetWeight("SE0000000009", 0.3))),
            notificationsEnabled = true,
            fundSearchChoice = "company:4711",
            tradingPlatform = "NYBANKEN",
            switchPlanEnabled = true,
            rebalanceDismissedAtEpochDay = 20_800,
            keptOutsideTargetFundIds = listOf("SE0000000007")
        )
    }
}
