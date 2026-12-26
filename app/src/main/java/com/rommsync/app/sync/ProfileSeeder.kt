package com.rommsync.app.sync

import android.content.Context
import com.rommsync.app.data.local.dao.EmulatorProfileDao
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.MatchStrategy
import com.rommsync.app.data.local.entity.SaveType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import android.os.Environment
import javax.inject.Inject
import javax.inject.Singleton

/** Schema of `assets/emulator_profiles_seed.json` (also used for JSON import/export). */
@Serializable
data class ProfileSeed(
    val profile_id: String,
    val display_name: String,
    val platform_slug: String,
    val save_root_path: String,
    val save_type: String,
    val match_strategy: String,
    val emulator_tag: String,
    val slot: String = "default",
    val file_extensions: List<String> = emptyList(),
    val search_depth: Int = 1,
    val enabled: Boolean = false,
    val notes: String? = null,
)

@Serializable
data class ProfileSeedFile(val version: Int = 1, val profiles: List<ProfileSeed>)

@Singleton
class ProfileSeeder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: EmulatorProfileDao,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    /** Inserts seed profiles that don't exist yet. Seeds start disabled until the user confirms paths. */
    suspend fun seedIfNeeded() {
        val text = context.assets.open(SEED_ASSET).bufferedReader().use { it.readText() }
        dao.insertIfAbsent(parse(text))
    }

    fun parse(text: String): List<EmulatorProfileEntity> =
        json.decodeFromString(ProfileSeedFile.serializer(), text).profiles.map { it.toEntity() }

    fun export(profiles: List<EmulatorProfileEntity>): String =
        json.encodeToString(ProfileSeedFile.serializer(), ProfileSeedFile(profiles = profiles.map { it.toSeed() }))

    private fun ProfileSeed.toEntity() = EmulatorProfileEntity(
        profileId = profile_id,
        displayName = display_name,
        platformSlug = platform_slug,
        saveRootPath = save_root_path.replace("{sdcard}", Environment.getExternalStorageDirectory().absolutePath),
        saveType = runCatching { SaveType.valueOf(save_type) }.getOrDefault(SaveType.SINGLE_FILE),
        matchStrategy = runCatching { MatchStrategy.valueOf(match_strategy) }.getOrDefault(MatchStrategy.FILENAME_STEM),
        emulatorTag = emulator_tag,
        slot = slot,
        fileExtensions = file_extensions,
        searchDepth = search_depth,
        enabled = enabled,
        notes = notes,
    )

    private fun EmulatorProfileEntity.toSeed() = ProfileSeed(
        profileId, displayName, platformSlug, saveRootPath, saveType.name, matchStrategy.name,
        emulatorTag, slot, fileExtensions, searchDepth, enabled, notes,
    )

    companion object { const val SEED_ASSET = "emulator_profiles_seed.json" }
}
