package com.rommsync.app.sync

import android.os.FileObserver
import android.util.Log
import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.sync.worker.SyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Watches every mapped platform ROM folder while the app process is alive and triggers a local
 * reconciliation after a quiet period. The debounce (4 s) plus [HashAndTitleIdUtil.awaitStable]
 * means a 10 GB copy over USB is only processed once it has finished.
 *
 * FileObserver doesn't survive process death, so the periodic WorkManager scan remains the
 * safety net.
 */
@Singleton
class RomDirectoryWatcher @Inject constructor(
    private val platformDao: PlatformDao,
    private val paths: LocalPaths,
    private val prefs: SecurePrefs,
    private val scheduler: SyncScheduler,
) {
    private val observers = mutableListOf<FileObserver>()
    private var debounceJob: Job? = null
    private lateinit var scope: CoroutineScope

    suspend fun start(scope: CoroutineScope) {
        this.scope = scope
        stop()
        if (!prefs.current.isConfigured || !prefs.current.mirrorRomsEnabled) return
        val dirs = platformDao.getAll().let { all ->
            all.filter { it.mirrorEnabled }.flatMap { listOf(paths.romDir(it)) + paths.extraRomDirs(it, all) }
        }.filter { it.isDirectory }.distinct().flatMap { dir ->
            // `updates` and `dlc` folders beside Switch games are synced too.
            listOf(dir) + dir.listFiles { f -> f.isDirectory && SwitchContent.kindOfFolders(listOf(f.name)) != null }.orEmpty()
        }
        synchronized(observers) {
            for (dir in dirs) {
                val obs = object : FileObserver(dir, MASK) {
                    override fun onEvent(event: Int, path: String?) {
                        if (path == null || path.endsWith(".part") || path.startsWith(".")) return
                        onChange()
                    }
                }
                obs.startWatching()
                observers += obs
            }
        }
        Log.i(TAG, "Watching ${dirs.size} ROM folders")
    }

    fun stop() = synchronized(observers) {
        observers.forEach { it.stopWatching() }
        observers.clear()
    }

    private fun onChange() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            scheduler.scheduleLocalScan()
        }
    }

    private companion object {
        const val TAG = "RomDirWatcher"
        const val DEBOUNCE_MS = 4_000L
        const val MASK = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.DELETE or FileObserver.MOVED_FROM or FileObserver.CREATE
    }

}
