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
import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.PendingTransferDao
import com.rommsync.app.data.local.entity.ConflictResolution
import com.rommsync.app.data.local.entity.PendingTransferEntity
import com.rommsync.app.data.local.entity.LocalRomEntity
import com.rommsync.app.data.local.entity.RomManifestEntity
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.sync.TransferDirection
import com.rommsync.app.sync.TransferItem
import com.rommsync.app.sync.TransferState
import com.rommsync.app.sync.TransferTracker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    private val pendingDao: PendingTransferDao,
    private val localDao: LocalRomDao,
) {
    private val wm get() = WorkManager.getInstance(context)

    /** Background scope for queue bookkeeping (DB + WorkManager queries off the main thread). */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pumpLock = Mutex()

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

    fun keyFor(rom: RomManifestEntity) = "dl-${rom.romId}"
    fun keyFor(local: LocalRomEntity) = "ul-${local.path.hashCode().toUInt()}"

    /** Queues a ROM download; it starts when one of the N transfer slots is free. */
    fun enqueueDownload(rom: RomManifestEntity) = queue(
        PendingTransferEntity(
            key = keyFor(rom), direction = TransferDirection.DOWNLOAD.name, romId = rom.romId, localPath = null,
            title = rom.title, platformSlug = rom.platformSlug, sizeBytes = rom.fileSize,
        ),
    )

    fun keyForAddOns(romId: Long) = "$KEY_ADD_ONS$romId"

    /** Queues the updates and DLC a game on this device is missing. */
    fun enqueueAddOns(rom: RomManifestEntity, bytes: Long) = queue(
        PendingTransferEntity(
            key = keyForAddOns(rom.romId), direction = TransferDirection.DOWNLOAD.name, romId = rom.romId, localPath = null,
            title = "${rom.title}: updates and DLC", platformSlug = rom.platformSlug, sizeBytes = bytes,
        ),
    )

    /**
     * Downloads games the user picked. The pick is remembered until each game arrives, so an
     * interrupted download is picked up again by later syncs, and it needs no further approval.
     */
    fun downloadSelected(roms: List<RomManifestEntity>) {
        prefs.update {
            it.copy(
                selectedRomIds = it.selectedRomIds + roms.map { r -> r.romId },
                approvedTransferKeys = it.approvedTransferKeys + roms.map(::keyFor),
            )
        }
        roms.forEach(::enqueueDownload)
    }

    fun deselect(romId: Long) {
        if (romId in prefs.current.selectedRomIds) prefs.update { it.copy(selectedRomIds = it.selectedRomIds - romId) }
    }

    /** Switches between mirroring the whole library and downloading only picked games. */
    fun setDownloadOnlySelected(on: Boolean) {
        prefs.update { it.copy(downloadOnlySelected = on, pendingBulkDownload = null, pendingTransferKeys = emptySet(), bulkDownloadApproved = false) }
        // Whole-library downloads stop; their `.part` files stay so picking the game later resumes it.
        if (on) scope.launch {
            cancelDownloadsExcept(prefs.current.selectedRomIds)
            pendingDao.downloads().filter { it.key.startsWith(KEY_ADD_ONS) }.forEach { pendingDao.delete(it.key) }
            activeTransfers().mapNotNull { it.keyTag() }.filter { it.startsWith(KEY_ADD_ONS) }.forEach(wm::cancelUniqueWork)
        }
    }

    fun enqueueUpload(local: LocalRomEntity) = queue(
        PendingTransferEntity(
            key = keyFor(local), direction = TransferDirection.UPLOAD.name, romId = null,
            localPath = local.path, title = local.fileName, platformSlug = local.platformSlug, sizeBytes = local.sizeBytes,
        ),
    )

    private fun queue(item: PendingTransferEntity) {
        tracker.remove(item.key) // un-pause if previously paused
        scope.launch {
            pendingDao.insert(item)
            pump()
        }
    }

    /**
     * Moves queued transfers into WorkManager until [AppSettings.maxConcurrentTransfers] are
     * active. Called whenever something is queued, a transfer finishes, or the app starts.
     *
     * @param finishingId a transfer worker that is about to return; it still shows as RUNNING
     *   in WorkManager, so it's excluded from the active count to free its slot immediately.
     */
    suspend fun pump(finishingId: java.util.UUID? = null) = pumpLock.withLock {
        val active = activeTransfers().filter { it.id != finishingId }
        val activeKeys = active.mapNotNull { it.keyTag() }.toSet()
        val waitingToRetry = active.filter { it.waitsToRetry }.mapNotNull { it.keyTag() }.toSet()
        var slots = TransferTracker.freeSlots(prefs.current.maxConcurrentTransfers, active.size - waitingToRetry.size, waitingToRetry.size)
        for (item in pendingDao.next(maxOf(slots, 0) + 20)) {
            if (item.key in waitingToRetry) { // asked for again: try now, in the slot it already has
                pendingDao.delete(item.key)
                startWork(item, ExistingWorkPolicy.REPLACE)
                continue
            }
            if (slots <= 0) continue
            pendingDao.delete(item.key)
            if (item.key in activeKeys) continue // already running (e.g. re-requested by a later scan)
            startWork(item)
            slots--
        }
    }

    private fun activeTransfers(): List<WorkInfo> =
        runCatching { wm.getWorkInfosByTag(TAG_TRANSFER).get() }.getOrDefault(emptyList()).filter { !it.state.isFinished }

    private val WorkInfo.waitsToRetry get() = state == WorkInfo.State.ENQUEUED && runAttemptCount > 0

    private fun WorkInfo.keyTag(): String? = tags.firstOrNull { it.startsWith(TAG_KEY) }?.removePrefix(TAG_KEY)

    private fun startWork(item: PendingTransferEntity, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val direction = TransferDirection.valueOf(item.direction)
        val input = androidx.work.Data.Builder()
            .putString(RomTransferWorker.KEY_KEY, item.key)
            .putString(RomTransferWorker.KEY_TITLE, item.title)
            .putString(RomTransferWorker.KEY_DIRECTION, item.direction)
            .putLong(RomTransferWorker.KEY_SIZE, item.sizeBytes)
            .apply {
                item.romId?.let { putLong(RomTransferWorker.KEY_ROM_ID, it) }
                item.localPath?.let { putString(RomTransferWorker.KEY_LOCAL_PATH, it) }
            }
            .build()
        val req = OneTimeWorkRequestBuilder<RomTransferWorker>()
            .setConstraints(networkConstraints(requireStorage = direction == TransferDirection.DOWNLOAD))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(input)
            .addTag(TAG_TRANSFER)
            .addTag("$TAG_KEY${item.key}")
            .addTag("$TAG_TITLE${item.title}")
            .addTag("$TAG_PLATFORM${item.platformSlug}")
            .addTag("$TAG_DIRECTION${item.direction}")
            .addTag("$TAG_SIZE${item.sizeBytes}")
            .apply { item.localPath?.let { addTag("$TAG_PATH$it") } }
            .build()
        // KEEP: a transfer that's already queued/running is never restarted by a later scan.
        wm.enqueueUniqueWork(item.key, policy, req)
    }

    /**
     * Upgrade path / safety net: if more than N transfers are active (0.0.2 started everything at
     * once), move the extra ones back into the queue. Their `.part` files are kept, so they
     * resume from where they stopped when their turn comes.
     */
    fun rebalance() = scope.launch {
        pumpLock.withLock {
            val max = prefs.current.maxConcurrentTransfers
            val active = activeTransfers().sortedBy { if (it.state == WorkInfo.State.RUNNING) 0 else 1 }
            active.drop(max).forEach { info ->
                val t = info.toTransferItem() ?: return@forEach
                pendingDao.insert(
                    PendingTransferEntity(
                        key = t.key, direction = t.direction.name, romId = t.romId, localPath = t.localPath,
                        title = t.title, platformSlug = t.platformSlug, sizeBytes = t.totalBytes,
                    ),
                )
                wm.cancelUniqueWork(t.key)
            }
        }
        pump()
    }

    /**
     * "Stop syncing": cancels the running sync pass and every queued/running transfer. Partial
     * downloads keep their `.part` files, so the next Sync Now resumes instead of restarting.
     * Scheduled background syncs stay scheduled (change the interval to Manual to stop those).
     */
    fun stopAll() {
        scope.launch { pendingDao.clear() }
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
    suspend fun cancelDownloadsExcept(keep: Set<Long>) {
        pendingDao.downloads().filter { it.key.startsWith("dl-") && it.romId != null && it.romId !in keep }.forEach { pendingDao.delete(it.key) }
        val infos = runCatching { wm.getWorkInfosByTag(TAG_TRANSFER).get() }.getOrDefault(emptyList())
        infos.filter { !it.state.isFinished }.forEach { info ->
            val key = info.tags.firstOrNull { it.startsWith(TAG_KEY) }?.removePrefix(TAG_KEY) ?: return@forEach
            val romId = key.removePrefix("dl-").toLongOrNull()
            if (key.startsWith("dl-") && romId != null && romId !in keep) wm.cancelUniqueWork(key)
        }
    }

    /** Cancels queued, running and paused uploads of files that no longer need one. */
    suspend fun cancelUploads(locals: List<LocalRomEntity>) {
        val active = activeTransfers().mapNotNull { it.keyTag() }.toSet()
        locals.map(::keyFor).forEach { key ->
            pendingDao.delete(key)
            tracker.remove(key)
            if (key in active) wm.cancelUniqueWork(key)
        }
    }

    /** Pausing cancels the worker but keeps the `.part` file, so resuming continues via Range. */
    fun pause(item: TransferItem) {
        wm.cancelUniqueWork(item.key)
        tracker.upsert(item.copy(state = TransferState.PAUSED, bytesPerSecond = 0))
        scope.launch { pendingDao.delete(item.key); pump() }
    }

    fun cancel(item: TransferItem) {
        wm.cancelUniqueWork(item.key)
        item.romId?.let(::deselect)
        tracker.remove(item.key)
        scope.launch {
            if (item.state == TransferState.FAILED) dismissFailures { it.keyTag() == item.key }
            else if (item.direction == TransferDirection.UPLOAD) item.localPath?.let { localDao.setUploadCancelled(it) }
            pendingDao.delete(item.key); pump()
        }
    }

    fun clearFailed() { scope.launch { dismissFailures { true } } }

    /** WorkManager keeps failed work for days and can't delete a single entry, so hide it by id. */
    private fun dismissFailures(which: (WorkInfo) -> Boolean) {
        val failed = runCatching { wm.getWorkInfosByTag(TAG_TRANSFER).get() }.getOrDefault(emptyList())
            .filter { it.state == WorkInfo.State.FAILED }
        val known = failed.map { it.id.toString() }.toSet()
        val cleared = failed.filter(which).map { it.id.toString() }
        prefs.update { it.copy(dismissedFailures = it.dismissedFailures.intersect(known) + cleared) }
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

    /**
     * Live transfer queue: running/retrying transfers (WorkManager + progress), then the waiting
     * queue in order, then paused and failed items.
     */
    fun observeTransfers(): Flow<List<TransferItem>> =
        combine(
            wm.getWorkInfosByTagFlow(TAG_TRANSFER), pendingDao.observeAll(), tracker.items,
            prefs.settings.map { it.dismissedFailures }.distinctUntilChanged(), tracker.retryReasons,
        ) { infos, pending, paused, dismissed, reasons ->
            val active = infos.filter { !it.state.isFinished || (it.state == WorkInfo.State.FAILED && it.id.toString() !in dismissed) }
                .mapNotNull { info -> info.toTransferItem()?.let { if (info.waitsToRetry) it.copy(error = reasons[it.key] ?: "The last try didn't finish.") else it } }
                .filter { it.key !in paused }
                .distinctBy { it.key }
            val activeKeys = active.map { it.key }.toSet()
            val waiting = pending.filter { it.key !in activeKeys && it.key !in paused }.map { p ->
                TransferItem(
                    key = p.key, title = p.title, platformSlug = p.platformSlug,
                    direction = runCatching { TransferDirection.valueOf(p.direction) }.getOrDefault(TransferDirection.DOWNLOAD),
                    totalBytes = p.sizeBytes, state = TransferState.QUEUED, romId = p.romId, localPath = p.localPath,
                )
            }
            val order = mapOf(TransferState.RUNNING to 0, TransferState.QUEUED to 1, TransferState.PAUSED to 2, TransferState.FAILED to 3)
            (active.sortedBy { order[it.state] } + waiting + paused.values).sortedBy { order[it.state] }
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
            romId = key.removePrefix("dl-").removePrefix(KEY_ADD_ONS).toLongOrNull()?.takeIf { !key.startsWith("ul-") },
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
        /** Key prefix of update/DLC downloads (`dl-` is a whole game). */
        const val KEY_ADD_ONS = "ad-"
        const val KEY_PHASE = "phase"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_SPEED = "speed"
        const val KEY_ERROR = "error"
    }
}
