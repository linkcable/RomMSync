package com.rommsync.app.ui.romroot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.sync.LocalPaths
import com.rommsync.app.sync.RomRootCandidate
import com.rommsync.app.sync.RomRootDetector
import com.rommsync.app.sync.worker.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/** How one RomM system maps onto the chosen folder. */
data class FolderMatch(val platform: PlatformEntity, val folder: String, val exists: Boolean, val entries: Int)

data class RomRootUiState(
    val scanning: Boolean = true,
    val candidates: List<RomRootCandidate> = emptyList(),
    val selected: String? = null,
    val matches: List<FolderMatch> = emptyList(),
)

@HiltViewModel
class RomRootViewModel @Inject constructor(
    private val prefs: SecurePrefs,
    private val platformDao: PlatformDao,
    private val paths: LocalPaths,
    private val scheduler: SyncScheduler,
) : ViewModel() {
    private val _state = MutableStateFlow(RomRootUiState())
    val state: StateFlow<RomRootUiState> = _state.asStateFlow()

    init { rescan() }

    fun rescan() = viewModelScope.launch {
        _state.update { it.copy(scanning = true) }
        val found = withContext(Dispatchers.IO) { RomRootDetector.detect() }
        // Pre-select the current root only if the user confirmed it before; otherwise the
        // biggest library found, so the common case is a single tap.
        val preselect = prefs.current.romRoot.takeIf { prefs.current.romRootConfirmed } ?: found.firstOrNull()?.path
        _state.update { it.copy(scanning = false, candidates = found) }
        preselect?.let(::select)
    }

    fun select(path: String) = viewModelScope.launch {
        _state.update { it.copy(selected = path) }
        val matches = withContext(Dispatchers.IO) {
            val root = File(path)
            platformDao.getAll().map { p ->
                val dir = p.localRomDir?.let(::File) ?: paths.resolveIn(root, p)
                FolderMatch(p, dir.name, dir.isDirectory, dir.list()?.count { !it.startsWith('.') } ?: 0)
            }.sortedWith(compareBy({ !it.exists }, { it.platform.name }))
        }
        _state.update { if (it.selected == path) it.copy(matches = matches) else it }
    }

    /** Saves the folder and lifts the ROM-mirroring block. */
    fun confirm() {
        val path = _state.value.selected ?: return
        prefs.update { it.copy(romRoot = path, romRootConfirmed = true, mirrorRomsEnabled = true) }
    }

    /** For people who only want save sync. */
    fun skipRomMirroring() {
        prefs.update { it.copy(mirrorRomsEnabled = false) }
    }

    fun confirmAndSync() { confirm(); scheduler.syncNow() }
}
