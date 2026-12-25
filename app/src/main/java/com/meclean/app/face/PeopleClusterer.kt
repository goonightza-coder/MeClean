package com.meclean.app.face

import java.util.PriorityQueue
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
 * 2. Two faces in one photo are two people. Groups that keep appearing together are never joined.
 * 3. The bar adapts to this album: faces inside one photo are known strangers, so how alike they
 *    look tells how alike different people of this family can be.
 * 4. Small, blurred or turned faces never start or join groups; they are only assigned to a person
 *    who clearly wins over the runner-up, otherwise they stay "unsure".
 *
 * The numbers in [Config] were chosen with tools/face/Measure.kt on LFW (see its README).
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

    /** [person] = index into the input persons; [Person.fixed] = named or answered by the user. */
    class Cluster(val person: Int)
    class Person(val fixed: Boolean)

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

    private class Group(var person: Int, dim: Int) {
        val sum = FloatArray(dim)
        var n = 0
        var photos = HashSet<Long>()
        var near = HashSet<Int>()
        var version = 0
        var alive = true
    }

    private class Pair2(val a: Int, val b: Int, val va: Int, val vb: Int, val score: Float)

    fun run(
        faces: List<Face>,
        clusters: List<Cluster>,
        persons: List<Person>,
        notSame: Collection<Pair<Int, Int>>,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): Result {
        val dim = faces.firstOrNull()?.emb?.size ?: 0
        val clear = faces.indices.filter { faces[it].clear }.toIntArray()

        // ---- starting groups: known clusters, then one per new clear face ----
        val groups = ArrayList<Group>()
        val groupOf = IntArray(faces.size) { -1 }
        val fixed = ArrayList<Boolean>()
        for (p in persons) fixed.add(p.fixed)
        for (c in clusters) groups.add(Group(c.person, dim))
        for (i in faces.indices) {
            val f = faces[i]
            var g = f.cluster
            if (g < 0) {
                if (!f.clear) continue
                g = groups.size
                groups.add(Group(fixed.size, dim))
                fixed.add(false)
            }
            groupOf[i] = g
            val gr = groups[g]
            gr.photos.add(f.photo)
            if (f.clear) {
                add(gr.sum, f.emb)
                gr.n++
            }
        }
        // a cluster with no clear face (the user put it there) is compared through its weak ones
        val onlyWeak = BooleanArray(clusters.size) { groups[it].n == 0 }
        for (i in faces.indices) {
            val g = groupOf[i]
            if (g in onlyWeak.indices && onlyWeak[g]) {
                add(groups[g].sum, faces[i].emb)
                groups[g].n++
            }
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

        // ---- neighbours ----
        val bar = adaptiveJoin(faces, clear)
        val near = neighbours(faces, clear, min(cfg.ask, bar), isCancelled) { onProgress(it * 0.8f) }
        for (x in clear.indices) {
            val a = groupOf[clear[x]]
            for (y in near[x]) {
                val b = groupOf[clear[y]]
                if (a != b) {
                    groups[a].near.add(b)
                    groups[b].near.add(a)
                }
            }
        }

        // ---- join, best pair first ----
        val queue = PriorityQueue<Pair2>(1024) { p, q -> q.score.compareTo(p.score) }
        fun score(a: Group, b: Group): Float = if (a.n == 0 || b.n == 0) -1f else dot(a.sum, b.sum) / (a.n.toFloat() * b.n)
        fun offer(a: Int, b: Int) {
            val s = score(groups[a], groups[b])
            if (s >= bar) queue.add(Pair2(a, b, groups[a].version, groups[b].version, s))
        }
        for (a in groups.indices) for (b in groups[a].near) if (a < b) offer(a, b)
        val into = IntArray(groups.size) { it }
        var steps = 0
        while (queue.isNotEmpty()) {
            if (steps++ and 1023 == 0 && isCancelled()) break
            val q = queue.poll() ?: break
            var ga = groups[q.a]
            var gb = groups[q.b]
            if (!ga.alive || !gb.alive || ga.version != q.va || gb.version != q.vb) continue
            val pa = personRoot(ga.person)
            val pb = personRoot(gb.person)
            if (pa != pb) {
                if (apart[pa]?.contains(pb) == true) continue
                if (fixed[pa] && fixed[pb]) continue
            }
            if (meetTooOften(ga, gb)) continue
            // keep the older (input) cluster, then the bigger one
            var keep = q.a
            var drop = q.b
            if ((drop < clusters.size && keep >= clusters.size) || ((drop < clusters.size) == (keep < clusters.size) && gb.n > ga.n)) {
                keep = q.b
                drop = q.a
                val t = ga
                ga = gb
                gb = t
            }
            if (pa != pb) {
                val kp = if (fixed[pa] || (!fixed[pb] && min(pa, pb) == pa)) pa else pb
                val dp = if (kp == pa) pb else pa
                personParent[dp] = kp
                val gone = apart.remove(dp)
                if (gone != null) {
                    apart.getOrPut(kp) { HashSet() }.addAll(gone)
                    for (o in gone) apart[o]?.let { it.remove(dp); it.add(kp) }
                }
            }
            add(ga.sum, gb.sum)
            ga.n += gb.n
            if (gb.photos.size > ga.photos.size) {
                gb.photos.addAll(ga.photos)
                ga.photos = gb.photos
            } else {
                ga.photos.addAll(gb.photos)
            }
            gb.alive = false
            into[drop] = keep
            ga.version++
            for (o in gb.near) {
                val go = groups[o]
                go.near.remove(drop)
                if (o != keep) {
                    go.near.add(keep)
                    ga.near.add(o)
                }
            }
            ga.near.remove(drop)
            gb.near = HashSet()
            for (o in ga.near) if (groups[o].alive) offer(keep, o)
        }
        onProgress(0.9f)
        fun groupRoot(g: Int): Int {
            var x = g
            while (into[x] != x) x = into[x]
            return x
        }
        for (i in faces.indices) if (groupOf[i] >= 0) groupOf[i] = groupRoot(groupOf[i])

        // ---- weak faces: only a clear winner ----
        val big = groups.indices.filter { groups[it].alive && groups[it].n > 0 }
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
                if (gr.n < 2) continue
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
            if (best >= 0 && bestS >= weakBar && bestS - secondS >= cfg.weakMargin && f.photo !in groups[best].photos) {
                groupOf[i] = best
                groups[best].photos.add(f.photo)
            }
        }

        // ---- questions: alike, but not enough to be sure ----
        val bestPair = HashMap<Long, Float>()
        val personPhotos = HashMap<Int, Int>()
        for (g in groups) if (g.alive) personPhotos.merge(personRoot(g.person), g.photos.size, Int::plus)
        for (a in groups.indices) {
            val ga = groups[a]
            if (!ga.alive) continue
            for (b in ga.near) {
                if (b <= a || !groups[b].alive) continue
                val gb = groups[b]
                val pa = personRoot(ga.person)
                val pb = personRoot(gb.person)
                if (pa == pb || apart[pa]?.contains(pb) == true) continue
                val na = personPhotos[pa] ?: 0
                val nb = personPhotos[pb] ?: 0
                if (max(na, nb) < 3 || min(na, nb) < 2) continue
                if (meetTooOften(ga, gb)) continue
                val s = score(ga, gb)
                if (s < cfg.ask) continue
                val key = min(pa, pb).toLong() shl 32 or max(pa, pb).toLong()
                if (s > (bestPair[key] ?: -1f)) bestPair[key] = s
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

    /** True when the two groups appear in the same photos more than collages would explain. */
    private fun meetTooOften(a: Group, b: Group): Boolean {
        val s = if (a.photos.size <= b.photos.size) a.photos else b.photos
        val l = if (s === a.photos) b.photos else a.photos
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

    /** For every clear face the positions (in [clear]) of its most similar faces above [floor]. */
    private fun neighbours(
        faces: List<Face>, clear: IntArray, floor: Float, isCancelled: () -> Boolean, onProgress: (Float) -> Unit,
    ): Array<IntArray> {
        val n = clear.size
        val out = Array(n) { IntArray(0) }
        if (n < 2) return out
        val dim = faces[clear[0]].emb.size
        val all = FloatArray(n * dim)
        for (i in 0 until n) System.arraycopy(faces[clear[i]].emb, 0, all, i * dim, dim)
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        var failure: Throwable? = null
        val workers = (0 until max(1, min(cfg.threads, n / 64 + 1))).map { t ->
            Thread {
                try {
                    val k = cfg.neighbours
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

        private fun add(to: FloatArray, v: FloatArray) {
            for (i in to.indices) to[i] += v[i]
        }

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
