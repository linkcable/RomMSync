package com.rommsync.app.sync

import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.CRC32
import kotlin.coroutines.coroutineContext

data class FileHashes(val md5: String, val sha1: String, val crc32: String, val size: Long)

/**
 * Streaming hashing + Title ID helpers. Files are read in 1 MiB blocks, so a 30 GB Switch dump
 * costs ~1 MiB of heap. MD5, SHA-1 and CRC32 are computed in a single pass.
 */
object HashAndTitleIdUtil {

    private const val BLOCK = 1024 * 1024

    /** Hashes a stream; reports bytes read and stays cancellable between blocks. */
    suspend fun hash(input: InputStream, onProgress: (Long) -> Unit = {}): FileHashes {
        val md5 = MessageDigest.getInstance("MD5")
        val sha1 = MessageDigest.getInstance("SHA-1")
        val crc = CRC32()
        val buffer = ByteArray(BLOCK)
        var total = 0L
        input.use { stream ->
            while (true) {
                coroutineContext.ensureActive()
                val read = stream.read(buffer)
                if (read == -1) break
                md5.update(buffer, 0, read)
                sha1.update(buffer, 0, read)
                crc.update(buffer, 0, read)
                total += read
                onProgress(total)
            }
        }
        return FileHashes(md5.digest().toHex(), sha1.digest().toHex(), "%08x".format(crc.value), total)
    }

    suspend fun hash(file: File, onProgress: (Long) -> Unit = {}): FileHashes = hash(file.inputStream(), onProgress)

    /** MD5 of a stream only (used for saves). */
    suspend fun md5(input: InputStream): String = hash(input).md5

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /**
     * Waits until a file's size and mtime stay constant across [checks] samples [intervalMs]
     * apart. Guards against hashing/uploading a ROM that is still being copied over USB/SMB.
     * Returns false if the file disappeared.
     */
    suspend fun awaitStable(file: File, intervalMs: Long = 2_000, checks: Int = 2, timeoutMs: Long = 10 * 60_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastSize = -1L
        var lastMtime = -1L
        var stableCount = 0
        while (System.currentTimeMillis() < deadline) {
            if (!file.exists()) return false
            val size = if (file.isDirectory) dirSize(file) else file.length()
            val mtime = file.lastModified()
            if (size == lastSize && mtime == lastMtime) {
                if (++stableCount >= checks) return true
            } else {
                stableCount = 0
                lastSize = size
                lastMtime = mtime
            }
            delay(intervalMs)
        }
        return false
    }

    fun dirSize(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // ---- Title IDs ---------------------------------------------------------------------------

    /** Switch/3DS/Wii U Title ID inside brackets: `Zelda [01007EF00011E000][v0].nsp`. */
    private val bracketTitleId = Regex("""\[([0-9A-Fa-f]{16})]""")

    /** Bare 16-hex ID used by save folders: `nand/user/save/0000.../<user>/01007EF00011E000`. */
    private val bareTitleId = Regex("""^([0-9A-Fa-f]{16})$""")

    /** PlayStation serials: `SLUS-20946`, `SCES_503.61`, `SLPM 66510`. */
    private val psSerial = Regex("""\b(S[CL][AEKPU][ADMSX])[-_ ]?(\d{3})\.?(\d{2})\b""", RegexOption.IGNORE_CASE)

    /** Extracts a normalised Title ID from a file or folder name, or null. */
    fun titleIdFromName(name: String): String? {
        bracketTitleId.find(name)?.let { return it.groupValues[1].uppercase() }
        bareTitleId.find(name.substringBeforeLast('.'))?.let { return it.groupValues[1].uppercase() }
        psSerial.find(name)?.let { m ->
            return "${m.groupValues[1].uppercase()}-${m.groupValues[2]}${m.groupValues[3]}"
        }
        return null
    }

    /**
     * Reads a Title ID from the file header where that's possible without console keys:
     *  - 3DS `.3ds`/`.cci` (NCSD): media ID at 0x108, little-endian u64.
     *  - 3DS `.cia` and Switch `.nsp`/`.xci` are encrypted or need keys → filename only.
     */
    fun titleIdFromHeader(file: File): String? {
        val ext = file.extension.lowercase()
        if (ext !in setOf("3ds", "cci")) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < 0x110) return null
                val magic = ByteArray(4)
                raf.seek(0x100); raf.readFully(magic)
                if (String(magic, Charsets.US_ASCII) != "NCSD") return null
                val id = ByteArray(8)
                raf.seek(0x108); raf.readFully(id)
                id.reversedArray().toHex().uppercase()
            }
        }.getOrNull()
    }

    fun titleId(file: File): String? = titleIdFromName(file.name) ?: titleIdFromHeader(file)

    /** `Pokemon Emerald (USA).gba` → `pokemon emerald (usa)`; used for FILENAME_STEM matching. */
    fun stem(name: String): String {
        var n = name
        // Strip up to two extensions so `game.nds.sav` / `game.srm.bak` still match.
        repeat(2) { if (n.contains('.') && n.substringAfterLast('.').length in 1..5) n = n.substringBeforeLast('.') }
        return n.trim().lowercase()
    }
}
