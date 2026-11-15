package com.meclean.app.scan

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import com.meclean.app.model.Category
import com.meclean.app.model.CategoryScanner
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.GroupItem
import com.meclean.app.model.MatchKind
import com.meclean.app.model.MediaImage
import com.meclean.app.model.ScanPause
import com.meclean.app.model.ScanPhase
import com.meclean.app.model.ScanProgress
import com.meclean.app.model.ScanSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Duplicate / similar video scan (picture only, no audio).
 *
 * READING_METADATA (MediaStore.Video) -> HASHING (size -> partial SHA-1 -> full SHA-256, EXACT
 * groups) -> PERCEPTUAL (5 frames at 10/30/50/70/90 % of the duration, dHash + pHash per frame,
 * near-black frames ignored; candidates only between videos of similar duration via a sorted
 * sweep) -> GROUPING (union-find, then every member is re-checked against the chosen keep item).
 *
 * Byte-identical videos are analysed once (one "unit" per exact group). If a unit matches other
 * videos perceptually, the whole exact group joins that SIMILAR group. Every video is in at most
 * one group. Per-video work is cached in [VideoCache].
 */
class VideoEngine(private val context: Context) : CategoryScanner {

    override val category: Category = Category.VIDEO

    override suspend fun scan(
        settings: ScanSettings,
        groupIdBase: Long,
        onProgress: (ScanProgress) -> Unit,
    ): List<DuplicateGroup> = withContext(Dispatchers.Default) {
        val reporter = Reporter(onProgress)
        val cache = VideoCache(context.applicationContext)
        try {
            runPipeline(cache, settings, groupIdBase, reporter)
        } finally {
            try {
                cache.close() // flushes queued rows so partial work survives cancellation
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    // =====================================================================================
    // pipeline
    // =====================================================================================

    private suspend fun runPipeline(
        cache: VideoCache,
        settings: ScanSettings,
        groupIdBase: Long,
        reporter: Reporter,
    ): List<DuplicateGroup> {
        val appContext = context.applicationContext
        val resolver = appContext.contentResolver
        val threshold = settings.similarityPercent.coerceIn(50, 100)

        // ---- a. metadata
        reporter.begin(ScanPhase.READING_METADATA, 0, 0)
        val videos = withContext(Dispatchers.IO) { queryVideos(appContext, settings.excludedBuckets) }
        val n = videos.size
        reporter.begin(ScanPhase.READING_METADATA, n, n)
        checkActive()
        val entries: Map<Long, VideoCache.Entry> = withContext(Dispatchers.IO) { cache.loadAll(videos) }
        checkActive()

        // ---- b. exact
        val exactGroups = findExactGroups(videos, entries, cache, resolver, reporter)
        reporter.setGroups(exactGroups.size, exactGroups.sumOf { savableEstimate(videos, it) })
        checkActive()

        // units: one per exact group, one per remaining video
        val units = ArrayList<IntArray>(n)
        val inExact = BooleanArray(n)
        for (g in exactGroups) {
            units.add(g)
            for (m in g) inExact[m] = true
        }
        val exactUnitCount = units.size
        for (i in 0 until n) if (!inExact[i]) units.add(intArrayOf(i))

        // ---- c. perceptual
        val sigs = arrayOfNulls<VideoSignature>(units.size)
        computeSignatures(videos, units, entries, cache, sigs, reporter)
        withContext(Dispatchers.IO) { cache.flush() }
        checkActive()

        val comparator = keepComparator(settings.keepRules, videos)
        val consumed = BooleanArray(units.size)
        val raw = ArrayList<RawGroup>()
        raw.addAll(findSimilarGroups(videos, units, sigs, threshold, comparator, consumed, reporter))
        for (u in 0 until exactUnitCount) {
            if (consumed[u]) continue
            val members = units[u]
            raw.add(RawGroup(MatchKind.EXACT, 100, members, bestMember(members, comparator)))
        }
        reporter.setGroups(raw.size, raw.sumOf { savableEstimate(videos, it.members) })
        checkActive()

        // ---- d. grouping / keep selection
        reporter.begin(ScanPhase.GROUPING, raw.size, 0)
        val built = ArrayList<DuplicateGroup>(raw.size)
        for ((idx, r) in raw.withIndex()) {
            built.add(buildGroup(r, videos, comparator))
            if ((idx and 63) == 0) {
                checkActive()
                reporter.tick(idx)
            }
        }
        val sorted = built.sortedWith(
            compareByDescending<DuplicateGroup> { it.savableBytes }
                .thenBy { g -> g.items.minOfOrNull { it.image.id } ?: 0L }
        )
        val groups = ArrayList<DuplicateGroup>(sorted.size)
        for ((idx, g) in sorted.withIndex()) groups.add(g.copy(id = groupIdBase + idx))
        var savable = 0L
        for (g in groups) savable += g.savableBytes
        reporter.begin(ScanPhase.GROUPING, raw.size, raw.size)
        reporter.setGroups(groups.size, savable)

        // ---- e. cache housekeeping
        withContext(Dispatchers.IO) {
            val allIds = queryAllVideoIds(appContext)
            if (allIds != null) cache.pruneMissing(allIds)
        }
        return groups
    }

    // =====================================================================================
    // a. metadata
    // =====================================================================================

    /**
     * Videos whose bucket is not in [excludedBuckets] (ScanSettings.includedBuckets lists image
     * folders only and is ignored here). Rows with size <= 0 are skipped. Never throws.
     */
    private fun queryVideos(appContext: Context, excludedBuckets: Set<String>): List<MediaImage> {
        val resolver = appContext.contentResolver
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val projection = arrayOf(
            COL_ID,
            COL_DISPLAY_NAME,
            COL_BUCKET,
            COL_SIZE,
            COL_WIDTH,
            COL_HEIGHT,
            COL_DURATION,
            COL_DATE_TAKEN,
            COL_DATE_MODIFIED,
            COL_MIME,
            if (hasRelativePath) COL_RELATIVE_PATH else COL_DATA,
        )
        val out = ArrayList<MediaImage>()
        try {
            resolver.query(collection, projection, null, null, "$COL_ID ASC")?.use { c ->
                val iId = c.getColumnIndexOrThrow(COL_ID)
                val iName = c.getColumnIndexOrThrow(COL_DISPLAY_NAME)
                val iBucket = c.getColumnIndexOrThrow(COL_BUCKET)
                val iSize = c.getColumnIndexOrThrow(COL_SIZE)
                val iWidth = c.getColumnIndexOrThrow(COL_WIDTH)
                val iHeight = c.getColumnIndexOrThrow(COL_HEIGHT)
                val iDuration = c.getColumnIndexOrThrow(COL_DURATION)
                val iTaken = c.getColumnIndexOrThrow(COL_DATE_TAKEN)
                val iModified = c.getColumnIndexOrThrow(COL_DATE_MODIFIED)
                val iMime = c.getColumnIndexOrThrow(COL_MIME)
                val iPath = c.getColumnIndexOrThrow(if (hasRelativePath) COL_RELATIVE_PATH else COL_DATA)

                while (c.moveToNext()) {
                    try {
                        val bucket = if (c.isNull(iBucket)) {
                            MediaStoreReader.UNKNOWN_BUCKET
                        } else {
                            c.getString(iBucket) ?: MediaStoreReader.UNKNOWN_BUCKET
                        }
                        if (bucket in excludedBuckets) continue
                        val size = if (c.isNull(iSize)) 0L else c.getLong(iSize)
                        if (size <= 0L) continue
                        val id = c.getLong(iId)
                        val name = if (c.isNull(iName)) "" else (c.getString(iName) ?: "")
                        val width = if (c.isNull(iWidth)) 0 else c.getInt(iWidth).coerceAtLeast(0)
                        val height = if (c.isNull(iHeight)) 0 else c.getInt(iHeight).coerceAtLeast(0)
                        val duration = if (c.isNull(iDuration)) 0L else c.getLong(iDuration).coerceAtLeast(0L)
                        val modified = if (c.isNull(iModified)) 0L else c.getLong(iModified).coerceAtLeast(0L)
                        var taken = if (c.isNull(iTaken)) 0L else c.getLong(iTaken)
                        if (taken <= 0L) taken = modified * 1000L
                        val mime = if (c.isNull(iMime)) "" else (c.getString(iMime) ?: "")
                        val pathValue: String? = if (c.isNull(iPath)) null else c.getString(iPath)
                        val rel = if (hasRelativePath) pathValue else relativePathFromData(pathValue)
                        out.add(
                            MediaImage(
                                id = id,
                                uri = ContentUris.withAppendedId(collection, id).toString(),
                                displayName = name,
                                bucket = bucket,
                                relativePath = rel,
                                sizeBytes = size,
                                width = width,
                                height = height,
                                dateTakenMs = taken,
                                dateModifiedSec = modified,
                                mime = mime,
                                category = Category.VIDEO,
                                durationMs = duration,
                            )
                        )
                    } catch (e: Exception) {
                        // skip this row
                    }
                }
            }
        } catch (e: SecurityException) {
            // permission missing: return what we have
        } catch (e: Exception) {
            // provider failure: return what we have
        }
        return out
    }

    /** Every video id in MediaStore (all buckets), or null if the query failed. */
    private fun queryAllVideoIds(appContext: Context): Set<Long>? {
        return try {
            val cursor = appContext.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(COL_ID),
                null,
                null,
                null,
            ) ?: return null
            cursor.use { c ->
                val ids = HashSet<Long>(max(16, c.count * 2))
                val iId = c.getColumnIndexOrThrow(COL_ID)
                while (c.moveToNext()) ids.add(c.getLong(iId))
                ids
            }
        } catch (e: Exception) {
            null
        }
    }

    /** "/storage/emulated/0/DCIM/Camera/a.mp4" -> "DCIM/Camera/". Null if unknown. */
    @Suppress("DEPRECATION")
    private fun relativePathFromData(data: String?): String? {
        if (data.isNullOrEmpty()) return null
        val parent = data.substringBeforeLast('/', "")
        if (parent.isEmpty()) return null
        val root: String? = try {
            Environment.getExternalStorageDirectory()?.absolutePath
        } catch (e: Exception) {
            null
        }
        val rel: String = if (root != null && parent == root) {
            ""
        } else if (root != null && parent.startsWith("$root/")) {
            parent.substring(root.length + 1)
        } else {
            val m = STORAGE_ROOT.find(parent) ?: return null
            parent.substring(m.range.last + 1)
        }
        val trimmed = rel.trim('/')
        return if (trimmed.isEmpty()) "" else "$trimmed/"
    }

    // =====================================================================================
    // b. exact
    // =====================================================================================

    private suspend fun findExactGroups(
        videos: List<MediaImage>,
        entries: Map<Long, VideoCache.Entry>,
        cache: VideoCache,
        resolver: ContentResolver,
        reporter: Reporter,
    ): List<IntArray> {
        val n = videos.size
        val bySize = HashMap<Long, IntList>()
        for (i in 0 until n) {
            val s = videos[i].sizeBytes
            if (s <= 0L) continue
            bySize.getOrPut(s) { IntList(2) }.add(i)
        }
        val sizeGroups = ArrayList<IntList>()
        for (lst in bySize.values) if (lst.size >= 2) sizeGroups.add(lst)
        val partialTodo = IntList()
        for (g in sizeGroups) partialTodo.addAll(g)

        val done = AtomicInteger(0)
        reporter.begin(ScanPhase.HASHING, partialTodo.size, 0)
        val partial = arrayOfNulls<String>(n)
        parallelFor(partialTodo.size, HASH_WORKERS, Dispatchers.IO) { k, _ ->
            val i = partialTodo[k]
            val v = videos[i]
            val cached = entries[v.id]?.partialHash
            if (cached != null) {
                partial[i] = cached
            } else {
                val h = FileHasher.partialHash(resolver, Uri.parse(v.uri), v.sizeBytes)
                if (h != null) {
                    partial[i] = h
                    cache.put(v, partialHash = h)
                }
            }
            reporter.tick(done.incrementAndGet())
        }
        checkActive()

        val partialBuckets = ArrayList<IntList>()
        val fullTodo = IntList()
        for (g in sizeGroups) {
            val byPartial = HashMap<String, IntList>()
            for (t in 0 until g.size) {
                val i = g[t]
                val p = partial[i] ?: continue
                byPartial.getOrPut(p) { IntList(2) }.add(i)
            }
            for (lst in byPartial.values) {
                if (lst.size >= 2) {
                    partialBuckets.add(lst)
                    fullTodo.addAll(lst)
                }
            }
        }

        reporter.begin(ScanPhase.HASHING, partialTodo.size + fullTodo.size, done.get())
        val full = arrayOfNulls<String>(n)
        parallelFor(fullTodo.size, HASH_WORKERS, Dispatchers.IO) { k, cancelled ->
            val i = fullTodo[k]
            val v = videos[i]
            val cached = entries[v.id]?.fullHash
            if (cached != null) {
                full[i] = cached
            } else {
                val h = FileHasher.fullHash(resolver, Uri.parse(v.uri), cancelled)
                if (h != null) {
                    full[i] = h
                    cache.put(v, fullHash = h)
                }
            }
            reporter.tick(done.incrementAndGet())
        }
        checkActive()

        val groups = ArrayList<IntArray>()
        for (lst in partialBuckets) {
            val byFull = HashMap<String, IntList>()
            for (t in 0 until lst.size) {
                val i = lst[t]
                val f = full[i] ?: continue
                byFull.getOrPut(f) { IntList(2) }.add(i)
            }
            for (v in byFull.values) if (v.size >= 2) groups.add(v.toArray())
        }
        return groups
    }

    // =====================================================================================
    // c. perceptual
    // =====================================================================================

    private suspend fun computeSignatures(
        videos: List<MediaImage>,
        units: List<IntArray>,
        entries: Map<Long, VideoCache.Entry>,
        cache: VideoCache,
        sigs: Array<VideoSignature?>,
        reporter: Reporter,
    ) {
        val todo = IntList()
        for (u in units.indices) {
            var found: VideoSignature? = null
            var failed = false
            for (m in units[u]) {
                val e = entries[videos[m].id] ?: continue
                val s = e.signature
                if (s != null) {
                    found = s
                    break
                }
                if (e.signatureFailed) failed = true
            }
            if (found != null) {
                sigs[u] = found
            } else if (!failed) {
                todo.add(u)
            }
        }

        val total = units.size
        val done = AtomicInteger(max(0, total - todo.size))
        reporter.begin(ScanPhase.PERCEPTUAL, total, done.get())
        parallelFor(todo.size, FRAME_WORKERS, Dispatchers.IO) { k, cancelled ->
            val u = todo[k]
            val members = units[u]
            if (members.isNotEmpty()) {
                val v = videos[members[0]]
                val r = extractSignature(v, cancelled)
                val s = r.signature
                if (s != null) {
                    sigs[u] = s
                    if (r.cacheable) cache.put(v, signature = s)
                } else if (r.cacheable) {
                    cache.put(v, signatureFailed = true)
                }
            }
            reporter.tick(done.incrementAndGet())
        }
        checkActive()
        reporter.tick(total)
    }

    private class Extracted(val signature: VideoSignature?, val cacheable: Boolean)

    /** Grabs the 5 frames of [video]. Never throws. */
    private fun extractSignature(video: MediaImage, cancelled: () -> Boolean): Extracted {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context.applicationContext, Uri.parse(video.uri))
            var duration = video.durationMs
            if (duration <= 0L) {
                val meta: String? = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                duration = meta?.trim()?.toLongOrNull() ?: 0L
            }
            if (duration <= 0L) return Extracted(null, true)

            val frames = VideoSignature.FRAMES
            val d = LongArray(frames)
            val p = LongArray(frames)
            val l = FloatArray(frames) { VideoSignature.UNKNOWN_LUMA }
            var transientFailure = false
            for (k in 0 until frames) {
                if (cancelled()) return Extracted(null, false)
                try {
                    val timeUs = duration * 1000L * VideoSignature.FRAME_PERCENTS[k] / 100L
                    val sig = frameSignature(retriever, timeUs)
                    if (sig != null) {
                        d[k] = sig.dHash
                        p[k] = sig.pHash
                        l[k] = sig.meanLuma
                    }
                } catch (e: OutOfMemoryError) {
                    transientFailure = true
                } catch (e: Exception) {
                    // this frame stays unknown
                }
            }
            return Extracted(VideoSignature(duration, d, p, l), !transientFailure)
        } catch (e: OutOfMemoryError) {
            return Extracted(null, false)
        } catch (e: Exception) {
            return Extracted(null, true)
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    /** One frame near [timeUs] as an orientation-0 perceptual signature. Bitmaps are always recycled. */
    private fun frameSignature(retriever: MediaMetadataRetriever, timeUs: Long): ImageSignature? {
        var frame: Bitmap? = null
        var work: Bitmap? = null
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                frame = retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    FRAME_SIDE,
                    FRAME_SIDE,
                )
            }
            if (frame == null) {
                frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
            val src: Bitmap = frame ?: return null
            var bmp: Bitmap = src
            if (bmp.config == Bitmap.Config.HARDWARE) {
                val copy: Bitmap = bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                work = copy
                bmp = copy
            }
            val w0 = bmp.width
            val h0 = bmp.height
            if (w0 <= 0 || h0 <= 0) return null
            val longSide = max(w0, h0)
            if (longSide > FRAME_SIDE) {
                val nw = max(1, (w0.toLong() * FRAME_SIDE / longSide).toInt())
                val nh = max(1, (h0.toLong() * FRAME_SIDE / longSide).toInt())
                val scaled: Bitmap = Bitmap.createScaledBitmap(bmp, nw, nh, true)
                if (scaled !== bmp) {
                    val previous = work
                    work = scaled
                    bmp = scaled
                    if (previous != null && previous !== src) previous.recycle()
                }
            }
            val w = bmp.width
            val h = bmp.height
            if (w < MIN_FRAME_SIDE || h < MIN_FRAME_SIDE) return null
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            for (i in px.indices) {
                val c = px[i]
                px[i] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
            }
            return PerceptualHash.fromGray(px, w, h)
        } finally {
            val wk = work
            if (wk != null && wk !== frame) wk.recycle()
            frame?.recycle()
        }
    }

    /**
     * Candidate pairs only between videos whose durations differ by at most
     * max(1 s, 2 % of the longer one) (sorted sweep). Matches are unioned; each component is then
     * split around its best "keep" unit: members below the threshold against the keep unit are
     * dropped from that group and re-clustered among themselves (iteratively).
     */
    private suspend fun findSimilarGroups(
        videos: List<MediaImage>,
        units: List<IntArray>,
        sigs: Array<VideoSignature?>,
        threshold: Int,
        comparator: Comparator<Int>,
        consumed: BooleanArray,
        reporter: Reporter,
    ): List<RawGroup> {
        val candidates = ArrayList<Pair<Int, VideoSignature>>()
        for (u in units.indices) {
            val s = sigs[u] ?: continue
            if (s.durationMs <= 0L) continue
            if (s.usableFrames() < MIN_COMPARABLE_FRAMES) continue
            candidates.add(Pair(u, s))
        }
        val p = candidates.size
        if (p < 2) return emptyList()
        candidates.sortWith(compareBy<Pair<Int, VideoSignature>> { it.second.durationMs }.thenBy { it.first })
        val orderUnits = IntArray(p) { candidates[it].first }
        val orderSigs: Array<VideoSignature> = Array(p) { candidates[it].second }

        reporter.begin(ScanPhase.PERCEPTUAL, p, 0)
        val uf = UnionFind(p)
        var ops = 0
        for (a in 0 until p) {
            if ((a and 31) == 0) {
                checkActive()
                ScanPause.await()
                reporter.tick(a)
            }
            val sa = orderSigs[a]
            val da = sa.durationMs
            var b = a + 1
            while (b < p) {
                val sb = orderSigs[b]
                val db = sb.durationMs
                if (db - da > durationTolerance(db)) break
                if (!uf.connected(a, b)) {
                    val s = similarity(sa, sb)
                    if (s >= 0.0 && s * 100.0 >= threshold - EPS) uf.union(a, b)
                }
                b++
                ops++
                if ((ops and 0x3FFF) == 0) checkActive()
            }
        }
        reporter.tick(p)
        checkActive()

        val components = HashMap<Int, IntList>()
        for (t in 0 until p) components.getOrPut(uf.find(t)) { IntList(2) }.add(t)

        val bestOfUnit = IntArray(units.size) { -1 }
        fun best(u: Int): Int {
            if (bestOfUnit[u] < 0) bestOfUnit[u] = bestMember(units[u], comparator)
            return bestOfUnit[u]
        }

        val out = ArrayList<RawGroup>()
        for (comp in components.values) {
            if (comp.size < 2) continue
            checkActive()
            var remaining: MutableList<Int> = ArrayList<Int>(comp.size).also { l ->
                for (t in 0 until comp.size) l.add(comp[t])
            }
            while (remaining.size >= 2) {
                // keep position = the one whose best member ranks first
                var keepPos = remaining[0]
                for (pos in remaining) {
                    if (comparator.compare(best(orderUnits[pos]), best(orderUnits[keepPos])) < 0) keepPos = pos
                }
                val keepSig = orderSigs[keepPos]
                val matched = ArrayList<Int>()
                val rest = ArrayList<Int>()
                var minSim = 1.0
                for (pos in remaining) {
                    if (pos == keepPos) continue
                    val s = similarity(keepSig, orderSigs[pos])
                    if (s >= 0.0 && s * 100.0 >= threshold - EPS) {
                        matched.add(pos)
                        if (s < minSim) minSim = s
                    } else {
                        rest.add(pos)
                    }
                }
                if (matched.isNotEmpty()) {
                    val memberList = IntList()
                    val keepUnit = orderUnits[keepPos]
                    consumed[keepUnit] = true
                    for (m in units[keepUnit]) memberList.add(m)
                    for (pos in matched) {
                        val u = orderUnits[pos]
                        consumed[u] = true
                        for (m in units[u]) memberList.add(m)
                    }
                    val percent = (minSim * 100.0).roundToInt().coerceIn(0, 100)
                    out.add(RawGroup(MatchKind.SIMILAR, percent, memberList.toArray(), best(keepUnit)))
                }
                remaining = rest
            }
        }
        return out
    }

    /**
     * Mean over comparable frame pairs of (1 - hamming / 64), per frame the better of dHash and
     * pHash. -1 when fewer than [MIN_COMPARABLE_FRAMES] frames are comparable.
     */
    private fun similarity(a: VideoSignature, b: VideoSignature): Double {
        var count = 0
        var sum = 0.0
        val frames = min(VideoSignature.FRAMES, min(a.luma.size, b.luma.size))
        for (k in 0 until frames) {
            if (!a.isUsable(k) || !b.isUsable(k)) continue
            val dd = hamming(a.dHash[k], b.dHash[k])
            val dp = hamming(a.pHash[k], b.pHash[k])
            sum += 1.0 - min(dd, dp) / 64.0
            count++
        }
        return if (count >= MIN_COMPARABLE_FRAMES) sum / count else -1.0
    }

    private fun durationTolerance(longerMs: Long): Long = max(MIN_DURATION_TOLERANCE_MS, longerMs * 2L / 100L)

    // =====================================================================================
    // d. grouping
    // =====================================================================================

    private fun buildGroup(r: RawGroup, videos: List<MediaImage>, comparator: Comparator<Int>): DuplicateGroup {
        val ordered = r.members.sortedWith(comparator)
        val keep = if (r.keep in r.members) r.keep else ordered.first()
        val items = ArrayList<GroupItem>(ordered.size)
        items.add(GroupItem(image = videos[keep], recommendedKeep = true, sharpness = 0f))
        for (idx in ordered) {
            if (idx == keep) continue
            items.add(GroupItem(image = videos[idx], recommendedKeep = false, sharpness = 0f))
        }
        return DuplicateGroup(
            id = 0L, // replaced by groupIdBase + index
            kind = r.kind,
            similarityPercent = r.similarity.coerceIn(0, 100),
            items = items,
            category = Category.VIDEO,
        )
    }

    /**
     * "Better to keep" first. User rules lexicographically (RESOLUTION and SHARPEST both mean
     * width*height then file size; NEWEST / OLDEST by date taken, falling back to date modified),
     * then larger file, then smaller MediaStore id.
     */
    private fun keepComparator(rules: List<String>, videos: List<MediaImage>): Comparator<Int> {
        val normalized = rules.map { it.trim().uppercase(Locale.ROOT) }
        fun area(v: MediaImage): Long = v.width.toLong() * v.height.toLong()
        fun taken(v: MediaImage): Long = if (v.dateTakenMs > 0L) v.dateTakenMs else v.dateModifiedSec * 1000L
        return Comparator { a, b ->
            val va = videos[a]
            val vb = videos[b]
            for (rule in normalized) {
                val c = when (rule) {
                    "RESOLUTION", "SHARPEST" -> {
                        val byArea = compareValues(area(vb), area(va))
                        if (byArea != 0) byArea else compareValues(vb.sizeBytes, va.sizeBytes)
                    }
                    "NEWEST" -> compareValues(taken(vb), taken(va))
                    "OLDEST" -> compareValues(taken(va), taken(vb))
                    else -> 0
                }
                if (c != 0) return@Comparator c
            }
            val bySize = compareValues(vb.sizeBytes, va.sizeBytes)
            if (bySize != 0) return@Comparator bySize
            compareValues(va.id, vb.id)
        }
    }

    private fun bestMember(members: IntArray, comparator: Comparator<Int>): Int {
        var best = members[0]
        for (m in members) if (comparator.compare(m, best) < 0) best = m
        return best
    }

    private fun savableEstimate(videos: List<MediaImage>, members: IntArray): Long {
        var sum = 0L
        var largest = 0L
        for (m in members) {
            val s = videos[m].sizeBytes
            sum += s
            if (s > largest) largest = s
        }
        return sum - largest
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
    }

    /**
     * Runs [body] for 0 until [count] on [workers] coroutines pulling indices from a shared
     * counter (parallelism exactly bounded). [body] gets a "cancelled?" probe for long items.
     * Per-item failures (Exception / OutOfMemoryError) are swallowed; cancellation propagates.
     */
    private suspend fun parallelFor(
        count: Int,
        workers: Int,
        dispatcher: CoroutineDispatcher,
        body: (Int, () -> Boolean) -> Unit,
    ) {
        if (count <= 0) return
        val next = AtomicInteger(0)
        coroutineScope {
            repeat(max(1, min(workers, count))) {
                launch(dispatcher) {
                    val cancelled: () -> Boolean = { !isActive }
                    while (true) {
                        ensureActive()
                        ScanPause.await()
                        val k = next.getAndIncrement()
                        if (k >= count) break
                        try {
                            body(k, cancelled)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // skip this item
                        } catch (e: OutOfMemoryError) {
                            // skip this item
                        }
                    }
                }
            }
        }
    }

    private class RawGroup(val kind: MatchKind, val similarity: Int, val members: IntArray, val keep: Int)

    private class IntList(initialCapacity: Int = 16) {
        private var data = IntArray(max(1, initialCapacity))
        var size: Int = 0
            private set

        fun add(v: Int) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size] = v
            size++
        }

        fun addAll(other: IntList) {
            for (i in 0 until other.size) add(other[i])
        }

        operator fun get(i: Int): Int = data[i]

        fun toArray(): IntArray = data.copyOf(size)
    }

    /** Thread-safe progress sink, throttled to about one update per [PROGRESS_INTERVAL_MS]. */
    private class Reporter(private val sink: (ScanProgress) -> Unit) {
        private val lock = Any()
        private var phase = ScanPhase.READING_METADATA
        private var total = 0
        private var groupsFound = 0
        private var savable = 0L
        private var lastDone = 0
        private var lastEmitMs = 0L

        fun begin(phase: ScanPhase, total: Int, done: Int) {
            synchronized(lock) {
                this.phase = phase
                this.total = max(0, total)
                deliverLocked(done)
            }
        }

        fun setGroups(found: Int, savableBytes: Long) {
            synchronized(lock) {
                groupsFound = found
                savable = savableBytes
                deliverLocked(lastDone)
            }
        }

        fun tick(done: Int) {
            synchronized(lock) {
                val elapsed = SystemClock.elapsedRealtime() - lastEmitMs
                if ((total > 0 && done >= total && lastDone < total) || elapsed >= PROGRESS_INTERVAL_MS) {
                    deliverLocked(done)
                }
            }
        }

        private fun deliverLocked(done: Int) {
            lastDone = done
            lastEmitMs = SystemClock.elapsedRealtime()
            val shownDone = if (total > 0) done.coerceIn(0, total) else max(0, done)
            try {
                sink(
                    ScanProgress(
                        phase = phase,
                        done = shownDone,
                        total = total,
                        groupsFound = groupsFound,
                        savableBytes = savable,
                    )
                )
            } catch (e: Exception) {
                // a faulty observer must not break the scan
            }
        }
    }

    companion object {
        private const val COL_ID = "_id"
        private const val COL_DISPLAY_NAME = "_display_name"
        private const val COL_BUCKET = "bucket_display_name"
        private const val COL_SIZE = "_size"
        private const val COL_WIDTH = "width"
        private const val COL_HEIGHT = "height"
        private const val COL_DURATION = "duration"
        private const val COL_DATE_TAKEN = "datetaken"
        private const val COL_DATE_MODIFIED = "date_modified"
        private const val COL_MIME = "mime_type"
        private const val COL_RELATIVE_PATH = "relative_path" // API 29+
        private const val COL_DATA = "_data" // API < 29 only

        private val STORAGE_ROOT = Regex("^/storage/(?:emulated/\\d+|[^/]+)/")

        /** Frame long side (px) used for hashing. */
        private const val FRAME_SIDE = 64
        private const val MIN_FRAME_SIDE = 8

        /** Frames both videos must have usable (non-black, extracted) to be compared. */
        private const val MIN_COMPARABLE_FRAMES = 3
        private const val MIN_DURATION_TOLERANCE_MS = 1000L
        private const val EPS = 1e-9

        private const val FRAME_WORKERS = 2
        private const val HASH_WORKERS = 3
        private const val PROGRESS_INTERVAL_MS = 100L
    }
}
