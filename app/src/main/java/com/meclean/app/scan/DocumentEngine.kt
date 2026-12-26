package com.meclean.app.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.meclean.app.model.Category
import com.meclean.app.model.CategoryScanner
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.GroupItem
import com.meclean.app.model.MatchKind
import com.meclean.app.model.MediaImage
import com.meclean.app.model.ScanPhase
import com.meclean.app.model.ScanProgress
import com.meclean.app.model.ScanSettings
import com.meclean.app.model.syntheticId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Duplicate documents on shared storage (category FILE).
 *
 * READING_METADATA (walk) -> HASHING (size -> partial SHA-1 -> full SHA-256 = EXACT)
 * -> PERCEPTUAL (content extraction: normalised-text SHA-256 + MinHash for docx/xlsx/pptx/txt/csv,
 * rendered-page dHash/pHash for pdf) -> GROUPING (CONTENT groups, then NEAR groups via MinHash
 * LSH / page signatures, keep selection).
 *
 * Every file is in at most one group; priority EXACT > CONTENT > NEAR. An EXACT group takes part
 * in content matching through one member only; if that member matches other files, the whole
 * EXACT group joins the CONTENT group (as SIMILAR does in DuplicateEngine). NEAR only links files
 * that are in no other group. Old binary doc/xls/ppt are exact-only. Text that was cut by the
 * extraction limits never gets a CONTENT key (NEAR only). Per-file failures (incl.
 * OutOfMemoryError) are skipped.
 */
class DocumentEngine(private val context: Context) : CategoryScanner {

    override val category: Category get() = Category.FILE

    override suspend fun scan(
        settings: ScanSettings,
        groupIdBase: Long,
        onProgress: (ScanProgress) -> Unit,
    ): List<DuplicateGroup> = withContext(Dispatchers.Default) {
        val reporter = StorageWalker.Progress(onProgress)
        try {
            runPipeline(settings, groupIdBase, reporter)
        } catch (e: CancellationException) {
            reporter.finish(ScanPhase.CANCELLED, null)
            throw e
        }
    }

    private class Doc(
        val file: File,
        val ext: String,
        val size: Long,
        val lastModified: Long,
        val image: MediaImage,
    )

    private class RawGroup(val kind: MatchKind, val similarity: Int, val members: IntArray)

    /** Page count + per rendered page (first up to [PDF_PAGES]) dHash / pHash. */
    private class PdfSig(val pageCount: Int, val dHash: LongArray, val pHash: LongArray)

    // =====================================================================================
    // pipeline
    // =====================================================================================

    private suspend fun runPipeline(
        settings: ScanSettings,
        groupIdBase: Long,
        reporter: StorageWalker.Progress,
    ): List<DuplicateGroup> {
        // ---- a. walk
        reporter.begin(ScanPhase.READING_METADATA, 0, 0, null)
        val types = HashSet<String>()
        for (t in settings.fileTypes) {
            val e = t.trim().removePrefix(".").lowercase(Locale.ROOT)
            if (e.isNotEmpty()) types.add(e)
        }
        if (types.isEmpty()) return emptyList()
        val root = StorageWalker.root() ?: return emptyList()
        val rootPath = root.absolutePath
        val docs = ArrayList<Doc>()
        withContext(Dispatchers.IO) {
            StorageWalker.walkFiles(
                includeHidden = settings.includeHidden,
                wantFile = { name -> StorageWalker.extensionOf(name) in types },
                onFile = { f, rel -> makeDoc(f, rel, rootPath)?.let { docs.add(it) } },
                onTick = { reporter.tick(docs.size) },
            )
        }
        val n = docs.size
        reporter.begin(ScanPhase.READING_METADATA, n, n, null)
        StorageWalker.checkpoint()
        if (n < 2) {
            reporter.begin(ScanPhase.GROUPING, 1, 1, null)
            return emptyList()
        }

        val raw = ArrayList<RawGroup>()
        val assigned = BooleanArray(n)

        // ---- b. exact
        val exact = findExactGroups(docs, reporter)
        val exactOf = IntArray(n) { -1 }
        for ((g, members) in exact.withIndex()) {
            for (m in members) {
                exactOf[m] = g
                assigned[m] = true
            }
        }
        val exactConsumed = BooleanArray(exact.size)
        reporter.setGroups(exact.size, exact.sumOf { savableEstimate(docs, it) })
        StorageWalker.checkpoint()

        // A content "unit" is a file in no group, or the first member of an EXACT group standing
        // for the whole group (its bytes are identical, so its content is too). When units match,
        // the CONTENT group takes every member of the EXACT groups involved.
        fun isUnit(i: Int): Boolean {
            val g = exactOf[i]
            return if (g < 0) !assigned[i] else exact[g][0] == i && !exactConsumed[g]
        }
        fun expandUnits(units: List<Int>): IntArray {
            val out = ArrayList<Int>()
            for (u in units) {
                val g = exactOf[u]
                if (g < 0) {
                    out.add(u)
                } else {
                    exactConsumed[g] = true
                    for (m in exact[g]) out.add(m)
                }
            }
            for (m in out) assigned[m] = true
            return out.toIntArray()
        }

        // ---- c. content extraction (one file per EXACT group, every ungrouped file)
        val textKey = arrayOfNulls<String>(n)
        val minHash = arrayOfNulls<LongArray>(n)
        val pdfSig = arrayOfNulls<PdfSig>(n)
        val textTodo = ArrayList<Int>()
        val pdfTodo = ArrayList<Int>()
        for (i in 0 until n) {
            if (!isUnit(i)) continue
            val ext = docs[i].ext
            if (ext in DocText.TEXT_TYPES) textTodo.add(i) else if (ext == "pdf") pdfTodo.add(i)
        }
        val contentTotal = textTodo.size + pdfTodo.size
        val contentDone = AtomicInteger(0)
        reporter.begin(ScanPhase.PERCEPTUAL, contentTotal, 0, null)
        val wantNear = settings.nearVersions
        StorageWalker.parallelFor(textTodo.size, TEXT_WORKERS, Dispatchers.IO) { k ->
            val i = textTodo[k]
            val d = docs[i]
            try {
                val ex = DocText.extract(d.file, d.ext)
                if (ex != null) {
                    val norm = DocText.normalise(ex.text)
                    if (norm.length >= MIN_TEXT_CHARS) {
                        if (ex.complete) textKey[i] = d.ext + ":" + DocText.sha256Hex(norm)
                        // NEAR only looks at files in no group, so EXACT members need no MinHash
                        if (wantNear && exactOf[i] < 0) minHash[i] = DocMinHash.signature(norm)
                    }
                }
            } finally {
                reporter.tick(contentDone.incrementAndGet())
            }
        }
        StorageWalker.checkpoint()
        // PdfRenderer is not thread-safe: all PDFs on one worker, one renderer at a time.
        withContext(Dispatchers.IO) {
            for (i in pdfTodo) {
                StorageWalker.checkpoint()
                pdfSig[i] = try {
                    pdfSignature(docs[i].file)
                } catch (e: Exception) {
                    null
                } catch (e: OutOfMemoryError) {
                    null
                }
                reporter.tick(contentDone.incrementAndGet())
            }
        }
        reporter.tick(contentTotal)
        StorageWalker.checkpoint()

        // ---- d. grouping
        reporter.begin(ScanPhase.GROUPING, 0, 0, null)

        // CONTENT, text: identical normalised text within one extension
        val byKey = HashMap<String, ArrayList<Int>>()
        for (i in 0 until n) {
            if (!isUnit(i)) continue
            val key = textKey[i] ?: continue
            byKey.getOrPut(key) { ArrayList(2) }.add(i)
        }
        for (lst in byKey.values) {
            if (lst.size < 2) continue
            raw.add(RawGroup(MatchKind.CONTENT, 100, expandUnits(lst)))
        }

        // pdf look-alikes: same page count, every rendered page within CONTENT_HAMMING
        val pdfUnits = ArrayList<Int>()
        // byte-identical PDFs stay EXACT (auto-selectable); only ungrouped PDFs are compared here
        for (i in 0 until n) if (pdfSig[i] != null && isUnit(i) && exactOf[i] < 0) pdfUnits.add(i)
        for (cluster in findPdfContentClusters(pdfUnits, pdfSig)) {
            // Rendered pages only look alike (template documents such as monthly statements can
            // match at this size), so these are reported as NEAR: shown, and not ticked beforehand.
            raw.add(RawGroup(MatchKind.NEAR, cluster.similarity, expandUnits(cluster.units)))
        }

        // EXACT groups that did not join a CONTENT group
        for (g in exact.indices) {
            if (!exactConsumed[g]) raw.add(RawGroup(MatchKind.EXACT, 100, exact[g]))
        }
        reporter.setGroups(raw.size, raw.sumOf { savableEstimate(docs, it.members) })
        StorageWalker.checkpoint()

        // NEAR
        if (wantNear) {
            raw.addAll(findNearGroups(docs, minHash, pdfSig, assigned))
            reporter.setGroups(raw.size, raw.sumOf { savableEstimate(docs, it.members) })
        }

        // ---- e. build, sort, ids
        val built = ArrayList<DuplicateGroup>(raw.size)
        for (r in raw) built.add(buildGroup(0L, r, docs))
        val sorted = built.sortedWith(
            compareByDescending<DuplicateGroup> { it.savableBytes }
                .thenBy { it.items.firstOrNull()?.image?.path ?: "" }
        )
        val out = ArrayList<DuplicateGroup>(sorted.size)
        for ((idx, g) in sorted.withIndex()) out.add(g.copy(id = groupIdBase + idx))
        var savable = 0L
        for (g in out) savable += g.savableBytes
        reporter.setGroups(out.size, savable)
        reporter.begin(ScanPhase.GROUPING, max(1, out.size), max(1, out.size), null)
        return out
    }

    private fun makeDoc(f: File, rel: String, rootPath: String): Doc? {
        val size = f.length()
        if (size <= 0L) return null
        val path = f.absolutePath
        val name = f.name
        val ext = StorageWalker.extensionOf(name)
        val lastModified = f.lastModified()
        val parent = f.parentFile
        val bucket = if (parent == null || parent.absolutePath == rootPath) "" else parent.name
        val image = MediaImage(
            id = syntheticId(path),
            uri = path,
            displayName = name,
            bucket = bucket,
            relativePath = rel,
            sizeBytes = size,
            width = 0,
            height = 0,
            dateTakenMs = 0L,
            dateModifiedSec = lastModified / 1000L,
            mime = StorageWalker.mimeFor(ext),
            category = Category.FILE,
            path = path,
        )
        return Doc(f, ext, size, lastModified, image)
    }

    // =====================================================================================
    // exact
    // =====================================================================================

    private suspend fun findExactGroups(docs: List<Doc>, reporter: StorageWalker.Progress): List<IntArray> {
        val n = docs.size
        val bySize = HashMap<Long, ArrayList<Int>>()
        for (i in 0 until n) bySize.getOrPut(docs[i].size) { ArrayList(2) }.add(i)
        val sizeGroups = ArrayList<ArrayList<Int>>()
        for (lst in bySize.values) if (lst.size >= 2) sizeGroups.add(lst)
        val partialTodo = ArrayList<Int>()
        for (g in sizeGroups) partialTodo.addAll(g)
        if (partialTodo.isEmpty()) return emptyList()

        val job = currentCoroutineContext()[Job]
        val cancelled: () -> Boolean = { job != null && !job.isActive }

        val partial = arrayOfNulls<String>(n)
        val done = AtomicInteger(0)
        reporter.begin(ScanPhase.HASHING, partialTodo.size, 0, null)
        StorageWalker.parallelFor(partialTodo.size, IO_WORKERS, Dispatchers.IO) { k ->
            val i = partialTodo[k]
            partial[i] = partialHash(docs[i].file, docs[i].size)
            reporter.tick(done.incrementAndGet())
        }
        StorageWalker.checkpoint()

        val buckets = ArrayList<ArrayList<Int>>()
        val fullTodo = ArrayList<Int>()
        for (g in sizeGroups) {
            val byPartial = HashMap<String, ArrayList<Int>>()
            for (i in g) {
                val p = partial[i] ?: continue
                byPartial.getOrPut(p) { ArrayList(2) }.add(i)
            }
            for (b in byPartial.values) {
                if (b.size < 2) continue
                buckets.add(b)
                fullTodo.addAll(b)
            }
        }
        if (fullTodo.isEmpty()) return emptyList()

        val full = arrayOfNulls<String>(n)
        val done2 = AtomicInteger(0)
        reporter.begin(ScanPhase.HASHING, fullTodo.size, 0, null)
        StorageWalker.parallelFor(fullTodo.size, IO_WORKERS, Dispatchers.IO) { k ->
            val i = fullTodo[k]
            full[i] = fullHash(docs[i].file, cancelled)
            reporter.tick(done2.incrementAndGet())
        }
        StorageWalker.checkpoint()

        val out = ArrayList<IntArray>()
        for (b in buckets) {
            val byFull = HashMap<String, ArrayList<Int>>()
            for (i in b) {
                val h = full[i] ?: continue
                byFull.getOrPut(h) { ArrayList(2) }.add(i)
            }
            for (g in byFull.values) if (g.size >= 2) out.add(g.toIntArray())
        }
        return out
    }

    // =====================================================================================
    // content (pdf) / near
    // =====================================================================================

    private class UnitCluster(val units: List<Int>, val similarity: Int)

    /**
     * Greedy centre clustering (no chaining) of PDF [units] with equal page count whose rendered
     * pages all match the cluster centre.
     */
    private suspend fun findPdfContentClusters(units: List<Int>, sigs: Array<PdfSig?>): List<UnitCluster> {
        val byCount = HashMap<Int, ArrayList<Int>>()
        for (i in units) {
            val s = sigs[i] ?: continue
            byCount.getOrPut(s.pageCount) { ArrayList(2) }.add(i)
        }
        val out = ArrayList<UnitCluster>()
        var ops = 0
        for (lst in byCount.values) {
            if (lst.size < 2) continue
            val used = BooleanArray(lst.size)
            for (a in lst.indices) {
                if (used[a]) continue
                val sa = sigs[lst[a]] ?: continue
                var members: ArrayList<Int>? = null
                var minSim = 100
                for (b in a + 1 until lst.size) {
                    if (used[b]) continue
                    val sb = sigs[lst[b]] ?: continue
                    if (++ops % 4096 == 0) StorageWalker.checkpoint()
                    val sim = pdfContentSimilarity(sa, sb)
                    if (sim < 0) continue
                    if (members == null) {
                        members = ArrayList(2)
                        members.add(lst[a])
                        used[a] = true
                    }
                    members.add(lst[b])
                    used[b] = true
                    minSim = min(minSim, sim)
                }
                if (members != null) out.add(UnitCluster(members, minSim))
            }
        }
        return out
    }

    /** -1 when not CONTENT-same, else similarity percent. */
    private fun pdfContentSimilarity(a: PdfSig, b: PdfSig): Int {
        if (a.pageCount != b.pageCount || a.dHash.size != b.dHash.size) return -1
        var worst = 0
        for (p in a.dHash.indices) {
            val dd = hamming(a.dHash[p], b.dHash[p])
            val dp = hamming(a.pHash[p], b.pHash[p])
            if (dd > CONTENT_HAMMING || dp > CONTENT_HAMMING) return -1
            worst = max(worst, max(dd, dp))
        }
        return ((1.0 - worst / 64.0) * 100.0).roundToInt().coerceIn(0, 100)
    }

    /** -1 when not NEAR, else similarity percent (mean over compared pages). */
    private fun pdfNearSimilarity(a: PdfSig, b: PdfSig): Int {
        val pa = a.pageCount
        val pb = b.pageCount
        if (abs(pa - pb) * 5 > max(pa, pb)) return -1 // page count within +-20%
        val pages = min(a.dHash.size, b.dHash.size)
        if (pages <= 0) return -1
        var matched = 0
        var simSum = 0.0
        for (p in 0 until pages) {
            val d = hamming(a.dHash[p], b.dHash[p])
            if (d <= NEAR_HAMMING) matched++
            simSum += 1.0 - d / 64.0
        }
        if (matched * 100 < pages * NEAR_PAGE_PERCENT) return -1
        return (simSum / pages * 100.0).roundToInt().coerceIn(0, 99)
    }

    private suspend fun findNearGroups(
        docs: List<Doc>,
        minHash: Array<LongArray?>,
        pdfSig: Array<PdfSig?>,
        assigned: BooleanArray,
    ): List<RawGroup> {
        val n = docs.size
        val uf = UnionFind(n)
        val edgeA = ArrayList<Int>()
        val edgeSim = ArrayList<Int>()
        var ops = 0

        // text: MinHash LSH per extension family
        val byFamily = HashMap<String, ArrayList<Int>>()
        for (i in 0 until n) {
            if (assigned[i] || minHash[i] == null) continue
            byFamily.getOrPut(docs[i].ext) { ArrayList() }.add(i)
        }
        for (family in byFamily.values) {
            if (family.size < 2) continue
            for (band in 0 until DocMinHash.BANDS) {
                val buckets = HashMap<Long, ArrayList<Int>>()
                for (i in family) {
                    val sig = minHash[i] ?: continue
                    buckets.getOrPut(DocMinHash.bandKey(sig, band)) { ArrayList(2) }.add(i)
                }
                for (bucket in buckets.values) {
                    if (bucket.size < 2) continue
                    val m = min(bucket.size, MAX_LSH_BUCKET)
                    for (x in 0 until m) {
                        val ia = bucket[x]
                        val sa = minHash[ia] ?: continue
                        for (y in x + 1 until m) {
                            val ib = bucket[y]
                            if (++ops % 4096 == 0) StorageWalker.checkpoint()
                            if (uf.find(ia) == uf.find(ib)) continue
                            val sb = minHash[ib] ?: continue
                            val j = DocMinHash.jaccard(sa, sb)
                            if (j >= NEAR_JACCARD && uf.union(ia, ib)) {
                                edgeA.add(ia)
                                edgeSim.add((j * 100.0).roundToInt())
                            }
                        }
                    }
                }
            }
        }

        // pdf: page count +-20% and >= 60% of the first pages similar
        val pdfs = ArrayList<Int>()
        for (i in 0 until n) if (!assigned[i] && pdfSig[i] != null) pdfs.add(i)
        pdfs.sortBy { pdfSig[it]?.pageCount ?: 0 }
        for (x in pdfs.indices) {
            val ia = pdfs[x]
            val sa = pdfSig[ia] ?: continue
            var y = x + 1
            while (y < pdfs.size) {
                val ib = pdfs[y]
                y++
                val sb = pdfSig[ib] ?: continue
                if ((sb.pageCount - sa.pageCount) * 5 > sb.pageCount) break // sorted: none further
                if (++ops % 4096 == 0) StorageWalker.checkpoint()
                if (uf.find(ia) == uf.find(ib)) continue
                val sim = pdfNearSimilarity(sa, sb)
                if (sim >= 0 && uf.union(ia, ib)) {
                    edgeA.add(ia)
                    edgeSim.add(sim)
                }
            }
        }

        if (edgeA.isEmpty()) return emptyList()
        val minSimByRoot = HashMap<Int, Int>()
        for (e in edgeA.indices) {
            val r = uf.find(edgeA[e])
            val s = edgeSim[e]
            val cur = minSimByRoot[r]
            if (cur == null || s < cur) minSimByRoot[r] = s
        }
        val members = HashMap<Int, ArrayList<Int>>()
        for (i in 0 until n) {
            if (assigned[i]) continue
            if (minHash[i] == null && pdfSig[i] == null) continue
            val r = uf.find(i)
            if (!minSimByRoot.containsKey(r)) continue
            members.getOrPut(r) { ArrayList(2) }.add(i)
        }
        val out = ArrayList<RawGroup>()
        for ((r, lst) in members) {
            if (lst.size < 2) continue
            val sim = (minSimByRoot[r] ?: 80).coerceIn(0, 99)
            out.add(RawGroup(MatchKind.NEAR, sim, lst.toIntArray()))
            for (m in lst) assigned[m] = true
        }
        return out
    }

    // =====================================================================================
    // pdf rendering
    // =====================================================================================

    private fun pdfSignature(file: File): PdfSig? {
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd = fd
            val r = PdfRenderer(fd)
            renderer = r
            val count = r.pageCount
            if (count <= 0) return null
            val pages = min(PDF_PAGES, count)
            val d = LongArray(pages)
            val p = LongArray(pages)
            var nonBlank = 0
            for (i in 0 until pages) {
                val luma = renderPageLuma(r, i) ?: return null
                val w = luma.width
                val h = luma.height
                val sig = PerceptualHash.fromGray(luma.pixels, w, h)
                d[i] = sig.dHash
                p[i] = sig.pHash
                if (!isBlank(luma.pixels, w * h)) nonBlank++
            }
            if (nonBlank == 0) return null
            return PdfSig(count, d, p)
        } catch (e: Exception) {
            return null
        } catch (e: OutOfMemoryError) {
            return null
        } finally {
            try {
                renderer?.close()
            } catch (e: Exception) {
                // ignore
            }
            try {
                pfd?.close() // idempotent; PdfRenderer.close() normally closed it already
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    /** Luma pixels (0..255) of one rendered page. */
    private class PageLuma(val pixels: IntArray, val width: Int, val height: Int)

    private fun renderPageLuma(renderer: PdfRenderer, index: Int): PageLuma? {
        val page = renderer.openPage(index)
        var bmp: Bitmap? = null
        try {
            val pw = page.width
            val ph = page.height
            if (pw <= 0 || ph <= 0) return null
            val longSide = max(pw, ph).toDouble()
            val shortSide = min(pw, ph).toDouble()
            var scale = PDF_RENDER_SIDE / longSide
            if (shortSide * scale < PDF_MIN_SHORT_SIDE) scale = PDF_MIN_SHORT_SIDE / shortSide
            if (longSide * scale > PDF_MAX_LONG_SIDE) scale = PDF_MAX_LONG_SIDE / longSide
            val bw = max(1, (pw * scale).roundToInt())
            val bh = max(1, (ph * scale).roundToInt())
            val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            bmp = b
            b.eraseColor(Color.WHITE)
            page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            val px = IntArray(bw * bh)
            b.getPixels(px, 0, bw, 0, 0, bw, bh)
            for (i in px.indices) {
                val c = px[i]
                px[i] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
            }
            return PageLuma(px, bw, bh)
        } finally {
            try {
                page.close()
            } catch (e: Exception) {
                // ignore
            }
            bmp?.recycle()
        }
    }

    private fun isBlank(luma: IntArray, count: Int): Boolean {
        if (count <= 0) return true
        var sum = 0.0
        var sumSq = 0.0
        for (i in 0 until count) {
            val v = luma[i].toDouble()
            sum += v
            sumSq += v * v
        }
        val mean = sum / count
        val variance = sumSq / count - mean * mean
        return variance <= 0.0 || sqrt(variance) < BLANK_STDDEV
    }

    // =====================================================================================
    // groups / keep selection
    // =====================================================================================

    private fun savableEstimate(docs: List<Doc>, members: IntArray): Long {
        var sum = 0L
        var biggest = 0L
        for (m in members) {
            val s = docs[m].size
            sum += s
            biggest = max(biggest, s)
        }
        return sum - biggest
    }

    private fun buildGroup(id: Long, r: RawGroup, docs: List<Doc>): DuplicateGroup {
        val ordered = r.members.map { docs[it] }.sortedWith(KEEP_ORDER)
        val items = ArrayList<GroupItem>(ordered.size)
        for ((pos, d) in ordered.withIndex()) {
            items.add(GroupItem(image = d.image, recommendedKeep = pos == 0, sharpness = 0f))
        }
        return DuplicateGroup(
            id = id,
            kind = r.kind,
            similarityPercent = r.similarity.coerceIn(0, 100),
            items = items,
            category = Category.FILE,
        )
    }

    private val CHAT_HINTS = listOf("telegram", "whatsapp", "messenger")
    private val COPY_PAREN = Regex("""\(\d+\)""")
    private val COPY_WORD = Regex("""(^|[^a-z])copy([^a-z]|$)""")

    /** Under Download/ (top level) or a chat-app folder. */
    private fun isDownloadOrChat(rel: String?): Boolean {
        if (rel.isNullOrEmpty()) return false
        val segs = rel.lowercase(Locale.ROOT).split('/').filter { it.isNotEmpty() }
        if (segs.isEmpty()) return false
        if (segs[0] == "download" || segs[0] == "downloads") return true
        for (s in segs) {
            if (s == "line" || s.startsWith("line ")) return true
            for (h in CHAT_HINTS) if (s.contains(h)) return true
        }
        return false
    }

    private fun hasCopyMarker(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        val base = (if (dot > 0) name.substring(0, dot) else name).lowercase(Locale.ROOT)
        return COPY_PAREN.containsMatchIn(base) || COPY_WORD.containsMatchIn(base) || base.contains("สำเนา")
    }

    /**
     * Keep order: not under Download/ or a chat folder, then names without copy markers,
     * then shortest name, then newest, then path (stable).
     */
    private val KEEP_ORDER: Comparator<Doc> = Comparator { a, b ->
        val da = if (isDownloadOrChat(a.image.relativePath)) 1 else 0
        val db = if (isDownloadOrChat(b.image.relativePath)) 1 else 0
        if (da != db) return@Comparator da - db
        val ca = if (hasCopyMarker(a.image.displayName)) 1 else 0
        val cb = if (hasCopyMarker(b.image.displayName)) 1 else 0
        if (ca != cb) return@Comparator ca - cb
        val la = a.image.displayName.length
        val lb = b.image.displayName.length
        if (la != lb) return@Comparator la - lb
        if (a.lastModified != b.lastModified) return@Comparator if (a.lastModified > b.lastModified) -1 else 1
        a.file.absolutePath.compareTo(b.file.absolutePath)
    }

    // =====================================================================================
    // file hashing (java.io.File equivalents of FileHasher)
    // =====================================================================================

    /** SHA-1 over (size as 8 bytes big-endian) + first 64 KB + last 64 KB. Null on error. */
    private fun partialHash(file: File, size: Long): String? {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val md = MessageDigest.getInstance("SHA-1")
                val sizeArr = ByteArray(8)
                for (i in 0 until 8) sizeArr[i] = (size ushr (56 - 8 * i)).toByte()
                md.update(sizeArr)
                val buf = ByteArray(CHUNK)
                val headLen = min(size, CHUNK.toLong()).toInt()
                raf.readFully(buf, 0, headLen)
                md.update(buf, 0, headLen)
                if (size > CHUNK.toLong()) {
                    val tailStart = max(CHUNK.toLong(), size - CHUNK.toLong())
                    val tailLen = (size - tailStart).toInt()
                    if (tailLen > 0) {
                        raf.seek(tailStart)
                        raf.readFully(buf, 0, tailLen)
                        md.update(buf, 0, tailLen)
                    }
                }
                FileHasher.toHex(md.digest())
            }
        } catch (e: Exception) {
            null
        }
    }

    /** SHA-256 over the whole file. Null on error or when [isCancelled] turns true. */
    private fun fullHash(file: File, isCancelled: () -> Boolean): String? {
        return try {
            FileInputStream(file).use { input ->
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(CHUNK)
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
                if (cancelled) null else FileHasher.toHex(md.digest())
            }
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private const val CHUNK = 64 * 1024
        private const val IO_WORKERS = 4
        private const val TEXT_WORKERS = 2

        /** Normalised texts shorter than this carry too little information. */
        const val MIN_TEXT_CHARS = 20

        const val PDF_PAGES = 3
        private const val PDF_RENDER_SIDE = 96.0
        private const val PDF_MIN_SHORT_SIDE = 16.0
        private const val PDF_MAX_LONG_SIDE = 512.0
        private const val BLANK_STDDEV = 2.0

        /** CONTENT: every rendered page within this dHash AND pHash distance. */
        const val CONTENT_HAMMING = 4

        /** NEAR (pdf): a page "matches" within this dHash distance. */
        const val NEAR_HAMMING = 6
        const val NEAR_PAGE_PERCENT = 60

        /** NEAR (text): estimated Jaccard of word / char shingles. */
        const val NEAR_JACCARD = 0.80
        private const val MAX_LSH_BUCKET = 1000
    }
}
