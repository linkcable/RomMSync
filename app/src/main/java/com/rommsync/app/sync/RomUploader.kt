package com.rommsync.app.sync

import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.entity.LocalRomEntity
import com.rommsync.app.data.local.entity.LocalRomStatus
import com.rommsync.app.data.remote.FileRangeRequestBody
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.data.remote.RommParsers.str
import com.rommsync.app.data.remote.bodyOrThrow
import com.rommsync.app.data.remote.isTransient
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
) {
    suspend fun upload(local: LocalRomEntity, onProgress: (Long, Long) -> Unit) {
        val root = File(local.path)
        if (!root.exists()) throw IOException("${local.fileName} was moved or deleted")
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

    private suspend fun uploadOne(platformId: Long, file: File, folder: String, onSent: (Long) -> Unit) {
        val size = file.length()
        val chunks = if (size == 0L) 0 else ((size + MAX_CHUNK - 1) / MAX_CHUNK).toInt()
        // RomM requires every chunk except the last to be exactly ceil(size / chunks) bytes.
        val chunkSize = if (chunks == 0) 0L else (size + chunks - 1) / chunks

        val target = buildJsonObject {
            put("folder", folder)
            put("filename", file.name)
            put("overwrite", false)
        }
        val start = api.startRomUpload(platformId, file.name, size, chunks, target).bodyOrThrow("Start upload")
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
            runCatching { api.cancelRomUpload(uploadId) } // free server-side temp space
            throw t
        }
    }

    /**
     * RomM indexes uploads asynchronously. Poll briefly for the new ROM by file name; if it isn't
     * there yet, the next reconciliation scan links it (status stays AWAITING_INDEX, so it's
     * never uploaded twice).
     */
    private suspend fun tryLinkAfterUpload(local: LocalRomEntity) {
        val stem = local.fileName.substringBeforeLast('.')
        repeat(6) { attempt ->
            delay(if (attempt == 0) 3_000 else 10_000)
            val hit = runCatching {
                RommParsers.romPage(api.roms(limit = 50, offset = 0, platformIds = listOf(local.platformId), searchTerm = stem))
            }.getOrNull()
            val match = hit?.items?.firstOrNull { it.fileName == local.fileName }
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
