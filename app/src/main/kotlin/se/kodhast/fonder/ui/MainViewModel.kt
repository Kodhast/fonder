package se.kodhast.fonder.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import se.kodhast.fonder.data.datastore.PreferencesRepository
import se.kodhast.fonder.data.datastore.ThemeMode

@HiltViewModel
class MainViewModel @Inject constructor(
    preferences: PreferencesRepository
) : ViewModel() {

    // null tills DataStore hunnit emit:a — MainActivity håller splash tills värdet finns.
    val themeMode: StateFlow<ThemeMode?> =
        preferences.themeMode.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = null
        )

    private val _openBeslutRequested = MutableStateFlow(false)

    /**
     * Ett tryck på notisen om väntande beslut (issue #311) ber om fliken Beslut. En händelse som fält
     * i tillståndet: navigeringen väljer fliken och kvitterar med [onOpenBeslutHandled], så begäran
     * varken spelas upp igen vid rotation eller tappas om den kommer innan navigeringen ritats.
     */
    val openBeslutRequested: StateFlow<Boolean> = _openBeslutRequested.asStateFlow()

    fun requestOpenBeslut() {
        _openBeslutRequested.value = true
    }

    fun onOpenBeslutHandled() {
        _openBeslutRequested.value = false
    }
}
