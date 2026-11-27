package com.meclean.app.data

import com.meclean.app.MeCleanApp
import com.meclean.app.model.Category
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.ScanPause
import com.meclean.app.model.ScanPhase
import com.meclean.app.model.ScanProgress
import com.meclean.app.model.ScanResult
import com.meclean.app.model.ScanSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.max

enum class CatState { WAITING, RUNNING, DONE, FAILED }

/** Progress of one category in the running (or last) scan; drives the scanning screen rows. */
data class CategoryProgress(
    val state: CatState = CatState.WAITING,
    /** 0..1 estimated progress of this category. */
    val fraction: Float = 0f,
    val phase: ScanPhase = ScanPhase.IDLE,
    val done: Int = 0,
    val total: Int = 0,
    val groupsFound: Int = 0,
    val message: String? = null,
)

/**
 * Process-wide holder of the scan job, so the scan survives screen changes and keeps running
 * while ScanService shows the foreground notification. Scans the selected categories one after
 * another, merges them with the saved results of categories not scanned this time, and keeps the
 * result on disk.
 */
class ScanRepository(private val app: MeCleanApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val store = ResultStore(app)
    val ignore = IgnoreStore(app)

    private val _progress = MutableStateFlow(ScanProgress())
    val progress: StateFlow<ScanProgress> = _progress.asStateFlow()

    private val _categories = MutableStateFlow<Map<Category, CategoryProgress>>(emptyMap())
    val categories: StateFlow<Map<Category, CategoryProgress>> = _categories.asStateFlow()

    private val _result = MutableStateFlow<ScanResult?>(null)
    val result: StateFlow<ScanResult?> = _result.asStateFlow()

    /** When the running scan started (for the "time left" estimate). */
    @Volatile var startedAtMs: Long = 0L
        private set

    val paused: StateFlow<Boolean> = ScanPause.paused

    val isRunning: Boolean get() = job?.isActive == true

    /** Items deleted while a scan runs: the scan read them before, so they are pruned from its result. */
    private val removedDuringScan = java.util.Collections.synchronizedSet(HashSet<Long>())
    private val saveLock = Mutex()

    init {
        // Bring back the last result saved on disk, then drop items deleted elsewhere since.
        scope.launch(Dispatchers.IO) {
            val saved = store.load() ?: return@launch
            if (_result.value == null && !isRunning) _result.value = saved
            val checked = store.dropMissing(saved)
            if (checked !== saved && !isRunning && _result.compareAndSet(saved, checked)) {
                saveLock.withLock { store.save(_result.value) }
            }
        }
    }

    /** Called synchronously before navigating to the scanning screen so a stale DONE state is not seen. */
    fun prepare(categories: Set<Category>) {
        if (isRunning) return
        _progress.value = ScanProgress(phase = ScanPhase.READING_METADATA)
        _categories.value = ORDER.filter { it in categories }.associateWith { CategoryProgress() }
    }

    fun reset() {
        if (!isRunning) _progress.value = ScanProgress(phase = ScanPhase.IDLE)
    }

    fun setPaused(p: Boolean) {
        if (isRunning || !p) ScanPause.set(p)
    }

    fun start(settings: ScanSettings) {
        if (isRunning) return
        val order = ORDER.filter { it in settings.categories }
        if (order.isEmpty()) return
        ScanPause.set(false)
        removedDuringScan.clear()
        startedAtMs = System.currentTimeMillis()
        _progress.value = ScanProgress(phase = ScanPhase.READING_METADATA)
        _categories.value = order.associateWith { CategoryProgress() }
        job = scope.launch {
            val newGroups = ArrayList<DuplicateGroup>()
            val scanned = HashSet<Category>()
            var images = -1
            var imageBytes = 0L
            var lastError: String? = null
            try {
                for (c in order) {
                    updateCat(c) { it.copy(state = CatState.RUNNING) }
                    try {
                        val found: List<DuplicateGroup> = if (c == Category.IMAGE) {
                            val r = app.newScanner().scan(settings) { p -> onCategoryProgress(c, p, IMAGE_PHASES, newGroups) }
                            images = r.totalImages
                            imageBytes = r.totalBytes
                            r.groups.map { if (it.category == Category.IMAGE) it else it.copy(category = Category.IMAGE) }
                        } else {
                            app.categoryScanner(c).scan(settings, groupIdBase(c)) { p ->
                                onCategoryProgress(c, p, OTHER_PHASES, newGroups)
                            }.map { if (it.category == c) it else it.copy(category = c) }
                        }
                        newGroups.addAll(found)
                        scanned.add(c)
                        updateCat(c) { it.copy(state = CatState.DONE, fraction = 1f, groupsFound = found.size) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        lastError = e.message ?: e.javaClass.simpleName
                        updateCat(c) { it.copy(state = CatState.FAILED, message = lastError) }
                    }
                }
                if (scanned.isEmpty()) {
                    _progress.value = ScanProgress(phase = ScanPhase.ERROR, message = lastError)
                    return@launch
                }
                val prev = _result.value
                val kept = prev?.groups?.filter { it.category !in scanned } ?: emptyList()
                val removed = synchronized(removedDuringScan) { HashSet(removedDuringScan) }
                val fresh = if (removed.isEmpty()) newGroups else ResultStore.pruneGroups(newGroups, removed)
                val merged = ignore.filter(kept + fresh)
                val r = ScanResult(
                    groups = merged,
                    totalImages = if (images >= 0) images else prev?.totalImages ?: 0,
                    totalBytes = if (images >= 0) imageBytes else prev?.totalBytes ?: 0L,
                    finishedAtMs = System.currentTimeMillis(),
                    categories = (prev?.categories ?: emptySet()) + scanned,
                )
                _result.value = r
                saveLock.withLock { store.save(_result.value) }
                app.settings.lastScanMs = r.finishedAtMs
                if (images >= 0) app.settings.lastScanImages = images
                _progress.value = ScanProgress(
                    phase = ScanPhase.DONE,
                    done = 1,
                    total = 1,
                    groupsFound = merged.size,
                    savableBytes = merged.sumOf { it.savableBytes },
                )
            } catch (e: CancellationException) {
                _progress.value = ScanProgress(phase = ScanPhase.CANCELLED)
                throw e
            } catch (e: Throwable) {
                _progress.value = ScanProgress(phase = ScanPhase.ERROR, message = e.message)
            } finally {
                ScanPause.set(false)
            }
        }
    }

    private fun onCategoryProgress(c: Category, p: ScanProgress, phases: List<ScanPhase>, soFar: List<DuplicateGroup>) {
        val idx = phases.indexOf(p.phase).coerceAtLeast(0)
        val within = if (p.total > 0) (p.done.toFloat() / p.total).coerceIn(0f, 1f) else 0f
        val f = ((idx + within) / phases.size).coerceIn(0f, 0.99f)
        updateCat(c) {
            it.copy(
                fraction = max(it.fraction, f),
                phase = p.phase,
                done = p.done,
                total = p.total,
                groupsFound = p.groupsFound,
            )
        }
        _progress.value = p.copy(
            groupsFound = soFar.size + p.groupsFound,
            savableBytes = soFar.sumOf { it.savableBytes } + p.savableBytes,
        ).let {
            // Only this repository publishes final phases: a scanner's own DONE / ERROR / CANCELLED
            // would stop ScanService and leave the screen while other categories still run.
            when (it.phase) {
                ScanPhase.DONE, ScanPhase.IDLE, ScanPhase.ERROR, ScanPhase.CANCELLED -> it.copy(phase = ScanPhase.GROUPING, message = null)
                else -> it
            }
        }
    }

    private fun updateCat(c: Category, f: (CategoryProgress) -> CategoryProgress) {
        val m = _categories.value.toMutableMap()
        m[c] = f(m[c] ?: CategoryProgress())
        _categories.value = m
    }

    fun cancel() {
        job?.cancel()
        ScanPause.set(false)
    }

    /** Saves the latest result (not a snapshot), so out-of-order saves can never win. */
    private fun persist() {
        scope.launch(Dispatchers.IO) { saveLock.withLock { store.save(_result.value) } }
    }

    /** Remove items that were deleted from the result and tidy the groups. */
    fun removeImages(ids: Set<Long>) {
        if (isRunning) removedDuringScan.addAll(ids)
        _result.update { cur -> cur?.copy(groups = ResultStore.pruneGroups(cur.groups, ids)) }
        persist()
    }

    /** "Not a duplicate": remember the group and hide it. */
    fun markNotDuplicate(group: DuplicateGroup) {
        scope.launch(Dispatchers.IO) { ignore.add(group) }
        _result.update { cur -> cur?.copy(groups = cur.groups.filter { it.id != group.id }) }
        persist()
    }

    fun ignoredCount(): Int = ignore.count()

    fun clearIgnored() = ignore.clear()

    fun keptBlurryCount(): Int = ignore.keptCount()

    fun clearKeptBlurry() = ignore.clearKept()

    fun savedBytes(): Long = store.sizeBytes()

    fun clearSaved() {
        if (isRunning) return
        _result.value = null
        persist()
    }

    companion object {
        val ORDER = listOf(Category.IMAGE, Category.VIDEO, Category.FILE, Category.FOLDER)
        private val IMAGE_PHASES = listOf(
            ScanPhase.READING_METADATA, ScanPhase.HASHING, ScanPhase.PERCEPTUAL,
            ScanPhase.AI, ScanPhase.BLUR, ScanPhase.GROUPING,
        )
        private val OTHER_PHASES = listOf(
            ScanPhase.READING_METADATA, ScanPhase.HASHING, ScanPhase.PERCEPTUAL, ScanPhase.GROUPING,
        )

        /** Image group ids are small; other categories get their own high range. */
        fun groupIdBase(c: Category): Long = when (c) {
            Category.IMAGE -> 0L
            Category.VIDEO -> 1L shl 56
            Category.FILE -> 2L shl 56
            Category.FOLDER -> 3L shl 56
        }
    }
}
