package com.meclean.app.face

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import com.meclean.app.MeCleanApp
import com.meclean.app.model.MediaImage
import com.meclean.app.scan.MediaStoreReader
import com.meclean.app.ui.Permissions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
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

/** Faces that are probably [person], the most alike first. */
class Guess(val person: Person, val faces: List<FaceRow>)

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
    /** Photos already looked at / still to be looked at, or to be looked at again. */
    val checked: Int = 0,
    val waiting: Int = 0,
    /** Of [waiting]: photos whose faces are known, but were read by an older version of the app. They count as [checked] too. */
    val outdated: Int = 0,
    /** Person -> how many faces the user gave them that the last sort already used. */
    val told: Map<Long, Int> = emptyMap(),
) {
    /** [unsure] in four parts: probably someone known, probably one unknown person, seen once, weak. */
    private val parts by lazy {
        val shown = people.associateBy { it.id }
        val bar = PeopleClusterer.Config().guess
        val (likely, rest) = unsure.partition { it.likely >= bar && it.guess in shown }
        val guesses = likely.groupBy { it.guess }.map { (p, f) -> Guess(shown.getValue(p), f.sortedByDescending { it.likely }) }
            .sortedWith(compareByDescending<Guess> { it.faces.size }.thenBy { it.person.number })
        // a pile, or a group the user once said is somebody else
        val alike = rest.filter { it.pile > 0 || it.cluster > 0 }.groupBy { if (it.pile > 0) it.pile.toLong() else -it.cluster }.values.filter { it.size > 1 }
            .sortedByDescending { it.size }
        val grouped = alike.flatMapTo(HashSet()) { l -> l.map { it.id } }
        val (once, weak) = rest.filter { it.id !in grouped }.partition { it.clear }
        Parts(guesses, alike, once, weak)
    }

    private class Parts(val guesses: List<Guess>, val piles: List<List<FaceRow>>, val once: List<FaceRow>, val weak: List<FaceRow>)

    val guesses: List<Guess> get() = parts.guesses
    val piles: List<List<FaceRow>> get() = parts.piles
    val once: List<FaceRow> get() = parts.once
    val weak: List<FaceRow> get() = parts.weak
}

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
    /** Nothing in here may take the app down: a full phone or a read error only costs this step. */
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> android.util.Log.w("People", e) },
    )
    private var job: Job? = null
    private var wipeJob: Job? = null
    private var sortJob: Job? = null

    /** Raised by every start: a stopped scan that still finishes must not report over the new one. */
    private val runs = AtomicInteger(0)

    /** Held for every use of [db], and only briefly: the sorting itself runs outside. */
    private val lock = Mutex()

    /** Raised (inside [lock]) by everything that changes faces or people; see [group]. */
    private var edits = 0
    @Volatile private var db = FaceDb(app)
    val crops = FaceCrops(app)

    private val prefs = app.getSharedPreferences("meclean_people", 0)
    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _data = MutableStateFlow(PeopleData())
    val data: StateFlow<PeopleData> = _data.asStateFlow()

    private val _progress = MutableStateFlow(PeopleProgress())
    val progress: StateFlow<PeopleProgress> = _progress.asStateFlow()

    /** The other faces are being searched again after something the user said. */
    private val _sorting = MutableStateFlow(false)
    val sorting: StateFlow<Boolean> = _sorting.asStateFlow()

    val isRunning: Boolean get() = job?.isActive == true

    /** Also true while a stopped scan still sorts what it found. */
    private val busy: Boolean get() = job?.isCompleted == false

    /** Faces were stored that are not sorted yet (the app was closed or sorting failed). */
    private var unsorted: Boolean
        get() = prefs.getBoolean("unsorted", false)
        set(v) = prefs.edit().putBoolean("unsorted", v).apply()

    init {
        // switched off, or the app was closed in the middle of deleting: nothing may be left behind
        if (!_enabled.value || prefs.getBoolean("wiping", false)) wipeJob = scope.launch(Dispatchers.IO) { deleteAll() }
        // a better way of sorting came with an update: the faces are known, only sort them again
        else if (prefs.getInt("sorter", 1) < SORTER) unsorted = true
    }

    private suspend fun deleteAll() = lock.withLock {
        db.close()
        FaceDb.wipe(app)
        crops.wipe()
        db = FaceDb(app)
        edits++
        told.clear()
        toldUsed = emptyMap()
        prefs.edit().putBoolean("wiping", false).putBoolean("unsorted", false).remove("fullSort").apply()
    }

    // ---------------------------------------------------------------- scan

    /**
     * Call while the app is on screen (the caller starts PeopleService right after). With [onlyNew]
     * photos whose faces are known from an older version are left for later.
     */
    fun start(onlyNew: Boolean = false) {
        if (isRunning) return
        prefs.edit().putBoolean("enabled", true).apply()
        _enabled.value = true
        _progress.value = PeopleProgress(PeoplePhase.WAITING, startedMs = System.currentTimeMillis())
        synchronized(answered) {
            answered.clear()
            assigned.clear()
        }
        val previous = job
        val me = runs.incrementAndGet()
        job = scope.launch {
            try {
                previous?.join() // a stopped scan may still be sorting
                wipeJob?.join()
                endSort()
                if (runs.get() == me) _progress.value = PeopleProgress(PeoplePhase.WAITING, startedMs = System.currentTimeMillis())
                findFaces(onlyNew)
                if (unsorted) group()
                reload()
                _progress.update { it.copy(phase = PeoplePhase.DONE) }
            } catch (e: CancellationException) {
                // stopped by the user: still show what was found so far
                withContext(NonCancellable) {
                    try {
                        if (_enabled.value && unsorted) group(show = runs.get() == me)
                        reload()
                    } catch (x: Throwable) {
                        // the faces are saved; the next start sorts them
                    }
                    if (runs.get() == me) _progress.update { it.copy(phase = PeoplePhase.STOPPED) }
                }
                throw e
            } catch (e: Throwable) {
                val why = if (e is OutOfMemoryError) "หน่วยความจำไม่พอ" else e.message ?: e.javaClass.simpleName
                _progress.update { it.copy(phase = PeoplePhase.ERROR, message = why) }
                reload()
            }
        }
        // stopped before it even began: the screen must not wait for ever
        job?.invokeOnCompletion { if (runs.get() == me) _progress.update { if (it.running) it.copy(phase = PeoplePhase.STOPPED) else it } }
    }

    fun stop() {
        job?.cancel()
    }

    /** The photos of the folders that are switched on in the settings. */
    private fun wanted(all: List<MediaImage>): List<MediaImage> {
        val off = app.settings.state.value.excludedBuckets
        return all.filter { it.bucket !in off && it.sizeBytes > 0 && it.mime != "image/svg+xml" }
    }

    /** Every photo in the gallery, or null when that could not be read completely. */
    private fun allPhotoIds(): Set<Long>? = try {
        app.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID), null, null, null)?.use { c ->
            val out = HashSet<Long>(c.count * 2)
            while (c.moveToNext()) out.add(c.getLong(0))
            out.takeIf { it.size == c.count }
        }
    } catch (e: Exception) {
        null
    }

    private suspend fun findFaces(onlyNew: Boolean) {
        // both scans together would fight for memory and cores
        while (app.scanRepo.isRunning) delay(1000)
        val everything = MediaStoreReader.queryImages(app, emptySet())
        val all = wanted(everything)
        val alive = if (Permissions.mediaGranted(app)) allPhotoIds() else null
        val known: Map<Long, Pair<Long, Long>>
        val old: Set<Long>
        lock.withLock {
            if (alive != null) db.noteMissing(alive, System.currentTimeMillis())
            known = db.photos()
            old = db.outdated()
        }
        val todo = all.filter { known[it.id] != (it.dateModifiedSec to it.sizeBytes) && !(onlyNew && it.id in old) }.sortedByDescending { it.dateTakenMs }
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
                    val found = if (bmp == null) null else try {
                        read(nets, bmp)
                    } catch (e: OutOfMemoryError) {
                        null
                    } finally {
                        bmp.recycle()
                    }
                    lock.withLock {
                        if (found == null) {
                            db.putFailed(img.id, img.dateModifiedSec, img.sizeBytes)
                        } else {
                            if (found.isNotEmpty() && !unsorted) unsorted = true
                            db.putPhoto(img.id, img.dateModifiedSec, img.sizeBytes, found)
                            edits++
                        }
                    }
                    faces.addAndGet(found?.size ?: 0)
                    val n = done.incrementAndGet()
                    if (n % 5 == 0 || n == todo.size) _progress.update { it.copy(done = n, faces = faces.get()) }
                }
            }
        }
        // everybody was read again: a very big album is sorted from scratch now, not only next week
        if (todo.any { it.id in old }) prefs.edit().remove("fullSort").apply()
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
            out.add(FaceDb.NewFace(f, bmp.width, bmp.height, quality, clear, r.emb, r.clarity))
        }
        return out
    }

    // ---------------------------------------------------------------- grouping

    private class Snapshot(
        val edits: Int, val faces: List<FaceRow>, val embs: Map<Long, FloatArray>, val clusters: List<Map.Entry<Long, Long>>,
        val persons: List<PersonRow>, val apart: List<Pair<Long, Long>>, val days: Map<Long, Int>,
        val refused: Map<Long, List<Long>>, val told: Map<Long, Int>,
    )

    /**
     * Sorts every face into people, starting from what is already known, and saves it. The user may
     * go on answering meanwhile; when that happened the result is thrown away and made again.
     */
    private suspend fun group(show: Boolean = true, stop: () -> Boolean = { false }) {
        if (show) _progress.update { it.copy(phase = PeoplePhase.GROUPING) }
        var turn = 0
        val taken = MediaStoreReader.queryImages(app, emptySet()).associate { it.id to (it.dateTakenMs / 86_400_000L).toInt() }
        val seesAll = Permissions.mediaGranted(app) && taken.isNotEmpty()
        while (true) {
            val s = lock.withLock {
                val embs = db.embeddings()
                val days = db.changedDays().apply { for ((id, d) in taken) if (d > 0) put(id, d) }
                Snapshot(edits, db.faces().filter { it.id in embs }, embs, db.clusters().entries.toList(), db.persons(), db.apart(), days, db.refused(), HashMap(told))
            }
            // everything the user has not judged is sorted from scratch; in a very big album once a week
            val now = System.currentTimeMillis()
            val full = s.faces.count { it.clear && !it.held } <= FULL_SORT || prefs.getInt("sorter", 1) < SORTER ||
                now - prefs.getLong("fullSort", 0L) !in 0 until 7 * 24 * 3600_000L
            val r = sort(s, full, stop)
            if (!_enabled.value || stop()) throw CancellationException() // the result is not complete
            val saved = lock.withLock {
                if (edits != s.edits) false else {
                    save(s, r)
                    edits++
                    toldUsed = s.told
                    unsorted = false
                    if (full && seesAll) prefs.edit().putInt("sorter", SORTER).putLong("fullSort", now).apply()
                    crops.keepOnly(s.faces.mapTo(HashSet()) { it.id })
                    true
                }
            }
            if (saved) return
            // keep out of the way of someone who answers one question after the other
            delay(min(10_000L, 1500L * ++turn))
        }
    }

    private fun sort(s: Snapshot, full: Boolean, stop: () -> Boolean): PeopleClusterer.Result {
        val cIndex = HashMap<Long, Int>().apply { s.clusters.forEachIndexed { i, c -> put(c.key, i) } }
        val pIndex = HashMap<Long, Int>().apply { s.persons.forEachIndexed { i, p -> put(p.id, i) } }
        val personOf = s.clusters.associate { it.key to it.value }
        // someone the user named never dissolves, even when the faces he saw then were deleted
        val withHeld = s.faces.mapNotNullTo(HashSet()) { f -> if (f.held) personOf[f.cluster] else null }
        val shown = s.persons.filter { it.number > 0 }.mapTo(HashSet()) { it.id }
        val judged = s.apart.flatMapTo(HashSet()) { listOf(it.first, it.second) }.apply { s.refused.values.forEach { addAll(it) } }
        val whole = s.persons.filter { (it.fixed || it.name != null || it.id in judged) && it.id !in withHeld }.mapTo(HashSet()) { it.id }
        return PeopleClusterer(PeopleClusterer.Config(threads = min(4, Runtime.getRuntime().availableProcessors()))).run(
            s.faces.map { f ->
                val person = personOf[f.cluster]
                val stays = f.held || person in whole || (!full && person in shown) // small groups may still turn out to be someone
                PeopleClusterer.Face(
                    f.photo, s.embs.getValue(f.id), f.clear, if (stays) cIndex[f.cluster] ?: -1 else -1,
                    person?.let { pIndex[it] } ?: -1, s.days[f.photo] ?: 0,
                    s.refused[f.id]?.mapNotNull { pIndex[it] }?.toIntArray() ?: NOBODY, f.clarity,
                )
            },
            s.clusters.map { PeopleClusterer.Cluster(pIndex.getValue(it.value)) },
            s.persons.map { PeopleClusterer.Person(it.fixed, it.number > 0) },
            s.apart.mapNotNull { (a, b) -> (pIndex[a] ?: return@mapNotNull null) to (pIndex[b] ?: return@mapNotNull null) },
            isCancelled = { !_enabled.value || stop() },
        )
    }

    private fun save(s: Snapshot, r: PeopleClusterer.Result) = db.tx { d ->
        val personId = LongArray(r.personSource.size) { i -> r.personSource[i].let { if (it >= 0) s.persons[it].id else db.newPerson(d, false) } }
        // people that were joined: names never clash (two named people are not joined)
        for (i in s.persons.indices) {
            val to = r.personMerged[i]
            if (to >= 0 && personId[to] != s.persons[i].id && !s.persons[i].fixed) db.mergePersons(d, s.persons[i].id, personId[to], keepNumber = true)
        }
        val clusterId = LongArray(r.clusterSource.size) { i ->
            r.clusterSource[i].let { if (it >= 0) s.clusters[it].key else db.newCluster(d, personId[r.personOf[i]]) }
        }
        val moved = HashMap<Long, ArrayList<Long>>()
        for (i in s.faces.indices) {
            val c = r.clusterOf[i].let { if (it >= 0) clusterId[it] else 0L }
            if (c != s.faces[i].cluster) moved.getOrPut(c) { ArrayList() }.add(s.faces[i].id)
        }
        for ((c, f) in moved) db.setCluster(d, f, c)
        for (i in s.faces.indices) {
            val f = s.faces[i]
            val guess = r.guessOf[i].let { if (it >= 0) personId[it] else 0L }
            val likely = if (guess > 0) r.guessScore[i] else 0f
            if (f.guess != guess || f.likely != likely || f.pile != r.pileOf[i] + 1) db.setGuess(d, f.id, guess, likely, r.pileOf[i] + 1)
        }
        d.delete("question", null, null)
        for (q in r.questions.take(MAX_QUESTIONS)) db.putQuestion(d, personId[q.personA], personId[q.personB], alike(q.score, r.joinUsed))
        db.tidy(d)
        number(d)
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
        scope.launch {
            wipeJob?.join()
            reload()
            if (!_enabled.value) return@launch
            forgetOld()
            if (unsorted && !busy) sortLater(0)
        }
    }

    /** Once a day, also without new photos: faces of photos deleted long ago go too. */
    private suspend fun forgetOld() {
        val now = System.currentTimeMillis()
        if (busy || now - prefs.getLong("cleaned", 0L) in 0 until 24 * 3600_000L || !Permissions.mediaGranted(app)) return
        val alive = allPhotoIds() ?: return
        lock.withLock {
            if (!_enabled.value) return
            db.noteMissing(alive, now)
            db.tx { db.tidy(it) }
            edits++
            crops.keepOnly(db.faces().mapTo(HashSet()) { it.id })
        }
        prefs.edit().putLong("cleaned", now).apply()
    }

    /** Photos were read but the app was closed before the people were sorted. */
    val leftUnsorted: Boolean get() = unsorted && !busy && _data.value.loaded && _data.value.people.isEmpty()

    private val reloadLock = Mutex()

    /** Person -> faces, as last put on the screen. */
    @Volatile private var shownFaces: Map<Long, List<Long>> = emptyMap()

    private suspend fun reload() = reloadLock.withLock {
        withContext(Dispatchers.IO) {
            if (!_enabled.value) {
                _data.value = PeopleData(loaded = true)
                return@withContext
            }
            val images = wanted(MediaStoreReader.queryImages(app, emptySet()))
            val photos = images.associateBy { it.id }
            val known: Map<Long, Pair<Long, Long>>
            val old: Set<Long>
            val faces: List<FaceRow>
            val personOf: Map<Long, Long>
            val rows: Map<Long, PersonRow>
            val asked: List<QuestionRow>
            lock.withLock {
                known = db.photos()
                old = db.outdated()
                faces = db.faces().filter { it.photo in photos }
                personOf = db.clusters()
                rows = db.persons().associateBy { it.id }
                asked = db.questions()
            }
            val byPerson = HashMap<Long, ArrayList<FaceRow>>()
            for (f in faces) byPerson.getOrPut(personOf[f.cluster] ?: 0L) { ArrayList() }.add(f)
            val shownNow = byPerson.mapValues { (_, f) -> f.map { it.id } }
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
            val fresh = PeopleData(
                loaded = true,
                people = people,
                questions = asked.mapNotNull { q ->
                    var a = someone(q.a) ?: return@mapNotNull null
                    var b = someone(q.b) ?: return@mapNotNull null
                    if (b.photos.size > a.photos.size) { val t = a; a = b; b = t }
                    SameQuestion(a, b, (q.score * 100).roundToInt())
                },
                unsure = faces.filter { (personOf[it.cluster] ?: 0L) !in shown }.sortedByDescending { it.quality },
                photos = photos,
                whoIsIn = who,
                alone = faces.groupingBy { it.photo }.eachCount().filterValues { it == 1 }.keys,
                checked = images.count { it.id in old || known[it.id] == (it.dateModifiedSec to it.sizeBytes) },
                waiting = images.count { known[it.id] != (it.dateModifiedSec to it.sizeBytes) },
                outdated = images.count { it.id in old && known[it.id] != (it.dateModifiedSec to it.sizeBytes) },
                told = toldUsed,
            )
            synchronized(answered) {
                shownFaces = shownNow
                // what was answered while this was being read must not come back
                _data.value = if (!_enabled.value) PeopleData(loaded = true) else fresh.copy(
                    questions = fresh.questions.filterNot { pair(it.a.id, it.b.id) in answered },
                    unsure = if (assigned.isEmpty()) fresh.unsure else fresh.unsure.filterNot { it.id in assigned },
                )
            }
        }
    }

    // ---------------------------------------------------------------- what the user says

    /** Questions answered or skipped, and faces given to someone, since the last scan. */
    private val answered = HashSet<Pair<Long, Long>>()
    private val assigned = HashSet<Long>()

    /** Person -> faces given to them since the app was started; and what of it the last sort knew. */
    private val told = HashMap<Long, Int>()
    @Volatile private var toldUsed: Map<Long, Int> = emptyMap()

    private fun pair(a: Long, b: Long) = min(a, b) to max(a, b)

    /**
     * One change by the user: saved and shown at once. With [sortAgain] the other faces are sorted
     * again a little later, once for several quick changes.
     */
    private fun change(sortAgain: Boolean = false, waitMs: Long = 3000, undo: () -> Unit = {}, block: (SQLiteDatabase) -> Unit) {
        scope.launch(Dispatchers.IO) {
            try {
                lock.withLock {
                    if (!_enabled.value) return@launch
                    db.tx { d ->
                        block(d)
                        db.tidy(d)
                        number(d)
                    }
                    edits++
                    if (sortAgain) unsorted = true
                }
            } catch (e: Exception) {
                synchronized(answered) { undo() }
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, "บันทึกไม่สำเร็จ พื้นที่เครื่องอาจเต็ม ลองใหม่อีกครั้ง", Toast.LENGTH_LONG).show()
                }
            }
            reload()
            if (sortAgain && !busy) sortLater(waitMs)
        }
    }

    @Volatile private var sortAt = 0L
    @Volatile private var sortStop = false

    /**
     * Sorts again without looking at photos, so an answer also helps with the other faces. Only one
     * sort runs at a time: [group] itself notices changes made meanwhile and starts over.
     */
    @Synchronized
    private fun sortLater(waitMs: Long) {
        sortAt = System.currentTimeMillis() + waitMs
        if (sortJob?.isActive == true) return
        sortJob = scope.launch {
            try {
                _sorting.value = true
                do {
                    while (true) delay((sortAt - System.currentTimeMillis()).coerceAtMost(10_000L).takeIf { it > 0 } ?: break)
                    group(show = false, stop = { sortStop })
                    reload()
                } while (unsorted && _enabled.value)
            } catch (e: OutOfMemoryError) {
                // [unsorted] is still set: tried again next time
            } finally {
                _sorting.value = false
            }
        }
    }

    /** Ends a sort of [sortLater]; what it had not saved is done by the caller. */
    private suspend fun endSort() = withContext(NonCancellable) {
        sortStop = true
        sortJob?.cancel()
        sortJob?.join()
        sortStop = false
    }

    fun rename(person: Long, name: String) {
        val clean = name.trim().take(40)
        change { d ->
            val who = db.resolve(d, person)
            // joined to someone with a name while the user was typing: that name is not overwritten
            if (who != person && db.persons().any { it.id == who && it.name != null }) return@change
            d.execSQL("UPDATE person SET name=?, fixed=1 WHERE id=?", arrayOf<Any?>(clean.ifEmpty { null }, who))
            db.hold(d, who)
        }
    }

    /** Takes a question off the screen at once; the database follows. True when it was the last one. */
    private fun answer(a: Long, b: Long): Boolean = synchronized(answered) {
        val open = _data.value.questions
        answered.add(pair(a, b))
        val rest = open.filterNot { pair(it.a.id, it.b.id) in answered }
        _data.update { it.copy(questions = rest) }
        open.isNotEmpty() && rest.isEmpty()
    }

    /** "ใช่ คนเดียวกัน" / "รวมกับคนอื่น". A name survives: [into]'s own, else [from]'s. */
    fun merge(from: Long, into: Long) {
        val last = answer(from, into)
        change(sortAgain = last, undo = { answered.remove(pair(from, into)) }) { d ->
            val names = db.persons().associateBy { it.id }
            val keep = names[db.resolve(d, into)] ?: return@change
            val gone = names[db.resolve(d, from)] ?: return@change
            if (keep.id == gone.id) { // the sorting came to the same answer a moment earlier
                d.execSQL("UPDATE person SET fixed=1 WHERE id=${keep.id}")
                db.hold(d, keep.id)
                return@change
            }
            db.mergePersons(d, gone.id, keep.id)
            d.execSQL("UPDATE person SET name=?, fixed=1 WHERE id=?", arrayOf<Any?>(keep.name ?: gone.name, keep.id))
            db.hold(d, keep.id)
        }
    }

    fun different(a: Long, b: Long) {
        val last = answer(a, b)
        val seen = shownFaces // what the answer is about, not what a sort made of it since
        change(sortAgain = last, undo = { answered.remove(pair(a, b)) }) { d ->
            val x = db.resolve(d, a)
            var y = db.resolve(d, b)
            if (x == y) { // joined by the sorting a moment earlier: take out the faces the user saw
                val now = db.clusters()
                val faces = seen[if (b == x) a else b].orEmpty().toHashSet() // of the one who was joined
                val out = db.faces().filter { it.id in faces && now[it.cluster] == x }.map { it.id }
                if (out.isEmpty()) return@change
                y = db.newPerson(d, false)
                db.setCluster(d, out, db.newCluster(d, y))
            }
            db.setApart(d, x, y)
            db.hold(d, x)
            db.hold(d, y)
        }
    }

    /** "ไม่แน่ใจ": not asked again until the next scan or app start. */
    fun skip(a: Long, b: Long) {
        // after the last question the answers given before it are put to use
        if (answer(a, b)) change(sortAgain = true) { }
    }

    /** "ไม่ใช่คนนี้": the faces of [person] in [photos] leave, never to return by themselves. */
    fun notThisPerson(person: Long, photos: Set<Long>) = change(sortAgain = true) { d ->
        val personOf = db.clusters()
        val who = db.resolve(d, person)
        for (f in db.faces()) {
            if (f.photo !in photos || personOf[f.cluster] != who) continue
            synchronized(answered) { assigned.remove(f.id) } // may be listed as unsure again
            db.refuse(d, f.id, who)
        }
        db.hold(d, who)
    }

    /** Takes faces off the "unsure" screens at once; the database follows. */
    private fun hide(faces: Collection<FaceRow>) = synchronized(answered) {
        val ids = faces.mapTo(HashSet()) { it.id }
        assigned.addAll(ids)
        _data.update { d -> d.copy(unsure = d.unsure.filter { it.id !in ids }) }
    }

    private fun unhide(faces: Collection<FaceRow>) = synchronized(answered) { for (f in faces) assigned.remove(f.id) }

    private fun give(d: SQLiteDatabase, faces: List<FaceRow>, target: Long) {
        // the ids of now: a photo that was edited and read again meanwhile has new faces
        val here = db.faces().mapTo(HashSet()) { it.id }
        val ids = faces.map { it.id }.filter { it in here }
        if (ids.isEmpty()) return
        db.setCluster(d, ids, db.newCluster(d, target))
        d.execSQL("UPDATE person SET fixed=1 WHERE id=$target")
        db.hold(d, target)
        told.merge(target, ids.size, Int::plus)
    }

    /**
     * Unsure faces get their person. [person] null = someone new called [name]. They become examples
     * for this person, and the faces that are left are compared with everybody again.
     */
    fun assign(faces: List<FaceRow>, person: Long?, name: String = "") {
        if (faces.isEmpty()) return
        hide(faces)
        change(sortAgain = true, waitMs = SOON, undo = { unhide(faces) }) { d ->
            val target = person?.let { db.resolve(d, it) } ?: db.newPerson(d, true).also {
                d.execSQL("UPDATE person SET name=? WHERE id=?", arrayOf<Any?>(name.trim().take(40).ifEmpty { null }, it))
            }
            if (db.persons().any { it.id == target }) give(d, faces, target)
            // none of the faces is there any more: nobody was made
            if (person == null && target !in db.clusters().values) d.execSQL("DELETE FROM person WHERE id=$target")
        }
    }

    /** The answer to "probably [person]": [yes] are, [no] are not. */
    fun confirm(person: Long, yes: List<FaceRow>, no: List<FaceRow>) {
        if (yes.isEmpty() && no.isEmpty()) return
        hide(yes + no)
        change(sortAgain = true, waitMs = SOON, undo = { unhide(yes + no) }) { d ->
            val target = db.resolve(d, person)
            if (db.persons().any { it.id == target }) {
                val here = db.faces().mapTo(HashSet()) { it.id }
                for (f in no) if (f.id in here) db.refuse(d, f.id, target)
                give(d, yes, target)
                // what it was said about stays as it is, or the answer would point at nobody
                if (no.isNotEmpty()) db.hold(d, target)
            }
            unhide(no) // unsure again, among the others
        }
    }

    /** "ปิดและลบข้อมูลใบหน้า": everything this feature stored is deleted; the photos stay. */
    fun wipe() {
        prefs.edit().putBoolean("enabled", false).putBoolean("wiping", true).apply()
        _enabled.value = false
        val me = runs.incrementAndGet()
        _data.value = PeopleData(loaded = true)
        val scan = job
        wipeJob = scope.launch(Dispatchers.IO) {
            scan?.cancel()
            endSort()
            scan?.join()
            deleteAll()
            if (runs.get() == me) _progress.value = PeopleProgress()
            reload()
        }
    }

    companion object {
        /** Photos are looked at with this long side: enough for faces at the back of a group. */
        private const val SIDE = 2048
        private const val MAX_FACES = 60
        private const val MAX_QUESTIONS = 10

        /** Raised when PeopleClusterer changes so much that every album should be sorted again. */
        private const val SORTER = 4
        private const val FULL_SORT = 15_000

        private const val SHOWN = PeopleClusterer.SHOWN
        private const val SOON = 700L
        private val NOBODY = IntArray(0)
        private const val MIN_SIZE = 20f

        // A clear face may start a person. Limits measured with tools/face.
        private const val CLEAR_SIZE = 30f
        private const val CLEAR_SCORE = 0.78f
        private const val CLEAR_FRONT = 0.25f
        private const val CLEAR_LENGTH = PeopleClusterer.CLEAR
    }
}
