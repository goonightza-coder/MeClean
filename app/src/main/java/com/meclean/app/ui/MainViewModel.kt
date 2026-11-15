package com.meclean.app.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meclean.app.MeCleanApp
import com.meclean.app.data.ScanService
import com.meclean.app.data.UiSettings
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.MatchKind
import com.meclean.app.model.MediaImage
import com.meclean.app.model.ScanSettings
import com.meclean.app.scan.MediaStoreReader
import com.meclean.app.trash.SystemTrash
import com.meclean.app.trash.TrashItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface UiEvent {
    /** Show a system confirmation dialog; its result must be passed to [MainViewModel.onSystemResult]. */
    class LaunchSystem(val sender: IntentSender) : UiEvent
    class Message(val text: String) : UiEvent
    object GoDone : UiEvent
}

/**
 * The last "move to trash". [system] = Android system trash (API 30+), undone with a
 * restore request on [uris]. Otherwise [batchId] is a batch of the app-private trash.
 */
data class LastBatch(
    val batchId: Long,
    val count: Int,
    val bytes: Long,
    val undone: Boolean = false,
    val system: Boolean = false,
    val uris: List<String> = emptyList(),
)

private enum class PendingAction { TRASH_SYSTEM, DELETE_ORIGINALS, UNDO_SYSTEM, RESTORE_SYSTEM, PURGE_SYSTEM }

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeCleanApp
    private val repo = app.scanRepo
    private val trash = app.trash

    val settings: StateFlow<UiSettings> = app.settings.state
    val progress = repo.progress
    val result = repo.result

    private val _aiAvailable = MutableStateFlow(false)
    val aiAvailable: StateFlow<Boolean> = _aiAvailable.asStateFlow()

    private val _selected = MutableStateFlow<Set<Long>>(emptySet())
    val selected: StateFlow<Set<Long>> = _selected.asStateFlow()

    private val _filter = MutableStateFlow<MatchKind?>(null)
    val filter: StateFlow<MatchKind?> = _filter.asStateFlow()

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

    /** Buffered channel: an event sent while the screen is being recreated waits instead of being lost. */
    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events: Flow<UiEvent> = _events.receiveAsFlow()

    val selectedBytes: StateFlow<Long> = combine(result, _selected) { r, sel ->
        r?.groups?.sumOf { g -> g.items.filter { it.image.id in sel }.sumOf { it.image.sizeBytes } } ?: 0L
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    // state of the system dialog / app-trash batch currently in flight (guarded by _busy)
    private var pendingAction: PendingAction? = null
    private var pendingBatchId: Long = 0L
    private var pendingImages: List<MediaImage> = emptyList()
    private var pendingTrashIds: List<Long> = emptyList()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _aiAvailable.value = app.embedder.isAvailable
            runCatching { trash.purgeExpired(30) }
            refreshTrashInternal()
        }
    }

    private fun send(e: UiEvent) {
        _events.trySend(e)
    }

    private fun message(text: String) = send(UiEvent.Message(text))

    // ---------- scan ----------

    /** Must be called from the UI (main thread, app in foreground) so the foreground service may start. */
    fun startScan() {
        if (repo.isRunning) return
        repo.prepare()
        val ctx: Context = app
        // Start the foreground service right away, while the app is certainly in the foreground
        // (Android 12+ forbids starting it from the background). It stops itself on IDLE/DONE.
        try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java))
        } catch (e: Exception) {
            // scan still runs; only the notification / background keep-alive is missing
        }
        viewModelScope.launch(Dispatchers.IO) {
            val s = settings.value
            val all = runCatching { MediaStoreReader.listBuckets(ctx).map { it.first } }.getOrDefault(emptyList())
            val included: Set<String> =
                if (s.excludedBuckets.isEmpty()) emptySet() else all.filter { it !in s.excludedBuckets }.toSet()
            if (s.excludedBuckets.isNotEmpty() && included.isEmpty()) {
                repo.reset()
                message("ยังไม่ได้เลือกโฟลเดอร์ที่จะสแกน (ตั้งค่า)")
                return@launch
            }
            _selected.value = emptySet()
            repo.start(
                ScanSettings(
                    similarityPercent = s.similarityPercent,
                    includedBuckets = included,
                    aiEnabled = s.aiEnabled && _aiAvailable.value,
                    keepRules = s.keepRules,
                )
            )
        }
    }

    fun cancelScan() = repo.cancel()

    fun refreshBuckets() {
        viewModelScope.launch(Dispatchers.IO) {
            _buckets.value = runCatching { MediaStoreReader.listBuckets(app) }.getOrDefault(emptyList())
        }
    }

    // ---------- selection ----------

    fun setFilter(kind: MatchKind?) { _filter.value = kind }

    fun toggleSelect(imageId: Long) {
        _selected.value = _selected.value.toMutableSet().also { if (!it.add(imageId)) it.remove(imageId) }
    }

    fun clearSelection() { _selected.value = emptySet() }

    /**
     * One-tap auto select: in every duplicate group (exact, similar and AI) pick every image except
     * the one the engine recommends keeping. Lone blurry/dark images are never auto-picked, and
     * picks the user made on them are kept. Each group always keeps one image when moved.
     */
    fun autoSelect() {
        val r = result.value ?: return
        val ids = _selected.value.toHashSet()
        for (g in r.groups) {
            if (g.kind == MatchKind.BLURRY) continue
            for (it in g.items) {
                if (it.recommendedKeep) ids.remove(it.image.id) else ids.add(it.image.id)
            }
        }
        _selected.value = ids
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

    fun groupById(id: Long): DuplicateGroup? = result.value?.groups?.firstOrNull { it.id == id }

    // ---------- move to trash ----------

    /** [onlyGroupId] = move only the selected items of that group (used by the review screen). */
    fun moveSelectionToTrash(onlyGroupId: Long? = null) {
        val r = result.value ?: return
        if (_busy.value) return
        val sel = _selected.value
        if (sel.isEmpty()) return
        val images = ArrayList<MediaImage>()
        for (g in r.groups) {
            if (onlyGroupId != null && g.id != onlyGroupId) continue
            val picked = g.items.filter { it.image.id in sel }
            if (picked.isEmpty()) continue
            // never remove every copy: if the whole group is selected, keep the recommended one
            val toDelete = if (g.kind != MatchKind.BLURRY && picked.size == g.items.size) {
                val keep = g.items.firstOrNull { it.recommendedKeep } ?: g.items.first()
                picked.filter { it.image.id != keep.image.id }
            } else picked
            toDelete.forEach { images.add(it.image) }
        }
        if (images.isEmpty()) return
        _busy.value = true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Android 11+: system trash, no copy and no extra free space needed
            try {
                val sender = SystemTrash.trashRequest(app, images.map { Uri.parse(it.uri) })
                pendingAction = PendingAction.TRASH_SYSTEM
                pendingImages = images
                send(UiEvent.LaunchSystem(sender))
            } catch (e: Exception) {
                clearPending()
                message("ระบบไม่อนุญาตให้ย้ายรูปเข้าถังขยะ: ${e.message}")
            }
            return
        }

        // Android 8-10: copy into the app trash, then delete the originals
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val st = trash.stage(images)
                if (st.staged.isEmpty()) {
                    message("ย้ายเข้าถังขยะไม่สำเร็จ (พื้นที่เก็บข้อมูลไม่พอหรืออ่านไฟล์ไม่ได้)")
                    clearPending()
                    return@launch
                }
                if (st.failed.isNotEmpty()) message("ข้าม ${st.failed.size} รูปที่คัดลอกไม่สำเร็จ (ไม่ถูกลบ)")
                pendingBatchId = st.batchId
                pendingImages = st.staged
                pendingAction = PendingAction.DELETE_ORIGINALS
                val ok = trash.deleteOriginalsDirect(st.batchId)
                finishAppTrashBatch(allDeleted = ok)
            } catch (e: Throwable) {
                message("เกิดข้อผิดพลาด: ${e.message}")
                clearPending()
            }
        }
    }

    /** Result of any system confirmation dialog launched through [UiEvent.LaunchSystem]. */
    fun onSystemResult(confirmed: Boolean) {
        val action = pendingAction
        if (action == null) {
            _busy.value = false
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                when (action) {
                    PendingAction.TRASH_SYSTEM -> {
                        val images = pendingImages
                        if (confirmed) {
                            val ids = images.map { it.id }.toSet()
                            repo.removeImages(ids)
                            _selected.value = _selected.value - ids
                            _lastBatch.value = LastBatch(
                                batchId = 0L,
                                count = images.size,
                                bytes = images.sumOf { it.sizeBytes },
                                system = true,
                                uris = images.map { it.uri },
                            )
                            refreshTrashInternal()
                            send(UiEvent.GoDone)
                        } else {
                            message("ยกเลิกแล้ว ไม่มีรูปถูกลบ")
                        }
                    }
                    PendingAction.UNDO_SYSTEM -> {
                        if (confirmed) {
                            _lastBatch.value = _lastBatch.value?.copy(undone = true)
                            refreshTrashInternal()
                            message("กู้คืนแล้ว (สแกนใหม่เพื่อให้แสดงในรายการ)")
                        }
                    }
                    PendingAction.RESTORE_SYSTEM -> {
                        if (confirmed) {
                            refreshTrashInternal()
                            message("กู้คืนแล้ว ${pendingTrashIds.size} รูป")
                        }
                    }
                    PendingAction.PURGE_SYSTEM -> {
                        if (confirmed) {
                            refreshTrashInternal()
                            message("ลบถาวร ${pendingTrashIds.size} รูป")
                        }
                    }
                    PendingAction.DELETE_ORIGINALS -> Unit // not used with a dialog
                }
            } finally {
                clearPending()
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
                _selected.value = _selected.value - ids
                _lastBatch.value = LastBatch(batch, images.size, images.sumOf { it.sizeBytes })
                send(UiEvent.GoDone)
            } else {
                message("ลบสำเร็จบางส่วน รูปที่คัดลอกไว้อยู่ในถังขยะ สแกนใหม่เพื่ออัปเดตรายการ")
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
        _busy.value = false
    }

    fun undoLast() {
        val b = _lastBatch.value ?: return
        if (b.undone || _busy.value) return
        _busy.value = true
        if (b.system) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                clearPending()
                return
            }
            try {
                val sender = SystemTrash.restoreRequest(app, b.uris.map { Uri.parse(it) })
                pendingAction = PendingAction.UNDO_SYSTEM
                send(UiEvent.LaunchSystem(sender))
            } catch (e: Exception) {
                clearPending()
                message("กู้คืนไม่สำเร็จ: ${e.message}")
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val n = trash.undo(b.batchId)
                _lastBatch.value = b.copy(undone = true)
                refreshTrashInternal()
                message("กู้คืนแล้ว $n รูป (สแกนใหม่เพื่อให้แสดงในรายการ)")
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

    /** System trash (Android 11+) plus any copies left in the app trash (Android 8-10, or MeClean 1.0). */
    private suspend fun refreshTrashInternal() {
        val appItems = runCatching { trash.list() }.getOrDefault(emptyList())
        val systemItems = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) SystemTrash.list(app) else emptyList()
        val items = systemItems + appItems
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

    private fun selectedTrash(): Pair<List<TrashItem>, List<TrashItem>> {
        val sel = _trashSelected.value
        val picked = _trashItems.value.filter { it.id in sel }
        return picked.partition { it.isSystem }
    }

    fun restoreSelectedTrash() = actOnSelectedTrash(restore = true)

    fun deleteSelectedTrashForever() = actOnSelectedTrash(restore = false)

    /**
     * App-trash items are handled directly; system-trash items need one system dialog.
     * App items are processed first, then the dialog (if any) is shown.
     */
    private fun actOnSelectedTrash(restore: Boolean) {
        if (_busy.value) return
        val (systemItems, appItems) = selectedTrash()
        if (systemItems.isEmpty() && appItems.isEmpty()) return
        _busy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            var handedToDialog = false
            try {
                if (appItems.isNotEmpty()) {
                    val ids = appItems.map { it.id }
                    val n = if (restore) trash.restore(ids) else trash.deletePermanently(ids)
                    refreshTrashInternal()
                    if (systemItems.isEmpty()) message(if (restore) "กู้คืนแล้ว $n รูป" else "ลบถาวร $n รูป")
                }
                if (systemItems.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val uris = systemItems.mapNotNull { it.contentUri }.map { Uri.parse(it) }
                    val sender = if (restore) SystemTrash.restoreRequest(app, uris) else SystemTrash.deleteRequest(app, uris)
                    pendingAction = if (restore) PendingAction.RESTORE_SYSTEM else PendingAction.PURGE_SYSTEM
                    pendingTrashIds = systemItems.map { it.id }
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

    fun updateSettings(transform: (UiSettings) -> UiSettings) = app.settings.update(transform)

    fun lastScanMs(): Long = app.settings.lastScanMs
    fun lastScanImages(): Int = app.settings.lastScanImages
}
