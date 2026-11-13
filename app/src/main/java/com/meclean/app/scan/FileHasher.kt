package com.meclean.app.scan

import android.content.ContentResolver
import android.net.Uri
import java.io.InputStream
import java.security.MessageDigest

/**
 * Exact-duplicate helpers. All functions return lowercase hex strings and never throw
 * (null on any IO / security error).
 */
object FileHasher {

    const val CHUNK = 64 * 1024

    private val buffers = object : ThreadLocal<ByteArray>() {
        override fun initialValue(): ByteArray = ByteArray(CHUNK)
    }

    private fun buffer(): ByteArray = buffers.get() ?: ByteArray(CHUNK)

    /** SHA-1 over (size as 8 bytes big-endian) + first 64 KB + last 64 KB. */
    fun partialHash(resolver: ContentResolver, uri: Uri, sizeBytes: Long): String? {
        return try {
            val md = MessageDigest.getInstance("SHA-1")
            val sizeBytesArr = ByteArray(8)
            for (i in 0 until 8) sizeBytesArr[i] = (sizeBytes ushr (56 - 8 * i)).toByte()
            md.update(sizeBytesArr)
            val buf = buffer()
            resolver.openInputStream(uri)?.use { input ->
                val head = readUpTo(input, buf, CHUNK)
                if (head > 0) md.update(buf, 0, head)
                if (head == CHUNK) {
                    if (sizeBytes > 2L * CHUNK) {
                        skipFully(input, sizeBytes - 2L * CHUNK)
                    }
                    val tail = readUpTo(input, buf, CHUNK)
                    if (tail > 0) md.update(buf, 0, tail)
                }
                toHex(md.digest())
            }
        } catch (e: Exception) {
            null
        }
    }

    /** SHA-256 over the whole stream, 64 KB buffer. [isCancelled] is polled once per chunk. */
    fun fullHash(
        resolver: ContentResolver,
        uri: Uri,
        isCancelled: () -> Boolean = { false },
    ): String? {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = buffer()
            resolver.openInputStream(uri)?.use { input ->
                var cancelled = false
                while (true) {
                    if (isCancelled()) {
                        cancelled = true
                        break
                    }
                    val r = input.read(buf, 0, buf.size)
                    if (r < 0) break
                    if (r > 0) md.update(buf, 0, r)
                }
                if (cancelled) null else toHex(md.digest())
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun readUpTo(input: InputStream, buf: ByteArray, max: Int): Int {
        var total = 0
        while (total < max) {
            val r = input.read(buf, total, max - total)
            if (r < 0) break
            total += r
        }
        return total
    }

    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                // skip() may return 0 without EOF; fall back to a single read to make progress.
                if (input.read() < 0) return
                remaining--
            }
        }
    }

    private val HEX = "0123456789abcdef".toCharArray()

    fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(out)
    }
}
