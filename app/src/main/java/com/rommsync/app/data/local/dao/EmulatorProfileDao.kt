package com.rommsync.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface EmulatorProfileDao {
    @Query("SELECT * FROM emulator_profiles ORDER BY displayName COLLATE NOCASE")
    fun observeAll(): Flow<List<EmulatorProfileEntity>>

    @Query("SELECT * FROM emulator_profiles WHERE enabled = 1")
    suspend fun enabled(): List<EmulatorProfileEntity>

    @Query("SELECT * FROM emulator_profiles WHERE profileId = :id")
    suspend fun byId(id: String): EmulatorProfileEntity?

    @Query("SELECT * FROM emulator_profiles WHERE platformSlug = :slug")
    suspend fun byPlatform(slug: String): List<EmulatorProfileEntity>

    @Query("SELECT COUNT(*) FROM emulator_profiles")
    suspend fun count(): Int

    @Upsert
    suspend fun upsert(profile: EmulatorProfileEntity)

    /** Seeding never clobbers a profile the user already has. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(profiles: List<EmulatorProfileEntity>)

    @Query("UPDATE emulator_profiles SET enabled = :enabled WHERE profileId = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("DELETE FROM emulator_profiles WHERE profileId = :id")
    suspend fun delete(id: String)
}
