package com.rommsync.app.data.remote

import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * Streams `[offset, offset + length)` of a file straight from disk to the socket, never holding
 * more than an 64 KiB buffer in memory. Used for chunked multi-GB ROM uploads.
 */
class FileRangeRequestBody(
    private val file: File,
    private val offset: Long,
    private val length: Long,
    private val onBytesWritten: (Long) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType = OCTET
    override fun contentLength(): Long = length

    override fun writeTo(sink: BufferedSink) {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val buffer = ByteArray(BUFFER)
            var remaining = length
            while (remaining > 0) {
                val read = raf.read(buffer, 0, minOf(BUFFER.toLong(), remaining).toInt())
                if (read == -1) throw java.io.EOFException("File shrank during upload: ${file.name}")
                sink.write(buffer, 0, read)
                remaining -= read
                onBytesWritten(read.toLong())
            }
        }
    }

    // A retry would re-send the chunk; OkHttp must be able to replay it.
    override fun isOneShot(): Boolean = false

    companion object {
        const val BUFFER = 64 * 1024
        val OCTET = "application/octet-stream".toMediaType()
    }
}

/** Streams an [InputStream] (e.g. a SAF document or a staged zip) as a one-shot body. */
class StreamRequestBody(
    private val length: Long,
    private val open: () -> InputStream,
    private val onBytesWritten: (Long) -> Unit = {},
) : RequestBody() {
    override fun contentType(): MediaType = FileRangeRequestBody.OCTET
    override fun contentLength(): Long = length
    override fun writeTo(sink: BufferedSink) {
        open().use { input ->
            val buffer = ByteArray(FileRangeRequestBody.BUFFER)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                sink.write(buffer, 0, read)
                onBytesWritten(read.toLong())
            }
        }
    }
}
