package se.kodhast.fonder.data.repository

import app.cash.turbine.test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.datastore.ThemeMode
import se.kodhast.fonder.domain.model.FundSearchChoice
import se.kodhast.fonder.domain.model.TradingPlatform
import se.kodhast.fonder.testing.testPreferencesRepository

/**
 * DataStore-halvan av Hems påminnelse om ny säkerhetskopia (HEM-12): signalen gäller bara inställningar som räknas
 * i fingeravtrycket ([BackupFingerprint]) och bara när de faktiskt ändras. Riktig DataStore på testets dispatcher.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ContractSettingChangesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()

    @Test
    fun `valet Sök hos och driftstatus ger ingen signal, en ändrad inställning i fingeravtrycket gör det`() = runTest(dispatcher) {
        val preferences = testPreferencesRepository(dispatcher, tempFolder, "kontrakt")

        contractSettingChanges(preferences).test {
            // En första signal per inställning.
            advanceUntilIdle()
            repeat(8) { awaitItem() }
            expectNoEvents()

            preferences.setFundSearchChoice(FundSearchChoice.AllCompanies)
            preferences.setLastPriceSyncEpochMillis(1_700_000_000_000L)
            advanceUntilIdle()
            expectNoEvents()

            preferences.setThemeMode(ThemeMode.DARK)
            advanceUntilIdle()
            awaitItem()
            expectNoEvents()

            // Banken (SET-13) räknas i fingeravtrycket – ett byte signalerar, samma bank igen gör det inte.
            preferences.setTradingPlatform(TradingPlatform.AVANZA)
            advanceUntilIdle()
            awaitItem()
            preferences.setTradingPlatform(TradingPlatform.AVANZA)
            advanceUntilIdle()
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }
}
