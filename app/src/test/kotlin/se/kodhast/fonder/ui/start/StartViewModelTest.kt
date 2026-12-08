package se.kodhast.fonder.ui.start

import android.content.Context
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import se.kodhast.db.data.CallBrake
import se.kodhast.db.data.DataError
import se.kodhast.db.data.UserScope
import se.kodhast.db.data.UserVersion
import se.kodhast.fonder.data.auth.AuthRepository
import se.kodhast.fonder.data.auth.AuthUser
import se.kodhast.fonder.data.migration.MigrationCounts
import se.kodhast.fonder.data.migration.MigrationState
import se.kodhast.fonder.data.migration.RoomMigration
import se.kodhast.ui.common.AuthGate

/** Det som står före flikarna (TP-6, #341 steg D): grinden, flyttens händelser, kontobytet och spärrens banderoll. */
class StartViewModelTest {

    private val user = MutableStateFlow<AuthUser?>(null)
    private val auth = object : AuthRepository {
        override val currentUser: Flow<AuthUser?> = user
        override suspend fun signInWithGoogle(activityContext: Context): Result<AuthUser> = error("används inte")
        override suspend fun signOut() {
            user.value = null
            uid.value = null
        }
    }

    private val uid = MutableStateFlow<String?>(null)
    private val version = MutableStateFlow<UserVersion?>(null)
    private val scope = object : UserScope {
        override val uid: StateFlow<String?> = this@StartViewModelTest.uid
        override val schemaVersion: StateFlow<UserVersion?> = version
        override val unreadable: StateFlow<String?> = MutableStateFlow(null)
    }

    private val calls = mutableListOf<String>()
    private val migration = object : RoomMigration {
        override val state = MutableStateFlow<MigrationState>(MigrationState.Checking)
        override fun start() {
            calls += "start"
        }
        override fun retry() {
            calls += "retry"
        }
        override fun finish() {
            calls += "finish"
        }
    }

    private val brake = CallBrake(CallBrake.Limits(perMinute = 1, perDay = 1))

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = StartViewModel(auth, scope, migration, brake)

    @Test
    fun `utloggad visar inloggningen, inloggad appen`() = runTest {
        val vm = viewModel()
        assertEquals(AuthGate.SignedOut, vm.gate.value)
        uid.value = "uid-1"
        assertEquals(AuthGate.Ready, vm.gate.value)
    }

    @Test
    fun `redan inloggad vid start visar aldrig inloggningen`() = runTest {
        uid.value = "uid-1"
        assertEquals(AuthGate.Ready, viewModel().gate.value)
    }

    @Test
    fun `nyare data i kontot än appen kräver uppdatering, men bara för samma användare`() = runTest {
        uid.value = "uid-1"
        val vm = viewModel()
        version.value = UserVersion("uid-2", version = 99)
        assertEquals(AuthGate.Ready, vm.gate.value)
        version.value = UserVersion("uid-1", version = 99)
        assertEquals(AuthGate.UpdateRequired, vm.gate.value)
        version.value = UserVersion("uid-1", version = 1)
        assertEquals(AuthGate.Ready, vm.gate.value)
    }

    @Test
    fun `knapparna går till flytten`() = runTest {
        val vm = viewModel()
        vm.onEvent(StartEvent.StartMigration)
        vm.onEvent(StartEvent.RetryMigration)
        vm.onEvent(StartEvent.FinishMigration)
        assertEquals(listOf("start", "retry", "finish"), calls)
        migration.state.value = MigrationState.Needed(MigrationCounts(funds = 1))
        assertEquals(MigrationState.Needed(MigrationCounts(funds = 1)), vm.migration.value)
    }

    @Test
    fun `byt konto loggar ut`() = runTest {
        user.value = AuthUser("uid-1", "Test", "test@example.com")
        uid.value = "uid-1"
        val vm = viewModel()
        backgroundScope.launch(Dispatchers.Main) { vm.email.collect {} }
        assertEquals("test@example.com", vm.email.value)
        vm.onEvent(StartEvent.SwitchAccount)
        assertNull(vm.email.value)
        assertEquals(AuthGate.SignedOut, vm.gate.value)
    }

    @Test
    fun `utlöst spärr visar banderollen tills den öppnas igen`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(Dispatchers.Main) { vm.brakeTripped.collect {} }
        assertFalse(vm.brakeTripped.value)
        runCatching { brake.countReads(2) }.onSuccess { error("spärren skulle ha löst ut") }
            .onFailure { assertEquals(DataError.TooManyCalls, it) }
        assertTrue(vm.brakeTripped.value)
        vm.onEvent(StartEvent.ResetBrake)
        assertFalse(vm.brakeTripped.value)
    }
}
