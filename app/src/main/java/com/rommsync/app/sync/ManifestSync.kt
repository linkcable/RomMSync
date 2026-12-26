package com.rommsync.app.sync

import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import kotlinx.coroutines.ensureActive
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** Pulls the server's platform list and full ROM index into Room. */
@Singleton
class ManifestSync @Inject constructor(
    private val api: RommApi,
    private val platformDao: PlatformDao,
    private val romDao: RomManifestDao,
) {
    suspend fun refreshPlatforms(): List<PlatformEntity> {
        val fresh = RommParsers.platforms(api.platforms())
        platformDao.mergeFromServer(fresh)
        return platformDao.getAll()
    }

    /**
     * Pages through `GET /api/roms`. Rows the server no longer has are removed only after every
     * page arrived, so a dropped connection mid-refresh can't wipe the cache.
     *
     * @return number of ROMs on the server
     */
    suspend fun refreshRoms(pageSize: Int = PAGE_SIZE, onProgress: (Int, Int?) -> Unit = { _, _ -> }): Int {
        val seen = HashSet<Long>()
        var offset = 0
        var total: Int? = null
        while (true) {
            coroutineContext.ensureActive()
            val page = RommParsers.romPage(api.roms(limit = pageSize, offset = offset))
            if (total == null) total = page.total
            romDao.mergePage(page.items, page.files)
            page.items.mapTo(seen) { it.romId }
            offset += page.items.size
            onProgress(offset, total)
            val done = page.items.size < pageSize || (total != null && offset >= total)
            if (done || page.items.isEmpty()) break
        }
        val stale = romDao.allIds().filterNot { it in seen }
        stale.chunked(500).forEach { romDao.deleteByIds(it) }
        return seen.size
    }

    companion object { const val PAGE_SIZE = 1000 }
}

/** Resolves where each platform's ROMs live on this device. */
@Singleton
class LocalPaths @Inject constructor(private val prefs: SecurePrefs) {
    fun romDir(platform: PlatformEntity): File =
        File(platform.localRomDir ?: File(prefs.current.romRoot, platform.fsSlug).absolutePath)

    /** Files we never treat as ROMs. */
    fun isIgnored(f: File): Boolean {
        val n = f.name
        if (n.startsWith('.') || n.endsWith(".part") || n.contains(".rommsync-")) return true
        val ext = f.extension.lowercase()
        return f.isFile && ext in IGNORED_EXTENSIONS
    }

    private companion object {
        val IGNORED_EXTENSIONS = setOf(
            "txt", "nfo", "md", "pdf", "jpg", "jpeg", "png", "gif", "webp", "bmp", "xml", "json",
            "db", "ini", "cfg", "log", "dat", "srm", "sav", "state", "mcr", "bak", "tmp", "lnk", "url",
        )
    }
}
