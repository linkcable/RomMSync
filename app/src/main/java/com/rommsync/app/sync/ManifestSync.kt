package com.rommsync.app.sync

import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import retrofit2.HttpException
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
     * Listing every file of every game takes RomM most of a minute for a library with a few huge
     * folder games, so files are only fetched for games that are new or changed.
     *
     * @param full fetch every game's files again. RomM doesn't mark a game as changed when files
     *   inside it are renamed, so this is needed now and then.
     * @return number of ROMs on the server
     */
    suspend fun refreshRoms(full: Boolean = false, pageSize: Int = PAGE_SIZE, onProgress: (Int, Int?) -> Unit = { _, _ -> }): Int {
        val seen = HashSet<Long>()
        val empty = HashSet<Long>()
        var offset = 0
        var total: Int? = null
        while (true) {
            coroutineContext.ensureActive()
            var page = RommParsers.romPage(api.roms(limit = pageSize, offset = offset, withFiles = full))
            if (total == null) total = page.total
            page.items.mapTo(seen) { it.romId }
            if (full || page.files.isNotEmpty()) { // older RomM versions always list the files
                romDao.mergePage(page.items, page.files)
            } else {
                val known = page.items.map { it.romId }.chunked(500).flatMap { romDao.byIds(it) }.associateBy { it.romId }
                val changed = page.items.filterNot { r -> known[r.romId]?.let { RomMatching.sameEntry(it, r) } == true }
                if (changed.size > MAX_SINGLE_FETCHES) {
                    page = RommParsers.romPage(api.roms(limit = pageSize, offset = offset))
                    page.items.mapTo(seen) { it.romId }
                    romDao.mergePage(page.items, page.files)
                } else changed.forEach { if (!refreshRom(it.romId)) seen -= it.romId }
            }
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

    /** Fetches one game with its files. Returns false if the server no longer has it. */
    suspend fun refreshRom(romId: Long): Boolean {
        val json = try { api.rom(romId) } catch (e: HttpException) { if (e.code() == 404) return false else throw e }
        val fresh = RommParsers.romPage(JsonArray(listOf(json)))
        romDao.mergePage(fresh.items, fresh.files)
        return true
    }

    /** Hides empty entries and ones whose file is gone but whose game lives on in another entry. */
    private suspend fun updateHidden(empty: Set<Long>) {
        val roms = romDao.all().map { it.copy(hiddenReason = if (it.romId in empty) RomMatching.HIDDEN_EMPTY else null) }
        val replaced = RomMatching.replacedIds(roms) - empty
        roms.map { it.romId }.groupBy {
            when (it) { in empty -> RomMatching.HIDDEN_EMPTY; in replaced -> RomMatching.HIDDEN_REPLACED; else -> null }
        }.forEach { (reason, ids) -> ids.chunked(500).forEach { romDao.setHidden(it, reason) } }
    }

    companion object {
        const val PAGE_SIZE = 1000
        /** With more changed games than this on a page, one big request beats many small ones. */
        const val MAX_SINGLE_FETCHES = 50
    }
}
