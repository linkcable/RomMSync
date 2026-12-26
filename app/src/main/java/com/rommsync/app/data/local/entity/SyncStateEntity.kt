package com.rommsync.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The last agreed-upon ("baseline") version of one save, i.e. the content both this device and
 * the server had after the most recent successful sync. Divergence on both sides from this
 * baseline is what defines a conflict.
 */
@Entity(
    tableName = "sync_state",
    indices = [Index(value = ["profileId", "romId", "slot", "saveName"], unique = true)],
)
data class SyncStateEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: String,
    val romId: Long,
    val slot: String,
    /** File name used on the server (for DIRECTORY saves: `<folder>.zip`). */
    val saveName: String,
    /** Absolute path or SAF document URI of the save file/folder on this device. */
    val localPath: String,
    val lastSyncedMd5: String?,
    val serverSaveId: Long?,
    val lastSyncedAt: Long?,
    /** Set when the user linked this save by hand (MANUAL_LINK). */
    val manualLink: Boolean = false,
)
