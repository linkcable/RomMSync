package com.rommsync.app.sync.worker

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.rommsync.app.data.local.entity.SyncLogType
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.isTransient
import com.rommsync.app.sync.Notifications
import com.rommsync.app.sync.SaveSyncEngine
import com.rommsync.app.sync.SyncLogger
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/** Negotiates and transfers saves for every enabled emulator profile. Conflicts are never auto-resolved. */
@HiltWorker
class SaveSyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val prefs: SecurePrefs,
    private val engine: SaveSyncEngine,
    private val notifications: Notifications,
    private val logger: SyncLogger,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!prefs.current.isConfigured || !prefs.current.saveSyncEnabled) return Result.success()
        runCatching { setForeground(getForegroundInfo()) }
        return try {
            val r = engine.syncAll { setProgressAsync(workDataOf(SyncScheduler.KEY_PHASE to it)) }
            if (r.uploaded + r.downloaded + r.conflicts > 0) {
                logger.log(SyncLogType.INFO, "Saves synced",
                    "${r.uploaded} uploaded, ${r.downloaded} downloaded, ${r.conflicts} need review" +
                        if (r.failed > 0) ", ${r.failed} failed" else "")
            }
            prefs.update { it.copy(lastSyncAt = System.currentTimeMillis()) }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            logger.error("Save sync failed", t)
            if (t.isTransient() && runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }

    override suspend fun getForegroundInfo() = ForegroundInfo(
        Notifications.SYNC_NOTIFICATION_ID + 1,
        notifications.syncNotification("Syncing saves…"),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )
}
