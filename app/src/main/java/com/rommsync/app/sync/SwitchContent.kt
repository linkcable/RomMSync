package com.rommsync.app.sync

import com.rommsync.app.data.local.entity.RomFileEntity
import java.io.File
import java.io.RandomAccessFile

/**
 * Rules for Nintendo Switch updates and DLC ("add-ons"): telling them apart from games, finding
 * the game they belong to, and comparing versions. RomM keeps them in the game's own folder, in
 * `update` and `dlc` subfolders.
 */
object SwitchContent {
    const val UPDATE = "UPDATE"
    const val DLC = "DLC"

    /** Holds add-ons of games that are a single file on this device: `updates/<game>/update|dlc/`. */
    const val ADD_ON_DIR = "updates"

    /** [kind] is null for a game (or anything not recognised as an add-on). */
    data class Info(val kind: String?, val titleId: String?)

    private val PLATFORMS = setOf("switch", "nintendoswitch", "nsw", "switch2", "nintendoswitch2", "ns2")
    private val PACKAGES = setOf("nsp", "nsz", "nup")
    private val CARTRIDGES = setOf("xci", "xcz")
    val GAME_FILES = PACKAGES + CARTRIDGES
    private val UPDATE_DIRS = setOf("update", "updates")
    private val DLC_DIRS = setOf("dlc", "dlcs")

    private val TITLE_ID = Regex("""\[([0-9A-Fa-f]{16})]""")
    private val TICKET = Regex("""^([0-9A-Fa-f]{16})[0-9A-Fa-f]{16}\.tik$""")
    /** `Game + DLC`, `[v1.2 + 3 DLC]`, `(incl. Update)`: a game with its add-ons in one file. */
    private val BUNDLE = Regex("""[+&]\s*(\w+\s+){0,2}(dlcs?|upd|updates?)\b|\b(dlcs?|upd|updates?)\s*[+&]|\b(incl\w*|with|all|and)\W+(\w+\s+)?(dlcs?|updates?)\b""", RegexOption.IGNORE_CASE)
    private val DLC_WORD = Regex("""\bdlcs?\b""", RegexOption.IGNORE_CASE)
    private val UPDATE_WORD = Regex("""\b(update|upd)\b|[(\[]patch[)\]]""", RegexOption.IGNORE_CASE)
    private val NOISE = Regex("""\b(updates?|upd|dlcs?|patch|v\d+(\.\d+)*|\d+\.\d+(\.\d+)*)\b""", RegexOption.IGNORE_CASE)
    private val RAW_VERSION = Regex("""(?<![A-Za-z0-9])v(\d{5,10})(?![\d.])""", RegexOption.IGNORE_CASE)
    private val DOTTED_VERSION = Regex("""(?<![A-Za-z0-9.])v?(\d+(?:\.\d+){1,3})(?![\d.])""", RegexOption.IGNORE_CASE)

    fun isSwitch(slug: String, fsSlug: String) = LocalPaths.folderKey(slug) in PLATFORMS || LocalPaths.folderKey(fsSlug) in PLATFORMS

    fun isPackage(name: String) = ext(name) in PACKAGES

    private fun ext(name: String) = name.substringAfterLast('.', "").lowercase()

    // ---- Title IDs ---------------------------------------------------------------------------

    /** The game's own id for a game, update (`…800`) or DLC (`…1001`) id. */
    fun baseId(titleId: String): String {
        val nibble = titleId[titleId.length - 4].digitToInt(16)
        return titleId.dropLast(4).uppercase() + (nibble and 1.inv()).toString(16).uppercase() + "000"
    }

    private fun kindOfId(id: String): String? = when {
        baseId(id) == id.uppercase() -> null
        id.endsWith("800") && baseId(id).dropLast(3) == id.uppercase().dropLast(3) -> UPDATE
        else -> DLC
    }

    fun idFromName(name: String): String? = TITLE_ID.find(name)?.groupValues?.get(1)?.uppercase()

    /**
     * Title IDs of the tickets inside an NSP, whose file table isn't encrypted. Empty when there
     * are none or the file isn't an NSP.
     */
    fun ticketIds(file: File): Set<String> = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(16)
            raf.readFully(head)
            if (String(head, 0, 4, Charsets.US_ASCII) != "PFS0") return emptySet()
            fun le(b: ByteArray, at: Int) = (0..3).fold(0L) { v, i -> v or ((b[at + i].toLong() and 0xFF) shl (8 * i)) }
            val count = le(head, 4); val namesSize = le(head, 8)
            if (count !in 1..10_000 || namesSize !in 1..4_000_000 || 16 + count * 24 + namesSize > raf.length()) return emptySet()
            raf.seek(16 + count * 24)
            val names = ByteArray(namesSize.toInt()).also(raf::readFully)
            String(names, Charsets.UTF_8).split('\u0000').mapNotNull { TICKET.find(it)?.groupValues?.get(1)?.uppercase() }.toSet()
        }
    }.getOrDefault(emptySet())

    // ---- Classification ----------------------------------------------------------------------

    /** Kind given by the closest `update` / `dlc` folder a file is in. */
    fun kindOfFolders(folders: List<String>): String? = folders.asReversed().firstNotNullOfOrNull {
        when (it.lowercase()) { in UPDATE_DIRS -> UPDATE; in DLC_DIRS -> DLC; else -> null }
    }

    private fun kindOfWords(name: String): String? {
        val n = name.replace('_', ' ')
        return when {
            BUNDLE.containsMatchIn(n) -> null
            DLC_WORD.containsMatchIn(n) -> DLC
            UPDATE_WORD.containsMatchIn(n) -> UPDATE
            else -> null
        }
    }

    /** Classifies a file on this device; [folders] are its parent folders below the system folder. */
    fun classify(file: File, folders: List<String> = emptyList()): Info {
        if (!isPackage(file.name)) return Info(null, idFromName(file.name))
        val tickets = ticketIds(file)
        if (tickets.isNotEmpty()) {
            // A game's own ticket makes it a game, whatever else is bundled in.
            tickets.firstOrNull { kindOfId(it) == null }?.let { return Info(null, it) }
            val id = tickets.firstOrNull { it == idFromName(file.name) } ?: tickets.firstOrNull { kindOfId(it) == UPDATE } ?: tickets.first()
            return Info(kindOfId(id), id)
        }
        return classifyName(file.name, folders)
    }

    fun classifyName(name: String, folders: List<String> = emptyList()): Info {
        val id = idFromName(name)
        if (ext(name) in CARTRIDGES) return Info(null, id)
        id?.let(::kindOfId)?.let { return Info(it, id) }
        if (BUNDLE.containsMatchIn(name.replace('_', ' '))) return Info(kindOfFolders(folders), id)
        // Some dumps label updates with the game's id, so words and folders still count.
        return Info(kindOfWords(name) ?: kindOfFolders(folders), id)
    }

    /** Kind of a file in a RomM game folder. [category] is RomM's own verdict, on servers that give one. */
    fun serverKind(name: String, relativePath: String, category: String?): String? {
        idFromName(name)?.let(::kindOfId)?.let { return it }
        return when (category?.lowercase()) {
            "update" -> UPDATE
            "dlc" -> DLC
            // Files at the top of the folder are all "game" to RomM. Others are manuals, cheats and so on.
            null, "game" -> if (isPackage(name)) classifyName(name, relativePath.split('/').dropLast(1).take(1)).kind else null
            else -> null
        }
    }

    // ---- Which game an add-on belongs to -----------------------------------------------------

    data class Game(val romId: Long, val names: List<String>, val baseIds: Set<String>, val onDevice: Boolean) {
        val keys: Set<String> = names.map { RomMatching.looseKey(RomMatching.stem(it)) }.filter { it.isNotEmpty() }.toSet()
    }

    /** Names the game may go by, best first: `Game - Extra Levels DLC [id].nsp` → `gameextralevels`, `game`. */
    private fun gameKeys(name: String): List<String> {
        val plain = RomMatching.stem(name).replace('_', ' ')
        fun key(s: String) = LocalPaths.folderKey(s.replace(Regex("""\([^)]*\)|\[[^]]*]"""), " ").replace(NOISE, " "))
        return listOf(key(plain), key(plain.substringBefore(" - "))).filter { it.isNotEmpty() }.distinct()
    }

    /**
     * The game an add-on belongs to, by title ID or by the name of the file or its folders. Null when
     * nothing fits or several games fit equally well: a wrong guess would file it under the wrong game.
     */
    fun gameFor(titleId: String?, name: String, folders: List<String>, games: List<Game>): Game? {
        val base = titleId?.let(::baseId)
        val byId = if (base == null) emptyList() else games.filter { base in it.baseIds }
        val possible = games.filter { base == null || it.baseIds.isEmpty() || base in it.baseIds }
        val names = gameKeys(name) + folders.asReversed().filter { kindOfFolders(listOf(it)) == null }.flatMap(::gameKeys)
        val byName = names.firstNotNullOfOrNull { k -> possible.filter { k in it.keys }.ifEmpty { null } }.orEmpty()
        val all = (byId + byName).distinctBy { it.romId }
        // The same game can be on the server twice: prefer the entry this device uses.
        val here = all.filter { it.onDevice }
        if (here.isNotEmpty()) return here.singleOrNull() ?: here.filter { it in byId }.singleOrNull()
        return byId.singleOrNull() ?: all.singleOrNull()
    }

    // ---- Same file? --------------------------------------------------------------------------

    data class LocalFile(val path: String, val name: String, val size: Long, val titleId: String?, val kind: String)

    /** Pairs add-ons on this device with the server's files of the same game: path → file id. */
    fun pair(locals: List<LocalFile>, files: List<RomFileEntity>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (l in locals) {
            val sameSize = files.filter { it.sizeBytes == l.size }
            val key = LocalPaths.nameKey(l.name)
            (sameSize.firstOrNull { LocalPaths.nameKey(it.fileName) == key }
                ?: l.titleId?.let { id -> sameSize.singleOrNull { idFromName(it.fileName) == id } })?.let { out[l.path] = it.fileId }
        }
        // Renamed files. DLC is often the same size as other DLC, so only when there's one candidate.
        val leftFiles = files.filter { it.fileId !in out.values }
        val leftLocals = locals.filter { it.path !in out }
        for (l in leftLocals) {
            if (leftLocals.count { it.size == l.size && it.kind == l.kind } != 1) continue
            val f = leftFiles.singleOrNull { it.sizeBytes == l.size && it.contentKind == l.kind } ?: continue
            val serverId = idFromName(f.fileName)
            if (serverId == null || l.titleId == null || serverId == l.titleId) out[l.path] = f.fileId
        }
        return out
    }

    // ---- Versions ----------------------------------------------------------------------------

    /** Compares two update names, or null when they don't give versions in the same style. */
    fun compareVersions(a: String, b: String): Int? {
        fun raw(n: String) = RAW_VERSION.find(n.replace('_', ' '))?.groupValues?.get(1)?.toLongOrNull()
        val ra = raw(a); val rb = raw(b)
        if (ra != null && rb != null) return ra.compareTo(rb)
        fun dotted(n: String) = DOTTED_VERSION.find(RomMatching.stem(n).replace('_', ' '))?.groupValues?.get(1)?.split('.')?.map { it.toLongOrNull() ?: 0 }
        val da = dotted(a) ?: return null
        val db = dotted(b) ?: return null
        for (i in 0 until maxOf(da.size, db.size)) {
            val c = (da.getOrNull(i) ?: 0).compareTo(db.getOrNull(i) ?: 0)
            if (c != 0) return c
        }
        return 0
    }

    /** Switch updates are cumulative, so an update is only needed if no newer one is around. */
    fun isSuperseded(update: String, others: Collection<String>): Boolean = others.any { (compareVersions(it, update) ?: 0) > 0 }

    // ---- Server support ----------------------------------------------------------------------

    /** RomM 5.3 added uploads into an existing game; older versions would make a separate game of them. */
    fun canUploadIntoGame(serverVersion: String?): Boolean {
        val (major, minor) = Regex("""^v?(\d+)\.(\d+)""").find(serverVersion ?: return false)?.destructured ?: return false
        return major.toInt() > 5 || (major.toInt() == 5 && minor.toInt() >= 3)
    }

    fun label(kind: String?) = if (kind == UPDATE) "Update" else "DLC"
}
