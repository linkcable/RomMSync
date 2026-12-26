package com.rommsync.app.sync

import com.rommsync.app.data.local.dao.LocalRomDao
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.entity.LocalRomEntity
import com.rommsync.app.data.local.entity.LocalRomStatus
import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.local.entity.RomManifestEntity
import com.rommsync.app.data.prefs.SecurePrefs
import kotlinx.coroutines.ensureActive
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** Updates and DLC that a game on this device is missing. */
data class AddOnDownload(val rom: RomManifestEntity, val files: List<RomFileEntity>) {
    val bytes: Long get() = files.sumOf { it.sizeBytes }
}

/**
 * Two-way matching of Switch updates and DLC. Runs after a platform's games have been linked,
 * because add-ons are compared with the files of the game they belong to. Files are never hashed,
 * moved or deleted.
 */
@Singleton
class AddOnReconciler @Inject constructor(
    private val romDao: RomManifestDao,
    private val localDao: LocalRomDao,
    private val paths: LocalPaths,
    private val prefs: SecurePrefs,
) {
    data class Plan(val toDownload: List<AddOnDownload>, val toUpload: List<LocalRomEntity>)

    private class Found(val file: File, val folders: List<String>, val info: SwitchContent.Info, val ownerId: Long?, val extra: Boolean)

    suspend fun reconcile(platform: PlatformEntity, platformIds: List<Long>, dir: File, extraDirs: List<File>): Plan {
        val roms = platformIds.flatMap { romDao.byPlatform(it) }.filter { it.hiddenReason == null }
        val byId = roms.associateBy { it.romId }
        val mainFiles = platformIds.flatMap { romDao.singleFiles(it, addOnAware = true) }.groupBy { it.romId }
        val serverFiles = platformIds.flatMap { romDao.addOns(it) }.filter { it.romId in byId }.groupBy { it.romId }

        val found = find(dir, false, roms, mainFiles) + extraDirs.flatMap { find(it, true, roms, mainFiles) }
        val games = games(roms, mainFiles, serverFiles, readTickets = found.any { it.ownerId == null && it.info.titleId != null })
        val owners = found.associateWith { f -> f.ownerId ?: SwitchContent.gameFor(f.info.titleId, f.file.name, f.folders, games)?.romId }

        val toUpload = ArrayList<LocalRomEntity>()
        val toDownload = ArrayList<AddOnDownload>()
        val keep = HashSet<String>()
        val here = found.groupBy { owners[it] }

        for (f in here[null].orEmpty().filterNot { it.extra }) {
            keep += f.file.path
            save(platform, f, null, null, "${SwitchContent.label(f.info.kind)}: its game isn't in RomM, or several games fit. Name it after the game, or put it in the game's folder.")
        }
        for (romId in (here.keys + serverFiles.keys).filterNotNull()) {
            coroutineContext.ensureActive()
            val rom = byId.getValue(romId)
            val locals = here[romId].orEmpty()
            val files = serverFiles[romId].orEmpty()
            val pairs = SwitchContent.pair(locals.map { SwitchContent.LocalFile(it.file.path, it.file.name, it.file.length(), it.info.titleId, it.info.kind!!) }, files)
            val pathOf = pairs.entries.associate { it.value to it.key }
            val serverUpdates = files.filter { it.contentKind == SwitchContent.UPDATE }.map { it.fileName }
            val localUpdates = locals.filter { it.info.kind == SwitchContent.UPDATE }.map { it.file.name }

            for (f in locals) {
                val handled = f.file.path in pairs || (f.info.kind == SwitchContent.UPDATE && SwitchContent.isSuperseded(f.file.name, serverUpdates))
                if (!handled && f.extra) continue // extra folders are only matched, never uploaded from
                val unsupported = !handled && !SwitchContent.canUploadIntoGame(prefs.current.serverVersion)
                val entity = save(platform, f, romId, romId.takeIf { handled },
                    if (unsupported) "Adding updates and DLC to a game needs RomM 5.3 or newer." else null) ?: continue
                keep += f.file.path
                if (!handled && !unsupported && !rom.serverFileMissing && entity.status != LocalRomStatus.CANCELLED) toUpload += entity
            }

            // RomM's whole-game download is one zip with everything in it.
            val base = rom.localPath?.let(::File)?.takeIf { it.exists() }
            val zip = base?.takeIf { it.isFile && rom.hasMultipleFiles && rom.fileSize > 0 && it.length() >= rom.fileSize }?.path
            val missing = files.filter { s ->
                val path = pathOf[s.fileId] ?: zip
                val old = s.contentKind == SwitchContent.UPDATE && SwitchContent.isSuperseded(s.fileName, serverUpdates + localUpdates)
                if (path != s.localPath || old != s.superseded) romDao.setAddOnState(s.fileId, path, old)
                path == null && !old
            }
            if (missing.isNotEmpty() && base != null && !rom.serverFileMissing && rom.unavailableReason == null) toDownload += AddOnDownload(rom, missing)
        }
        localDao.byPlatform(platform.platformId).filter { it.contentKind != null && it.path !in keep }.forEach { localDao.delete(it.path) }
        return Plan(toDownload, toUpload)
    }

    /** True for a loose update or DLC file that isn't an entry of its own on the server. */
    fun isLooseAddOn(f: File, server: List<RomManifestEntity>, singleFiles: Map<Long, RomFileEntity>): Boolean =
        f.isFile && SwitchContent.classify(f).kind != null && RomMatching.match(f.name, f.length(), false, server, singleFiles) == null

    private fun find(dir: File, extra: Boolean, roms: List<RomManifestEntity>, mainFiles: Map<Long, List<RomFileEntity>>): List<Found> {
        val single = mainFiles.mapNotNull { (id, f) -> f.singleOrNull()?.let { id to it } }.toMap()
        val linkedDirs = roms.filter { it.localPath != null }.associateBy { it.localPath!! }
        val out = ArrayList<Found>()
        fun walk(top: File, ownerId: Long?) {
            top.walkTopDown().maxDepth(6)
                .onEnter { it == top || !paths.isIgnored(it) || SwitchContent.kindOfFolders(listOf(it.name)) != null }
                .filter { it.isFile && !paths.isIgnored(it) && SwitchContent.isPackage(it.name) }
                .forEach { f ->
                    val folders = f.parentFile!!.relativeTo(dir).invariantSeparatorsPath.split('/')
                    val info = SwitchContent.classify(f, folders)
                    if (info.kind != null) out += Found(f, folders, info, ownerId, extra)
                }
        }
        for (f in dir.listFiles().orEmpty()) {
            when {
                f.isFile -> if (!paths.isIgnored(f) && isLooseAddOn(f, roms, single)) out += Found(f, emptyList(), SwitchContent.classify(f), null, extra)
                SwitchContent.kindOfFolders(listOf(f.name)) != null -> walk(f, null)
                else -> linkedDirs[f.absolutePath]?.let { walk(f, it.romId) }
            }
        }
        return out
    }

    private fun games(
        roms: List<RomManifestEntity>, mainFiles: Map<Long, List<RomFileEntity>>, serverFiles: Map<Long, List<RomFileEntity>>, readTickets: Boolean,
    ): List<SwitchContent.Game> = roms.filter { !it.serverFileMissing && SwitchContent.classifyName(it.fileName).kind == null }.map { rom ->
        val main = mainFiles[rom.romId].orEmpty().map { it.fileName }
        val names = listOf(rom.fileName, rom.title) + main + listOfNotNull(rom.localPath?.let { File(it).name })
        var ids = (names + serverFiles[rom.romId].orEmpty().map { it.fileName }).mapNotNull(SwitchContent::idFromName)
        if (ids.isEmpty() && readTickets) rom.localPath?.let(::File)?.let { local ->
            val packages = if (local.isDirectory) local.listFiles().orEmpty().filter { it.isFile } else listOf(local)
            ids = packages.filter { SwitchContent.isPackage(it.name) }.flatMap(SwitchContent::ticketIds)
        }
        SwitchContent.Game(rom.romId, names, ids.map(SwitchContent::baseId).toSet(), rom.localPath != null)
    }

    /** Records an add-on, or returns null if it's still being copied. [romId] is set once nothing is left to do. */
    private suspend fun save(platform: PlatformEntity, f: Found, baseRomId: Long?, romId: Long?, error: String?): LocalRomEntity? {
        val cached = localDao.byPath(f.file.path)
        val unchanged = cached != null && cached.sizeBytes == f.file.length() && cached.lastModified == f.file.lastModified()
        if (!unchanged && romId == null && !HashAndTitleIdUtil.awaitStable(f.file, intervalMs = 1_500, checks = 2, timeoutMs = 15_000)) return null
        val entity = LocalRomEntity(
            path = f.file.path, platformSlug = platform.slug, platformId = platform.platformId, fileName = f.file.name,
            isDirectory = false, sizeBytes = f.file.length(), lastModified = f.file.lastModified(), titleId = f.info.titleId,
            romId = romId, baseRomId = baseRomId, contentKind = f.info.kind,
            status = when {
                romId != null -> LocalRomStatus.LINKED
                unchanged && cached!!.status == LocalRomStatus.CANCELLED -> LocalRomStatus.CANCELLED
                else -> LocalRomStatus.UNMATCHED
            },
            lastError = error ?: cached?.lastError?.takeIf { unchanged && romId == null && cached.baseRomId == baseRomId && baseRomId != null },
        )
        localDao.upsert(entity)
        return entity
    }
}
