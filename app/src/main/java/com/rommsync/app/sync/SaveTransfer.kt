package com.rommsync.app.sync

import android.content.Context
import android.os.Environment
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.SaveType
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.ApiException
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.data.remote.StreamRequestBody
import com.rommsync.app.data.remote.dto.ServerSave
import com.rommsync.app.sync.storage.StorageNode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MultipartBody
import okhttp3.ResponseBody
import retrofit2.Response
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Thrown when RomM answers 409 to a non-overwriting upload. */
class SaveConflictException(message: String) : IOException(message)

/**
 * Low-level save operations: fingerprinting, upload, staging downloads, safe installation and
 * backups. Used by both [SaveSyncEngine] and the conflict resolver.
 */
@Singleton
class SaveTransfer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: RommApi,
    private val prefs: SecurePrefs,
    private val discovery: SaveDiscovery,
) {
    /** MD5/SHA-1 of the file, or of the deterministic zip for folder saves. */
    suspend fun fingerprint(unit: SaveUnit): HashedSave {
        return if (unit.isDirectory) {
            val zip = File(discovery.stagingDir("zips"), "${UUID.randomUUID()}.zip")
            val result = DeterministicZipUtil.zip(unit.node, zip)
            val h = HashAndTitleIdUtil.hash(zip)
            HashedSave(unit, result.md5, h.sha1, result.size, newestMtime(unit.node), zip)
        } else {
            val h = HashAndTitleIdUtil.hash(unit.node.openInput())
            HashedSave(unit, h.md5, h.sha1, h.size, unit.node.lastModified, null)
        }
    }

    /**
     * Uploads a save. With `overwrite = false`, RomM's 409 surfaces as [SaveConflictException]
     * so the caller can create a conflict instead of clobbering the server copy.
     */
    suspend fun upload(
        save: HashedSave,
        sessionId: String?,
        overwrite: Boolean,
        slotOverride: String? = null,
        nameOverride: String? = null,
    ): ServerSave? {
        val unit = save.unit
        val name = nameOverride ?: unit.saveName
        val body = if (save.payload != null) {
            StreamRequestBody(save.payload.length(), { save.payload.inputStream() })
        } else {
            StreamRequestBody(save.size, { unit.node.openInput() })
        }
        val part = MultipartBody.Part.createFormData("saveFile", name, body)
        val resp = api.uploadSave(
            romId = unit.romId,
            emulator = unit.profile.emulatorTag,
            slot = slotOverride ?: unit.profile.slot,
            deviceId = prefs.current.deviceId,
            contentHash = save.md5,
            sessionId = sessionId,
            overwrite = overwrite,
            saveFile = part,
        )
        if (resp.code() == 409) {
            resp.errorBody()?.close()
            throw SaveConflictException("Server save changed since this device last synced")
        }
        if (!resp.isSuccessful) {
            val err = resp.errorBody()?.use { it.string().take(200) }
            throw ApiException(resp.code(), "Save upload failed (HTTP ${resp.code()}) ${err.orEmpty()}")
        }
        return resp.body()?.let(RommParsers::save)
    }

    /** Downloads a server save into app-internal staging. Nothing on the device is touched. */
    suspend fun stage(saveId: Long?, source: String?, fileName: String, sub: String): File {
        val dir = discovery.stagingDir(sub)
        val out = File(dir, fileName.replace('/', '_'))
        val part = File(dir, "${out.name}.part")
        val resp: Response<ResponseBody> = when {
            saveId != null -> api.downloadSave(saveId, prefs.current.deviceId)
            source != null -> api.downloadAbsolute(source.trimStart('/'))
            else -> throw IOException("No download location for $fileName")
        }
        if (!resp.isSuccessful) {
            resp.errorBody()?.close()
            throw ApiException(resp.code(), "Save download failed (HTTP ${resp.code()})")
        }
        resp.body()!!.byteStream().use { input -> part.outputStream().use { input.copyTo(it, 64 * 1024) } }
        if (out.exists()) out.delete()
        if (!part.renameTo(out)) throw IOException("Could not stage $fileName")
        return out
    }

    /**
     * Installs a staged server save over the local one.
     *  - Single file: written to a hidden temp sibling, then the old file is replaced via rename.
     *  - Folder: extracted to a temp folder and swapped in atomically.
     * The previous local version is always copied to the backups folder first.
     */
    suspend fun install(
        staged: File,
        profile: EmulatorProfileEntity,
        target: StorageNode?,
        parent: StorageNode?,
        name: String,
        /** False when the caller already made a (more descriptively named) backup. */
        backupFirst: Boolean = true,
    ): StorageNode {
        if (backupFirst && target != null && target.exists()) backup(target, profile, "pre-download")
        return when (profile.saveType) {
            SaveType.DIRECTORY -> {
                val dir = target ?: parent!!.createDirectory(name)
                DeterministicZipUtil.extractAtomically(staged, dir)
                (dir.parent() ?: parent!!).child(name) ?: throw IOException("Install of $name failed")
            }
            SaveType.SINGLE_FILE -> {
                val p = target?.parent() ?: parent ?: throw IOException("No folder to install $name into")
                val tmpName = ".rommsync-tmp-$name"
                p.child(tmpName)?.delete()
                val tmp = p.createFile(tmpName)
                staged.inputStream().use { input -> tmp.openOutput().use { input.copyTo(it, 64 * 1024) } }
                if (tmp.length != staged.length()) { tmp.delete(); throw IOException("Short write installing $name") }
                val finalName = target?.name ?: name
                p.child(finalName)?.let { existing ->
                    // java.io rename over an existing file is atomic; SAF needs delete-then-rename.
                    if (existing is com.rommsync.app.sync.storage.FileNode) {
                        if (!(tmp as com.rommsync.app.sync.storage.FileNode).file.renameTo(existing.file)) {
                            throw IOException("Could not replace $finalName")
                        }
                        return existing
                    }
                    existing.delete()
                }
                tmp.renameTo(finalName)
            }
        }
    }

    /**
     * Copies a local save into the backups folder:
     * `/sdcard/RomMSync/Backups/<profile>/<yyyyMMdd-HHmmss>-<reason>/<name>` (app storage if no
     * All Files Access). Returns the backup location.
     */
    fun backup(node: StorageNode, profile: EmulatorProfileEntity, reason: String): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val dir = File(backupRoot(), "${profile.profileId}/$stamp-$reason").apply { mkdirs() }
        copyOut(node, File(dir, node.name))
        return File(dir, node.name)
    }

    fun backupRoot(): File {
        val public = File(Environment.getExternalStorageDirectory(), "RomMSync/Backups")
        return if (Environment.isExternalStorageManager() && (public.isDirectory || public.mkdirs())) public
        else File(context.getExternalFilesDir(null), "Backups").apply { mkdirs() }
    }

    private fun copyOut(node: StorageNode, dest: File) {
        if (node.isDirectory) {
            dest.mkdirs()
            node.children().forEach { copyOut(it, File(dest, it.name)) }
        } else {
            node.openInput().use { input -> dest.outputStream().use { input.copyTo(it, 64 * 1024) } }
        }
    }

    suspend fun markDownloaded(saveId: Long, md5: String?) {
        val device = prefs.current.deviceId ?: return
        runCatching {
            api.markSaveDownloaded(saveId, buildJsonObject {
                put("device_id", device)
                md5?.let { put("content_hash", it) }
            })
        }
    }

    private fun newestMtime(node: StorageNode): Long =
        if (!node.isDirectory) node.lastModified
        else node.children().maxOfOrNull { newestMtime(it) } ?: node.lastModified
}
