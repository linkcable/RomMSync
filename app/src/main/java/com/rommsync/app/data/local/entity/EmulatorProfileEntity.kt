package com.rommsync.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A save-sync mapping for one emulator (or one emulator + platform pair, for multi-system apps
 * like RetroArch). Profiles are user-editable and seeded from `assets/emulator_profiles_seed.json`.
 */
@Entity(tableName = "emulator_profiles")
data class EmulatorProfileEntity(
    @PrimaryKey val profileId: String,
    val displayName: String,
    /** Must match a RomM platform slug (e.g. `switch`, `n3ds`, `ps2`, `gba`). */
    val platformSlug: String,
    /** Absolute filesystem path, or a SAF tree URI (`content://...`) for `Android/data` locations. */
    val saveRootPath: String,
    val saveType: SaveType,
    val matchStrategy: MatchStrategy,
    /** Value sent to RomM as `emulator` so the web UI groups saves per emulator. */
    val emulatorTag: String,
    /** RomM save slot. Most users want one slot per emulator. */
    val slot: String = "default",
    /** For SINGLE_FILE profiles: extensions (no dot) that count as saves. Empty = any file. */
    val fileExtensions: List<String> = emptyList(),
    /**
     * For DIRECTORY/TITLE_ID profiles: how many folder levels below [saveRootPath] the per-game
     * folders live. E.g. Switch NAND `save/0000000000000000/<userId>/<TitleID>` from `save/` = 3.
     */
    val searchDepth: Int = 1,
    val enabled: Boolean = true,
    val notes: String? = null,
)
