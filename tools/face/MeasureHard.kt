import com.meclean.app.face.PeopleClusterer
import com.meclean.app.face.PeopleClusterer.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/** One face of a test album. [who] < 0 = nobody knows. */
class F(val who: Int, val photo: Long, val day: Int, val clear: Boolean, val emb: FloatArray)
class Album(val name: String, val faces: List<F>)

fun set(f: String, dayIsMinute: Boolean = false): List<F> {
    val b = ByteBuffer.wrap(File(f).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    val n = b.int; val d = b.int; val extra = b.int + b.int
    return List(n) {
        val l = b.int; val p = b.int; val t = b.int; val c = b.int; b.int; b.int; b.float; b.float
        val e = FloatArray(d) { b.float }; b.position(b.position() + extra * 4)
        F(l, p.toLong(), if (dayIsMinute) t / 1440 else t, c == 1, e)
    }
}

class Sum { var tp = 0L; var pp = 0L; var gp = 0L; var bp = 0.0; var br = 0.0; var n = 0; var shown = 0; var real = 0; var mixed = 0; var split = 0; var weak = 0; var weakGiven = 0; var weakRight = 0; var ask = 0; var yes = 0; var ms = 0L
    fun p() = 100 * bp / n; fun r() = 100 * br / n; fun f() = 2 * p() * r() / (p() + r()) }
fun two(n: Int) = n.toLong() * (n - 1) / 2

typealias Sorter = (List<F>) -> Triple<IntArray, IntArray, List<Pair<Int, Int>>>
fun sorter(cfg: Config): Sorter = { a ->
    val r = PeopleClusterer(cfg).run(a.map { PeopleClusterer.Face(it.photo, it.emb, it.clear, day = it.day) }, emptyList(), emptyList(), emptyList())
    Triple(r.clusterOf, r.personOf, r.questions.map { it.personA to it.personB })
}
val old: Sorter = { a ->
    val r = old17.PeopleClusterer().run(a.map { old17.PeopleClusterer.Face(it.photo, it.emb, it.clear) }, emptyList(), emptyList(), emptyList())
    Triple(r.clusterOf, r.personOf, r.questions.map { it.personA to it.personB })
}

fun judge(albums: List<Album>, s: Sorter): Sum {
    val o = Sum()
    for (al in albums) {
        val t = System.nanoTime(); val (c, pOf, asks) = s(al.faces); o.ms += (System.nanoTime() - t) / 1000000
        val inter = HashMap<Pair<Int, Int>, Int>(); val a = HashMap<Int, Int>(); val b = HashMap<Int, Int>()
        for (i in al.faces.indices) { val f = al.faces[i]; if (f.who < 0 || !f.clear) continue; inter.merge(c[i] to f.who, 1, Int::plus); a.merge(c[i], 1, Int::plus); b.merge(f.who, 1, Int::plus) }
        o.tp += inter.values.sumOf { two(it) }; o.pp += a.values.sumOf { two(it) }; o.gp += b.values.sumOf { two(it) }
        for ((k, v) in inter) { o.bp += v.toDouble() * v / a[k.first]!!; o.br += v.toDouble() * v / b[k.second]!!; o.n += v }
        val major = a.keys.associateWith { x -> inter.filterKeys { it.first == x }.maxByOrNull { it.value }!!.key.second }
        for ((x, n) in a) if (n >= 3) { o.shown++; if (n - inter[x to major[x]!!]!! > maxOf(0.05 * n, 0.0)) o.mixed++ }
        o.real += b.count { it.value >= 3 }
        for (i in al.faces.indices) { val f = al.faces[i]; if (f.who < 0 || f.clear || (b[f.who] ?: 0) < 2) continue; o.weak++; if (c[i] >= 0) { o.weakGiven++; if (major[c[i]] == f.who) o.weakRight++ } }
        for ((x, y) in asks.take(10)) { val m = major[pOf.indexOf(x)]; val k = major[pOf.indexOf(y)]; if (m != null && k != null) { o.ask++; if (m == k) o.yes++ } }
    }
    return o
}
fun line(tag: String, o: Sum) = println("%-46s B3 P %.2f R %.2f F %.2f | pair P %.2f R %.2f | people %d of %d mixed %d | weak given %.0f%% right %.1f%% | ask %d yes %d | %d ms".format(
    tag, o.p(), o.r(), o.f(), 100.0 * o.tp / maxOf(1, o.pp), 100.0 * o.tp / o.gp, o.shown, o.real, o.mixed, 100.0 * o.weakGiven / maxOf(1, o.weak), 100.0 * o.weakRight / maxOf(1, o.weakGiven), o.ask, o.yes, o.ms))

fun main(args: Array<String>) {
    val family = set(args[0] + "/family.bin", true); val grow = set(args[0] + "/fgnet.bin"); val cfp = set(args[0] + "/cfp.bin")
    val lfw = load(args[1] + "/one.bin"); val hard = load(args[1] + "/hard.bin"); val hl = floats(args[1] + "/hardlen.bin"); val ln = floats(args[1] + "/len.bin")
    val rnd = Random(11)
    val byLfw = lfw.lab.indices.groupBy { lfw.lab[it] }
    fun lf(i: Int, bad: Boolean, t: Int) = F(lfw.lab[i], 1_000_000L + i, t, (if (bad) hl[i] else ln[i]) >= 10.8f, if (bad) hard.emb[i] else lfw.emb[i])
    val many = byLfw.values.filter { it.size >= 20 }.shuffled(rnd).take(25).flatMap { it.shuffled(rnd).take(80) } + byLfw.values.filter { it.size in 4..19 }.shuffled(rnd).take(60).flatten() + byLfw.values.filter { it.size == 1 }.shuffled(rnd).take(600).flatten()
    val tests = LinkedHashMap<String, List<Album>>()
    tests["family"] = listOf(Album("family", family))
    // the family as someone sees it after a few weeks: 10 cuts of 60..200 photos
    val ph = family.map { it.photo }.distinct()
    tests["family, part"] = List(10) { k -> val n = 60 + 15 * k; val a = rnd.nextInt(ph.size - n); val keep = ph.subList(a, a + n).toHashSet(); Album("", family.filter { it.photo in keep }) }
    val who = grow.map { it.who }.distinct(); val cw = cfp.map { it.who }.distinct()
    tests["growing up"] = List(8) { val w = who.shuffled(rnd).take(12).toHashSet(); val c = cw.shuffled(rnd).take(30).toHashSet()
        Album("", grow.filter { it.who in w } + cfp.filter { it.who in c }.map { F(it.who + 10000, it.photo + 100000, it.day + 9000, it.clear, it.emb) }) }
    tests["adults"] = listOf(Album("", many.map { lf(it, rnd.nextInt(4) == 0, 14000 + rnd.nextInt(3000)) }))
    tests["few people"] = List(12) { k -> val w = byLfw.values.filter { it.size >= 10 }.shuffled(rnd).take(1 + k % 4); Album("", w.flatMap { it.take(30) }.map { lf(it, false, 14000 + rnd.nextInt(3000)) }) }
    tests["everyone in LFW"] = listOf(Album("", lfw.lab.indices.map { lf(it, false, 14000 + rnd.nextInt(3000)) }))
    val quick = tests.keys - "everyone in LFW"
    println("########## 1.7"); for ((n, a) in tests) line(n, judge(a, old))
    println("########## now"); for ((n, a) in tests) line(n, judge(a, sorter(Config())))
    fun sweep(tag: String, cfgs: List<Pair<String, Config>>) { println("########## $tag"); for ((c, x) in cfgs) { val r = quick.map { judge(tests[it]!!, sorter(x)) }
        println("%-26s ".format(c) + r.mapIndexed { i, o -> "%s P %.1f R %.1f mix %d ask %d/%d w %.0f/%.1f".format(quick.elementAt(i), o.p(), o.r(), o.mixed, o.yes, o.ask, 100.0 * o.weakGiven / maxOf(1, o.weak), 100.0 * o.weakRight / maxOf(1, o.weakGiven)) }.joinToString(" | ")) } }
    val b = Config(); val none = 9f
    sweep("common x join, no favourites", listOf(0f, 0.3f, 0.5f, 0.7f, 1f).flatMap { c -> listOf(0.28f, 0.32f, 0.36f, 0.40f, 0.44f, 0.48f, 0.52f).map { j -> "common $c join $j" to b.copy(common = c, join = j, favourite = none) } })
    sweep("window", listOf(180, 360, 550, 900, 1500, 100000).flatMap { w -> listOf(0.36f, 0.40f).map { j -> "window $w join $j" to b.copy(window = w, join = j, favourite = none) } })
    sweep("favourites", listOf(0.20f, 0.25f, 0.30f).flatMap { f -> listOf(0.08f, 0.12f, 0.16f, 0.20f).map { m -> "fav $f margin $m" to b.copy(favourite = f, favouriteMargin = m) } })
    sweep("weak", listOf(0.25f, 0.30f, 0.35f).flatMap { f -> listOf(0.05f, 0.08f, 0.12f).map { m -> "weak $f margin $m" to b.copy(weakAssign = f, weakMargin = m) } })
}
