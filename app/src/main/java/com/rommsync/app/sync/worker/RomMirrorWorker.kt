package com.rommsync.app.sync.worker

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.rommsync.app.data.local.entity.LocalRomStatus
import com.rommsync.app.data.local.entity.SyncLogType
import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.data.remote.isTransient
import com.rommsync.app.sync.ManifestSync
import com.rommsync.app.sync.Notifications
import com.rommsync.app.sync.RomReconciler
import com.rommsync.app.sync.SyncLogger
import com.rommsync.app.sync.formatBytes
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Two-way ROM reconciliation:
 *  1. refresh the server manifest (skipped for FileObserver-triggered scans)
 *  2. scan + deduplicate local ROM folders
 *  3. enqueue one [RomTransferWorker] per missing-locally / missing-on-server ROM
 *  4. chain a [SaveSyncWorker]
 */
@HiltWorker
class RomMirrorWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val prefs: SecurePrefs,
    private val api: RommApi,
    private val manifest: ManifestSync,
    private val reconciler: RomReconciler,
    private val localDao: LocalRomDao,
    private val scheduler: SyncScheduler,
    private val notifications: Notifications,
    private val logger: SyncLogger,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val settings = prefs.current
        if (!settings.isConfigured) return Result.success()
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        runCatching { setForeground(getForegroundInfo()) }

        try {
            if (!inputData.getBoolean(KEY_SKIP_MANIFEST, false)) {
                phase("Contacting server")
                val info = RommParsers.serverInfo(api.heartbeat())
                prefs.update { it.copy(serverVersion = info.version) }
                phase("Fetching platforms")
                manifest.refreshPlatforms()
                phase("Fetching ROM index")
                manifest.refreshRoms { done, total -> phaseAsync("Fetching ROM index ($done${total?.let { "/$it" } ?: ""})") }
            }

            if (settings.mirrorRomsEnabled && !settings.romRootConfirmed) {
                // Never mirror into a guessed location: the user must pick the ROMs folder first.
                logger.log(SyncLogType.INFO, "ROM mirroring paused", "Choose your ROMs folder to start mirroring ROMs. Saves still sync.")
            } else if (settings.mirrorRomsEnabled) {
                val plan = reconciler.reconcile { phaseAsync(it) }
                // Drop queued downloads that are no longer needed (e.g. left over from a wrong ROM root).
                scheduler.cancelDownloadsExcept(plan.toDownload.map { it.romId }.toSet())

                // Folders are only uploaded on request: they may hold emulator data, not a game.
                val uploads = if (settings.uploadNewRoms) plan.toUpload.filterNot { it.isDirectory } else emptyList()
                val count = plan.toDownload.size + uploads.size
                val bytes = plan.toDownload.sumOf { it.fileSize } + uploads.sumOf { it.sizeBytes }
                val needsApproval = (count > BULK_MAX_ITEMS || bytes > BULK_MAX_BYTES) && !prefs.current.bulkDownloadApproved
                if (needsApproval) {
                    prefs.update { it.copy(pendingBulkDownload = "${plan.toDownload.size}|${uploads.size}|$bytes") }
                    logger.log(SyncLogType.INFO, "Large sync needs your OK",
                        "${plan.toDownload.size} downloads and ${uploads.size} uploads (${bytes.formatBytes()}) are waiting for approval on the Home screen")
                } else {
                    plan.toDownload.forEach(scheduler::enqueueDownload)
                    uploads.forEach { local ->
                        localDao.setStatus(local.path, LocalRomStatus.UPLOAD_QUEUED)
                        scheduler.enqueueUpload(local)
                    }
                    // Approval covers one pass only.
                    prefs.update { it.copy(bulkDownloadApproved = false, pendingBulkDownload = null) }
                    if (count > 0 || manual) {
                        logger.log(SyncLogType.INFO, "Library reconciled", "${plan.toDownload.size} to download, ${uploads.size} to upload")
                    }
                }
                // Re-queue uploads interrupted by a crash/reboot.
                localDao.byStatus(LocalRomStatus.UPLOADING).forEach(scheduler::enqueueUpload)
            }
            prefs.update { it.copy(lastSyncAt = System.currentTimeMillis()) }
            return Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            logger.error("Library sync failed", t)
            return if (t.isTransient() && runAttemptCount < 5) Result.retry() else Result.failure()
        } finally {
            // Don't chain a save sync if the user pressed Stop syncing.
            if (settings.autoSyncSaves && !isStopped) scheduler.syncSaves()
        }
    }

    private suspend fun phase(text: String) = setProgress(workDataOf(SyncScheduler.KEY_PHASE to text))
    private fun phaseAsync(text: String) { setProgressAsync(workDataOf(SyncScheduler.KEY_PHASE to text)) }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val n = notifications.syncNotification("Syncing library…")
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(Notifications.SYNC_NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(Notifications.SYNC_NOTIFICATION_ID, n)
    }

    companion object {
        /** Above either limit, a sync pass waits for the user's OK before transferring. */
        const val BULK_MAX_ITEMS = 20
        const val BULK_MAX_BYTES = 20L * 1024 * 1024 * 1024
        const val KEY_MANUAL = "manual"
        const val KEY_SKIP_MANIFEST = "skip_manifest"
    }
}
