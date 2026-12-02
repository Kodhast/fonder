package se.kodhast.fonder.ui.malportfolj

import app.cash.turbine.test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.usecase.NewMoneyCalc
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.awaitItemSkipping
import se.kodhast.fonder.testing.testPreferencesRepository
import se.kodhast.fonder.testing.testTargetPortfolioSource
import se.kodhast.ui.common.DetailUiState

/** Målportfölj (SET-11, HEM-18): mål mot nuläge, tomt läge, borttagen fond, saknad kurs och innehav utanför målet. */
@OptIn(ExperimentalCoroutinesApi::class)
class MalportfoljViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var preferences: PreferencesRepository
    private val transactions = FakeTransactionRepository(
        funds = MutableStateFlow(TestTargetPortfolio.funds + TestTargetPortfolio.outside),
        transactions = MutableStateFlow(TestTargetPortfolio.transactions(withOutside = true))
    )
    private val prices = FakeCachedPriceRepository(MutableStateFlow(TestTargetPortfolio.prices()))

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        preferences = testPreferencesRepository(dispatcher, tempFolder, "malportfolj")
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = MalportfoljViewModel(testTargetPortfolioSource(preferences, transactions, prices))

    private fun MalportfoljUiState.content(): TargetPortfolioView? = (view as? DetailUiState.Content)?.value

    @Test
    fun `utan mal visas tomt lage`() = runTest(dispatcher) {
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content() == null }.content()!!
            assertFalse(view.hasTarget)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `mal mot nulage per fond och innehav utanfor malet`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!
            val rows = (view.status as NewMoneyCalc.Status).rows

            assertEquals(listOf(0.752, 0.140, 0.108), rows.map { Math.round(it.currentWeight!! * 1000) / 1000.0 })
            assertEquals(listOf(10_580L, -2_090L, -8_490L), rows.map { Math.round(it.deviationKr) })
            assertEquals(listOf("Svensk Räntefond"), view.snapshot.outside.map { it.fund.name })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `en fond som inte langre finns raknas inte`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("NGI", 0.7), TargetWeight("BORTA", 0.3))))
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!

            assertEquals(listOf("BORTA"), view.snapshot.removedFundIds)
            assertEquals(listOf("NGI"), (view.status as NewMoneyCalc.Status).rows.map { it.fundId })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `saknad kurs sags ut i stallet for att raknas som noll`() = runTest(dispatcher) {
        prices.latestPrices.value = TestTargetPortfolio.prices(without = setOf("NGI"))
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!

            assertEquals(NewMoneyCalc.MissingPrice(listOf("NGI")), view.status)
            assertTrue(view.hasTarget)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
