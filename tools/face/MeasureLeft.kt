import com.meclean.app.face.PeopleClusterer
import com.meclean.app.face.PeopleClusterer.Config
import kotlin.random.Random

/**
 * How many faces are left for the user, and how fast that pile goes away: every labelled face is with
 * the right person, with a wrong one, guessed, in a pile of alike faces, or alone. The user of these
 * tests opens "probably ..." of everybody, takes out the wrong ones and confirms the rest.
 */
class Out(val shown: IntArray, val guess: IntArray, val pile: IntArray)

class Tally(val name: String) {
    var n = 0; var right = 0; var wrong = 0; var gRight = 0; var gWrong = 0; var piled = 0; var pure = 0; var alone = 0
    var strangers = 0; var sNamed = 0; var sGuess = 0; var taps = 0; var fewRight = 0; var people = 0
    fun text(): String { fun p(x: Int, of: Int = n) = 100.0 * x / maxOf(1, of)
        return "%-34s of %5d: named %.1f%% (wrong %.2f%%) guessed %.1f%% (right %.0f%%) piled %.1f%% (pure %.0f%%) alone %.1f%% | strangers %d named %.1f%% guessed %.1f%% | taps %d".format(
            name, n, p(right + wrong), p(wrong, right + wrong), p(gRight + gWrong), p(gRight, gRight + gWrong), p(piled), p(pure, piled), p(alone), strangers, p(sNamed, strangers), p(sGuess, strangers), taps) }
}

fun tally(t: Tally, al: Album, o: Out): IntArray {
    val fs = al.faces; val np = (o.shown.maxOrNull() ?: -1) + 1
    val votes = Array(np) { HashMap<Int, Int>() }
    for (i in fs.indices) if (o.shown[i] >= 0 && fs[i].who >= 0) votes[o.shown[i]].merge(fs[i].who, if (fs[i].clear) 100 else 1, Int::plus)
    val major = IntArray(np) { votes[it].maxByOrNull { e -> e.value }?.key ?: -9 }
    val known = major.toHashSet(); val piles = HashMap<Int, HashMap<Int, Int>>()
    for (i in fs.indices) if (o.pile[i] >= 0 && fs[i].who >= 0) piles.getOrPut(o.pile[i]) { HashMap() }.merge(fs[i].who, 1, Int::plus)
    for (i in fs.indices) { val f = fs[i]; if (f.who < 0) continue
        t.n++; val ok = f.who in known; if (!ok) t.strangers++
        when {
            o.shown[i] >= 0 -> { if (major[o.shown[i]] == f.who) t.right++ else t.wrong++; if (!ok) t.sNamed++ }
            o.guess[i] >= 0 -> { if (major[o.guess[i]] == f.who) t.gRight++ else t.gWrong++; if (!ok) t.sGuess++ }
            o.pile[i] >= 0 -> { t.piled++; if (piles.getValue(o.pile[i]).maxByOrNull { it.value }!!.key == f.who) t.pure++ }
            else -> t.alone++
        } }
    return major
}

fun shownOf(fs: List<F>, c: IntArray, pOf: IntArray, np: Int, fixed: (Int) -> Boolean): IntArray {
    val ph = Array(np) { HashSet<Long>() }; for (i in fs.indices) if (c[i] >= 0) ph[pOf[c[i]]].add(fs[i].photo)
    return IntArray(fs.size) { if (c[it] < 0) -1 else pOf[c[it]].let { p -> if (ph[p].size >= 3 || fixed(p)) p else -1 } }
}

fun before(albums: List<Album>): Tally { val t = Tally("1.8"); for (al in albums) { val fs = al.faces
    val r = old18.PeopleClusterer().run(fs.map { old18.PeopleClusterer.Face(it.photo, it.emb, it.clear, day = it.day) }, emptyList(), emptyList(), emptyList())
    tally(t, al, Out(shownOf(fs, r.clusterOf, r.personOf, r.personSource.size) { false }, IntArray(fs.size) { -1 }, IntArray(fs.size) { -1 })) }; return t }

/** [rounds] times: confirm every guess. [refuse]: also remember the wrong ones. */
fun rounds(albums: List<Album>, cfg: Config, rounds: Int, refuse: Boolean = true): List<Tally> {
    val out = List(rounds + 1) { Tally("after $it rounds") }
    for (al in albums) { val fs = al.faces; val n = fs.size
        var held = IntArray(n) { -1 }; var before = IntArray(n) { -1 }; var clusters = listOf<Int>(); var fixed = BooleanArray(0); var not = Array(n) { IntArray(0) }; var taps = 0
        for (k in 0..rounds) {
            val r = PeopleClusterer(cfg).run(fs.indices.map { val f = fs[it]; PeopleClusterer.Face(f.photo, f.emb, f.clear, held[it], before[it], f.day, not[it]) }, clusters.map { PeopleClusterer.Cluster(it) }, fixed.map { PeopleClusterer.Person(it) }, emptyList())
            val np = r.personSource.size; val fx = BooleanArray(np) { r.personSource[it].let { s -> s >= 0 && fixed[s] } }
            val shown = shownOf(fs, r.clusterOf, r.personOf, np) { fx[it] }
            out[k].taps += taps
            val major = tally(out[k], al, Out(shown, r.guessOf, r.pileOf))
            if (k == rounds) break
            val c = r.clusterOf.copyOf(); val nn = Array(n) { i -> not[i].map { r.personMerged[it] }.filter { it >= 0 }.toIntArray() }
            for ((p, l) in (0 until n).filter { r.guessOf[it] >= 0 }.groupBy { r.guessOf[it] }) {
                val home = (0 until n).first { r.clusterOf[it] >= 0 && r.personOf[r.clusterOf[it]] == p }
                val good = l.filter { fs[it].who == major[p] }; taps += 2 + minOf(l.size - good.size, good.size)
                if (good.isNotEmpty()) fx[p] = true
                for (i in good) c[i] = r.clusterOf[home]
                if (refuse) for (i in l - good.toSet()) nn[i] = nn[i] + p
            }
            held = IntArray(n) { if (c[it] >= 0 && fx[r.personOf[c[it]]]) c[it] else -1 }
            before = IntArray(n) { if (c[it] >= 0) r.personOf[c[it]] else -1 }; clusters = r.personOf.toList(); fixed = fx; not = nn
        }
    }
    return out
}

fun leftTests(args: Array<String>): Map<String, List<Album>> {
    val h = args[0]; val family = set("$h/family.bin", true); val bad = set("$h/familybad.bin", true); val cfp = set("$h/cfp.bin"); val grow = set("$h/fgnet.bin")
    val rnd = Random(5); val tests = LinkedHashMap<String, List<Album>>()
    fun labelled(l: List<F>) = l.filter { it.who >= 0 }
    tests["family"] = listOf(Album("", labelled(family))); tests["bad photos"] = listOf(Album("", labelled(bad)))
    /** Half of the people are only passers-by: seen clearly at most once, but often small or blurred. */
    fun passers(l: List<F>, k: Int) = List(k) { val out = l.map { it.who }.distinct().let { w -> w.shuffled(rnd).take(w.size / 2) }.toHashSet(); val seen = HashSet<Int>()
        Album("", l.filter { it.who !in out || !it.clear || seen.add(it.who) }) }
    tests["bad, half passers-by"] = passers(labelled(bad), 8); tests["family, half passers-by"] = passers(labelled(family), 8)
    tests["side views, half passers-by"] = passers(cfp, 4); tests["growing up, half passers-by"] = passers(grow, 4)
    if (args.size > 1) { val lfw = load(args[1] + "/one.bin"); val hard = load(args[1] + "/hard.bin"); val hl = floats(args[1] + "/hardlen.bin"); val ln = floats(args[1] + "/len.bin")
        val by = lfw.lab.indices.groupBy { lfw.lab[it] }
        fun lf(i: Int, b: Boolean) = F(lfw.lab[i], i.toLong(), 14000 + rnd.nextInt(3000), (if (b) hl[i] else ln[i]) >= 10.8f, if (b) hard.emb[i] else lfw.emb[i])
        tests["40 friends, 1500 strangers"] = List(3) { Album("", (by.values.filter { it.size >= 10 }.shuffled(rnd).take(40).flatMap { it.shuffled(rnd).take(40) } + by.values.filter { it.size == 1 }.shuffled(rnd).take(1500).flatten()).map { lf(it, rnd.nextInt(2) == 0) }) } }
    return tests
}

fun main(args: Array<String>) {
    val tests = leftTests(args)
    println("########## what is left")
    for ((n, a) in tests) { println("== $n: clear %.0f%%".format(100.0 * a.sumOf { x -> x.faces.count { it.clear } } / a.sumOf { it.faces.size })); println(before(a).text()); rounds(a, Config(), 3).forEach { println(it.text()) } }
    if (args.size > 2) { val b = Config()
        fun sweep(what: String, l: List<Pair<String, Config>>, k: Int, refuse: Boolean = true) { println("########## $what"); for ((n, a) in tests) { println("== $n"); for ((t, c) in l) println("%-16s ".format(t) + rounds(a, c, k, refuse)[k].text()) } }
        sweep("bars for naming", listOf(.22f, .26f, .30f, .34f, .38f).flatMap { x -> listOf(.02f, .04f, .07f, .10f).map { m -> "$x $m" to b.copy(name = x, nameMargin = m) } }, 0)
        sweep("bars for guessing", listOf(.10f, .14f, .18f, .22f).flatMap { x -> listOf(0f, .01f, .03f).map { m -> "$x $m" to b.copy(guess = x, guessMargin = m) } }, 0)
        sweep("piles", listOf(.24f, .28f, .32f, .36f, .40f).map { "$it" to b.copy(pile = it) }, 0)
        sweep("not remembering", listOf("chosen" to b), 2, false) }
}
