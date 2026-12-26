package com.rommsync.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.rommsync.app.data.local.entity.LocalRomEntity
import com.rommsync.app.data.local.entity.LocalRomStatus

@Dao
interface LocalRomDao {
    @Query("SELECT * FROM local_roms WHERE path = :path")
    suspend fun byPath(path: String): LocalRomEntity?

    @Query("SELECT * FROM local_roms WHERE platformId = :platformId")
    suspend fun byPlatform(platformId: Long): List<LocalRomEntity>

    @Query("SELECT * FROM local_roms WHERE status = :status")
    suspend fun byStatus(status: LocalRomStatus): List<LocalRomEntity>

    @Upsert
    suspend fun upsert(item: LocalRomEntity)

    @Query("UPDATE local_roms SET status = :status, lastError = :error WHERE path = :path")
    suspend fun setStatus(path: String, status: LocalRomStatus, error: String? = null)

    @Query("UPDATE local_roms SET romId = :romId, status = 'LINKED', lastError = NULL WHERE path = :path")
    suspend fun link(path: String, romId: Long)

    @Query("DELETE FROM local_roms WHERE path = :path")
    suspend fun delete(path: String)

    @Query("DELETE FROM local_roms WHERE platformId = :platformId AND contentKind IS NULL AND path NOT IN (:keep)")
    suspend fun pruneMissing(platformId: Long, keep: List<String>)

    @Query("DELETE FROM local_roms WHERE platformId = :platformId AND contentKind IS NULL")
    suspend fun clearPlatform(platformId: Long)
}
