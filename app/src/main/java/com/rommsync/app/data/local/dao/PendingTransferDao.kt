package com.rommsync.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.rommsync.app.data.local.entity.PendingTransferEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingTransferDao {
    @Query("SELECT * FROM pending_transfers ORDER BY createdAt, key")
    fun observeAll(): Flow<List<PendingTransferEntity>>

    @Query("SELECT * FROM pending_transfers ORDER BY createdAt, key LIMIT :limit")
    suspend fun next(limit: Int): List<PendingTransferEntity>

    /** Keeps the original queue position if the same transfer is requested again. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: PendingTransferEntity)

    @Query("DELETE FROM pending_transfers WHERE `key` = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM pending_transfers")
    suspend fun clear()

    @Query("SELECT * FROM pending_transfers WHERE direction = 'DOWNLOAD'")
    suspend fun downloads(): List<PendingTransferEntity>
}
