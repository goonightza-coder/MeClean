package com.meclean.app.scan

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.GroupItem
import com.meclean.app.model.ImageEmbedder
import com.meclean.app.model.ImageScanner
import com.meclean.app.model.MatchKind
import com.meclean.app.model.MediaImage
import com.meclean.app.model.ScanPhase
import com.meclean.app.model.ScanProgress
import com.meclean.app.model.ScanResult
import com.meclean.app.model.ScanSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import com.meclean.app.model.ScanPause
import kotlinx.coroutines.withContext
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Full duplicate / similar / blurry scan pipeline.
 *
 * READING_METADATA -> HASHING (size -> partial SHA-1 -> full SHA-256) -> PERCEPTUAL (signatures,
 * BK-tree on pHash incl. 8 dihedral variants, dHash + SSIM confirmation, union-find + complete-
 * linkage split) -> AI (optional embeddings, SimHash prefilter + int8 cosine, complete linkage)
 * -> BLUR -> GROUPING -> DONE.
 *
 * Every image appears in at most one group. Exact groups that match other images perceptually are
 * represented by ONE member in the perceptual stage and expanded afterwards (kind SIMILAR).
 * All per-image work is cached in [HashCache]; an unchanged library is re-scanned without
 * hashing or decoding anything.
 */
class DuplicateEngine(
    private val context: Context,
    private val embedder: ImageEmbedder?,
) : ImageScanner {

    private val cpuWorkers: Int = max(2, Runtime.getRuntime().availableProcessors() - 1)

    /** Shared by the hash and the AI stage, so each picture is decoded for it once per scan. */
    private val detailStore = DetailStore(context.applicationContext)

    override suspend fun scan(settings: ScanSettings, onProgress: (ScanProgress) -> Unit): ScanResult =
        withContext(Dispatchers.Default) {
            val reporter = ProgressReporter(onProgress)
            try {
                // left behind when the app was closed in the middle of a scan
                context.applicationContext.cacheDir.listFiles { f -> f.name.startsWith("detail") && f.name.endsWith(".bin") }
                    ?.forEach { it.delete() }
            } catch (e: Exception) {
                // only temp files
            }
            val cache = HashCache(context.applicationContext)
            try {
                runPipeline(cache, settings, reporter)
            } catch (e: CancellationException) {
                reporter.finish(ScanPhase.CANCELLED, null)
                throw e
            } catch (e: Exception) {
                reporter.finish(ScanPhase.ERROR, e.message ?: e.javaClass.simpleName)
                throw e
            } finally {
                detailStore.close()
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
        cache: HashCache,
        settings: ScanSettings,
        reporter: ProgressReporter,
    ): ScanResult {
        val appContext = context.applicationContext
        val resolver = appContext.contentResolver
        val similarity = settings.similarityPercent.coerceIn(50, 100)

        // ---- a. metadata
        reporter.begin(ScanPhase.READING_METADATA, 0, 0, "Reading media library")
        val images = withContext(Dispatchers.IO) {
            MediaStoreReader.queryImages(appContext, settings.includedBuckets)
        }
        val n = images.size
        var totalBytes = 0L
        for (img in images) totalBytes += img.sizeBytes
        reporter.begin(ScanPhase.READING_METADATA, n, n, null)
        checkActive()
        val entries = withContext(Dispatchers.IO) { cache.loadAll(images) }
        checkActive()

        // ---- b. exact duplicates
        val exactGroups = findExactGroups(images, entries, cache, resolver, reporter)
        val exactGroupOf = IntArray(n) { -1 }
        for (g in exactGroups.indices) for (m in exactGroups[g]) exactGroupOf[m] = g
        reporter.setGroups(exactGroups.size, exactGroups.sumOf { savableEstimate(images, it) })
        checkActive()

        // ---- c. perceptual
        val sigs = arrayOfNulls<ImageSignature>(n)
        computeSignatures(images, entries, cache, resolver, exactGroups, exactGroupOf, sigs, reporter)
        withContext(Dispatchers.IO) { cache.flush() } // gray32 grids must be readable for SSIM
        val consumedExact = BooleanArray(exactGroups.size)
        val raw = ArrayList<RawGroup>()
        raw.addAll(
            findSimilarGroups(images, sigs, exactGroups, exactGroupOf, consumedExact, similarity, cache, reporter)
        )
        for (g in exactGroups.indices) {
            if (!consumedExact[g]) raw.add(RawGroup(MatchKind.EXACT, 100, exactGroups[g]))
        }
        val inGroup = BooleanArray(n)
        for (r in raw) for (m in r.members) inGroup[m] = true
        reporter.setGroups(raw.size, raw.sumOf { savableEstimate(images, it.members) })
        checkActive()

        // ---- d. AI
        val emb = embedder
        if (settings.aiEnabled && emb != null && emb.isAvailable) {
            try {
                val ai = findAiGroups(emb, images, sigs, inGroup, entries, cache, resolver, similarity, reporter)
                for (r in ai) {
                    raw.add(r)
                    for (m in r.members) inGroup[m] = true
                }
                reporter.setGroups(raw.size, raw.sumOf { savableEstimate(images, it.members) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // AI is optional: keep the hash-based results
            } catch (e: OutOfMemoryError) {
                // AI is optional: keep the hash-based results
            }
        }
        checkActive()

        // ---- e. blur / dark / zero-byte junk
        reporter.begin(ScanPhase.BLUR, n, 0, null)
        for (i in 0 until n) {
            if ((i and 255) == 0) {
                checkActive()
                reporter.tick(i)
            }
            if (inGroup[i]) continue
            val img = images[i]
            val flagged = if (img.sizeBytes <= 0L) {
                true
            } else {
                val s = sigs[i]
                s != null && Sharpness.isBlurryOrDark(s.sharpness, s.meanLuma)
            }
            if (flagged) raw.add(RawGroup(MatchKind.BLURRY, 0, intArrayOf(i)))
        }
        reporter.tick(n)

        // ---- f. grouping / keep selection
        reporter.begin(ScanPhase.GROUPING, raw.size, 0, null)
        val comparator = keepComparator(settings.keepRules, images, sigs)
        val built = ArrayList<Pair<DuplicateGroup, Long>>(raw.size)
        for ((idx, r) in raw.withIndex()) {
            val g = buildGroup(r, images, sigs, comparator)
            built.add(Pair(g, g.savableBytes))
            if ((idx and 127) == 0) {
                checkActive()
                reporter.tick(idx)
            }
        }
        val groups = built
            .sortedWith(compareByDescending<Pair<DuplicateGroup, Long>> { it.second }.thenBy { it.first.id })
            .map { it.first }
        var savable = 0L
        for (p in built) savable += p.second
        reporter.setGroups(groups.size, savable)

        if (settings.includedBuckets.isEmpty() && n > 0) {
            val ids = HashSet<Long>(n * 2)
            for (img in images) ids.add(img.id)
            withContext(Dispatchers.IO) { cache.pruneMissing(ids) }
        }

        reporter.finishDone(n)
        return ScanResult(
            groups = groups,
            totalImages = n,
            totalBytes = totalBytes,
            finishedAtMs = System.currentTimeMillis(),
        )
    }

    // =====================================================================================
    // b. exact
    // =====================================================================================

    private suspend fun findExactGroups(
        images: List<MediaImage>,
        entries: Map<Long, HashCache.Entry>,
        cache: HashCache,
        resolver: ContentResolver,
        reporter: ProgressReporter,
    ): List<IntArray> {
        val n = images.size
        val bySize = HashMap<Long, IntList>()
        for (i in 0 until n) {
            val s = images[i].sizeBytes
            if (s <= 0L) continue
            bySize.getOrPut(s) { IntList(2) }.add(i)
        }
        val sizeGroups = ArrayList<IntList>()
        for (lst in bySize.values) if (lst.size >= 2) sizeGroups.add(lst)
        val partialTodo = IntList()
        for (g in sizeGroups) partialTodo.addAll(g)

        val done = AtomicInteger(0)
        reporter.begin(ScanPhase.HASHING, partialTodo.size, 0, "Comparing file contents")
        val partial = arrayOfNulls<String>(n)
        parallelFor(partialTodo.size, IO_WORKERS, Dispatchers.IO) { k ->
            val i = partialTodo[k]
            val img = images[i]
            val cached = entries[img.id]?.partialHash
            if (cached != null) {
                partial[i] = cached
            } else {
                val h = FileHasher.partialHash(resolver, Uri.parse(img.uri), img.sizeBytes)
                if (h != null) {
                    partial[i] = h
                    cache.put(img, partialHash = h)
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

        reporter.begin(ScanPhase.HASHING, partialTodo.size + fullTodo.size, done.get(), "Comparing file contents")
        val full = arrayOfNulls<String>(n)
        parallelFor(fullTodo.size, IO_WORKERS, Dispatchers.IO) { k ->
            val i = fullTodo[k]
            val img = images[i]
            val cached = entries[img.id]?.fullHash
            if (cached != null) {
                full[i] = cached
            } else {
                val h = FileHasher.fullHash(resolver, Uri.parse(img.uri))
                if (h != null) {
                    full[i] = h
                    cache.put(img, fullHash = h)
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
        images: List<MediaImage>,
        entries: Map<Long, HashCache.Entry>,
        cache: HashCache,
        resolver: ContentResolver,
        exactGroups: List<IntArray>,
        exactGroupOf: IntArray,
        sigs: Array<ImageSignature?>,
        reporter: ProgressReporter,
    ) {
        val n = images.size
        val eligible = BooleanArray(n) { isPerceptualEligible(images[it]) }
        var eligibleCount = 0
        for (i in 0 until n) {
            if (!eligible[i]) continue
            eligibleCount++
            val s = entries[images[i].id]?.signature
            if (s != null) sigs[i] = s
        }
        shareWithinExactGroups(exactGroups, eligible, sigs)

        // Byte-identical files are decoded only once per exact group.
        val todo = IntList()
        val groupQueued = BooleanArray(exactGroups.size)
        for (i in 0 until n) {
            if (!eligible[i] || sigs[i] != null) continue
            if (entries[images[i].id]?.signatureFailed == true) continue
            val g = exactGroupOf[i]
            if (g >= 0) {
                if (groupQueued[g]) continue
                groupQueued[g] = true
            }
            todo.add(i)
        }

        val done = AtomicInteger(max(0, eligibleCount - todo.size))
        reporter.begin(ScanPhase.PERCEPTUAL, eligibleCount, done.get(), "Analysing images")
        parallelFor(todo.size, cpuWorkers, Dispatchers.Default) { t ->
            val i = todo[t]
            val img = images[i]
            val sig = PerceptualHash.compute(resolver, Uri.parse(img.uri))
            if (sig != null) {
                cache.put(img, signature = sig)
                // keep memory flat: the 32x32 grid is re-read from the cache only for candidates
                sigs[i] = sig.copy(gray32 = HashCache.NO_GRAY)
            } else {
                cache.put(img, signatureFailed = true)
            }
            reporter.tick(done.incrementAndGet())
        }
        checkActive()
        shareWithinExactGroups(exactGroups, eligible, sigs)
        reporter.tick(eligibleCount)
    }

    private fun shareWithinExactGroups(
        exactGroups: List<IntArray>,
        eligible: BooleanArray,
        sigs: Array<ImageSignature?>,
    ) {
        for (g in exactGroups) {
            var shared: ImageSignature? = null
            for (m in g) {
                val s = sigs[m]
                if (s != null) {
                    shared = s
                    break
                }
            }
            if (shared == null) continue
            for (m in g) if (eligible[m] && sigs[m] == null) sigs[m] = shared
        }
    }

    private suspend fun findSimilarGroups(
        images: List<MediaImage>,
        sigs: Array<ImageSignature?>,
        exactGroups: List<IntArray>,
        exactGroupOf: IntArray,
        consumedExact: BooleanArray,
        similarity: Int,
        cache: HashCache,
        reporter: ProgressReporter,
    ): List<RawGroup> {
        val n = images.size
        val maxDist = maxHammingFor(similarity)
        val ssimMin = ssimThresholdFor(similarity)
        val tightDist = maxDist / 2

        // One representative per exact group.
        val repOf = IntArray(exactGroups.size) { g -> exactGroups[g].firstOrNull { sigs[it] != null } ?: -1 }
        val participants = IntList(max(16, n))
        for (i in 0 until n) {
            if (sigs[i] == null) continue
            val g = exactGroupOf[i]
            if (g >= 0 && repOf[g] != i) continue
            participants.add(i)
        }
        val p = participants.size
        if (p < 2) return emptyList()

        reporter.begin(ScanPhase.PERCEPTUAL, p, 0, "Comparing images")
        val tree = BkTree(p)
        for (t in 0 until p) {
            val i = participants[t]
            val s = sigs[i] ?: continue
            tree.insert(s.pHash, i)
        }
        checkActive()

        // -- candidate search (parallel, per-chunk buffers, per-image dedupe + neighbour cap)
        val chunk = 64
        val chunkCount = (p + chunk - 1) / chunk
        val chunkResults = arrayOfNulls<CandidateBuffer>(chunkCount)
        val queried = AtomicInteger(0)
        parallelFor(chunkCount, cpuWorkers, Dispatchers.Default) { c ->
            val buf = CandidateBuffer()
            val best = HashMap<Int, Long>()
            val from = c * chunk
            val to = min(p, from + chunk)
            for (t in from until to) {
                val a = participants[t]
                val sa = sigs[a] ?: continue
                best.clear()
                val variants = sa.pHashVariants
                val vCount = min(PerceptualHash.ORIENTATIONS, variants.size)
                for (k in 0 until vCount) {
                    tree.forEachWithin(variants[k], maxDist) { b, d ->
                        if (b != a) {
                            val packed = (d.toLong() shl 8) or k.toLong()
                            val prev = best[b]
                            if (prev == null || packed < prev) best[b] = packed
                        }
                    }
                }
                val selected: Collection<Map.Entry<Int, Long>> =
                    if (best.size > MAX_NEIGHBOURS) {
                        best.entries.sortedBy { it.value }.take(MAX_NEIGHBOURS)
                    } else {
                        best.entries
                    }
                for (en in selected) {
                    val packed = en.value
                    buf.add(a, en.key, (packed and 0xFFL).toInt(), (packed ushr 8).toInt())
                }
                reporter.tick(queried.incrementAndGet())
            }
            chunkResults[c] = buf
        }
        checkActive()

        // -- global dedupe of unordered pairs (keep the smallest pHash distance)
        val keyIndex = HashMap<Long, Int>()
        val ca = IntList()
        val cb = IntList()
        val ck = IntList()
        val cd = IntList()
        for (buf in chunkResults) {
            if (buf == null) continue
            for (t in 0 until buf.size) {
                val a = buf.a[t]
                val b = buf.b[t]
                val k = buf.k[t]
                val d = buf.d[t]
                val key = pairKey(a, b)
                val idx = keyIndex[key]
                if (idx == null) {
                    keyIndex[key] = ca.size
                    ca.add(a)
                    cb.add(b)
                    ck.add(k)
                    cd.add(d)
                } else if (d < cd[idx]) {
                    ca[idx] = a
                    cb[idx] = b
                    ck[idx] = k
                    cd[idx] = d
                }
            }
        }
        keyIndex.clear()
        val m = ca.size
        if (m == 0) return emptyList()
        checkActive()

        // -- confirmation: dHash (same orientation) + SSIM on the oriented 32x32 grids
        reporter.begin(ScanPhase.PERCEPTUAL, m, 0, "Confirming matches")
        val grays = GrayLru(cache, GRAY_LRU_CAPACITY)
        fun grayFor(i: Int): ByteArray? {
            val direct = grays.get(images[i].id)
            if (direct != null) return direct
            val g = exactGroupOf[i]
            if (g >= 0) {
                for (other in exactGroups[g]) {
                    if (other == i) continue
                    val alt = grays.get(images[other].id)
                    if (alt != null) return alt
                }
            }
            return null
        }

        val accepted = BooleanArray(m)
        val scores = FloatArray(m)
        val confirmed = AtomicInteger(0)
        parallelFor(m, cpuWorkers, Dispatchers.Default) { e ->
            val a = ca[e]
            val b = cb[e]
            val k = ck[e]
            val dP = cd[e]
            val sa = sigs[a]
            val sb = sigs[b]
            if (sa != null && sb != null && k < sa.dHashVariants.size) {
                val dD = hamming(sa.dHashVariants[k], sb.dHash)
                if (dD <= maxDist + 2) {
                    val ga = grayFor(a)
                    val gb = grayFor(b)
                    if (ga != null && gb != null) {
                        val ssim = Ssim.compute(PerceptualHash.transformGray(ga, PerceptualHash.GRID, k), gb)
                        if (ssim >= ssimMin) {
                            accepted[e] = true
                            scores[e] = dP + 0.5f * dD + (1f - ssim) * 4f
                        }
                    } else if (dP <= tightDist && dD <= maxDist) {
                        // grid unavailable (cache write failed): require a tighter hash match instead
                        accepted[e] = true
                        scores[e] = dP + 0.5f * dD + 4f
                    }
                }
            }
                reporter.tick(confirmed.incrementAndGet())
            }
            checkActive()

            // -- second look at text-like pictures (slips, receipts, screenshots) at 256x256
            val toCheck = IntList()
            for (e in 0 until m) if (accepted[e]) toCheck.add(e)
            val details = detailStore
            val checked = AtomicInteger(0)
            reporter.begin(ScanPhase.PERCEPTUAL, toCheck.size, 0, "Checking details")
            parallelFor(toCheck.size, cpuWorkers, Dispatchers.Default) { t ->
                val e = toCheck[t]
                if (details.differentText(images[ca[e]], images[cb[e]], ck[e])) accepted[e] = false
                reporter.tick(checked.incrementAndGet())
            }
            checkActive()

            val ea = IntList()
        val eb = IntList()
        val es = FloatList()
        val pairDist = HashMap<Long, Int>()
        for (e in 0 until m) {
            if (!accepted[e]) continue
            ea.add(ca[e])
            eb.add(cb[e])
            es.add(scores[e])
            pairDist[pairKey(ca[e], cb[e])] = cd[e]
        }
        if (ea.size == 0) return emptyList()

        val clusters = clusterEdges(n, ea, eb, es)
        checkActive()

        val out = ArrayList<RawGroup>(clusters.size)
        for (cl in clusters) {
            var maxD = 0
            for (x in cl.indices) {
                for (y in x + 1 until cl.size) {
                    val d = pairDist[pairKey(cl[x], cl[y])]
                    if (d != null && d > maxD) maxD = d
                }
            }
            val percent = (100.0 - maxD * 100.0 / 64.0).roundToInt().coerceIn(0, 100)
            val members = IntList(cl.size + 4)
            for (r in cl) {
                val g = exactGroupOf[r]
                if (g >= 0) {
                    consumedExact[g] = true
                    for (mm in exactGroups[g]) members.add(mm)
                } else {
                    members.add(r)
                }
            }
            out.add(RawGroup(MatchKind.SIMILAR, percent, members.toArray()))
        }
        return out
    }

    // =====================================================================================
    // d. AI embeddings
    // =====================================================================================

    private suspend fun findAiGroups(
        emb: ImageEmbedder,
        images: List<MediaImage>,
        sigs: Array<ImageSignature?>,
        inGroup: BooleanArray,
        entries: Map<Long, HashCache.Entry>,
        cache: HashCache,
        resolver: ContentResolver,
        similarity: Int,
        reporter: ProgressReporter,
    ): List<RawGroup> {
        val n = images.size
        val inputSize = emb.inputSize
        if (inputSize <= 0) return emptyList()
        var candidateList = ArrayList<Int>()
        for (i in 0 until n) if (!inGroup[i] && sigs[i] != null) candidateList.add(i)
        if (candidateList.size > AI_MAX_IMAGES) {
            candidateList = ArrayList(
                candidateList.sortedByDescending { images[it].dateTakenMs }.take(AI_MAX_IMAGES)
            )
        }
        val cands = candidateList.toIntArray()
        val m = cands.size
        if (m < 2) return emptyList()
        val cosMin = cosineThresholdFor(similarity)

        reporter.begin(ScanPhase.AI, m, 0, "Loading AI features")
        val store = VectorStore(m)
        val slotOfId = HashMap<Long, Int>(m * 2)
        val cachedIds = ArrayList<Long>()
        val cachedSlots = IntList()
        val todo = IntList()
        for (s in 0 until m) {
            val img = images[cands[s]]
            slotOfId[img.id] = s
            val e = entries[img.id]
            if (e != null && e.hasEmbedding) {
                cachedIds.add(img.id)
                cachedSlots.add(s)
            } else if (e == null || !e.embeddingFailed) {
                todo.add(s)
            }
        }
        withContext(Dispatchers.IO) {
            cache.forEachEmbedding(cachedIds) { id, vec ->
                val s = slotOfId[id]
                if (s != null) store.put(s, vec)
            }
        }
        for (t in 0 until cachedSlots.size) {
            val s = cachedSlots[t]
            if (!store.has(s)) todo.add(s) // unreadable or dimension-mismatched cache entry
        }
        checkActive()

        val done = AtomicInteger(max(0, m - todo.size))
        reporter.begin(ScanPhase.AI, m, done.get(), "Computing AI features")
        val embedLock = Any()
        parallelFor(todo.size, min(cpuWorkers, AI_DECODE_WORKERS), Dispatchers.Default) { t ->
            val s = todo[t]
            val img = images[cands[s]]
            val bmp = PerceptualHash.decodeSquare(resolver, Uri.parse(img.uri), inputSize)
            if (bmp == null) {
                cache.put(img, embeddingFailed = true)
            } else {
                try {
                    // interpreters are generally not thread-safe: decode in parallel, embed serially
                    val vec = synchronized(embedLock) { emb.embed(bmp) }
                    if (vec != null && store.put(s, vec)) cache.put(img, embedding = vec)
                } finally {
                    bmp.recycle()
                }
            }
            reporter.tick(done.incrementAndGet())
        }
        checkActive()
        withContext(Dispatchers.IO) { cache.flush() }

        val liveList = IntList(m)
        for (s in 0 until m) if (store.has(s)) liveList.add(s)
        val live = liveList.toArray()
        val count = live.size
        if (count < 2) return emptyList()
        val dims = store.dims
        if (dims <= 0) return emptyList()

        // -- SimHash (256 random hyperplanes, fixed seed) for a cheap angular prefilter
        reporter.begin(ScanPhase.AI, count, 0, "Indexing AI features")
        val planes = randomPlanes(dims)
        val sim = LongArray(m * SIMHASH_WORDS)
        val hashed = AtomicInteger(0)
        val hashChunk = 128
        parallelFor((count + hashChunk - 1) / hashChunk, cpuWorkers, Dispatchers.Default) { c ->
            val from = c * hashChunk
            val to = min(count, from + hashChunk)
            for (t in from until to) store.simhash(live[t], planes, sim)
            reporter.tick(hashed.addAndGet(to - from))
        }
        checkActive()

        // -- pair search: SimHash Hamming <= hMax, then exact int8 cosine >= cosMin
        val hMax = simhashThreshold(cosMin)
        reporter.begin(ScanPhase.AI, count, 0, "Comparing AI features")
        val rowChunk = 32
        val rowChunks = (count + rowChunk - 1) / rowChunk
        val results = arrayOfNulls<EdgeBuffer>(rowChunks)
        val compared = AtomicInteger(0)
        parallelFor(rowChunks, cpuWorkers, Dispatchers.Default) { c ->
            val buf = EdgeBuffer()
            val from = c * rowChunk
            val to = min(count, from + rowChunk)
            for (t in from until to) {
                val s = live[t]
                val base = s * SIMHASH_WORDS
                val h0 = sim[base]
                val h1 = sim[base + 1]
                val h2 = sim[base + 2]
                val h3 = sim[base + 3]
                var rowEdges = 0
                for (u in t + 1 until count) {
                    val o = live[u]
                    val ob = o * SIMHASH_WORDS
                    var hd = java.lang.Long.bitCount(h0 xor sim[ob]) + java.lang.Long.bitCount(h1 xor sim[ob + 1])
                    if (hd > hMax) continue
                    hd += java.lang.Long.bitCount(h2 xor sim[ob + 2]) + java.lang.Long.bitCount(h3 xor sim[ob + 3])
                    if (hd > hMax) continue
                    val cosine = store.cosine(s, o)
                    if (cosine >= cosMin) {
                        buf.add(cands[s], cands[o], cosine)
                        rowEdges++
                        if (rowEdges >= MAX_NEIGHBOURS) break
                    }
                }
                reporter.tick(compared.incrementAndGet())
            }
            results[c] = buf
        }
        checkActive()

        val ea = IntList()
        val eb = IntList()
        val es = FloatList()
        val pairCos = HashMap<Long, Float>()
        for (buf in results) {
            if (buf == null) continue
            for (t in 0 until buf.a.size) {
                val a = buf.a[t]
                val b = buf.b[t]
                val cosine = buf.c[t]
                ea.add(a)
                eb.add(b)
                es.add(1f - cosine)
                pairCos[pairKey(a, b)] = cosine
            }
        }
        if (ea.size == 0) return emptyList()
        // the embedding does not read text either: same second look as for the hash matches
        val okEdge = BooleanArray(ea.size)
        val details = detailStore
        val checked = AtomicInteger(0)
        reporter.begin(ScanPhase.AI, ea.size, 0, "Checking details")
        parallelFor(ea.size, cpuWorkers, Dispatchers.Default) { t ->
            okEdge[t] = !details.differentText(images[ea[t]], images[eb[t]], 0)
            reporter.tick(checked.incrementAndGet())
        }
        checkActive()
        val fa = IntList()
        val fb = IntList()
        val fs = FloatList()
        for (t in 0 until ea.size) {
            if (!okEdge[t]) continue
            fa.add(ea[t])
            fb.add(eb[t])
            fs.add(es[t])
        }
        if (fa.size == 0) return emptyList()
        val clusters = clusterEdges(n, fa, fb, fs)
        checkActive()

        val out = ArrayList<RawGroup>(clusters.size)
        for (cl in clusters) {
            var minCos = 1f
            for (x in cl.indices) {
                for (y in x + 1 until cl.size) {
                    val cv = pairCos[pairKey(cl[x], cl[y])]
                    if (cv != null && cv < minCos) minCos = cv
                }
            }
            val percent = (minCos * 100f).roundToInt().coerceIn(0, 100)
            out.add(RawGroup(MatchKind.AI_SIMILAR, percent, cl))
        }
        return out
    }

    // =====================================================================================
    // clustering: union-find components, then greedy complete-linkage split (no chaining)
    // =====================================================================================

    /**
     * Edges (ea[e], eb[e]) with [score] (lower = more similar). Components come from union-find;
     * a component that is already a clique is kept, otherwise it is re-clustered greedily by
     * complete linkage: two clusters merge only if EVERY cross pair has an edge, processing edges
     * best-first. So a group never contains two images that were not matched to each other.
     */
    private fun clusterEdges(n: Int, ea: IntList, eb: IntList, score: FloatList): List<IntArray> {
        val edgeCount = ea.size
        if (edgeCount == 0) return emptyList()
        val uf = UnionFind(n)
        for (e in 0 until edgeCount) uf.union(ea[e], eb[e])
        val compEdges = HashMap<Int, IntList>()
        for (e in 0 until edgeCount) compEdges.getOrPut(uf.find(ea[e])) { IntList(4) }.add(e)

        val out = ArrayList<IntArray>()
        for (edges in compEdges.values) {
            val nodes = LinkedHashSet<Int>()
            for (t in 0 until edges.size) {
                val e = edges[t]
                nodes.add(ea[e])
                nodes.add(eb[e])
            }
            val k = nodes.size.toLong()
            if (edges.size.toLong() == k * (k - 1) / 2) {
                out.add(nodes.toIntArray())
                continue
            }
            val adjacency = HashSet<Long>(edges.size * 2)
            for (t in 0 until edges.size) {
                val e = edges[t]
                adjacency.add(pairKey(ea[e], eb[e]))
            }
            val order = ArrayList<Int>(edges.size)
            for (t in 0 until edges.size) order.add(edges[t])
            order.sortWith(Comparator { x, y -> score[x].compareTo(score[y]) })

            val clusterOf = HashMap<Int, Int>(nodes.size * 2)
            val members = HashMap<Int, IntList>(nodes.size * 2)
            for (node in nodes) {
                clusterOf[node] = node
                members[node] = IntList(2).also { it.add(node) }
            }
            for (e in order) {
                val cA = clusterOf[ea[e]] ?: continue
                val cB = clusterOf[eb[e]] ?: continue
                if (cA == cB) continue
                val mA = members[cA] ?: continue
                val mB = members[cB] ?: continue
                if (!fullyLinked(mA, mB, adjacency)) continue
                val bigId: Int
                val big: IntList
                val small: IntList
                val smallId: Int
                if (mA.size >= mB.size) {
                    bigId = cA; big = mA; smallId = cB; small = mB
                } else {
                    bigId = cB; big = mB; smallId = cA; small = mA
                }
                for (t in 0 until small.size) {
                    val x = small[t]
                    big.add(x)
                    clusterOf[x] = bigId
                }
                members.remove(smallId)
            }
            for (lst in members.values) if (lst.size >= 2) out.add(lst.toArray())
        }
        return out
    }

    private fun fullyLinked(a: IntList, b: IntList, adjacency: HashSet<Long>): Boolean {
        for (i in 0 until a.size) {
            val x = a[i]
            for (j in 0 until b.size) {
                if (!adjacency.contains(pairKey(x, b[j]))) return false
            }
        }
        return true
    }

    // =====================================================================================
    // f. keep selection
    // =====================================================================================

    private fun buildGroup(
        r: RawGroup,
        images: List<MediaImage>,
        sigs: Array<ImageSignature?>,
        comparator: Comparator<Int>,
    ): DuplicateGroup {
        val ordered = r.members.toList().sortedWith(comparator)
        val keepFirst = r.kind != MatchKind.BLURRY
        val items = ArrayList<GroupItem>(ordered.size)
        for ((pos, idx) in ordered.withIndex()) {
            items.add(
                GroupItem(
                    image = images[idx],
                    recommendedKeep = keepFirst && pos == 0,
                    sharpness = sigs[idx]?.sharpness ?: 0f,
                )
            )
        }
        var minId = Long.MAX_VALUE
        for (idx in r.members) minId = min(minId, images[idx].id)
        // Each image is in at most one group, so (smallest member id, kind) is unique and stable.
        val id = (minId shl 2) or r.kind.ordinal.toLong()
        return DuplicateGroup(
            id = id,
            kind = r.kind,
            similarityPercent = r.similarity.coerceIn(0, 100),
            items = items,
        )
    }

    /**
     * "Better to keep" first. User rules lexicographically, then non-blurry before blurry,
     * then larger file, then smaller MediaStore id.
     */
    private fun keepComparator(
        rules: List<String>,
        images: List<MediaImage>,
        sigs: Array<ImageSignature?>,
    ): Comparator<Int> {
        val normalized = rules.map { it.trim().uppercase() }
        fun sharp(i: Int): Float = sigs[i]?.sharpness ?: 0f
        fun blurry(i: Int): Boolean {
            val s = sigs[i] ?: return false
            return Sharpness.isBlurryOrDark(s.sharpness, s.meanLuma)
        }
        return Comparator { a, b ->
            val ia = images[a]
            val ib = images[b]
            for (rule in normalized) {
                val c = when (rule) {
                    "RESOLUTION" -> compareValues(ib.width.toLong() * ib.height, ia.width.toLong() * ia.height)
                    "NEWEST" -> compareValues(ib.dateTakenMs, ia.dateTakenMs)
                    "OLDEST" -> compareValues(ia.dateTakenMs, ib.dateTakenMs)
                    "SHARPEST" -> compareValues(sharp(b), sharp(a))
                    else -> 0
                }
                if (c != 0) return@Comparator c
            }
            val ba = blurry(a)
            val bb = blurry(b)
            if (ba != bb) return@Comparator if (ba) 1 else -1
            val bySize = compareValues(ib.sizeBytes, ia.sizeBytes)
            if (bySize != 0) return@Comparator bySize
            compareValues(ia.id, ib.id)
        }
    }

    private fun savableEstimate(images: List<MediaImage>, members: IntArray): Long {
        var sum = 0L
        var largest = 0L
        for (m in members) {
            val s = images[m].sizeBytes
            sum += s
            if (s > largest) largest = s
        }
        return sum - largest
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private fun isPerceptualEligible(img: MediaImage): Boolean {
        if (img.sizeBytes < MIN_PERCEPTUAL_BYTES) return false
        if (img.width in 1 until MIN_PERCEPTUAL_SIDE) return false
        if (img.height in 1 until MIN_PERCEPTUAL_SIDE) return false
        return true
    }

    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
    }

    /**
     * Runs [body] for 0 until [count] on [workers] coroutines pulling indices from a shared
     * counter (so parallelism is exactly bounded). Per-item failures are swallowed so one corrupt
     * file never aborts the scan; cancellation propagates.
     */
    private suspend fun parallelFor(
        count: Int,
        workers: Int,
        dispatcher: CoroutineDispatcher,
        body: (Int) -> Unit,
    ) {
        if (count <= 0) return
        val next = AtomicInteger(0)
        coroutineScope {
            repeat(max(1, min(workers, count))) {
                launch(dispatcher) {
                    while (true) {
                        ensureActive()
                        ScanPause.await()
                        val k = next.getAndIncrement()
                        if (k >= count) break
                        try {
                            body(k)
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

    private fun randomPlanes(dims: Int): FloatArray {
        val rnd = Random(SIMHASH_SEED)
        return FloatArray(SIMHASH_BITS * dims) { rnd.nextGaussian().toFloat() }
    }

    /**
     * Max SimHash Hamming distance for pairs with cosine >= [cosMin]: for random hyperplanes,
     * P(bit differs) = angle / pi, so allow mean + 3.5 sigma of that binomial.
     */
    private fun simhashThreshold(cosMin: Float): Int {
        val theta = acos(cosMin.toDouble().coerceIn(-1.0, 1.0))
        val p = theta / PI
        val mean = SIMHASH_BITS * p
        val sd = sqrt(SIMHASH_BITS * p * (1.0 - p))
        return ceil(mean + 3.5 * sd).toInt().coerceIn(0, SIMHASH_BITS)
    }

    // =====================================================================================
    // nested helper types
    // =====================================================================================

    private class RawGroup(val kind: MatchKind, val similarity: Int, val members: IntArray)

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

        operator fun set(i: Int, v: Int) {
            data[i] = v
        }

        fun toArray(): IntArray = data.copyOf(size)
    }

    private class FloatList(initialCapacity: Int = 16) {
        private var data = FloatArray(max(1, initialCapacity))
        var size: Int = 0
            private set

        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size] = v
            size++
        }

        operator fun get(i: Int): Float = data[i]
    }

    private class CandidateBuffer {
        val a = IntList()
        val b = IntList()
        val k = IntList()
        val d = IntList()
        val size: Int get() = a.size

        fun add(a0: Int, b0: Int, k0: Int, d0: Int) {
            a.add(a0)
            b.add(b0)
            k.add(k0)
            d.add(d0)
        }
    }

    private class EdgeBuffer {
        val a = IntList()
        val b = IntList()
        val c = FloatList()

        fun add(a0: Int, b0: Int, cos0: Float) {
            a.add(a0)
            b.add(b0)
            c.add(cos0)
        }
    }

    /** Small thread-safe LRU over HashCache.getGray32. */
    private class GrayLru(private val cache: HashCache, private val maxEntries: Int) {
        private val map = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
                size > maxEntries
        }

        fun get(id: Long): ByteArray? {
            synchronized(map) {
                val hit = map[id]
                if (hit != null) return hit
            }
            val g = cache.getGray32(id) ?: return null
            synchronized(map) { map[id] = g }
            return g
        }
    }

    /**
     * [PerceptualHash.DETAIL] grids of the pictures that need a second look. Every picture is decoded
     * once: grids of text-like pictures go to a temp file (16 KB each) with the most recent ones in
     * memory; photos are only remembered as such. Thread-safe.
     */
    private class DetailStore(private val context: Context) {
        private val lock = Any()
        private val slotOf = HashMap<Long, Int>() // NOT_TEXT = photo or unreadable
        private var slots = 0
        private var file: java.io.File? = null
        private var raf: java.io.RandomAccessFile? = null
        private val recent = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
                size > DETAIL_IN_MEMORY
        }

        private fun grid(img: MediaImage): ByteArray? {
            synchronized(lock) {
                recent[img.id]?.let { return it }
                val slot = slotOf[img.id]
                if (slot == NOT_TEXT) return null
                if (slot != null) read(slot)?.let { recent[img.id] = it; return it }
            }
            val g = PerceptualHash.detailGrid(context.contentResolver, Uri.parse(img.uri))
            synchronized(lock) {
                if (g == null || !DetailCompare.isTextLike(g)) {
                    slotOf[img.id] = NOT_TEXT
                    return null
                }
                recent[img.id] = g
                if (img.id !in slotOf) write(g)?.let { slotOf[img.id] = it }
            }
            return g
        }

        private fun read(slot: Int): ByteArray? = try {
            val b = ByteArray(GRID_BYTES)
            val r = raf
            if (r == null) {
                null
            } else {
                r.seek(slot.toLong() * GRID_BYTES)
                r.readFully(b)
                b
            }
        } catch (e: java.io.IOException) {
            null
        }

        private fun write(g: ByteArray): Int? = try {
            val r = raf ?: run {
                val f = java.io.File.createTempFile("detail", ".bin", context.cacheDir)
                file = f
                java.io.RandomAccessFile(f, "rw").also { raf = it }
            }
            r.seek(slots.toLong() * GRID_BYTES)
            r.write(g, 0, GRID_BYTES)
            slots++
            slots - 1
        } catch (e: java.io.IOException) {
            null // storage full: this one is decoded again when needed
        }

        /** [k] = dihedral transform that turns [a] into [b]'s orientation. */
        fun differentText(a: MediaImage, b: MediaImage, k: Int): Boolean {
            val ga = grid(a) ?: return false
            val gb = grid(b) ?: return false
            return DetailCompare.differentText(PerceptualHash.transformGray(ga, PerceptualHash.DETAIL, k), gb)
        }

        fun close() {
            synchronized(lock) {
                try {
                    raf?.close()
                } catch (e: java.io.IOException) {
                    // ignore
                }
                raf = null
                file?.delete()
                file = null
                recent.clear()
                slotOf.clear()
                slots = 0
            }
        }

        private companion object {
            const val NOT_TEXT = -1
            const val GRID_BYTES = PerceptualHash.DETAIL * PerceptualHash.DETAIL
        }
    }

    /** L2-normalised int8 vectors (one ByteArray per slot) + SimHash. */
    private class VectorStore(capacity: Int) {
        private val vecs = arrayOfNulls<ByteArray>(capacity)
        private val scales = FloatArray(capacity)
        private val lock = Any()

        @Volatile
        var dims: Int = 0
            private set

        fun has(slot: Int): Boolean = vecs[slot] != null

        fun put(slot: Int, vec: FloatArray): Boolean {
            val d = vec.size
            if (d == 0) return false
            synchronized(lock) { if (dims == 0) dims = d }
            if (dims != d) return false
            var norm = 0.0
            var maxAbs = 0.0
            for (v in vec) {
                if (v.isNaN() || v.isInfinite()) return false
                val dv = v.toDouble()
                norm += dv * dv
                val a = abs(dv)
                if (a > maxAbs) maxAbs = a
            }
            if (norm <= 0.0 || maxAbs <= 0.0) return false
            val invNorm = 1.0 / sqrt(norm)
            val scale = maxAbs * invNorm / 127.0
            val mul = invNorm / scale
            val q = ByteArray(d)
            for (t in 0 until d) q[t] = (vec[t] * mul).roundToInt().coerceIn(-127, 127).toByte()
            scales[slot] = scale.toFloat()
            vecs[slot] = q
            return true
        }

        fun cosine(a: Int, b: Int): Float {
            val qa = vecs[a] ?: return 0f
            val qb = vecs[b] ?: return 0f
            if (qa.size != qb.size) return 0f
            var acc = 0
            for (t in qa.indices) acc += qa[t] * qb[t]
            return acc * scales[a] * scales[b]
        }

        fun simhash(slot: Int, planes: FloatArray, out: LongArray) {
            val q = vecs[slot] ?: return
            val d = q.size
            if (planes.size < SIMHASH_BITS * d) return
            val base = slot * SIMHASH_WORDS
            for (w in 0 until SIMHASH_WORDS) out[base + w] = 0L
            for (bit in 0 until SIMHASH_BITS) {
                val off = bit * d
                var dot = 0f
                for (t in 0 until d) dot += q[t] * planes[off + t]
                if (dot >= 0f) {
                    val w = base + (bit ushr 6)
                    out[w] = out[w] or (1L shl (bit and 63))
                }
            }
        }
    }

    /** Thread-safe, throttled progress sink (every ~50 items or ~100 ms). */
    private class ProgressReporter(private val sink: (ScanProgress) -> Unit) {
        private val lock = Any()
        private var phase = ScanPhase.IDLE
        private var total = 0
        private var message: String? = null
        private var groupsFound = 0
        private var savable = 0L
        private var lastDone = 0
        private var lastEmitMs = 0L

        fun begin(phase: ScanPhase, total: Int, done: Int, message: String?) {
            synchronized(lock) {
                this.phase = phase
                this.total = max(0, total)
                this.message = message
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
                if (done >= total ||
                    elapsed >= PROGRESS_INTERVAL_MS ||
                    (done - lastDone >= PROGRESS_EVERY_ITEMS && elapsed >= PROGRESS_MIN_INTERVAL_MS)
                ) {
                    deliverLocked(done)
                }
            }
        }

        fun finish(phase: ScanPhase, message: String?) {
            synchronized(lock) {
                this.phase = phase
                this.message = message
                deliverLocked(lastDone)
            }
        }

        fun finishDone(totalImages: Int) {
            synchronized(lock) {
                phase = ScanPhase.DONE
                total = totalImages
                message = null
                deliverLocked(totalImages)
            }
        }

        private fun deliverLocked(done: Int) {
            lastDone = done
            lastEmitMs = SystemClock.elapsedRealtime()
            val shownDone = if (total > 0) done.coerceIn(0, total) else max(0, done)
            val progress = ScanProgress(
                phase = phase,
                done = shownDone,
                total = total,
                groupsFound = groupsFound,
                savableBytes = savable,
                message = message,
            )
            try {
                sink(progress)
            } catch (e: Exception) {
                // a faulty observer must not break the scan
            }
        }
    }

    companion object {
        /** Files smaller than this are skipped by perceptual / AI / blur analysis. */
        const val MIN_PERCEPTUAL_BYTES = 4L * 1024L

        /** Images with a known width or height below this are skipped by perceptual analysis. */
        const val MIN_PERCEPTUAL_SIDE = 32

        /** Upper clamp for the pHash Hamming radius. */
        const val MAX_PERCEPTUAL_DISTANCE = 16

        /** AI stage considers at most this many (newest) images to bound memory. */
        const val AI_MAX_IMAGES = 40_000

        private const val IO_WORKERS = 4
        private const val AI_DECODE_WORKERS = 3
        private const val GRAY_LRU_CAPACITY = 2048
        private const val DETAIL_IN_MEMORY = 1024
        private const val MAX_NEIGHBOURS = 256
        private const val PROGRESS_EVERY_ITEMS = 50
        private const val PROGRESS_INTERVAL_MS = 100L
        private const val PROGRESS_MIN_INTERVAL_MS = 16L

        private const val SIMHASH_BITS = 256
        private const val SIMHASH_WORDS = SIMHASH_BITS / 64
        private const val SIMHASH_SEED = 0x4D45434C45414EL

        /** pHash/dHash Hamming radius: round((100 - s) / 100 * 64), clamped 0..16 (90% -> 6). */
        fun maxHammingFor(similarityPercent: Int): Int =
            ((100 - similarityPercent.coerceIn(0, 100)) / 100.0 * 64.0).roundToInt()
                .coerceIn(0, MAX_PERCEPTUAL_DISTANCE)

        /** Minimum mean SSIM (32x32, 8x8 windows): 70% -> 0.35, 90% -> 0.68, 100% -> 0.85. */
        fun ssimThresholdFor(similarityPercent: Int): Float {
            val s = similarityPercent.coerceIn(70, 100)
            return (0.35 + (s - 70) / 30.0 * 0.50).toFloat()
        }

        /** Minimum cosine for AI_SIMILAR: s / 100 clamped to 0.80..0.99 (90% -> 0.90). */
        fun cosineThresholdFor(similarityPercent: Int): Float =
            (similarityPercent / 100f).coerceIn(0.80f, 0.99f)

        private fun pairKey(a: Int, b: Int): Long {
            val lo = min(a, b)
            val hi = max(a, b)
            return (lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL)
        }
    }
}
