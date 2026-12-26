package com.rommsync.app.sync

import android.os.Build
import com.rommsync.app.BuildConfig
import com.rommsync.app.data.local.dao.EmulatorProfileDao
import com.rommsync.app.data.local.dao.PendingConflictDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.dao.SyncStateDao
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.PendingConflictEntity
import com.rommsync.app.data.local.entity.SyncLogType
import com.rommsync.app.data.local.entity.SyncStateEntity
import com.rommsync.app.data.prefs.SecurePrefs
import com.rommsync.app.data.remote.ApiException
import com.rommsync.app.data.remote.RommApi
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.data.remote.bodyOrThrow
import com.rommsync.app.data.remote.dto.ServerSave
import com.rommsync.app.data.remote.dto.SyncAction
import com.rommsync.app.data.remote.dto.SyncOperation
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

data class SaveSyncResult(val uploaded: Int, val downloaded: Int, val conflicts: Int, val failed: Int)

/**
 * Save sync built on RomM's Device Sync Protocol.
 *
 * Safety rule: **a save is only ever overwritten on a clean fast-forward**, i.e. exactly one
 * side changed since the last agreed baseline ([SyncStateEntity.lastSyncedMd5]). The server's
 * plan is cross-checked against that local baseline, so even if RomM answers `upload`/`download`
 * while both sides diverged, it's turned into a conflict for the user to resolve.
 */
@Singleton
class SaveSyncEngine @Inject constructor(
    private val api: RommApi,
    private val prefs: SecurePrefs,
    private val profileDao: EmulatorProfileDao,
    private val romDao: RomManifestDao,
    private val stateDao: SyncStateDao,
    private val conflictDao: PendingConflictDao,
    private val discovery: SaveDiscovery,
    private val transfer: SaveTransfer,
    private val notifications: Notifications,
    private val logger: SyncLogger,
) {
    private var uploaded = 0
    private var downloaded = 0
    private var conflicts = 0
    private var failed = 0

    suspend fun syncAll(onPhase: (String) -> Unit): SaveSyncResult {
        uploaded = 0; downloaded = 0; conflicts = 0; failed = 0
        ensureDevice()
        for (profile in profileDao.enabled()) {
            coroutineContext.ensureActive()
            onPhase("Saves: ${profile.displayName}")
            try {
                syncProfile(profile)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                failed++
                logger.error("${profile.displayName}: save sync failed", t)
            }
        }
        cleanupZips()
        return SaveSyncResult(uploaded, downloaded, conflicts, failed)
    }

    /** Registers this handheld with RomM once; the id is reused for every negotiation. */
    suspend fun ensureDevice(): String? {
        prefs.current.deviceId?.let { return it }
        val body = buildJsonObject {
            put("name", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            put("platform", "android")
            put("client", "RomMSync")
            put("client_version", BuildConfig.VERSION_NAME)
            put("hostname", Build.DEVICE)
            put("sync_mode", "api")
        }
        val resp = api.registerDevice(body)
        if (resp.code() == 404) return null // server predates device sync; fallback planner works without it
        val id = RommParsers.deviceId(resp.bodyOrThrow("Register device")) ?: return null
        prefs.update { it.copy(deviceId = id) }
        return id
    }

    private suspend fun syncProfile(profile: EmulatorProfileEntity) {
        val units = discovery.discover(profile)
        val hashed = units.map { transfer.fingerprint(it) }
        val byKey = hashed.associateBy { it.unit.romId to it.unit.saveName }

        val (sessionId, ops) = plan(profile, hashed)
        var completed = 0
        var opFailed = 0
        for (op in ops) {
            coroutineContext.ensureActive()
            if (op.slot != null && op.slot != profile.slot) continue // other slots belong to other profiles
            val local = byKey[op.romId to op.fileName]
            try {
                execute(profile, op, local, sessionId)
                completed++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                opFailed++; failed++
                val title = local?.unit?.gameTitle ?: romDao.byId(op.romId)?.title ?: "ROM ${op.romId}"
                logger.error("$title: save ${op.action.name.lowercase()} failed", t)
            }
        }
        if (sessionId != null) {
            runCatching {
                api.completeSession(sessionId, buildJsonObject {
                    put("operations_completed", completed)
                    put("operations_failed", opFailed)
                    putJsonArray("play_sessions") {}
                })
            }
        }
    }

    /** Ask RomM for a plan; on servers without the sync API, compute one from `/api/saves`. */
    private suspend fun plan(profile: EmulatorProfileEntity, hashed: List<HashedSave>): Pair<String?, List<SyncOperation>> {
        val deviceId = prefs.current.deviceId
        if (deviceId != null) {
            val body = buildJsonObject {
                put("device_id", deviceId.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(deviceId))
                putJsonArray("roms") {
                    hashed.groupBy { it.unit.romId }.forEach { (romId, saves) ->
                        addJsonObject {
                            put("rom_id", romId)
                            putJsonArray("saves") {
                                saves.forEach { s ->
                                    addJsonObject {
                                        put("file", s.unit.saveName)
                                        put("file_name", s.unit.saveName)
                                        put("slot", profile.slot)
                                        put("emulator", profile.emulatorTag)
                                        put("mtime", Instant.ofEpochMilli(s.modified).toString())
                                        put("content_hash", s.md5)
                                        put("sha1", s.sha1)
                                    }
                                }
                            }
                        }
                    }
                }
                putJsonArray("emulators") { add(profile.emulatorTag) }
            }
            val resp = api.negotiate(body)
            if (resp.isSuccessful) {
                val result = RommParsers.negotiate(resp.body()!!)
                // Server may also return downloads for saves made on other devices; keep only this
                // profile's platform so a GBA profile never receives a PS2 memory card.
                val platformRoms = romDao.byPlatformSlug(profile.platformSlug).map { it.romId }.toSet()
                return result.sessionId to result.operations.filter { it.romId in platformRoms }
            }
            resp.errorBody()?.close()
            if (resp.code() != 404 && resp.code() != 405) throw ApiException(resp.code(), "Sync negotiation failed (HTTP ${resp.code()})")
        }
        return null to fallbackPlan(profile, hashed)
    }

    /** Baseline-based plan for RomM versions before 4.9 (no `/api/sync`). */
    private suspend fun fallbackPlan(profile: EmulatorProfileEntity, hashed: List<HashedSave>): List<SyncOperation> {
        val ops = ArrayList<SyncOperation>()
        for (h in hashed) {
            val server = serverSaves(h.unit.romId, profile).firstOrNull { it.fileName == h.unit.saveName }
            val action = when {
                server == null -> SyncAction.UPLOAD
                server.contentHash == h.md5 -> SyncAction.NO_OP
                else -> SyncAction.UNKNOWN // decided by baseline in execute()
            }
            ops += SyncOperation(action, h.unit.romId, h.unit.saveName, profile.slot, server?.id, null,
                server?.contentHash, server?.updatedAt, "fallback")
        }
        return ops
    }

    private suspend fun serverSaves(romId: Long, profile: EmulatorProfileEntity): List<ServerSave> =
        RommParsers.saves(api.saves(romId = romId, deviceId = prefs.current.deviceId))
            .filter { (it.emulator == null || it.emulator == profile.emulatorTag) && (it.slot == null || it.slot == profile.slot) }

    private suspend fun execute(profile: EmulatorProfileEntity, op: SyncOperation, local: HashedSave?, sessionId: String?) {
        val state = local?.let { stateDao.find(profile.profileId, it.unit.romId, profile.slot, it.unit.saveName) }
            ?: stateDao.find(profile.profileId, op.romId, profile.slot, op.fileName)
        val baseline = state?.lastSyncedMd5
        // Server save metadata, fetched lazily to avoid an API call per no-op.
        var server: ServerSave? = null
        suspend fun serverMeta(): ServerSave? {
            if (server != null) return server
            server = runCatching {
                op.saveId?.let { RommParsers.save(api.save(it, prefs.current.deviceId)) }
                    ?: serverSaves(op.romId, profile).firstOrNull { it.fileName == op.fileName }
            }.getOrNull()
            return server
        }
        val serverHash = op.serverContentHash ?: if (op.action != SyncAction.NO_OP) serverMeta()?.contentHash else null

        if (local != null && serverHash != null && local.md5 == serverHash) {
            // Already identical: just record the baseline.
            recordBaseline(local, serverHash, op.saveId ?: state?.serverSaveId)
            return
        }

        val localChanged = local != null && local.md5 != baseline
        val serverChanged = serverHash != null && serverHash != baseline

        val decision = when {
            op.action == SyncAction.CONFLICT -> SyncAction.CONFLICT
            op.action == SyncAction.NO_OP -> SyncAction.NO_OP
            local == null -> if (op.action == SyncAction.DOWNLOAD || serverHash != null) SyncAction.DOWNLOAD else SyncAction.NO_OP
            serverHash == null -> SyncAction.UPLOAD // server has nothing yet
            localChanged && serverChanged -> SyncAction.CONFLICT // both diverged from baseline (incl. first sync with different content)
            localChanged -> SyncAction.UPLOAD
            serverChanged -> SyncAction.DOWNLOAD
            else -> SyncAction.NO_OP
        }

        when (decision) {
            SyncAction.UPLOAD -> {
                local!!
                try {
                    val saved = transfer.upload(local, sessionId, overwrite = false)
                    recordBaseline(local, local.md5, saved?.id ?: op.saveId)
                    uploaded++
                    logger.log(SyncLogType.SAVE_UPLOAD, local.unit.gameTitle, "Uploaded ${local.unit.saveName} from ${profile.displayName}")
                } catch (e: SaveConflictException) {
                    createConflict(profile, local, op, serverMeta(), sessionId, "Server rejected upload: ${e.message}")
                }
            }
            SyncAction.DOWNLOAD -> download(profile, op, local, serverMeta(), state)
            SyncAction.CONFLICT -> {
                if (local == null) download(profile, op, null, serverMeta(), state)
                else createConflict(profile, local, op, serverMeta(), sessionId, op.reason ?: "Both copies changed since the last sync")
            }
            else -> Unit
        }
    }

    private suspend fun download(profile: EmulatorProfileEntity, op: SyncOperation, local: HashedSave?, server: ServerSave?, state: SyncStateEntity?) {
        val rom = romDao.byId(op.romId) ?: return
        val saveId = op.saveId ?: server?.id
        val staged = transfer.stage(saveId, op.source, op.fileName, "downloads/${UUID.randomUUID()}")
        try {
            val md5 = HashAndTitleIdUtil.md5(staged.inputStream())
            val installed = if (local != null) {
                transfer.install(staged, profile, local.unit.node, null, local.unit.node.name)
            } else {
                val (parent, name) = discovery.targetForNewSave(profile, rom, op.fileName)
                    ?: throw java.io.IOException("No local save folder for ${rom.title}; check the ${profile.displayName} profile path")
                transfer.install(staged, profile, parent.child(name), parent, name)
            }
            stateDao.upsertByKey(SyncStateEntity(
                profileId = profile.profileId, romId = op.romId, slot = profile.slot, saveName = op.fileName,
                localPath = installed.id, lastSyncedMd5 = md5, serverSaveId = saveId,
                lastSyncedAt = System.currentTimeMillis(), manualLink = state?.manualLink ?: false,
            ))
            saveId?.let { transfer.markDownloaded(it, md5) }
            downloaded++
            logger.log(SyncLogType.SAVE_DOWNLOAD, rom.title, "Downloaded ${op.fileName} to ${profile.displayName} (previous copy backed up)")
        } finally {
            staged.parentFile?.deleteRecursively()
        }
    }

    /** Stages the server copy, records the conflict and alerts the user. Touches neither save. */
    private suspend fun createConflict(profile: EmulatorProfileEntity, local: HashedSave, op: SyncOperation, server: ServerSave?, sessionId: String?, reason: String) {
        val unit = local.unit
        if (conflictDao.find(profile.profileId, unit.romId, profile.slot, unit.saveName) != null) return // already pending
        val staged = transfer.stage(op.saveId ?: server?.id, op.source, unit.saveName, "conflicts/${UUID.randomUUID()}")
        val conflict = PendingConflictEntity(
            profileId = profile.profileId, romId = unit.romId, gameTitle = unit.gameTitle,
            platformSlug = profile.platformSlug, slot = profile.slot, saveName = unit.saveName,
            saveType = profile.saveType, localPath = unit.node.id,
            localMd5 = local.md5, localSize = local.size, localModified = local.modified,
            serverSaveId = op.saveId ?: server?.id,
            serverMd5 = op.serverContentHash ?: server?.contentHash ?: HashAndTitleIdUtil.md5(staged.inputStream()),
            serverSize = staged.length(), serverModified = op.serverUpdatedAt ?: server?.updatedAt,
            serverSource = server?.deviceName, stagedServerPath = staged.absolutePath, reason = reason,
        )
        val id = conflictDao.insert(conflict)
        if (id <= 0) { staged.parentFile?.deleteRecursively(); return }
        conflicts++
        notifications.notifyConflict(id, unit.gameTitle, profile.displayName)
        logger.log(SyncLogType.CONFLICT_DETECTED, unit.gameTitle,
            "${profile.displayName}: save changed on both this device and the server. Nothing was overwritten — review needed.", reason)
    }

    private suspend fun recordBaseline(local: HashedSave, md5: String, saveId: Long?) {
        stateDao.upsertByKey(SyncStateEntity(
            profileId = local.unit.profile.profileId, romId = local.unit.romId, slot = local.unit.profile.slot,
            saveName = local.unit.saveName, localPath = local.unit.node.id, lastSyncedMd5 = md5,
            serverSaveId = saveId, lastSyncedAt = System.currentTimeMillis(), manualLink = local.unit.manual,
        ))
    }

    private fun cleanupZips() {
        discovery.stagingDir("zips").listFiles()?.forEach { it.delete() }
    }
}
