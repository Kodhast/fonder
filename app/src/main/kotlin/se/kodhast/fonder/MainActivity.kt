package se.kodhast.fonder

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import dagger.hilt.android.AndroidEntryPoint
import se.kodhast.fonder.domain.model.ThemeMode
import se.kodhast.fonder.ui.MainViewModel
import se.kodhast.fonder.ui.navigation.AppNavigation
import se.kodhast.fonder.ui.start.StartGate
import se.kodhast.fonder.ui.theme.FonderTheme
import se.kodhast.fonder.worker.DecisionNotifier

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)

        // Håll splash tills DataStore emit:at det riktiga tema-läget.
        splashScreen.setKeepOnScreenCondition { vm.themeMode.value == null }

        // Bara vid en ny start: efter en rotation bär aktiviteten samma intent, och då är begäran redan kvitterad.
        if (savedInstanceState == null) handleIntent(intent)

        enableEdgeToEdge()
        setContent {
            val themeMode by vm.themeMode.collectAsState()
            val openBeslut by vm.openBeslutRequested.collectAsState()
            if (themeMode == null) return@setContent

            val darkTheme = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                else -> isSystemInDarkTheme()
            }

            FonderTheme(darkTheme = darkTheme, appVersion = BuildConfig.VERSION_NAME) {
                // Inloggningen och flytten från Room står före flikarna (ADR-002, #341 steg D).
                StartGate {
                    AppNavigation(openBeslut = openBeslut, onOpenBeslutHandle = vm::onOpenBeslutHandled)
                }
            }
        }
    }

    // singleTop: ett tryck på notisen när appen redan är öppen kommer hit i stället för till onCreate.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /**
     * Notisen om väntande beslut (issue #311) öppnar fliken Beslut. Bara appens egen booleska extra läses —
     * aktiviteten är exporterad (startikonen), och det värsta en främmande intent kan göra är att välja en flik.
     */
    private fun handleIntent(intent: Intent?) {
        if (DecisionNotifier.opensBeslut(intent)) vm.requestOpenBeslut()
    }
}
