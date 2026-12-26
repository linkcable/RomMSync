package com.rommsync.app.sync

import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.SaveType
import com.rommsync.app.sync.storage.StorageNode
import java.io.File

/** One game's save as found on disk, already matched to a server ROM. */
data class SaveUnit(
    val profile: EmulatorProfileEntity,
    val romId: Long,
    val gameTitle: String,
    val node: StorageNode,
    /** Name used on the server; folder saves become `<folder>.zip`. */
    val saveName: String,
    val manual: Boolean,
) {
    val isDirectory: Boolean get() = profile.saveType == SaveType.DIRECTORY
}

/** A save unit with its content fingerprint. [payload] is the file that gets uploaded. */
data class HashedSave(
    val unit: SaveUnit,
    val md5: String,
    val sha1: String,
    val size: Long,
    val modified: Long,
    val payload: File?,
)
