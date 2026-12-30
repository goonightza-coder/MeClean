import com.meclean.app.face.PeopleClusterer
import com.meclean.app.face.PeopleClusterer.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/** One face of a test album. [who] < 0 = nobody knows. */
class F(val who: Int, val photo: Long, val day: Int, val clear: Boolean, val emb: FloatArray, val clarity: Float = 10.8f, val bad: Boolean = false)
class Album(val name: String, val faces: List<F>)

fun set(f: String, dayIsMinute: Boolean = false): List<F> {
    val b = ByteBuffer.wrap(File(f).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    val n = b.int; val d = b.int; val extra = b.int + b.int + b.int
    return List(n) {
        val l = b.int; val p = b.int; val t = b.int; val c = b.int; b.int; val age = b.int; val len = b.float; val front = b.float; val score = b.float; val size = b.float
        val e = FloatArray(d) { b.float }; b.position(b.position() + extra * 4)
F(l, p.toLong(), if (dayIsMinute) t / 1440 else t, c == 1, e, len, age == 1)
    }
}

class Sum { var tp = 0L; var pp = 0L; var gp = 0L; var bp = 0.0; var br = 0.0; var n = 0; var shown = 0; var real = 0; var mixed = 0; var split = 0; var weak = 0; var weakGiven = 0; var weakRight = 0; var ask = 0; var yes = 0; var ms = 0L
    fun p() = 100 * bp / n; fun r() = 100 * br / n; fun f() = 2 * p() * r() / (p() + r()) }
fun two(n: Int) = n.toLong() * (n - 1) / 2

typealias Sorter = (List<F>) -> Triple<IntArray, IntArray, List<Pair<Int, Int>>>
fun sorter(cfg: Config): Sorter = { a ->
    val r = PeopleClusterer(cfg).run(a.map { made(it, -1, -1) }, emptyList(), emptyList(), emptyList())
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

/** The same after a user has truthfully answered the first [perRound] questions, [rounds] times. */
fun answered(albums: List<Album>, cfg: Config, rounds: Int, perRound: Int): Sum {
    val counts = IntArray(2)
    val done = albums.map { al ->
        val n = al.faces.size
        var person = IntArray(n) { -1 } // the person of every face after the last sort
        var held = IntArray(n) { -1 } // its cluster, when it must stay
        var clusters = listOf<Int>(); var fixed = BooleanArray(0); var apart = HashSet<Pair<Int, Int>>(); var cOf = IntArray(n) { -1 }
        for (round in 0..rounds) {
            val merged: IntArray; val pOf: IntArray; val asks: List<Pair<Int, Int>>; val src: IntArray
            val r = PeopleClusterer(cfg).run(al.faces.indices.map { made(al.faces[it], held[it], person[it]) }, clusters.map { PeopleClusterer.Cluster(it) }, fixed.map { PeopleClusterer.Person(it) }, apart)
            cOf = r.clusterOf; pOf = r.personOf; merged = r.personMerged; asks = r.questions.map { it.personA to it.personB }; src = r.personSource
            val np = src.size; val fx = BooleanArray(np) { src[it] >= 0 && fixed[src[it]] }
            val ap = HashSet<Pair<Int, Int>>(); for ((a, b) in apart) if (merged[a] >= 0 && merged[b] >= 0) ap.add(merged[a] to merged[b])
            person = IntArray(n) { if (cOf[it] >= 0) pOf[cOf[it]] else -1 }
            val owner = pOf.copyOf(); val to = IntArray(np) { it }
            val heldPersons = HashSet<Int>(); for (p in 0 until np) if (fx[p]) heldPersons.add(p); for ((a, b) in ap) { heldPersons.add(a); heldPersons.add(b) }
            if (round < rounds) {
                val truth = (0 until np).map { p -> al.faces.indices.filter { person[it] == p && al.faces[it].who >= 0 }.groupingBy { al.faces[it].who }.eachCount().maxByOrNull { it.value }?.key ?: (-5 - p) }
                for ((a, b) in asks.take(perRound)) {
                    var x = a; while (to[x] != x) x = to[x]; var y = b; while (to[y] != y) y = to[y]
                    if (x == y) continue
                    counts[0]++; heldPersons.add(x); heldPersons.add(y)
                    if (truth[a] == truth[b]) { counts[1]++; to[y] = x; fx[x] = true; for (q in ap.toList()) if (q.first == y || q.second == y) { ap.remove(q); ap.add((if (q.first == y) x else q.first) to (if (q.second == y) x else q.second)) } } else ap.add(x to y)
                }
            }
            fun root(p: Int): Int { var x = p; while (to[x] != x) x = to[x]; return x }
            for (c in owner.indices) owner[c] = root(owner[c])
            person = IntArray(n) { if (person[it] >= 0) root(person[it]) else -1 }
            // the new sorter holds only what the user touched
            held = IntArray(n) { if (cOf[it] >= 0 && person[it] in heldPersons) cOf[it] else -1 }
            clusters = owner.toList(); fixed = fx; apart = ap.filter { it.first != it.second }.toHashSet()
        }
        Album(al.name, al.faces) to person
    }
    var k = 0
    return judge(done.map { it.first }) { val p = done[k++].second; Triple(p, IntArray((p.maxOrNull() ?: 0) + 1) { it }, emptyList()) }.also { it.ask = counts[0]; it.yes = counts[1] }
}

fun hardTests(h: String): Map<String, List<Album>> {
    val family = set("$h/family.bin", true); val grow = set("$h/fgnet.bin"); val cfp = set("$h/cfp.bin"); val lfw = set("$h/lfw.bin")
    val rnd = Random(11); val tests = LinkedHashMap<String, List<Album>>()
    tests["family"] = listOf(Album("family", family))
    // the family as someone sees it after a few weeks: 10 cuts of 60..200 photos
    val ph = family.map { it.photo }.distinct()
    tests["family, part"] = List(10) { k -> val n = 60 + 15 * k; val a = rnd.nextInt(ph.size - n); val keep = ph.subList(a, a + n).toHashSet(); Album("", family.filter { it.photo in keep }) }
    val who = grow.map { it.who }.distinct().sorted(); val cw = cfp.map { it.who }.distinct().sorted()
    tests["growing up"] = List(8) { val w = who.shuffled(rnd).take(12).toHashSet(); val c = cw.shuffled(rnd).take(30).toHashSet()
        Album("", grow.filter { it.who in w } + cfp.filter { it.who in c }.map { F(it.who + 10000, it.photo + 100000, it.day + 9000, it.clear, it.emb, it.clarity) }) }
    val good = lfw.filter { !it.bad }.groupBy { it.who }.toSortedMap(); val bad = lfw.filter { it.bad }.groupBy { it.who }
    fun mix(w: Int, most: Int, part: Int): List<F> { val b = bad[w].orEmpty().shuffled(rnd).take(most); val g = good.getValue(w).take(most); return g.filterIndexed { i, _ -> i % part != 0 } + b.filterIndexed { i, _ -> i % part == 0 } }
    tests["adults"] = listOf(Album("", good.keys.filter { good.getValue(it).size >= 20 }.shuffled(rnd).take(25).flatMap { mix(it, 40, 4) } + good.keys.filter { good.getValue(it).size in 4..19 }.shuffled(rnd).take(60).flatMap { mix(it, 19, 4) } + good.keys.filter { good.getValue(it).size == 1 }.shuffled(rnd).take(600).flatMap { mix(it, 1, 9) }))
    tests["few people"] = List(12) { k -> val w = good.keys.filter { good.getValue(it).size >= 10 }.shuffled(rnd).take(1 + k % 4); Album("", w.flatMap { good.getValue(it).take(30) }) }
    return tests
}

fun main(args: Array<String>) {
    val tests = hardTests(args[0]); val b = Config()
    println("########## " + args[1]); for ((n, a) in tests) line(n, judge(a, sorter(b)))
    for ((n, a) in tests) line("$n, 10 answers", answered(a, b, 1, 10))
    for ((n, a) in tests) line("$n, 30 answers", answered(a, b, 3, 10))
    if (args.size < 3) return
    fun show(c: String, r: List<Sum>) = println("%-16s ".format(c) + r.mapIndexed { i, o -> "%s P %.1f R %.1f mix %d ask %d/%d w %.0f/%.1f".format(tests.keys.elementAt(i), o.p(), o.r(), o.mixed, o.yes, o.ask, 100.0 * o.weakGiven / maxOf(1, o.weak), 100.0 * o.weakRight / maxOf(1, o.weakGiven)) }.joinToString(" | "))
    println("########## around the chosen numbers")
    for ((c, x) in listOf("chosen" to b, "join .34" to b.copy(join = .34f), "join .36" to b.copy(join = .36f), "join .40" to b.copy(join = .40f), "join .42" to b.copy(join = .42f), "ask .22" to b.copy(ask = .22f), "ask .30" to b.copy(ask = .30f), "common .5" to b.copy(common = .5f), "common .9" to b.copy(common = .9f), "window 1000" to b.copy(window = 1000))) show(c, tests.values.map { judge(it, sorter(x)) })
    println("########## time of a big album")
    for (n in listOf(5000, 20000, 40000)) { val r = java.util.Random(1); fun u() = FloatArray(128) { r.nextGaussian().toFloat() }.also { PeopleClusterer.normalize(it) }
        val c = List(300) { u() }; val f = List(n) { val k = if (r.nextInt(4) == 0) u() else c[r.nextInt(300)]; F(0, (it / 2).toLong(), 12000 + r.nextInt(3600), r.nextInt(3) > 0, FloatArray(128) { d -> k[d] + r.nextGaussian().toFloat() * 0.07f }.also { PeopleClusterer.normalize(it) }) }
        val t = System.nanoTime(); sorter(b)(f); println("$n faces ${(System.nanoTime() - t) / 1000000} ms") }
}
