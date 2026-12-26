package com.rommsync.app.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.rommsync.app.MainActivity
import com.rommsync.app.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Notifications @Inject constructor(@ApplicationContext private val context: Context) {

    fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CH_TRANSFERS, context.getString(R.string.channel_transfers), NotificationManager.IMPORTANCE_LOW)
                    .apply { description = context.getString(R.string.channel_transfers_desc) },
                NotificationChannel(CH_CONFLICTS, context.getString(R.string.channel_conflicts), NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = context.getString(R.string.channel_conflicts_desc) },
                NotificationChannel(CH_SYNC, context.getString(R.string.channel_sync), NotificationManager.IMPORTANCE_MIN)
                    .apply { description = context.getString(R.string.channel_sync_desc) },
                NotificationChannel(CH_UPDATES, context.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = context.getString(R.string.channel_updates_desc) },
            ),
        )
    }

    /** Foreground notification for a long transfer (required by WorkManager setForeground). */
    fun transferNotification(title: String, text: String, progress: Float?, cancelIntent: PendingIntent?) =
        NotificationCompat.Builder(context, CH_TRANSFERS)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openAppIntent())
            .apply {
                if (progress == null) setProgress(0, 0, true) else setProgress(1000, (progress * 1000).toInt(), false)
                cancelIntent?.let { addAction(0, "Cancel", it) }
            }
            .build()

    fun syncNotification(text: String) =
        NotificationCompat.Builder(context, CH_SYNC)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle("RomMSync")
            .setContentText(text)
            .setOngoing(true)
            .setProgress(0, 0, true)
            .setContentIntent(openAppIntent())
            .build()

    /** "Save Conflict Needs Review — [Game Title]", deep-linking straight to the review screen. */
    fun notifyConflict(conflictId: Long, gameTitle: String, emulator: String) {
        if (!canPost()) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("rommsync://conflicts/$conflictId"), context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            context, conflictId.toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CH_CONFLICTS)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle("Save Conflict Needs Review — $gameTitle")
            .setContentText("$emulator: this device and the server both changed. Nothing was overwritten.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "$emulator: the save changed on this device and on the server since the last sync. " +
                    "Neither copy was overwritten. Tap to compare and choose which to keep.",
            ))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(context).notify(CONFLICT_BASE + conflictId.toInt(), n)
    }

    /** Returns false if notifications are off, so it can be shown once they're allowed. */
    fun notifyUpdate(version: String): Boolean {
        if (!canPost()) return false
        val n = NotificationCompat.Builder(context, CH_UPDATES)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle("RomMSync $version is available")
            .setContentText("Open the app to update.")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        NotificationManagerCompat.from(context).notify(UPDATE_NOTIFICATION_ID, n)
        return true
    }

    fun cancelConflict(conflictId: Long) =
        NotificationManagerCompat.from(context).cancel(CONFLICT_BASE + conflictId.toInt())

    private fun canPost() = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val CH_TRANSFERS = "transfers"
        const val CH_CONFLICTS = "conflicts"
        const val CH_SYNC = "sync"
        const val CH_UPDATES = "updates"
        private const val UPDATE_NOTIFICATION_ID = 1002
        const val SYNC_NOTIFICATION_ID = 1001
        private const val CONFLICT_BASE = 50_000
    }
}
