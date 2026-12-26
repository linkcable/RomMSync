package com.rommsync.app.ui.activity

import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.local.dao.SyncLogDao
import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.local.entity.SyncLogEntity
import com.rommsync.app.data.local.entity.SyncLogType
import com.rommsync.app.data.prefs.AppSettings
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.repository.ConnectionTestResult
import com.rommsync.app.data.repository.ServerSetupRepository
import com.rommsync.app.sync.LocalPaths
import com.rommsync.app.sync.worker.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class LogFilter(val label: String, val types: Set<SyncLogType>?) {
    ALL("All", null),
    ROMS("ROMs", setOf(SyncLogType.ROM_DOWNLOAD, SyncLogType.ROM_UPLOAD, SyncLogType.ROM_LINKED)),
    SAVES("Saves", setOf(SyncLogType.SAVE_UPLOAD, SyncLogType.SAVE_DOWNLOAD)),
    CONFLICTS("Conflicts", setOf(SyncLogType.CONFLICT_DETECTED, SyncLogType.CONFLICT_RESOLVED)),
    ERRORS("Errors", setOf(SyncLogType.ERROR)),
}

data class PlatformFolder(val platform: PlatformEntity, val path: String, val exists: Boolean)

@HiltViewModel
class ActivityViewModel @Inject constructor(
    private val logDao: SyncLogDao,
    private val platformDao: PlatformDao,
    private val prefs: SecurePrefs,
    private val setup: ServerSetupRepository,
    private val scheduler: SyncScheduler,
    private val paths: LocalPaths,
    private val updater: com.rommsync.app.update.AppUpdater,
) : ViewModel() {

    val filter = MutableStateFlow(LogFilter.ALL)
    val log: StateFlow<List<SyncLogEntity>> = combine(logDao.observeRecent(), filter) { entries, f ->
        if (f.types == null) entries else entries.filter { it.type in f.types }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val settings: StateFlow<AppSettings> = prefs.settings

    val platformFolders: StateFlow<List<PlatformFolder>> = combine(platformDao.observeAll(), prefs.settings) { list, _ ->
        list.map { p -> paths.romDir(p).let { PlatformFolder(p, it.absolutePath, it.isDirectory) } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _test = MutableStateFlow<ConnectionTestResult?>(null)
    val testResult: StateFlow<ConnectionTestResult?> = _test
    val testing = MutableStateFlow(false)

    fun update(transform: (AppSettings) -> AppSettings) {
        val before = prefs.current
        prefs.update(transform)
        val after = prefs.current
        if (before.syncIntervalHours != after.syncIntervalHours || before.wifiOnly != after.wifiOnly) scheduler.schedulePeriodic()
    }

    val update = updater.state
    fun checkForUpdate() = updater.checkNow()
    fun installUpdate(r: com.rommsync.app.update.AppRelease) = updater.update(r)

    fun setDownloadOnlySelected(on: Boolean) = scheduler.setDownloadOnlySelected(on)

    fun testServer(url: String, token: String) = viewModelScope.launch {
        testing.value = true
        _test.value = setup.testAndSave(url, token)
        testing.value = false
        if (_test.value?.ok == true) scheduler.schedulePeriodic()
    }

    fun setPlatformDir(p: PlatformEntity, path: String?) = viewModelScope.launch { platformDao.setLocalDir(p.platformId, path) }
    fun setPlatformMirror(p: PlatformEntity, enabled: Boolean) = viewModelScope.launch { platformDao.setMirrorEnabled(p.platformId, enabled) }
    fun clearLog() = viewModelScope.launch { logDao.clear() }

    fun hasAllFilesAccess() = Environment.isExternalStorageManager()
}
