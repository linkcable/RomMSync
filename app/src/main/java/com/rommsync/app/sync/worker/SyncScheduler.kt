package com.rommsync.app.sync.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.rommsync.app.data.local.entity.ConflictResolution
import com.rommsync.app.data.local.entity.LocalRomEntity
import com.rommsync.app.data.local.entity.RomManifestEntity
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.sync.TransferDirection
import com.rommsync.app.sync.TransferItem
import com.rommsync.app.sync.TransferState
import com.rommsync.app.sync.TransferTracker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Single entry point for scheduling all background work. */
@Singleton
class SyncScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: SecurePrefs,
    private val tracker: TransferTracker,
) {
    private val wm get() = WorkManager.getInstance(context)

    private fun networkConstraints(requireStorage: Boolean = false) = Constraints.Builder()
        .setRequiredNetworkType(if (prefs.current.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresStorageNotLow(requireStorage)
        .build()

    /** "Sync Now": refresh manifest → reconcile ROMs → sync saves. */
    fun syncNow() {
        val req = OneTimeWorkRequestBuilder<RomMirrorWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(workDataOf(RomMirrorWorker.KEY_MANUAL to true))
            .addTag(TAG_SYNC)
            .build()
        wm.enqueueUniqueWork(WORK_SYNC_NOW, ExistingWorkPolicy.KEEP, req)
    }

    /** (Re)schedules the periodic reconciliation using the current interval and Wi-Fi setting. */
    fun schedulePeriodic() {
        val hours = prefs.current.syncIntervalHours
        if (hours <= 0 || !prefs.current.isConfigured) {
            wm.cancelUniqueWork(WORK_PERIODIC); return
        }
        val req = PeriodicWorkRequestBuilder<RomMirrorWorker>(hours.toLong(), TimeUnit.HOURS, 30, TimeUnit.MINUTES)
            .setConstraints(networkConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .addTag(TAG_SYNC)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** Debounced local-change trigger from the FileObserver. */
    fun scheduleLocalScan() {
        val req = OneTimeWorkRequestBuilder<RomMirrorWorker>()
            .setConstraints(networkConstraints())
            .setInitialDelay(5, TimeUnit.SECONDS)
            .setInputData(workDataOf(RomMirrorWorker.KEY_SKIP_MANIFEST to true))
            .addTag(TAG_SYNC)
            .build()
        wm.enqueueUniqueWork(WORK_LOCAL_SCAN, ExistingWorkPolicy.REPLACE, req)
    }

    fun syncSaves() {
        val req = OneTimeWorkRequestBuilder<SaveSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .addTag(TAG_SYNC)
            .build()
        wm.enqueueUniqueWork(WORK_SAVES, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    fun enqueueDownload(rom: RomManifestEntity) = enqueueTransfer(
        key = "dl-${rom.romId}", title = rom.title, platform = rom.platformSlug,
        direction = TransferDirection.DOWNLOAD, size = rom.fileSize,
        data = workDataOf(RomTransferWorker.KEY_ROM_ID to rom.romId),
    )

    fun enqueueUpload(local: LocalRomEntity) = enqueueTransfer(
        key = "ul-${local.path.hashCode().toUInt()}", title = local.fileName, platform = local.platformSlug,
        direction = TransferDirection.UPLOAD, size = local.sizeBytes,
        data = workDataOf(RomTransferWorker.KEY_LOCAL_PATH to local.path),
    )

    private fun enqueueTransfer(key: String, title: String, platform: String, direction: TransferDirection, size: Long, data: androidx.work.Data) {
        val input = androidx.work.Data.Builder().putAll(data)
            .putString(RomTransferWorker.KEY_KEY, key)
            .putString(RomTransferWorker.KEY_TITLE, title)
            .putString(RomTransferWorker.KEY_DIRECTION, direction.name)
            .putLong(RomTransferWorker.KEY_SIZE, size)
            .build()
        val req = OneTimeWorkRequestBuilder<RomTransferWorker>()
            .setConstraints(networkConstraints(requireStorage = direction == TransferDirection.DOWNLOAD))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(input)
            .addTag(TAG_TRANSFER)
            .addTag("$TAG_KEY$key")
            .addTag("$TAG_TITLE$title")
            .addTag("$TAG_PLATFORM$platform")
            .addTag("$TAG_DIRECTION${direction.name}")
            .addTag("$TAG_SIZE$size")
            .apply { data.getString(RomTransferWorker.KEY_LOCAL_PATH)?.let { addTag("$TAG_PATH$it") } }
            .build()
        tracker.remove(key) // un-pause if previously paused
        // KEEP: a transfer that's already queued/running is never restarted by a later scan.
        wm.enqueueUniqueWork(key, ExistingWorkPolicy.KEEP, req)
    }

    /**
     * "Stop syncing": cancels the running sync pass and every queued/running transfer. Partial
     * downloads keep their `.part` files, so the next Sync Now resumes instead of restarting.
     * Scheduled background syncs stay scheduled (change the interval to Manual to stop those).
     */
    fun stopAll() {
        wm.cancelUniqueWork(WORK_SYNC_NOW)
        wm.cancelUniqueWork(WORK_LOCAL_SCAN)
        wm.cancelUniqueWork(WORK_SAVES)
        wm.cancelAllWorkByTag(TAG_TRANSFER)
        // A periodic pass may be mid-run: cancel it, then put the schedule back for later.
        wm.cancelUniqueWork(WORK_PERIODIC)
        schedulePeriodic()
        tracker.clear()
    }

    /** Cancels queued ROM downloads whose ROM isn't in [keep] (stale plans from earlier runs). */
    fun cancelDownloadsExcept(keep: Set<Long>) {
        val infos = runCatching { wm.getWorkInfosByTag(TAG_TRANSFER).get() }.getOrDefault(emptyList())
        infos.filter { !it.state.isFinished }.forEach { info ->
            val key = info.tags.firstOrNull { it.startsWith(TAG_KEY) }?.removePrefix(TAG_KEY) ?: return@forEach
            val romId = key.removePrefix("dl-").toLongOrNull()
            if (key.startsWith("dl-") && romId != null && romId !in keep) wm.cancelUniqueWork(key)
        }
    }

    /** Pausing cancels the worker but keeps the `.part` file, so resuming continues via Range. */
    fun pause(item: TransferItem) {
        wm.cancelUniqueWork(item.key)
        tracker.upsert(item.copy(state = TransferState.PAUSED, bytesPerSecond = 0))
    }

    fun cancel(item: TransferItem) {
        wm.cancelUniqueWork(item.key)
        tracker.remove(item.key)
    }

    fun resolveConflict(conflictId: Long, choice: ConflictResolution) {
        val req = OneTimeWorkRequestBuilder<ConflictResolutionWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(workDataOf(ConflictResolutionWorker.KEY_ID to conflictId, ConflictResolutionWorker.KEY_CHOICE to choice.name))
            .build()
        wm.enqueueUniqueWork("conflict-$conflictId", ExistingWorkPolicy.KEEP, req)
    }

    fun observeConflictWork(conflictId: Long): Flow<WorkInfo?> =
        wm.getWorkInfosForUniqueWorkFlow("conflict-$conflictId").map { it.lastOrNull() }

    /** Live transfer queue = WorkManager state + per-worker progress + locally paused items. */
    fun observeTransfers(): Flow<List<TransferItem>> =
        wm.getWorkInfosByTagFlow(TAG_TRANSFER).combine(tracker.items) { infos, paused ->
            val active = infos.filter { !it.state.isFinished || it.state == WorkInfo.State.FAILED }
                .mapNotNull { info -> info.toTransferItem() }
                .filter { it.key !in paused }
                .distinctBy { it.key }
            (active + paused.values).sortedWith(compareBy({ it.state != TransferState.RUNNING }, { it.title }))
        }

    /** True while any sync pass (not individual transfers) is running, with its current phase. */
    fun observeSyncRunning(): Flow<Pair<Boolean, String?>> = wm.getWorkInfosByTagFlow(TAG_SYNC).map { infos ->
        val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        (running != null) to running?.progress?.getString(KEY_PHASE)
    }

    private fun WorkInfo.toTransferItem(): TransferItem? {
        fun tag(prefix: String) = tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
        val key = tag(TAG_KEY) ?: return null
        val total = progress.getLong(KEY_TOTAL, tag(TAG_SIZE)?.toLongOrNull() ?: 0L)
        return TransferItem(
            key = key,
            title = tag(TAG_TITLE) ?: key,
            platformSlug = tag(TAG_PLATFORM) ?: "",
            direction = runCatching { TransferDirection.valueOf(tag(TAG_DIRECTION)!!) }.getOrDefault(TransferDirection.DOWNLOAD),
            bytesDone = progress.getLong(KEY_DONE, 0L),
            totalBytes = total,
            bytesPerSecond = progress.getLong(KEY_SPEED, 0L),
            state = when (state) {
                WorkInfo.State.RUNNING -> TransferState.RUNNING
                WorkInfo.State.FAILED -> TransferState.FAILED
                else -> TransferState.QUEUED
            },
            error = outputData.getString(KEY_ERROR),
            romId = key.removePrefix("dl-").toLongOrNull()?.takeIf { key.startsWith("dl-") },
            localPath = tag(TAG_PATH),
        )
    }

    companion object {
        const val WORK_SYNC_NOW = "sync-now"
        const val WORK_PERIODIC = "sync-periodic"
        const val WORK_LOCAL_SCAN = "sync-local-scan"
        const val WORK_SAVES = "sync-saves"
        const val TAG_SYNC = "sync"
        const val TAG_TRANSFER = "rom-transfer"
        const val TAG_KEY = "key:"
        const val TAG_TITLE = "title:"
        const val TAG_PLATFORM = "platform:"
        const val TAG_DIRECTION = "direction:"
        const val TAG_SIZE = "size:"
        const val TAG_PATH = "path:"
        const val KEY_PHASE = "phase"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_SPEED = "speed"
        const val KEY_ERROR = "error"
    }
}
