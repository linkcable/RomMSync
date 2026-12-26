package com.rommsync.app.ui.onboarding

import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.repository.ConnectionTestResult
import com.rommsync.app.data.repository.ServerSetupRepository
import com.rommsync.app.sync.worker.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class OnboardingState(
    val step: Int = 0,
    val url: String = "",
    val token: String = "",
    val testing: Boolean = false,
    val result: ConnectionTestResult? = null,
    val romRoot: String = "",
)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val prefs: SecurePrefs,
    private val setup: ServerSetupRepository,
    private val scheduler: SyncScheduler,
) : ViewModel() {
    private val _state = MutableStateFlow(
        OnboardingState(
            url = prefs.current.serverUrl, token = prefs.current.apiToken, romRoot = prefs.current.romRoot,
            // Returning mid-onboarding with credentials that already passed the test: don't force a re-test.
            result = if (prefs.current.isConfigured && prefs.current.serverVersion != null)
                ConnectionTestResult(true, prefs.current.serverVersion, message = "Connected to RomM ${prefs.current.serverVersion}") else null,
        ),
    )
    val state: StateFlow<OnboardingState> = _state.asStateFlow()

    fun setUrl(v: String) { _state.value = _state.value.copy(url = v, result = null) }
    fun setToken(v: String) { _state.value = _state.value.copy(token = v, result = null) }
    fun setRomRoot(v: String) { _state.value = _state.value.copy(romRoot = v); prefs.update { it.copy(romRoot = v) } }
    fun goTo(step: Int) { _state.value = _state.value.copy(step = step) }

    /** Validates reachability, token, and read scope; also registers this device with RomM. */
    fun testConnection() = viewModelScope.launch {
        _state.value = _state.value.copy(testing = true, result = null)
        val r = setup.testAndSave(_state.value.url, _state.value.token)
        _state.value = _state.value.copy(testing = false, result = r)
    }

    fun hasAllFilesAccess() = Environment.isExternalStorageManager()

    fun finish(onlySelected: Boolean) {
        prefs.update { it.copy(onboardingComplete = true, downloadOnlySelected = onlySelected) }
        scheduler.schedulePeriodic()
        scheduler.syncNow()
    }
}
