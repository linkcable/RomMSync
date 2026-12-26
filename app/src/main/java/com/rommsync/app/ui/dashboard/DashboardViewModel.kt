package com.rommsync.app.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rommsync.app.data.local.dao.ManifestStats
import com.rommsync.app.data.prefs.AppSettings
import com.rommsync.app.data.repository.ServerStatus
import com.rommsync.app.data.repository.SyncRepository
import com.rommsync.app.sync.TransferItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DashboardState(
    val settings: AppSettings = AppSettings(),
    val server: ServerStatus = ServerStatus(),
    val stats: ManifestStats = ManifestStats(0, 0, 0),
    val conflicts: Int = 0,
    val transfers: List<TransferItem> = emptyList(),
    val syncing: Boolean = false,
    val phase: String? = null,
    val recent: List<com.rommsync.app.data.local.entity.SyncLogEntity> = emptyList(),
) {
    /** Something is running or queued, so "Stop syncing" is meaningful. */
    val active: Boolean get() = syncing || transfers.any { it.state == com.rommsync.app.sync.TransferState.RUNNING || it.state == com.rommsync.app.sync.TransferState.QUEUED }

    val hasFailed: Boolean get() = transfers.any { it.state == com.rommsync.app.sync.TransferState.FAILED }

    /** A large sync waiting for approval: (downloads, uploads, bytes). */
    val pendingBulk: Triple<Int, Int, Long>? get() = settings.pendingBulkDownload?.split('|')?.let { p ->
        if (p.size == 3) Triple(p[0].toIntOrNull() ?: 0, p[1].toIntOrNull() ?: 0, p[2].toLongOrNull() ?: 0L) else null
    }
}

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val repo: SyncRepository,
    private val updater: com.rommsync.app.update.AppUpdater,
    logDao: com.rommsync.app.data.local.dao.SyncLogDao,
) : ViewModel() {

    val state: StateFlow<DashboardState> = combine(
        repo.settings, repo.server, repo.stats, repo.conflictCount,
        combine(repo.transfers, repo.syncRunning, logDao.observeRecent(8)) { t, s, l -> Triple(t, s, l) },
    ) { settings, server, stats, conflicts, (transfers, sync, recent) ->
        DashboardState(settings, server, stats, conflicts, transfers, sync.first, sync.second, recent)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardState())

    init {
        viewModelScope.launch { repo.checkServer() }
        // Re-check reachability whenever a sync pass finishes.
        viewModelScope.launch {
            repo.syncRunning.distinctUntilChanged { a, b -> a.first == b.first }.drop(1).filter { !it.first }
                .collect { repo.checkServer() }
        }
    }

    val update = updater.state
    fun installUpdate(r: com.rommsync.app.update.AppRelease) = updater.update(r)
    fun dismissUpdate(r: com.rommsync.app.update.AppRelease) = updater.dismiss(r)

    fun syncNow() = repo.syncNow()
    fun stopAll() = repo.stopAll()
    fun syncSaves() = repo.syncSaves()
    fun approveBulk() = repo.approveBulk()
    fun dismissBulk() = repo.dismissBulk()
    fun refreshServer() = viewModelScope.launch { repo.checkServer() }
    fun pause(t: TransferItem) = repo.pause(t)
    fun cancel(t: TransferItem) = repo.cancel(t)
    fun clearFailed() = repo.clearFailed()
    fun resume(t: TransferItem) = viewModelScope.launch { repo.resume(t) }
}
