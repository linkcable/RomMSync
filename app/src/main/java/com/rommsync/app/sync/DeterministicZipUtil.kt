package com.rommsync.app.sync

import com.rommsync.app.sync.HashAndTitleIdUtil.toHex
import com.rommsync.app.sync.storage.StorageNode
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * Deterministic zipping for folder-based saves (Switch NAND saves, Dolphin GCI folders, …).
 *
 * The same folder contents must always produce byte-identical zips **on every device**,
 * otherwise the MD5 would change on each sync and trigger fake conflicts. java.util.zip can't
 * guarantee that (timestamps are converted through the local timezone, and DEFLATE output depends
 * on the zlib build), so this writes the ZIP format directly:
 *
 *  - entries sorted by normalised relative path (byte order, `/` separators)
 *  - STORED (no compression): output depends only on the input bytes
 *  - fixed DOS timestamp (1980-01-01 00:00), no extra fields, no comments, UTF-8 names
 *  - empty directories recorded as `dir/` entries so they round-trip
 *
 * Saves are small, so skipping compression costs little bandwidth.
 */
object DeterministicZipUtil {

    private const val DOS_TIME = 0          // 00:00:00
    private const val DOS_DATE = (0 shl 9) or (1 shl 5) or 1 // 1980-01-01
    private const val UTF8_FLAG = 0x0800
    private const val BUFFER = 64 * 1024

    data class ZipResult(val file: File, val md5: String, val size: Long, val entryCount: Int)

    private data class Entry(val path: String, val node: StorageNode?) // node == null → directory

    /** Zips the *contents* of [dir] (not the folder itself) into [output]. */
    suspend fun zip(dir: StorageNode, output: File): ZipResult {
        require(dir.isDirectory) { "${dir.name} is not a directory" }
        val entries = ArrayList<Entry>()
        collect(dir, "", entries)
        entries.sortWith(compareBy(Comparator { a: String, b: String -> compareUtf8(a, b) }) { it.path })

        output.parentFile?.mkdirs()
        val md5 = MessageDigest.getInstance("MD5")
        val central = java.io.ByteArrayOutputStream()
        var count = 0
        CountingOutputStream(DigestOutputStream(output.outputStream().buffered(BUFFER), md5)).use { out ->
            for (e in entries) {
                coroutineContext.ensureActive()
                val nameBytes = e.path.toByteArray(Charsets.UTF_8)
                val (crc, size) = if (e.node == null) 0L to 0L else crcAndSize(e.node)
                if (size > 0xFFFFFFFFL) throw IOException("${e.path} exceeds 4 GiB; ZIP64 is not supported for saves")
                val headerOffset = out.count

                // Local file header
                out.le32(0x04034b50); out.le16(10); out.le16(UTF8_FLAG); out.le16(0)
                out.le16(DOS_TIME); out.le16(DOS_DATE)
                out.le32(crc); out.le32(size); out.le32(size)
                out.le16(nameBytes.size); out.le16(0)
                out.write(nameBytes)
                e.node?.openInput()?.use { it.copyTo(out, BUFFER) }

                // Central directory record (buffered; saves have few entries)
                central.le32(0x02014b50); central.le16(10); central.le16(10); central.le16(UTF8_FLAG); central.le16(0)
                central.le16(DOS_TIME); central.le16(DOS_DATE)
                central.le32(crc); central.le32(size); central.le32(size)
                central.le16(nameBytes.size); central.le16(0); central.le16(0); central.le16(0); central.le16(0)
                central.le32(if (e.node == null) 0x10 else 0) // MS-DOS directory attribute
                central.le32(headerOffset)
                central.write(nameBytes)
                count++
            }
            val cdOffset = out.count
            val cd = central.toByteArray()
            out.write(cd)
            // End of central directory
            out.le32(0x06054b50); out.le16(0); out.le16(0)
            out.le16(count); out.le16(count)
            out.le32(cd.size.toLong()); out.le32(cdOffset); out.le16(0)
        }
        return ZipResult(output, md5.digest().toHex(), output.length(), count)
    }

    private fun collect(node: StorageNode, prefix: String, into: MutableList<Entry>) {
        val kids = node.children().filterNot { it.name.endsWith(".part") || it.name.startsWith(".rommsync") }
        if (kids.isEmpty() && prefix.isNotEmpty()) into += Entry("$prefix/", null)
        for (child in kids) {
            val path = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (child.isDirectory) collect(child, path, into) else into += Entry(path, child)
        }
    }

    private fun crcAndSize(node: StorageNode): Pair<Long, Long> {
        val crc = CRC32()
        var size = 0L
        val buf = ByteArray(BUFFER)
        node.openInput().use { input ->
            while (true) {
                val r = input.read(buf)
                if (r == -1) break
                crc.update(buf, 0, r); size += r
            }
        }
        return crc.value to size
    }

    private fun compareUtf8(a: String, b: String): Int {
        val x = a.toByteArray(Charsets.UTF_8); val y = b.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(x.size, y.size)) {
            val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return x.size - y.size
    }

    /**
     * Extracts [zip] into a fresh temp folder next to [targetDir], then swaps it in:
     * `target → target.rommsync-old`, `temp → target`, delete old. If anything fails before the
     * swap, the original folder is untouched; if the swap itself fails, the old folder is restored.
     */
    suspend fun extractAtomically(zip: File, targetDir: StorageNode) {
        val parent = targetDir.parent() ?: throw IOException("Cannot extract into a root folder")
        val tempName = ".rommsync-tmp-${targetDir.name}"
        val oldName = ".rommsync-old-${targetDir.name}"
        parent.child(tempName)?.delete()
        parent.child(oldName)?.delete()

        val temp = parent.createDirectory(tempName)
        try {
            extractInto(zip, temp)
        } catch (e: Throwable) {
            temp.delete(); throw e
        }

        val finalName = targetDir.name
        val old = if (targetDir.exists()) targetDir.renameTo(oldName) else null
        try {
            temp.renameTo(finalName)
        } catch (e: Throwable) {
            old?.renameTo(finalName) // roll back
            temp.delete()
            throw e
        }
        old?.delete()
    }

    /** Extracts with zip-slip protection (rejects `..` and absolute entry names). */
    suspend fun extractInto(zip: File, dest: StorageNode) {
        ZipInputStream(zip.inputStream().buffered(BUFFER)).use { zin ->
            while (true) {
                coroutineContext.ensureActive()
                val entry = zin.nextEntry ?: break
                val parts = entry.name.replace('\\', '/').split('/').filter { it.isNotEmpty() }
                if (parts.isEmpty() || parts.any { it == ".." || it == "." } || entry.name.startsWith("/")) {
                    throw IOException("Unsafe zip entry: ${entry.name}")
                }
                var dir = dest
                val dirParts = if (entry.isDirectory) parts else parts.dropLast(1)
                for (p in dirParts) dir = dir.child(p)?.takeIf { it.isDirectory } ?: dir.createDirectory(p)
                if (!entry.isDirectory) {
                    dir.createFile(parts.last()).openOutput().use { zin.copyTo(it, BUFFER) }
                }
            }
        }
    }

    // ---- little-endian writers ---------------------------------------------------------------

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L; private set
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
    }

    private fun OutputStream.le16(v: Int) { write(v and 0xFF); write((v ushr 8) and 0xFF) }
    private fun OutputStream.le32(v: Long) { le16((v and 0xFFFF).toInt()); le16(((v ushr 16) and 0xFFFF).toInt()) }
    private fun OutputStream.le32(v: Int) = le32(v.toLong() and 0xFFFFFFFFL)
}
