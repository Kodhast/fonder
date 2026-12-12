package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.DecisionNoticeLog
import se.kodhast.fonder.domain.usecase.DecisionNoticePlanner.Input
import se.kodhast.fonder.domain.usecase.DecisionNoticePlanner.Notice
import se.kodhast.fonder.domain.usecase.DecisionNoticePlanner.Watch

/** Notiserna om väntande beslut (issue #311): prioritet, högst en per dag, aldrig samma sak två gånger. */
class DecisionNoticePlannerTest {

    private val today = LocalDate.of(2026, 12, 2)
    private val pair = DecisionNoticePlanner.planKey("SE_SELL", "SE_BUY")
    private val fee = DecisionNoticePlanner.feeKey("SE_OLD", "SE_CHEAP")

    private fun input(proposals: Set<String> = emptySet(), waiting: Int = proposals.size, watches: List<Watch> = emptyList(), ttl: Long = 30) = Input(proposals, waiting, watches, ttl)

    private fun plan(input: Input, log: DecisionNoticeLog = DecisionNoticeLog(), day: LocalDate = today) = DecisionNoticePlanner.plan(input, log, day)

    @Test
    fun `inget väntar ger ingen notis`() {
        val result = plan(input())
        assertNull(result.notice)
        assertEquals(DecisionNoticeLog(), result.log)
    }

    @Test
    fun `nytt förslag ger notis med antalet som väntar`() {
        val result = plan(input(proposals = setOf(pair, fee), waiting = 3))
        assertEquals(Notice.NewProposals(3), result.notice)
        assertEquals(today.toEpochDay(), result.log.lastNoticeEpochDay)
        assertEquals(setOf(pair, fee), result.log.notifiedKeys)
    }

    @Test
    fun `ombalanseringsradet aviseras igen nar det kommer tillbaka efter att ha slackts`() {
        val rebalance = DecisionNoticePlanner.REBALANCE_KEY
        val first = plan(input(proposals = setOf(rebalance)))
        assertEquals(Notice.NewProposals(1), first.notice)
        assertEquals(setOf("rebalance@${today.toEpochDay()}"), first.log.notifiedKeys)
        // Samma råd nästa dag: ingen ny notis.
        assertNull(plan(input(proposals = setOf(rebalance)), first.log, today.plusDays(1)).notice)
        // Rådet rättat eller avstått: nyckeln finns kvar i 30 dagar från notisen och släpps sedan.
        val gone = plan(input(), first.log, today.plusDays(2))
        assertEquals(first.log.notifiedKeys, gone.log.notifiedKeys)
        val released = plan(input(), gone.log, today.plusDays(30))
        assertEquals(emptySet<String>(), released.log.notifiedKeys)
        assertEquals(Notice.NewProposals(1), plan(input(proposals = setOf(rebalance)), released.log, today.plusDays(40)).notice)
    }

    @Test
    fun `ett ombalanseringsrad som pendlar kring bandets kant aviseras inte varje gang det kommer tillbaka`() {
        val rebalance = DecisionNoticePlanner.REBALANCE_KEY
        var log = plan(input(proposals = setOf(rebalance))).log
        for (day in 1L..29L) {
            val result = plan(input(proposals = if (day % 2 == 0L) setOf(rebalance) else emptySet()), log, today.plusDays(day))
            assertNull("dag $day", result.notice)
            log = result.log
        }
        // Väntar rådet fortfarande efter 30 dagar är det samma råd: ingen ny notis, nyckeln står kvar.
        val stillWaiting = plan(input(proposals = setOf(rebalance)), log, today.plusDays(45))
        assertNull(stillWaiting.notice)
        assertEquals(log.notifiedKeys, stillWaiting.log.notifiedKeys)
    }

    @Test
    fun `samma förslag aviseras inte två gånger`() {
        val first = plan(input(proposals = setOf(pair)))
        val second = plan(input(proposals = setOf(pair)), first.log, today.plusDays(1))
        assertNull(second.notice)
    }

    @Test
    fun `ett förslag som försvinner och kommer tillbaka aviseras inte igen`() {
        val first = plan(input(proposals = setOf(pair)))
        val gone = plan(input(), first.log, today.plusDays(1))
        val back = plan(input(proposals = setOf(pair)), gone.log, today.plusDays(2))
        assertNull(back.notice)
    }

    @Test
    fun `högst en notis per dag även när jobbet går två gånger`() {
        val first = plan(input(proposals = setOf(pair)))
        val second = plan(input(proposals = setOf(pair, fee), waiting = 2), first.log)
        assertNull(second.notice)
        assertEquals(setOf(pair), second.log.notifiedKeys)
        val nextDay = plan(input(proposals = setOf(pair, fee), waiting = 2), second.log, today.plusDays(1))
        assertEquals(Notice.NewProposals(2), nextDay.notice)
    }

    @Test
    fun `likvid som väntat tre dagar ger notis, två dagar inte`() {
        assertNull(plan(input(watches = listOf(Watch(1, 2)))).notice)
        assertEquals(Notice.SoldWaiting(3), plan(input(watches = listOf(Watch(1, 3)))).notice)
    }

    @Test
    fun `bevakning som snart går ut räknar dagarna med i dag`() {
        // TTL 30: dag 30 är sista dagen (utgången först dag 31) → 1 dag kvar; dag 28 → 3 dagar kvar.
        assertEquals(Notice.WatchExpiring(3), plan(input(watches = listOf(Watch(1, 28)))).notice)
        assertEquals(Notice.WatchExpiring(1), plan(input(watches = listOf(Watch(1, 30)))).notice)
    }

    @Test
    fun `prioritet går ut före likvid före nytt förslag`() {
        val watches = listOf(Watch(1, 4), Watch(2, 29))
        val first = plan(input(proposals = setOf(pair), waiting = 3, watches = watches))
        assertEquals(Notice.WatchExpiring(2), first.notice)
        val second = plan(input(proposals = setOf(pair), waiting = 3, watches = watches), first.log, today.plusDays(1))
        assertEquals(Notice.SoldWaiting(4), second.notice)
        val third = plan(input(proposals = setOf(pair), waiting = 3, watches = watches), second.log, today.plusDays(2))
        assertEquals(Notice.NewProposals(3), third.notice)
        assertNull(plan(input(proposals = setOf(pair), waiting = 3, watches = watches), third.log, today.plusDays(3)).notice)
    }

    @Test
    fun `efter går ut-notisen kommer ingen pengar väntar för samma bevakning`() {
        val first = plan(input(watches = listOf(Watch(1, 28))))
        assertEquals(Notice.WatchExpiring(3), first.notice)
        assertNull(plan(input(watches = listOf(Watch(1, 29))), first.log, today.plusDays(1)).notice)
    }

    @Test
    fun `stängd bevakning släpps ur loggen men förslagen finns kvar`() {
        val log = DecisionNoticeLog(lastNoticeEpochDay = 1, notifiedKeys = setOf("sold:1", "expiring:1", "sold:2", pair))
        val result = plan(input(watches = listOf(Watch(2, 5))), log)
        assertNull(result.notice)
        assertEquals(setOf("sold:2", pair), result.log.notifiedKeys)
    }

    @Test
    fun `depå utan förslag får bara bevakningsnotiser`() {
        val result = plan(input(watches = listOf(Watch(7, 3)), waiting = 1))
        assertTrue(result.notice is Notice.SoldWaiting)
    }
}
