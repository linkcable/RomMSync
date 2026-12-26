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
import com.rommsync.app.BuildConfig
import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.RomManifestDao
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
    private val romDao: RomManifestDao,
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
                // The slow, complete refresh: once per app version, then weekly in the background.
                val full = prefs.current.let { it.fullIndexBy != BuildConfig.VERSION_CODE || (!manual && System.currentTimeMillis() - it.fullIndexAt > FULL_INDEX_EVERY_MS) }
                manifest.refreshRoms(full) { done, total -> phaseAsync("Fetching ROM index ($done${total?.let { "/$it" } ?: ""})") }
                if (full) prefs.update { it.copy(fullIndexAt = System.currentTimeMillis(), fullIndexBy = BuildConfig.VERSION_CODE) }
            }

            if (settings.mirrorRomsEnabled && !settings.romRootConfirmed) {
                // Never mirror into a guessed location: the user must pick the ROMs folder first.
                logger.log(SyncLogType.INFO, "ROM mirroring paused", "Choose your ROMs folder to start mirroring ROMs. Saves still sync.")
            } else if (settings.mirrorRomsEnabled) {
                val fullPlan = reconciler.reconcile { phaseAsync(it) }
                // Picked games that turned out to be on the device already are done.
                val present = romDao.linkedIds().toSet()
                if (prefs.current.selectedRomIds.any { it in present }) prefs.update { it.copy(selectedRomIds = it.selectedRomIds - present) }
                val picked = prefs.current.selectedRomIds
                val plan = if (!prefs.current.downloadOnlySelected) fullPlan
                    else fullPlan.copy(toDownload = fullPlan.toDownload.filter { it.romId in picked }, addOns = emptyList()) // offered on the game's page
                // Uploads of files that turned out to be on the server already.
                scheduler.cancelUploads(localDao.byStatus(LocalRomStatus.LINKED))
                // Drop queued downloads that are no longer needed (e.g. left over from a wrong ROM root).
                scheduler.cancelDownloadsExcept(plan.toDownload.map { it.romId }.toSet() + picked)

                // Folders are only uploaded on request: they may hold emulator data, not a game.
                val uploads = if (settings.uploadNewRoms) plan.toUpload.filterNot { it.isDirectory } else emptyList()
                if (plan.serverMissing.isNotEmpty()) {
                    logger.log(SyncLogType.INFO, "${plan.serverMissing.size} games can't be downloaded",
                        "RomM lists them but their files are missing on the server. They're marked Missing on Server in the Library; restore the file on the server, or delete the entry in RomM.",
                        details = plan.serverMissing.take(30).joinToString("\n") { it.title })
                }
                val approved = prefs.current.approvedTransferKeys
                val oneShot = prefs.current.bulkDownloadApproved
                // Approved before (or explicitly approved just now): goes straight to the queue.
                val (okDownloads, newDownloads) = plan.toDownload.partition { oneShot || scheduler.keyFor(it) in approved }
                val (okUploads, newUploads) = uploads.partition { oneShot || scheduler.keyFor(it) in approved }
                val (okAddOns, newAddOns) = plan.addOns.partition { oneShot || scheduler.keyForAddOns(it.rom.romId) in approved }
                val newCount = newDownloads.size + newAddOns.size + newUploads.size
                val newBytes = newDownloads.sumOf { it.fileSize } + newAddOns.sumOf { it.bytes } + newUploads.sumOf { it.sizeBytes }
                val needsApproval = newCount > BULK_MAX_ITEMS || newBytes > BULK_MAX_BYTES

                val toQueueDl = if (needsApproval) okDownloads else plan.toDownload
                val toQueueUl = if (needsApproval) okUploads else uploads
                val toQueueAddOns = if (needsApproval) okAddOns else plan.addOns
                toQueueDl.forEach(scheduler::enqueueDownload)
                toQueueAddOns.forEach { scheduler.enqueueAddOns(it.rom, it.bytes) }
                toQueueUl.forEach { local ->
                    localDao.setStatus(local.path, LocalRomStatus.UPLOAD_QUEUED)
                    scheduler.enqueueUpload(local)
                }
                val queuedKeys = toQueueDl.map(scheduler::keyFor) + toQueueAddOns.map { scheduler.keyForAddOns(it.rom.romId) } + toQueueUl.map(scheduler::keyFor)
                if (needsApproval) {
                    prefs.update {
                        it.copy(
                            bulkDownloadApproved = false,
                            pendingBulkDownload = "${newDownloads.size + newAddOns.size}|${newUploads.size}|$newBytes",
                            pendingTransferKeys = (newDownloads.map(scheduler::keyFor) + newAddOns.map { scheduler.keyForAddOns(it.rom.romId) } + newUploads.map(scheduler::keyFor)).toSet(),
                        )
                    }
                    logger.log(SyncLogType.INFO, "Large sync needs your OK",
                        "${newDownloads.size + newAddOns.size} downloads and ${newUploads.size} uploads (${newBytes.formatBytes()}) are waiting for approval on the Home screen" +
                            if (queuedKeys.isNotEmpty()) "; ${queuedKeys.size} already-approved transfers continue." else "")
                } else {
                    // Everything queued counts as approved from now on (restarts never re-ask).
                    prefs.update {
                        it.copy(bulkDownloadApproved = false, pendingBulkDownload = null, pendingTransferKeys = emptySet(),
                            approvedTransferKeys = if (oneShot) it.approvedTransferKeys + queuedKeys else it.approvedTransferKeys)
                    }
                    if (queuedKeys.isNotEmpty() || manual) {
                        logger.log(SyncLogType.INFO, "Library reconciled", "${toQueueDl.size + toQueueAddOns.size} to download, ${toQueueUl.size} to upload")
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
        private const val FULL_INDEX_EVERY_MS = 7 * 24 * 3600 * 1000L
        const val KEY_MANUAL = "manual"
        const val KEY_SKIP_MANIFEST = "skip_manifest"
    }
}
