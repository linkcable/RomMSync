package com.rommsync.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.local.entity.RomManifestEntity
import kotlinx.coroutines.flow.Flow

/** Unified row for the Library screen: server ROMs plus local-only files. */
data class LibraryRow(
    val romId: Long?,
    val title: String,
    val platformSlug: String,
    val fileName: String,
    val fileSize: Long,
    val coverUrl: String?,
    val localPath: String?,
    val md5Hash: String?,
    /** One of SYNCED, MISSING_LOCALLY, UPLOADING, UNMATCHED. */
    val status: String,
    val lastError: String?,
    /** Updates and DLC on the server that this device doesn't have, for games it does have. */
    val missingAddOns: Int = 0,
)

data class ManifestStats(val total: Int, val mirrored: Int, val mirroredBytes: Long)

@Dao
interface RomManifestDao {
    @Query("SELECT * FROM rom_manifest WHERE romId = :romId")
    suspend fun byId(romId: Long): RomManifestEntity?

    @Query("SELECT * FROM rom_manifest WHERE romId IN (:romIds)")
    suspend fun byIds(romIds: List<Long>): List<RomManifestEntity>

    @Query("SELECT * FROM rom_manifest WHERE romId = :romId")
    fun observeById(romId: Long): Flow<RomManifestEntity?>

    @Query("SELECT * FROM rom_manifest WHERE platformId = :platformId")
    suspend fun byPlatform(platformId: Long): List<RomManifestEntity>

    @Query("SELECT * FROM rom_manifest WHERE platformSlug = :slug OR platformFsSlug = :slug")
    suspend fun byPlatformSlug(slug: String): List<RomManifestEntity>

    @Query("SELECT * FROM rom_manifest WHERE md5Hash = :md5 COLLATE NOCASE")
    suspend fun byMd5(md5: String): List<RomManifestEntity>

    @Query("SELECT * FROM rom_manifest WHERE sha1Hash = :sha1 COLLATE NOCASE")
    suspend fun bySha1(sha1: String): List<RomManifestEntity>

    @Query("SELECT * FROM rom_manifest WHERE titleId = :titleId COLLATE NOCASE")
    suspend fun byTitleId(titleId: String): List<RomManifestEntity>

    @Query("SELECT * FROM rom_manifest WHERE localPath = :path LIMIT 1")
    suspend fun byLocalPath(path: String): RomManifestEntity?

    @Query("SELECT * FROM rom_manifest")
    suspend fun all(): List<RomManifestEntity>

    @Query("UPDATE rom_manifest SET hiddenReason = :reason WHERE romId IN (:romIds)")
    suspend fun setHidden(romIds: List<Long>, reason: String?)

    /** Files that can be a whole game: those of single-file ROMs and, on Switch, everything but add-ons. */
    @Query("SELECT f.* FROM rom_files f JOIN rom_manifest m ON m.romId = f.romId WHERE m.platformId = :platformId AND (m.hasMultipleFiles = 0 OR (:addOnAware AND f.contentKind IS NULL))")
    suspend fun singleFiles(platformId: Long, addOnAware: Boolean = false): List<RomFileEntity>

    /** Updates and DLC inside the game folders of a platform. */
    @Query("SELECT f.* FROM rom_files f JOIN rom_manifest m ON m.romId = f.romId WHERE m.platformId = :platformId AND m.hasMultipleFiles = 1 AND f.contentKind IS NOT NULL")
    suspend fun addOns(platformId: Long): List<RomFileEntity>

    @Query("SELECT f.* FROM rom_files f JOIN rom_manifest m ON m.romId = f.romId WHERE f.romId = :romId AND m.hasMultipleFiles = 1 AND f.contentKind IS NOT NULL ORDER BY f.contentKind DESC, f.fileName")
    fun observeAddOns(romId: Long): Flow<List<RomFileEntity>>

    @Query("UPDATE rom_files SET localPath = :path, superseded = :superseded WHERE fileId = :fileId")
    suspend fun setAddOnState(fileId: Long, path: String?, superseded: Boolean)

    @Query("SELECT fileId, localPath, superseded FROM rom_files WHERE romId IN (:romIds) AND (localPath IS NOT NULL OR superseded)")
    suspend fun addOnStates(romIds: List<Long>): List<AddOnState>

    data class AddOnState(val fileId: Long, val localPath: String?, val superseded: Boolean)

    @Query("SELECT romId FROM rom_manifest WHERE localPath IS NOT NULL")
    suspend fun linkedIds(): List<Long>

    @Query("SELECT romId FROM rom_manifest")
    suspend fun allIds(): List<Long>

    @Upsert
    suspend fun upsertRoms(items: List<RomManifestEntity>)

    @Upsert
    suspend fun upsertFiles(items: List<RomFileEntity>)

    @Query("DELETE FROM rom_files WHERE romId IN (:romIds)")
    suspend fun deleteFilesFor(romIds: List<Long>)

    @Query("SELECT * FROM rom_files WHERE romId = :romId ORDER BY relativePath")
    suspend fun filesFor(romId: Long): List<RomFileEntity>

    @Query("DELETE FROM rom_manifest WHERE romId IN (:romIds)")
    suspend fun deleteByIds(romIds: List<Long>)

    @Query("UPDATE rom_manifest SET localPath = :path, linkedAt = :at WHERE romId = :romId")
    suspend fun linkLocal(romId: Long, path: String?, at: Long? = System.currentTimeMillis())

    /** Clears a stale link (e.g. the user deleted the file) so the ROM is re-pulled. */
    @Query("UPDATE rom_manifest SET localPath = NULL, linkedAt = NULL WHERE localPath = :path")
    suspend fun unlinkPath(path: String)

    /**
     * Upserts one page of the server index while preserving the local link columns, which the
     * server knows nothing about.
     */
    @Transaction
    suspend fun mergePage(roms: List<RomManifestEntity>, files: List<RomFileEntity>) {
        if (roms.isEmpty()) return
        val ids = roms.map { it.romId }
        val links = ids.chunked(500).flatMap { linksFor(it) }.associateBy { it.romId }
        upsertRoms(roms.map { r ->
            links[r.romId]?.let {
                r.copy(
                    localPath = it.localPath, linkedAt = it.linkedAt,
                    // Recomputed once the whole index has arrived (ManifestSync).
                    hiddenReason = r.hiddenReason ?: it.hiddenReason,
                    // Keep a 404 verdict until the server's entry changes (e.g. after a rescan).
                    unavailableReason = if (it.updatedAt == r.updatedAt) it.unavailableReason else null,
                )
            } ?: r
        })
        val addOns = ids.chunked(500).flatMap { addOnStates(it) }.associateBy { it.fileId }
        ids.chunked(500).forEach { deleteFilesFor(it) }
        if (files.isNotEmpty()) upsertFiles(files.map { f -> addOns[f.fileId]?.let { f.copy(localPath = it.localPath, superseded = it.superseded) } ?: f })
    }

    @Query("SELECT romId, localPath, linkedAt, unavailableReason, updatedAt, hiddenReason FROM rom_manifest WHERE romId IN (:ids)")
    suspend fun linksFor(ids: List<Long>): List<LinkProjection>

    data class LinkProjection(val romId: Long, val localPath: String?, val linkedAt: Long?, val unavailableReason: String?, val updatedAt: String?, val hiddenReason: String?)

    @Query("UPDATE rom_manifest SET unavailableReason = :reason WHERE romId = :romId")
    suspend fun setUnavailable(romId: Long, reason: String?)

    @Query(
        """
        SELECT COUNT(*) AS total,
               SUM(CASE WHEN localPath IS NOT NULL THEN 1 ELSE 0 END) AS mirrored,
               COALESCE(SUM(CASE WHEN localPath IS NOT NULL THEN fileSize ELSE 0 END), 0) AS mirroredBytes
        FROM rom_manifest WHERE hiddenReason IS NULL
        """,
    )
    fun observeStats(): Flow<ManifestStats>

    @Query(
        """
        SELECT m.romId AS romId, m.title AS title, m.platformSlug AS platformSlug,
               m.fileName AS fileName, m.fileSize AS fileSize, m.coverUrl AS coverUrl,
               m.localPath AS localPath, m.md5Hash AS md5Hash,
               CASE WHEN m.localPath IS NOT NULL THEN 'SYNCED'
                    WHEN m.serverFileMissing = 1 OR m.unavailableReason IS NOT NULL THEN 'SERVER_MISSING'
                    ELSE 'MISSING_LOCALLY' END AS status,
               m.unavailableReason AS lastError,
               CASE WHEN m.localPath IS NULL OR m.hasMultipleFiles = 0 THEN 0 ELSE
                   (SELECT COUNT(*) FROM rom_files f WHERE f.romId = m.romId AND f.contentKind IS NOT NULL AND f.localPath IS NULL AND f.superseded = 0)
               END AS missingAddOns
        FROM rom_manifest m WHERE m.hiddenReason IS NULL
        UNION ALL
        SELECT NULL AS romId, l.fileName AS title, l.platformSlug AS platformSlug,
               l.fileName AS fileName, l.sizeBytes AS fileSize, NULL AS coverUrl,
               l.path AS localPath, l.md5Hash AS md5Hash,
               CASE WHEN l.status IN ('UPLOADING', 'UPLOAD_QUEUED', 'AWAITING_INDEX') THEN 'UPLOADING' ELSE 'UNMATCHED' END AS status,
               l.lastError AS lastError, 0 AS missingAddOns
        FROM local_roms l
        WHERE l.romId IS NULL AND l.status != 'LINKED'
        ORDER BY title COLLATE NOCASE
        """,
    )
    fun observeLibrary(): Flow<List<LibraryRow>>
}
