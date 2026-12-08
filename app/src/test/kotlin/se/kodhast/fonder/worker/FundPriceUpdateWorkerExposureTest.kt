package se.kodhast.fonder.worker

import android.util.Log
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeFundExposureRepository
import se.kodhast.fonder.data.repository.FakeFundMetadataRepository
import se.kodhast.fonder.data.repository.FakeSuggestionDismissalRepository
import se.kodhast.fonder.data.repository.FakeSuggestionRecordRepository
import se.kodhast.fonder.data.repository.FakeSwitchWatchRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.domain.model.FundPrice
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType
import se.kodhast.fonder.testing.testPreferences

/**
 * Innehavsdatan i workern (issue #307): bara ägda fonder, störst värde först, med körningens budget
 * ([FundPriceUpdateWorker.MAX_EXPOSURE_FETCHES_PER_RUN]) – och bara när backstopen bett om det och
 * kursuppdateringen lyckades.
 */
class FundPriceUpdateWorkerExposureTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val today = LocalDate.of(2026, 12, 2)

    private val liten = Fund(fundId = "SHB1", name = "Testfond Liten", isin = "SE0000000011")
    private val stor = Fund(fundId = "SHB2", name = "Testfond Stor", isin = "SE0000000012")
    private val utanKurs = Fund(fundId = "SHB3", name = "Testfond utan kurs", isin = "SE0000000013")
    private val sald = Fund(fundId = "SHB4", name = "Testfond Såld", isin = "SE0000000014")
    private val bevakad = Fund(fundId = "SHB5", name = "Testfond bara bevakad", isin = "SE0000000015")
    private val utanIsin = Fund(fundId = "SHB6", name = "Testfond utan ISIN")

    private val transactions = FakeTransactionRepository().apply {
        funds.value = listOf(liten, stor, utanKurs, sald, bevakad, utanIsin)
        transactions.value = listOf(
            buy(1, liten, shares = 10.0),
            buy(2, stor, shares = 100.0),
            buy(3, utanKurs, shares = 5.0),
            buy(4, sald, shares = 7.0),
            Transaction(id = 5, fundId = sald.fundId, type = TransactionType.SALJ, epochDay = 20_100, shares = 7.0, pricePerShare = 110.0),
            buy(6, utanIsin, shares = 3.0)
        )
    }

    private val prices = FakeCachedPriceRepository().apply {
        latestPrices.value = listOf(liten, stor, sald, utanIsin).associate { it.fundId to FundPrice(it.fundId, 20_400, 100.0, "SEK") }
    }

    private val exposures = FakeFundExposureRepository()

    @Before
    fun mockLog() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @After
    fun unmockLog() = unmockkStatic(Log::class)

    private fun buy(id: Long, fund: Fund, shares: Double) = Transaction(id = id, fundId = fund.fundId, type = TransactionType.KOP, epochDay = 20_000, shares = shares, pricePerShare = 100.0)

    @Test
    fun `bara agda fonder med ISIN, storst varde forst, utan kurs sist - med korningens budget`() = runTest {
        val attempted = FundPriceUpdateWorker.scanExposures(transactions, prices, exposures, today)

        val call = exposures.refreshCalls.single()
        assertEquals(listOf(stor, liten, utanKurs), call.funds)
        assertEquals(FundPriceUpdateWorker.MAX_EXPOSURE_FETCHES_PER_RUN, call.limit)
        assertEquals(today, call.today)
        assertEquals(3, attempted)
    }

    @Test
    fun `utan innehav fragas kallan inte alls`() = runTest {
        transactions.transactions.value = emptyList()

        assertEquals(0, FundPriceUpdateWorker.scanExposures(transactions, prices, exposures, today))
        assertTrue(exposures.refreshCalls.isEmpty())
    }

    @Test
    fun `runScans fyller pa innehavsdatan bara med nyckeln och efter en lyckad kursuppdatering`() = runTest {
        runScans(refreshSucceeded = true, scanExposures = false)
        assertTrue("utan nyckeln (launch-gaten, knappen) hämtas inget", exposures.refreshCalls.isEmpty())

        runScans(refreshSucceeded = false, scanExposures = true)
        assertTrue("en misslyckad kursuppdatering hoppar över skanningarna", exposures.refreshCalls.isEmpty())

        runScans(refreshSucceeded = true, scanExposures = true)
        assertEquals(1, exposures.refreshCalls.size)
    }

    @Test
    fun `innehavsdatan hamtas sist, efter notisen, och ett fel i den faller inte korningen`() = runTest {
        val order = mutableListOf<String>()
        val failing = object : FakeFundExposureRepository() {
            override suspend fun refreshIfStale(funds: List<Fund>, limit: Int, today: LocalDate): Int {
                order += "innehav"
                throw IllegalStateException("databasen är låst")
            }
        }
        val preferences = preferences().apply { setNotificationsEnabled(true) }

        runScans(
            refreshSucceeded = true,
            scanExposures = true,
            scanSwitchPlan = true,
            repository = failing,
            preferencesRepository = preferences,
            decisionNotice = DecisionNoticeHooks(
                pendingDecisions = { error("canPost svarar nej, läget läses inte") },
                canPost = {
                    order += "notis"
                    false
                },
                post = { true }
            )
        )

        assertEquals(listOf("notis", "innehav"), order)
        // Felet sväljs inte tyst: en allmän varning, utan fonduppgifter.
        verify(exactly = 1) { Log.w("FundPriceUpdateWorker", "Innehavsdatan kunde inte fyllas på – försöker nästa körning") }
    }

    private fun preferences() = testPreferences(PreferenceDataStoreFactory.create { tempFolder.newFile("exposure_${System.nanoTime()}.preferences_pb") })

    private suspend fun runScans(
        refreshSucceeded: Boolean,
        scanExposures: Boolean,
        scanSwitchPlan: Boolean = false,
        repository: FakeFundExposureRepository = exposures,
        preferencesRepository: PreferencesRepository = preferences(),
        decisionNotice: DecisionNoticeHooks? = null
    ) = FundPriceUpdateWorker.runScans(
        refreshSucceeded = refreshSucceeded,
        scanComparisons = false,
        scanSwitchPlan = scanSwitchPlan,
        scanExposures = scanExposures,
        transactionRepository = transactions,
        fundPriceRepository = prices,
        fundMetadataRepository = FakeFundMetadataRepository(),
        preferencesRepository = preferencesRepository,
        suggestionRecordRepository = FakeSuggestionRecordRepository(),
        switchWatchRepository = FakeSwitchWatchRepository(),
        suggestionDismissalRepository = FakeSuggestionDismissalRepository(),
        fundExposureRepository = repository,
        decisionNotice = decisionNotice
    )
}
