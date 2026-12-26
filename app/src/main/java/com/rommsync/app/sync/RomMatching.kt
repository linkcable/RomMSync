package com.rommsync.app.sync

import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.local.entity.RomManifestEntity

/** Pure name/size matching rules shared by the manifest refresh, reconciler and downloader. */
object RomMatching {

    /** Whether [listed], from a list without files, shows that nothing about a [cached] game changed. */
    fun sameEntry(cached: RomManifestEntity, listed: RomManifestEntity): Boolean {
        fun RomManifestEntity.asListed() = copy(hasMultipleFiles = false, localPath = null, linkedAt = null, unavailableReason = null, hiddenReason = null)
        return listed.updatedAt != null && cached.asListed() == listed.asListed()
    }


    /** Why a server entry is kept out of the Library and the sync plan ([RomManifestEntity.hiddenReason]). */
    const val HIDDEN_EMPTY = "EMPTY"
    const val HIDDEN_REPLACED = "REPLACED"

    private val TAGS = Regex("""\([^)]*\)|\[[^]]*]""")
    private val EXTENSION = Regex("""\.[A-Za-z0-9]{1,5}$""")

    /**
     * RomM can list one system twice (say, two "Xbox 360" entries), and both use the same folder here.
     * Groups platform ids by folder, keyed by the one with the most games, so files that belong to
     * one entry aren't taken for unknown files of the other.
     */
    fun platformGroups(folders: Map<Long, String>, romCounts: Map<Long, Int>): Map<Long, List<Long>> =
        folders.keys.groupBy { folders.getValue(it) }.values.associate { ids ->
            val sorted = ids.sortedWith(compareByDescending<Long> { romCounts[it] ?: 0 }.thenBy { it })
            sorted.first() to sorted
        }

    /** Name without a file extension. Unlike `substringBeforeLast('.')`, `Mario vs. Donkey Kong` survives. */
    fun stem(name: String): String = name.replace(EXTENSION, "")

    private fun extension(name: String): String = EXTENSION.find(name)?.value?.lowercase().orEmpty()

    /** Letters and digits only, without `(USA)` / `[v0]` tags, accents or punctuation. */
    fun looseKey(name: String): String = LocalPaths.folderKey(name.replace(TAGS, " "))

    private fun tags(name: String): Set<String> =
        TAGS.findAll(name).map { LocalPaths.folderKey(it.value) }.filter { it.isNotEmpty() }.toSet()

    /**
     * The entry that took over from [old], whose file is gone from the server: same platform and
     * game name, and the same tags unless one side has none. Differing tags mean another region or
     * disc, which is a different game file.
     */
    fun replacementFor(old: RomManifestEntity, candidates: List<RomManifestEntity>): RomManifestEntity? {
        val oldStem = stem(old.fileName)
        val key = looseKey(oldStem).ifEmpty { return null }
        val oldTags = tags(oldStem)
        val matches = candidates.filter {
            it.romId != old.romId && it.platformId == old.platformId && !it.serverFileMissing &&
                it.hiddenReason != HIDDEN_EMPTY && looseKey(stem(it.fileName)) == key
        }
        return matches.firstOrNull { tags(stem(it.fileName)) == oldTags }
            ?: matches.firstOrNull { oldTags.isEmpty() || tags(stem(it.fileName)).isEmpty() }
    }

    /** Server entries whose file is gone but whose game is still there under another entry. */
    fun replacedIds(roms: List<RomManifestEntity>): Set<Long> {
        val byPlatform = roms.groupBy { it.platformId }
        return roms.filter { it.serverFileMissing && replacementFor(it, byPlatform.getValue(it.platformId)) != null }
            .map { it.romId }.toSet()
    }

    /**
     * Name to save a single-file ROM under. RomM names a game kept in its own folder after the
     * folder (`Mario Kart 8 Deluxe`), which would lose the extension emulators need.
     */
    fun singleFileName(rom: RomManifestEntity, file: RomFileEntity?): String =
        if (file == null || extension(rom.fileName) == extension(file.fileName)) rom.fileName else file.fileName

    data class Match(val rom: RomManifestEntity, val why: String?)

    /**
     * Matches a local file or folder without reading its content.
     *
     * @param server visible entries of one platform
     * @param singleFiles the physical file of each single-file ROM, by ROM id
     */
    fun match(
        name: String,
        size: Long,
        isDirectory: Boolean,
        server: List<RomManifestEntity>,
        singleFiles: Map<Long, RomFileEntity>,
    ): Match? {
        fun sizeOk(rom: RomManifestEntity) = isDirectory || rom.fileSize == size || rom.fileSize == 0L

        // Exact name first, then accent/case-insensitive: "Pokémon" vs "Pokemon".
        server.firstOrNull { it.fileName == name && sizeOk(it) }?.let { return Match(it, null) }
        val key = LocalPaths.nameKey(name)
        server.firstOrNull { LocalPaths.nameKey(it.fileName) == key && sizeOk(it) }
            ?.let { return Match(it, "same game, file name differs only in accents/case") }

        if (!isDirectory) {
            server.firstOrNull { rom -> singleFiles[rom.romId]?.let { LocalPaths.nameKey(it.fileName) == key && it.sizeBytes == size } == true }
                ?.let { return Match(it, "same file inside the server's game folder") }
            // RomM's whole-ROM download of a folder game is a zip, slightly larger than its content.
            server.firstOrNull {
                val k = LocalPaths.nameKey(it.fileName)
                it.hasMultipleFiles && it.fileSize > 0 && (key == k || key == "$k.zip") &&
                    size in it.fileSize..(it.fileSize + it.fileSize / 100 + 1024 * 1024)
            }?.let { return Match(it, "zip of the server's game folder") }
            return null
        }

        // Folder games can also hold emulator data, so sizes can't match: go by name, then title.
        val free = server.filter { it.localPath == null }
        free.firstOrNull { LocalPaths.nameKey(stem(it.fileName)) == key }?.let { return Match(it, "folder matched by name") }
        free.firstOrNull { LocalPaths.nameKey(it.title) == key }?.let { return Match(it, "folder matched by title") }
        // Ignoring tags and punctuation, but only when a single entry fits (linked ones count too,
        // so a second region or disc is never guessed).
        val loose = looseKey(name).ifEmpty { return null }
        return server.filter { looseKey(stem(it.fileName)) == loose || looseKey(it.title) == loose }
            .singleOrNull()?.takeIf { it.localPath == null }
            ?.let { Match(it, "folder matched by name, ignoring tags and punctuation") }
    }
}
