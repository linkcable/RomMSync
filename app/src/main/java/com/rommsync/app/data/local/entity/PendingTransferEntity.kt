package com.rommsync.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A ROM transfer waiting for a free slot. Only [com.rommsync.app.data.prefs.AppSettings.maxConcurrentTransfers]
 * transfers are handed to WorkManager at once; the rest wait here (in order) so bandwidth is
 * shared between a few downloads instead of split across dozens.
 */
@Entity(tableName = "pending_transfers")
data class PendingTransferEntity(
    /** Same key as the WorkManager unique work name (`dl-<romId>` / `ul-<hash>`). */
    @PrimaryKey val key: String,
    /** "DOWNLOAD" or "UPLOAD". */
    val direction: String,
    val romId: Long?,
    val localPath: String?,
    val title: String,
    val platformSlug: String,
    val sizeBytes: Long,
    val createdAt: Long = System.currentTimeMillis(),
)
