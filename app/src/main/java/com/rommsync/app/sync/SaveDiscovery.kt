package com.rommsync.app.sync

import android.content.Context
import com.rommsync.app.data.local.dao.RomManifestDao
import com.rommsync.app.data.local.dao.SyncStateDao
import com.rommsync.app.data.local.entity.EmulatorProfileEntity
import com.rommsync.app.data.local.entity.MatchStrategy
import com.rommsync.app.data.local.entity.RomManifestEntity
import com.rommsync.app.data.local.entity.SaveType
import com.rommsync.app.sync.storage.FileNode
import com.rommsync.app.sync.storage.StorageNode
import com.rommsync.app.sync.storage.StorageResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Finds saves for a profile and matches each to a server ROM. */
@Singleton
class SaveDiscovery @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: StorageResolver,
    private val romDao: RomManifestDao,
    private val stateDao: SyncStateDao,
) {
    suspend fun discover(profile: EmulatorProfileEntity): List<SaveUnit> {
        val root = storage.resolve(profile.saveRootPath)
            ?: throw IOException("Save folder not accessible: ${profile.saveRootPath}")
        if (!root.exists()) throw IOException("Save folder does not exist: ${profile.saveRootPath}")

        val roms = romDao.byPlatformSlug(profile.platformSlug)
        val byStem = HashMap<String, RomManifestEntity>()
        for (r in roms) {
            byStem.putIfAbsent(HashAndTitleIdUtil.stem(r.fileName), r)
            r.localPath?.let { byStem.putIfAbsent(HashAndTitleIdUtil.stem(File(it).name), r) }
        }
        val byTitleId = roms.filter { it.titleId != null }.associateBy { it.titleId!!.uppercase() }
        // 3DS / Wii U save folders use only the low 32 bits of the Title ID (e.g. `00055D00`).
        val byLowTitleId = byTitleId.filterKeys { it.length == 16 }.mapKeys { it.key.takeLast(8) }

        val units = LinkedHashMap<String, SaveUnit>()

        // Manual links always apply, whatever the strategy.
        for (link in stateDao.manualLinks(profile.profileId)) {
            val node = storage.resolve(link.localPath) ?: continue
            val rom = romDao.byId(link.romId) ?: continue
            units[node.id] = SaveUnit(profile, rom.romId, rom.title, node, link.saveName, manual = true)
        }
        if (profile.matchStrategy == MatchStrategy.MANUAL_LINK) return units.values.toList()

        for (node in candidates(root, profile)) {
            if (node.id in units) continue
            val rom = when (profile.matchStrategy) {
                MatchStrategy.FILENAME_STEM -> byStem[HashAndTitleIdUtil.stem(node.name)]
                MatchStrategy.TITLE_ID -> (HashAndTitleIdUtil.titleIdFromName(node.name)
                    ?: node.parent()?.name?.let(HashAndTitleIdUtil::titleIdFromName))?.let { byTitleId[it] }
                    ?: node.name.takeIf { LOW_TITLE_ID.matches(it) }?.let { byLowTitleId[it.uppercase()] }
                MatchStrategy.MANUAL_LINK -> null
            } ?: continue
            val saveName = if (profile.saveType == SaveType.DIRECTORY) "${node.name}.zip" else node.name
            units[node.id] = SaveUnit(profile, rom.romId, rom.title, node, saveName, manual = false)
        }
        return units.values.toList()
    }

    /** Files (SINGLE_FILE) or folders (DIRECTORY) exactly [EmulatorProfileEntity.searchDepth] levels down. */
    private fun candidates(root: StorageNode, profile: EmulatorProfileEntity): List<StorageNode> {
        val depth = profile.searchDepth.coerceIn(1, 6)
        var level = listOf(root)
        repeat(depth - 1) { level = level.flatMap { n -> n.children().filter { it.isDirectory && !hidden(it) } } }
        val exts = profile.fileExtensions.map { it.lowercase().trimStart('.') }.toSet()
        return level.flatMap { it.children() }.filter { n ->
            if (hidden(n)) return@filter false
            when (profile.saveType) {
                SaveType.DIRECTORY -> n.isDirectory
                SaveType.SINGLE_FILE -> !n.isDirectory && (exts.isEmpty() || n.name.substringAfterLast('.', "").lowercase() in exts)
            }
        }
    }

    /**
     * Where a save that exists only on the server should be created locally.
     * Single files are named after the local ROM's stem with the server file's extension.
     */
    suspend fun targetForNewSave(profile: EmulatorProfileEntity, rom: RomManifestEntity, serverFileName: String): Pair<StorageNode, String>? {
        val root = storage.resolve(profile.saveRootPath)?.takeIf { it.exists() } ?: return null
        var parent: StorageNode = root
        repeat(profile.searchDepth.coerceIn(1, 6) - 1) {
            parent = parent.children().firstOrNull { it.isDirectory && !hidden(it) } ?: return null
        }
        val name = when (profile.saveType) {
            SaveType.DIRECTORY -> serverFileName.removeSuffix(".zip")
            SaveType.SINGLE_FILE -> {
                val ext = serverFileName.substringAfterLast('.', "")
                val base = rom.localPath?.let { File(it).nameWithoutExtension } ?: rom.fileName.substringBeforeLast('.')
                if (profile.matchStrategy == MatchStrategy.FILENAME_STEM && ext.isNotEmpty()) "$base.$ext" else serverFileName
            }
        }
        return parent to name
    }

    /** App-internal scratch space for zips and staged downloads. */
    fun stagingDir(sub: String): File = File(context.filesDir, "staging/$sub").apply { mkdirs() }

    private fun hidden(n: StorageNode) = n.name.startsWith('.') || n.name.endsWith(".part")

    companion object {
        private val LOW_TITLE_ID = Regex("^[0-9A-Fa-f]{8}$")
        fun isPlainPath(id: String) = !id.startsWith("content://")
        fun asFileNode(id: String) = FileNode(File(id))
    }
}
