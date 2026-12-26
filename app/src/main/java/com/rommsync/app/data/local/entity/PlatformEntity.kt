package com.rommsync.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A RomM platform plus the device-side mirror settings for it.
 *
 * The local ROM folder defaults to `<romRoot>/<fsSlug>` (matching RomM's own folder layout) unless
 * [localRomDir] overrides it.
 */
@Entity(tableName = "platforms")
data class PlatformEntity(
    @PrimaryKey val platformId: Long,
    val slug: String,
    val fsSlug: String,
    val name: String,
    val romCount: Int,
    /** Absolute path override for this platform's local ROM folder, or null to use the default. */
    val localRomDir: String? = null,
    /** When false, this platform is ignored by both pull and push. */
    val mirrorEnabled: Boolean = true,
)
