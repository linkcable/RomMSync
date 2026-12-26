package com.rommsync.app.data.local.entity

/** How an emulator stores a game's save on disk. */
enum class SaveType {
    /** One file per game, e.g. `.srm`, `.sav`, `.mcd`. Uploaded as-is. */
    SINGLE_FILE,

    /** A folder per game (NAND / multi-file saves). Deterministically zipped for hashing & transfer. */
    DIRECTORY,
}

/** How a save on disk is matched to a RomM ROM. */
enum class MatchStrategy {
    /** `Pokemon Emerald.srm` ↔ ROM `Pokemon Emerald.gba`. */
    FILENAME_STEM,

    /** Save folder/file named after a Title ID (Switch, 3DS, Wii U, PS2 serial…). */
    TITLE_ID,

    /** Only saves the user explicitly linked from the Library detail sheet. */
    MANUAL_LINK,
}

/** Mirror status of a file found in a local ROM directory. */
enum class LocalRomStatus {
    /** Seen but not yet stable/hashed (still being copied). */
    PENDING,

    /** Matched to a server ROM; no transfer needed. */
    LINKED,

    /** Not on the server; queued for upload. */
    UPLOAD_QUEUED,
    UPLOADING,

    /** Upload finished; waiting for RomM to index it so it can be linked by name/hash. */
    AWAITING_INDEX,

    /** Could not be uploaded or matched (see lastError). */
    UNMATCHED,

    /** The user cancelled its upload; not uploaded again unless they ask or the file changes. */
    CANCELLED,
}

enum class SyncLogType {
    ROM_DOWNLOAD,
    ROM_UPLOAD,
    ROM_LINKED,
    SAVE_UPLOAD,
    SAVE_DOWNLOAD,
    CONFLICT_DETECTED,
    CONFLICT_RESOLVED,
    ERROR,
    INFO,
}

/** User decision for a pending save conflict. */
enum class ConflictResolution {
    /** Upload the local save and overwrite the server copy. */
    KEEP_LOCAL,

    /** Back up the local save, then install the server copy. */
    KEEP_SERVER,

    /** Keep the local save as a named backup copy and install the server copy. */
    KEEP_BOTH,
}
