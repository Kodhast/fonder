package se.kodhast.fonder.domain.usecase

import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSuggestionDismissalRepository
import se.kodhast.fonder.data.repository.FakeSuggestionRecordRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.domain.model.AccountType
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.SuggestionKind
import se.kodhast.fonder.domain.model.SuggestionRecord
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.testPreferencesRepository
import se.kodhast.fonder.testing.testTargetPortfolioSource

/**
 * HEM-14 genom den delade källan: Beslut, flikmärket (NAV-9) och "Att besluta" (HEM-13) läser alla
 * [PendingDecisions], så det är här ett avstående måste falla ur antalet.
 *
 * Avståendenas datum ligger med marginal från gränsen (i dag respektive dag 31): källan läser
 * `LocalDate.now()` själv, och ett test som korsar midnatt får inte byta utfall. Exakt gräns
 * testas med fast datum i [SuggestionDismissalsTest].
 */
class PendingDecisionsSourceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val records = FakeSuggestionRecordRepository()
    private val dismissals = FakeSuggestionDismissalRepository()
    private val watches = FakeSwitchWatchRepository()
    private val metadata = FakeFundMetadataRepository(
        metadataByIsin = listOf("SE_SALJ_1" to 5, "SE_KOP_1" to 3, "SE_SALJ_2" to 6, "SE_KOP_2" to 4)
            .associate { (isin, risk) -> isin to meta(isin, risk) } +
            // Ett innehav vars senaste jämförelse (ANA-9) visar ett billigare alternativ.
            mapOf(
                "SE_DYR" to meta("SE_DYR", 4, fee = 1.4, shown = listOf("SE_BILLIG")),
                "SE_BILLIG" to meta("SE_BILLIG", 4, fee = 0.4)
            )
    )

    private fun meta(isin: String, risk: Int, fee: Double = 0.5, shown: List<String> = emptyList()) = FundMetadata(
        isin = isin, name = isin, orderbookId = isin, totalFee = fee, managementFee = fee,
        category = null, fundType = null, companyName = null, risk = risk, indexFund = false,
        startDateEpochDay = null, minimumBuy = null, tags = emptyList(), shownAlternativeIsins = shown
    )

    /** Ett inspelat avgiftsbyte (ANA-9) SE_DYR → SE_BILLIG, [daysAgo] dagar gammalt. */
    private fun feeRecord(id: Long, followed: Boolean? = null, daysAgo: Long = 0) = SuggestionRecord(
        id = id, suggestedAtEpochDay = LocalDate.now().minusDays(daysAgo).toEpochDay(), planIndex = 0,
        sellIsin = "SE_DYR", buyIsin = "SE_BILLIG", sellNavAtSuggestion = 100.0, buyNavAtSuggestion = 50.0,
        switchValueKr = 10_000.0, followed = followed, batchEpochMillis = 2_000, kind = SuggestionKind.FEE
    )

    private fun record(id: Long, planIndex: Int, followed: Boolean? = null) = SuggestionRecord(
        id = id, suggestedAtEpochDay = LocalDate.now().toEpochDay(), planIndex = planIndex,
        sellIsin = "SE_SALJ_${planIndex + 1}", buyIsin = "SE_KOP_${planIndex + 1}",
        sellNavAtSuggestion = 100.0, buyNavAtSuggestion = 50.0, switchValueKr = 1_000.0,
        followed = followed, batchEpochMillis = 1_000
    )

    /** Läser källan när [until] är uppfyllt — som standard när planen (synlig eller avstådd) har kommit fram. */
    private suspend fun TestScope.decisions(
        emptiedAt: Long? = null,
        target: TargetPortfolio? = null,
        /** Målet tas bort igen innan källan läses – som "Ta bort" i Ändra andelar. */
        removeTarget: Boolean = false,
        /** Reglaget Bytesförslag mot riskprofilen (SET-14) – på i testerna av planen, av som förval i appen. */
        planEnabled: Boolean = true,
        /** Dagen säljrådet mot målet hoppades över (ANA-17) – sätts efter målet, som nollställer den. */
        rebalanceDismissedAt: Long? = null,
        until: (PendingDecisions) -> Boolean = { it.switchPlan.size + it.dismissedSuggestions.size == 2 }
    ): PendingDecisions {
        val preferences = testPreferencesRepository(dispatcher, tempFolder, "pending_${System.nanoTime()}")
        preferences.setAccountType(AccountType.ISK_KF)
        if (planEnabled) preferences.setSwitchPlanEnabled(true)
        emptiedAt?.let { preferences.setSwitchPlanEmptiedAt(it) }
        target?.let { preferences.setTargetPortfolio(it) }
        if (removeTarget) preferences.clearTargetPortfolio()
        rebalanceDismissedAt?.let { preferences.setRebalanceDismissedAtEpochDay(it) }
        val source = PendingDecisionsSource(
            preferences,
            records,
            watches,
            FakeCachedPriceRepository(),
            metadata,
            DismissedPlanSource(records, dismissals, preferences, metadata),
            InProgressSwitches(watches, records, preferences),
            testTargetPortfolioSource(
                preferences,
                FakeTransactionRepository(MutableStateFlow(TestTargetPortfolio.funds), MutableStateFlow(TestTargetPortfolio.transactions())),
                FakeCachedPriceRepository(MutableStateFlow(TestTargetPortfolio.prices()))
            )
        )
        return source.observe().first(until)
    }

    /** Planen (två rader, den andra avstådd), ett billigare alternativ och ett sålt byte ur planens första rad. */
    private suspend fun seedPlanFeeDismissedAndSold() {
        records.records.value = listOf(record(1, 0), record(2, 1), feeRecord(3))
        dismissals.dismiss("SE_SALJ_2", "SE_KOP_2", SuggestionKind.RISK_PLAN, LocalDate.now())
        watches.start(
            SwitchWatch(sellIsin = "SE_SALJ_1", sellFundName = "Såld", soldAtEpochDay = LocalDate.now().toEpochDay(), sellTransactionId = 5, sourceRecordId = 1)
        )
    }

    @Test
    fun `utan malportfolj finns inget rad mot malet`() = runTest(dispatcher) {
        records.records.value = listOf(record(1, 0), record(2, 1))

        assertNull(decisions().targetAdvice)
    }

    @Test
    fun `utan malportfolj och med bytesforslagen av ar radet att satta en, planen syns inte men resten star kvar`() = runTest(dispatcher) {
        // Issue #352 A+B: planen (även den avstådda) försvinner; det billigare alternativet och det sålda bytet står kvar.
        seedPlanFeeDismissedAndSold()

        val decisions = decisions(planEnabled = false) { it.targetAdvice != null && it.openWatches.isNotEmpty() && it.cheaperAlternatives.isNotEmpty() }

        assertEquals(TargetAdvice(noTarget = true), decisions.targetAdvice)
        assertTrue(decisions.switchPlan.isEmpty())
        assertTrue(decisions.dismissedSuggestions.isEmpty())
        assertEquals(listOf("SE_BILLIG"), decisions.cheaperAlternatives.map { it.suggestion.buyIsin })
        assertEquals(setOf(SwitchRowState.SOLD, SwitchRowState.FEE), decisions.switches.active.map { it.state }.toSet())
        // Rådet att sätta ett mål räknas inte – bara det sålda bytet och det billigare alternativet.
        assertEquals(2, decisions.count)
    }

    @Test
    fun `varken riskprofil eller malportfolj ger radet att satta en malportfolj`() = runTest(dispatcher) {
        // Issue #352, "kan gå sönder" 5: inget inspelat, ingen profil – rådet ändå.
        val decisions = decisions(planEnabled = false) { it.targetAdvice != null }

        assertTrue(decisions.targetAdvice!!.noTarget)
        assertEquals(0, decisions.count)
    }

    @Test
    fun `med en malportfolj toms forslagen och radet raknas inte men en oppen bevakning star kvar`() = runTest(dispatcher) {
        // SET-12, NAV-9 (fråga 1 = a): planen, ett billigare alternativ och ett avstått byte – och ett sålt byte.
        seedPlanFeeDismissedAndSold()

        // Fixturen ligger utanför bandet (75,2 % mot 70 %): säljrådet är överhoppat här, så att bara rådet om nästa insättning prövas.
        val today = LocalDate.now().toEpochDay()
        val decisions = decisions(target = TestTargetPortfolio.target, rebalanceDismissedAt = today) {
            it.targetAdvice?.rebalance != null && it.openWatches.isNotEmpty()
        }

        assertTrue(decisions.switchPlan.isEmpty())
        assertTrue(decisions.dismissedSuggestions.isEmpty())
        assertTrue(decisions.cheaperAlternatives.isEmpty())
        assertTrue(decisions.dismissedCheaperAlternatives.isEmpty())
        assertEquals(listOf(SwitchRowState.SOLD), decisions.switches.active.map { it.state })
        assertTrue(decisions.switches.closed.none { it.state == SwitchRowState.DISMISSED })
        // Bara det sålda bytet väntar – rådet mot målet är inget beslut och syns inte i märket, det överhoppade säljrådet inte heller.
        assertEquals(1, decisions.count)
        assertEquals("Tillväxtmarknader Index", decisions.targetAdvice!!.nextFundName)
        assertEquals(today + 30, decisions.targetAdvice!!.rebalance!!.dismissedUntilEpochDay)
    }

    @Test
    fun `saljradet utanfor bandet raknas som ett beslut och kommer tillbaka efter 30 dagar`() = runTest(dispatcher) {
        // ANA-17: Nordisk Global Index 75,2 % (band 65–75 %) och Tillväxtmarknader Index 10,8 % (band 11,25–18,75 %).
        val waiting = decisions(target = TestTargetPortfolio.target) { it.targetAdvice?.rebalance != null }
        assertTrue(waiting.targetAdvice!!.rebalanceWaiting)
        assertEquals(listOf("Tillväxtmarknader Index", "Nordisk Global Index"), waiting.targetAdvice!!.rebalance!!.outOfBand.map { it.fundName })
        assertEquals(1, waiting.count)

        // Överhoppat för 30 dagar sedan: gäller inte längre.
        val back = decisions(target = TestTargetPortfolio.target, rebalanceDismissedAt = LocalDate.now().minusDays(30).toEpochDay()) {
            it.targetAdvice?.rebalance != null
        }
        assertTrue(back.targetAdvice!!.rebalanceWaiting)
        assertEquals(1, back.count)
    }

    @Test
    fun `en plan inspelad fore malet kommer inte tillbaka nar malet tas bort`() = runTest(dispatcher) {
        // SET-12: med ett mål räknas ingen plan, så körningen ovan fryser. Tas målet bort visas den inte –
        // förslagen kommer tillbaka först med nästa omräkning.
        records.records.value = listOf(record(1, 0), record(2, 1))

        val decisions = decisions(target = TestTargetPortfolio.target, removeTarget = true) { true }

        assertNull(decisions.targetAdvice)
        assertTrue(decisions.switchPlan.isEmpty())
        assertEquals(0, decisions.count)
    }

    @Test
    fun `ett avstatt forslag saknas i planen och raknas inte`() = runTest(dispatcher) {
        records.records.value = listOf(record(1, 0), record(2, 1))
        dismissals.dismiss("SE_SALJ_1", "SE_KOP_1", SuggestionKind.RISK_PLAN, LocalDate.now())

        val decisions = decisions()

        assertEquals(listOf(2L), decisions.switchPlan.map { it.recordId })
        assertEquals(listOf(1L), decisions.dismissedSuggestions.map { it.recordId })
        assertEquals(1, (decisions.openSwitchCount + decisions.openCheaperAlternativeCount))
        assertEquals(1, decisions.count)
    }

    @Test
    fun `ett avstatt par som inte langre ar i planen kan fortfarande angras`() = runTest(dispatcher) {
        // Omräkningen tar avstådda par ur planen (HEM-8/HEM-14) — raden att ångra kommer ur den
        // senaste inspelningen per par, inte ur den visade planen.
        records.records.value = listOf(
            record(1, 0).copy(suggestedAtEpochDay = LocalDate.now().minusDays(1).toEpochDay(), batchEpochMillis = 500),
            record(2, 1).copy(suggestedAtEpochDay = LocalDate.now().minusDays(1).toEpochDay(), batchEpochMillis = 500),
            // Dagens plan: bara byte 2 kvar, nu som steg 1.
            record(3, 0).copy(sellIsin = "SE_SALJ_2", buyIsin = "SE_KOP_2")
        )
        dismissals.dismiss("SE_SALJ_1", "SE_KOP_1", SuggestionKind.RISK_PLAN, LocalDate.now())

        val decisions = decisions { it.switchPlan.size + it.dismissedSuggestions.size == 2 }

        assertEquals(listOf(3L), decisions.switchPlan.map { it.recordId })
        assertEquals(listOf(1L), decisions.dismissedSuggestions.map { it.recordId })
        assertEquals(1, decisions.count)
    }

    @Test
    fun `en planrad vars forslag har en oppen bevakning ar pagaende`() = runTest(dispatcher) {
        records.records.value = listOf(record(1, 0), record(2, 1))
        watches.start(
            SwitchWatch(sellIsin = "SE_SALJ_1", sellFundName = "Såld", soldAtEpochDay = LocalDate.now().toEpochDay(), sellTransactionId = 5, sourceRecordId = 1)
        )

        val decisions = decisions { it.switchPlan.size == 2 && it.openWatches.isNotEmpty() }

        assertEquals(listOf(true, false), decisions.switchPlan.map { it.inProgress })
        assertEquals(setOf("SE_SALJ_1"), decisions.watchedSellIsins)
    }

    @Test
    fun `en bevakning ur gardagens inspelning av samma par markerar dagens rad`() = runTest(dispatcher) {
        // Planen spelas in på nytt varje dag med nya id:n — bytet är detsamma, så raden är pågående.
        records.records.value = listOf(
            record(9, 0).copy(suggestedAtEpochDay = LocalDate.now().minusDays(1).toEpochDay(), batchEpochMillis = 500),
            record(1, 0),
            record(2, 1)
        )
        watches.start(
            SwitchWatch(sellIsin = "SE_SALJ_1", sellFundName = "Såld", soldAtEpochDay = LocalDate.now().toEpochDay(), sellTransactionId = 5, sourceRecordId = 9)
        )

        val decisions = decisions { it.switchPlan.size == 2 && it.openWatches.isNotEmpty() }

        assertEquals(listOf(true, false), decisions.switchPlan.map { it.inProgress })
    }

    @Test
    fun `en utgangen bevakning markerar inte planraden`() = runTest(dispatcher) {
        // Öppen men äldre än bevakningstiden: Beslut visar den inte, så raden är inte "sålt" heller.
        records.records.value = listOf(record(1, 0), record(2, 1))
        watches.start(
            SwitchWatch(
                sellIsin = "SE_SALJ_1",
                sellFundName = "Såld",
                sellTransactionId = 5,
                sourceRecordId = 1,
                soldAtEpochDay = LocalDate.now().minusDays(SwitchWatchCalc.DEFAULT_WATCH_TTL_DAYS + 1).toEpochDay()
            )
        )

        val decisions = decisions { it.switchPlan.size == 2 && it.watchedSellIsins.isNotEmpty() }

        assertEquals(listOf(false, false), decisions.switchPlan.map { it.inProgress })
        assertTrue(decisions.openWatches.isEmpty())
    }

    @Test
    fun `en fristaende bevakning av saljfonden markerar inte planraden`() = runTest(dispatcher) {
        // Ett annat sälj i samma fond (SLD-5) kan inte kvittera förslaget — raden ska gå att koppla.
        records.records.value = listOf(record(1, 0), record(2, 1))
        watches.start(SwitchWatch(sellIsin = "SE_SALJ_1", sellFundName = "Såld", soldAtEpochDay = LocalDate.now().toEpochDay(), sellTransactionId = 5))

        val decisions = decisions { it.switchPlan.size == 2 && it.openWatches.isNotEmpty() }

        assertEquals(listOf(false, false), decisions.switchPlan.map { it.inProgress })
        assertEquals(setOf("SE_SALJ_1"), decisions.watchedSellIsins)
    }

    @Test
    fun `en inspelad plan som ar aldre an senaste tomma omrakning visas inte`() = runTest(dispatcher) {
        // Bytet är gjort: omräkningen gav tom plan och satte markören — "Sälj X" får inte stå kvar.
        records.records.value = listOf(record(1, 0).copy(batchEpochMillis = 1_000), record(2, 1).copy(batchEpochMillis = 1_000))

        val decisions = decisions(emptiedAt = 2_000) { !it.isEmpty || it.switchPlan.isEmpty() }

        assertTrue(decisions.switchPlan.isEmpty())
        assertEquals(0, decisions.count)
    }

    @Test
    fun `ett utganget avstaende pa dag 31 raknas igen`() = runTest(dispatcher) {
        records.records.value = listOf(record(1, 0), record(2, 1))
        dismissals.dismiss("SE_SALJ_1", "SE_KOP_1", SuggestionKind.RISK_PLAN, LocalDate.now().minusDays(SuggestionDismissals.TTL_DAYS + 1))

        val decisions = decisions()

        assertEquals(listOf(1L, 2L), decisions.switchPlan.map { it.recordId })
        assertTrue(decisions.dismissedSuggestions.isEmpty())
        assertEquals(2, (decisions.openSwitchCount + decisions.openCheaperAlternativeCount))
        assertEquals(2, decisions.count)
    }

    @Test
    fun `ett genomfort forslag behandlas aldrig som avstatt`() = runTest(dispatcher) {
        records.records.value = listOf(record(1, 0, followed = true), record(2, 1))
        dismissals.dismiss("SE_SALJ_1", "SE_KOP_1", SuggestionKind.RISK_PLAN, LocalDate.now())

        val decisions = decisions()

        assertEquals(listOf(1L, 2L), decisions.switchPlan.map { it.recordId })
        assertTrue(decisions.switchPlan.first().followed)
        assertTrue(decisions.dismissedSuggestions.isEmpty())
        // Det genomförda är redan beslutat (SET-5) — bara det andra är öppet.
        assertEquals(1, (decisions.openSwitchCount + decisions.openCheaperAlternativeCount))
        assertEquals(1, decisions.count)
    }

    // --- Billigare alternativ (ANA-9) ur de inspelade avgiftsbytena ---

    @Test
    fun `ett oppet billigare alternativ visas och raknas`() = runTest(dispatcher) {
        records.records.value = listOf(record(1, 0), record(2, 1), feeRecord(10))

        val decisions = decisions()

        val alternative = decisions.cheaperAlternatives.single()
        assertEquals(10L, alternative.suggestion.recordId)
        assertEquals(SuggestionKind.FEE, alternative.suggestion.kind)
        assertEquals(100.0, alternative.annualSavingsKr!!, 1e-6)
        // Planens byten och avgiftsbytet blandas aldrig: planen har sina två byten, inget mer.
        assertEquals(listOf(1L, 2L), decisions.switchPlan.map { it.recordId })
        assertEquals(2, decisions.openSwitchCount)
        assertEquals(1, decisions.openCheaperAlternativeCount)
        assertEquals(3, (decisions.openSwitchCount + decisions.openCheaperAlternativeCount))
        assertEquals(3, decisions.count)
    }

    @Test
    fun `ett genomfort billigare alternativ visas men raknas inte`() = runTest(dispatcher) {
        records.records.value = listOf(record(1, 0), record(2, 1), feeRecord(10, followed = true))
        dismissals.dismiss("SE_DYR", "SE_BILLIG", SuggestionKind.FEE, LocalDate.now())

        val decisions = decisions()

        // Kvitteringen är det starkare beskedet — även ett avstått par visas då som genomfört.
        assertTrue(decisions.cheaperAlternatives.single().suggestion.followed)
        assertTrue(decisions.dismissedCheaperAlternatives.isEmpty())
        assertEquals(0, decisions.openCheaperAlternativeCount)
        assertEquals(2, decisions.count)
    }

    @Test
    fun `ett avstatt billigare alternativ ligger bland de avstadda och raknas inte`() = runTest(dispatcher) {
        records.records.value = listOf(record(1, 0), record(2, 1), feeRecord(10))
        dismissals.dismiss("SE_DYR", "SE_BILLIG", SuggestionKind.FEE, LocalDate.now())

        val decisions = decisions()

        assertTrue(decisions.cheaperAlternatives.isEmpty())
        assertEquals(listOf(10L), decisions.dismissedCheaperAlternatives.map { it.suggestion.recordId })
        assertEquals(1, decisions.switches.closed.count { it.state == SwitchRowState.DISMISSED })
        // Avståendet gäller sorten: planens byten påverkas inte.
        assertEquals(2, decisions.switchPlan.size)
        assertEquals(2, decisions.count)
    }

    @Test
    fun `ett billigare alternativ som inte spelats in pa TTL_DAYS visas inte`() = runTest(dispatcher) {
        records.records.value = listOf(record(1, 0), record(2, 1), feeRecord(10, daysAgo = CheaperAlternatives.TTL_DAYS + 2))

        val decisions = decisions()

        assertTrue(decisions.cheaperAlternatives.isEmpty())
        assertTrue(decisions.dismissedCheaperAlternatives.isEmpty())
        assertEquals(2, decisions.count)
    }

    @Test
    fun `billigare alternativ visas utan bytesplan och raknas i det tomma laget`() = runTest(dispatcher) {
        records.records.value = listOf(feeRecord(10))

        val decisions = decisions { it.cheaperAlternatives.isNotEmpty() }

        assertTrue(decisions.switchPlan.isEmpty())
        assertEquals(1, decisions.count)
        assertTrue(!decisions.isEmpty)
    }
}
