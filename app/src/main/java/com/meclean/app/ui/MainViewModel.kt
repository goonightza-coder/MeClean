package com.meclean.app.ui

import com.meclean.app.data.ResultStore
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meclean.app.MeCleanApp
import com.meclean.app.clean.AppEntry
import com.meclean.app.clean.AppScanner
import com.meclean.app.clean.CleanItem
import com.meclean.app.clean.CleanKind
import com.meclean.app.clean.CleanTools
import com.meclean.app.clean.cleanScore
import com.meclean.app.clean.recommendedBytes
import com.meclean.app.data.CrashLog
import com.meclean.app.clean.CleanResult
import com.meclean.app.clean.CleanScanner
import com.meclean.app.clean.toMediaImage
import com.meclean.app.data.CategoryProgress
import com.meclean.app.data.ScanService
import com.meclean.app.data.formatBytes
import com.meclean.app.data.StorageInfo
import com.meclean.app.data.StorageSnapshot
import com.meclean.app.data.UiSettings
import com.meclean.app.model.Category
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.MatchKind
import com.meclean.app.model.MediaImage
import com.meclean.app.model.ScanResult
import com.meclean.app.model.ScanSettings
import com.meclean.app.model.bulkSelectable
import com.meclean.app.model.singleItems
import com.meclean.app.scan.MediaStoreReader
import com.meclean.app.trash.FolderCleaner
import com.meclean.app.trash.SystemTrash
import com.meclean.app.trash.TrashItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface UiEvent {
    /** Show a system confirmation dialog; its result must be passed to [MainViewModel.onSystemResult]. */
    class LaunchSystem(val sender: IntentSender) : UiEvent
    class Message(val text: String) : UiEvent
    object GoDone : UiEvent
    object GoCleanDone : UiEvent
}

/** Filter chips of the results screen. Which chips show depends on the category tab. */
enum class GroupFilter { ALL, SCREENSHOTS, CHAT, EXACT, SIMILAR, BLURRY, CONTENT, NEAR }

/** Where a photo / video came from, guessed from its folder. */
enum class Source { SCREENSHOT, CHAT, OTHER }

private val CHAT_PREFIXES = listOf(
    "line", "messenger", "whatsapp", "telegram", "facebook", "instagram", "discord",
    "viber", "wechat", "weixin", "kakaotalk", "signal", "zalo", "snapchat", "tiktok",
)

fun MediaImage.source(): Source {
    val parts = ((relativePath ?: "") + "/" + bucket).lowercase()
        .split('/', '\\').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.any { p -> p.contains("screenshot") || p.contains("screen_shot") || p.contains("screencapture") || p.contains("ภาพหน้าจอ") || p == "screen recordings" }) {
        return Source.SCREENSHOT
    }
    if (parts.any { p -> CHAT_PREFIXES.any { c -> p == c || p.startsWith("$c ") || p.startsWith("${c}_") || p.startsWith("$c-") || (c.length > 4 && p.startsWith(c)) } }) {
        return Source.CHAT
    }
    return Source.OTHER
}

/** Groups shown for a tab + filter, in display order. */
fun visibleGroups(r: ScanResult?, tab: Category, filter: GroupFilter): List<DuplicateGroup> {
    val all = r?.groups?.filter { it.category == tab } ?: return emptyList()
    return all.filter { g ->
        when (filter) {
            GroupFilter.ALL -> true
            GroupFilter.SCREENSHOTS -> g.items.any { it.image.source() == Source.SCREENSHOT }
            GroupFilter.CHAT -> g.items.any { it.image.source() == Source.CHAT }
            GroupFilter.EXACT -> g.kind == MatchKind.EXACT
            GroupFilter.SIMILAR -> g.kind == MatchKind.SIMILAR || g.kind == MatchKind.AI_SIMILAR || g.kind == MatchKind.EDITED
            GroupFilter.BLURRY -> g.kind == MatchKind.BLURRY
            GroupFilter.CONTENT -> g.kind == MatchKind.CONTENT
            GroupFilter.NEAR -> g.kind == MatchKind.NEAR
        }
    }
}

enum class BatchKind { SYSTEM, APP, FILE, FOLDER }

/**
 * The last "move to trash" / delete. SYSTEM = Android system trash (API 30+), undone with a
 * restore request on [uris]. APP = app-private trash batch [batchId]. FILE = document trash batch
 * [batchId]. FOLDER = empty folders deleted for good (no undo).
 */
data class LastBatch(
    val batchId: Long,
    val count: Int,
    val bytes: Long,
    val undone: Boolean = false,
    val system: Boolean = false,
    val uris: List<String> = emptyList(),
    val kind: BatchKind = if (system) BatchKind.SYSTEM else BatchKind.APP,
    val images: Int = 0,
    val videos: Int = 0,
    val files: Int = 0,
    val folders: Int = 0,
    /** Free space before and after, for the "before -> after" card. */
    val spaceBefore: StorageSnapshot? = null,
    val spaceAfter: StorageSnapshot? = null,
) {
    val canUndo: Boolean get() = kind != BatchKind.FOLDER && !undone

    /** e.g. "24 รูป 2 วิดีโอ" */
    val label: String
        get() = buildList {
            if (images > 0) add("$images รูป")
            if (videos > 0) add("$videos วิดีโอ")
            if (files > 0) add("$files ไฟล์")
            if (folders > 0) add("$folders โฟลเดอร์")
            if (isEmpty()) add("$count รายการ")
        }.joinToString(" ")
}

/** "แอปในเครื่อง": [hasAccess] = Usage access is on; [apps] null until loaded. */
data class AppsUi(
    val hasAccess: Boolean = false,
    val loading: Boolean = false,
    val apps: List<AppEntry>? = null,
    val error: String? = null,
)

/** "ล้างเสร็จแล้ว": score and free space before / after, and what went (title, count, bytes). */
data class CleanDone(
    val scoreBefore: Int,
    val scoreAfter: Int,
    /** Bytes of everything cleaned (deleted + moved to the trash). */
    val bytes: Long,
    val spaceBefore: StorageSnapshot,
    val spaceAfter: StorageSnapshot,
    val lines: List<Triple<CleanKind, Int, Long>>,
    /** Cache / temp deleted for good (space already back). */
    val deletedBytes: Long = 0L,
    /** Moved to the trash: the space comes back when the trash is emptied. */
    val trashedBytes: Long = 0L,
    /** Trash batch of [trashedBytes] (0 = none). */
    val batchId: Long = 0L,
    /** Score once [trashedBytes] are deleted for good. */
    val scoreWhenPurged: Int = scoreAfter,
)

/** Last device-cleaning numbers for the home row (score -1 = never scanned). */
data class CleanSummary(val score: Int = -1, val junkBytes: Long = 0L, val scannedMs: Long = 0L, val cleanedMs: Long = 0L)

/** Biggest files inside a listed folder ("แตะเพื่อดูข้างใน"). */
data class FolderPeek(val itemId: Long, val loading: Boolean, val files: List<Pair<String, Long>>)

/** State of the "clean the phone" screen. */
data class CleanUi(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val result: CleanResult? = null,
    val error: String? = null,
)

/** Items per system trash / restore / delete request (bigger ones do not fit through Binder). */
private const val MAX_REQUEST = 1000

private enum class PendingAction { TRASH_SYSTEM, DELETE_ORIGINALS, UNDO_SYSTEM, RESTORE_SYSTEM, PURGE_SYSTEM }

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeCleanApp
    private val repo = app.scanRepo
    private val trash = app.trash
    private val fileTrash = app.fileTrash

    val settings: StateFlow<UiSettings> = app.settings.state
    val progress = repo.progress
    val categoryProgress: StateFlow<Map<Category, CategoryProgress>> = repo.categories
    val paused: StateFlow<Boolean> = repo.paused
    val result = repo.result

    private val _aiAvailable = MutableStateFlow(false)
    val aiAvailable: StateFlow<Boolean> = _aiAvailable.asStateFlow()

    private val _selected = MutableStateFlow<Set<Long>>(emptySet())
    val selected: StateFlow<Set<Long>> = _selected.asStateFlow()

    /** Category tab on the results screen. */
    private val _tab = MutableStateFlow(Category.IMAGE)
    val tab: StateFlow<Category> = _tab.asStateFlow()

    /** The tab + filter "select all" was last used on: there the button takes the picks back. */
    private val _bulk = MutableStateFlow<Pair<Category, GroupFilter>?>(null)
    val bulk: StateFlow<Pair<Category, GroupFilter>?> = _bulk.asStateFlow()

    private val _filter = MutableStateFlow(GroupFilter.ALL)
    val filter: StateFlow<GroupFilter> = _filter.asStateFlow()

    private val _buckets = MutableStateFlow<List<Pair<String, Int>>>(emptyList())
    val buckets: StateFlow<List<Pair<String, Int>>> = _buckets.asStateFlow()

    private val _trashItems = MutableStateFlow<List<TrashItem>>(emptyList())
    val trashItems: StateFlow<List<TrashItem>> = _trashItems.asStateFlow()

    private val _trashSelected = MutableStateFlow<Set<Long>>(emptySet())
    val trashSelected: StateFlow<Set<Long>> = _trashSelected.asStateFlow()

    private val _lastBatch = MutableStateFlow<LastBatch?>(null)
    val lastBatch: StateFlow<LastBatch?> = _lastBatch.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Phone storage (total / free). Refreshed by [refreshStorage]. */
    private val _storage = MutableStateFlow(StorageSnapshot(0L, 0L))
    val storage: StateFlow<StorageSnapshot> = _storage.asStateFlow()

    /** Number of photos / videos in the gallery, for the home cards (-1 = unknown). */
    private val _mediaCounts = MutableStateFlow(-1 to -1)
    val mediaCounts: StateFlow<Pair<Int, Int>> = _mediaCounts.asStateFlow()

    /** Buffered channel: an event sent while the screen is being recreated waits instead of being lost. */
    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events: Flow<UiEvent> = _events.receiveAsFlow()

    val selectedBytes: StateFlow<Long> = combine(result, _selected) { r, sel ->
        r?.groups?.sumOf { g -> g.items.filter { it.image.id in sel }.sumOf { it.image.sizeBytes } } ?: 0L
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    /** Selected items among the groups on screen (tab + filter): the number on the delete button. */
    val selectedInTab: StateFlow<Int> = combine(result, _selected, _tab, _filter) { r, sel, t, f ->
        visibleGroups(r, t, f).sumOf { g ->
            val n = g.items.count { it.image.id in sel }
            // one item of a duplicate group is always kept, even if every item is ticked
            if (!g.kind.singleItems && n == g.items.size && n > 0) n - 1 else n
            }
            }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    // state of the system dialog / app-trash batch currently in flight (guarded by _busy)
    private var pendingAction: PendingAction? = null
    private var pendingBatchId: Long = 0L
    private var pendingImages: List<MediaImage> = emptyList()
    private var pendingTrashIds: List<Long> = emptyList()
    private var pendingSpaceBefore: StorageSnapshot? = null

    /** Rest of a big selection: one system request takes at most [MAX_REQUEST] items. */
    private var pendingQueue: List<List<MediaImage>> = emptyList()
    private var pendingDone: List<MediaImage> = emptyList()
    private var pendingUndoRest: List<String> = emptyList()

    /** Text of the crash of the previous run, shown once on start (null = none). */
    private val _crashReport = MutableStateFlow<String?>(null)
    val crashReport: StateFlow<String?> = _crashReport.asStateFlow()

    fun dismissCrashReport() {
        _crashReport.value = null
    }

    init {
        // picks belong to the scan they were made on: the same file may be something else in the next one
        viewModelScope.launch {
            result.map { it?.finishedAtMs }.distinctUntilChanged().collect {
                _selected.value = emptySet()
                _bulk.value = null
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            _crashReport.value = CrashLog.takeReport(app)
        }
        viewModelScope.launch(Dispatchers.IO) {
            _aiAvailable.value = app.embedder.isAvailable
            runCatching { trash.purgeExpired(30) }
            runCatching { fileTrash.purgeExpired(30) }
            refreshTrashInternal()
        }
        refreshStorage()
    }

    /** Moved or gone. The button offers "select all" again once nothing of that list is picked any more. */
    private fun dropPicks(ids: Set<Long>) {
        val left = _selected.value - ids
        _selected.value = left
        val b = _bulk.value ?: return
        if (visibleGroups(result.value, b.first, b.second).none { g -> g.items.any { it.image.id in left } }) _bulk.value = null
    }

    private fun send(e: UiEvent) {
        _events.trySend(e)
    }

    private fun message(text: String) = send(UiEvent.Message(text))

    // ---------- home ----------

    fun refreshStorage() {
        viewModelScope.launch(Dispatchers.IO) {
            _storage.value = StorageInfo.read(app)
            _mediaCounts.value = countMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI) to
                countMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        }
    }

    private fun countMedia(uri: Uri): Int = try {
        app.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count } ?: -1
    } catch (e: Exception) {
        -1
    }

    /** Tick / untick a category card on the home screen. */
    fun toggleCategory(c: Category) {
        app.settings.update { s ->
            val next = if (c in s.categories) s.categories - c else s.categories + c
            s.copy(categories = next)
        }
    }

    // ---------- scan ----------

    /**
     * Must be called from the UI (main thread, app in foreground) so the foreground service may
     * start. [allowed] = categories whose permission is granted (the UI checks); the others are
     * skipped. Returns false (and does nothing) when no category can be scanned.
     */
    fun startScan(allowed: Set<Category>): Boolean {
        if (repo.isRunning) return true
        val s = settings.value
        val cats = s.categories.intersect(allowed)
        if (cats.isEmpty()) {
            message("เลือกหมวดที่จะสแกนก่อน (และเปิดสิทธิ์ของหมวดนั้น)")
            return false
        }
        repo.prepare(cats)
        val ctx: Context = app
        // Start the foreground service right away, while the app is certainly in the foreground
        // (Android 12+ forbids starting it from the background). It stops itself on IDLE/DONE.
        try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java))
        } catch (e: Exception) {
            // scan still runs; only the notification / background keep-alive is missing
        }
        viewModelScope.launch(Dispatchers.IO) {
            var included: Set<String> = emptySet()
            if (Category.IMAGE in cats && s.excludedBuckets.isNotEmpty()) {
                val all = runCatching { MediaStoreReader.listBuckets(ctx).map { it.first } }.getOrDefault(emptyList())
                included = all.filter { it !in s.excludedBuckets }.toSet()
                if (included.isEmpty() && cats.size == 1) {
                    repo.reset()
                    message("ยังไม่ได้เลือกโฟลเดอร์ที่จะสแกน (ตั้งค่า)")
                    return@launch
                }
            }
            val scanCats = if (Category.IMAGE in cats && s.excludedBuckets.isNotEmpty() && included.isEmpty()) cats - Category.IMAGE else cats
            _selected.value = emptySet()
            repo.start(
                ScanSettings(
                    similarityPercent = s.similarityPercent,
                    includedBuckets = included,
                    excludedBuckets = s.excludedBuckets,
                    aiEnabled = s.aiEnabled && _aiAvailable.value,
                    keepRules = s.keepRules,
                    categories = scanCats,
                    fileTypes = s.fileTypes,
                    nearVersions = s.nearVersions,
                    includeHidden = s.includeHidden,
                )
            )
        }
        // open the results on the first category scanned
        _tab.value = Category.values().first { it in cats }
        _filter.value = GroupFilter.ALL
        return true
    }

    fun cancelScan() = repo.cancel()

    fun setPaused(p: Boolean) = repo.setPaused(p)

    fun scanStartedAtMs(): Long = repo.startedAtMs

    fun refreshBuckets() {
        viewModelScope.launch(Dispatchers.IO) {
            _buckets.value = runCatching { MediaStoreReader.listBuckets(app) }.getOrDefault(emptyList())
        }
    }

    // ---------- results / selection ----------

    fun setTab(c: Category) {
        if (_tab.value != c) _filter.value = GroupFilter.ALL
        _tab.value = c
    }

    fun setFilter(f: GroupFilter) { _filter.value = f }

    fun toggleSelect(imageId: Long) {
        if (_selected.value.isEmpty()) _bulk.value = null // everything picked before is gone
        _selected.value = _selected.value.toMutableSet().also { if (!it.add(imageId)) it.remove(imageId) }
    }

    fun clearSelection() { _selected.value = emptySet() }

    /**
     * "Select all" for the groups on screen (current tab + filter) of the given [kinds]: every item
     * except the one to keep: the user's own choice in that group, else the recommended one. Lone blurry photos and empty folders are picked
     * entirely. Each duplicate group always keeps one item when moved, see [pickedItems].
     */
    fun selectAll(kinds: Set<MatchKind>) {
        val ids = _selected.value.toHashSet()
        for (g in visibleGroups(result.value, _tab.value, _filter.value)) {
            if (g.kind !in kinds || !g.kind.bulkSelectable) continue
            // the user already ticked the recommended one and left another: that one is his choice to keep
            val best = g.items.firstOrNull { it.recommendedKeep } ?: g.items.first()
            val keep = when {
                g.kind.singleItems -> null
                best.image.id !in ids -> best
                else -> g.items.firstOrNull { it.image.id !in ids } ?: best
            }
            for (it in g.items) if (it === keep) ids.remove(it.image.id) else ids.add(it.image.id)
        }
        _selected.value = ids
        _bulk.value = _tab.value to _filter.value
    }

    /** Takes back every pick among the groups on screen; picks behind other filters stay. */
    fun unselectShown() {
        val ids = HashSet<Long>()
        for (g in visibleGroups(result.value, _tab.value, _filter.value)) for (it in g.items) ids.add(it.image.id)
        _selected.value = _selected.value - ids
        _bulk.value = null
    }

    /** Select the engine's suggestion for one group (used by the review screen button). */
    fun autoSelectGroup(group: DuplicateGroup) {
        val cur = _selected.value.toMutableSet()
        for (it in group.items) if (it.recommendedKeep) cur.remove(it.image.id) else cur.add(it.image.id)
        _selected.value = cur
    }

    /** Remove every pick of this group (review screen "skip"). */
    fun clearGroupSelection(group: DuplicateGroup) {
        val ids = group.items.map { it.image.id }.toSet()
        _selected.value = _selected.value - ids
    }

    /** "Not a duplicate": keep the whole group and hide it from future scans. */
    fun markNotDuplicate(group: DuplicateGroup) {
        clearGroupSelection(group)
        repo.markNotDuplicate(group)
        message(
            if (group.kind == MatchKind.BLURRY) "จำไว้แล้ว รูปนี้จะไม่แจ้งว่าเบลอ/มืดอีก (ล้างได้ในตั้งค่า)"
            else "จำไว้แล้ว กลุ่มนี้จะไม่แสดงอีก (ล้างได้ในตั้งค่า)"
        )
        viewModelScope.launch {
            kotlinx.coroutines.delay(400) // the repository saves on its own IO coroutine
            refreshMemory()
        }
    }

    fun groupById(id: Long): DuplicateGroup? = result.value?.groups?.firstOrNull { it.id == id }

    // ---------- move to trash / delete ----------

    /**
     * Items to remove among the groups on screen ([onlyGroupId] = only that group). In duplicate groups
     * one item is always kept, even if the user ticked all of them.
     */
    private fun pickedItems(onlyGroupId: Long?): List<MediaImage> {
        val r = result.value ?: return emptyList()
        val sel = _selected.value
        val out = ArrayList<MediaImage>()
        // never touch picks hidden by the filter: the user cannot see them
        val groups = if (onlyGroupId != null) r.groups.filter { it.id == onlyGroupId } else visibleGroups(r, _tab.value, _filter.value)
        for (g in groups) {
            val picked = g.items.filter { it.image.id in sel }
            if (picked.isEmpty()) continue
            val toDelete = if (!g.kind.singleItems && picked.size == g.items.size) {
                val keep = g.items.firstOrNull { it.recommendedKeep } ?: g.items.first()
                picked.filter { it.image.id != keep.image.id }
            } else picked
            toDelete.forEach { out.add(it.image) }
        }
        return out
    }

    /** How many folders [deleteSelectedFolders] would delete (for the confirm dialog). */
    fun pickedFolderCount(): Int = pickedItems(null).count { it.category == Category.FOLDER }

    /** [onlyGroupId] = move only the selected items of that group (used by the review screen). */
    fun moveSelectionToTrash(onlyGroupId: Long? = null) {
        if (_busy.value) return
        val picked = pickedItems(onlyGroupId)
        if (picked.none { it.category == Category.FILE || it.category == Category.IMAGE || it.category == Category.VIDEO }) return
        _busy.value = true
        val groups = result.value?.groups ?: emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val needsPhotos = picked.any { it.category == Category.IMAGE }
                val needsVideos = picked.any { it.category == Category.VIDEO }
                if ((needsPhotos && !Permissions.mediaGranted(app)) || (needsVideos && !Permissions.videoGranted(app))) {
                    message("ต้องเปิดสิทธิ์รูปภาพและวิดีโอทั้งหมดก่อน จึงย้ายได้")
                    clearPending()
                    return@launch
                }
                pendingSpaceBefore = StorageInfo.read(app)
                val safe = dropWhereKeptCopyIsGone(picked, groups)
                if (safe.size < picked.size) {
                    message("ข้าม ${picked.size - safe.size} รายการ เพราะไฟล์ที่จะเก็บไว้ถูกลบหรือย้ายไปแล้ว สแกนใหม่เพื่ออัปเดต")
                }
                val files = safe.filter { it.category == Category.FILE }
                val media = safe.filter { it.category == Category.IMAGE || it.category == Category.VIDEO }
                when {
                    files.isNotEmpty() -> moveFiles(files)
                    media.isEmpty() -> clearPending()
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                        // Android 11+: system trash, no copy and no extra free space needed
                        try {
                            // one photo that is already gone would make Android refuse the whole request
                            val alive = ResultStore.existingMediaIds(app.contentResolver, media.map { it.id })
                            val gone = media.filter { it.id !in alive }
                            if (gone.isNotEmpty()) {
                                val ids = gone.map { it.id }.toSet()
                                repo.removeImages(ids)
                                dropPicks(ids)
                                message("ข้าม ${gone.size} รายการที่ถูกลบหรือย้ายไปก่อนแล้ว")
                            }
                            val parts = media.filter { it.id in alive }.chunked(MAX_REQUEST)
                            if (parts.isEmpty()) {
                                clearPending()
                            } else {
                                if (parts.size > 1) message("เลือกไว้เยอะ ระบบจะถามยืนยัน ${parts.size} ครั้ง")
                                val sender = SystemTrash.trashRequest(app, parts[0].map { Uri.parse(it.uri) })
                                pendingAction = PendingAction.TRASH_SYSTEM
                                pendingImages = parts[0]
                                pendingQueue = parts.drop(1)
                                pendingDone = emptyList()
                                send(UiEvent.LaunchSystem(sender))
                            }
                        } catch (e: Exception) {
                            clearPending()
                            message("ระบบไม่อนุญาตให้ย้ายเข้าถังขยะ: ${e.message}")
                        }
                    }
                    else -> {
                        // Android 8-10: copy into the app trash, then delete the originals
                        val st = trash.stage(media)
                        if (st.staged.isEmpty()) {
                            message("ย้ายเข้าถังขยะไม่สำเร็จ (พื้นที่เก็บข้อมูลไม่พอหรืออ่านไฟล์ไม่ได้)")
                            clearPending()
                        } else {
                            if (st.failed.isNotEmpty()) message("ข้าม ${st.failed.size} รายการที่คัดลอกไม่สำเร็จ (ไม่ถูกลบ)")
                            pendingBatchId = st.batchId
                            pendingImages = st.staged
                            pendingAction = PendingAction.DELETE_ORIGINALS
                            val ok = trash.deleteOriginalsDirect(st.batchId)
                            finishAppTrashBatch(allDeleted = ok)
                        }
                    }
                }
            } catch (e: Throwable) {
                message("เกิดข้อผิดพลาด: ${e.message}")
                clearPending()
            }
        }
    }

    /**
     * Results can be days old. In a duplicate group, delete nothing unless at least one member
     * that stays behind still exists, so the last copy can never be removed by mistake.
     */
    private fun dropWhereKeptCopyIsGone(picked: List<MediaImage>, groups: List<DuplicateGroup>): List<MediaImage> {
        val pickedIds = picked.map { it.id }.toHashSet()
        val involved = groups.filter { g -> !g.kind.singleItems && g.items.any { it.image.id in pickedIds } }
        if (involved.isEmpty()) return picked
        val survivors = involved.flatMap { g -> g.items.filter { it.image.id !in pickedIds }.map { it.image } }
        val mediaIds = survivors.filter { it.category == Category.IMAGE || it.category == Category.VIDEO }.map { it.id }
        // cannot check = treat as gone, so the last copy is never removed on a guess
        val aliveMedia = ResultStore.existingMediaIds(app.contentResolver, mediaIds, onError = false)
        val drop = HashSet<Long>()
        for (g in involved) {
            val alive = g.items.any { gi ->
                val m = gi.image
                m.id !in pickedIds && when (m.category) {
                    Category.IMAGE, Category.VIDEO -> m.id in aliveMedia
                    Category.FILE -> m.path?.let { java.io.File(it).isFile } ?: false
                    Category.FOLDER -> true
                }
            }
            if (!alive) g.items.forEach { drop.add(it.image.id) }
        }
        return if (drop.isEmpty()) picked else picked.filter { it.id !in drop }
    }

    private suspend fun moveFiles(files: List<MediaImage>) {
        run {
            try {
                val res = fileTrash.moveToTrash(files)
                if (res.failed.isNotEmpty()) message("ย้ายไม่สำเร็จ ${res.failed.size} ไฟล์ (ไฟล์เดิมยังอยู่)")
                if (res.moved.isNotEmpty()) {
                    val ids = res.moved.map { it.id }.toSet()
                    repo.removeImages(ids)
                    dropPicks(ids)
                    _lastBatch.value = LastBatch(
                        batchId = res.batchId,
                        count = res.moved.size,
                        bytes = res.moved.sumOf { it.sizeBytes },
                        kind = BatchKind.FILE,
                        files = res.moved.size,
                        spaceBefore = pendingSpaceBefore,
                        spaceAfter = StorageInfo.read(app),
                    )
                    refreshTrashInternal()
                    send(UiEvent.GoDone)
                }
            } catch (e: Throwable) {
                message("เกิดข้อผิดพลาด: ${e.message}")
            } finally {
                clearPending()
            }
        }
    }

    /** Empty folders: deleted for good after the user confirmed the dialog (no trash for folders). */
    fun deleteSelectedFolders() {
        if (_busy.value) return
        val folders = pickedItems(null).filter { it.category == Category.FOLDER }
        if (folders.isEmpty()) return
        _busy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            val before = StorageInfo.read(app)
            try {
                val (n, failed) = FolderCleaner.delete(folders)
                val failedIds = failed.map { it.id }.toSet()
                val done = folders.filter { it.id !in failedIds }
                if (failed.isNotEmpty()) message("ลบไม่ได้ ${failed.size} โฟลเดอร์ (มีข้อมูลเพิ่มตั้งแต่สแกน มีข้อมูลในโฟลเดอร์ซ่อน หรือไม่มีสิทธิ์)")
                if (done.isNotEmpty()) {
                    val ids = done.map { it.id }.toSet()
                    repo.removeImages(ids)
                    dropPicks(ids)
                    _lastBatch.value = LastBatch(
                        batchId = 0L,
                        count = n,
                        bytes = done.sumOf { it.sizeBytes },
                        kind = BatchKind.FOLDER,
                        folders = n,
                        spaceBefore = before,
                        spaceAfter = StorageInfo.read(app),
                    )
                    send(UiEvent.GoDone)
                }
            } catch (e: Throwable) {
                message("เกิดข้อผิดพลาด: ${e.message}")
            } finally {
                _busy.value = false
            }
        }
    }

    private fun countsOf(items: List<MediaImage>) =
        items.count { it.category == Category.IMAGE } to items.count { it.category == Category.VIDEO }

    /** Result of any system confirmation dialog launched through [UiEvent.LaunchSystem]. */
    fun onSystemResult(confirmed: Boolean) {
        val action = pendingAction
        if (action == null) {
            _busy.value = false
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var waiting = false // the next system dialog of the same action is on its way
            try {
                when (action) {
                    PendingAction.TRASH_SYSTEM -> {
                        if (confirmed) pendingDone = pendingDone + pendingImages
                        if (confirmed && pendingQueue.isNotEmpty()) {
                            val next = pendingQueue[0]
                            val sender = try {
                                SystemTrash.trashRequest(app, next.map { Uri.parse(it.uri) })
                            } catch (e: Exception) {
                                message("รายการที่เหลือย้ายไม่สำเร็จ: ${e.message}")
                                null
                            }
                            if (sender != null) {
                                pendingImages = next
                                pendingQueue = pendingQueue.drop(1)
                                waiting = true
                                send(UiEvent.LaunchSystem(sender))
                                return@launch
                            }
                        }
                        val images = pendingDone
                        if (images.isNotEmpty()) {
                            val ids = images.map { it.id }.toSet()
                            repo.removeImages(ids)
                            dropPicks(ids)
                            val (ni, nv) = countsOf(images)
                            _lastBatch.value = LastBatch(
                                batchId = 0L,
                                count = images.size,
                                bytes = images.sumOf { it.sizeBytes },
                                system = true,
                                uris = images.map { it.uri },
                                images = ni,
                                videos = nv,
                                spaceBefore = pendingSpaceBefore,
                                spaceAfter = StorageInfo.read(app),
                            )
                            refreshTrashInternal()
                            send(UiEvent.GoDone)
                        } else {
                            message("ยกเลิกแล้ว ไม่มีรายการถูกลบ")
                        }
                    }
                    PendingAction.UNDO_SYSTEM -> {
                        if (confirmed) {
                            val rest = pendingUndoRest
                            refreshTrashInternal()
                            if (rest.isEmpty()) {
                                _lastBatch.value = _lastBatch.value?.copy(undone = true)
                                message("กู้คืนแล้ว (สแกนใหม่เพื่อให้แสดงในรายการ)")
                            } else {
                                val still = rest.toHashSet()
                                _lastBatch.value = _lastBatch.value?.copy(
                                    uris = rest, count = rest.size, images = 0, videos = 0,
                                    bytes = _trashItems.value.filter { it.contentUri in still }.sumOf { it.sizeBytes },
                                )
                                message("กู้คืนแล้วบางส่วน เหลืออีก ${rest.size} รายการ กดเลิกทำอีกครั้ง")
                            }
                        }
                    }
                    PendingAction.RESTORE_SYSTEM -> {
                        if (confirmed) {
                            refreshTrashInternal()
                            message("กู้คืนแล้ว ${pendingTrashIds.size} รายการ")
                        }
                    }
                    PendingAction.PURGE_SYSTEM -> {
                        if (confirmed) {
                            refreshTrashInternal()
                            message("ลบถาวร ${pendingTrashIds.size} รายการ")
                        }
                    }
                    PendingAction.DELETE_ORIGINALS -> Unit // not used with a dialog
                        }
                    } finally {
                        if (!waiting) clearPending()
                    }
        }
    }

    private suspend fun finishAppTrashBatch(allDeleted: Boolean) {
        val batch = pendingBatchId
        val images = pendingImages
        try {
            // keep the copies even on partial failure so nothing can be lost
            trash.commit(batch)
            refreshTrashInternal()
            if (allDeleted) {
                val ids = images.map { it.id }.toSet()
                repo.removeImages(ids)
                dropPicks(ids)
                val (ni, nv) = countsOf(images)
                _lastBatch.value = LastBatch(
                    batchId = batch,
                    count = images.size,
                    bytes = images.sumOf { it.sizeBytes },
                    images = ni,
                    videos = nv,
                    spaceBefore = pendingSpaceBefore,
                    spaceAfter = StorageInfo.read(app),
                )
                send(UiEvent.GoDone)
            } else {
                message("ลบสำเร็จบางส่วน รายการที่คัดลอกไว้อยู่ในถังขยะ สแกนใหม่เพื่ออัปเดตรายการ")
            }
        } finally {
            clearPending()
        }
    }

    private fun clearPending() {
        pendingAction = null
        pendingBatchId = 0L
        pendingImages = emptyList()
        pendingTrashIds = emptyList()
        pendingQueue = emptyList()
        pendingDone = emptyList()
        pendingUndoRest = emptyList()
        pendingSpaceBefore = null
        _busy.value = false
    }

    fun undoLast() {
        val b = _lastBatch.value ?: return
        if (!b.canUndo || _busy.value) return
        _busy.value = true
        if (b.kind == BatchKind.SYSTEM) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                clearPending()
                return
            }
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val inTrash = SystemTrash.list(app).mapNotNull { it.contentUri }.toHashSet()
                    val uris = b.uris.filter { it in inTrash }
                    if (uris.isEmpty()) {
                        clearPending()
                        message("ไม่พบรายการนี้ในถังขยะแล้ว อาจกู้คืนหรือลบถาวรไปก่อนหน้านี้")
                    } else {
                        if (uris.size > MAX_REQUEST) message("กู้คืนได้ครั้งละ $MAX_REQUEST รายการ กดอีกครั้งสำหรับที่เหลือ")
                        val sender = SystemTrash.restoreRequest(app, uris.take(MAX_REQUEST).map { Uri.parse(it) })
                        pendingAction = PendingAction.UNDO_SYSTEM
                        pendingUndoRest = uris.drop(MAX_REQUEST)
                        send(UiEvent.LaunchSystem(sender))
                    }
                } catch (e: Exception) {
                    clearPending()
                    message("กู้คืนไม่สำเร็จ: ${e.message}")
                }
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val n = if (b.kind == BatchKind.FILE) fileTrash.undo(b.batchId) else trash.undo(b.batchId)
                val all = n >= b.count
                if (all) _lastBatch.value = b.copy(undone = true)
                refreshTrashInternal()
                // undoing a device clean: the summary is stale and the files are back, scan again
                val cd = _cleanDone.value
                if (n > 0 && cd != null && b.kind == BatchKind.FILE && cd.batchId == b.batchId) {
                    val left = fileTrash.list().filter { it.batchId == b.batchId }
                    _cleanDone.value = cd.copy(
                        trashedBytes = left.sumOf { it.sizeBytes },
                        batchId = if (left.isEmpty()) 0L else cd.batchId,
                    )
                    startCleanScan()
                }
                message(
                    if (all) "กู้คืนแล้ว $n รายการ (สแกนใหม่เพื่อให้แสดงในรายการ)"
                    else "กู้คืนได้ $n จาก ${b.count} รายการ ที่เหลือดูได้ในหน้าถังขยะ"
                )
            } catch (e: Throwable) {
                message("กู้คืนไม่สำเร็จ: ${e.message}")
            } finally {
                clearPending()
            }
        }
    }

    // ---------- trash screen ----------

    fun refreshTrash() {
        viewModelScope.launch(Dispatchers.IO) { refreshTrashInternal() }
    }

    /** System trash (Android 11+), app trash copies (Android 8-10 / MeClean 1.0) and trashed documents. */
    private suspend fun refreshTrashInternal() {
        val appItems = runCatching { trash.list() }.getOrDefault(emptyList())
        val fileItems = runCatching { fileTrash.list() }.getOrDefault(emptyList())
        val systemItems = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) SystemTrash.list(app) else emptyList()
        val items = systemItems + appItems + fileItems
        _trashItems.value = items
        val valid = items.map { it.id }.toHashSet()
        _trashSelected.value = _trashSelected.value.filter { it in valid }.toSet()
    }

    fun toggleTrashSelect(id: Long) {
        _trashSelected.value = _trashSelected.value.toMutableSet().also { if (!it.add(id)) it.remove(id) }
    }

    fun selectAllTrash() {
        val all = _trashItems.value.map { it.id }.toSet()
        _trashSelected.value = if (_trashSelected.value.size == all.size) emptySet() else all
    }

    fun restoreSelectedTrash() = actOnSelectedTrash(restore = true)

    fun deleteSelectedTrashForever() = actOnSelectedTrash(restore = false)

    /**
     * App-trash and document items are handled directly; system-trash items need one system
     * dialog, shown after the direct ones are done.
     */
    private fun actOnSelectedTrash(restore: Boolean) {
        if (_busy.value) return
        val sel = _trashSelected.value
        val picked = _trashItems.value.filter { it.id in sel }
        val systemItems = picked.filter { it.isSystem }
        val fileItems = picked.filter { !it.isSystem && fileTrash.owns(it.id) }
        val appItems = picked.filter { !it.isSystem && !fileTrash.owns(it.id) }
        if (picked.isEmpty()) return
        _busy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            var handedToDialog = false
            try {
                var n = 0
                if (appItems.isNotEmpty()) {
                    val ids = appItems.map { it.id }
                    n += if (restore) trash.restore(ids) else trash.deletePermanently(ids)
                }
                if (fileItems.isNotEmpty()) {
                    val ids = fileItems.map { it.id }
                    n += if (restore) fileTrash.restore(ids) else fileTrash.deletePermanently(ids)
                }
                if (appItems.isNotEmpty() || fileItems.isNotEmpty()) {
                    refreshTrashInternal()
                    if (!restore && fileItems.isNotEmpty() && app.settings.cleanScore >= 0) {
                        rescoreAfterPurge()
                    }
                    if (systemItems.isEmpty()) message(if (restore) "กู้คืนแล้ว $n รายการ" else "ลบถาวร $n รายการ")
                }
                if (systemItems.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // the list may be old: a request naming an item that is gone is refused as a whole
                    val still = SystemTrash.list(app).map { it.id }.toHashSet()
                    val live = systemItems.filter { it.id in still }.take(MAX_REQUEST)
                    if (live.isEmpty()) {
                        refreshTrashInternal()
                        message("รายการที่เลือกไม่อยู่ในถังขยะแล้ว")
                        return@launch
                    }
                    if (systemItems.size > MAX_REQUEST) message("ระบบทำได้ครั้งละ $MAX_REQUEST รายการ กดอีกครั้งสำหรับที่เหลือ")
                    val uris = live.mapNotNull { it.contentUri }.map { Uri.parse(it) }
                    val sender = if (restore) SystemTrash.restoreRequest(app, uris) else SystemTrash.deleteRequest(app, uris)
                    pendingAction = if (restore) PendingAction.RESTORE_SYSTEM else PendingAction.PURGE_SYSTEM
                    pendingTrashIds = live.map { it.id }
                    handedToDialog = true
                    send(UiEvent.LaunchSystem(sender))
                }
            } catch (e: Throwable) {
                message((if (restore) "กู้คืนไม่สำเร็จ: " else "ลบไม่สำเร็จ: ") + (e.message ?: ""))
                handedToDialog = false
            } finally {
                if (!handedToDialog) clearPending()
            }
        }
    }

    // ---------- settings ----------

    fun updateSettings(transform: (UiSettings) -> UiSettings) {
        app.settings.update(transform)
    }

    fun lastScanMs(): Long = app.settings.lastScanMs
    fun lastScanImages(): Int = app.settings.lastScanImages

    private val _memory = MutableStateFlow(0 to 0L)
    /** (groups marked "not a duplicate", bytes of the saved result) for the settings screen. */
    val memory: StateFlow<Pair<Int, Long>> = _memory.asStateFlow()

    /** Blurry / dark photos the user chose to keep ("เก็บไว้"). */
    private val _keptBlurry = MutableStateFlow(0)
    val keptBlurry: StateFlow<Int> = _keptBlurry.asStateFlow()

    fun refreshMemory() {
        viewModelScope.launch(Dispatchers.IO) {
            _memory.value = repo.ignoredCount() to repo.savedBytes()
            _keptBlurry.value = repo.keptBlurryCount()
        }
    }

    fun clearKeptBlurry() {
        viewModelScope.launch(Dispatchers.IO) {
            repo.clearKeptBlurry()
            _keptBlurry.value = 0
            message("ล้างรายการรูปเบลอ/มืดที่เก็บไว้แล้ว สแกนใหม่เพื่อให้กลับมาแสดง")
        }
    }

    fun clearIgnored() {
        viewModelScope.launch(Dispatchers.IO) {
            repo.clearIgnored()
            _memory.value = repo.ignoredCount() to repo.savedBytes()
            message("ล้างรายการ \"ไม่ใช่ภาพซ้ำ\" แล้ว สแกนใหม่เพื่อให้กลับมาแสดง")
        }
    }

    fun clearSavedResult() {
        if (repo.isRunning) return
        repo.clearSaved()
        _selected.value = emptySet()
        viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(300)
            _memory.value = repo.ignoredCount() to repo.savedBytes()
        }
        message("ล้างผลสแกนที่บันทึกไว้แล้ว")
    }

    // ---------- clean the phone ----------

    private val _clean = MutableStateFlow(CleanUi())
    val clean: StateFlow<CleanUi> = _clean.asStateFlow()

    private val _cleanSelected = MutableStateFlow<Set<Long>>(emptySet())
    val cleanSelected: StateFlow<Set<Long>> = _cleanSelected.asStateFlow()

    private val _cleanDone = MutableStateFlow<CleanDone?>(null)
    val cleanDone: StateFlow<CleanDone?> = _cleanDone.asStateFlow()

    private val _peek = MutableStateFlow<FolderPeek?>(null)
    val peek: StateFlow<FolderPeek?> = _peek.asStateFlow()

    private var cleanJob: Job? = null

    // declared after init {}: must not be touched from there (property order)
    private val _cleanSummary = MutableStateFlow(readCleanSummary())
    val cleanSummary: StateFlow<CleanSummary> = _cleanSummary.asStateFlow()

    private fun readCleanSummary(): CleanSummary {
        val s = app.settings
        return CleanSummary(s.cleanScore, s.cleanJunkBytes, s.cleanScannedMs, s.lastCleanedMs)
    }

    fun refreshCleanSummary() {
        _cleanSummary.value = readCleanSummary()
    }

    /** Needs "All files access" (the UI checks first). Pre-ticks the recommended items when done. */
    fun startCleanScan() {
        if (cleanJob?.isActive == true) return
        _clean.value = CleanUi(running = true)
        cleanJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val raw = CleanScanner(app).scan { d, t -> _clean.update { it.copy(done = d, total = t) } }
                val r = raw.copy(items = raw.items.distinctBy { it.id }) // a repeated id would crash the list
                _clean.value = CleanUi(result = r)
                _cleanSelected.value = r.items.filter { it.recommended }.map { it.id }.toSet()
                saveCleanSummary(r)
            } catch (e: CancellationException) {
                _clean.value = CleanUi()
                throw e
            } catch (e: Throwable) {
                _clean.value = CleanUi(error = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Score of [junk] bytes on the current storage (free space as it is now). */
    fun scoreFor(junk: Long): Int {
        val st = _storage.value
        return cleanScore(junk, st.totalBytes, st.freeBytes)
    }

    private fun saveCleanSummary(r: CleanResult) {
        try {
            val st = StorageInfo.read(app)
            _storage.value = st
            val junk = r.recommendedBytes()
            app.settings.cleanJunkBytes = junk
            app.settings.cleanScore = cleanScore(junk, st.totalBytes, st.freeBytes)
            app.settings.cleanScannedMs = System.currentTimeMillis()
            app.settings.cleanTrashedJunk = 0L
            refreshCleanSummary()
        } catch (e: Exception) {
            // summary is only a hint
        }
    }

    /** Score after something left the trash for good: only junk no longer lying there is forgotten. */
    private suspend fun rescoreAfterPurge(): Int {
        val st = StorageInfo.read(app)
        _storage.value = st
        val inTrash = fileTrash.list().sumOf { it.sizeBytes }
        val junk = app.settings.cleanTrashedJunk.coerceIn(0L, inTrash)
        app.settings.cleanTrashedJunk = junk
        val score = cleanScore(app.settings.cleanJunkBytes + junk, st.totalBytes, st.freeBytes)
        app.settings.cleanScore = score
        refreshCleanSummary()
        return score
    }

    fun cancelCleanScan() {
        cleanJob?.cancel()
    }

    fun toggleClean(id: Long) {
        _cleanSelected.value = _cleanSelected.value.toMutableSet().also { if (!it.add(id)) it.remove(id) }
    }

    /** "เลือกที่แนะนำ": exactly the recommended items. */
    fun selectRecommendedClean() {
        val items = _clean.value.result?.items ?: return
        _cleanSelected.value = items.filter { it.recommended }.map { it.id }.toSet()
    }

    /** Tick / untick every item of one kind (section checkbox, "เลือกทั้งหมด"). */
    fun setKindSelected(kind: CleanKind, on: Boolean) {
        val ids = _clean.value.result?.items?.filter { it.kind == kind }?.map { it.id } ?: return
        _cleanSelected.value = if (on) _cleanSelected.value + ids else _cleanSelected.value - ids.toSet()
    }

    /** "ล้างทั้งหมดที่แนะนำ": tick exactly the recommended items and move them. */
    fun cleanAllRecommended() {
        selectRecommendedClean()
        moveCleanToTrash()
    }

    fun peekFolder(item: CleanItem) {
        if (!item.isDir) return
        _peek.value = FolderPeek(item.id, true, emptyList())
        viewModelScope.launch(Dispatchers.IO) {
            val files = CleanTools.largestInside(java.io.File(item.path))
            if (_peek.value?.itemId == item.id) _peek.value = FolderPeek(item.id, false, files)
        }
    }

    fun closePeek() {
        _peek.value = null
    }

    /**
     * Cleans the ticked items ([onlyKind]: just that kind). Regenerable cache / temp / empty
     * folders are deleted for good (that is what frees space); everything else goes to the MeClean
     * trash (30 days, restorable; its space comes back when the trash is emptied).
     */
    fun moveCleanToTrash(onlyKind: CleanKind? = null) {
        if (_busy.value) return
        val r = _clean.value.result ?: return
        val sel = _cleanSelected.value
        val pool = if (onlyKind == null) r.items else r.items.filter { it.kind == onlyKind }
        // a folder that is moved takes its contents with it: drop items inside another picked folder
        val picked = com.meclean.app.clean.pickedItems(pool, sel)
        if (picked.isEmpty()) return
        _busy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val before = StorageInfo.read(app)
                val scoreBefore = cleanScore(r.recommendedBytes(), before.totalBytes, before.freeBytes)
                val doneItems = ArrayList<CleanItem>()
                var deletedBytes = 0L
                var failed = 0
                val toTrash = ArrayList<CleanItem>()
                val freedById = HashMap<Long, Long>()
                for (item in picked) {
                    if (item.regenerable) {
                        val freed = CleanTools.deleteRegenerable(item)
                        if (freed > 0L) deletedBytes += freed
                        // partly deleted (something inside could not go): stays listed
                        if (freed >= 0L && !java.io.File(item.path).exists()) {
                            doneItems.add(item)
                            freedById[item.id] = freed
                        } else {
                            failed++
                        }
                    } else {
                        toTrash.add(item)
                    }
                }
                var batchId = 0L
                var trashedBytes = 0L
                if (toTrash.isNotEmpty()) {
                    val res = fileTrash.moveToTrash(toTrash.map { it.toMediaImage() })
                    failed += res.failed.size
                    val movedIds = res.moved.map { it.id }.toSet()
                    val moved = toTrash.filter { it.id in movedIds }
                    doneItems.addAll(moved)
                    trashedBytes = moved.sumOf { it.sizeBytes }
                    if (moved.isNotEmpty()) {
                        batchId = res.batchId
                        _lastBatch.value = LastBatch(
                            batchId = res.batchId,
                            count = moved.size,
                            bytes = trashedBytes,
                            kind = BatchKind.FILE,
                            files = moved.size,
                            spaceBefore = before,
                        )
                    }
                }
                if (failed > 0) message("ล้างไม่สำเร็จ $failed รายการ (ไฟล์เดิมยังอยู่)")
                if (doneItems.isEmpty()) return@launch
                // items inside a cleaned folder went with it: drop them from the list too
                val doneIds = doneItems.map { it.id }.toSet()
                val doneDirs = HashSet<String>()
                for (it in doneItems) if (it.isDir) doneDirs.add(it.path.trimEnd('/'))
                fun underDone(path: String): Boolean {
                    var p = path.trimEnd('/').substringBeforeLast('/', "")
                    while (p.isNotEmpty()) {
                        if (p in doneDirs) return true
                        p = p.substringBeforeLast('/', "")
                    }
                    return false
                }
                val gone = r.items.filter { it.id in doneIds || underDone(it.path) }.map { it.id }.toSet()
                var left: CleanResult? = null
                _clean.update { st ->
                    val nr = st.result?.copy(items = st.result.items.filter { it.id !in gone })
                    left = nr
                    st.copy(result = nr)
                }
                _cleanSelected.value = _cleanSelected.value - gone
                repo.removePaths(doneItems.filter { !it.isDir }.map { it.path }.toSet(), doneDirs)
                val after = StorageInfo.read(app)
                _storage.value = after
                _lastBatch.update { b -> b?.copy(spaceAfter = after) }
                val junkLeft = left?.recommendedBytes() ?: 0L
                // junk in the trash still uses space: it counts until it is deleted for good. Files the
                // user picked on top (large, old ...) were never counted as junk.
                val movedJunk = doneItems.filter { it.recommended && !it.regenerable }.sumOf { it.sizeBytes }
                val scoreAfter = cleanScore(junkLeft + movedJunk, after.totalBytes, after.freeBytes)
                _cleanDone.value = CleanDone(
                    scoreBefore = scoreBefore,
                    scoreAfter = scoreAfter,
                    bytes = deletedBytes + trashedBytes,
                    spaceBefore = before,
                    spaceAfter = after,
                    lines = doneItems.groupBy { it.kind }.toSortedMap()
                        .map { (k, v) -> Triple(k, v.size, v.sumOf { freedById[it.id] ?: it.sizeBytes }) },
                    deletedBytes = deletedBytes,
                    trashedBytes = trashedBytes,
                    batchId = batchId,
                    scoreWhenPurged = cleanScore(junkLeft, after.totalBytes, after.freeBytes + trashedBytes),
                    )
                app.settings.cleanJunkBytes = junkLeft
                app.settings.cleanScore = scoreAfter
                app.settings.cleanTrashedJunk = movedJunk
                app.settings.lastCleanedMs = System.currentTimeMillis()
                refreshCleanSummary()
                refreshTrashInternal()
                send(UiEvent.GoCleanDone)
            } catch (e: Throwable) {
                message("เกิดข้อผิดพลาด: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                _busy.value = false
            }
        }
    }

    /** "ลบถาวรเลย" on the done screen: empties just the batch that cleaning put in the trash. */
    fun purgeCleanBatch() {
        val d = _cleanDone.value ?: return
        if (d.batchId == 0L || d.trashedBytes <= 0L || _busy.value) return
        _busy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val ids = fileTrash.list().filter { it.batchId == d.batchId }.map { it.id }
                val n = if (ids.isEmpty()) 0 else fileTrash.deletePermanently(ids)
                val left = fileTrash.list().filter { it.batchId == d.batchId }
                val leftBytes = left.sumOf { it.sizeBytes }.coerceAtMost(d.trashedBytes)
                val score = rescoreAfterPurge()
                val after = _storage.value
                _cleanDone.value = d.copy(
                    scoreAfter = score,
                    deletedBytes = d.deletedBytes + (if (n > 0) d.trashedBytes - leftBytes else 0L),
                    trashedBytes = leftBytes,
                    batchId = if (left.isEmpty()) 0L else d.batchId,
                    spaceAfter = after,
                )
                if (left.isEmpty()) _lastBatch.update { b -> if (b?.batchId == d.batchId) null else b }
                else message("ลบไม่ได้ ${left.size} รายการ ยังอยู่ในถังขยะ")
                refreshTrashInternal()
                message("ลบถาวรแล้ว $n รายการ")
            } catch (e: Throwable) {
                message("ลบไม่สำเร็จ: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                _busy.value = false
            }
        }
    }

    fun clearAppCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val freed = CleanTools.clearAppCache(app)
            _clean.update { st -> st.copy(result = st.result?.copy(appCacheBytes = 0L)) }
            message("ล้างแคชของ MeClean แล้ว ${formatBytes(freed)}")
        }
    }

    // ---------- apps on the phone ----------

    private val _apps = MutableStateFlow(AppsUi())
    val apps: StateFlow<AppsUi> = _apps.asStateFlow()
    private var appsJob: Job? = null

    /** Re-checks Usage access; loads the list when it is on (again on [force], e.g. after an uninstall). */
    fun refreshApps(force: Boolean = false) {
        val access = AppScanner.hasUsageAccess(app)
        _apps.update { it.copy(hasAccess = access) }
        if (!access) return
        if (appsJob?.isActive == true) return
        if (!force && _apps.value.apps != null) return
        _apps.update { it.copy(loading = true, error = null) }
        appsJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val list = AppScanner(app).scan()
                _apps.update { it.copy(loading = false, apps = list) }
            } catch (e: CancellationException) {
                _apps.update { it.copy(loading = false) }
                throw e
            } catch (e: Throwable) {
                _apps.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }
}
