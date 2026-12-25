import com.meclean.app.face.PeopleClusterer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class Set0(val lab: IntArray, val emb: Array<FloatArray>)

fun load(f: String): Set0 {
    val b = ByteBuffer.wrap(File(f).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    val n = b.int; val d = b.int
    val l = IntArray(n) { b.int }
    return Set0(l, Array(n) { FloatArray(d) { b.float } })
}

fun floats(f: String): FloatArray { val b = ByteBuffer.wrap(File(f).readBytes()).order(ByteOrder.LITTLE_ENDIAN); return FloatArray(b.remaining() / 4) { b.float } }

fun c2(n: Int) = n.toLong() * (n - 1) / 2

fun measure(tag: String, s: Set0, pick: IntArray, cfg: PeopleClusterer.Config, clear: (Int) -> Boolean = { true }, photo: (Int) -> Long = { it.toLong() }) {
    val faces = pick.map { PeopleClusterer.Face(photo(it), s.emb[it], clear(it)) }
    val t = System.nanoTime()
    val r = PeopleClusterer(cfg).run(faces, emptyList(), emptyList(), emptyList())
    val ms = (System.nanoTime() - t) / 1000000
    val inter = HashMap<Pair<Int, Int>, Int>(); val a = HashMap<Int, Int>(); val b = HashMap<Int, Int>()
    var unsure = 0
    for (i in pick.indices) { val c = r.clusterOf[i]; if (c < 0) { unsure++; continue }; val l = s.lab[pick[i]]; inter.merge(c to l, 1, Int::plus); a.merge(c, 1, Int::plus); b.merge(l, 1, Int::plus) }
    val tp = inter.values.sumOf { c2(it) }; val pp = a.values.sumOf { c2(it) }; val gp = b.values.sumOf { c2(it) }
    var bp = 0.0; var br = 0.0
    for ((k, v) in inter) { bp += v.toDouble() * v / a[k.first]!!; br += v.toDouble() * v / b[k.second]!! }
    val shown = a.count { it.value >= 3 }; val real = b.count { it.value >= 3 }
    val mixed = a.filter { it.value >= 3 }.keys.count { c -> inter.filterKeys { it.first == c }.values.let { v -> v.sum() - v.max() } > 0 }
    // questions: how many are really the same person
    val major = a.keys.associateWith { c -> inter.filterKeys { it.first == c }.maxByOrNull { it.value }!!.key.second }
    val yes = r.questions.count { q -> val x = r.personOf.indexOf(q.personA); val y = r.personOf.indexOf(q.personB); major[x] == major[y] }
    println("%-34s join %.2f used %.3f | pair P %.2f R %.2f | B3 P %.2f R %.2f | people(>=3) %d of %d, mixed %d | unsure %d | ask %d yes %d | %d ms".format(
        tag, cfg.join, r.joinUsed, 100.0 * tp / pp, 100.0 * tp / gp, 100 * bp / (pick.size - unsure), 100 * br / (pick.size - unsure), shown, real, mixed, unsure, r.questions.size, yes, ms))
}

fun main(args: Array<String>) {
    for (n in listOf("one", "flip")) {
        val s = load(args[0] + "/$n.bin")
        val all = s.lab.indices.toList().toIntArray()
        val by = all.groupBy { s.lab[it] }
        println("== $n: ${all.size} faces, ${by.size} people")
        for (j in listOf(0.30f, 0.33f, 0.36f, 0.39f, 0.42f, 0.45f, 0.50f)) measure("LFW all", s, all, PeopleClusterer.Config(join = j))
        // an album: a few people with many photos, some friends, many strangers
        val rnd = Random(7)
        val many = by.values.filter { it.size >= 20 }.shuffled(rnd).take(25).flatMap { it.shuffled(rnd).take(80) }
        val few = by.values.filter { it.size in 4..19 }.shuffled(rnd).take(60).flatten()
        val once = by.values.filter { it.size == 1 }.shuffled(rnd).take(600).flatten()
        val album = (many + few + once).toIntArray()
        for (j in listOf(0.33f, 0.36f, 0.39f, 0.42f, 0.45f, 0.50f)) measure("album ${album.size}", s, album, PeopleClusterer.Config(join = j))
        // a quarter of the faces far away or shaken
        val hard = load(args[0] + "/hard.bin"); val hl = floats(args[0] + "/hardlen.bin"); val ln = floats(args[0] + "/len.bin")
        val bad = album.filter { rnd.nextInt(4) == 0 }.toHashSet()
        val mix = Set0(s.lab, Array(s.lab.size) { if (it in bad) hard.emb[it] else s.emb[it] })
        val len = FloatArray(s.lab.size) { if (it in bad) hl[it] else ln[it] }
        for (j in listOf(0.36f, 0.39f, 0.42f)) for (l in listOf(0f, 10f, 10.4f, 10.8f, 11.2f, 11.6f))
            measure("hard album, clear >= $l", mix, album, PeopleClusterer.Config(join = j), { len[it] >= l })
        for (w in listOf(0.34f, 0.38f, 0.42f, 0.46f)) for (m in listOf(0.04f, 0.08f, 0.12f))
            measure("hard, weak $w margin $m", mix, album, PeopleClusterer.Config(join = 0.39f, weakAssign = w, weakMargin = m), { len[it] >= 10.8f })
        // the same album with 3 different people per photo
        val mixed = album.toList().shuffled(rnd)
        val slot = HashMap<Int, Long>(); val used = HashMap<Long, HashSet<Int>>(); var ph = 0L
        for (i in mixed) { while ((used[ph]?.size ?: 0) >= 3 || used[ph]?.contains(s.lab[i]) == true) ph++; slot[i] = ph; used.getOrPut(ph) { HashSet() }.add(s.lab[i]) }
        for (j in listOf(0.36f, 0.39f, 0.42f, 0.45f)) measure("album, 3 per photo", s, album, PeopleClusterer.Config(join = j), photo = { slot[it]!! })
    }
}
