package com.rommsync.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.rommsync.app.data.local.entity.PlatformEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PlatformDao {
    @Query("SELECT * FROM platforms ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<PlatformEntity>>

    @Query("SELECT * FROM platforms")
    suspend fun getAll(): List<PlatformEntity>

    @Query("SELECT * FROM platforms WHERE slug = :slug OR fsSlug = :slug LIMIT 1")
    suspend fun bySlug(slug: String): PlatformEntity?

    @Query("SELECT * FROM platforms WHERE platformId = :id")
    suspend fun byId(id: Long): PlatformEntity?

    @Upsert
    suspend fun upsert(items: List<PlatformEntity>)

    @Query("UPDATE platforms SET localRomDir = :dir WHERE platformId = :id")
    suspend fun setLocalDir(id: Long, dir: String?)

    @Query("UPDATE platforms SET mirrorEnabled = :enabled WHERE platformId = :id")
    suspend fun setMirrorEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM platforms WHERE platformId NOT IN (:keep)")
    suspend fun deleteExcept(keep: List<Long>)

    /**
     * Merge fresh server data while preserving user-owned columns (dir override, enabled flag).
     * Platforms the server no longer has are dropped: they would claim folders of current ones.
     */
    @Transaction
    suspend fun mergeFromServer(fresh: List<PlatformEntity>) {
        val existing = getAll().associateBy { it.platformId }
        upsert(fresh.map { f ->
            existing[f.platformId]?.let { e ->
                f.copy(localRomDir = e.localRomDir, mirrorEnabled = e.mirrorEnabled)
            } ?: f
        })
        if (fresh.isNotEmpty()) deleteExcept(fresh.map { it.platformId })
    }
}
