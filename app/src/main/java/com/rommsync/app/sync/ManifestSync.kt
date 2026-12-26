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
        val empty = HashSet<Long>()
        var offset = 0
        var total: Int? = null
        while (true) {
            coroutineContext.ensureActive()
            val page = RommParsers.romPage(api.roms(limit = pageSize, offset = offset))
            if (total == null) total = page.total
            romDao.mergePage(page.items, page.files)
            page.items.mapTo(seen) { it.romId }
            page.items.filter { it.hiddenReason == RomMatching.HIDDEN_EMPTY }.mapTo(empty) { it.romId }
            offset += page.items.size
            onProgress(offset, total)
            val done = page.items.size < pageSize || (total != null && offset >= total)
            if (done || page.items.isEmpty()) break
        }
        val stale = romDao.allIds().filterNot { it in seen }
        stale.chunked(500).forEach { romDao.deleteByIds(it) }
        updateHidden(empty)
        return seen.size
    }

    /** Hides empty entries and ones whose file is gone but whose game lives on in another entry. */
    private suspend fun updateHidden(empty: Set<Long>) {
        val roms = romDao.all().map { it.copy(hiddenReason = if (it.romId in empty) RomMatching.HIDDEN_EMPTY else null) }
        val replaced = RomMatching.replacedIds(roms) - empty
        roms.map { it.romId }.groupBy {
            when (it) { in empty -> RomMatching.HIDDEN_EMPTY; in replaced -> RomMatching.HIDDEN_REPLACED; else -> null }
        }.forEach { (reason, ids) -> ids.chunked(500).forEach { romDao.setHidden(it, reason) } }
    }

    companion object { const val PAGE_SIZE = 1000 }
}
