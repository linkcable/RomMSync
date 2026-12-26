package com.rommsync.app.sync

import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.entity.LocalRomEntity
import com.rommsync.app.data.local.entity.LocalRomStatus
import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.local.entity.RomManifestEntity
import com.rommsync.app.data.local.entity.SyncLogType
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import kotlinx.coroutines.ensureActive
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** Output of a reconciliation pass: work the caller should enqueue. */
data class ReconcilePlan(val toDownload: List<RomManifestEntity>, val toUpload: List<LocalRomEntity>)

/**
 * The two-way diff between the cached server manifest and local ROM folders.
 *
 * Dedup order for each local file (cheapest first, so multi-GB files are hashed only if needed):
 *  1. Already linked and unchanged → keep.
 *  2. Same platform + same file name + same size → link (no hashing).
 *  3. Hash (MD5/SHA-1) → match against the manifest, any file name → link.
 *  4. Title ID (Switch/3DS/PS serials) on the same platform → link.
 *  5. Ask the server (`/api/roms/by-hash`) in case the manifest is stale → link.
 *  6. Otherwise → upload.
 */
@Singleton
class RomReconciler @Inject constructor(
    private val api: RommApi,
    private val platformDao: PlatformDao,
    private val romDao: RomManifestDao,
    private val localDao: LocalRomDao,
    private val paths: LocalPaths,
    private val logger: SyncLogger,
) {
    suspend fun reconcile(onPhase: (String) -> Unit): ReconcilePlan {
        val toDownload = ArrayList<RomManifestEntity>()
        val toUpload = ArrayList<LocalRomEntity>()
        for (platform in platformDao.getAll().filter { it.mirrorEnabled }) {
            coroutineContext.ensureActive()
            onPhase("Scanning ${platform.name}")
            val dir = paths.romDir(platform)
            val server = romDao.byPlatform(platform.platformId)
            if (!dir.isDirectory && server.isEmpty()) continue

            val seenPaths = ArrayList<String>()
            val entries = dir.listFiles()?.filterNot(paths::isIgnored).orEmpty()
            for (f in entries) {
                coroutineContext.ensureActive()
                seenPaths += f.absolutePath
                val result = reconcileLocal(platform, f, server) ?: continue
                if (result.status == LocalRomStatus.UNMATCHED) toUpload += result
            }
            if (seenPaths.isNotEmpty()) localDao.pruneMissing(platform.platformId, seenPaths) else localDao.clearPlatform(platform.platformId)

            // Links whose file vanished (user deleted it) are cleared so the ROM is pulled again.
            server.filter { it.localPath != null && !File(it.localPath).exists() }.forEach { romDao.unlinkPath(it.localPath!!) }

            val refreshed = romDao.byPlatform(platform.platformId)
            refreshed.filter { it.localPath == null && !File(dir, it.fileName).exists() }.forEach { toDownload += it }
        }
        return ReconcilePlan(toDownload, toUpload)
    }

    /** Returns the updated local entity, or null if the file isn't stable yet. */
    suspend fun reconcileLocal(platform: PlatformEntity, f: File, server: List<RomManifestEntity>): LocalRomEntity? {
        val size = if (f.isDirectory) HashAndTitleIdUtil.dirSize(f) else f.length()
        val mtime = f.lastModified()
        val cached = localDao.byPath(f.absolutePath)
        val unchanged = cached != null && cached.sizeBytes == size && cached.lastModified == mtime

        // 1. Already linked/handled and unchanged.
        if (unchanged && cached!!.status in setOf(LocalRomStatus.LINKED, LocalRomStatus.UPLOADING, LocalRomStatus.UPLOAD_QUEUED)) {
            return cached
        }
        if (unchanged && cached!!.status == LocalRomStatus.AWAITING_INDEX) {
            val byName = server.firstOrNull { it.fileName == f.name }
            if (byName != null) return link(cached, byName, "indexed after upload")
            return cached
        }

        var entity = (cached ?: LocalRomEntity(
            path = f.absolutePath, platformSlug = platform.slug, platformId = platform.platformId,
            fileName = f.name, isDirectory = f.isDirectory, sizeBytes = size, lastModified = mtime,
        )).copy(sizeBytes = size, lastModified = mtime, scannedAt = System.currentTimeMillis())

        // 2. Name + size.
        server.firstOrNull { it.fileName == f.name && (it.fileSize == size || it.fileSize == 0L) }?.let {
            return link(entity, it, null)
        }

        // Before hashing, make sure the file isn't still being copied.
        if (!HashAndTitleIdUtil.awaitStable(f, intervalMs = 1_500, checks = 2, timeoutMs = 15_000)) {
            localDao.upsert(entity.copy(status = LocalRomStatus.PENDING, lastError = "Still being copied"))
            return null
        }

        // 3. Hash (folders: skip content hash; rely on name / title id).
        if (!f.isDirectory && (entity.md5Hash == null || !unchanged)) {
            val h = HashAndTitleIdUtil.hash(f)
            entity = entity.copy(md5Hash = h.md5, sha1Hash = h.sha1)
        }
        entity = entity.copy(titleId = if (f.isFile) HashAndTitleIdUtil.titleId(f) else HashAndTitleIdUtil.titleIdFromName(f.name))

        entity.md5Hash?.let { md5 ->
            (romDao.byMd5(md5) + entity.sha1Hash.orEmptyList { romDao.bySha1(it) })
                .firstOrNull { it.localPath == null || it.localPath == f.absolutePath }
                ?.let { return link(entity, it, "same content, different file name") }
        }
        // 4. Title ID within the same platform.
        entity.titleId?.let { tid ->
            romDao.byTitleId(tid).firstOrNull { it.platformId == platform.platformId && it.localPath == null }
                ?.let { return link(entity, it, "matched by Title ID $tid") }
        }
        // 5. Server-side lookup (manifest might be minutes old).
        if (entity.md5Hash != null) {
            val remote = runCatching { api.romByHash(md5 = entity.md5Hash, sha1 = entity.sha1Hash) }.getOrNull()
            val body = remote?.takeIf { it.isSuccessful }?.body()
            val match = body?.let { json ->
                (json as? kotlinx.serialization.json.JsonObject)?.let(RommParsers::rom)
                    ?: RommParsers.romPage(json).items.firstOrNull()
            }
            if (match != null) {
                romDao.mergePage(listOf(match), emptyList())
                return link(entity, match, "found on server by hash")
            }
        }

        // 6. Unknown to the server → upload candidate.
        entity = entity.copy(romId = null, status = LocalRomStatus.UNMATCHED, lastError = null)
        localDao.upsert(entity)
        return entity
    }

    private suspend fun link(entity: LocalRomEntity, rom: RomManifestEntity, why: String?): LocalRomEntity {
        val linked = entity.copy(romId = rom.romId, status = LocalRomStatus.LINKED, lastError = null)
        localDao.upsert(linked)
        romDao.unlinkPath(entity.path) // localPath is unique; drop any stale link first
        romDao.linkLocal(rom.romId, entity.path)
        if (why != null) {
            logger.log(SyncLogType.ROM_LINKED, rom.title, "Linked ${entity.fileName} to the server copy ($why) — no upload needed")
        }
        return linked
    }

    private inline fun <T> String?.orEmptyList(block: (String) -> List<T>): List<T> = if (this == null) emptyList() else block(this)
}
