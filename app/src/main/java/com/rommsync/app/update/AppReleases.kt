package com.rommsync.app.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

data class AppRelease(val version: String, val notes: String, val url: String, val size: Long, val sha256: String)

/** Reads GitHub's release list. Every 0.x release is a pre-release, so `/releases/latest` finds none. */
object AppReleases {
    private val APK = Regex("""^RomMSync-\d[\d.]*\.apk$""")
    private val VERSION = Regex("""^v?(\d+(?:\.\d+)*)$""")

    /** The newest release above [current] that has an APK with a checksum. */
    fun newest(json: String, current: String): AppRelease? =
        (Json.parseToJsonElement(json) as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull(::release)
            .filter { compare(it.version, current) > 0 }
            .maxWithOrNull { a, b -> compare(a.version, b.version) }

    private fun release(o: JsonObject): AppRelease? {
        fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
        if (o["draft"]?.jsonPrimitive?.booleanOrNull == true) return null
        val version = VERSION.find(o.s("tag_name") ?: return null)?.groupValues?.get(1) ?: return null
        val asset = (o["assets"] as? JsonArray)?.filterIsInstance<JsonObject>()?.firstOrNull { APK.matches(it.s("name").orEmpty()) } ?: return null
        val digest = asset.s("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase() ?: return null
        return AppRelease(version, plainNotes(o.s("body").orEmpty()), asset.s("browser_download_url") ?: return null, asset["size"]?.jsonPrimitive?.longOrNull ?: return null, digest)
    }

    fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }).let { if (it != 0) return it }
        return 0
    }

    /** Release notes as plain text, without the checksum section. */
    fun plainNotes(markdown: String): String = markdown.replace("\r", "").substringBefore("### Checksum").lines()
        .filterNot { it.startsWith(">") }
        .joinToString("\n") { it.replace(Regex("""^#+\s*"""), "").replace(Regex("""^[-*] """), "• ").replace("**", "").replace("`", "").replace(Regex("""(?<!\w)\*([^*]+)\*(?!\w)"""), "$1") }
        .replace(Regex("""\n{3,}"""), "\n\n").trim()
}
