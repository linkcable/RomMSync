package com.rommsync.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.rommsync.app.data.local.entity.SyncStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncStateDao {
    @Query("SELECT * FROM sync_state WHERE profileId = :profileId AND romId = :romId AND slot = :slot AND saveName = :saveName")
    suspend fun find(profileId: String, romId: Long, slot: String, saveName: String): SyncStateEntity?

    @Query("SELECT * FROM sync_state WHERE profileId = :profileId")
    suspend fun forProfile(profileId: String): List<SyncStateEntity>

    @Query("SELECT * FROM sync_state WHERE profileId = :profileId AND manualLink = 1")
    suspend fun manualLinks(profileId: String): List<SyncStateEntity>

    @Query("SELECT * FROM sync_state WHERE romId = :romId")
    fun observeForRom(romId: Long): Flow<List<SyncStateEntity>>

    @Upsert
    suspend fun upsert(state: SyncStateEntity)

    /** Inserts or updates by the natural key, keeping the existing row id. */
    suspend fun upsertByKey(state: SyncStateEntity) {
        val existing = find(state.profileId, state.romId, state.slot, state.saveName)
        upsert(if (existing != null) state.copy(id = existing.id, manualLink = existing.manualLink || state.manualLink) else state)
    }

    @Query("DELETE FROM sync_state WHERE id = :id")
    suspend fun delete(id: Long)
}
