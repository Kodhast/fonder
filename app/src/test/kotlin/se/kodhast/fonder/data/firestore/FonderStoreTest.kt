package se.kodhast.fonder.data.firestore

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import se.kodhast.db.data.DataError
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.SwitchWatch
import se.kodhast.fonder.domain.model.SwitchWatchCandidate
import se.kodhast.fonder.testing.SilentAndroidLog
import se.kodhast.fonder.testing.TestFonderData

/** [SharedCollection] och [FonderStore] (ADR-002, #341 steg C): den delade lyssnaren, inloggningen och fel. */
class FonderStoreTest {

    @get:Rule
    val log = SilentAndroidLog()

    private val dispatcher = StandardTestDispatcher()

    /** Lyssnarna på testets dispatcher, så att tiden (lyssnarens nya försök, väntan på en skrivning) kan mätas. */
    private fun TestScope.data() = TestFonderData(appScope = CoroutineScope(dispatcher + SupervisorJob()))

    private val fundA = Fund(fundId = "SE0000000001", name = "Fond A")
    private val fundB = Fund(fundId = "SE0000000002", name = "Fond B")

    @Test
    fun utloggad_visas_ingen_lista_och_en_skrivning_nekas() = runTest(dispatcher) {
        val data = data()
        data.userScope.uid.value = null
        val seen = mutableListOf<List<Fund>>()
        val job = data.store.funds.values.launchIn(this)
        launch { data.store.funds.values.toList(seen) }.also {
            runCurrent()
            it.cancelAndJoin()
        }
        job.cancelAndJoin()

        assertTrue(seen.isEmpty())
        try {
            data.store.funds.all()
            fail("utloggad ska inte kunna läsa inför en skrivning")
        } catch (expected: DataError) {
            assertEquals(DataError.NotSignedIn, expected)
        }
    }

    @Test
    fun en_ny_anvandare_ser_aldrig_den_forras_lista() = runTest(dispatcher) {
        val data = data()
        data.store.funds.upsert(fundA)
        val seen = mutableListOf<List<Fund>>()
        val job = launch { data.store.funds.values.toList(seen) }
        runCurrent()

        data.userScope.uid.value = "uid-annan"
        data.userScope.setVersion(FonderDb.SCHEMA.currentVersion)
        runCurrent()
        data.store.funds.upsert(fundB)
        runCurrent()
        job.cancelAndJoin()

        assertEquals(listOf(listOf(fundA), emptyList(), listOf(fundB)), seen)
    }

    @Test
    fun en_lyssnare_per_samling_hur_manga_som_an_lyssnar() = runTest(dispatcher) {
        val data = data()
        data.store.funds.upsert(fundA)
        data.store.funds.upsert(fundB)
        // Den delade lyssnaren står kvar en stund efter sista läsaren (flikbyte, rotation).
        val readsBefore = data.collections.store.reads.get()

        val jobs = List(3) { data.store.funds.values.launchIn(this) }
        runCurrent()
        repeat(3) { data.store.funds.all() }
        jobs.forEach { it.cancelAndJoin() }

        assertEquals(readsBefore, data.collections.store.reads.get())
    }

    @Test
    fun en_skrivning_vantar_inte_pa_falt_som_inte_lagras() = runTest(dispatcher) {
        // En kandidats Room-id lagras inte – jämförelsen får inte tro att skrivningen aldrig syns och vänta ut tidsgränsen.
        val data = data()
        val watch = SwitchWatch(
            id = 7,
            sellIsin = "SE0000000001",
            sellFundName = "Fond A",
            soldAtEpochDay = 20_000,
            candidates = listOf(SwitchWatchCandidate(id = 99, watchId = 3, isin = "SE0000000002", name = "Fond B"))
        )

        data.store.switchWatches.upsert(watch)

        assertEquals(0L, currentTime)
    }

    @Test
    fun en_stangd_lyssnare_visar_senaste_listan_nekar_skrivningar_och_kommer_tillbaka() = runTest(dispatcher) {
        val data = data()
        data.store.funds.upsert(fundA)
        val seen = mutableListOf<List<Fund>>()
        val job = launch { data.store.funds.values.toList(seen) }
        runCurrent()

        data.tripBrake()
        runCurrent()
        // Skärmarna ser listan de hade; en läsning inför en skrivning får felet i stället för en gammal lista.
        assertEquals(listOf(fundA), data.store.funds.values.first())
        try {
            data.store.funds.all()
            fail("en läsning inför en skrivning ska få felet")
        } catch (expected: DataError) {
            assertEquals(DataError.TooManyCalls, expected)
        }

        // Öppnas spärren igen (banderollen) prövar lyssnaren igen inom en minut.
        data.brake.reset()
        data.collections.store.set("users/uid-test/${FonderDb.FUNDS.name}", fundB.fundId, FundCodec.encode(FundCodec.keyed(fundB)), merge = false)
        advanceTimeBy(61_000)
        runCurrent()
        job.cancelAndJoin()

        assertEquals(setOf(fundA, fundB), seen.last().toSet())
        assertEquals(setOf(fundA, fundB), data.store.funds.all().map { it.value }.toSet())
    }
}
