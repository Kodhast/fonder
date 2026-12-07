package se.kodhast.fonder.data.repository

import android.util.Log
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.room.entities.FundMetadataEntity
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.testing.testPreferences

/** Bankbytet och sparandet av en jämförelse under samma lås (SET-13, issue #308). */
class TradingPlatformSwitchTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val dao = FakeFundMetadataDao()
    private lateinit var preferences: PreferencesRepository
    private lateinit var switch: TradingPlatformSwitch

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>(), any()) } returns 0
        // Samma dispatcher som testet: DataStores skrivning går på testets klocka, inte en frikopplad tråd.
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatcher + SupervisorJob()),
            produceFile = { tempFolder.newFile("trading_platform_switch.preferences_pb") }
        )
        preferences = testPreferences(dataStore)
        switch = TradingPlatformSwitch(preferences, dao)
        dao.stored["SE_HELD"] = comparedRow()
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    @Test
    fun `ett byte tommer jamforelserna, samma bank igen sparar valet men tommer inget`() = runTest(dispatcher) {
        assertTrue(switch.switchTo(TradingPlatform.AVANZA))
        assertEquals(TradingPlatform.AVANZA, preferences.tradingPlatform.first())
        assertEquals(1, dao.clearComparisonsCount)
        assertNull(dao.stored.getValue("SE_HELD").comparisonResolvedAtEpochDay)

        assertFalse(switch.switchTo(TradingPlatform.AVANZA))
        assertEquals(1, dao.clearComparisonsCount)
    }

    @Test
    fun `null tar bort valet och tommer bara om forvalet ar en annan bank`() = runTest(dispatcher) {
        assertFalse("förvalet var redan Handelsbanken", switch.switchTo(null))
        assertEquals(0, dao.clearComparisonsCount)

        switch.switchTo(TradingPlatform.AVANZA)
        assertTrue(switch.switchTo(null))
        assertNull(preferences.tradingPlatformSetting.first())
        assertEquals(2, dao.clearComparisonsCount)
    }

    @Test
    fun `ett fel nar jamforelserna tomms faller inte bytet`() = runTest(dispatcher) {
        // Härledd cache: valet sparas ändå, felet loggas.
        dao.clearComparisonsFailure = IllegalStateException("syntetiskt fel")

        assertTrue(switch.switchTo(TradingPlatform.AVANZA))
        assertEquals(TradingPlatform.AVANZA, preferences.tradingPlatform.first())
    }

    @Test
    fun `whileStill kor inte nar banken bytts`() = runTest(dispatcher) {
        switch.switchTo(TradingPlatform.AVANZA)

        assertNull(switch.whileStill(TradingPlatform.HANDELSBANKEN) { "sparat" })
        assertEquals("sparat", switch.whileStill(TradingPlatform.AVANZA) { "sparat" })
    }

    @Test
    fun `ett byte vantar tills en pagaende sparning ar klar och tommer den sedan`() = runTest(dispatcher) {
        // Jämförelsen mot Handelsbanken har kontrollerat banken och sparar; bytet till Avanza kommer emellan.
        val saving = CompletableDeferred<Unit>()
        launch {
            switch.whileStill(TradingPlatform.HANDELSBANKEN) {
                saving.await()
                dao.upsert(comparedRow())
            }
        }
        val switched = launch { switch.switchTo(TradingPlatform.AVANZA) }
        advanceUntilIdle()

        assertEquals("bytet väntar på låset", TradingPlatform.HANDELSBANKEN, preferences.tradingPlatform.first())
        assertEquals(0, dao.clearComparisonsCount)

        saving.complete(Unit)
        advanceUntilIdle()

        assertTrue(switched.isCompleted)
        assertEquals(TradingPlatform.AVANZA, preferences.tradingPlatform.first())
        assertNull("den gamla bankens jämförelse töms av bytet", dao.stored.getValue("SE_HELD").comparisonResolvedAtEpochDay)
    }

    /** En cachad fond med en sparad jämförelse — syntetiska värden. */
    private fun comparedRow() = FundMetadataEntity(
        isin = "SE_HELD", name = "Innehavet", orderbookId = "1", totalFee = 0.8, managementFee = 0.8,
        category = null, fundType = null, companyName = null, risk = 4, indexFund = false,
        startDateEpochDay = null, minimumBuy = null, tagsJson = "[]",
        availableAtHandelsbanken = true, availabilityResolvedAtEpochDay = 20_789, fetchedAtEpochDay = 20_789,
        cheapestAlternativeIsin = "SE_CAND", cheapestAlternativeFee = 0.2,
        shownAlternativeIsinsJson = "[\"SE_CAND\"]", comparisonResolvedAtEpochDay = 20_789
    )
}
