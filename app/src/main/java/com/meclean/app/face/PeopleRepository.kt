package com.meclean.app.face

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.meclean.app.MeCleanApp
import com.meclean.app.model.MediaImage
import com.meclean.app.scan.MediaStoreReader
import com.meclean.app.ui.Permissions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Someone in the photos. [photos] = newest first. */
data class Person(
    val id: Long,
    val name: String?,
    val number: Int,
    val cover: FaceRow,
    val photos: List<Long>,
) {
    val label: String get() = name ?: "คนที่ $number"
}

/** "คนเดียวกันไหม?" [percent] = how alike, on a scale where the app joins by itself above 95. */
data class SameQuestion(val a: Person, val b: Person, val percent: Int)

/** What the people screens show. */
data class PeopleData(
    val loaded: Boolean = false,
    val people: List<Person> = emptyList(),
    val questions: List<SameQuestion> = emptyList(),
    /** Faces that belong to nobody shown: small, blurred, turned away, or seen once or twice. */
    val unsure: List<FaceRow> = emptyList(),
    val photos: Map<Long, MediaImage> = emptyMap(),
    /** Photo -> the shown people in it. */
    val whoIsIn: Map<Long, Set<Long>> = emptyMap(),
    /** Photos with exactly one face. */
    val alone: Set<Long> = emptySet(),
    /** Photos already looked at / not yet looked at. */
    val checked: Int = 0,
    val waiting: Int = 0,
)

enum class PeoplePhase { IDLE, WAITING, FACES, GROUPING, DONE, STOPPED, ERROR }

data class PeopleProgress(
    val phase: PeoplePhase = PeoplePhase.IDLE,
    val done: Int = 0,
    val total: Int = 0,
    val faces: Int = 0,
    val startedMs: Long = 0L,
    val message: String? = null,
) {
    val running: Boolean get() = phase == PeoplePhase.WAITING || phase == PeoplePhase.FACES || phase == PeoplePhase.GROUPING
}

/**
 * "คนในรูป": finds the faces in the photos and keeps them sorted into people. Lives as long as the
 * process; PeopleService keeps the process alive while [progress] is running. Nothing here uses
 * the network. Off until the user turns it on.
 */
class PeopleRepository(private val app: MeCleanApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    /** Raised by every start: a stopped scan that still finishes must not report over the new one. */
    private val runs = AtomicInteger(0)

    /** One writer at a time: the scan's grouping, an answer of the user, a wipe. */
    private val lock = Mutex()
    @Volatile private var db = FaceDb(app)
    val crops = FaceCrops(app)

    private val prefs = app.getSharedPreferences("meclean_people", 0)
    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _data = MutableStateFlow(PeopleData())
    val data: StateFlow<PeopleData> = _data.asStateFlow()

    private val _progress = MutableStateFlow(PeopleProgress())
    val progress: StateFlow<PeopleProgress> = _progress.asStateFlow()

    val isRunning: Boolean get() = job?.isActive == true

    // ---------------------------------------------------------------- scan

    /** Call while the app is on screen (the caller starts PeopleService right after). */
    fun start() {
        if (isRunning) return
        prefs.edit().putBoolean("enabled", true).apply()
        _enabled.value = true
        _progress.value = PeopleProgress(PeoplePhase.WAITING, startedMs = System.currentTimeMillis())
        skipped.clear()
        val previous = job
        val me = runs.incrementAndGet()
        job = scope.launch {
            previous?.join() // a stopped scan may still be sorting
            _progress.value = PeopleProgress(PeoplePhase.WAITING, startedMs = System.currentTimeMillis())
            try {
                findFaces()
                group()
                _progress.update { it.copy(phase = PeoplePhase.DONE) }
            } catch (e: CancellationException) {
                // stopped by the user: still show what was found so far
                withContext(NonCancellable) {
                    if (_enabled.value) try {
                        group(show = runs.get() == me)
                    } catch (x: Throwable) {
                        // the faces are saved; the next scan sorts them
                    }
                    if (runs.get() == me) _progress.update { it.copy(phase = PeoplePhase.STOPPED) }
                }
                throw e
            } catch (e: Throwable) {
                _progress.update { it.copy(phase = PeoplePhase.ERROR, message = e.message ?: e.javaClass.simpleName) }
                withContext(NonCancellable) { reload() }
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    /** The photos of the folders that are switched on in the settings. */
    private fun wanted(all: List<MediaImage>): List<MediaImage> {
        val off = app.settings.state.value.excludedBuckets
        return all.filter { it.bucket !in off && it.sizeBytes > 0 && it.mime != "image/svg+xml" }
    }

    private suspend fun findFaces() {
        // both scans together would fight for memory and cores
        while (app.scanRepo.isRunning) delay(1000)
        val everything = MediaStoreReader.queryImages(app, emptySet())
        val all = wanted(everything)
        val known = db.photos()
        if (Permissions.mediaGranted(app)) {
            val alive = everything.mapTo(HashSet()) { it.id }
            val gone = known.keys.filter { it !in alive }
            // most photos gone at once = a memory card was taken out or MediaStore could not be read
            if (gone.isNotEmpty() && (gone.size < 200 || gone.size * 3 < known.size)) lock.withLock { db.forgetPhotos(gone) }
        }
        val todo = all.filter { known[it.id] != (it.dateModifiedSec to it.sizeBytes) }.sortedByDescending { it.dateTakenMs }
        val began = System.currentTimeMillis()
        _progress.value = PeopleProgress(PeoplePhase.FACES, 0, todo.size, 0, began)
        if (todo.isEmpty()) return
        val cores = Runtime.getRuntime().availableProcessors()
        val done = AtomicInteger(0)
        val faces = AtomicInteger(0)
        // decoding runs ahead on its own threads; one thread owns the models
        FaceNets(app, min(4, max(1, cores / 2))).use { nets ->
            coroutineScope {
                val queue = Channel<Pair<MediaImage, android.graphics.Bitmap?>>(2)
                val next = AtomicInteger(0)
                val readers = List(if (cores >= 6) 3 else 2) {
                    launch(Dispatchers.IO) {
                        while (isActive) {
                            val img = todo.getOrNull(next.getAndIncrement()) ?: break
                            while (app.scanRepo.isRunning) delay(1000)
                            queue.send(img to FacePhoto.load(app.contentResolver, Uri.parse(img.uri), SIDE))
                        }
                    }
                }
                launch {
                    readers.forEach { it.join() }
                    queue.close()
                }
                for ((img, bmp) in queue) {
                    val found = if (bmp == null) emptyList() else try {
                        read(nets, bmp)
                    } finally {
                        bmp.recycle()
                    }
                    lock.withLock { db.putPhoto(img.id, img.dateModifiedSec, img.sizeBytes, found) }
                    faces.addAndGet(found.size)
                    val n = done.incrementAndGet()
                    if (n % 5 == 0 || n == todo.size) _progress.update { it.copy(done = n, faces = faces.get()) }
                }
            }
        }
    }

    private fun read(nets: FaceNets, bmp: android.graphics.Bitmap): List<FaceDb.NewFace> {
        val out = ArrayList<FaceDb.NewFace>()
        for (f in nets.detect(bmp).take(MAX_FACES)) {
            val size = min(f.width, f.height)
            if (size < MIN_SIZE) continue
            val r = nets.read(bmp, f) ?: continue
            val front = FaceMath.frontal(f.points)
            val clear = size >= CLEAR_SIZE && f.score >= CLEAR_SCORE && front >= CLEAR_FRONT && r.clarity >= CLEAR_LENGTH
            // for choosing the picture that stands for a person
            val quality = f.score * (0.35f + 0.65f * front) * min(1f, size / 160f) * ((r.clarity - 8f) / 5f).coerceIn(0.1f, 1f)
            out.add(FaceDb.NewFace(f, bmp.width, bmp.height, quality, clear, r.emb))
        }
        return out
    }

    // ---------------------------------------------------------------- grouping

    /** Sorts every face into people, starting from what is already known, and saves it. */
    private suspend fun group(show: Boolean = true) {
        if (show) _progress.update { it.copy(phase = PeoplePhase.GROUPING) }
        lock.withLock {
            val rows = db.faces()
            val embs = db.embeddings()
            val faces = rows.filter { it.id in embs }
            val clusters = db.clusters().entries.toList()
            val persons = db.persons()
            val cIndex = HashMap<Long, Int>().apply { clusters.forEachIndexed { i, c -> put(c.key, i) } }
            val pIndex = HashMap<Long, Int>().apply { persons.forEachIndexed { i, p -> put(p.id, i) } }
            val usable = clusters.all { it.value in pIndex }
            val r = PeopleClusterer(PeopleClusterer.Config(threads = min(4, Runtime.getRuntime().availableProcessors()))).run(
                faces.map { PeopleClusterer.Face(it.photo, embs.getValue(it.id), it.clear, if (usable) cIndex[it.cluster] ?: -1 else -1) },
                if (usable) clusters.map { PeopleClusterer.Cluster(pIndex.getValue(it.value)) } else emptyList(),
                persons.map { PeopleClusterer.Person(it.fixed) },
                db.apart().mapNotNull { (a, b) -> (pIndex[a] ?: return@mapNotNull null) to (pIndex[b] ?: return@mapNotNull null) },
            )
            db.tx { d ->
                val personId = LongArray(r.personSource.size) { i -> r.personSource[i].let { if (it >= 0) persons[it].id else db.newPerson(d, false) } }
                // people that were joined: names never clash (two named people are not joined)
                for (i in persons.indices) {
                    val to = r.personMerged[i]
                    if (to >= 0 && personId[to] != persons[i].id) db.mergePersons(d, persons[i].id, personId[to])
                }
                val clusterId = LongArray(r.clusterSource.size) { i ->
                    r.clusterSource[i].let { if (it >= 0 && usable) clusters[it].key else db.newCluster(d, personId[r.personOf[i]]) }
                }
                val moved = HashMap<Long, ArrayList<Long>>()
                for (i in faces.indices) {
                    val c = r.clusterOf[i].let { if (it >= 0) clusterId[it] else 0L }
                    if (c != faces[i].cluster) moved.getOrPut(c) { ArrayList() }.add(faces[i].id)
                }
                for ((c, f) in moved) db.setCluster(d, f, c)
                d.delete("question", null, null)
                for (q in r.questions.take(MAX_QUESTIONS)) db.putQuestion(d, personId[q.personA], personId[q.personB], alike(q.score, r.joinUsed))
                db.tidy(d)
                number(d)
            }
        }
        reload()
        crops.keepOnly(db.faces().mapTo(HashSet()) { it.id })
    }

    private fun alike(score: Float, bar: Float): Float {
        val ask = PeopleClusterer.Config().ask
        return ((score - ask) / max(0.01f, bar - ask)).coerceIn(0f, 0.98f) * 0.4f + 0.55f
    }

    /** Gives people their number the first time they are big enough to be shown. */
    private fun number(d: SQLiteDatabase) {
        var next = 1
        d.rawQuery("SELECT MAX(number) FROM person", null).use { if (it.moveToFirst()) next = it.getInt(0) + 1 }
        val ids = ArrayList<Long>()
        d.rawQuery(
            "SELECT p.id, COUNT(DISTINCT f.photo) AS n FROM person p JOIN cluster c ON c.person=p.id JOIN face f ON f.cluster=c.id " +
                "WHERE p.number=0 GROUP BY p.id HAVING n>=$SHOWN OR p.fixed=1 ORDER BY n DESC",
            null,
        ).use { while (it.moveToNext()) ids.add(it.getLong(0)) }
        for (id in ids) d.execSQL("UPDATE person SET number=${next++} WHERE id=$id")
    }

    // ---------------------------------------------------------------- reading

    fun refresh() {
        scope.launch { reload() }
    }

    private val reloadLock = Mutex()

    private suspend fun reload() = reloadLock.withLock {
        withContext(Dispatchers.IO) {
            if (!_enabled.value) {
                _data.value = PeopleData(loaded = true)
                return@withContext
            }
            val images = wanted(MediaStoreReader.queryImages(app, emptySet()))
            val photos = images.associateBy { it.id }
            val known = db.photos()
            val faces = db.faces().filter { it.photo in photos }
            val personOf = db.clusters()
            val rows = db.persons().associateBy { it.id }
            val byPerson = HashMap<Long, ArrayList<FaceRow>>()
            for (f in faces) byPerson.getOrPut(personOf[f.cluster] ?: 0L) { ArrayList() }.add(f)
            val people = ArrayList<Person>()
            for ((id, fs) in byPerson) {
                val p = rows[id] ?: continue
                val ids = fs.mapTo(LinkedHashSet()) { it.photo }.sortedByDescending { photos.getValue(it).dateTakenMs }
                if (p.number == 0 || (ids.size < SHOWN && !p.fixed && p.name == null)) continue
                people.add(Person(id, p.name, p.number, fs.maxByOrNull { it.quality + if (it.clear) 1f else 0f }!!, ids))
            }
            people.sortWith(compareByDescending<Person> { it.photos.size }.thenBy { it.number })
            val shown = people.associateBy { it.id }
            val who = HashMap<Long, HashSet<Long>>()
            for (p in people) for (ph in p.photos) who.getOrPut(ph) { HashSet() }.add(p.id)
            // a small group joins a question as a person of its own
            fun someone(id: Long): Person? = shown[id] ?: byPerson[id]?.let { fs ->
                Person(id, null, 0, fs.maxByOrNull { it.quality }!!, fs.map { it.photo }.distinct())
            }
            _data.value = PeopleData(
                loaded = true,
                people = people,
                questions = db.questions().mapNotNull { q ->
                    if ((q.a to q.b) in skipped) return@mapNotNull null
                    var a = someone(q.a) ?: return@mapNotNull null
                    var b = someone(q.b) ?: return@mapNotNull null
                    if (b.photos.size > a.photos.size) { val t = a; a = b; b = t }
                    SameQuestion(a, b, (q.score * 100).roundToInt())
                },
                unsure = faces.filter { (personOf[it.cluster] ?: 0L) !in shown }.sortedByDescending { it.quality },
                photos = photos,
                whoIsIn = who,
                alone = faces.groupingBy { it.photo }.eachCount().filterValues { it == 1 }.keys,
                checked = images.count { known[it.id] == (it.dateModifiedSec to it.sizeBytes) },
                waiting = images.count { known[it.id] != (it.dateModifiedSec to it.sizeBytes) },
            )
        }
    }

    // ---------------------------------------------------------------- what the user says

    private fun change(sortAgain: Boolean = false, block: (SQLiteDatabase) -> Unit) {
        scope.launch {
            var again = sortAgain
            withContext(Dispatchers.IO) {
                lock.withLock {
                    if (!_enabled.value) return@withLock
                    val asked = db.questions().size
                    db.tx { d ->
                        block(d)
                        db.tidy(d)
                        number(d)
                    }
                    // the last question was answered: the answers may settle other faces too
                    if (asked > 0 && db.questions().isEmpty()) again = true
                }
            }
            if (again && !isRunning) regroup() else reload()
        }
    }

    /** Sorts again without looking at photos, so an answer also helps with the other faces. */
    private suspend fun regroup() = try {
        group(show = false)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        reload()
    }

    fun rename(person: Long, name: String) {
        val clean = name.trim().take(40)
        change { d ->
            d.execSQL("UPDATE person SET name=?, fixed=1 WHERE id=?", arrayOf<Any?>(clean.ifEmpty { null }, person))
        }
    }

    /** Takes an answered question off the screen at once; the database follows. */
    private fun answered(a: Long, b: Long) = _data.update { d ->
        d.copy(questions = d.questions.filterNot { (it.a.id == a && it.b.id == b) || (it.a.id == b && it.b.id == a) })
    }

    /** "ใช่ คนเดียวกัน" / "รวมกับคนอื่น". A name survives: [into]'s own, else [from]'s. */
    fun merge(from: Long, into: Long) {
        answered(from, into)
        change { d ->
            if (from == into) return@change
            val names = db.persons().associateBy { it.id }
            val keep = names[into] ?: return@change
            val gone = names[from] ?: return@change
            db.mergePersons(d, from, into)
            d.execSQL("UPDATE person SET name=?, fixed=1 WHERE id=?", arrayOf<Any?>(keep.name ?: gone.name, into))
        }
    }

    fun different(a: Long, b: Long) {
        answered(a, b)
        change { d -> db.setApart(d, a, b) }
    }

    /** "ไม่แน่ใจ": not asked again until the next scan or app start. */
    fun skip(a: Long, b: Long) {
        skipped.add(min(a, b) to max(a, b))
        answered(a, b)
    }

    private val skipped = java.util.Collections.synchronizedSet(HashSet<Pair<Long, Long>>())

    /** "ไม่ใช่คนนี้": the faces of [person] in [photos] leave, never to return by themselves. */
    fun notThisPerson(person: Long, photos: Set<Long>) = change(sortAgain = true) { d ->
        val personOf = db.clusters()
        for (f in db.faces()) {
            if (f.photo !in photos || personOf[f.cluster] != person) continue
            val p = db.newPerson(d, false)
            db.setCluster(d, listOf(f.id), db.newCluster(d, p))
            db.setApart(d, p, person)
        }
    }

    /** An unsure face gets its person. [person] null = someone new called [name]. */
    fun assign(face: FaceRow, person: Long?, name: String = "") = change(sortAgain = true) { d ->
        val now = db.clusters()[face.cluster]
        val target = person ?: db.newPerson(d, true)
        if (person == null) d.execSQL("UPDATE person SET name=? WHERE id=?", arrayOf<Any?>(name.trim().take(40).ifEmpty { null }, target))
        if (now == null) db.setCluster(d, listOf(face.id), db.newCluster(d, target)) else db.mergePersons(d, now, target)
        d.execSQL("UPDATE person SET fixed=1 WHERE id=$target")
    }

    /** "ปิดและลบข้อมูลใบหน้า": everything this feature stored is deleted; the photos stay. */
    fun wipe(onDone: () -> Unit) {
        prefs.edit().putBoolean("enabled", false).apply()
        _enabled.value = false
        scope.launch {
            job?.let {
                it.cancel()
                it.join()
            }
            lock.withLock {
                db.close()
                FaceDb.wipe(app)
                crops.wipe()
                db = FaceDb(app)
            }
            _progress.value = PeopleProgress()
            reload()
            onDone()
        }
    }

    companion object {
        /** Photos are looked at with this long side: enough for faces at the back of a group. */
        private const val SIDE = 2048
        private const val MAX_FACES = 60
        private const val MAX_QUESTIONS = 10

        /** A person is shown from this many photos on. */
        private const val SHOWN = 3
        private const val MIN_SIZE = 20f

        // A clear face may start a person. Limits measured with tools/face.
        private const val CLEAR_SIZE = 30f
        private const val CLEAR_SCORE = 0.78f
        private const val CLEAR_FRONT = 0.25f
        private const val CLEAR_LENGTH = 10.8f
    }
}
