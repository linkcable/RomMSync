package com.rommsync.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A save that changed on both sides. Neither copy has been touched: the server copy sits in
 * [stagedServerPath] (app-internal) until the user chooses a [ConflictResolution].
 */
@Entity(
    tableName = "pending_conflicts",
    indices = [Index(value = ["profileId", "romId", "slot", "saveName"], unique = true)],
)
data class PendingConflictEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: String,
    val romId: Long,
    val gameTitle: String,
    val platformSlug: String,
    val slot: String,
    val saveName: String,
    val saveType: SaveType,
    val localPath: String,
    // Local side
    val localMd5: String,
    val localSize: Long,
    val localModified: Long,
    // Server side
    val serverSaveId: Long?,
    val serverMd5: String?,
    val serverSize: Long,
    val serverModified: String?,
    val serverSource: String?,
    val stagedServerPath: String,
    val reason: String?,
    val detectedAt: Long = System.currentTimeMillis(),
)
