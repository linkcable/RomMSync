package com.rommsync.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.rommsync.app.data.local.entity.PendingConflictEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingConflictDao {
    @Query("SELECT * FROM pending_conflicts ORDER BY detectedAt DESC")
    fun observeAll(): Flow<List<PendingConflictEntity>>

    @Query("SELECT COUNT(*) FROM pending_conflicts")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM pending_conflicts WHERE id = :id")
    fun observeById(id: Long): Flow<PendingConflictEntity?>

    @Query("SELECT * FROM pending_conflicts WHERE id = :id")
    suspend fun byId(id: Long): PendingConflictEntity?

    @Query("SELECT * FROM pending_conflicts WHERE profileId = :profileId AND romId = :romId AND slot = :slot AND saveName = :saveName")
    suspend fun find(profileId: String, romId: Long, slot: String, saveName: String): PendingConflictEntity?

    /** Returns -1 when a conflict for the same save is already pending (nothing is replaced). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(conflict: PendingConflictEntity): Long

    @Query("DELETE FROM pending_conflicts WHERE id = :id")
    suspend fun delete(id: Long)
}
