package se.kodhast.fonder.domain.usecase

import app.cash.turbine.test
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSuggestionRecordRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCloseReason

/**
 * Facit räknat på ett ställe (SET-5, NAV-9) — [FacitSummary] läser cachen och ger både Facit-skärmens
 * summeringar och Beslut-flikens resultat för de följda råden ([FacitSnapshot.followedExcessKr]).
 */
class FacitSummaryTest {

    private val suggestionRepo = FakeSuggestionRecordRepository()
    private val transactionRepo = FakeTransactionRepository()
    private val priceRepo = FakeCachedPriceRepository()
    private val metadataRepo = FakeFundMetadataRepository()
    private val switchWatchRepo = FakeSwitchWatchRepository()

    /** Samma schemaläggare för `runTest` och beräkningens dispatcher — annars vägrar kotlinx-coroutines-test. */
    private val dispatcher = UnconfinedTestDispatcher()
    private val summary = FacitSummary(suggestionRepo, transactionRepo, priceRepo, metadataRepo, switchWatchRepo, dispatcher)

    private fun record(
        id: Long,
        followed: Boolean? = true,
        switchValueKr: Double? = 10_000.0,
        kind: SuggestionKind = SuggestionKind.RISK_PLAN
    ) = SuggestionRecord(
        id = id, suggestedAtEpochDay = 20_000, planIndex = 0,
        sellIsin = "SE_SELL", buyIsin = "SE_BUY",
        sellNavAtSuggestion = 100.0, buyNavAtSuggestion = 200.0,
        switchValueKr = switchValueKr, followed = followed, kind = kind
    )

    /** Säljfonden är bevakad (kurs under fondens fundId), köpfonden inte (kurs under ISIN:et). */
    private fun prices(sellNavNow: Double?, buyNavNow: Double?) {
        transactionRepo.funds.value = listOf(Fund(fundId = "SHB1", name = "Såld fond", isin = "SE_SELL"))
        priceRepo.latestPrices.value = buildMap {
            sellNavNow?.let { put("SHB1", FundPrice(fundId = "SHB1", epochDay = 20_100, nav = it)) }
            buyNavNow?.let { put("SE_BUY", FundPrice(fundId = "SE_BUY", epochDay = 20_100, nav = it)) }
        }
    }

    @Test
    fun `vinst - de foljda radernas meravkastning i kronor`() = runTest(dispatcher) {
        prices(sellNavNow = 105.0, buyNavNow = 224.0) // +12 % mot +5 % → +7 pp
        suggestionRepo.records.value = listOf(record(id = 1), record(id = 2, followed = null))

        val snapshot = summary.observe().first()

        assertEquals(1, snapshot.followedCount)
        assertEquals(700.0, snapshot.followedExcessKr!!, 1e-9)
    }

    @Test
    fun `forlust - negativ meravkastning ger negativt belopp`() = runTest(dispatcher) {
        prices(sellNavNow = 110.0, buyNavNow = 200.0) // 0 % mot +10 % → −10 pp
        suggestionRepo.records.value = listOf(record(id = 1))

        val snapshot = summary.observe().first()

        assertEquals(-1_000.0, snapshot.followedExcessKr!!, 1e-9)
    }

    @Test
    fun `utan data - inget belopp, aldrig noll`() = runTest(dispatcher) {
        prices(sellNavNow = 105.0, buyNavNow = null)
        suggestionRepo.records.value = listOf(record(id = 1))

        val snapshot = summary.observe().first()

        assertEquals(1, snapshot.followedCount)
        assertNull(snapshot.followedExcessKr)
    }

    @Test
    fun `utan foljda forslag - inget belopp`() = runTest(dispatcher) {
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        suggestionRepo.records.value = listOf(record(id = 1, followed = false))

        val snapshot = summary.observe().first()

        assertEquals(0, snapshot.followedCount)
        assertNull(snapshot.followedExcessKr)
    }

    @Test
    fun `foljd rad utan kant belopp ger inget pahittat belopp`() = runTest(dispatcher) {
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        suggestionRepo.records.value = listOf(record(id = 1, switchValueKr = null))

        assertNull(summary.observe().first().followedExcessKr)
    }

    @Test
    fun `beloppet ar summan av Facits tva genomforda-rader`() = runTest(dispatcher) {
        // Sorterna summeras var för sig i Facit (issue #91); kronorna för de följda läggs ihop på
        // Beslut, eftersom de redan är vägda med beloppet och mäts mot samma nollpunkt.
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        suggestionRepo.records.value = listOf(
            record(id = 1),
            record(id = 2, switchValueKr = 20_000.0, kind = SuggestionKind.FEE)
        )

        val snapshot = summary.observe().first()

        assertEquals(700.0, snapshot.planFollowedSummary.totalExcessKr!!, 1e-9)
        assertEquals(1_400.0, snapshot.feeFollowedSummary.totalExcessKr!!, 1e-9)
        assertEquals(2_100.0, snapshot.followedExcessKr!!, 1e-9)
        assertEquals(2, snapshot.followedCount)
    }

    @Test
    fun `beslutets kronor mats pa samma dag for bada fonderna`() = runTest(dispatcher) {
        // Issue #197: säljfondens senaste kurs (dag 20 150) är nyare än köpfondens (20 100). Kronorna på
        // Beslut (NAV-9) räknas på 20 100 för båda: +12 % mot +5 % → +700 kr, inte på säljfondens 20 150.
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        priceRepo.priceHistoryByFundId = mapOf("SHB1" to listOf(FundPrice(fundId = "SHB1", epochDay = 20_100, nav = 105.0)))
        priceRepo.latestPrices.value = priceRepo.latestPrices.value + ("SHB1" to FundPrice(fundId = "SHB1", epochDay = 20_150, nav = 50.0))
        suggestionRepo.records.value = listOf(record(id = 1))

        val snapshot = summary.observe().first()

        assertEquals(700.0, snapshot.followedExcessKr!!, 1e-9)
        assertEquals(20_100L, snapshot.rows.single().outcome.measuredAtEpochDay)
    }

    /** En bevakning ur förslaget [recordId]; [sellTransactionId] satt = ett registrerat sälj med likviden [proceedsKr]. */
    private fun watch(
        id: Long,
        recordId: Long,
        proceedsKr: Double?,
        sellTransactionId: Long? = 100 + id,
        soldAtEpochDay: Long = 20_010,
        closed: Boolean = true
    ) = SwitchWatch(
        id = id, sellIsin = "SE_SELL", sellFundName = "Såld fond", soldAtEpochDay = soldAtEpochDay,
        proceedsKr = proceedsKr, sourceRecordId = recordId, sellTransactionId = sellTransactionId,
        closedAtEpochDay = if (closed) 20_020 else null,
        boughtIsin = if (closed) "SE_BUY" else null,
        closeReason = if (closed) SwitchWatchCloseReason.KOPT else null
    )

    @Test
    fun `genomfort forslag med kopplat salj raknas pa saljets likvid`() = runTest(dispatcher) {
        // Issue #317: +12 % mot +5 % → +7 pp. Förslaget avsåg 10 000 kr, säljet gav 29 981 kr:
        // 29 981 × 0,07 = 2 098,67 kr, inte 700 kr. Procenten är densamma.
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        suggestionRepo.records.value = listOf(record(id = 1))
        switchWatchRepo.watches.value = listOf(watch(id = 1, recordId = 1, proceedsKr = 29_981.0))

        val snapshot = summary.observe().first()
        val row = snapshot.rows.single()

        assertEquals(29_981.0, row.saleProceedsKr!!, 1e-9)
        assertEquals(29_981.0, row.amountKr!!, 1e-9)
        assertEquals(10_000.0, row.switchValueKr!!, 1e-9)
        assertEquals(2_098.67, row.outcome.excessKr!!, 1e-9)
        assertEquals(0.07, row.outcome.excessReturn!!, 1e-12)
        assertEquals(2_098.67, snapshot.followedExcessKr!!, 1e-9)
    }

    @Test
    fun `genomfort forslag utan kopplat salj raknas pa forslagets belopp`() = runTest(dispatcher) {
        // En bevakning ur förslaget men utan registrerat sälj (Följ ur ett förslag, ingen transaktion):
        // dess belopp är förslagets eller handskrivet, inte ett verkligt sälj.
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        suggestionRepo.records.value = listOf(record(id = 1))
        switchWatchRepo.watches.value = listOf(watch(id = 1, recordId = 1, proceedsKr = 29_981.0, sellTransactionId = null, closed = false))

        val row = summary.observe().first().rows.single()

        assertNull(row.saleProceedsKr)
        assertEquals(10_000.0, row.amountKr!!, 1e-9)
        assertEquals(700.0, row.outcome.excessKr!!, 1e-9)
    }

    @Test
    fun `oföljt forslag raknas pa forslagets belopp aven med kopplat salj`() = runTest(dispatcher) {
        // Bara genomförda förslag räknas på det verkliga beloppet; ett ej genomfört eller obesvarat
        // förslag visar vad rådet hade gett på det föreslagna beloppet.
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        suggestionRepo.records.value = listOf(record(id = 1, followed = false), record(id = 2, followed = null))
        switchWatchRepo.watches.value = listOf(
            watch(id = 1, recordId = 1, proceedsKr = 29_981.0),
            watch(id = 2, recordId = 2, proceedsKr = 29_981.0)
        )

        val snapshot = summary.observe().first()

        snapshot.rows.forEach { row ->
            assertNull(row.saleProceedsKr)
            assertEquals(700.0, row.outcome.excessKr!!, 1e-9)
        }
        assertEquals(1_400.0, snapshot.planAllSummary.totalExcessKr!!, 1e-9)
        assertNull(snapshot.followedExcessKr)
    }

    @Test
    fun `genomforda-summan summerar de verkliga beloppen`() = runTest(dispatcher) {
        // +7 pp: plan 1 sålt för 20 000 → 1 400 kr, plan 2 utan sälj 10 000 → 700 kr,
        // avgiftsbytet sålt för 5 000 → 350 kr. Genomförda: plan 2 100 kr, avgift 350 kr, totalt 2 450 kr.
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        suggestionRepo.records.value = listOf(
            record(id = 1),
            record(id = 2),
            record(id = 3, switchValueKr = 20_000.0, kind = SuggestionKind.FEE)
        )
        switchWatchRepo.watches.value = listOf(
            watch(id = 1, recordId = 1, proceedsKr = 20_000.0),
            watch(id = 2, recordId = 3, proceedsKr = 5_000.0)
        )

        val snapshot = summary.observe().first()

        assertEquals(2_100.0, snapshot.planFollowedSummary.totalExcessKr!!, 1e-9)
        assertEquals(2_100.0, snapshot.planAllSummary.totalExcessKr!!, 1e-9)
        assertEquals(350.0, snapshot.feeFollowedSummary.totalExcessKr!!, 1e-9)
        assertEquals(2_450.0, snapshot.followedExcessKr!!, 1e-9)
    }

    @Test
    fun `flera bevakningar for samma forslag - den senaste med salj vinner`() = runTest(dispatcher) {
        // Ett avbrutet första försök (sålt dag 20 005) och det fullföljda (dag 20 010); en tredje
        // bevakning utan sälj och den senaste säljdagen räknas inte, den har inget verkligt belopp.
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        suggestionRepo.records.value = listOf(record(id = 1))
        switchWatchRepo.watches.value = listOf(
            watch(id = 1, recordId = 1, proceedsKr = 12_000.0, soldAtEpochDay = 20_005),
            watch(id = 2, recordId = 1, proceedsKr = 15_000.0, soldAtEpochDay = 20_010),
            watch(id = 3, recordId = 1, proceedsKr = 99_000.0, sellTransactionId = null, soldAtEpochDay = 20_015, closed = false)
        )

        val row = summary.observe().first().rows.single()

        assertEquals(15_000.0, row.saleProceedsKr!!, 1e-9)
        assertEquals(1_050.0, row.outcome.excessKr!!, 1e-9)
    }

    @Test
    fun `andrat salj i en stangd bevakning andrar facit`() = runTest(dispatcher) {
        // #312: säljet ändras i efterhand och `TransactionRepository` skriver om likviden i den stängda
        // bevakningen (`updateProceedsForSale`) — facit följer med i samma flöde, utan omstart.
        prices(sellNavNow = 105.0, buyNavNow = 224.0)
        suggestionRepo.records.value = listOf(record(id = 1))
        switchWatchRepo.watches.value = listOf(watch(id = 1, recordId = 1, proceedsKr = 20_000.0))

        summary.observe().test {
            assertEquals(1_400.0, awaitItem().followedExcessKr!!, 1e-9)

            switchWatchRepo.watches.value = switchWatchRepo.watches.value.map { it.copy(proceedsKr = 30_000.0) }

            assertEquals(2_100.0, awaitItem().followedExcessKr!!, 1e-9)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `tom historik ger ett tomt facit`() = runTest(dispatcher) {
        val snapshot = summary.observe().first()

        assertEquals(0, snapshot.rows.size)
        assertEquals(0, snapshot.followedCount)
        assertNull(snapshot.followedExcessKr)
    }
}
