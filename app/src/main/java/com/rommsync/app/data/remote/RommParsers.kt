package com.rommsync.app.data.remote

import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.local.entity.RomManifestEntity
import com.rommsync.app.data.remote.dto.NegotiateResult
import com.rommsync.app.data.remote.dto.RomPage
import com.rommsync.app.data.remote.dto.ServerInfo
import com.rommsync.app.data.remote.dto.ServerSave
import com.rommsync.app.data.remote.dto.SyncAction
import com.rommsync.app.data.remote.dto.SyncOperation
import com.rommsync.app.sync.HashAndTitleIdUtil
import com.rommsync.app.sync.RomMatching
import com.rommsync.app.sync.SwitchContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Tolerant mapping from RomM JSON to app models. Unknown fields are ignored and alternative
 * field names used by different RomM versions are accepted.
 */
object RommParsers {

    // ---- JSON helpers ------------------------------------------------------------------------

    fun JsonObject.str(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    fun JsonObject.long(vararg keys: String): Long? = keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toLong() }
    }

    fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

    fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    /** Accepts either a bare array or a `{ "items": [...] }` page. */
    fun JsonElement.itemsArray(): List<JsonObject> = when (this) {
        is JsonArray -> filterIsInstance<JsonObject>()
        is JsonObject -> (this["items"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        else -> emptyList()
    }

    // ---- Mappers -----------------------------------------------------------------------------

    fun serverInfo(heartbeat: JsonObject): ServerInfo = ServerInfo(
        version = heartbeat.obj("SYSTEM")?.str("VERSION") ?: heartbeat.str("VERSION", "version"),
        saveSyncAvailable = heartbeat["SAVE_SYNC"]?.let { true },
    )

    fun platforms(json: JsonElement): List<PlatformEntity> = json.itemsArray().mapNotNull { o ->
        val id = o.long("id") ?: return@mapNotNull null
        val slug = o.str("slug") ?: return@mapNotNull null
        PlatformEntity(
            platformId = id,
            slug = slug,
            fsSlug = o.str("fs_slug") ?: slug,
            name = o.str("display_name", "custom_name", "name") ?: slug,
            romCount = (o.long("rom_count") ?: 0L).toInt(),
        )
    }

    fun romPage(json: JsonElement): RomPage {
        val objs = json.itemsArray()
        val roms = ArrayList<RomManifestEntity>(objs.size)
        val files = ArrayList<RomFileEntity>()
        for (o in objs) {
            val rom = rom(o) ?: continue
            roms += rom
            files += romFiles(o, rom)
        }
        val total = (json as? JsonObject)?.long("total")?.toInt()
        return RomPage(roms, files, total)
    }

    fun rom(o: JsonObject): RomManifestEntity? {
        val id = o.long("id") ?: return null
        val fsName = o.str("fs_name", "file_name") ?: return null
        val files = o["files"] as? JsonArray
        val name = o.str("name") ?: o.str("fs_name_no_tags", "fs_name_no_ext") ?: fsName
        return RomManifestEntity(
            romId = id,
            platformId = o.long("platform_id") ?: 0L,
            platformSlug = o.str("platform_slug") ?: "",
            platformFsSlug = o.str("platform_fs_slug") ?: o.str("platform_slug") ?: "",
            title = name,
            fileName = fsName,
            fileSize = o.long("fs_size_bytes", "file_size_bytes") ?: 0L,
            md5Hash = o.str("md5_hash")?.lowercase(),
            sha1Hash = o.str("sha1_hash")?.lowercase(),
            crc32Hash = o.str("crc_hash")?.lowercase(),
            titleId = HashAndTitleIdUtil.titleIdFromName(fsName),
            // Prefer the server-hosted cover (works offline from the internet, e.g. Tailscale only).
            coverUrl = o.str("path_cover_large", "path_cover_small", "url_cover"),
            updatedAt = o.str("updated_at"),
            // RomM 5.x reports false for folder games that contain subfolders, so count the files too.
            hasMultipleFiles = o.bool("has_multiple_files") == true || o.bool("multi") == true || (files?.size ?: 0) > 1,
            // RomM keeps DB entries for files that vanished from its library folder; their
            // download endpoints return 404, so never queue them.
            serverFileMissing = o.bool("has_file_on_disk") == false || o.bool("missing_from_fs") == true ||
                o.bool("is_metadata_only") == true,
            hiddenReason = if (o.long("fs_size_bytes") == 0L && files?.isEmpty() == true) RomMatching.HIDDEN_EMPTY else null,
        )
    }

    private fun romFiles(o: JsonObject, rom: RomManifestEntity): List<RomFileEntity> {
        val arr = (o["files"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: return emptyList()
        val switch = SwitchContent.isSwitch(rom.platformSlug, rom.platformFsSlug)
        return arr.mapNotNull { f ->
            val fid = f.long("id") ?: return@mapNotNull null
            val fileName = f.str("file_name") ?: return@mapNotNull null
            val relative = relativeFilePath(rom, f, fileName)
            RomFileEntity(
                fileId = fid,
                romId = rom.romId,
                fileName = fileName,
                relativePath = relative,
                sizeBytes = f.long("file_size_bytes") ?: 0L,
                md5Hash = f.str("md5_hash")?.lowercase(),
                contentKind = if (switch) SwitchContent.serverKind(fileName, relative, f.str("category")) else null,
            )
        }
    }

    /**
     * For multi-file ROMs, `full_path` looks like `<platform>/roms/<fs_name>/disc1/track01.bin`.
     * We keep the part after `<fs_name>/` so the folder structure is reproduced locally.
     */
    private fun relativeFilePath(rom: RomManifestEntity, f: JsonObject, fileName: String): String {
        if (!rom.hasMultipleFiles) return fileName
        val full = f.str("full_path") ?: return fileName
        val marker = "${rom.fileName}/"
        val idx = full.indexOf(marker)
        val rel = if (idx >= 0) full.substring(idx + marker.length) else fileName
        // Defend against path traversal from a malicious/misconfigured server.
        return rel.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/")
            .ifEmpty { fileName }
    }

    fun deviceId(response: JsonObject): String? =
        response.str("device_id") ?: response.long("device_id")?.toString()
            ?: response.str("id") ?: response.long("id")?.toString()

    fun negotiate(o: JsonObject): NegotiateResult {
        val sessionId = o.str("session_id") ?: o.long("session_id")?.toString()
        val ops = (o["operations"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty().mapNotNull { op ->
            val romId = op.long("rom_id") ?: return@mapNotNull null
            val raw = (op.str("action", "type") ?: "").lowercase().replace("-", "_")
            val action = when (raw) {
                "upload" -> SyncAction.UPLOAD
                "download" -> SyncAction.DOWNLOAD
                "conflict" -> SyncAction.CONFLICT
                "noop", "no_op", "none", "skip" -> SyncAction.NO_OP
                else -> SyncAction.UNKNOWN
            }
            SyncOperation(
                action = action,
                romId = romId,
                fileName = op.str("file_name", "file") ?: "",
                slot = op.str("slot"),
                saveId = op.long("save_id"),
                source = op.str("source"),
                serverContentHash = op.str("server_content_hash", "content_hash")?.lowercase(),
                serverUpdatedAt = op.str("server_updated_at", "updated_at"),
                reason = op.str("reason"),
            )
        }
        return NegotiateResult(sessionId, ops)
    }

    fun save(o: JsonObject): ServerSave? {
        val id = o.long("id") ?: return null
        return ServerSave(
            id = id,
            romId = o.long("rom_id") ?: 0L,
            fileName = o.str("file_name") ?: return null,
            slot = o.str("slot"),
            emulator = o.str("emulator"),
            contentHash = o.str("content_hash")?.lowercase(),
            sizeBytes = o.long("file_size_bytes") ?: 0L,
            updatedAt = o.str("updated_at"),
            deviceName = o.obj("device")?.str("name") ?: o.str("device_name", "device_id"),
        )
    }

    fun saves(json: JsonElement): List<ServerSave> = json.itemsArray().mapNotNull(::save)
}
