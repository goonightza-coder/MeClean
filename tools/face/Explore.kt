import com.meclean.app.face.PeopleClusterer
import com.meclean.app.face.PeopleClusterer.Config
import java.io.File
import kotlin.math.max
import kotlin.math.sqrt

fun top(e: FloatArray, g: List<FloatArray>, skip: Int = -1): FloatArray { // mean, top3, tenth, max
    val s = FloatArray(g.size) { if (it == skip) -9f else PeopleClusterer.dot(e, g[it]) }; s.sortDescending(); val n = if (skip >= 0) g.size - 1 else g.size
    fun m(k: Int): Float { var x = 0f; for (i in 0 until k) x += s[i]; return x / k }
    return floatArrayOf(m(n), m(minOf(3, n)), m(minOf(n, max(3, n / 10))), s[0]) }
fun main(args: Array<String>) {
    val out = File("/tmp/left.csv").printWriter(); val kinds = listOf("mean", "top3", "tenth", "max", "mt")
    out.println("test,album,who,p,ok,known,clear,q,n,day," + kinds.joinToString(",") { "s_$it,m_$it,zx_$it,zp_$it,self_$it,ok_$it" })
    for ((name, albums) in leftTests(args)) for ((ai, al) in albums.withIndex()) {
        val fs = al.faces; val pf = fs.map { PeopleClusterer.Face(it.photo, it.emb, it.clear, day = it.day) }
        val pc = PeopleClusterer(Config(name = 9f, guess = 9f, pile = 0.99f)); val r = pc.run(pf, emptyList(), emptyList(), emptyList())
        val E = pc.withoutCommon(pf, fs.indices.filter { fs[it].clear }.toIntArray()) { false }
        val shown = shownOf(fs, r.clusterOf, r.personOf, r.personSource.size) { false }
        val people = fs.indices.filter { shown[it] >= 0 }.groupBy { shown[it] }.toList(); if (people.size < 3) continue
        val gal = people.map { p -> p.second.map { E[it] } }; val ph = people.map { p -> p.second.map { fs[it].photo }.toHashSet() }
        val major = people.map { p -> p.second.groupingBy { fs[it].who }.eachCount().maxByOrNull { it.value }!!.key }
        fun all(e: FloatArray, g: List<FloatArray>, skip: Int = -1) = top(e, g, skip).let { it + (it[0] + it[1]) / 2 }
        val rnd = java.util.Random(1); val cohort = people.indices.flatMap { k -> people[k].second.shuffled(rnd).take(6).map { k to E[it] } }.shuffled(rnd).take(400)
        val mu = Array(people.size) { FloatArray(5) }; val sd = Array(people.size) { FloatArray(5) }; val self = Array(people.size) { FloatArray(5) }
        for (k in people.indices) { val o = cohort.filter { it.first != k && major[it.first] != major[k] }.map { all(it.second, gal[k]) }
            for (d in 0 until 5) { mu[k][d] = o.map { it[d] }.average().toFloat(); sd[k][d] = sqrt(o.map { (it[d] - mu[k][d]) * (it[d] - mu[k][d]) }.average()).toFloat() }
            val own = gal[k].indices.shuffled(rnd).take(40).map { all(gal[k][it], gal[k], it) }; for (d in 0 until 5) self[k][d] = own.map { it[d] }.average().toFloat() }
        for (i in fs.indices) { if (shown[i] >= 0 || fs[i].who < 0) continue
            val may = people.indices.filter { fs[i].photo !in ph[it] }; if (may.size < 3) continue
            val sc = may.map { all(E[i], gal[it]) }; val b = StringBuilder(); var best = 0
            for (d in listOf(4, 0, 1, 2, 3)) { val o = may.indices.sortedByDescending { sc[it][d] }; if (d == 4) best = o[0] }
            val known = fs[i].who in major
            b.append("${name.replace(",", "")},$ai,${fs[i].who},${may[best]},${if (major[may[best]] == fs[i].who) 1 else 0},${if (known) 1 else 0},${if (fs[i].clear) 1 else 0},${fs[i].quality},${gal[may[best]].size},${if (fs[i].day > 0) people[may[best]].second.minOf { kotlin.math.abs(fs[it].day - fs[i].day) } else 9999}")
            for (d in 0 until 5) { val o = may.indices.sortedByDescending { sc[it][d] }; val x = o[0]; val k = may[x]; val s = sc[x][d]; val rest = o.drop(1).map { sc[it][d] }; val m = rest.average().toFloat(); val v = sqrt(rest.map { (it - m) * (it - m) }.average()).toFloat()
                b.append(",$s,${s - sc[o[1]][d]},${(s - m) / max(v, .03f)},${(s - mu[k][d]) / sd[k][d]},${s - self[k][d]},${if (major[k] == fs[i].who) 1 else 0}") }
            out.println(b) }
    }
    out.close()
}
