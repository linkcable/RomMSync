package com.rommsync.app

import com.rommsync.app.update.AppReleases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppReleasesTest {
    private fun rel(tag: String, name: String = "RomMSync-${tag.removePrefix("v")}.apk", digest: String? = "sha256:AB", draft: Boolean = false) =
        """{"tag_name":"$tag","draft":$draft,"prerelease":true,"body":"x","assets":[{"name":"rommsync-pc-linux","size":1,"browser_download_url":"u"},{"name":"$name","size":5,"digest":${digest?.let { "\"$it\"" }},"browser_download_url":"https://x/$tag"}]}"""
    private fun newest(current: String, vararg r: String) = AppReleases.newest("[${r.joinToString(",")}]", current)?.version

    @Test fun picksTheNewestUsableRelease() {
        assertEquals("0.0.10", newest("0.0.6", rel("v0.0.9"), rel("v0.0.10"), rel("v0.0.7")))
        assertNull(newest("0.0.6", rel("v0.0.6"), rel("v0.0.5")))
        assertNull(newest("0.0.6", rel("v0.0.7", draft = true), rel("v0.0.8", digest = null), rel("v0.0.9", name = "other.apk"), rel("pc-v0.1.0")))
        assertNull(AppReleases.newest("""{"message":"rate limited"}""", "0.0.6"))
        assertEquals("ab", AppReleases.newest("[${rel("v1.0")}]", "0.9.9")!!.sha256)
        assertTrue(AppReleases.compare("0.1", "0.0.99") > 0 && AppReleases.compare("1.0", "1.0.0") == 0)
    }

    @Test fun notesReadAsPlainText() {
        val md = "**Big news** here.\r\n\r\n> warning\r\n\r\n### New\r\n- **A:** use `x` and *this*\r\n\r\n### Checksum\r\nabc"
        assertEquals("Big news here.\n\nNew\n• A: use x and this", AppReleases.plainNotes(md))
    }
}
