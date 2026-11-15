package com.meclean.app.scan

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Plain-text extraction for duplicate detection of documents. Never throws (null on failure).
 *
 *  - docx: word/document.xml, text of `t` runs, paragraph / tab / break separators
 *  - xlsx: worksheets (xl/worksheets/sheetN.xml in numeric order), cell values with shared
 *          strings resolved from xl/sharedStrings.xml (phonetic runs skipped)
 *  - pptx: ppt/slides/slideN.xml in numeric order, `a:t` runs
 *  - txt / csv: first [MAX_PLAIN_BYTES] bytes, UTF-8 with replacement (UTF-16 by BOM)
 *
 * Zip-bomb guards: zip parts whose uncompressed size is above [MAX_ENTRY_BYTES] are skipped (and
 * the stream itself is cut at that size), and extraction stops after [MAX_TEXT_CHARS] chars.
 * Whenever anything was skipped or cut, [Extracted.complete] is false and the caller must not
 * treat the text as the document's full content.
 */
internal object DocText {

    const val MAX_TEXT_CHARS = 2 * 1024 * 1024
    const val MAX_ENTRY_BYTES = 20L * 1024L * 1024L
    const val MAX_PLAIN_BYTES = 2 * 1024 * 1024
    private const val MAX_ZIP_ENTRIES_SCANNED = 20_000
    private const val MAX_PARTS = 2_000
    private const val MAX_CELL_CHARS = 32 * 1024

    /** Extensions that have a text representation. */
    val TEXT_TYPES: Set<String> = setOf("docx", "xlsx", "pptx", "txt", "csv")

    class Extracted(val text: String, val complete: Boolean)

    fun extract(file: File, ext: String): Extracted? {
        return try {
            when (ext) {
                "docx" -> docx(file)
                "xlsx" -> xlsx(file)
                "pptx" -> pptx(file)
                "txt", "csv" -> plain(file)
                else -> null
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    // ------------------------------------------------------------------ normalisation

    /** Lower-case, zero-width chars removed, every whitespace run collapsed to one space, trimmed. */
    fun normalise(raw: CharSequence): String {
        val sb = StringBuilder(minOf(raw.length, MAX_TEXT_CHARS))
        var pendingSpace = false
        for (i in 0 until raw.length) {
            val c = raw[i]
            if (isZeroWidth(c)) continue
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                if (sb.isNotEmpty()) pendingSpace = true
                continue
            }
            if (pendingSpace) {
                sb.append(' ')
                pendingSpace = false
            }
            sb.append(Character.toLowerCase(c))
        }
        return sb.toString()
    }

    private fun isZeroWidth(c: Char): Boolean = when (c) {
        '​', '‌', '‍', '‎', '‏', '⁠', '﻿', '­' -> true
        else -> false
    }

    fun sha256Hex(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(text.toByteArray(Charsets.UTF_8))
        return FileHasher.toHex(md.digest())
    }

    // ------------------------------------------------------------------ plain text

    private fun plain(file: File): Extracted? {
        val size = file.length()
        if (size <= 0L) return null
        val limit = minOf(size, MAX_PLAIN_BYTES.toLong()).toInt()
        val buf = ByteArray(limit)
        var read = 0
        FileInputStream(file).use { input ->
            while (read < limit) {
                val r = input.read(buf, read, limit - read)
                if (r < 0) break
                read += r
            }
        }
        if (read <= 0) return null
        var offset = 0
        val charset = if (read >= 2 && buf[0] == 0xFF.toByte() && buf[1] == 0xFE.toByte()) {
            offset = 2
            Charsets.UTF_16LE
        } else if (read >= 2 && buf[0] == 0xFE.toByte() && buf[1] == 0xFF.toByte()) {
            offset = 2
            Charsets.UTF_16BE
        } else {
            if (read >= 3 && buf[0] == 0xEF.toByte() && buf[1] == 0xBB.toByte() && buf[2] == 0xBF.toByte()) offset = 3
            Charsets.UTF_8
        }
        val text = String(buf, offset, read - offset, charset)
        val complete = size <= MAX_PLAIN_BYTES.toLong() && read.toLong() == size
        return Extracted(text, complete)
    }

    // ------------------------------------------------------------------ OOXML

    private class TextSink(private val max: Int) {
        private val sb = StringBuilder()
        var truncated = false

        val full: Boolean get() = sb.length >= max

        fun append(s: String?) {
            if (s.isNullOrEmpty()) return
            val room = max - sb.length
            if (room <= 0) {
                truncated = true
                return
            }
            if (s.length > room) {
                sb.append(s, 0, room)
                truncated = true
            } else {
                sb.append(s)
            }
        }

        fun space() = sep(' ')

        fun newline() = sep('\n')

        private fun sep(c: Char) {
            if (sb.isEmpty() || sb.length >= max) return
            val last = sb[sb.length - 1]
            if (last == ' ' || last == '\n') return
            sb.append(c)
        }

        fun text(): String = sb.toString()
    }

    /** Stream that fails once more than [limit] bytes were read (guards lying zip headers). */
    private class LimitedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L

        override fun read(): Int {
            val r = super.read()
            if (r >= 0) add(1L)
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val r = super.read(b, off, len)
            if (r > 0) add(r.toLong())
            return r
        }

        override fun skip(n: Long): Long {
            val r = super.skip(n)
            if (r > 0L) add(r)
            return r
        }

        private fun add(n: Long) {
            count += n
            if (count > limit) throw IOException("zip entry too large")
        }
    }

    private fun localName(name: String?): String {
        if (name == null) return ""
        val i = name.lastIndexOf(':')
        return if (i >= 0) name.substring(i + 1) else name
    }

    /** Parses one zip part with [handler]; any failure / oversize marks the sink truncated. */
    private fun parsePart(zip: ZipFile, entry: ZipEntry, sink: TextSink, handler: (XmlPullParser, TextSink) -> Unit) {
        if (entry.size > MAX_ENTRY_BYTES) {
            sink.truncated = true
            return
        }
        try {
            val raw = zip.getInputStream(entry) ?: run {
                sink.truncated = true
                return
            }
            LimitedInputStream(raw, MAX_ENTRY_BYTES).use { input ->
                val parser = Xml.newPullParser()
                parser.setInput(input, null)
                handler(parser, sink)
            }
        } catch (e: Exception) {
            sink.truncated = true
        }
    }

    /** docx / pptx: text of `t` elements, separator on paragraph end and on [breakTags]. */
    private fun collectRuns(p: XmlPullParser, sink: TextSink, breakTags: Set<String>) {
        var inText = 0
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (sink.full) {
                sink.truncated = true
                return
            }
            when (event) {
                XmlPullParser.START_TAG -> {
                    val ln = localName(p.name)
                    if (ln == "t") {
                        inText++
                    } else if (ln in breakTags) {
                        sink.space()
                    }
                }
                XmlPullParser.END_TAG -> {
                    val ln = localName(p.name)
                    if (ln == "t") {
                        if (inText > 0) inText--
                    } else if (ln == "p") {
                        sink.newline()
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inText > 0) sink.append(p.text)
                }
            }
            event = p.next()
        }
    }

    private val DOCX_BREAKS = setOf("tab", "br", "cr")
    private val PPTX_BREAKS = setOf("br", "tab")
    private val SLIDE_RE = Regex("""ppt/slides/slide(\d+)\.xml""")
    private val SHEET_RE = Regex("""xl/worksheets/sheet(\d+)\.xml""")

    private fun docx(file: File): Extracted? {
        return ZipFile(file).use { zip ->
            val entry = zip.getEntry("word/document.xml") ?: return null
            val sink = TextSink(MAX_TEXT_CHARS)
            parsePart(zip, entry, sink) { p, s -> collectRuns(p, s, DOCX_BREAKS) }
            Extracted(sink.text(), !sink.truncated)
        }
    }

    private fun pptx(file: File): Extracted? {
        return ZipFile(file).use { zip ->
            val sink = TextSink(MAX_TEXT_CHARS)
            val slides = numberedParts(zip, SLIDE_RE, sink)
            if (slides.isEmpty()) return null
            for (e in slides) {
                if (sink.full) {
                    sink.truncated = true
                    break
                }
                parsePart(zip, e, sink) { p, s -> collectRuns(p, s, PPTX_BREAKS) }
                sink.newline()
            }
            Extracted(sink.text(), !sink.truncated)
        }
    }

    private fun xlsx(file: File): Extracted? {
        return ZipFile(file).use { zip ->
            val sink = TextSink(MAX_TEXT_CHARS)
            val shared = ArrayList<String>()
            val sst = zip.getEntry("xl/sharedStrings.xml")
            if (sst != null) parsePart(zip, sst, sink) { p, s -> readSharedStrings(p, s, shared) }
            val sheets = numberedParts(zip, SHEET_RE, sink)
            if (sheets.isEmpty()) return null
            for (e in sheets) {
                if (sink.full) {
                    sink.truncated = true
                    break
                }
                parsePart(zip, e, sink) { p, s -> readSheet(p, s, shared) }
                sink.newline()
            }
            Extracted(sink.text(), !sink.truncated)
        }
    }

    /** Zip parts whose name matches [re] (group 1 = number), sorted by that number. */
    private fun numberedParts(zip: ZipFile, re: Regex, sink: TextSink): List<ZipEntry> {
        val found = ArrayList<Pair<Int, ZipEntry>>()
        val en = zip.entries()
        var scanned = 0
        while (en.hasMoreElements()) {
            if (scanned >= MAX_ZIP_ENTRIES_SCANNED) {
                sink.truncated = true
                break
            }
            val e: ZipEntry = en.nextElement()
            scanned++
            val m = re.matchEntire(e.name) ?: continue
            val num = m.groupValues[1].toIntOrNull() ?: Int.MAX_VALUE
            found.add(Pair(num, e))
        }
        found.sortWith(compareBy<Pair<Int, ZipEntry>> { it.first }.thenBy { it.second.name })
        if (found.size > MAX_PARTS) {
            sink.truncated = true
            return found.subList(0, MAX_PARTS).map { it.second }
        }
        return found.map { it.second }
    }

    /** Fills [out] with one string per `si` item; phonetic (`rPh`) runs are skipped. */
    private fun readSharedStrings(p: XmlPullParser, sink: TextSink, out: ArrayList<String>) {
        var inSi = false
        var inT = 0
        var inRph = 0
        var total = 0
        val cur = StringBuilder()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (localName(p.name)) {
                    "si" -> {
                        inSi = true
                        cur.setLength(0)
                    }
                    "t" -> inT++
                    "rPh" -> inRph++
                    else -> {}
                }
                XmlPullParser.END_TAG -> when (localName(p.name)) {
                    "si" -> {
                        inSi = false
                        out.add(cur.toString())
                        total += cur.length
                        if (total > MAX_TEXT_CHARS) {
                            sink.truncated = true
                            return
                        }
                    }
                    "t" -> {
                        if (inT > 0) inT--
                    }
                    "rPh" -> {
                        if (inRph > 0) inRph--
                    }
                    else -> {}
                }
                XmlPullParser.TEXT -> {
                    if (inSi && inT > 0 && inRph == 0 && cur.length < MAX_CELL_CHARS) {
                        val t = p.text
                        if (t != null) cur.append(t)
                    }
                }
            }
            event = p.next()
        }
    }

    /** Cell values in document order; shared-string cells resolved through [shared]. */
    private fun readSheet(p: XmlPullParser, sink: TextSink, shared: List<String>) {
        var cellType: String? = null
        var inV = false
        var inIs = false
        var inT = 0
        val v = StringBuilder()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (sink.full) {
                sink.truncated = true
                return
            }
            when (event) {
                XmlPullParser.START_TAG -> when (localName(p.name)) {
                    "c" -> cellType = p.getAttributeValue(null, "t")
                    "v" -> {
                        inV = true
                        v.setLength(0)
                    }
                    "is" -> inIs = true
                    "t" -> {
                        if (inIs) inT++
                    }
                    else -> {}
                }
                XmlPullParser.END_TAG -> when (localName(p.name)) {
                    "v" -> {
                        inV = false
                        val value = v.toString().trim()
                        if (value.isNotEmpty()) {
                            if (cellType == "s") {
                                val idx = value.toIntOrNull()
                                val str = if (idx != null && idx >= 0 && idx < shared.size) shared[idx] else null
                                if (str != null) sink.append(str) else sink.truncated = true
                            } else {
                                sink.append(value)
                            }
                            sink.space()
                        }
                    }
                    "is" -> {
                        inIs = false
                        sink.space()
                    }
                    "t" -> {
                        if (inT > 0) inT--
                    }
                    "c" -> cellType = null
                    "row" -> sink.newline()
                    else -> {}
                }
                XmlPullParser.TEXT -> {
                    if (inV) {
                        if (v.length < MAX_CELL_CHARS) {
                            val t = p.text
                            if (t != null) v.append(t)
                        }
                    } else if (inIs && inT > 0) {
                        sink.append(p.text)
                    }
                }
            }
            event = p.next()
        }
    }
}

/**
 * MinHash (64 permutations) over word 5-shingles, or char 8-shingles for short / unspaced text,
 * with LSH banding (16 bands x 4 rows). Input is text from [DocText.normalise].
 */
internal object DocMinHash {

    const val PERMS = 64
    const val BANDS = 16
    const val ROWS = 4
    private const val WORD_SHINGLE = 5
    private const val CHAR_SHINGLE = 8
    private const val MIN_WORDS = 50

    /** Scripts without spaces (Thai, CJK) give very long "words": use char shingles then. */
    private const val MAX_AVG_WORD_CHARS = 24

    /** Char shingling is O(n * PERMS): bound it. */
    private const val MAX_CHAR_SHINGLE_TEXT = 400_000

    private const val FNV_OFFSET = -0x340d631b7bdddcdbL
    private const val FNV_PRIME = 0x100000001b3L

    private val SEEDS: LongArray = run {
        val r = java.util.Random(0x4D696E48617368L)
        LongArray(PERMS) { r.nextLong() }
    }

    fun mix(z0: Long): Long {
        var z = z0
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    /** Null when the text is too short to say anything. */
    fun signature(norm: String): LongArray? {
        val len = norm.length
        if (len < CHAR_SHINGLE) return null
        var words = 1
        for (i in 0 until len) if (norm[i] == ' ') words++
        val useChars = words < MIN_WORDS || len / words > MAX_AVG_WORD_CHARS
        val mins = LongArray(PERMS) { Long.MAX_VALUE }
        var any = false
        if (useChars) {
            val end = minOf(len, MAX_CHAR_SHINGLE_TEXT)
            var i = 0
            while (i + CHAR_SHINGLE <= end) {
                var h = FNV_OFFSET
                for (j in i until i + CHAR_SHINGLE) h = (h xor norm[j].code.toLong()) * FNV_PRIME
                add(mins, mix(h))
                any = true
                i++
            }
        } else {
            val ring = LongArray(WORD_SHINGLE)
            var count = 0
            var h = FNV_OFFSET
            var inWord = false
            for (i in 0..len) {
                val c = if (i < len) norm[i] else ' '
                if (c == ' ') {
                    if (inWord) {
                        ring[count % WORD_SHINGLE] = mix(h)
                        count++
                        if (count >= WORD_SHINGLE) {
                            var s = 0L
                            for (k in 0 until WORD_SHINGLE) {
                                s = mix(s xor ring[(count - WORD_SHINGLE + k) % WORD_SHINGLE])
                            }
                            add(mins, s)
                            any = true
                        }
                        h = FNV_OFFSET
                        inWord = false
                    }
                } else {
                    h = (h xor c.code.toLong()) * FNV_PRIME
                    inWord = true
                }
            }
        }
        return if (any) mins else null
    }

    private fun add(mins: LongArray, x: Long) {
        for (p in 0 until PERMS) {
            val v = mix(x xor SEEDS[p])
            if (v < mins[p]) mins[p] = v
        }
    }

    /** Estimated Jaccard similarity (fraction of equal minima). */
    fun jaccard(a: LongArray, b: LongArray): Double {
        var eq = 0
        for (i in 0 until PERMS) if (a[i] == b[i]) eq++
        return eq.toDouble() / PERMS
    }

    fun bandKey(sig: LongArray, band: Int): Long {
        var h = mix(band.toLong() + 1L)
        val base = band * ROWS
        for (r in 0 until ROWS) h = mix(h xor sig[base + r])
        return h
    }
}
