package se.kodhast.fonder.testing

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestDispatcher
import org.junit.rules.TemporaryFolder
import se.kodhast.fonder.data.datastore.PreferencesRepository

/**
 * En riktig [PreferencesRepository] på en DataStore-fil i [folder] (enhetens status) och användarens val i
 * [data] (Firestore-fake, ADR-002), som skriver på testets egen [dispatcher] — utan den kör DataStore på en frikopplad `Dispatchers.IO`-scope och en
 * Turbine-väntan blir tidsberoende (skill testing-strategy → flakiness som redan bitit, punkt 1).
 */
fun testPreferencesRepository(
    dispatcher: TestDispatcher,
    folder: TemporaryFolder,
    name: String,
    data: TestFonderData = TestFonderData()
): PreferencesRepository = testPreferences(
    PreferenceDataStoreFactory.create(
        scope = CoroutineScope(dispatcher + SupervisorJob()),
        produceFile = { folder.newFile("$name.preferences_pb") }
    ),
    data
)

/**
 * Slår på bytesförslagen mot riskprofilen (SET-14, #352), som är av som förval – för tester av bytesplanen.
 * Påslaget skriver bara i Firestore-faken (synkron), så det behöver ingen testdispatcher.
 */
fun PreferencesRepository.enableSwitchPlan() = runBlocking { setSwitchPlanEnabled(true) }
