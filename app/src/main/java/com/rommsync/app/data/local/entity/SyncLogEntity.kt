package com.rommsync.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Human-readable activity feed entry. */
@Entity(tableName = "sync_log", indices = [Index("timestamp"), Index("type")])
data class SyncLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val type: SyncLogType,
    val title: String,
    val message: String,
    /** Raw technical detail (HTTP code, exception) shown in an expandable section. */
    val details: String? = null,
)
