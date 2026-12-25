package com.meclean.app.face

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Sorts faces into people. Pure Kotlin (no Android classes), so it can be measured on a desktop
 * against labelled photos: see tools/face.
 *
 * face -> cluster -> person. A cluster holds faces that look alike; a person may own several
 * clusters (as a child and as an adult) once the user says they are the same. What an earlier run or
 * the user decided is the starting point: clusters only grow or join, they are never taken apart.
 *
 * 1. Clear faces join by average linkage, best pair first. The average over all pairs of two groups
 *    is used instead of the best single pair, so one lucky look-alike cannot chain two people.
 * 2. Two faces in one photo are two people. People that keep appearing together are never joined.
 * 3. The bar adapts to this album: faces inside one photo are known strangers, so how alike they
 *    look tells how alike different people of this family can be.
 * 4. Small, blurred or turned faces never start or join groups; they are only assigned to a person
 *    who clearly wins over the runner-up, otherwise they stay "unsure".
 *
 * The numbers in [Config] were chosen with tools/face/Measure.kt on LFW, results in tools/face/README.md.
 */
class PeopleClusterer(private val cfg: Config = Config()) {

    data class Config(
        /** Average similarity needed to join two groups. */
        val join: Float = 0.45f,
        /** From here up to [join] the user is asked. */
        val ask: Float = 0.34f,
        /** The adaptive bar never rises more than this above [join]. */
        val maxRaise: Float = 0.10f,
        /** A weak face is assigned when it is at least this similar to the person ... */
        val weakAssign: Float = 0.39f,
        /** ... and the next person is at least this much less similar. */
        val weakMargin: Float = 0.10f,
        /** Neighbours looked at per face. */
        val neighbours: Int = 48,
        /** Two groups may share this part of their photos (collages, mirrors) and still join. */
        val sharedPhotos: Float = 0.08f,
        val threads: Int = 4,
    )

    /** One face. [cluster] = index into the input clusters or -1. */
    class Face(val photo: Long, val emb: FloatArray, val clear: Boolean, val cluster: Int = -1)

    /** [person] = index into the input persons. */
    class Cluster(val person: Int)

    /** [fixed] = named or answered by the user; [shown] = already has a number on the screen. */
    class Person(val fixed: Boolean, val shown: Boolean = false)

    /** "Same person?" for two output persons. [score] is the average similarity. */
    class Question(val personA: Int, val personB: Int, val score: Float)

    /**
     * [clusterOf] per face: output cluster or -1 (unsure). [personOf] per output cluster: output
     * person. [clusterSource] / [personSource]: the input index an output one continues, or -1 = new.
     * [personMerged] maps every input person to its output person (-1 = has no faces any more).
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

    /** Faces taken as one. [sum] is shared with the face while there is only one. */
    private class Group(val person: Int) {
        var sum: FloatArray = NOTHING
        var own = false
        var n = 0
        var near = IntSet()
        var alive = true

        fun add(v: FloatArray, count: Int) {
            if (n == 0) {
                sum = v
                own = false
            } else {
                if (!own) sum = sum.copyOf()
                own = true
                for (i in sum.indices) sum[i] += v[i]
            }
            n += count
        }
    }

    fun run(
        faces: List<Face>,
        clusters: List<Cluster>,
        persons: List<Person>,
        notSame: Collection<Pair<Int, Int>>,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): Result {
        val clear = faces.indices.filter { faces[it].clear }.toIntArray()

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
            if (f.clear) groups[g].add(f.emb, 1)
        }
        // a cluster with no clear face (the user put it there) is compared through its weak ones
        val onlyWeak = BooleanArray(clusters.size) { groups[it].n == 0 }
        for (i in faces.indices) {
            val g = groupOf[i]
            if (g in onlyWeak.indices && onlyWeak[g]) groups[g].add(faces[i].emb, 1)
        }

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

        // ---- neighbours ----
        val bar = adaptiveJoin(faces, clear)
        val start = groups.indices.filter { groups[it].n > 0 }.toIntArray()
        val near = neighbours(start.map { groups[it] }, min(cfg.ask, bar), isCancelled) { onProgress(it * 0.8f) }
        for (x in start.indices) for (y in near[x]) {
            groups[start[x]].near.add(start[y])
            groups[start[y]].near.add(start[x])
        }

        // ---- join, best pair first ----
        val queue = PairHeap()
        fun score(a: Group, b: Group): Float = dot(a.sum, b.sum) / (a.n.toFloat() * b.n)
        fun offer(a: Int, b: Int) {
            val s = score(groups[a], groups[b])
            if (s >= bar) queue.add(s, min(a, b), max(a, b))
        }
        for (a in start) groups[a].near.forEach { b -> if (a < b) offer(a, b) }
        val into = IntArray(groups.size) { it }
        var steps = 0
        while (queue.size > 0) {
            if (steps++ and 1023 == 0 && isCancelled()) break
            val was = queue.topScore()
            var keep = queue.topA()
            var drop = queue.topB()
            queue.removeTop()
            if (!groups[keep].alive || !groups[drop].alive) continue
            // one of the two has grown since: the pair was offered again with its new score
            if (score(groups[keep], groups[drop]) != was) continue
            val pa = personRoot(groups[keep].person)
            val pb = personRoot(groups[drop].person)
            if (!mayBeOne(pa, pb) || (pa != pb && fixed[pa] && fixed[pb])) continue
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
            ga.add(gb.sum, gb.n)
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
            gb.near = IntSet()
            gb.sum = NOTHING
            ga.near.forEach { o -> offer(keep, o) }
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
        val weakBar = cfg.weakAssign + (bar - cfg.join)
        for (i in faces.indices) {
            if (groupOf[i] >= 0) continue
            if (i and 255 == 0 && isCancelled()) break
            val f = faces[i]
            var best = -1
            var bestS = -1f
            var secondS = -1f
            for (g in big) {
                val gr = groups[g]
                val s = dot(gr.sum, f.emb) / gr.n
                val samePerson = best >= 0 && personRoot(gr.person) == personRoot(groups[best].person)
                if (s > bestS) {
                    if (!samePerson) secondS = bestS
                    best = g
                    bestS = s
                } else if (!samePerson && s > secondS) {
                    secondS = s
                }
            }
            if (best < 0 || bestS < weakBar || bestS - secondS < cfg.weakMargin) continue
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

        // ---- compact output ----
        val outCluster = HashMap<Int, Int>()
        val outPerson = HashMap<Int, Int>()
        val clusterSource = ArrayList<Int>()
        val personSource = ArrayList<Int>()
        val personOf = ArrayList<Int>()
        val clusterOf = IntArray(faces.size) { -1 }
        for (i in faces.indices) {
            val g = groupOf[i]
            if (g < 0) continue
            clusterOf[i] = outCluster.getOrPut(g) {
                val pr = personRoot(groups[g].person)
                personOf.add(outPerson.getOrPut(pr) {
                    personSource.add(if (pr < persons.size) pr else -1)
                    personSource.size - 1
                })
                clusterSource.add(if (g < clusters.size) g else -1)
                clusterSource.size - 1
            }
        }
        val questions = bestPair.entries.mapNotNull { (k, s) ->
            val a = outPerson[(k ushr 32).toInt()] ?: return@mapNotNull null
            val b = outPerson[k.toInt()] ?: return@mapNotNull null
            Question(a, b, s)
        }.sortedByDescending { it.score }
        onProgress(1f)
        return Result(
            clusterOf, personOf.toIntArray(), clusterSource.toIntArray(), personSource.toIntArray(),
            IntArray(persons.size) { outPerson[personRoot(it)] ?: -1 }, questions, bar,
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
     * Faces of one photo are different people. When the look-alikes among them come close to
     * [Config.join] (family), the bar goes up. Median + 4 robust deviations, so a few collages
     * (the same face twice in one photo) do not count.
     */
    private fun adaptiveJoin(faces: List<Face>, clear: IntArray): Float {
        val byPhoto = HashMap<Long, ArrayList<Int>>()
        for (i in clear) byPhoto.getOrPut(faces[i].photo) { ArrayList() }.add(i)
        val sims = ArrayList<Float>()
        for (l in byPhoto.values) {
            if (l.size !in 2..12) continue
            for (x in l.indices) for (y in 0 until x) sims.add(dot(faces[l[x]].emb, faces[l[y]].emb))
            if (sims.size > 200_000) break
        }
        if (sims.size < 60) return cfg.join
        sims.sort()
        val med = sims[sims.size / 2]
        val dev = sims.map { kotlin.math.abs(it - med) }.sorted()[sims.size / 2] * 1.4826f
        return (med + 4f * dev).coerceIn(cfg.join, cfg.join + cfg.maxRaise)
    }

    /**
     * For every group the positions of its most similar groups above [floor]. The product of two mean
     * vectors is the average similarity over all pairs, so known clusters count as one item and a
     * later run only costs as much as there are clusters and new faces.
     */
    private fun neighbours(
        groups: List<Group>, floor: Float, isCancelled: () -> Boolean, onProgress: (Float) -> Unit,
    ): Array<IntArray> {
        val n = groups.size
        val out = Array(n) { IntArray(0) }
        if (n < 2) return out
        val dim = groups[0].sum.size
        val all = FloatArray(n * dim)
        for (i in 0 until n) for (d in 0 until dim) all[i * dim + d] = groups[i].sum[d] / groups[i].n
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

        private val NOTHING = FloatArray(0)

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
