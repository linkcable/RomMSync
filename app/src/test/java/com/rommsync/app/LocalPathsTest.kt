package com.rommsync.app

import com.rommsync.app.data.local.entity.PlatformEntity
import com.rommsync.app.sync.LocalPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Mirrors the layout found on a real AYN Thor SD card (the 0.0.1 full re-download bug report). */
class LocalPathsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun platform(slug: String, fs: String = slug) = PlatformEntity(1, slug, fs, slug, 0)

    private fun thorRoot(): File = tmp.newFolder("ROMs").apply {
        listOf("3ds", "Switch2", "ds", "gc", "ps2", "switch", "switch-2", "wiiu", "xbox360").forEach { File(this, it).mkdirs() }
    }

    @Test fun matchesExistingFoldersByNameAliasAndCase() {
        val root = thorRoot()
        assertEquals("ds", LocalPaths.resolveDir(root, platform("nds")).name)
        assertEquals("gc", LocalPaths.resolveDir(root, platform("ngc")).name)
        assertEquals("3ds", LocalPaths.resolveDir(root, platform("3ds")).name)
        // Exact RomM name wins over the alias when both folders exist.
        assertEquals("switch-2", LocalPaths.resolveDir(root, platform("switch-2")).name)
        // Nothing to match: default to <root>/<fs_slug> (created lazily on download).
        val gba = LocalPaths.resolveDir(root, platform("gba"))
        assertEquals("gba", gba.name); assertFalse(gba.exists())
    }

    @Test fun caseInsensitiveWhenExactMissing() {
        val root = tmp.newFolder("R2").apply { File(this, "GBA").mkdirs() }
        assertEquals("GBA", LocalPaths.resolveDir(root, platform("gba")).name)
    }

    @Test fun ignoresEmulatorDataFolders() {
        val sys = tmp.newFolder("3ds")
        for (n in listOf("cheats", "config", "gpu_drivers", "log", "nand", "sdmc", "shaders", "sysdata", "0400A3A01EE4C000-work", "save-backups")) {
            assertTrue(n, LocalPaths.isIgnoredEntry(File(sys, n).apply { mkdirs() }))
        }
        assertFalse(LocalPaths.isIgnoredEntry(File(sys, "Pokemon Y (USA).3ds").apply { writeText("x") }))
        assertFalse(LocalPaths.isIgnoredEntry(File(sys, "SUPER MARIO ODYSSEY").apply { mkdirs() }))
    }

    @Test fun nameKeyIgnoresAccentsCaseAndQuotes() {
        assertEquals(LocalPaths.nameKey("Pokemon Brilliant Diamond"), LocalPaths.nameKey("Pokémon Brilliant Diamond"))
        assertEquals(LocalPaths.nameKey("Kirby's Return to Dream Land Deluxe"), LocalPaths.nameKey("Kirby’s Return to Dream Land Deluxe"))
        assertEquals(LocalPaths.nameKey("SUPER MARIO ODYSSEY"), LocalPaths.nameKey("Super Mario Odyssey"))
    }
}
