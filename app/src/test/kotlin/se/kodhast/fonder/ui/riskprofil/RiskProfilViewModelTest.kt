package se.kodhast.fonder.ui.riskprofil

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import app.cash.turbine.Event
import app.cash.turbine.test
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.common.DataError
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.firestore.AppSettings
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FundMetadataRepository
import se.kodhast.fonder.domain.model.DownturnReaction
import se.kodhast.fonder.domain.model.FundFilterVocabulary
import se.kodhast.fonder.domain.model.FundMetadata
import se.kodhast.fonder.domain.model.FundScreenQuery
import se.kodhast.fonder.domain.model.PrimaryGoal
import se.kodhast.fonder.domain.model.RiskProfile
import se.kodhast.fonder.domain.model.RiskProfileAnswers
import se.kodhast.fonder.domain.model.TimeHorizon
import se.kodhast.fonder.domain.usecase.FeeComparisonCalc
import se.kodhast.fonder.domain.usecase.RiskProfileCalc
import se.kodhast.fonder.domain.usecase.SwitchPlanCalc
import se.kodhast.fonder.testing.SilentAndroidLog
import se.kodhast.fonder.testing.TestFonderData
import se.kodhast.fonder.testing.awaitItemSkipping
import se.kodhast.fonder.testing.testPreferences
import se.kodhast.fonder.worker.FakeFundPriceRefreshScheduler

@OptIn(ExperimentalCoroutinesApi::class)
class RiskProfilViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val log = SilentAndroidLog()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var preferencesRepository: PreferencesRepository

    /** Räknar bl.a. begärda omräkningar av bytesplanen (HEM-8, issue #88). */
    private val fakeScheduler = FakeFundPriceRefreshScheduler()

    private val fakeFundMetadataRepo = FakeFundMetadataRepository().apply { riskLevels = listOf(1, 2, 3, 4, 5, 6) }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatcher + SupervisorJob()),
            produceFile = { tempFolder.newFile("riskprofil_test.preferences_pb") }
        )
        preferencesRepository = testPreferences(dataStore)
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(preferences: PreferencesRepository = preferencesRepository) = RiskProfilViewModel(preferences, fakeFundMetadataRepo, fakeScheduler)

    @Test
    fun `initialt tillstand har ingen egen andring och en tom enkat`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() }
            assertNull(state.horizon)
            assertNull(state.suggestedAllocation)
            assertFalse(state.hasManualEdit)
            assertFalse(state.editor.canSave)
            assertTrue(state.availableLevels.all { (state.allocationText[it] ?: "") == "0" })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `forslag berknas forst nar alla tre fragor ar besvarade`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() }

            vm.onEvent(RiskProfilEvent.HorizonSelected(TimeHorizon.OVER_15_AR))
            state = awaitItem()
            assertNull(state.suggestedAllocation)

            vm.onEvent(RiskProfilEvent.ReactionSelected(DownturnReaction.KOPER_MER))
            state = awaitItem()
            assertNull(state.suggestedAllocation)

            vm.onEvent(RiskProfilEvent.GoalSelected(PrimaryGoal.MAXIMAL_TILLVAXT))
            state = awaitItem()
            assertEquals(RiskProfileCalc.Profile.OFFENSIV.allocation, state.suggestedAllocation)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett eget varde i ett falt vinner over forslaget i sin helhet`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() }

            vm.onEvent(RiskProfilEvent.HorizonSelected(TimeHorizon.OVER_15_AR))
            awaitItem()
            vm.onEvent(RiskProfilEvent.ReactionSelected(DownturnReaction.KOPER_MER))
            awaitItem()
            vm.onEvent(RiskProfilEvent.GoalSelected(PrimaryGoal.MAXIMAL_TILLVAXT))
            state = awaitItem()
            assertFalse(state.hasManualEdit)

            vm.onEvent(RiskProfilEvent.AllocationPercentChanged(4, "100"))
            state = awaitItem()
            assertTrue(state.hasManualEdit)
            assertEquals("100", state.allocationText[4])
            // Övriga nivåer var kvar på förslagets värden innan de själva rörs.
            assertEquals(RiskProfileCalc.Profile.OFFENSIV.allocation, state.suggestedAllocation)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en fordelning kan sattas direkt utan att besvara enkaten`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() }

            vm.onEvent(RiskProfilEvent.AllocationPercentChanged(3, "100"))
            state = awaitItem()
            assertEquals(mapOf(3 to 1.0), state.effectiveAllocation)
            assertTrue(state.editor.canSave)
            assertNull(state.horizon)
            cancelAndIgnoreRemainingEvents()
        }

        vm.onEvent(RiskProfilEvent.Save)
        dispatcher.scheduler.advanceUntilIdle()
        val saved = preferencesRepository.riskProfile.first()
        assertEquals(mapOf(3 to 1.0), saved?.targetAllocation)
        assertNull(saved?.answers)
    }

    @Test
    fun `en summa skild fran 100 spargar sparande`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() }

            vm.onEvent(RiskProfilEvent.AllocationPercentChanged(3, "50"))
            state = awaitItem()
            assertEquals(50, state.allocationSumPercent)
            assertFalse(state.editor.canSave)
            assertTrue(state.effectiveAllocation.isEmpty())

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `save gor ingenting nar summan inte ar 100`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() }
            vm.onEvent(RiskProfilEvent.AllocationPercentChanged(3, "50"))
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }

        vm.onEvent(RiskProfilEvent.Save)
        dispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.editor.done)
        assertNull(preferencesRepository.riskProfile.first())
    }

    /**
     * Besvarar enkäten (3–7 år, gör inget, balanserad) på en ny vy och sparar. Enkätens förslag
     * summerar redan till 100 %, så sparandet är möjligt utan att röra fördelningen.
     */
    private suspend fun answerSurveyAndSave() {
        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() }
            vm.onEvent(RiskProfilEvent.HorizonSelected(TimeHorizon.TRE_TILL_7_AR))
            awaitItem()
            vm.onEvent(RiskProfilEvent.ReactionSelected(DownturnReaction.GOR_INGET))
            awaitItem()
            vm.onEvent(RiskProfilEvent.GoalSelected(PrimaryGoal.BALANSERAD))
            assertTrue(awaitItem().editor.canSave)
            cancelAndIgnoreRemainingEvents()
        }

        vm.onEvent(RiskProfilEvent.Save)
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `save persisterar bade fordelning och svar nar enkaten ar fullstandig`() = runTest(dispatcher) {
        answerSurveyAndSave()

        val saved = preferencesRepository.riskProfile.first()
        assertEquals(RiskProfileAnswers(TimeHorizon.TRE_TILL_7_AR, DownturnReaction.GOR_INGET, PrimaryGoal.BALANSERAD), saved?.answers)
        assertEquals(RiskProfileCalc.suggest(saved!!.answers!!, fakeFundMetadataRepo.riskLevels), saved.targetAllocation)
    }

    @Test
    fun `sparat kvitteras och kommer inte tillbaka`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() }
            vm.onEvent(RiskProfilEvent.AllocationPercentChanged(3, "100"))
            state = awaitItem()
            assertTrue(state.editor.canSave)

            vm.onEvent(RiskProfilEvent.Save)
            while (!state.editor.done) state = awaitItem()

            // Skärmen har gått tillbaka och kvitterar — händelsen är borta och kommer inte igen.
            vm.events.onDoneHandled()
            assertFalse(awaitItem().editor.done)
            dispatcher.scheduler.advanceUntilIdle()
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en tidigare sparad profil forifyller enkaten och fordelningen`() = runTest(dispatcher) {
        preferencesRepository.setRiskProfile(
            RiskProfile(
                targetAllocation = mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25),
                answers = RiskProfileAnswers(TimeHorizon.OVER_15_AR, DownturnReaction.KOPER_MER, PrimaryGoal.MAXIMAL_TILLVAXT)
            )
        )

        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.allocationSumPercent != 100 }
            assertEquals(TimeHorizon.OVER_15_AR, state.horizon)
            assertEquals(mapOf(3 to 0.25, 4 to 0.5, 5 to 0.25), state.effectiveAllocation)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `tom skala fran kallan ger ingen niva och kraschar inte`() = runTest(dispatcher) {
        fakeFundMetadataRepo.riskLevels = emptyList()
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItem() // initialValue innan enkäten besvarats
            // Den sparade profilen (ingen) är läst — sedan ändras tillståndet bara av svaren nedan.
            while (state.editor.loading) state = awaitItem()
            vm.onEvent(RiskProfilEvent.HorizonSelected(TimeHorizon.TRE_TILL_7_AR))
            state = awaitItem()
            assertTrue(state.availableLevels.isEmpty())
            vm.onEvent(RiskProfilEvent.ReactionSelected(DownturnReaction.GOR_INGET))
            awaitItem()
            vm.onEvent(RiskProfilEvent.GoalSelected(PrimaryGoal.BALANSERAD))
            state = awaitItem()
            assertNull(state.suggestedAllocation)
            assertFalse(state.editor.canSave)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Omräkning av bytesplanen vid sparad profil (HEM-8, issue #88) ---

    @Test
    fun `sparad andrad malfordelning ber om en omrakning av bytesplanen`() = runTest(dispatcher) {
        answerSurveyAndSave()

        assertEquals(1, fakeScheduler.switchPlanScans)
    }

    @Test
    fun `oforandrad malfordelning kostar ingen ny skanning`() = runTest(dispatcher) {
        // En skanning kostar en källfråga plus budgeterad köpbarhetsverifiering per underviktad
        // nivå — att spara nya enkätsvar utan att ha ändrat fördelningen ska inte betala det priset.
        preferencesRepository.setRiskProfile(RiskProfile(targetAllocation = mapOf(3 to 1.0)))
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() || !it.hasManualEdit }
            vm.onEvent(RiskProfilEvent.HorizonSelected(TimeHorizon.OVER_15_AR))
            state = awaitItem()
            assertTrue(state.editor.canSave)
            cancelAndIgnoreRemainingEvents()
        }

        vm.onEvent(RiskProfilEvent.Save)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, fakeScheduler.switchPlanScans)
        assertEquals(mapOf(3 to 1.0), preferencesRepository.riskProfile.first()?.targetAllocation)
    }

    // --- Spara först när något ändrats (UI-15) ---

    @Test
    fun `en oforandrad sparad profil gar inte att spara`() = runTest(dispatcher) {
        preferencesRepository.setRiskProfile(RiskProfile(targetAllocation = mapOf(3 to 1.0)))
        val vm = viewModel()
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() || !it.hasManualEdit }
            assertTrue(state.valid)
            assertFalse(state.editor.isDirty)
            assertFalse(state.editor.canSave)

            vm.onEvent(RiskProfilEvent.AllocationPercentChanged(3, "50"))
            vm.onEvent(RiskProfilEvent.AllocationPercentChanged(4, "50"))
            while (state.allocationSumPercent != 100 || !state.editor.isDirty) state = awaitItem()
            assertTrue(state.editor.canSave)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // --- Fel vid läsning och sparning (NFR-6) ---

    @Test
    fun `en sparad profil som inte gar att lasa ger aldrig en tom enkat att spara`() = runTest(dispatcher) {
        // Firestore: lyssnaren stängs (här av spärren) innan profilen visats. Formuläret får inte visas tomt och sparbart
        // – en sparning skulle skriva över profilen. Läsfelet visas med Försök igen (NFR-6, #341 steg D).
        val data = TestFonderData()
        data.storeSettings(AppSettings(riskProfile = RiskProfile(targetAllocation = mapOf(4 to 1.0))))
        data.tripBrake()
        val vm = viewModel(data.preferences(dataStore))
        vm.uiState.test {
            var state = awaitItem()
            advanceUntilIdle()
            cancelAndConsumeRemainingEvents().filterIsInstance<Event.Item<RiskProfilUiState>>().lastOrNull()?.let { state = it.value }
            assertNotNull(state.editor.loadError)
            assertFalse(state.editor.canSave)
        }
    }

    @Test
    fun `ett sparfel sags och formularet star kvar`() = runTest(dispatcher) {
        val data = TestFonderData()
        val vm = viewModel(data.preferences(dataStore))
        vm.uiState.test {
            var state = awaitItemSkipping { it.editor.loading || it.availableLevels.isEmpty() }
            vm.onEvent(RiskProfilEvent.AllocationPercentChanged(3, "100"))
            state = awaitItem()
            assertTrue(state.editor.canSave)

            data.tripBrake()
            vm.onEvent(RiskProfilEvent.Save)
            while (state.editor.failure == null) state = awaitItem()
            assertEquals(DataError.Unknown, state.editor.failure?.cause)
            assertFalse(state.editor.done)
            assertEquals("100", state.allocationText[3])
            assertTrue(state.editor.canSave)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `ett lasfel visas och Forsok igen visar profilen nar lyssnaren kan lasa igen`() = runTest(dispatcher) {
        // Lyssnaren prövas igen efter en stund (FonderStore); på testets dispatcher så att tiden kan flyttas fram.
        val data = TestFonderData(appScope = CoroutineScope(dispatcher + SupervisorJob()))
        data.storeSettings(AppSettings(riskProfile = RiskProfile(targetAllocation = mapOf(4 to 1.0))))
        data.tripBrake()
        val vm = viewModel(data.preferences(dataStore))
        vm.uiState.test {
            var state = awaitItem()
            // NFR-6: läsfelet syns som läsfel, inte som laddning som aldrig tar slut.
            while (state.editor.loadError == null) state = awaitItem()
            data.brake.reset()
            advanceTimeBy(2.minutes)
            vm.onEvent(RiskProfilEvent.Retry)
            while (state.editor.loading || !state.hasManualEdit) state = awaitItem()
            assertEquals(mapOf(4 to 1.0), state.effectiveAllocation)
            assertFalse(state.editor.isDirty)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
