package com.rommsync.app.data.local

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.rommsync.app.data.local.dao.EmulatorProfileDao
import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.PendingConflictDao
import com.rommsync.app.data.local.dao.PendingTransferDao
import com.rommsync.app.data.local.dao.PlatformDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.dao.SyncLogDao
import com.rommsync.app.data.local.dao.SyncStateDao
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.LocalRomEntity
import com.rommsync.app.data.local.entity.PendingConflictEntity
import com.rommsync.app.data.local.entity.PendingTransferEntity
import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.local.entity.RomManifestEntity
import com.rommsync.app.data.local.entity.SyncLogEntity
import com.rommsync.app.data.local.entity.SyncStateEntity
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Database(
    entities = [
        PlatformEntity::class,
        RomManifestEntity::class,
        RomFileEntity::class,
        LocalRomEntity::class,
        EmulatorProfileEntity::class,
        SyncStateEntity::class,
        PendingConflictEntity::class,
        SyncLogEntity::class,
        PendingTransferEntity::class,
    ],
    version = 5,
    exportSchema = true,
    // v2 (0.0.3): pending_transfers. v3 (0.0.4): server-missing flags on rom_manifest.
    // v4 (0.0.5): hiddenReason on rom_manifest. v5 (0.0.6): Switch updates/DLC on rom_files and local_roms.
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5)],
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun platformDao(): PlatformDao
    abstract fun romManifestDao(): RomManifestDao
    abstract fun localRomDao(): LocalRomDao
    abstract fun emulatorProfileDao(): EmulatorProfileDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun pendingConflictDao(): PendingConflictDao
    abstract fun syncLogDao(): SyncLogDao
    abstract fun pendingTransferDao(): PendingTransferDao

    companion object {
        const val NAME = "rommsync.db"
    }
}

/** Enums are stored by name natively by Room; only list columns need a converter. */
class Converters {
    private val listSerializer = ListSerializer(String.serializer())

    @TypeConverter
    fun fromList(value: List<String>): String = Json.encodeToString(listSerializer, value)

    @TypeConverter
    fun toList(value: String): List<String> =
        runCatching { Json.decodeFromString(listSerializer, value) }.getOrDefault(emptyList())
}
