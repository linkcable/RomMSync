package com.rommsync.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A file or folder discovered in a mapped local ROM directory.
 *
 * Hashes are cached and only recomputed when [sizeBytes] or [lastModified] change, so a periodic
 * scan of a multi-terabyte library stays cheap.
 */
@Entity(
    tableName = "local_roms",
    indices = [Index("platformSlug"), Index("romId"), Index("status")],
)
data class LocalRomEntity(
    @PrimaryKey val path: String,
    val platformSlug: String,
    val platformId: Long,
    val fileName: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
    val md5Hash: String? = null,
    val sha1Hash: String? = null,
    val titleId: String? = null,
    /** Server ROM this file is linked to, if any. */
    val romId: Long? = null,
    val status: LocalRomStatus = LocalRomStatus.PENDING,
    val lastError: String? = null,
    val scannedAt: Long = System.currentTimeMillis(),
    /** `UPDATE` or `DLC` for Switch add-ons; these rows are managed by AddOnReconciler. */
    val contentKind: String? = null,
    /** Server game an add-on belongs to. Unlike [romId], also set before it's uploaded. */
    val baseRomId: Long? = null,
)
