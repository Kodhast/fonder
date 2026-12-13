package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.Holding
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * Flytten (HEM-19, issue #309): flyttat = innehaven i målet, kvar att sälja = innehaven utanför, på väg =
 * likviden per bevakning. Mockupens påhittade portfölj: 84 200 kr i målet, 51 600 kr utanför, 12 000 kr
 * på väg → 56 % (på väg ingår i nämnaren).
 */
class MoveProgressCalcTest {

    private val target = TargetPortfolio(listOf(TargetWeight("GLOBAL", 0.8), TargetWeight("SMA", 0.2)))

    private fun holding(fundId: String, value: Double?) = Holding(fund = Fund(fundId = fundId, name = "Fond $fundId"), netShares = 1.0, netInvested = 0.0, currentValue = value)

    private fun pending(id: Long, fundName: String, kr: Double, soldAt: Long) = SwitchPlanCalc.PendingProceeds(
        watch = SwitchWatch(id = id, sellIsin = "SE$id", sellFundName = fundName, soldAtEpochDay = soldAt, proceedsKr = kr, targetLevel = 4),
        level = 4,
        remainingKr = kr
    )

    private val midway = listOf(
        holding("GLOBAL", 70_000.0),
        holding("SMA", 14_200.0),
        holding("RANTA", 5_000.0),
        holding("TILLV", 21_900.0),
        holding("SVSMA", 24_700.0)
    )

    @Test
    fun `utan mal finns ingen flytt`() {
        assertNull(MoveProgressCalc.compute(null, midway, listOf(pending(1, "Europa Aktiefond", 12_000.0, 20_600))))
    }

    @Test
    fun `mitt i flytten - flyttat kvar och pa vag`() {
        val result = MoveProgressCalc.compute(target, midway, listOf(pending(1, "Europa Aktiefond", 12_000.0, 20_600)))!!

        assertEquals(84_200.0, result.movedKr, 1e-9)
        assertEquals(51_600.0, result.leftKr, 1e-9)
        assertEquals(12_000.0, result.onTheWayKr, 1e-9)
        // 84 200 / (84 200 + 51 600 + 12 000) = 56,97 % → 56; det som är på väg ingår i nämnaren.
        assertEquals(56, result.movedPercent)
        assertEquals(listOf("Fond RANTA", "Fond TILLV", "Fond SVSMA"), result.left.map { it.fund.name })
        assertEquals(listOf(MoveProgressCalc.OnTheWay("Europa Aktiefond", 12_000.0, 20_600)), result.onTheWay)
        assertTrue(result.inProgress)
        assertTrue(result.missingPriceFundNames.isEmpty())
    }

    @Test
    fun `procenten avrundas nedat sa att 100 betyder att inget ar kvar`() {
        val result = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 140_300.0), holding("RANTA", 5_000.0)), emptyList())!!

        // 140 300 / 145 300 = 96,56 % → 96, inte 97.
        assertEquals(96, result.movedPercent)
        assertEquals(99, MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 99_999.0), holding("RANTA", 1.0)), emptyList())!!.movedPercent)
    }

    @Test
    fun `allt flyttat och inget pa vag - flytten ar klar`() {
        val result = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 120_000.0), holding("SMA", 30_000.0)), emptyList())!!

        assertEquals(100, result.movedPercent)
        assertEquals(0.0, result.leftKr, 0.0)
        assertFalse(result.inProgress)
    }

    @Test
    fun `salj utan kop star som pa vag aldst forst - flytten ar inte klar`() {
        val pendings = listOf(pending(2, "Sverige Småbolag", 3_000.0, 20_610), pending(1, "Europa Aktiefond", 12_000.0, 20_600))
        val result = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 120_000.0)), pendings)!!

        assertEquals(listOf("Europa Aktiefond", "Sverige Småbolag"), result.onTheWay.map { it.fundName })
        assertEquals(15_000.0, result.onTheWayKr, 1e-9)
        // 120 000 / 135 000 = 88,9 % → 88: ett sälj utan köp höjer inte andelen.
        assertEquals(88, result.movedPercent)
        assertTrue(result.inProgress)
    }

    @Test
    fun `allt pa vag - noll procent flyttat`() {
        val result = MoveProgressCalc.compute(target, emptyList(), listOf(pending(1, "Europa Aktiefond", 12_000.0, 20_600)))!!

        assertEquals(0, result.movedPercent)
        assertTrue(result.inProgress)
    }

    @Test
    fun `allt utan kurs - ingen andel att visa`() {
        val result = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", null), holding("RANTA", null)), emptyList())!!

        assertNull(result.movedPercent)
        assertTrue(result.inProgress)
    }

    @Test
    fun `andelen stiger forst nar kopet registreras`() {
        val before = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 50_000.0), holding("RANTA", 50_000.0)), emptyList())!!
        val sold = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 50_000.0)), listOf(pending(1, "Fond RANTA", 50_000.0, 20_600)))!!
        val bought = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 100_000.0)), emptyList())!!

        assertEquals(listOf(50, 50, 100), listOf(before.movedPercent, sold.movedPercent, bought.movedPercent))
    }

    @Test
    fun `fond utan kurs raknas inte in men namns - utanfor malet star den kvar att salja`() {
        val holdings = listOf(holding("GLOBAL", null), holding("SMA", 20_000.0), holding("RANTA", null), holding("TILLV", 20_000.0))
        val result = MoveProgressCalc.compute(target, holdings, emptyList())!!

        assertEquals(20_000.0, result.movedKr, 1e-9)
        assertEquals(20_000.0, result.leftKr, 1e-9)
        assertEquals(50, result.movedPercent)
        assertEquals(listOf("Fond RANTA", "Fond TILLV"), result.left.map { it.fund.name })
        // Målfonden utan kurs nämns redan i Mål mot nuläge – här bara den som är kvar att sälja.
        assertEquals(listOf("Fond RANTA"), result.missingPriceFundNames)
    }

    @Test
    fun `ett innehav utan kurs kvar att salja ger hogst 99 procent`() {
        val result = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 100_000.0), holding("RANTA", null)), emptyList())!!

        assertEquals(99, result.movedPercent)
        assertTrue(result.inProgress)
        assertEquals(listOf("Fond RANTA"), result.left.map { it.fund.name })
    }

    private val today = LocalDate.ofEpochDay(20_610)
    private val funds = listOf(Fund(fundId = "GLOBAL", name = "Fond GLOBAL", isin = "SEGLOBAL"), Fund(fundId = "RANTA", name = "Fond RANTA", isin = "SERANTA"))
    private val sold = Transaction(id = 1, fundId = "RANTA", type = TransactionType.SALJ, epochDay = 20_600, shares = 1.0, pricePerShare = 10_000.0)
    private val bought = Transaction(id = 2, fundId = "GLOBAL", type = TransactionType.KOP, epochDay = 20_602, shares = 1.0, pricePerShare = 6_000.0, fee = 10.0)
    private val watch = SwitchWatch(
        id = 1,
        sellIsin = "SERANTA",
        sellFundName = "Fond RANTA",
        soldAtEpochDay = 20_600,
        proceedsKr = 10_000.0,
        targetLevel = 2,
        sellTransactionId = 1,
        candidates = listOf(SwitchWatchCandidate(isin = "SEANNAN", name = "Annan"))
    )

    private fun pendingFor(target: TargetPortfolio?, transactions: List<Transaction>) = MoveProgressCalc.pendingFor(target, listOf(watch), transactions, funds, emptyMap(), emptyMap(), today, SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS)

    @Test
    fun `ett kop i en malfond forbrukar likviden pa vag aven utanfor BYT-3`() {
        // Köpet är varken kandidat eller på målnivån – BYT-3 låter likviden stå kvar, flytten gör det inte.
        val byt3 = SwitchPlanCalc.pendingProceeds(listOf(watch), listOf(sold, bought), funds, emptyMap(), emptyMap(), today, SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS)
        assertEquals(listOf(10_000.0), byt3.map { it.remainingKr })

        assertEquals(listOf(10_000.0 - 6_010.0), pendingFor(target, listOf(sold, bought)).map { it.remainingKr })
        assertEquals(listOf(10_000.0), pendingFor(target, listOf(sold)).map { it.remainingKr })
    }

    @Test
    fun `ett kop som hor till en senare bevakning tas inte av en aldre for att det ligger i malet`() {
        // W1 (äldst) väntar på köp på nivå 2; W2 har GLOBAL som kandidat. Köpet i GLOBAL hör till W2 enligt
        // BYT-3 – det andra passet får inte låta W1 ta det bara för att GLOBAL ligger i målet.
        val w2Sold = Transaction(id = 3, fundId = "RANTA", type = TransactionType.SALJ, epochDay = 20_601, shares = 1.0, pricePerShare = 6_010.0)
        val w2 = watch.copy(id = 2, soldAtEpochDay = 20_601, proceedsKr = 6_010.0, sellTransactionId = 3, candidates = listOf(SwitchWatchCandidate(isin = "SEGLOBAL", name = "Fond GLOBAL")))
        val pending = MoveProgressCalc.pendingFor(
            target,
            listOf(watch, w2),
            listOf(sold, w2Sold, bought),
            funds,
            emptyMap(),
            emptyMap(),
            today,
            SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS
        )

        assertEquals(listOf(1L to 10_000.0), pending.map { it.watch.id to it.remainingKr })
    }

    @Test
    fun `en rest under en krona ar inte pa vag`() {
        val almost = bought.copy(pricePerShare = 9_999.5, fee = 0.0)

        assertTrue(pendingFor(target, listOf(sold, almost)).isEmpty())
        assertEquals(listOf(1.5), pendingFor(target, listOf(sold, almost.copy(pricePerShare = 9_998.5))).map { it.remainingKr })
    }

    @Test
    fun `ett manadssparande i en malfond efter saljet forbrukar ocksa likviden`() {
        // Datan skiljer inte nya pengar från likvid – en månadsinsättning i målet räknas som att pengarna kommit fram.
        val monthly = bought.copy(id = 4, pricePerShare = 1_000.0, fee = 0.0, epochDay = 20_605)

        assertEquals(listOf(9_000.0), pendingFor(target, listOf(sold, monthly)).map { it.remainingKr })
    }

    @Test
    fun `ett kop fore saljdagen forbrukar inte och utan mal finns ingen likvid pa vag`() {
        val early = bought.copy(epochDay = 20_590)

        assertEquals(listOf(10_000.0), pendingFor(target, listOf(early, sold)).map { it.remainingKr })
        assertTrue(pendingFor(null, listOf(sold)).isEmpty())
    }

    @Test
    fun `en fond i malet som ska minskas raknas som flyttad med hela vardet`() {
        // SMA har målet 20 % men är 75 % av målfonderna – den ligger över målet men är ändå flyttad.
        val result = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 10_000.0), holding("SMA", 30_000.0), holding("RANTA", 10_000.0)), emptyList())!!

        assertEquals(40_000.0, result.movedKr, 1e-9)
        assertEquals(80, result.movedPercent)
    }

    @Test
    fun `ett behallet innehav utanfor malet raknas varken som flyttat eller kvar och spärrar inte (issue 356)`() {
        val holdings = listOf(holding("GLOBAL", 120_000.0), holding("SMA", 30_000.0), holding("RANTA", 10_000.0))
        val result = MoveProgressCalc.compute(target, holdings, emptyList(), keptFundIds = setOf("RANTA"))!!

        assertEquals(150_000.0, result.movedKr, 1e-9)
        assertEquals(0.0, result.leftKr, 1e-9)
        assertTrue(result.left.isEmpty())
        assertEquals(listOf("Fond RANTA"), result.kept.map { it.fund.name })
        assertEquals(100, result.movedPercent)
        assertFalse(result.inProgress)
    }

    @Test
    fun `en behallen fond som finns i malet raknas som i malet`() {
        val result = MoveProgressCalc.compute(target, listOf(holding("GLOBAL", 10_000.0), holding("RANTA", 5_000.0)), emptyList(), keptFundIds = setOf("GLOBAL"))!!

        assertEquals(10_000.0, result.movedKr, 1e-9)
        assertTrue(result.kept.isEmpty())
        assertEquals(listOf("Fond RANTA"), result.left.map { it.fund.name })
        assertTrue(result.inProgress)
    }
}
