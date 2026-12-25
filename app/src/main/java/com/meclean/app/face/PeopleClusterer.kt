package com.meclean.app.face

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Sorts faces into people. Pure Kotlin (no Android classes), so it can be measured on a desktop
 * against labelled photos: see tools/face.
 *
 * face -> cluster -> person. A cluster holds faces that look alike; a person may own several
 * clusters (as a child and as an adult) once the user says they are the same. What the user decided
 * is the starting point and is never taken apart; everything else is sorted afresh every time, so a
 * group that mixed two people comes apart by itself when more photos show the difference.
 *
 * 1. What everybody in this album has in common is taken off every face first. To the model all
 *    small children (and all members of a family) look somewhat alike; without that common part one
 *    bar fits an album of children as well as one of adults.
 * 2. Clear faces join by average linkage, best pair first. The average over all pairs of two groups
 *    is used instead of the best single pair, so one lucky look-alike cannot chain two people.
 * 3. Only photos from about the same time are compared, when there are any: a child is followed from
 *    year to year instead of being compared with itself as an adult.
 * 4. Two faces in one photo are two people. People that keep appearing together are never joined.
 * 5. Two groups below the bar still join when each is by far the most similar one to the other.
 * 6. Small, blurred or turned faces never start or join groups; they are only assigned to a person
 *    who clearly wins over the runner-up, otherwise they stay "unsure".
 *
 * The numbers in [Config] were chosen with tools/face, results in tools/face/README.md.
 */
class PeopleClusterer(private val cfg: Config = Config()) {

    data class Config(
        /** Average similarity needed to join two groups. */
        val join: Float = 0.40f,
        /** From here up to [join] two groups join only as clear mutual favourites ... */
        val favourite: Float = 0.30f,
        /** ... that is, when every other group is at least this much less similar. */
        val favouriteMargin: Float = 0.15f,
        /** From here on the user is asked. */
        val ask: Float = 0.26f,
        /** How much of the common part is taken off (0..1). */
        val common: Float = 0.5f,
        /** Faces taken within this many days are compared with each other. */
        val window: Int = 550,
        /** A weak face is assigned when it is at least this similar to the person ... */
        val weakAssign: Float = 0.30f,
        /** ... and the next person is at least this much less similar. */
        val weakMargin: Float = 0.08f,
        /** Neighbours looked at per face. */
        val neighbours: Int = 48,
        /** Two people may share this part of their photos (collages, mirrors) and still join. */
        val sharedPhotos: Float = 0.08f,
        val threads: Int = 4,
    )

    /**
     * One face. [cluster] = index into the input clusters when it must stay there, else -1.
     * [before] = the input person it belonged to so far, only used to let people keep their identity.
     * [day] = when the photo was taken, in days; 0 = unknown.
     */
    class Face(val photo: Long, val emb: FloatArray, val clear: Boolean, val cluster: Int = -1, val before: Int = -1, val day: Int = 0)

    /** [person] = index into the input persons. */
    class Cluster(val person: Int)

    /** [fixed] = named or answered by the user; [shown] = already has a number on the screen. */
    class Person(val fixed: Boolean, val shown: Boolean = false)

    /** "Same person?" for two output persons. [score] is the average similarity. */
    class Question(val personA: Int, val personB: Int, val score: Float)

    /**
     * [clusterOf] per face: output cluster or -1 (unsure). [personOf] per output cluster: output
     * person. [clusterSource] / [personSource]: the input index an output one continues, or -1 = new.
     * [personMerged] maps every input person to the output person with most of its faces (-1 = none).
     */
    class Result(
        val clusterOf: IntArray,
        val personOf: IntArray,
        val clusterSource: IntArray,
        val personSource: IntArray,
        val personMerged: IntArray,
        val questions: List<Question>,
        val joinUsed: Float,
    )

    /**
     * Faces taken as one, kept apart by the time they were taken: [period] ascending, [sum] and [count]
     * for each. A sum is shared with the face while there is only one.
     */
    private class Group(val person: Int) {
        var period = NO_INTS
        var sum = NO_SUMS
        var count = NO_INTS
        var own = BooleanArray(0)
        var n = 0
        var near = IntSet()
        var alive = true

        fun add(at: Int, v: FloatArray, c: Int) {
            n += c
            val i = period.binarySearch(at)
            if (i >= 0) {
                if (!own[i]) sum[i] = sum[i].copyOf()
                own[i] = true
                val s = sum[i]
                for (d in s.indices) s[d] += v[d]
                count[i] += c
                return
            }
            val k = -i - 1
            period = IntArray(period.size + 1) { if (it < k) period[it] else if (it == k) at else period[it - 1] }
            count = IntArray(count.size + 1) { if (it < k) count[it] else if (it == k) c else count[it - 1] }
            sum = Array(sum.size + 1) { if (it < k) sum[it] else if (it == k) v else sum[it - 1] }
            own = BooleanArray(own.size + 1) { if (it < k) own[it] else if (it == k) false else own[it - 1] }
        }

        fun add(o: Group) {
            for (i in o.period.indices) add(o.period[i], o.sum[i], o.count[i])
        }

        fun clear() {
            alive = false
            n = 0
            period = NO_INTS
            sum = NO_SUMS
            count = NO_INTS
            near = IntSet()
        }
    }

    /** Periods this far apart still count as the same time. */
    private val reach = cfg.window / PERIOD

    private fun periodOf(day: Int) = if (day <= 0) UNKNOWN else day / PERIOD

    /**
     * Average similarity of all pairs of faces taken at about the same time; when the two groups never
     * meet in time, of the faces closest in time.
     */
    private fun score(a: Group, b: Group): Float {
        if (a.period.size == 1 && b.period.size == 1) return dot(a.sum[0], b.sum[0]) / (a.count[0].toFloat() * b.count[0])
        var least = Int.MAX_VALUE
        for (x in a.period) for (y in b.period) least = min(least, apartBy(x, y))
        val limit = max(least, reach)
        var s = 0f
        var pairs = 0f
        for (i in a.period.indices) for (j in b.period.indices) if (apartBy(a.period[i], b.period[j]) <= limit) {
            s += dot(a.sum[i], b.sum[j])
            pairs += a.count[i].toFloat() * b.count[j]
        }
        return s / pairs
    }

    private fun apartBy(x: Int, y: Int) = if (x == UNKNOWN || y == UNKNOWN) 0 else kotlin.math.abs(x - y)

    fun run(
        faces: List<Face>,
        clusters: List<Cluster>,
        persons: List<Person>,
        notSame: Collection<Pair<Int, Int>>,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): Result {
        val clear = faces.indices.filter { faces[it].clear }.toIntArray()
        val embs = withoutCommon(faces, clear, isCancelled)
        onProgress(0.1f)

        // ---- starting groups: known clusters, then one per new clear face ----
        val groups = ArrayList<Group>()
        val groupOf = IntArray(faces.size) { -1 }
        val fixed = ArrayList<Boolean>()
        for (p in persons) fixed.add(p.fixed)
        for (c in clusters) groups.add(Group(c.person))
        for (i in faces.indices) {
            val f = faces[i]
            var g = f.cluster
            if (g < 0) {
                if (!f.clear) continue
                g = groups.size
                groups.add(Group(fixed.size))
                fixed.add(false)
            }
            groupOf[i] = g
            if (f.clear) groups[g].add(periodOf(f.day), embs[i], 1)
        }
        // a cluster without a clear face (the user put a blurred one there) stays as it is: n = 0

        val personParent = IntArray(fixed.size) { it }
        fun personRoot(p: Int): Int {
            var x = p
            while (personParent[x] != x) {
                personParent[x] = personParent[personParent[x]]
                x = personParent[x]
            }
            return x
        }
        val apart = HashMap<Int, HashSet<Int>>()
        for ((a, b) in notSame) {
            if (a == b) continue
            apart.getOrPut(a) { HashSet() }.add(b)
            apart.getOrPut(b) { HashSet() }.add(a)
        }

        // the photos of each person (all their groups): who appears together is not the same person
        val photosOf = arrayOfNulls<HashSet<Long>>(fixed.size)
        for (i in faces.indices) if (groupOf[i] >= 0) {
            val p = groups[groupOf[i]].person
            (photosOf[p] ?: HashSet<Long>(4).also { photosOf[p] = it }).add(faces[i].photo)
        }
        fun mayBeOne(pa: Int, pb: Int): Boolean =
            pa == pb || (apart[pa]?.contains(pb) != true && !meetTooOften(photosOf[pa], photosOf[pb]))

        // ---- neighbours: every period of a group looks for itself ----
        val bar = cfg.join
        val start = groups.indices.filter { groups[it].n > 0 }.toIntArray()
        val partOf = IntArray(start.sumOf { groups[it].period.size })
        val partAt = IntArray(partOf.size)
        var parts = 0
        for (g in start) for (k in groups[g].period.indices) {
            partOf[parts] = g
            partAt[parts++] = k
        }
        val near = neighbours(parts, { groups[partOf[it]].sum[partAt[it]] }, { groups[partOf[it]].count[partAt[it]] }, min(cfg.ask, bar), isCancelled) {
            onProgress(0.1f + it * 0.7f)
        }
        for (x in 0 until parts) for (y in near[x]) if (partOf[x] != partOf[y]) {
            groups[partOf[x]].near.add(partOf[y])
            groups[partOf[y]].near.add(partOf[x])
        }

        // ---- join, best pair first ----
        val queue = PairHeap()
        fun offer(a: Int, b: Int) {
            val s = score(groups[a], groups[b])
            if (s >= bar) queue.add(s, min(a, b), max(a, b))
        }
        for (a in start) groups[a].near.forEach { b -> if (a < b) offer(a, b) }
        val into = IntArray(groups.size) { it }
        /** Makes one group of two; returns the one that stays. */
        fun join(x: Int, y: Int): Int {
            var keep = x
            var drop = y
            val pa = personRoot(groups[x].person)
            val pb = personRoot(groups[y].person)
            // keep the older (input) cluster, then the bigger one
            val keepKnown = keep < clusters.size
            val dropKnown = drop < clusters.size
            if ((dropKnown && !keepKnown) || (dropKnown == keepKnown && groups[drop].n > groups[keep].n)) {
                val t = keep
                keep = drop
                drop = t
            }
            if (pa != pb) {
                fun rank(p: Int) = if (fixed[p]) 2 else if (p < persons.size && persons[p].shown) 1 else 0
                val kp = if (rank(pa) != rank(pb)) (if (rank(pa) > rank(pb)) pa else pb) else min(pa, pb)
                val dp = if (kp == pa) pb else pa
                personParent[dp] = kp
                apart.remove(dp)?.let { gone ->
                    apart.getOrPut(kp) { HashSet() }.addAll(gone)
                    for (o in gone) apart[o]?.let { it.remove(dp); it.add(kp) }
                }
                val x = photosOf[kp]
                val y = photosOf[dp]
                photosOf[kp] = if (x == null) y else if (y == null) x else if (x.size >= y.size) x.apply { addAll(y) } else y.apply { addAll(x) }
                photosOf[dp] = null
            }
            val ga = groups[keep]
            val gb = groups[drop]
            ga.add(gb)
            gb.alive = false
            into[drop] = keep
            gb.near.forEach { o ->
                groups[o].near.remove(drop)
                if (o != keep) {
                    groups[o].near.add(keep)
                    ga.near.add(o)
                }
            }
            ga.near.remove(drop)
            gb.clear()
            return keep
        }
        fun allowed(x: Int, y: Int): Boolean {
            val pa = personRoot(groups[x].person)
            val pb = personRoot(groups[y].person)
            return mayBeOne(pa, pb) && !(pa != pb && fixed[pa] && fixed[pb])
        }
        fun joinQueued() {
            var steps = 0
            while (queue.size > 0) {
                if (steps++ and 1023 == 0 && isCancelled()) break
                val was = queue.topScore()
                val x = queue.topA()
                val y = queue.topB()
                queue.removeTop()
                if (!groups[x].alive || !groups[y].alive) continue
                // one of the two has grown since: the pair was offered again with its new score
                if (score(groups[x], groups[y]) != was || !allowed(x, y)) continue
                val keep = join(x, y)
                groups[keep].near.forEach { o -> offer(keep, o) }
            }
        }
        joinQueued()

        // ---- below the bar: clear mutual favourites ----
        if (cfg.favourite < bar) {
            var round = 0
            while (round++ < 20 && !isCancelled()) {
                // the favourite of every group, and how much less similar the next person is
                val best = IntArray(groups.size) { -1 }
                for (a in start) {
                    val ga = groups[a]
                    if (!ga.alive) continue
                    var top = -1
                    var topS = -1f
                    var nextS = 0f
                    ga.near.forEach { b ->
                        val s = score(ga, groups[b])
                        if (s > topS) {
                            nextS = max(nextS, topS)
                            topS = s
                            top = b
                        } else if (s > nextS) {
                            nextS = s
                        }
                    }
                    if (top >= 0 && topS >= cfg.favourite && topS - nextS >= cfg.favouriteMargin) best[a] = top
                }
                var joined = false
                for (a in start) {
                    val b = best[a]
                    if (b < 0 || b < a || best[b] != a || !groups[a].alive || !groups[b].alive || !allowed(a, b)) continue
                    val keep = join(a, b)
                    groups[keep].near.forEach { o -> offer(keep, o) }
                    joined = true
                }
                if (!joined) break
                joinQueued()
            }
        }
        onProgress(0.9f)
        fun groupRoot(g: Int): Int {
            var x = g
            while (into[x] != x) x = into[x]
            return x
        }
        for (i in faces.indices) if (groupOf[i] >= 0) groupOf[i] = groupRoot(groupOf[i])

        // ---- weak faces: only a clear winner ----
        val big = groups.indices.filter { groups[it].alive && groups[it].n > 1 }
        val alone = Group(-1)
        for (i in faces.indices) {
            if (groupOf[i] >= 0) continue
            if (i and 255 == 0 && isCancelled()) break
            val f = faces[i]
            var best = -1
            var bestS = -1f
            var secondS = -1f
            alone.clear()
            alone.add(periodOf(f.day), embs[i], 1)
            for (g in big) {
                val gr = groups[g]
                val s = score(gr, alone)
                val samePerson = best >= 0 && personRoot(gr.person) == personRoot(groups[best].person)
                if (s > bestS) {
                    if (!samePerson) secondS = bestS
                    best = g
                    bestS = s
                } else if (!samePerson && s > secondS) {
                    secondS = s
                }
            }
            if (best < 0 || bestS < cfg.weakAssign || bestS - secondS < cfg.weakMargin) continue
            val photos = photosOf[personRoot(groups[best].person)]
            if (photos == null || !photos.add(f.photo)) continue // already in this photo with another face
            groupOf[i] = best
        }

        // ---- questions: alike, but not enough to be sure ----
        val bestPair = HashMap<Long, Float>()
        for (a in groups.indices) {
            val ga = groups[a]
            if (!ga.alive) continue
            ga.near.forEach { b ->
                val gb = groups[b]
                val pa = personRoot(ga.person)
                val pb = personRoot(gb.person)
                val na = photosOf[pa]?.size ?: 0
                val nb = photosOf[pb]?.size ?: 0
                if (b > a && gb.alive && pa != pb && max(na, nb) >= 3 && min(na, nb) >= 2) {
                    val s = score(ga, gb)
                    val key = min(pa, pb).toLong() shl 32 or max(pa, pb).toLong()
                    if (s >= cfg.ask && s > (bestPair[key] ?: -1f) && mayBeOne(pa, pb)) bestPair[key] = s
                }
            }
        }

        // ---- output: people keep their identity when most of their faces stay together ----
        val outCluster = HashMap<Int, Int>()
        val outPerson = HashMap<Int, Int>()
        val clusterSource = ArrayList<Int>()
        val roots = ArrayList<Int>()
        val personOf = ArrayList<Int>()
        val clusterOf = IntArray(faces.size) { -1 }
        for (i in faces.indices) {
            val g = groupOf[i]
            if (g < 0) continue
            clusterOf[i] = outCluster.getOrPut(g) {
                val pr = personRoot(groups[g].person)
                personOf.add(outPerson.getOrPut(pr) {
                    roots.add(pr)
                    roots.size - 1
                })
                clusterSource.add(if (g < clusters.size) g else -1)
                clusterSource.size - 1
            }
        }
        val personSource = IntArray(roots.size) { if (roots[it] < persons.size) roots[it] else -1 }
        val personMerged = IntArray(persons.size) { outPerson[personRoot(it)] ?: -1 }
        val taken = BooleanArray(persons.size)
        for (p in personSource) if (p >= 0) taken[p] = true
        val overlap = HashMap<Long, Int>()
        for (i in faces.indices) {
            val p = faces[i].before
            if (p < 0 || clusterOf[i] < 0 || personMerged[p] >= 0) continue
            overlap.merge(p.toLong() shl 32 or personOf[clusterOf[i]].toLong(), 1, Int::plus)
        }
        // biggest overlap first; someone with a number on the screen before someone without
        for (e in overlap.entries.sortedWith(compareByDescending<Map.Entry<Long, Int>> { persons[(it.key ushr 32).toInt()].shown }.thenByDescending { it.value }.thenBy { it.key })) {
            val p = (e.key ushr 32).toInt()
            val o = e.key.toInt()
            if (personMerged[p] < 0) personMerged[p] = o
            if (personSource[o] < 0 && !taken[p] && personMerged[p] == o) {
                personSource[o] = p
                taken[p] = true
            }
        }
        val questions = bestPair.entries.mapNotNull { (k, s) ->
            val a = outPerson[(k ushr 32).toInt()] ?: return@mapNotNull null
            val b = outPerson[k.toInt()] ?: return@mapNotNull null
            Question(a, b, s)
        }.sortedByDescending { q -> // the answer that settles most photos, weighed by how likely "yes" is
            val gain = min(photosOf[roots[q.personA]]?.size ?: 0, photosOf[roots[q.personB]]?.size ?: 0)
            (q.score - cfg.ask + 0.02f) * kotlin.math.sqrt(gain.toFloat())
        }
        onProgress(1f)
        return Result(
            clusterOf, personOf.toIntArray(), clusterSource.toIntArray(), personSource,
            personMerged, questions, bar,
        )
    }

    /** True when two people appear in the same photos more than collages would explain. */
    private fun meetTooOften(a: Set<Long>?, b: Set<Long>?): Boolean {
        if (a == null || b == null) return false
        val s = if (a.size <= b.size) a else b
        val l = if (s === a) b else a
        val allowed = (cfg.sharedPhotos * s.size).toInt()
        var shared = 0
        for (p in s) if (p in l && ++shared > allowed) return true
        return false
    }

    /**
     * The faces without what everybody in this album has in common (see 1. above). To let nobody count
     * more because of many photos, very similar faces are joined first and every group has one vote.
     */
    private fun withoutCommon(faces: List<Face>, clear: IntArray, isCancelled: () -> Boolean): Array<FloatArray> {
        val same = Array(faces.size) { faces[it].emb }
        if (cfg.common == 0f || clear.size < 2) return same
        val step = (clear.size + SAMPLE - 1) / SAMPLE // a sample is enough for an average
        val some = clear.indices.filter { it % step == 0 }.map { Face(faces[clear[it]].photo, faces[clear[it]].emb, true) }
        val strict = PeopleClusterer(cfg.copy(join = STRICT, favourite = STRICT, ask = STRICT, common = 0f, window = 0))
            .run(some, emptyList(), emptyList(), emptyList(), isCancelled)
        val dim = some[0].emb.size
        val groups = strict.clusterSource.size
        val sums = Array(groups) { FloatArray(dim) }
        for (i in some.indices) for (d in 0 until dim) sums[strict.clusterOf[i]][d] += some[i].emb[d]
        val middle = FloatArray(dim)
        for (s in sums) if (normalize(s)) for (d in 0 until dim) middle[d] += s[d]
        // an album of a few people has no "everybody" yet: taking their middle off would take them off
        val part = cfg.common / (groups + FEW)
        for (d in 0 until dim) middle[d] *= part
        for (i in faces.indices) {
            val v = FloatArray(dim) { same[i][it] - middle[it] }
            if (normalize(v)) same[i] = v
        }
        return same
    }

    /**
     * For each of [n] items the positions of its most similar items above [floor]. The product of two
     * mean vectors is the average similarity over all pairs, so a known cluster counts as one item.
     */
    private fun neighbours(
        n: Int, sum: (Int) -> FloatArray, count: (Int) -> Int, floor: Float, isCancelled: () -> Boolean, onProgress: (Float) -> Unit,
    ): Array<IntArray> {
        val out = Array(n) { NO_INTS }
        if (n < 2) return out
        val dim = sum(0).size
        val all = FloatArray(n * dim)
        for (i in 0 until n) {
            val v = sum(i)
            val c = count(i)
            for (d in 0 until dim) all[i * dim + d] = v[d] / c
        }
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        var failure: Throwable? = null
        val workers = (0 until max(1, min(cfg.threads, n / 64 + 1))).map { t ->
            Thread {
                try {
                    val k = if (n > 16_000) cfg.neighbours * 2 / 3 else cfg.neighbours
                    val sim = FloatArray(k)
                    val idx = IntArray(k)
                    while (!isCancelled()) {
                        val i = next.getAndIncrement()
                        if (i >= n) break
                        var size = 0
                        val oi = i * dim
                        for (j in 0 until n) {
                            if (j == i) continue
                            val oj = j * dim
                            var s = 0f
                            var d = 0
                            while (d < dim) {
                                s += all[oi + d] * all[oj + d] + all[oi + d + 1] * all[oj + d + 1] +
                                    all[oi + d + 2] * all[oj + d + 2] + all[oi + d + 3] * all[oj + d + 3]
                                d += 4
                            }
                            if (s < floor || (size == k && s <= sim[k - 1])) continue
                            var p = if (size < k) size++ else k - 1
                            while (p > 0 && sim[p - 1] < s) {
                                sim[p] = sim[p - 1]
                                idx[p] = idx[p - 1]
                                p--
                            }
                            sim[p] = s
                            idx[p] = j
                        }
                        out[i] = idx.copyOf(size)
                        val c = done.incrementAndGet()
                        if (t == 0) onProgress(c.toFloat() / n)
                    }
                } catch (e: Throwable) {
                    failure = e
                }
            }.apply { name = "people-$t"; start() }
        }
        for (w in workers) w.join()
        failure?.let { throw it }
        return out
    }

    companion object {
        fun dot(a: FloatArray, b: FloatArray): Float {
            var s = 0f
            for (i in a.indices) s += a[i] * b[i]
            return s
        }

        private val NO_INTS = IntArray(0)
        private val NO_SUMS = emptyArray<FloatArray>()

        /** Days per period of a [Group]. */
        private const val PERIOD = 180
        private const val UNKNOWN = -1

        /** Faces this similar are the same person in any album. */
        private const val STRICT = 0.60f
        private const val SAMPLE = 6000
        private const val FEW = 20

        /** Scales [v] to length 1 in place; false when it has no direction. */
        fun normalize(v: FloatArray): Boolean {
            var s = 0.0
            for (x in v) s += x.toDouble() * x
            val n = sqrt(s)
            if (!(n > 1e-9) || n.isInfinite()) return false
            for (i in v.indices) v[i] = (v[i] / n).toFloat()
            return true
        }
    }
}

/** Small set of numbers >= 0 without boxing: a big album holds millions of neighbours. */
private class IntSet {
    private var keys = IntArray(0)
    private var used = 0 // filled places, removed ones included

    fun add(v: Int) {
        if (keys.isEmpty() || used * 3 >= keys.size * 2) rebuild()
        var free = -1
        var i = spot(v)
        while (true) {
            val k = keys[i]
            if (k == v + 1) return
            if (k == GONE && free < 0) free = i
            if (k == 0) {
                if (free < 0) {
                    free = i
                    used++
                }
                keys[free] = v + 1
                return
            }
            i = (i + 1) and (keys.size - 1)
        }
    }

    fun remove(v: Int) {
        if (keys.isEmpty()) return
        var i = spot(v)
        while (keys[i] != 0) {
            if (keys[i] == v + 1) {
                keys[i] = GONE
                return
            }
            i = (i + 1) and (keys.size - 1)
        }
    }

    /** Do not change the set inside [f]. */
    inline fun forEach(f: (Int) -> Unit) {
        for (k in items()) if (k > 0) f(k - 1)
    }

    fun items(): IntArray = keys

    private fun spot(v: Int): Int = (v * -0x61c88647 ushr 7) and (keys.size - 1)

    private fun rebuild() {
        val old = keys
        val live = old.count { it > 0 }
        var size = 8
        while (size < live * 3) size *= 2
        keys = IntArray(size)
        used = 0
        for (k in old) if (k > 0) {
            var i = spot(k - 1)
            while (keys[i] != 0) i = (i + 1) and (size - 1)
            keys[i] = k
            used++
        }
    }

    private companion object {
        const val GONE = -1
    }
}

/** Pairs ordered by score, best on top; plain arrays because there can be millions. */
private class PairHeap {
    private var score = FloatArray(1024)
    private var a = IntArray(1024)
    private var b = IntArray(1024)
    var size = 0
        private set

    fun topScore() = score[0]
    fun topA() = a[0]
    fun topB() = b[0]

    fun add(s: Float, x: Int, y: Int) {
        if (size == score.size) {
            score = score.copyOf(size * 2)
            a = a.copyOf(size * 2)
            b = b.copyOf(size * 2)
        }
        var i = size++
        while (i > 0) {
            val up = (i - 1) / 2
            if (score[up] >= s) break
            move(up, i)
            i = up
        }
        set(i, s, x, y)
    }

    fun removeTop() {
        size--
        if (size == 0) return
        val s = score[size]
        val x = a[size]
        val y = b[size]
        var i = 0
        while (true) {
            var c = 2 * i + 1
            if (c >= size) break
            if (c + 1 < size && score[c + 1] > score[c]) c++
            if (score[c] <= s) break
            move(c, i)
            i = c
        }
        set(i, s, x, y)
    }

    private fun move(from: Int, to: Int) = set(to, score[from], a[from], b[from])

    private fun set(i: Int, s: Float, x: Int, y: Int) {
        score[i] = s
        a[i] = x
        b[i] = y
    }
}
