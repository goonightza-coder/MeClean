import com.meclean.app.face.PeopleClusterer

/** A face for the sorter of 1.9 to 1.11. */
fun made(f: F, held: Int, before: Int, not: IntArray = IntArray(0)) = PeopleClusterer.Face(f.photo, f.emb, f.clear, held, before, f.day, not)
fun sweeps(tests: Map<String, List<Album>>) {}
