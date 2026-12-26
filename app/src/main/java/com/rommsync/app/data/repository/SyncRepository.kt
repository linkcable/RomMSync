package com.rommsync.app.data.repository

import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.ManifestStats
import com.rommsync.app.data.local.dao.PendingConflictDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.data.remote.humanMessage
import com.rommsync.app.sync.TransferDirection
import com.rommsync.app.sync.TransferItem
import com.rommsync.app.sync.worker.SyncScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class ServerState { UNKNOWN, CHECKING, ONLINE, OFFLINE, AUTH_FAILED }

data class ServerStatus(val state: ServerState = ServerState.UNKNOWN, val version: String? = null, val message: String? = null)

/**
 * Shared by the dashboard and the dual-screen companion: server reachability, library stats,
 * transfer queue and sync controls.
 */
@Singleton
class SyncRepository @Inject constructor(
    private val api: RommApi,
    private val prefs: SecurePrefs,
    private val scheduler: SyncScheduler,
    private val romDao: RomManifestDao,
    private val localDao: LocalRomDao,
    conflictDao: PendingConflictDao,
) {
    private val _server = MutableStateFlow(ServerStatus())
    val server: StateFlow<ServerStatus> = _server.asStateFlow()

    val stats: Flow<ManifestStats> = romDao.observeStats()
    val conflictCount: Flow<Int> = conflictDao.observeCount()
    val transfers: Flow<List<TransferItem>> = scheduler.observeTransfers()
    val syncRunning: Flow<Pair<Boolean, String?>> = scheduler.observeSyncRunning()
    val settings = prefs.settings

    suspend fun checkServer() {
        if (!prefs.current.isConfigured) { _server.value = ServerStatus(ServerState.UNKNOWN); return }
        _server.value = _server.value.copy(state = ServerState.CHECKING)
        _server.value = try {
            val version = RommParsers.serverInfo(api.heartbeat()).version
            val me = api.me()
            when {
                me.code() == 401 || me.code() == 403 -> ServerStatus(ServerState.AUTH_FAILED, version, "Token rejected")
                else -> ServerStatus(ServerState.ONLINE, version)
            }
        } catch (t: Throwable) {
            ServerStatus(ServerState.OFFLINE, null, t.humanMessage())
        }
    }

    fun syncNow() = scheduler.syncNow()
    fun stopAll() = scheduler.stopAll()
    fun syncSaves() = scheduler.syncSaves()

    /** Approves the held-back large sync for one pass and runs it. */
    fun approveBulk() {
        // Remember exactly which transfers were approved, so restarts/updates never re-ask for them.
        prefs.update {
            it.copy(
                bulkDownloadApproved = true, pendingBulkDownload = null,
                approvedTransferKeys = it.approvedTransferKeys + it.pendingTransferKeys, pendingTransferKeys = emptySet(),
            )
        }
        scheduler.syncNow()
    }

    fun dismissBulk() = prefs.update { it.copy(pendingBulkDownload = null) }
    fun pause(item: TransferItem) = scheduler.pause(item)
    fun cancel(item: TransferItem) = scheduler.cancel(item)
    fun clearFailed() = scheduler.clearFailed()

    suspend fun resume(item: TransferItem) {
        when (item.direction) {
            TransferDirection.DOWNLOAD -> item.romId?.let { romDao.byId(it) }?.let {
                if (item.key.startsWith(SyncScheduler.KEY_ADD_ONS)) scheduler.enqueueAddOns(it, item.totalBytes) else scheduler.enqueueDownload(it)
            }
            TransferDirection.UPLOAD -> item.localPath?.let { localDao.byPath(it) }?.let(scheduler::enqueueUpload)
        }
    }
}
