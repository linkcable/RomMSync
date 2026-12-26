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
data class ReconcilePlan(
    val toDownload: List<RomManifestEntity>,
    val toUpload: List<LocalRomEntity>,
    /** Missing locally, but RomM can't serve them (file missing on the server). */
    val serverMissing: List<RomManifestEntity> = emptyList(),
    /** Switch updates and DLC missing from games that are on this device. */
    val addOns: List<AddOnDownload> = emptyList(),
)

/**
 * The two-way diff between the cached server manifest and local ROM folders.
 *
 * Dedup order for each local file (cheapest first, so multi-GB files are hashed only if needed):
 *  1. Already linked and unchanged → keep.
 *  2. Same platform + same file name + same size, or a matching folder name → link (no hashing).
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
    private val addOns: AddOnReconciler,
    private val logger: SyncLogger,
) {
    /** Ids of all platforms sharing a folder, by the id of the one that stands for them. */
    @Volatile private var groups: Map<Long, List<Long>> = emptyMap()
    private fun idsOf(platform: PlatformEntity) = groups[platform.platformId] ?: listOf(platform.platformId)
    private suspend fun roms(platform: PlatformEntity) = idsOf(platform).flatMap { romDao.byPlatform(it) }

    suspend fun reconcile(onPhase: (String) -> Unit): ReconcilePlan {
        val toDownload = ArrayList<RomManifestEntity>()
        val toUpload = ArrayList<LocalRomEntity>()
        val serverMissing = ArrayList<RomManifestEntity>()
        val addOnDownloads = ArrayList<AddOnDownload>()
        val platforms = platformDao.getAll()
        val enabled = platforms.filter { it.mirrorEnabled }
        groups = RomMatching.platformGroups(enabled.associate { it.platformId to paths.romDir(it).absolutePath }, romDao.all().groupingBy { it.platformId }.eachCount())
        for (platform in enabled.filter { it.platformId in groups }) {
            coroutineContext.ensureActive()
            onPhase("Scanning ${platform.name}")
            val dir = paths.romDir(platform)
            val extraDirs = paths.extraRomDirs(platform, platforms.filter { it.platformId == platform.platformId || it.platformId !in idsOf(platform) })
            releaseHiddenLinks(platform)
            val server = visible(platform)
            if (!dir.isDirectory && extraDirs.isEmpty() && server.isEmpty()) continue

            val seenPaths = ArrayList<String>()
            val entries = dir.listFiles()?.filterNot(paths::isIgnored).orEmpty()
            for (f in entries) {
                coroutineContext.ensureActive()
                seenPaths += f.absolutePath
                // Switch updates and DLC belong to a game; they're handled below, once games are linked.
                if (platform.isSwitch && addOns.isLooseAddOn(f, visible(platform), singleFiles(platform))) continue
                val result = reconcileLocal(platform, f, visible(platform)) ?: continue
                if (result.status == LocalRomStatus.UNMATCHED) toUpload += result
            }
            for (f in extraDirs.flatMap { it.listFiles()?.filterNot(paths::isIgnored).orEmpty() }) {
                coroutineContext.ensureActive()
                if (linkExtra(platform, f)) seenPaths += f.absolutePath
            }
            if (seenPaths.isNotEmpty()) localDao.pruneMissing(platform.platformId, seenPaths) else localDao.clearPlatform(platform.platformId)

            // Clear links whose file vanished, or that point outside this platform's folders (e.g. the
            // ROM root moved from internal storage to the SD card). The scan above re-links them.
            val dirPaths = (listOf(dir) + extraDirs).map { it.absolutePath.trimEnd('/') + "/" }
            fun inPlatformDirs(path: String) = dirPaths.any(path::startsWith)
            server.filter { it.localPath != null && (!File(it.localPath).exists() || !inPlatformDirs(it.localPath)) }
                .forEach { romDao.unlinkPath(it.localPath!!) }
            // Re-run the scan's links for files in these folders (the unlink above may have cleared them).
            localDao.byPlatform(platform.platformId).filter { it.romId != null && it.contentKind == null && inPlatformDirs(it.path) && File(it.path).exists() }
                .forEach { l -> romDao.unlinkPath(l.path); romDao.linkLocal(l.romId!!, l.path) }

            val localKeys = entries.map { LocalPaths.nameKey(it.name) }.toSet()
            val refreshed = visible(platform)
            refreshed.filter { it.localPath == null && !File(dir, it.fileName).exists() && LocalPaths.nameKey(it.fileName) !in localKeys }
                .forEach { if (it.serverFileMissing || it.unavailableReason != null) serverMissing += it else toDownload += it }

            if (platform.isSwitch) {
                val plan = addOns.reconcile(platform, idsOf(platform), dir, extraDirs)
                addOnDownloads += plan.toDownload
                toUpload += plan.toUpload
            }
        }
        return ReconcilePlan(toDownload, toUpload, serverMissing, addOnDownloads)
    }

    private suspend fun visible(platform: PlatformEntity) = roms(platform).filter { it.hiddenReason == null }

    /** Frees local files linked to an entry that is now hidden, so the scan links them to the live one. */
    private suspend fun releaseHiddenLinks(platform: PlatformEntity) {
        val hidden = roms(platform).filter { it.hiddenReason != null }
        hidden.forEach { rom -> rom.localPath?.let { romDao.unlinkPath(it) } }
        val ids = hidden.map { it.romId }.toSet()
        localDao.byPlatform(platform.platformId).filter { it.romId in ids }
            .forEach { localDao.upsert(it.copy(romId = null, status = LocalRomStatus.PENDING)) }
    }

    /**
     * Links a file from one of the platform's extra folders if it's a game we'd otherwise call
     * missing. Anything else there is left alone: not hashed, listed or uploaded.
     */
    private suspend fun linkExtra(platform: PlatformEntity, f: File): Boolean {
        val server = visible(platform)
        val size = if (f.isDirectory) HashAndTitleIdUtil.dirSize(f) else f.length()
        val match = server.firstOrNull { f.isDirectory && it.localPath == f.absolutePath }?.let { RomMatching.Match(it, null) }
            ?: RomMatching.match(f.name, size, f.isDirectory, server, singleFiles(platform))
            ?: return false
        // The copy in the main folder wins.
        if (match.rom.localPath != null && match.rom.localPath != f.absolutePath && File(match.rom.localPath).exists()) return false
        val cached = localDao.byPath(f.absolutePath)
        if (cached?.romId == match.rom.romId && cached.sizeBytes == size && match.rom.localPath == f.absolutePath) return true
        val entity = LocalRomEntity(
            path = f.absolutePath, platformSlug = platform.slug, platformId = platform.platformId,
            fileName = f.name, isDirectory = f.isDirectory, sizeBytes = size, lastModified = f.lastModified(),
        )
        link(entity, match.rom, match.why ?: "found in ${f.parentFile?.name}")
        return true
    }

    private suspend fun singleFiles(platform: PlatformEntity) =
        idsOf(platform).flatMap { romDao.singleFiles(it, addOnAware = platform.isSwitch) }.groupBy { it.romId }.mapNotNull { (id, files) -> files.singleOrNull()?.let { id to it } }.toMap()

    /** Returns the updated local entity, or null if the file isn't stable yet. */
    suspend fun reconcileLocal(platform: PlatformEntity, f: File, server: List<RomManifestEntity>): LocalRomEntity? {
        val size = if (f.isDirectory) HashAndTitleIdUtil.dirSize(f) else f.length()
        val mtime = f.lastModified()
        val cached = localDao.byPath(f.absolutePath)
        val unchanged = cached != null && cached.sizeBytes == size && cached.lastModified == mtime

        // An upload queued before the server's copy was recognised (e.g. by an older app version):
        // link it instead. RomMirrorWorker then cancels the upload.
        if (unchanged && cached!!.status in setOf(LocalRomStatus.UPLOADING, LocalRomStatus.UPLOAD_QUEUED)) {
            RomMatching.match(f.name, size, f.isDirectory, server, singleFiles(platform))
                ?.takeIf { it.rom.localPath == null || it.rom.localPath == f.absolutePath }
                ?.let { return link(cached, it.rom, it.why ?: "already on the server") }
        }

        // 1. Already linked/handled and unchanged.
        if (unchanged && cached!!.status in setOf(LocalRomStatus.LINKED, LocalRomStatus.UPLOADING, LocalRomStatus.UPLOAD_QUEUED)) {
            return cached
        }
        if (unchanged && cached!!.status == LocalRomStatus.AWAITING_INDEX) {
            val byName = server.firstOrNull { it.fileName == f.name } ?: RomMatching.match(f.name, size, f.isDirectory, server, singleFiles(platform))?.rom
            if (byName != null) return link(cached, byName, "indexed after upload")
            return cached
        }

        var entity = (cached ?: LocalRomEntity(
            path = f.absolutePath, platformSlug = platform.slug, platformId = platform.platformId,
            fileName = f.name, isDirectory = f.isDirectory, sizeBytes = size, lastModified = mtime,
        )).copy(platformId = platform.platformId, platformSlug = platform.slug, sizeBytes = size, lastModified = mtime, scannedAt = System.currentTimeMillis())

        // A linked folder stays linked when its content changes (emulators write into it).
        if (f.isDirectory) {
            server.firstOrNull { it.localPath == f.absolutePath && it.romId == cached?.romId }?.let { return link(entity, it, null) }
        }

        // 2. Name + size, or folder name.
        RomMatching.match(f.name, size, f.isDirectory, server, singleFiles(platform))?.let { return link(entity, it.rom, it.why) }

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
            val sameContent = romDao.byMd5(md5) + entity.sha1Hash.orEmptyList { romDao.bySha1(it) }
            // The old copy of a game the server has since replaced: don't upload it again.
            sameContent.filter { it.hiddenReason != null && it.platformId in idsOf(platform) }
                .firstNotNullOfOrNull { RomMatching.replacementFor(it, server) }
                ?.takeIf { it.localPath == null || it.localPath == f.absolutePath }
                ?.let { return link(entity, it, "older copy of a game the server has replaced") }
            sameContent.filter { it.hiddenReason == null }
                .firstOrNull { it.localPath == null || it.localPath == f.absolutePath }
                ?.let { return link(entity, it, "same content, different file name") }
        }
        // 4. Title ID within the same platform.
        entity.titleId?.let { tid ->
            romDao.byTitleId(tid).firstOrNull { it.platformId in idsOf(platform) && it.localPath == null && it.hiddenReason == null }
                ?.let { return link(entity, it, "matched by Title ID $tid") }
        }
        // 5. Server-side lookup (manifest might be minutes old).
        if (entity.md5Hash != null) {
            val remote = runCatching { api.romByHash(md5 = entity.md5Hash, sha1 = entity.sha1Hash) }.getOrNull()
            val body = remote?.takeIf { it.isSuccessful }?.body()
            val found = body?.let { json ->
                if ((json as? kotlinx.serialization.json.JsonObject)?.let(RommParsers::rom) != null) RommParsers.romPage(kotlinx.serialization.json.JsonArray(listOf(json)))
                else RommParsers.romPage(json)
            }
            val match = found?.items?.firstOrNull()
            if (match != null && romDao.byId(match.romId)?.hiddenReason == null && match.hiddenReason == null) {
                val files = found.files.filter { it.romId == match.romId }
                // Without its files the entry is incomplete: no date makes the next sync fetch it again.
                romDao.mergePage(listOf(if (files.isEmpty()) match.copy(updatedAt = null) else match), files)
                return link(entity, match, "found on server by hash")
            }
        }

        // 6. Unknown to the server → upload candidate.
        entity = if (unchanged && cached!!.status == LocalRomStatus.CANCELLED) entity.copy(romId = null)
            else entity.copy(romId = null, status = LocalRomStatus.UNMATCHED, lastError = null)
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

    private val PlatformEntity.isSwitch get() = SwitchContent.isSwitch(slug, fsSlug)

    private inline fun <T> String?.orEmptyList(block: (String) -> List<T>): List<T> = if (this == null) emptyList() else block(this)
}
