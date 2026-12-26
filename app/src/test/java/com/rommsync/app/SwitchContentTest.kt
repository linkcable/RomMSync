package com.rommsync.app

import com.rommsync.app.data.local.entity.RomFileEntity
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.sync.SwitchContent
import com.rommsync.app.sync.SwitchContent.DLC
import com.rommsync.app.sync.SwitchContent.UPDATE
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SwitchContentTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun kind(name: String, vararg folders: String) = SwitchContent.classifyName(name, folders.toList()).kind

    /** A minimal NSP: header, file entries, name table. */
    private fun nsp(name: String, vararg inside: String): File {
        val names = ByteArrayOutputStream()
        val offsets = inside.map { n -> names.size().also { names.write(n.toByteArray()); names.write(0) } }
        val b = ByteBuffer.allocate(16 + inside.size * 24 + names.size()).order(ByteOrder.LITTLE_ENDIAN)
        b.put("PFS0".toByteArray()).putInt(inside.size).putInt(names.size()).putInt(0)
        offsets.forEach { b.putLong(0).putLong(0).putInt(it).putInt(0) }
        b.put(names.toByteArray())
        return File(tmp.root, name).apply { writeBytes(b.array()) }
    }

    @Test fun baseIds() {
        assertEquals("0400A3A01EE4C000", SwitchContent.baseId("0400A3A01EE4D001"))
        assertEquals("010028600EBDA000", SwitchContent.baseId("010028600ebda800"))
        assertEquals("010028600EBDA000", SwitchContent.baseId("010028600EBDA000"))
    }

    @Test fun kindsFromNames() {
        assertEquals(DLC, kind("Pokopia DLC [0400A3A01EE4D001].nsp"))
        assertEquals(DLC, kind("Game [0100ABCD12341000].nsp")) // DLC number 0
        assertEquals(UPDATE, kind("Game [0100ABCD12340800][v65536].nsp"))
        assertEquals(UPDATE, kind("Game_Update_1.0.2.nsz"))
        assertEquals(UPDATE, kind("Pokemon Legends Z-A v2.0.2.nsp", "Pokemon Legends Z-A", "update"))
        assertEquals(DLC, kind("anything.nsp", "updates", "Game", "dlc"))
    }

    @Test fun gamesStayGames() {
        for (n in listOf(
            "The Legend of Zelda Ocarina of Time [0400486024DEC000][v131072].nup", "Pokemon Pokopia (v2.0.1)[0400A3A01EE4C000].nup",
            "Stardew Valley US.nsp", "Game + DLC.nsp", "Game [v1.2 + 3 DLC].nsp", "Game (incl. Update).nsp", "Game (Update + DLC).nsp",
            "Patch Quest.nsp", "Game with all DLC.nsz", "Dragon Ball Z Kakarot plus A New Power Awakens Set.xci", "Game DLC.xci",
        )) assertNull(n, kind(n))
    }

    @Test fun ticketsDecideOverNames() {
        val t = "0".repeat(15) + "4"
        val update = nsp("sxs-game_v393216.nsp", "abc.nca", "010000001E16E800$t.tik", "abc.cert")
        assertEquals(SwitchContent.Info(UPDATE, "010000001E16E800"), SwitchContent.classify(update))
        assertNull(SwitchContent.classify(nsp("Game DLC.nsp", "0100ABCD12340000$t.tik", "0100ABCD12341001$t.tik")).kind)
        assertEquals(DLC, SwitchContent.classify(nsp("x.nsp", "0100ABCD12341001$t.tik")).kind)
        // No ticket, or not an NSP at all: go by name.
        assertEquals(DLC, SwitchContent.classify(nsp("Game DLC.nsp", "abc.nca")).kind)
        assertNull(SwitchContent.classify(File(tmp.root, "junk.nsp").apply { writeText("PFS0 not really") }).kind)
        assertNull(SwitchContent.classify(File(tmp.root, "empty.nsp").apply { createNewFile() }).kind)
    }

    @Test fun findsTheGame() {
        fun g(id: Long, vararg names: String, ids: Set<String> = emptySet(), here: Boolean = false) = SwitchContent.Game(id, names.toList(), ids, here)
        fun find(name: String, games: List<SwitchContent.Game>, folders: List<String> = emptyList()) =
            SwitchContent.gameFor(SwitchContent.idFromName(name), name, folders, games)?.romId
        val pokopia = listOf(g(114, "Pokopia.nup", here = true), g(101, "Pokemon Pokopia (v2.0.1)[0400A3A01EE4C000].nup", ids = setOf("0400A3A01EE4C000")), g(5, "Pokemon Leaf Green.nsp"))
        assertEquals(114L, find("Pokopia DLC [0400A3A01EE4D001].nsp", pokopia)) // the entry in use here
        assertEquals(101L, find("Some Name [0400A3A01EE4D001].nsp", pokopia))
        assertNull(find("Unknown DLC.nsp", pokopia))
        val mk = listOf(g(1, "Mario Kart 8 Deluxe"), g(2, "Super Mario Galaxy.xci"))
        assertEquals(1L, find("Mario Kart 8 Deluxe - Booster Course Pass DLC.nsp", mk))
        assertNull(find("Super Mario Galaxy 2 Update v1.1.nsp", mk))
        assertEquals(1L, find("sxs-mk8_v393216.nsp", mk, listOf("updates", "Mario Kart 8 Deluxe", "update")))
        // A name match with another game's id is not a match; two equal candidates aren't guessed.
        assertNull(find("Game DLC [0100ABCD12341001].nsp", listOf(g(1, "Game.nsp", ids = setOf("0100000000010000")))))
        assertNull(find("Game DLC.nsp", listOf(g(1, "Game (USA).nsp"), g(2, "Game (Japan).nsp"))))
    }

    @Test fun pairsFiles() {
        fun f(id: Long, name: String, size: Long, kind: String = DLC) = RomFileEntity(id, 1, name, "dlc/$name", size, null, kind)
        fun l(name: String, size: Long, kind: String = DLC) = SwitchContent.LocalFile(name, name, size, SwitchContent.idFromName(name), kind)
        assertEquals(mapOf("a.nsp" to 1L), SwitchContent.pair(listOf(l("a.nsp", 100), l("c.nsp", 100)), listOf(f(1, "a.nsp", 100), f(2, "b.nsp", 100), f(3, "d.nsp", 100))))
        assertEquals(mapOf("new name.nsp" to 9L), SwitchContent.pair(listOf(l("new name.nsp", 555, UPDATE)), listOf(f(9, "old name.nsp", 555, UPDATE))))
        assertEquals(emptyMap<String, Long>(), SwitchContent.pair(listOf(l("x [0100ABCD12341001].nsp", 100)), listOf(f(1, "x [0100ABCD12341002].nsp", 100))))
        assertEquals(emptyMap<String, Long>(), SwitchContent.pair(listOf(l("a.nsp", 101)), listOf(f(1, "a.nsp", 100))))
    }

    @Test fun versions() {
        assertTrue(SwitchContent.isSuperseded("G [0100ABCD12340800][v65536].nsp", listOf("G [0100ABCD12340800][v131072].nsp")))
        assertTrue(SwitchContent.isSuperseded("G v2.0.2.nsp", listOf("G v2.0.10.nsp")))
        assertFalse(SwitchContent.isSuperseded("G v2.0.2.nsp", listOf("G v2.0.2.nsp", "G [v65536].nsp", "G.nsp")))
        assertFalse(SwitchContent.isSuperseded("sxs-game_v393216.nsp", listOf("Game v1.0.nsp")))
        assertTrue(SwitchContent.canUploadIntoGame("5.3.0") && SwitchContent.canUploadIntoGame("5.10.1") && SwitchContent.canUploadIntoGame("6.0.0"))
        assertFalse(SwitchContent.canUploadIntoGame("5.2.0") || SwitchContent.canUploadIntoGame("4.9.2") || SwitchContent.canUploadIntoGame(null))
    }

    @Test fun parsesAddOnsOnSwitchOnly() {
        fun page(slug: String) = RommParsers.romPage(Json.parseToJsonElement("""[{"id":33,"fs_name":"Z-A","platform_id":15,"platform_slug":"$slug","files":[
            {"id":1,"file_name":"Z-A.nsp","full_path":"roms/switch/Z-A/Z-A.nsp","file_size_bytes":9,"category":"game"},
            {"id":2,"file_name":"p.nsp","full_path":"roms/switch/Z-A/update/p.nsp","file_size_bytes":5,"category":"update"},
            {"id":3,"file_name":"q.nsp","full_path":"roms/switch/Z-A/dlc/q.nsp","file_size_bytes":5},
            {"id":4,"file_name":"m.pdf","full_path":"roms/switch/Z-A/manual/m.pdf","file_size_bytes":5,"category":"manual"}]}]""")).files.map { it.contentKind }
        assertEquals(listOf(null, UPDATE, DLC, null), page("switch"))
        assertEquals(listOf(null, null, null, null), page("wiiu"))
    }
}
