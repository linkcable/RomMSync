package com.rommsync.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.sync.Notifications
import com.rommsync.app.sync.ProfileSeeder
import com.rommsync.app.sync.RomDirectoryWatcher
import com.rommsync.app.sync.worker.SyncScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidApp
class RomMSyncApp : Application(), Configuration.Provider, ImageLoaderFactory {

    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var notifications: Notifications
    @Inject lateinit var seeder: ProfileSeeder
    @Inject lateinit var watcher: RomDirectoryWatcher
    @Inject lateinit var scheduler: SyncScheduler
    @Inject lateinit var prefs: SecurePrefs
    @Inject lateinit var updater: com.rommsync.app.update.AppUpdater
    @Inject lateinit var okHttp: OkHttpClient

    /** Process-wide scope for watchers and one-off startup work. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        notifications.createChannels()
        // Until the user has chosen a ROMs folder, drop any queued ROM transfers (e.g. the
        // full-library download 0.0.1 started into a guessed folder) before WorkManager resumes them.
        if (!prefs.current.romRootConfirmed) {
            androidx.work.WorkManager.getInstance(this).cancelAllWorkByTag(SyncScheduler.TAG_TRANSFER)
        }
        appScope.launch {
            runCatching { seeder.seedIfNeeded() }
            scheduler.schedulePeriodic()
        }
        // Enforce the simultaneous-transfer limit (moves 0.0.2's all-at-once downloads into the
        // queue) and keep the queue flowing while the process is alive.
        if (prefs.current.romRootConfirmed) scheduler.rebalance()
        appScope.launch {
            androidx.work.WorkManager.getInstance(this@RomMSyncApp).getWorkInfosByTagFlow(SyncScheduler.TAG_TRANSFER)
                .map { infos -> infos.count { !it.state.isFinished } }
                .distinctUntilChanged()
                .collect { scheduler.pump() }
        }
        appScope.launch {
            prefs.settings.map { it.maxConcurrentTransfers }.distinctUntilChanged().collect { scheduler.rebalance() }
        }

        appScope.launch {
            prefs.settings.map { it.checkForUpdates }.distinctUntilChanged().collect { on ->
                com.rommsync.app.update.UpdateCheckWorker.schedule(this@RomMSyncApp, on)
                if (on) updater.check(quiet = true)
            }
        }

        // Restart folder watchers whenever the server/mirror settings change.
        appScope.launch {
            prefs.settings.map { Triple(it.isConfigured, it.mirrorRomsEnabled, it.romRoot) }
                .distinctUntilChanged()
                .collect { watcher.start(appScope) }
        }
    }

    /** Cover art goes through the authenticated client so server-hosted covers load over Tailscale. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(okHttp)
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("covers")).maxSizeBytes(256L * 1024 * 1024).build() }
        .crossfade(true)
        .build()
}
