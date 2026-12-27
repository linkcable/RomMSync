package com.rommsync.app.sync

import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.entity.LocalRomEntity
import com.rommsync.app.data.local.entity.LocalRomStatus
import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.local.entity.RomManifestEntity
import com.rommsync.app.data.remote.ApiException
import com.rommsync.app.data.remote.RommApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** RomM lists the ROM but serves 404 for it on every download route (file missing on the server). */
class ServerFileMissingException(val romId: Long, title: String) :
    IOException("RomM lists \"$title\" but its file is missing on the server. Rescan the library in RomM, then sync again.")

class InsufficientStorageException(needed: Long, free: Long) :
    IOException("Not enough free space: need ${needed.formatBytes()}, only ${free.formatBytes()} free")

/**
 * Streams ROMs from RomM to disk.
 *
 *  - Data is written to `<name>.part` and renamed only after the size is verified, so emulators
 *    and the scanner never see half-written ROMs.
 *  - Interrupted downloads resume with an HTTP `Range` request.
 *  - Multi-file ROMs are assembled in a hidden temp folder, then renamed into place.
 */
@Singleton
class RomDownloader @Inject constructor(
    private val api: RommApi,
    private val manifest: ManifestSync,
    private val romDao: RomManifestDao,
    private val localDao: LocalRomDao,
    private val platformDao: PlatformDao,
    private val paths: LocalPaths,
) {
    /** Shared by all running downloads, so several folder games together don't swamp the server. */
    private val smallFileSlots = Semaphore(SMALL_FILES_AT_ONCE)

    /** @param onProgress (bytesDone, totalBytes) */
    suspend fun download(romId: Long, onProgress: (Long, Long) -> Unit): File {
        val rom = romDao.byId(romId) ?: throw IOException("ROM $romId is no longer on the server")
        val platform = platformDao.byId(rom.platformId) ?: throw IOException("Unknown platform for ${rom.title}")
        val dir = paths.romDir(platform).apply { mkdirs() }
        if (!dir.isDirectory) throw IOException("Can't create ROM folder ${dir.absolutePath}. Grant All Files Access.")
        var files = romDao.filesFor(romId)
        val multi = rom.hasMultipleFiles && files.isNotEmpty()
        val dest = File(dir, LocalPaths.safeName(if (multi) rom.fileName else RomMatching.singleFileName(rom, files.singleOrNull())))

        // Never overwrite something already on the device (0.0.1 could re-download over a ROM it
        // hadn't matched). If it's there, just link it; the reconciler verifies content later.
        if (dest.exists()) {
            romDao.unlinkPath(dest.absolutePath)
            romDao.linkLocal(romId, dest.absolutePath)
            return dest
        }

        val needed = rom.fileSize - if (multi) HashAndTitleIdUtil.dirSize(multiTemp(dest)) else partialBytes(dest)
        val free = dir.usableSpace
        if (needed + SAFETY_MARGIN > free) throw InsufficientStorageException(needed, free)

        if (multi) {
            files = withCurrentFiles(rom, files) { downloadMulti(rom, it, dest, onProgress); it }
        } else {
            val single = files.singleOrNull()
            val part = File(dir, "${dest.name}.part")
            // Per-file route first (verified on RomM 4.9); if that 404s, RomM's whole-ROM route.
            var useWholeRom = single == null
            try {
                streamToPart(part, rom.fileSize, onProgress) { range ->
                    if (!useWholeRom) api.downloadRomFile(single!!.fileId, single.fileName, range)
                    else api.downloadRom(rom.romId, rom.fileName, range)
                }
            } catch (e: ApiException) {
                if (e.code != 404) throw e
                if (useWholeRom) throw ServerFileMissingException(romId, rom.title)
                useWholeRom = true
                try {
                    streamToPart(part, rom.fileSize, onProgress) { range -> api.downloadRom(rom.romId, rom.fileName, range) }
                } catch (e2: ApiException) {
                    if (e2.code == 404) throw ServerFileMissingException(romId, rom.title)
                    throw e2
                }
            }
            if (rom.fileSize > 0 && part.length() != rom.fileSize) {
                part.delete()
                throw IOException("Download of ${rom.fileName} was truncated (${part.length()} of ${rom.fileSize} bytes)")
            }
            if (dest.exists()) { part.delete(); throw IOException("${dest.name} appeared locally during download; kept the local copy") }
            if (!part.renameTo(dest)) throw IOException("Could not finalise ${dest.name}")
        }

        romDao.linkLocal(romId, dest.absolutePath)
        if (multi) files.filter { it.contentKind != null }.forEach { romDao.setAddOnState(it.fileId, File(dest, LocalPaths.safePath(it.relativePath)).path, it.superseded) }
        localDao.upsert(
            LocalRomEntity(
                path = dest.absolutePath, platformSlug = rom.platformSlug, platformId = rom.platformId,
                fileName = dest.name, isDirectory = dest.isDirectory,
                sizeBytes = if (dest.isDirectory) HashAndTitleIdUtil.dirSize(dest) else dest.length(),
                lastModified = dest.lastModified(), md5Hash = rom.md5Hash, sha1Hash = rom.sha1Hash,
                titleId = rom.titleId, romId = romId, status = LocalRomStatus.LINKED,
            ),
        )
        return dest
    }

    /**
     * Adds missing Switch updates and DLC to a game on this device: into its folder if it is one,
     * otherwise to `updates/<game>/` beside it, so the game file itself never moves.
     */
    suspend fun downloadAddOns(romId: Long, onProgress: (Long, Long) -> Unit): List<File> {
        val rom = romDao.byId(romId) ?: throw ApiException(404, "This game is no longer on the server")
        val game = rom.localPath?.let(::File)?.takeIf { it.exists() } ?: throw ApiException(400, "${rom.title} is no longer on this device")
        val root = if (game.isDirectory) game else File(game.parentFile, "${SwitchContent.ADD_ON_DIR}/${LocalPaths.safeName(RomMatching.stem(rom.fileName))}")
        val wanted = romDao.filesFor(romId).filter { it.contentKind != null && it.localPath == null && !it.superseded }.map { f ->
            val out = File(root, if (game.isDirectory) LocalPaths.safePath(f.relativePath) else "${f.contentKind!!.lowercase()}/${LocalPaths.safeName(f.fileName)}")
            if (!out.canonicalPath.startsWith(root.canonicalPath + File.separator)) throw IOException("Unsafe path ${f.relativePath}")
            f to out
        }
        val total = wanted.sumOf { it.first.sizeBytes }
        val needed = total - wanted.sumOf { partialBytes(it.second) }
        val free = game.parentFile!!.usableSpace
        if (needed + SAFETY_MARGIN > free) throw InsufficientStorageException(needed, free)

        var completed = 0L
        for ((f, out) in wanted) {
            coroutineContext.ensureActive()
            if (out.exists() && out.length() != f.sizeBytes) throw ApiException(400, "A different ${out.name} is already on this device; kept it")
            if (!out.exists()) {
                createFolder(out.parentFile!!)
                val part = File(out.parentFile, "${out.name}.part")
                val base = completed
                streamToPart(part, f.sizeBytes, { done, _ -> onProgress(base + done, total) }) { range -> api.downloadRomFile(f.fileId, f.fileName, range) }
                if (part.length() != f.sizeBytes) { part.delete(); throw IOException("${f.fileName} was truncated") }
                if (!part.renameTo(out)) throw IOException("Could not finalise ${f.fileName}")
            }
            completed += f.sizeBytes
            localDao.upsert(
                LocalRomEntity(
                    path = out.path, platformSlug = rom.platformSlug, platformId = rom.platformId, fileName = out.name, isDirectory = false,
                    sizeBytes = out.length(), lastModified = out.lastModified(), titleId = SwitchContent.idFromName(out.name),
                    romId = romId, baseRomId = romId, contentKind = f.contentKind, status = LocalRomStatus.LINKED,
                ),
            )
            romDao.setAddOnState(f.fileId, out.path, false)
        }
        return wanted.map { it.second }
    }

    /**
     * Runs [block] with the game's cached file list. RomM gives files new ids without marking the
     * game as changed, so on a 404 the list is fetched again, and [block] retried if it differs.
     */
    private suspend fun <T> withCurrentFiles(rom: RomManifestEntity, files: List<RomFileEntity>, block: suspend (List<RomFileEntity>) -> T): T = try {
        block(files)
    } catch (e: ApiException) {
        if (e.code != 404) throw e
        val fresh = if (manifest.refreshRom(rom.romId)) romDao.filesFor(rom.romId) else emptyList()
        if (fresh.isEmpty() || fresh.map { it.fileId to it.fileName } == files.map { it.fileId to it.fileName }) throw ServerFileMissingException(rom.romId, rom.title)
        try { block(fresh) } catch (e2: ApiException) { if (e2.code == 404) throw ServerFileMissingException(rom.romId, rom.title) else throw e2 }
    }

    private suspend fun downloadMulti(
        rom: RomManifestEntity,
        files: List<RomFileEntity>,
        dest: File,
        onProgress: (Long, Long) -> Unit,
    ) {
        val temp = multiTemp(dest).also(::createFolder)
        val total = files.sumOf { it.sizeBytes }
        val root = temp.canonicalPath + File.separator
        // Android's shared storage ignores case, so names that differ only in case are one file.
        val targets = files.distinctBy { LocalPaths.safePath(it.relativePath).lowercase() }.map { f ->
            val out = File(temp, LocalPaths.safePath(f.relativePath))
            if (!out.canonicalPath.startsWith(root)) throw IOException("Unsafe path ${f.relativePath}")
            f to out
        }
        val (present, missing) = targets.partition { (f, out) -> out.exists() && out.length() == f.sizeBytes }
        var done = present.sumOf { it.first.sizeBytes }
        val lock = Any()

        suspend fun fetch(f: RomFileEntity, out: File) {
            coroutineContext.ensureActive()
            createFolder(out.parentFile!!)
            val part = File(out.parentFile, "${out.name}.part")
            var counted = 0L
            streamToPart(part, f.sizeBytes, { bytes, _ -> synchronized(lock) { done += bytes - counted; counted = bytes; onProgress(done, total) } }) { range ->
                api.downloadRomFile(f.fileId, f.fileName, range)
            }
            if (f.sizeBytes > 0 && part.length() != f.sizeBytes) throw IOException("${f.fileName} was truncated")
            // (multi-file: a 404 on any file surfaces as ApiException; handled by the caller)
            if (!part.renameTo(out)) throw IOException("Could not finalise ${f.fileName}")
        }

        // Waiting for each reply takes far longer than receiving a small file, so fetch several at once.
        val (small, large) = missing.partition { it.first.sizeBytes < SMALL_FILE }
        withContext(Dispatchers.IO) {
            coroutineScope {
                val queue = small.iterator()
                repeat(minOf(SMALL_FILES_AT_ONCE, small.size)) {
                    launch {
                        while (true) {
                            val (f, out) = synchronized(queue) { if (queue.hasNext()) queue.next() else null } ?: break
                            smallFileSlots.withPermit { fetch(f, out) }
                        }
                    }
                }
            }
            large.forEach { (f, out) -> fetch(f, out) }
            // Left over from an interrupted download of a version that has since changed on the server.
            val wanted = targets.mapTo(HashSet()) { it.second.path.lowercase() }
            temp.walkBottomUp().filter { it.isFile && it.path.lowercase() !in wanted }.forEach { it.delete() }
        }
        if (dest.exists()) throw IOException("${dest.name} already exists locally; refusing to overwrite")
        if (!temp.renameTo(dest)) throw IOException("Could not finalise folder ${dest.name}")
        // 0.0.4 and older tried to fetch folder games as one file; that partial can never be resumed.
        File(dest.parentFile, "${dest.name}.part").takeIf { it.isFile }?.delete()
    }

    /**
     * Appends to [part] using `Range: bytes=<existing>-`. If the server ignores the range (200
     * instead of 206), the partial file is discarded and the download restarts cleanly.
     */
    private suspend fun streamToPart(
        part: File,
        expected: Long,
        onProgress: (Long, Long) -> Unit,
        call: suspend (range: String?) -> Response<ResponseBody>,
    ) {
        var existing = if (part.exists()) part.length() else 0L
        if (expected in 1..existing) { onProgress(existing, expected); return }
        val response = call(if (existing > 0) "bytes=$existing-" else null)
        if (response.code() == 416) { part.delete(); existing = 0 } // stale partial
        val resp = if (response.code() == 416) call(null) else response
        if (!resp.isSuccessful) {
            resp.errorBody()?.close()
            throw ApiException(resp.code(), "Download failed (HTTP ${resp.code()})")
        }
        val append = resp.code() == 206 && existing > 0
        if (!append) existing = 0
        val body = resp.body() ?: throw IOException("Empty download body")
        val total = if (expected > 0) expected else existing + body.contentLength()
        body.byteStream().use { input ->
            FileOutputStream(part, append).use { output ->
                val buffer = ByteArray(if (expected in 1 until BUFFER) expected.toInt() else BUFFER)
                var done = existing
                var lastReport = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    done += read
                    if (done - lastReport >= REPORT_EVERY) { onProgress(done, total); lastReport = done }
                }
                // Make sure bytes hit storage before the rename. Skipped for the small files of folder
                // games: tens of thousands of syncs on an SD card take longer than the download.
                if (expected !in 1 until SYNC_MIN_BYTES) output.fd.sync()
                onProgress(done, total)
            }
        }
    }

    /** Not worth retrying: a folder that can't be created now can't be created in a minute either. */
    private fun createFolder(dir: File) {
        dir.mkdirs()
        if (!dir.isDirectory) throw ApiException(400, "Can't create the folder ${dir.absolutePath}")
    }

    private fun multiTemp(dest: File) = File(dest.parentFile, ".${dest.name}.rommsync-part")

    private fun partialBytes(dest: File): Long = File(dest.parentFile, "${dest.name}.part").takeIf { it.exists() }?.length() ?: 0L

    private companion object {
        const val BUFFER = 256 * 1024
        const val SMALL_FILE = 4L * 1024 * 1024
        /** Measured on RomM 5.4: 1 at once 45 files/s, 8 about 140, 16 no better. */
        const val SMALL_FILES_AT_ONCE = 8
        const val REPORT_EVERY = 512 * 1024L
        const val SYNC_MIN_BYTES = 4L * 1024 * 1024
        const val SAFETY_MARGIN = 256L * 1024 * 1024
    }
}

fun Long.formatBytes(): String {
    if (this < 1024) return "$this B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = this / 1024.0
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (v >= 100) "%.0f %s".format(v, units[i]) else "%.1f %s".format(v, units[i])
}
