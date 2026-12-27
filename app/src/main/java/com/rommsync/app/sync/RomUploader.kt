package com.rommsync.app.sync

import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.entity.LocalRomEntity
import com.rommsync.app.data.local.entity.LocalRomStatus
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.ApiException
import com.rommsync.app.data.remote.FileRangeRequestBody
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.data.remote.RommParsers.str
import com.rommsync.app.data.remote.bodyOrThrow
import com.rommsync.app.data.remote.isTransient
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Uploads local ROMs with RomM's chunked protocol:
 * `POST /api/roms/upload/start` → `PUT /api/roms/upload/{id}` × N → `POST .../complete`.
 *
 * Chunks are streamed from disk ([FileRangeRequestBody]); each chunk retries independently, so a
 * Wi-Fi drop during a 20 GB upload costs one chunk, not the whole file.
 */
@Singleton
class RomUploader @Inject constructor(
    private val api: RommApi,
    private val localDao: LocalRomDao,
    private val romDao: RomManifestDao,
    private val platformDao: PlatformDao,
    private val prefs: SecurePrefs,
) {
    suspend fun upload(local: LocalRomEntity, onProgress: (Long, Long) -> Unit) {
        val root = File(local.path)
        if (!root.exists()) throw ApiException(400, "${local.fileName} was moved or deleted")
        val switch = platformDao.byId(local.platformId)?.let { SwitchContent.isSwitch(it.slug, it.fsSlug) } == true
        if (switch && local.contentKind != null) return uploadAddOn(local, root, onProgress)
        if (switch && root.isFile && SwitchContent.classify(root).kind != null) {
            // Queued by a version that didn't know add-ons (0.0.5 or older): the next sync files it under its game.
            throw ApiException(400, "This is an update or DLC. Sync again to add it to its game in RomM.")
        }
        if (switch && root.isDirectory) return uploadSwitchFolder(local, root, onProgress)
        localDao.setStatus(local.path, LocalRomStatus.UPLOADING)

        // A multi-file ROM folder is uploaded file-by-file into a matching server folder.
        val files: List<Pair<File, String>> = if (root.isDirectory) {
            root.walkTopDown().filter { it.isFile && !it.name.startsWith('.') }.map { f ->
                val relParent = f.parentFile!!.relativeTo(root.parentFile!!).invariantSeparatorsPath
                f to relParent
            }.sortedBy { it.first.path }.toList()
        } else listOf(root to "")

        val total = files.sumOf { it.first.length() }
        var base = 0L
        for ((file, folder) in files) {
            val offset = base
            uploadOne(local.platformId, file, folder) { sent -> onProgress(offset + sent, total) }
            base += file.length()
        }
        localDao.setStatus(local.path, LocalRomStatus.AWAITING_INDEX, "Uploaded — waiting for RomM to index it")
        tryLinkAfterUpload(local)
    }

    /** Puts an update or DLC in its game's `update` / `dlc` folder on the server. */
    private suspend fun uploadAddOn(local: LocalRomEntity, file: File, onProgress: (Long, Long) -> Unit) {
        val rom = local.baseRomId?.let { romDao.byId(it) } ?: throw ApiException(400, local.lastError ?: "Its game isn't in RomM yet")
        // Older versions would ignore the game and add the file as a game of its own.
        if (!SwitchContent.canUploadIntoGame(prefs.current.serverVersion)) throw ApiException(400, "Adding updates and DLC to a game needs RomM 5.3 or newer.")
        localDao.setStatus(local.path, LocalRomStatus.UPLOADING)
        val folder = romDao.filesFor(rom.romId).filter { it.contentKind == local.contentKind && '/' in it.relativePath }
            .map { it.relativePath.substringBefore('/') }.firstOrNull { SwitchContent.kindOfFolders(listOf(it)) == local.contentKind }
            ?: local.contentKind!!.lowercase()
        val exists = try {
            uploadOne(local.platformId, file, folder, rom.romId) { onProgress(it, file.length()) }
            false
        } catch (e: ApiException) {
            if (e.code != 409) throw e
            true
        }
        // RomM registers these right away. If this fails, the next sync picks it up.
        val fresh = runCatching { RommParsers.romPage(JsonArray(listOf(api.rom(rom.romId)))) }.getOrNull()
        fresh?.let { romDao.mergePage(it.items, it.files) }
        val match = fresh?.files?.firstOrNull { it.contentKind != null && it.fileName == file.name && it.sizeBytes == file.length() }
        if (exists && match == null) throw ApiException(400, "RomM already has a different ${file.name} for ${rom.title}")
        match?.let { romDao.setAddOnState(it.fileId, local.path, false) }
        localDao.link(local.path, rom.romId)
    }

    /**
     * Uploads the game file of a Switch game folder. Its updates and DLC follow on the next sync, when
     * the game exists in RomM; sent along now, they would become separate games.
     */
    private suspend fun uploadSwitchFolder(local: LocalRomEntity, root: File, onProgress: (Long, Long) -> Unit) {
        val game = root.walkTopDown().filter { it.isFile && it.extension.lowercase() in SwitchContent.GAME_FILES }
            .filter { SwitchContent.classify(it, it.parentFile!!.relativeTo(root).invariantSeparatorsPath.split('/')).kind == null }.toList().singleOrNull()
            ?: throw ApiException(400, "This folder doesn't hold exactly one Switch game file, so it wasn't uploaded.")
        localDao.setStatus(local.path, LocalRomStatus.UPLOADING)
        uploadOne(local.platformId, game, "") { onProgress(it, game.length()) }
        localDao.setStatus(local.path, LocalRomStatus.AWAITING_INDEX, "Uploaded — waiting for RomM to index it")
        tryLinkAfterUpload(local, game.name)
    }

    private suspend fun uploadOne(platformId: Long, file: File, folder: String, romId: Long? = null, onSent: (Long) -> Unit) {
        val size = file.length()
        val chunks = if (size == 0L) 0 else ((size + MAX_CHUNK - 1) / MAX_CHUNK).toInt()
        // RomM requires every chunk except the last to be exactly ceil(size / chunks) bytes.
        val chunkSize = if (chunks == 0) 0L else (size + chunks - 1) / chunks

        val target = buildJsonObject {
            romId?.let { put("rom_id", it) }
            put("folder", folder)
            put("filename", file.name)
            put("overwrite", false)
        }
        // HTTP headers can't carry accents; RomM 5.3+ takes the real name from the body.
        val header = if (SwitchContent.canUploadIntoGame(prefs.current.serverVersion)) file.name.map { if (it in ' '..'~') it else '_' }.joinToString("") else file.name
        val start = api.startRomUpload(platformId, header, size, chunks, target).bodyOrThrow("Start upload")
        val uploadId = start.str("upload_id") ?: throw IOException("Server did not return an upload_id")

        try {
            var sentBefore = 0L
            for (index in 0 until chunks) {
                coroutineContext.ensureActive()
                val offset = index * chunkSize
                val length = minOf(chunkSize, size - offset)
                retrying("chunk ${index + 1}/$chunks of ${file.name}") {
                    var sentInChunk = 0L
                    val body = FileRangeRequestBody(file, offset, length) { n ->
                        sentInChunk += n
                        onSent(sentBefore + sentInChunk)
                    }
                    api.uploadRomChunk(uploadId, index, body).bodyOrThrow("Upload chunk")
                }
                sentBefore += length
            }
            retrying("finalise ${file.name}") { api.completeRomUpload(uploadId).bodyOrThrow("Complete upload").close() }
        } catch (t: Throwable) {
            // Frees RomM's temp space. NonCancellable, or cancelling the upload would cancel this too.
            withContext(NonCancellable) { withTimeoutOrNull(10_000) { runCatching { api.cancelRomUpload(uploadId) } } }
            throw t
        }
    }

    /**
     * RomM indexes uploads asynchronously. Poll briefly for the new ROM by file name; if it isn't
     * there yet, the next reconciliation scan links it (status stays AWAITING_INDEX, so it's
     * never uploaded twice).
     */
    private suspend fun tryLinkAfterUpload(local: LocalRomEntity, fileName: String = local.fileName) {
        val stem = fileName.substringBeforeLast('.')
        repeat(6) { attempt ->
            delay(if (attempt == 0) 3_000 else 10_000)
            val hit = runCatching {
                RommParsers.romPage(api.roms(limit = 50, offset = 0, platformIds = listOf(local.platformId), searchTerm = stem))
            }.getOrNull()
            val match = hit?.items?.firstOrNull { it.fileName == fileName }
            if (match != null) {
                romDao.mergePage(listOf(match), hit.files.filter { it.romId == match.romId })
                romDao.unlinkPath(local.path)
                romDao.linkLocal(match.romId, local.path)
                localDao.link(local.path, match.romId)
                return
            }
        }
    }

    private suspend fun <T> retrying(what: String, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (t: Throwable) {
                if (!t.isTransient() || ++attempt >= MAX_ATTEMPTS) throw t
                delay(2_000L shl attempt) // 4s, 8s, 16s, 32s
            }
        }
    }

    private companion object {
        /** Under RomM's 64 MiB cap, leaving headroom for reverse proxies. */
        const val MAX_CHUNK = 32L * 1024 * 1024
        const val MAX_ATTEMPTS = 5
    }
}
