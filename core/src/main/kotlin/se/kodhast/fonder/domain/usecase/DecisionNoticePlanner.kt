package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import se.kodhast.fonder.domain.model.DecisionNoticeLog

/**
 * Avgör om bakgrundskörningen ska visa en notis om ett väntande beslut (issue #311) — och vilken.
 *
 * - **Högst en notis per dag** ([DecisionNoticeLog.lastNoticeEpochDay]).
 * - Prioritet: en bevakning som snart går ut, sedan likvid som väntat på köp, sedan nya förslag.
 * - Varje bevakning aviseras högst en gång per sort och varje förslag (fondpar) högst en gång
 *   ([DecisionNoticeLog.notifiedKeys]). Får en bevakning notisen "går snart ut" räknas
 *   "pengar väntar" som sagd för den, så den inte kommer dagen efter.
 * - Ombalanseringsrådet (ANA-17) är ett förslag med nyckeln [REBALANCE_KEY]. I loggen står det med notisdagen
 *   (`rebalance@<dag>`) och aviseras högst en gång per [RebalanceCalc.DISMISS_DAYS] dagar: en fond som pendlar
 *   kring bandets kant, eller en kurs som saknas en dag, ger ingen ny notis. Nyckeln släpps först när rådet inte
 *   väntar och notisen är äldre än så, så att ett råd som kommer tillbaka senare aviseras igen.
 * - Notisen bär bara antal och dagar, aldrig fondnamn eller belopp — den syns på låsskärmen.
 *
 * Ren funktion: läget kommer från samma källa som Beslut (`PendingDecisionsSource`), dagens datum
 * och loggen in, högst en notis och den nya loggen ut.
 */
object DecisionNoticePlanner {

    /** Likvid som väntat så här många dagar på köp ger en notis. */
    const val SOLD_NOTICE_DAYS = 3L

    /** En bevakning med så här många dagar kvar (i dag inräknad) ger en notis. */
    const val EXPIRY_NOTICE_DAYS = 3L

    /** En öppen, inte utgången bevakning: dagar sedan sälj. */
    data class Watch(val watchId: Long, val daysWaiting: Long)

    data class Input(
        /** Nycklarna för förslagen som väntar ([planKey], [feeKey]). */
        val proposalKeys: Set<String>,
        /** Antalet beslut som väntar — samma tal som flikmärket. */
        val waitingCount: Int,
        val watches: List<Watch>,
        /** Bevakningstiden (SET-8). */
        val ttlDays: Long
    )

    sealed interface Notice {
        /** Bevakningen går ut om [daysLeft] dagar, i dag inräknad (1 = sista dagen). */
        data class WatchExpiring(val daysLeft: Long) : Notice

        /** Likviden har väntat [daysWaiting] dagar på köp. */
        data class SoldWaiting(val daysWaiting: Long) : Notice

        /** Minst ett nytt förslag; [waitingCount] beslut väntar totalt. */
        data class NewProposals(val waitingCount: Int) : Notice
    }

    data class Plan(val notice: Notice?, val log: DecisionNoticeLog)

    /** Nyckeln för ombalanseringsrådet mot målportföljen (ANA-17, issue #351). */
    const val REBALANCE_KEY = "rebalance"

    fun planKey(sellIsin: String, buyIsin: String): String = "plan:$sellIsin>$buyIsin"

    fun feeKey(sellIsin: String, buyIsin: String): String = "fee:$sellIsin>$buyIsin"

    private fun expiringKey(watchId: Long) = "expiring:$watchId"

    private fun soldKey(watchId: Long) = "sold:$watchId"

    private fun isWatchKey(key: String) = key.startsWith("expiring:") || key.startsWith("sold:")

    private fun rebalanceKey(epochDay: Long) = "$REBALANCE_KEY@$epochDay"

    /** Notisdagen ur en loggad ombalanseringsnyckel, eller null för alla andra nycklar. */
    private fun rebalanceDay(key: String): Long? = key.takeIf { it.startsWith("$REBALANCE_KEY@") }?.substringAfter('@')?.toLongOrNull()

    /** Dagar kvar av bevakningen med i dag inräknad: sista dagen innan den går ut ([SwitchWatchCalc.isExpiredSoldAt]) ger 1. */
    fun daysLeft(watch: Watch, ttlDays: Long): Long = ttlDays - watch.daysWaiting + 1

    fun plan(input: Input, log: DecisionNoticeLog, today: LocalDate): Plan {
        val todayEpochDay = today.toEpochDay()
        // Bevakningar som stängts släpps ur loggen; förslagens nycklar behålls, så ett par som
        // försvinner och kommer tillbaka inte aviseras igen.
        val openWatchKeys = input.watches.flatMap { listOf(expiringKey(it.watchId), soldKey(it.watchId)) }.toSet()
        val rebalanceWaiting = REBALANCE_KEY in input.proposalKeys
        val keys = log.notifiedKeys.filterTo(mutableSetOf()) { key ->
            val rebalanceDay = rebalanceDay(key)
            when {
                rebalanceDay != null -> rebalanceWaiting || todayEpochDay - rebalanceDay < RebalanceCalc.DISMISS_DAYS
                else -> !isWatchKey(key) || key in openWatchKeys
            }
        }
        // Rådet räknas som aviserat medan en notis om det finns kvar i loggen.
        val loggedRebalance = keys.firstOrNull { rebalanceDay(it) != null }
        val logged = { key: String -> if (key == REBALANCE_KEY) loggedRebalance ?: rebalanceKey(todayEpochDay) else key }
        val pruned = log.copy(notifiedKeys = keys)
        if (log.lastNoticeEpochDay == todayEpochDay) return Plan(null, pruned)

        val expiring = input.watches
            .filter { daysLeft(it, input.ttlDays) in 1..EXPIRY_NOTICE_DAYS && expiringKey(it.watchId) !in keys }
            .minByOrNull { daysLeft(it, input.ttlDays) }
        if (expiring != null) {
            return Plan(
                Notice.WatchExpiring(daysLeft(expiring, input.ttlDays)),
                DecisionNoticeLog(todayEpochDay, keys + expiringKey(expiring.watchId) + soldKey(expiring.watchId))
            )
        }

        val sold = input.watches
            .filter { it.daysWaiting >= SOLD_NOTICE_DAYS && soldKey(it.watchId) !in keys }
            .maxByOrNull { it.daysWaiting }
        if (sold != null) {
            return Plan(Notice.SoldWaiting(sold.daysWaiting), DecisionNoticeLog(todayEpochDay, keys + soldKey(sold.watchId)))
        }

        if (input.proposalKeys.any { logged(it) !in keys }) {
            return Plan(Notice.NewProposals(input.waitingCount.coerceAtLeast(1)), DecisionNoticeLog(todayEpochDay, keys + input.proposalKeys.map(logged)))
        }
        return Plan(null, pruned)
    }
}
