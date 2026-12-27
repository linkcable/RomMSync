package com.rommsync.app.sync.worker

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.entity.LocalRomStatus
import com.rommsync.app.data.local.entity.SyncLogType
import com.rommsync.app.data.remote.humanMessage
import com.rommsync.app.data.remote.isTransient
import com.rommsync.app.sync.InsufficientStorageException
import com.rommsync.app.sync.Notifications
import com.rommsync.app.sync.RomDownloader
import com.rommsync.app.sync.RomUploader
import com.rommsync.app.sync.SyncLogger
import com.rommsync.app.sync.TransferDirection
import com.rommsync.app.sync.TransferTracker
import com.rommsync.app.sync.formatBytes
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/** One ROM download or upload, run as a foreground (dataSync) job so multi-GB files survive. */
@HiltWorker
class RomTransferWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val downloader: RomDownloader,
    private val uploader: RomUploader,
    private val localDao: LocalRomDao,
    private val notifications: Notifications,
    private val logger: SyncLogger,
    private val prefs: com.rommsync.app.data.prefs.SecurePrefs,
    private val scheduler: SyncScheduler,
    private val tracker: TransferTracker,
    private val romDao: com.rommsync.app.data.local.dao.RomManifestDao,
) : CoroutineWorker(context, params) {

    private val key = inputData.getString(KEY_KEY).orEmpty()
    private val title = inputData.getString(KEY_TITLE).orEmpty()
    private val direction = runCatching { TransferDirection.valueOf(inputData.getString(KEY_DIRECTION)!!) }
        .getOrDefault(TransferDirection.DOWNLOAD)
    private val notificationId = 2000 + (key.hashCode() and 0x0FFFFFFF)
    private val speed = TransferTracker.SpeedMeter()
    private var lastUiUpdate = 0L

    override suspend fun doWork(): Result {
        val result = transfer()
        // Hand this transfer's slot to the next queued one, also while it waits for a retry.
        runCatching { scheduler.pump(finishingId = id) }
        return result
    }

    private suspend fun transfer(): Result {
        // Defense in depth: never move ROMs before the user has confirmed where they live.
        if (!prefs.current.romRootConfirmed) return Result.success()
        runCatching { setForeground(foreground(0f, "Starting…")) }
        return try {
            when (direction) {
                TransferDirection.DOWNLOAD -> {
                    val romId = inputData.getLong(KEY_ROM_ID, -1)
                    if (key.startsWith(SyncScheduler.KEY_ADD_ONS)) {
                        val files = downloader.downloadAddOns(romId, ::progress)
                        logger.log(SyncLogType.ROM_DOWNLOAD, title, "Downloaded ${files.joinToString { it.name }}", details = files.joinToString("\n") { it.path })
                        return Result.success()
                    }
                    val file = downloader.download(romId, ::progress)
                    scheduler.deselect(romId)
                    logger.log(SyncLogType.ROM_DOWNLOAD, title, "Downloaded to ${file.absolutePath}")
                }
                TransferDirection.UPLOAD -> {
                    val path = inputData.getString(KEY_LOCAL_PATH)!!
                    val local = localDao.byPath(path) ?: return Result.success()
                    uploader.upload(local, ::progress)
                    logger.log(SyncLogType.ROM_UPLOAD, title, "Uploaded ${local.sizeBytes.formatBytes()} to RomM")
                }
            }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e // paused/cancelled by the user: keep the .part file for resume
        } catch (e: com.rommsync.app.sync.ServerFileMissingException) {
            // Not retried and not re-queued by later syncs; shown as "Missing on Server" in the Library.
            romDao.setUnavailable(e.romId, e.message)
            logger.log(SyncLogType.ERROR, title, e.message ?: "File missing on the server")
            Result.failure(workDataOf(SyncScheduler.KEY_ERROR to (e.message ?: "Missing on server")))
        } catch (t: Throwable) {
            val retry = t.isTransient() && t !is InsufficientStorageException && runAttemptCount < MAX_RETRIES
            if (!retry) {
                logger.error("$title: ${direction.name.lowercase()} failed", t)
                if (direction == TransferDirection.UPLOAD) {
                    inputData.getString(KEY_LOCAL_PATH)?.let { localDao.setStatus(it, LocalRomStatus.UNMATCHED, t.humanMessage()) }
                }
                Result.failure(workDataOf(SyncScheduler.KEY_ERROR to t.humanMessage()))
            } else {
                tracker.setRetryReason(key, t.humanMessage())
                android.util.Log.w("RomMSync", "$title: will retry", t)
                Result.retry()
            }
        }
    }

    private fun progress(done: Long, total: Long) {
        val now = System.currentTimeMillis()
        val bps = speed.sample(done)
        if (now - lastUiUpdate < 750 && done < total) return
        lastUiUpdate = now
        setProgressAsync(workDataOf(SyncScheduler.KEY_DONE to done, SyncScheduler.KEY_TOTAL to total, SyncScheduler.KEY_SPEED to bps))
        val fraction = if (total > 0) done.toFloat() / total else 0f
        setForegroundAsync(foreground(fraction, "${done.formatBytes()} of ${total.formatBytes()} • ${bps.formatBytes()}/s"))
    }

    private fun foreground(progress: Float, text: String): ForegroundInfo {
        val cancel = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val verb = if (direction == TransferDirection.DOWNLOAD) "Downloading" else "Uploading"
        val n = notifications.transferNotification("$verb $title", text, progress.takeIf { it > 0f }, cancel)
        return ForegroundInfo(notificationId, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground(0f, "Waiting…")

    companion object {
        const val KEY_KEY = "key"
        const val KEY_TITLE = "title"
        const val KEY_DIRECTION = "direction"
        const val KEY_SIZE = "size"
        const val KEY_ROM_ID = "rom_id"
        const val KEY_LOCAL_PATH = "local_path"
        private const val MAX_RETRIES = 8
    }
}
