package com.meclean.app.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentSender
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
import com.meclean.app.trash.TrashItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface UiEvent {
    class LaunchDelete(val sender: IntentSender) : UiEvent
    class Message(val text: String) : UiEvent
    object GoDone : UiEvent
}

data class LastBatch(val batchId: Long, val count: Int, val bytes: Long, val undone: Boolean = false)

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

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    val selectedBytes: StateFlow<Long> = combine(result, _selected) { r, sel ->
        r?.groups?.sumOf { g -> g.items.filter { it.image.id in sel }.sumOf { it.image.sizeBytes } } ?: 0L
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    private var pendingBatchId: Long = 0L
    private var pendingImages: List<MediaImage> = emptyList()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _aiAvailable.value = app.embedder.isAvailable
            runCatching { trash.purgeExpired(30) }
            refreshTrashInternal()
        }
    }

    // ---------- scan ----------

    fun startScan() {
        if (repo.isRunning) return
        repo.prepare()
        viewModelScope.launch(Dispatchers.IO) {
            val ctx: Context = app
            val s = settings.value
            val all = MediaStoreReader.listBuckets(ctx).map { it.first }
            val included: Set<String> =
                if (s.excludedBuckets.isEmpty()) emptySet() else all.filter { it !in s.excludedBuckets }.toSet()
            if (s.excludedBuckets.isNotEmpty() && included.isEmpty()) {
                repo.reset()
                _events.tryEmit(UiEvent.Message("ยังไม่ได้เลือกโฟลเดอร์ที่จะสแกน (ตั้งค่า)"))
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
            withContext(Dispatchers.Main) {
                ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java))
            }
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

    /** Select every non-recommended item of every duplicate group (blurry images are never auto-selected). */
    fun autoSelect() {
        val r = result.value ?: return
        val ids = HashSet<Long>()
        for (g in r.groups) {
            if (g.kind == MatchKind.BLURRY) continue
            for (it in g.items) if (!it.recommendedKeep) ids.add(it.image.id)
        }
        _selected.value = ids
    }

    fun autoSelectGroup(group: DuplicateGroup) {
        val cur = _selected.value.toMutableSet()
        for (it in group.items) if (it.recommendedKeep) cur.remove(it.image.id) else cur.add(it.image.id)
        _selected.value = cur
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
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val st = trash.stage(images)
                if (st.staged.isEmpty()) {
                    _events.tryEmit(UiEvent.Message("ย้ายเข้าถังขยะไม่สำเร็จ (พื้นที่เก็บข้อมูลไม่พอหรืออ่านไฟล์ไม่ได้)"))
                    _busy.value = false
                    return@launch
                }
                if (st.failed.isNotEmpty()) {
                    _events.tryEmit(UiEvent.Message("ข้าม ${st.failed.size} รูปที่คัดลอกไม่สำเร็จ (ไม่ถูกลบ)"))
                }
                pendingBatchId = st.batchId
                pendingImages = st.staged
                if (Build.VERSION.SDK_INT >= 30) {
                    val sender = trash.deleteRequestFor(st.batchId)
                    if (sender == null) {
                        trash.rollback(st.batchId)
                        _events.tryEmit(UiEvent.Message("ระบบไม่อนุญาตให้ลบรูป"))
                        _busy.value = false
                    } else {
                        _events.tryEmit(UiEvent.LaunchDelete(sender))
                    }
                } else {
                    val ok = trash.deleteOriginalsDirect(st.batchId)
                    finishBatch(allDeleted = ok, mayBePartial = true)
                }
            } catch (e: Throwable) {
                _events.tryEmit(UiEvent.Message("เกิดข้อผิดพลาด: ${e.message}"))
                _busy.value = false
            }
        }
    }

    /** Called with the result of the system delete-confirmation dialog (API 30+). */
    fun onDeleteResult(confirmed: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            finishBatch(allDeleted = confirmed, mayBePartial = false)
        }
    }

    private suspend fun finishBatch(allDeleted: Boolean, mayBePartial: Boolean) {
        val batch = pendingBatchId
        val images = pendingImages
        try {
            if (allDeleted || mayBePartial) {
                // mayBePartial (API<30 direct delete): keep the copies even on failure so nothing can be lost
                trash.commit(batch)
                if (allDeleted) {
                    repo.removeImages(images.map { it.id }.toSet())
                    _selected.value = _selected.value - images.map { it.id }.toSet()
                    _lastBatch.value = LastBatch(batch, images.size, images.sumOf { it.sizeBytes })
                    refreshTrashInternal()
                    _events.tryEmit(UiEvent.GoDone)
                } else {
                    refreshTrashInternal()
                    _events.tryEmit(UiEvent.Message("ลบสำเร็จบางส่วน รูปที่คัดลอกไว้อยู่ในถังขยะ สแกนใหม่เพื่ออัปเดตรายการ"))
                }
            } else {
                trash.rollback(batch)
                _events.tryEmit(UiEvent.Message("ยกเลิกแล้ว ไม่มีรูปถูกลบ"))
            }
        } finally {
            pendingBatchId = 0L
            pendingImages = emptyList()
            _busy.value = false
        }
    }

    fun undoLast() {
        val b = _lastBatch.value ?: return
        if (b.undone || _busy.value) return
        _busy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val n = trash.undo(b.batchId)
                _lastBatch.value = b.copy(undone = true)
                refreshTrashInternal()
                _events.tryEmit(UiEvent.Message("กู้คืนแล้ว $n รูป (สแกนใหม่เพื่อให้แสดงในรายการ)"))
            } catch (e: Throwable) {
                _events.tryEmit(UiEvent.Message("กู้คืนไม่สำเร็จ: ${e.message}"))
            } finally {
                _busy.value = false
            }
        }
    }

    // ---------- trash screen ----------

    fun refreshTrash() {
        viewModelScope.launch(Dispatchers.IO) { refreshTrashInternal() }
    }

    private suspend fun refreshTrashInternal() {
        val items = runCatching { trash.list() }.getOrDefault(emptyList())
        _trashItems.value = items
        _trashSelected.value = _trashSelected.value.filter { id -> items.any { it.id == id } }.toSet()
    }

    fun toggleTrashSelect(id: Long) {
        _trashSelected.value = _trashSelected.value.toMutableSet().also { if (!it.add(id)) it.remove(id) }
    }

    fun selectAllTrash() {
        val all = _trashItems.value.map { it.id }.toSet()
        _trashSelected.value = if (_trashSelected.value.size == all.size) emptySet() else all
    }

    fun restoreSelectedTrash() {
        val ids = _trashSelected.value.toList()
        if (ids.isEmpty() || _busy.value) return
        _busy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val n = trash.restore(ids)
                refreshTrashInternal()
                _events.tryEmit(UiEvent.Message("กู้คืนแล้ว $n รูป"))
            } catch (e: Throwable) {
                _events.tryEmit(UiEvent.Message("กู้คืนไม่สำเร็จ: ${e.message}"))
            } finally {
                _busy.value = false
            }
        }
    }

    fun deleteSelectedTrashForever() {
        val ids = _trashSelected.value.toList()
        if (ids.isEmpty() || _busy.value) return
        _busy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val n = trash.deletePermanently(ids)
                refreshTrashInternal()
                _events.tryEmit(UiEvent.Message("ลบถาวร $n รูป"))
            } finally {
                _busy.value = false
            }
        }
    }

    // ---------- settings ----------

    fun updateSettings(transform: (UiSettings) -> UiSettings) = app.settings.update(transform)

    fun lastScanMs(): Long = app.settings.lastScanMs
    fun lastScanImages(): Int = app.settings.lastScanImages
}
