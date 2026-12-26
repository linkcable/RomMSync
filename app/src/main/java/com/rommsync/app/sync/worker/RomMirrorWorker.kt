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

            if (settings.mirrorRomsEnabled) {
                val plan = reconciler.reconcile { phaseAsync(it) }
                plan.toDownload.forEach(scheduler::enqueueDownload)
                if (settings.uploadNewRoms) {
                    plan.toUpload.forEach { local ->
                        localDao.setStatus(local.path, LocalRomStatus.UPLOAD_QUEUED)
                        scheduler.enqueueUpload(local)
                    }
                }
                // Re-queue uploads interrupted by a crash/reboot.
                localDao.byStatus(LocalRomStatus.UPLOADING).forEach(scheduler::enqueueUpload)
                if (plan.toDownload.isNotEmpty() || plan.toUpload.isNotEmpty() || manual) {
                    logger.log(SyncLogType.INFO, "Library reconciled",
                        "${plan.toDownload.size} to download, ${if (settings.uploadNewRoms) plan.toUpload.size else 0} to upload")
                }
            }
            prefs.update { it.copy(lastSyncAt = System.currentTimeMillis()) }
            return Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            logger.error("Library sync failed", t)
            return if (t.isTransient() && runAttemptCount < 5) Result.retry() else Result.failure()
        } finally {
            if (settings.saveSyncEnabled) scheduler.syncSaves()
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
        const val KEY_MANUAL = "manual"
        const val KEY_SKIP_MANIFEST = "skip_manifest"
    }
}
