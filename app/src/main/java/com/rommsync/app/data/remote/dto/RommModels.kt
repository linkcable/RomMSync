package com.rommsync.app.data.remote.dto

import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.local.entity.RomManifestEntity

/** Parsed `GET /api/roms` page. */
data class RomPage(val items: List<RomManifestEntity>, val files: List<RomFileEntity>, val total: Int?)

data class ServerInfo(val version: String?, val saveSyncAvailable: Boolean?)

/** Normalised action of one negotiate operation. */
enum class SyncAction { UPLOAD, DOWNLOAD, CONFLICT, NO_OP, UNKNOWN }

data class SyncOperation(
    val action: SyncAction,
    val romId: Long,
    val fileName: String,
    val slot: String?,
    val saveId: Long?,
    /** Optional explicit download URL/path (`source`), e.g. `/api/saves/42/content`. */
    val source: String?,
    val serverContentHash: String?,
    val serverUpdatedAt: String?,
    val reason: String?,
)

data class NegotiateResult(val sessionId: String?, val operations: List<SyncOperation>)

data class ServerSave(
    val id: Long,
    val romId: Long,
    val fileName: String,
    val slot: String?,
    val emulator: String?,
    val contentHash: String?,
    val sizeBytes: Long,
    val updatedAt: String?,
    val deviceName: String?,
)

