import com.meclean.app.face.PeopleClusterer
import com.meclean.app.face.PeopleClusterer.Config

/** A face for the sorter of now. */
fun made(f: F, held: Int, before: Int, not: IntArray = IntArray(0)) = PeopleClusterer.Face(f.photo, f.emb, f.clear, held, before, f.day, not, f.clarity)

fun sweeps(tests: Map<String, List<Album>>) {
    val b = Config()
    fun sweep(what: String, l: List<Pair<String, Config>>, k: Int) { println("########## $what"); for ((n, a) in tests) { println("== $n"); for ((t, c) in l) println("%-10s ".format(t) + rounds(a, c, k)[k].text()) } }
    sweep("bar for naming", listOf(.40f, .43f, .46f, .50f, .54f).map { "$it" to b.copy(name = it) }, 0)
    sweep("bar for guessing", listOf(.26f, .30f, .35f, .40f).map { "$it" to b.copy(guess = it) }, 1)
    sweep("speaking together", listOf(.35f, .40f, .45f, .50f, .55f, 9f).map { "$it" to b.copy(together = it) }, 0)
    sweep("blur", listOf(0f, .02f, .03f, .04f).map { "$it" to b.copy(blur = it) }, 0)
    sweep("piles", listOf(.28f, .32f, .36f, .40f, .44f).map { "$it" to b.copy(pile = it) }, 0)
}
