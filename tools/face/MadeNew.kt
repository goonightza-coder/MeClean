import com.meclean.app.face.PeopleClusterer
import com.meclean.app.face.PeopleClusterer.Config

/** A face for the sorter of now. */
fun made(f: F, held: Int, before: Int, not: IntArray = IntArray(0)) = PeopleClusterer.Face(f.photo, f.emb, f.clear, held, before, f.day, not, f.clarity)

fun sweeps(tests: Map<String, List<Album>>) {
    val b = Config()
    fun sweep(what: String, l: List<Pair<String, Config>>, k: Int) { println("########## $what"); for ((n, a) in tests) { println("== $n"); for ((t, c) in l) rounds(a, c, k).let { r -> println("%-26s ".format(t) + r[0].text()); println("%-26s ".format("  confirmed") + r[k].text()) } } }
    val l = ArrayList<Pair<String, Config>>()
    for (j in listOf(.38f, .40f, .42f)) for (n in listOf(.46f, .48f, .50f)) l.add("join $j name $n" to b.copy(join = j, name = n, guess = .39f))
    l.add("join .40 far .06" to b.copy(join = .40f, far = .06f, name = .48f, guess = .39f)); l.add("join .40 together .40" to b.copy(join = .40f, together = .40f, name = .48f, guess = .39f)); l.add("join .40 blur .02" to b.copy(join = .40f, blur = .02f, name = .48f, guess = .39f)); l.add("join .40 common .8" to b.copy(join = .40f, common = .8f, name = .48f, guess = .39f)); l.add("join .40 ask .28" to b.copy(join = .40f, ask = .28f, name = .48f, guess = .39f))
    sweep("together", l, 1)
}
