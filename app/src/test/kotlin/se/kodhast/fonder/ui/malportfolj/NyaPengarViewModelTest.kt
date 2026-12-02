package se.kodhast.fonder.ui.malportfolj

import app.cash.turbine.test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import se.kodhast.fonder.data.repository.FakeCachedPriceRepository
import se.kodhast.fonder.data.repository.FakeTransactionRepository
import se.kodhast.fonder.domain.model.TargetPortfolio
import se.kodhast.fonder.domain.model.TargetWeight
import se.kodhast.fonder.domain.usecase.NewMoneyAmount
import se.kodhast.fonder.domain.usecase.NewMoneyCalc
import se.kodhast.fonder.testing.TestTargetPortfolio
import se.kodhast.fonder.testing.awaitItemSkipping
import se.kodhast.fonder.testing.testPreferencesRepository
import se.kodhast.fonder.testing.testTargetPortfolioSource
import se.kodhast.ui.common.DetailUiState

/**
 * Nya pengar (ANA-16): beloppet tolkas som i transaktionsformuläret, mockupens 10 000 kr fördelas som
 * golden-värdena, en saknad kurs sägs ut, utan mål visas tomt läge – och inget sparas.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NyaPengarViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var preferences: PreferencesRepository
    private val transactions = FakeTransactionRepository(
        funds = MutableStateFlow(TestTargetPortfolio.funds),
        transactions = MutableStateFlow(TestTargetPortfolio.transactions())
    )
    private val prices = FakeCachedPriceRepository(MutableStateFlow(TestTargetPortfolio.prices()))

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        preferences = testPreferencesRepository(dispatcher, tempFolder, "nya_pengar")
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = NyaPengarViewModel(testTargetPortfolioSource(preferences, transactions, prices))

    private fun NyaPengarUiState.content(): NewMoneyView? = (view as? DetailUiState.Content)?.value

    @Test
    fun `utan mal visas tomt lage`() = runTest(dispatcher) {
        viewModel().uiState.test {
            val view = awaitItemSkipping { it.content() == null }.content()!!
            assertFalse(view.hasTarget)
            assertNull(view.allocation)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `belopp med mellanslag fordelas som i mockupen och inget sparas`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.content()?.hasTarget != true }
            vm.onEvent(NyaPengarEvent.AmountChanged("10 000"))
            val view = awaitItemSkipping { it.content()?.allocation == null }.content()!!

            assertEquals(NewMoneyAmount.Parsed.Amount(10_000.0), view.amount)
            assertEquals(listOf("TMI", "NTE", "NGI"), view.buys.map { it.fundId })
            assertEquals(listOf(8_683.60, 1_316.40, 0.0), view.buys.map { it.buyKr })
            assertEquals(2L, view.buys[1].shares)
            assertEquals(TestTargetPortfolio.ETF_PRICE, view.sharePrices.getValue("NTE"), 0.0)
            assertEquals("TMI", view.furthestBelowFundId)
            assertEquals(483.60, view.allocation!!.redistributedKr, 0.001)
            cancelAndIgnoreRemainingEvents()
        }
        // Kalkylatorn räknar bara.
        assertEquals(TestTargetPortfolio.target, preferences.targetPortfolio.first())
    }

    @Test
    fun `belopp med decimalkomma tolkas`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.content()?.hasTarget != true }
            vm.onEvent(NyaPengarEvent.AmountChanged("2 500,50"))
            val view = awaitItemSkipping { it.content()?.allocation == null }.content()!!

            assertEquals(2_500.50, view.allocation!!.amountKr, 0.0)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `orimligt stort eller ogiltigt belopp raknas inte`() = runTest(dispatcher) {
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.content()?.hasTarget != true }
            vm.onEvent(NyaPengarEvent.AmountChanged("1 000 000 000"))
            var view = awaitItemSkipping { it.content()?.amount !is NewMoneyAmount.Parsed.TooLarge }.content()!!
            assertNull(view.allocation)

            vm.onEvent(NyaPengarEvent.AmountChanged("tio"))
            view = awaitItemSkipping { it.content()?.amount !is NewMoneyAmount.Parsed.Invalid }.content()!!
            assertNull(view.allocation)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `saknad kurs sags ut redan innan ett belopp skrivits`() = runTest(dispatcher) {
        prices.latestPrices.value = TestTargetPortfolio.prices(without = setOf("NTE"))
        preferences.setTargetPortfolio(TestTargetPortfolio.target)
        val vm = viewModel()
        vm.uiState.test {
            var view = awaitItemSkipping { it.content()?.hasTarget != true }.content()!!
            assertEquals(NewMoneyCalc.MissingPrice(listOf("NTE")), view.missingPrice)

            vm.onEvent(NyaPengarEvent.AmountChanged("10000"))
            view = awaitItemSkipping { it.content()?.amountText != "10000" }.content()!!
            assertEquals(NewMoneyCalc.MissingPrice(listOf("NTE")), view.missingPrice)
            assertNull(view.allocation)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `finns ingen av malets fonder kvar raknas inget - ingen ETF-rest och inga kop`() = runTest(dispatcher) {
        // Målets fonder har raderats ur appen; ett belopp får inte ge ett tomt "Köp så här" med ETF-resttexten.
        preferences.setTargetPortfolio(TargetPortfolio(listOf(TargetWeight("BORTA1", 0.5), TargetWeight("BORTA2", 0.5))))
        val vm = viewModel()
        vm.uiState.test {
            awaitItemSkipping { it.content()?.hasTarget != true }
            vm.onEvent(NyaPengarEvent.AmountChanged("10 000"))
            val view = awaitItemSkipping { it.content()?.amountText != "10 000" }.content()!!

            assertTrue(view.hasTarget)
            assertTrue(view.noFundsLeft)
            assertNull(view.allocation)
            assertTrue(view.buys.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }
}
