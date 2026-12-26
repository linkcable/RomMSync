package com.rommsync.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Cached copy of one ROM from the server's `GET /api/roms` index.
 *
 * [localPath] links the server ROM to a file on this device. It is set either when this app
 * downloads the ROM or when the deduplication step proves an existing local file is the same
 * ROM (even under a different file name).
 */
@Entity(
    tableName = "rom_manifest",
    indices = [
        Index("platformSlug"),
        Index("md5Hash"),
        Index("sha1Hash"),
        Index("titleId"),
        Index("fileName"),
        Index(value = ["localPath"], unique = true),
    ],
)
data class RomManifestEntity(
    @PrimaryKey val romId: Long,
    val platformId: Long,
    val platformSlug: String,
    val platformFsSlug: String,
    val title: String,
    /** `fs_name` on the server: the file (or folder, for multi-file ROMs) name with extension. */
    val fileName: String,
    val fileSize: Long,
    val md5Hash: String?,
    val sha1Hash: String?,
    val crc32Hash: String?,
    val titleId: String?,
    val coverUrl: String?,
    val updatedAt: String?,
    val hasMultipleFiles: Boolean,
    /** Absolute local path once mirrored/linked; null means "missing locally". */
    val localPath: String? = null,
    val linkedAt: Long? = null,
    /** RomM says the file isn't on its disk (`has_file_on_disk=false` / `missing_from_fs`). Never downloaded. */
    @ColumnInfo(defaultValue = "0") val serverFileMissing: Boolean = false,
    /** Set when a download got 404 from both RomM download routes; cleared when the server entry changes. */
    val unavailableReason: String? = null,
    /** Set for empty entries and ones superseded by another entry; these are neither shown nor synced. */
    val hiddenReason: String? = null,
)

/** One physical file belonging to a ROM (`files` in the RomM schema). Needed for downloads. */
@Entity(
    tableName = "rom_files",
    foreignKeys = [
        ForeignKey(
            entity = RomManifestEntity::class,
            parentColumns = ["romId"],
            childColumns = ["romId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("romId")],
)
data class RomFileEntity(
    @PrimaryKey val fileId: Long,
    val romId: Long,
    val fileName: String,
    /** Path relative to the ROM's own folder (multi-file ROMs) or just the file name. */
    val relativePath: String,
    val sizeBytes: Long,
    val md5Hash: String?,
    /** `UPDATE` or `DLC` for Switch add-ons ([com.rommsync.app.sync.SwitchContent]), else null. */
    val contentKind: String? = null,
    /** Where an add-on is on this device; null when it isn't, or for other files. */
    val localPath: String? = null,
    /** An update that a newer one, here or on the server, makes unnecessary. */
    @ColumnInfo(defaultValue = "0") val superseded: Boolean = false,
)
