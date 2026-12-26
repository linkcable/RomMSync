package com.rommsync.app

import com.rommsync.app.data.remote.BaseUrlInterceptor
import com.rommsync.app.data.remote.RommParsers
import com.rommsync.app.data.remote.dto.SyncAction
import com.rommsync.app.sync.DeterministicZipUtil
import com.rommsync.app.sync.HashAndTitleIdUtil
import com.rommsync.app.sync.storage.FileNode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SyncUtilsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun titleIds() {
        assertEquals("0100ABCD12340000", HashAndTitleIdUtil.titleIdFromName("Zelda [0100abcd12340000][v0].nsp"))
        assertEquals("01007EF00011E000", HashAndTitleIdUtil.titleIdFromName("01007EF00011E000"))
        assertEquals("SLUS-20946", HashAndTitleIdUtil.titleIdFromName("Okami (USA) SLUS-209.46.iso"))
        assertNull(HashAndTitleIdUtil.titleIdFromName("Pokemon Emerald (USA).gba"))
    }

    @Test fun stems() {
        assertEquals("pokemon emerald (usa)", HashAndTitleIdUtil.stem("Pokemon Emerald (USA).gba"))
        assertEquals(HashAndTitleIdUtil.stem("Game.nds"), HashAndTitleIdUtil.stem("Game.nds.sav"))
    }

    @Test fun urlNormalisation() {
        assertEquals("https://romm.example.ts.net", BaseUrlInterceptor.normalizeServerUrl("romm.example.ts.net/"))
        assertEquals("http://192.168.1.5:8080/romm", BaseUrlInterceptor.normalizeServerUrl("http://192.168.1.5:8080/romm/api/"))
    }

    @Test fun negotiateAcceptsBothSchemas() {
        val docs = Json.parseToJsonElement("""{"session_id":"abc","operations":[{"type":"noop","rom_id":1,"file":"a.srm"},{"type":"conflict","rom_id":2,"file":"b.srm"}]}""").jsonObject
        val crate = Json.parseToJsonElement("""{"session_id":7,"operations":[{"action":"upload","rom_id":3,"file_name":"c.srm","save_id":9,"server_content_hash":"ABC"}]}""").jsonObject
        val a = RommParsers.negotiate(docs)
        val b = RommParsers.negotiate(crate)
        assertEquals("abc", a.sessionId)
        assertEquals(listOf(SyncAction.NO_OP, SyncAction.CONFLICT), a.operations.map { it.action })
        assertEquals("7", b.sessionId)
        assertEquals(SyncAction.UPLOAD, b.operations.single().action)
        assertEquals("abc", b.operations.single().serverContentHash)
    }

    @Test fun romsMissingOnServerDiskAreFlagged() {
        fun rom(extra: String) = RommParsers.rom(Json.parseToJsonElement("""{"id":1,"fs_name":"a.gba","platform_id":3$extra}""").jsonObject)!!
        assertTrue(rom(""","has_file_on_disk":false""").serverFileMissing)
        assertTrue(rom(""","missing_from_fs":true""").serverFileMissing)
        assertTrue(!rom(""","has_file_on_disk":true,"missing_from_fs":false""").serverFileMissing)
        assertTrue(!rom("").serverFileMissing) // older servers without the flags
    }

    @Test fun zipIsDeterministicAndRoundTrips() = runBlocking {
        val src = tmp.newFolder("save")
        File(src, "b.dat").writeBytes(ByteArray(5000) { (it % 251).toByte() })
        File(src, "sub").mkdirs(); File(src, "sub/a.txt").writeText("hello")
        File(src, "empty").mkdirs()

        val z1 = DeterministicZipUtil.zip(FileNode(src), File(tmp.root, "1.zip"))
        // Touch mtimes: content hash must not change.
        src.walkTopDown().forEach { it.setLastModified(1_000_000_000_000L) }
        val z2 = DeterministicZipUtil.zip(FileNode(src), File(tmp.root, "2.zip"))
        assertEquals(z1.md5, z2.md5)

        File(src, "sub/a.txt").writeText("changed")
        val z3 = DeterministicZipUtil.zip(FileNode(src), File(tmp.root, "3.zip"))
        assertNotEquals(z1.md5, z3.md5)

        val target = tmp.newFolder("target").also { File(it, "old.txt").writeText("old") }
        DeterministicZipUtil.extractAtomically(z1.file, FileNode(target))
        assertEquals("hello", File(target, "sub/a.txt").readText())
        assertTrue(File(target, "empty").isDirectory)
        assertTrue(!File(target, "old.txt").exists())
        assertTrue(tmp.root.listFiles()!!.none { it.name.startsWith(".rommsync") })
    }
}
