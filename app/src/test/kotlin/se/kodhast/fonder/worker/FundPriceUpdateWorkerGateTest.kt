package se.kodhast.fonder.worker

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import se.kodhast.fonder.data.migration.MigrationCounts
import se.kodhast.fonder.data.migration.MigrationState
import se.kodhast.fonder.testing.SilentAndroidLog
import se.kodhast.fonder.testing.TestFonderData
import se.kodhast.fonder.worker.FundPriceUpdateWorker.UserDataGate

/**
 * Grinden före varje körning av [FundPriceUpdateWorker] (#341 steg D): utloggad eller före flytten från Room görs
 * inget, och en körning börjar först när varje samling visat sin lista – annars ett nytt försök i stället för en
 * worker som hänger på `first()`.
 */
class FundPriceUpdateWorkerGateTest {

    @get:Rule
    val log = SilentAndroidLog()

    private val migration = MutableStateFlow<MigrationState>(MigrationState.NotNeeded)

    private suspend fun gate(data: TestFonderData) = FundPriceUpdateWorker.userDataGate(data.userScope, migration, data.store)

    @Test
    fun `inloggad, flytten onodig och datan laddad - korningen gors`() = runTest {
        assertEquals(UserDataGate.RUN, gate(TestFonderData()))
    }

    @Test
    fun `utloggad - inget att gora`() = runTest {
        val data = TestFonderData()
        data.userScope.uid.value = null

        assertEquals(UserDataGate.SKIP, gate(data))
    }

    @Test
    fun `fore eller under flytten - inget att gora`() = runTest {
        val counts = MigrationCounts(funds = 1)
        val notMoved = listOf(
            MigrationState.Needed(counts),
            MigrationState.Running(counts, 0),
            MigrationState.Failed(MigrationState.Reason.OFFLINE, counts, 0, copySaved = false),
            MigrationState.Done(counts, counts, "Fonder-kopia-2026-12-07.json")
        )
        for (state in notMoved) {
            migration.value = state
            assertEquals(state.toString(), UserDataGate.SKIP, gate(TestFonderData()))
        }
    }

    @Test
    fun `kontrollen vantas in - blir den klar kors arbetet`() = runTest {
        migration.value = MigrationState.Checking
        val result = async { gate(TestFonderData()) }
        advanceTimeBy(5_000)
        migration.value = MigrationState.NotNeeded

        assertEquals(UserDataGate.RUN, result.await())
    }

    @Test
    fun `kontrollen blir aldrig klar - nytt forsok efter tidsgransen`() = runTest {
        migration.value = MigrationState.Checking
        val result = async { gate(TestFonderData()) }
        runCurrent()

        advanceTimeBy(FundPriceUpdateWorker.USER_DATA_WAIT.inWholeMilliseconds + 1)

        assertEquals(UserDataGate.RETRY, result.await())
    }

    @Test
    fun `en lyssnare som stangts innan den visat nagot - nytt forsok i stallet for ett hang`() = runTest {
        val data = TestFonderData()
        data.tripBrake()

        assertEquals(UserDataGate.RETRY, gate(data))
    }

    @Test
    fun `samlingarna visar inget inom tidsgransen - nytt forsok`() = runTest {
        // Lyssnarna på en egen schemaläggare som aldrig körs: som en lyssnare som inte svarar.
        val data = TestFonderData(appScope = CoroutineScope(StandardTestDispatcher(TestCoroutineScheduler()) + SupervisorJob()))

        assertEquals(UserDataGate.RETRY, gate(data))
    }
}
