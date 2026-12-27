package com.rommsync.app

import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.local.entity.RomManifestEntity
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.sync.LocalPaths
import com.rommsync.app.sync.RomMatching
import com.rommsync.app.sync.TransferTracker
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Cases from a real RomM 5.4.1 library where games on the device were reported missing. */
class RomMatchingTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun rom(
        id: Long, file: String, size: Long = 1000, missing: Boolean = false, platform: Long = 1,
        title: String = file, multi: Boolean = false, localPath: String? = null,
    ) = RomManifestEntity(
        romId = id, platformId = platform, platformSlug = "p$platform", platformFsSlug = "p$platform", title = title,
        fileName = file, fileSize = size, md5Hash = null, sha1Hash = null, crc32Hash = null, titleId = null,
        coverUrl = null, updatedAt = null, hasMultipleFiles = multi, localPath = localPath, serverFileMissing = missing,
    )

    private fun file(romId: Long, name: String, size: Long = 1000) = RomFileEntity(romId + 100, romId, name, name, size, null)

    private fun match(name: String, size: Long, dir: Boolean, vararg server: RomManifestEntity, files: List<RomFileEntity> = emptyList()) =
        RomMatching.match(name, size, dir, server.toList(), files.associateBy { it.romId })?.rom?.romId

    @Test fun hidesEntriesReplacedByAnotherFormatOrFolder() {
        val roms = listOf(
            rom(1, "New Super Mario Bros. 2 (USA) (En,Fr,Es).7z", missing = true), rom(2, "New Super Mario Bros. 2 (USA) (En,Fr,Es).cci"),
            rom(3, "Mario Kart 8 Deluxe.nsp", missing = true), rom(4, "Mario Kart 8 Deluxe"),
            rom(5, "Legend of Zelda, The - Breath of the Wild (USA) (En,Fr,Es).wua", missing = true), rom(6, "Legend of Zelda, The - Breath of the Wild"),
        )
        assertEquals(setOf(1L, 3L, 5L), RomMatching.replacedIds(roms))
    }

    @Test fun platformsSharingAFolderAreHandledAsOne() {
        val folders = mapOf(22L to "/ROMs/xbox360", 20L to "/ROMs/xbox360", 15L to "/ROMs/switch", 7L to "/ROMs/nes", 3L to "/ROMs/nes")
        assertEquals(
            mapOf(20L to listOf(20L, 22L), 15L to listOf(15L), 3L to listOf(3L, 7L)),
            RomMatching.platformGroups(folders, mapOf(20L to 4, 15L to 56)),
        )
    }

    @Test fun keepsGenuinelyMissingEntriesVisible() {
        val roms = listOf(
            rom(1, "Grand Theft Auto V (World) (Disc 1).7z", title = "Grand Theft Auto V", missing = true),
            rom(2, "Grand Theft Auto V (World) (Disc 2).7z", title = "Grand Theft Auto V"),
            rom(3, "Game (Japan).zip", missing = true), rom(4, "Game (USA).zip"),
            rom(5, "007 (USA).7z", missing = true, platform = 2), rom(6, "007 (USA).iso", platform = 1),
            rom(7, "Gone.7z", missing = true), rom(8, "Gone.zip", missing = true),
        )
        assertEquals(emptySet<Long>(), RomMatching.replacedIds(roms))
    }

    @Test fun matchesFolderIgnoringTagsAndPunctuation() {
        val pmd = rom(7, "Pokemon Mystery Dungeon Rescue Team DX (RPK).xci", title = "Pokémon Mystery Dungeon: Rescue Team DX")
        assertEquals(7L, match("Pokémon Mystery Dungeon Rescue Team DX", 5, true, pmd))
        // Ambiguous, or the only other candidate is already on the device: don't guess.
        assertNull(match("Game", 5, true, rom(1, "Game (USA).xci"), rom(2, "Game (Japan).xci")))
        assertNull(match("Game", 5, true, rom(1, "Game (USA).xci", localPath = "/x"), rom(2, "Game (Japan).xci")))
        // Files are never matched this loosely.
        assertNull(match("Pokémon Mystery Dungeon Rescue Team DX", 5, false, pmd))
    }

    @Test fun matchesZipOfFolderGame() {
        val za = rom(33, "Pokemon Legends Z-A", size = 6_448_024_217, multi = true)
        assertEquals(33L, match("Pokemon Legends Z-A", 6_448_024_928, false, za))
        assertEquals(33L, match("Pokemon Legends Z-A.zip", 6_448_024_928, false, za))
        assertNull(match("Pokemon Legends Z-A", 4_325_969_484, false, za)) // truncated
        assertNull(match("Pokemon Legends Z-A", 6_448_024_928, false, za.copy(hasMultipleFiles = false)))
    }

    @Test fun nestedSingleFileKeepsItsExtension() {
        val mk8 = rom(32, "Mario Kart 8 Deluxe")
        val inner = file(32, "Mario Kart 8 Deluxe.nsp")
        assertEquals("Mario Kart 8 Deluxe.nsp", RomMatching.singleFileName(mk8, inner))
        assertEquals(32L, match("Mario Kart 8 Deluxe.nsp", 1000, false, mk8, files = listOf(inner)))
        assertEquals("Super Mario RPG.xci", RomMatching.singleFileName(rom(70, "Super Mario RPG.xci"), file(70, "Super Mario RPG Legend.xci")))
        assertEquals("a.gba", RomMatching.singleFileName(rom(1, "a.gba"), null))
    }

    @Test fun stemKeepsDotsInsideTitles() {
        assertEquals("Mario vs. Donkey Kong", RomMatching.stem("Mario vs. Donkey Kong"))
        assertEquals("New Super Mario Bros. 2 (USA)", RomMatching.stem("New Super Mario Bros. 2 (USA).cci"))
    }

    @Test fun parsesFolderGamesAndEmptyEntriesFromRomm5() {
        fun parse(json: String) = RommParsers.rom(Json.parseToJsonElement(json).jsonObject)!!
        assertTrue(parse("""{"id":1,"fs_name":"G","fs_size_bytes":9,"has_multiple_files":false,"files":[{"id":1},{"id":2}]}""").hasMultipleFiles)
        val single = parse("""{"id":1,"fs_name":"G","fs_size_bytes":9,"has_multiple_files":false,"files":[{"id":1}]}""")
        assertFalse(single.hasMultipleFiles); assertNull(single.hiddenReason)
        assertEquals(RomMatching.HIDDEN_EMPTY, parse("""{"id":1,"fs_name":"G_0.xci","fs_size_bytes":0,"files":[]}""").hiddenReason)
        assertNull(parse("""{"id":1,"fs_name":"G.xci","fs_size_bytes":0}""").hiddenReason) // server didn't send files
    }

    @Test fun findsExtraFoldersButNotOtherPlatforms() {
        fun platform(id: Long, slug: String) = PlatformEntity(id, slug, slug, slug, 0)
        val root = tmp.newFolder("ROMs").apply { listOf("Switch2", "switch-2", "switch", "nes", "famicom").forEach { File(this, it).mkdirs() } }
        val all = listOf(platform(1, "switch-2"), platform(2, "switch"), platform(3, "nes"), platform(4, "famicom"))
        fun extras(i: Int) = LocalPaths.resolveExtraDirs(root, all[i], all).map { it.name }
        assertEquals(listOf("Switch2"), extras(0))
        assertEquals(emptyList<String>(), extras(1))
        assertEquals(emptyList<String>(), extras(2))
    }

    @Test fun onlyChangedEntriesNeedTheirFilesFetched() {
        val listed = rom(1, "Game", size = 5).copy(updatedAt = "2026-12-26T10:00:00Z")
        val cached = listed.copy(hasMultipleFiles = true, localPath = "/roms/Game", linkedAt = 1, unavailableReason = "404", hiddenReason = "x")
        assertTrue(RomMatching.sameEntry(cached, listed))
        assertFalse(RomMatching.sameEntry(cached, listed.copy(updatedAt = "2026-12-26T11:00:00Z")))
        assertFalse(RomMatching.sameEntry(cached, listed.copy(fileSize = 6)))
        assertFalse(RomMatching.sameEntry(cached, listed.copy(serverFileMissing = true)))
        // No date (stored without its files, or a server that sends none): never trusted.
        assertFalse(RomMatching.sameEntry(cached.copy(updatedAt = null), listed))
        assertFalse(RomMatching.sameEntry(cached.copy(updatedAt = null), listed.copy(updatedAt = null)))
    }

    @Test fun namesSdCardsCannotStoreStillMatch() {
        val name = "Tomodachi Life: Living the Dream"
        assertEquals("Tomodachi Life Living the Dream", LocalPaths.safeName(name))
        assertEquals("a_b/What.nsp", LocalPaths.safePath("a\\b/What?.nsp"))
        assertEquals("_", LocalPaths.safeName("???"))
        assertEquals("Mario vs. Donkey Kong [v0].nsp", LocalPaths.safeName("Mario vs. Donkey Kong [v0].nsp"))
        assertEquals(LocalPaths.nameKey(name), LocalPaths.nameKey(LocalPaths.safeName(name)))
        assertEquals(1L, match("Tomodachi Life Living the Dream", 5, true, rom(1, name, multi = true)))
        assertEquals(2L, match("What Is It.iso", 1000, false, rom(2, "What Is It?.iso")))
    }

    @Test fun waitingRetriesDoNotBlockTheQueueButStayBounded() {
        assertEquals(3, TransferTracker.freeSlots(max = 3, running = 0, waiting = 3))
        assertEquals(1, TransferTracker.freeSlots(max = 3, running = 2, waiting = 1))
        assertEquals(0, TransferTracker.freeSlots(max = 3, running = 0, waiting = 6))
    }
}
