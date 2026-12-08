package se.kodhast.fonder.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.domain.model.Fund
import se.kodhast.fonder.testing.testPreferences

/** SET-6: anteckningen av senaste säkerhetskopian. */
class BackupStatusRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()

    private fun repo() = BackupStatusRepository(
        testPreferences(
            PreferenceDataStoreFactory.create(
                scope = CoroutineScope(dispatcher + SupervisorJob()),
                produceFile = { tempFolder.newFile("backup_status.preferences_pb") }
            )
        )
    )

    private val withData = BackupPayload(exportedAtEpochMillis = 0, funds = listOf(Fund(fundId = "SHB1", name = "Fond A")))

    @Test
    fun `recordBackup sparar datumet`() = runTest(dispatcher) {
        val repo = repo()

        repo.recordBackup(BackupSerializer.encode(withData), nowEpochMillis = 1_700_000_000_000L)

        assertEquals(1_700_000_000_000L, repo.lastBackup.first()!!.epochMillis)
    }

    @Test
    fun `en olasbar strang antecknas inte`() = runTest(dispatcher) {
        val repo = repo()

        repo.recordBackup("inte json")

        assertNull(repo.lastBackup.first())
    }
}
