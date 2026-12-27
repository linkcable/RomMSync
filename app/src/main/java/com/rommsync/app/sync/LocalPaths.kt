package com.rommsync.app.sync

import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.prefs.SecurePrefs
import java.io.File
import java.text.Normalizer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves where each platform's ROMs live on this device.
 *
 * Frontends and users name system folders differently from RomM (`ds` vs `nds`, `gc` vs `ngc`,
 * `GBA` vs `gba`), so an existing folder under the ROM root is matched by, in order:
 *  1. exact RomM folder name (`fs_slug`)
 *  2. the same name ignoring case/punctuation
 *  3. a known alias for that system
 * Only when nothing matches is `<root>/<fs_slug>` used, and it is created lazily on first download.
 */
@Singleton
class LocalPaths @Inject constructor(private val prefs: SecurePrefs) {

    fun romDir(platform: PlatformEntity): File {
        platform.localRomDir?.let { return File(it) }
        return resolveIn(File(prefs.current.romRoot), platform)
    }

    /**
     * Other existing folders for the same system, e.g. `Switch2` next to `switch-2`. ROMs in them
     * count as present, but downloads always go to [romDir].
     */
    fun extraRomDirs(platform: PlatformEntity, all: List<PlatformEntity>): List<File> {
        if (platform.localRomDir != null) return emptyList()
        return resolveExtraDirs(File(prefs.current.romRoot), platform, all)
    }

    /** True when [romDir] points at a folder that already exists (vs. one we'd create). */
    fun hasExistingDir(platform: PlatformEntity): Boolean = romDir(platform).isDirectory

    fun resolveIn(root: File, platform: PlatformEntity): File = resolveDir(root, platform)

    /** Files and folders inside a system folder that are never ROMs (emulator data, artwork…). */
    fun isIgnored(f: File): Boolean = isIgnoredEntry(f)

    companion object {
    fun resolveDir(root: File, platform: PlatformEntity): File {
        val children = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith('.') }.orEmpty()
        children.firstOrNull { it.name == platform.fsSlug }?.let { return it }
        val wanted = (listOf(platform.fsSlug, platform.slug) + aliasesFor(platform)).map(::folderKey).toSet()
        // Prefer the platform's own names over aliases when several folders could match.
        children.firstOrNull { folderKey(it.name) == folderKey(platform.fsSlug) }?.let { return it }
        children.firstOrNull { folderKey(it.name) == folderKey(platform.slug) }?.let { return it }
        children.firstOrNull { folderKey(it.name) in wanted }?.let { return it }
        return File(root, platform.fsSlug)
    }

    fun resolveExtraDirs(root: File, platform: PlatformEntity, all: List<PlatformEntity>): List<File> {
        val primary = resolveDir(root, platform)
        val wanted = (listOf(platform.fsSlug, platform.slug) + aliasesFor(platform)).map(::folderKey).toSet()
        // An alias can be another platform's own name (`famicom` vs `nes`), or its chosen folder.
        val others = all.filter { it.platformId != platform.platformId }
        val taken = others.flatMap { listOf(folderKey(it.fsSlug), folderKey(it.slug)) }.toSet()
        val takenDirs = others.map { o -> o.localRomDir?.let(::File) ?: resolveDir(root, o) }.toSet()
        return root.listFiles().orEmpty().filter {
            it.isDirectory && !it.name.startsWith('.') && it != primary && it !in takenDirs &&
                folderKey(it.name) in wanted && folderKey(it.name) !in taken
        }.sortedBy { it.name }
    }

    fun isIgnoredEntry(f: File): Boolean {
        val n = f.name
        if (n.startsWith('.') || n.endsWith(".part") || n.contains(".rommsync-")) return true
        if (f.isDirectory) {
            val key = n.lowercase()
            return key in IGNORED_DIRS || key.endsWith("-work") || key.endsWith("_work")
        }
        return f.extension.lowercase() in IGNORED_EXTENSIONS
    }

        /** Lowercase, accents removed, punctuation/spaces removed: `Switch-2` → `switch2`. */
        fun folderKey(name: String): String = stripAccents(name).lowercase().filter { it.isLetterOrDigit() }

        /** Key for matching ROM file/folder names across devices: accent-, case- and quote-insensitive. */
        fun nameKey(name: String): String = stripAccents(name)
            .replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"')
            .replace(NOT_ON_SD_CARDS, "").lowercase().replace(Regex("\\s+"), " ").trim(' ', '.')

        /** Characters that SD cards (FAT/exFAT) and Android's shared storage don't allow in names. */
        private val NOT_ON_SD_CARDS = Regex("""[:*?"<>|\x00-\x1f\x7f]""")

        /** [name] as it can be stored on this device: `Life: The Dream` → `Life The Dream`. [nameKey] sees both as equal. */
        fun safeName(name: String): String = name.replace('/', '_').replace('\\', '_')
            .replace(NOT_ON_SD_CARDS, "").trim().trimEnd(' ', '.').ifEmpty { "_" }

        fun safePath(path: String): String = path.split('/').joinToString("/", transform = ::safeName)

        private fun stripAccents(s: String) =
            Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

        /** Common folder names used by ES-DE, Daijishō, RetroArch playlists, Batocera, etc. */
        private val ALIASES: Map<String, List<String>> = mapOf(
            "nds" to listOf("ds", "nintendods"),
            "3ds" to listOf("n3ds", "nintendo3ds"),
            "n3ds" to listOf("3ds", "nintendo3ds"),
            "ngc" to listOf("gc", "gamecube", "gcn"),
            "switch" to listOf("nsw", "nintendoswitch"),
            "switch-2" to listOf("switch2", "ns2"),
            "wiiu" to listOf("wii-u", "wiiu"),
            "gba" to listOf("gameboyadvance"),
            "gbc" to listOf("gameboycolor"),
            "gb" to listOf("gameboy"),
            "snes" to listOf("sfc", "supernintendo", "superfamicom"),
            "nes" to listOf("fc", "famicom"),
            "n64" to listOf("nintendo64"),
            "psx" to listOf("ps1", "playstation", "ps"),
            "ps2" to listOf("playstation2"),
            "ps3" to listOf("playstation3"),
            "psp" to listOf("playstationportable"),
            "psvita" to listOf("vita", "psv"),
            "genesis" to listOf("megadrive", "md", "genesis-slash-megadrive"),
            "sms" to listOf("mastersystem"),
            "gamegear" to listOf("gg"),
            "dc" to listOf("dreamcast"),
            "dreamcast" to listOf("dc"),
            "saturn" to listOf("ss"),
            "xbox360" to listOf("x360"),
            "arcade" to listOf("mame", "fbneo"),
        )

        fun aliasesFor(p: PlatformEntity): List<String> =
            ALIASES[p.fsSlug].orEmpty() + ALIASES[p.slug].orEmpty()

        /** Known names of non-ROM folders that emulators put inside system folders. */
        private val IGNORED_DIRS = setOf(
            "cheats", "config", "configs", "gpu_drivers", "log", "logs", "nand", "sdmc", "shaders",
            "sysdata", "save-backups", "saves", "save", "states", "savestates", "screenshots",
            "media", "images", "videos", "manuals", "covers", "artwork", "boxart", "snap", "snaps",
            "bios", "system", "firmware", "keys", "load", "dump", "cache", "amiibo", "update", "updates", "dlc", "dlcs",
        )

        private val IGNORED_EXTENSIONS = setOf(
            "txt", "nfo", "md", "pdf", "jpg", "jpeg", "png", "gif", "webp", "bmp", "xml", "json",
            "db", "ini", "cfg", "log", "dat", "srm", "sav", "state", "mcr", "bak", "tmp", "lnk", "url",
        )
    }
}

/** A folder that looks like a ROM library, offered during setup. */
data class RomRootCandidate(val path: String, val volumeLabel: String, val systemFolders: Int, val entries: Int)

/** Finds likely ROM folders on internal storage and every SD card / USB drive. */
object RomRootDetector {
    private val ROOT_NAMES = setOf("roms", "rom", "games", "emulation")

    fun detect(): List<RomRootCandidate> {
        val volumes = buildList {
            add(File("/storage/emulated/0") to "Internal storage")
            File("/storage").listFiles()?.filter { it.isDirectory && it.name !in setOf("emulated", "self") && it.canRead() }
                ?.forEach { add(it to "SD card (${it.name})") }
        }
        val out = mutableListOf<RomRootCandidate>()
        for ((vol, label) in volumes) {
            val tops = vol.listFiles()?.filter { it.isDirectory }.orEmpty()
            for (dir in tops.filter { it.name.lowercase() in ROOT_NAMES } +
                tops.filter { it.name.equals("Emulation", true) }.flatMap { e -> e.listFiles()?.filter { it.isDirectory && it.name.lowercase() == "roms" }.orEmpty() }) {
                val systems = dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith('.') }.orEmpty()
                val entries = systems.sumOf { s -> s.list()?.count { !it.startsWith('.') } ?: 0 }
                out += RomRootCandidate(dir.absolutePath, label, systems.size, entries)
            }
        }
        return out.distinctBy { it.path }.sortedByDescending { it.entries }
    }
}
