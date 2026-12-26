package com.rommsync.app.sync.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.rommsync.app.data.local.entity.ConflictResolution
import com.rommsync.app.data.remote.humanMessage
import com.rommsync.app.data.remote.isTransient
import com.rommsync.app.sync.ConflictResolver
import com.rommsync.app.sync.SyncLogger
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/** Applies a user-chosen conflict resolution in the background so it survives leaving the screen. */
@HiltWorker
class ConflictResolutionWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val resolver: ConflictResolver,
    private val logger: SyncLogger,
    private val notifications: com.rommsync.app.sync.Notifications,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_ID, -1)
        val choice = runCatching { ConflictResolution.valueOf(inputData.getString(KEY_CHOICE)!!) }.getOrNull()
            ?: return Result.failure()
        return try {
            resolver.resolve(id, choice)
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (t.isTransient() && runAttemptCount < 3) return Result.retry()
            logger.error("Could not resolve conflict", t)
            Result.failure(workDataOf(SyncScheduler.KEY_ERROR to t.humanMessage()))
        }
    }

    /** Needed for expedited work on Android 11 and below. */
    override suspend fun getForegroundInfo() = androidx.work.ForegroundInfo(
        com.rommsync.app.sync.Notifications.SYNC_NOTIFICATION_ID + 2,
        notifications.syncNotification("Applying your save choice…"),
        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
    )

    companion object {
        const val KEY_ID = "conflict_id"
        const val KEY_CHOICE = "choice"
    }
}
