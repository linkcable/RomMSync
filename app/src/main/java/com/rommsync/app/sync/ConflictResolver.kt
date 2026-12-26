package com.rommsync.app.sync

import com.rommsync.app.data.local.dao.EmulatorProfileDao
import com.rommsync.app.data.local.dao.PendingConflictDao
import com.rommsync.app.data.local.dao.SyncStateDao
import com.rommsync.app.data.local.entity.ConflictResolution
import com.rommsync.app.data.local.entity.PendingConflictEntity
import com.rommsync.app.data.local.entity.SyncLogType
import com.rommsync.app.data.local.entity.SyncStateEntity
import com.rommsync.app.sync.storage.StorageResolver
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Applies the user's explicit choice for a [PendingConflictEntity]. */
@Singleton
class ConflictResolver @Inject constructor(
    private val conflictDao: PendingConflictDao,
    private val profileDao: EmulatorProfileDao,
    private val stateDao: SyncStateDao,
    private val storage: StorageResolver,
    private val transfer: SaveTransfer,
    private val discovery: SaveDiscovery,
    private val notifications: Notifications,
    private val logger: SyncLogger,
) {
    suspend fun resolve(conflictId: Long, choice: ConflictResolution) {
        val c = conflictDao.byId(conflictId) ?: return
        val profile = profileDao.byId(c.profileId) ?: throw IOException("Emulator profile ${c.profileId} was deleted")
        val staged = File(c.stagedServerPath)
        val localNode = storage.resolve(c.localPath)
        val unit = localNode?.let { SaveUnit(profile, c.romId, c.gameTitle, it, c.saveName, manual = false) }

        val finalMd5: String
        var saveId = c.serverSaveId
        val summary: String
        when (choice) {
            ConflictResolution.KEEP_LOCAL -> {
                val u = unit?.takeIf { it.node.exists() } ?: throw IOException("Local save is gone; choose Keep Server instead")
                val hashed = transfer.fingerprint(u)
                val saved = transfer.upload(hashed, sessionId = null, overwrite = true) // explicit user consent
                saveId = saved?.id ?: saveId
                finalMd5 = hashed.md5
                summary = "Kept this device's save and overwrote the server copy"
            }
            ConflictResolution.KEEP_SERVER -> {
                if (!staged.exists()) throw IOException("Staged server copy is missing; run Sync Now to re-fetch")
                val backup = localNode?.takeIf { it.exists() }?.let { transfer.backup(it, profile, "replaced-by-server") }
                val parent = localNode?.parent()
                transfer.install(staged, profile, localNode, parent, localNode?.name ?: c.saveName, backupFirst = false)
                finalMd5 = c.serverMd5 ?: HashAndTitleIdUtil.md5(staged.inputStream())
                summary = "Installed the server save" + (backup?.let { ". Local copy backed up to ${it.parent}" } ?: "")
            }
            ConflictResolution.KEEP_BOTH -> {
                if (!staged.exists()) throw IOException("Staged server copy is missing; run Sync Now to re-fetch")
                val u = unit?.takeIf { it.node.exists() }
                // 1. Keep a named, user-visible copy of the local save…
                val backup = u?.let { transfer.backup(it.node, profile, "kept-local-copy") }
                // 2. …and park it on the server in a separate slot so it survives a device wipe.
                if (u != null) runCatching {
                    val hashed = transfer.fingerprint(u)
                    transfer.upload(hashed, null, overwrite = true, slotOverride = "${profile.slot}-local-backup",
                        nameOverride = "${c.saveName.substringBeforeLast('.')}.local-${System.currentTimeMillis() / 1000}.${c.saveName.substringAfterLast('.', "sav")}")
                }.onFailure { logger.error("${c.gameTitle}: backup upload failed (local backup still kept)", it) }
                // 3. Install the server version.
                transfer.install(staged, profile, localNode, localNode?.parent(), localNode?.name ?: c.saveName, backupFirst = backup == null)
                finalMd5 = c.serverMd5 ?: HashAndTitleIdUtil.md5(staged.inputStream())
                summary = "Installed the server save and kept the local one as a backup" + (backup?.let { " (${it.parent})" } ?: "")
            }
        }

        // The resolved content becomes the new baseline for both sides.
        val installedPath = storage.resolve(c.localPath)?.id
            ?: localNode?.let { n -> n.parent()?.child(n.name)?.id } ?: c.localPath
        stateDao.upsertByKey(SyncStateEntity(
            profileId = c.profileId, romId = c.romId, slot = c.slot, saveName = c.saveName,
            localPath = installedPath, lastSyncedMd5 = finalMd5, serverSaveId = saveId,
            lastSyncedAt = System.currentTimeMillis(),
        ))
        if (choice != ConflictResolution.KEEP_LOCAL) saveId?.let { transfer.markDownloaded(it, finalMd5) }

        conflictDao.delete(c.id)
        staged.parentFile?.deleteRecursively()
        notifications.cancelConflict(c.id)
        logger.log(SyncLogType.CONFLICT_RESOLVED, c.gameTitle, summary)
    }

    /** Folder that holds the staged copy, exposed for the review screen's "open" affordance. */
    fun stagingRoot(): File = discovery.stagingDir("conflicts")
}
