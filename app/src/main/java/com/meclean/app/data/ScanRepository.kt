package com.meclean.app.data

import com.meclean.app.MeCleanApp
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.MatchKind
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
import kotlinx.coroutines.launch

/**
 * Process-wide holder of the scan job, so the scan survives screen changes and keeps running
 * while ScanService shows the foreground notification.
 */
class ScanRepository(private val app: MeCleanApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    private val _progress = MutableStateFlow(ScanProgress())
    val progress: StateFlow<ScanProgress> = _progress.asStateFlow()

    private val _result = MutableStateFlow<ScanResult?>(null)
    val result: StateFlow<ScanResult?> = _result.asStateFlow()

    val isRunning: Boolean get() = job?.isActive == true

    /** Called synchronously before navigating to the scanning screen so a stale DONE state is not seen. */
    fun prepare() {
        if (!isRunning) _progress.value = ScanProgress(phase = ScanPhase.READING_METADATA)
    }

    fun reset() {
        if (!isRunning) _progress.value = ScanProgress(phase = ScanPhase.IDLE)
    }

    fun start(settings: ScanSettings) {
        if (isRunning) return
        _progress.value = ScanProgress(phase = ScanPhase.READING_METADATA)
        job = scope.launch {
            try {
                val scanner = app.newScanner()
                val r = scanner.scan(settings) { p -> _progress.value = p }
                _result.value = r
                app.settings.lastScanMs = r.finishedAtMs
                app.settings.lastScanImages = r.totalImages
                _progress.value = ScanProgress(
                    phase = ScanPhase.DONE,
                    done = r.totalImages,
                    total = r.totalImages,
                    groupsFound = r.groups.size,
                    savableBytes = r.groups.sumOf { it.savableBytes },
                )
            } catch (e: CancellationException) {
                _progress.value = ScanProgress(phase = ScanPhase.CANCELLED)
                throw e
            } catch (e: Throwable) {
                _progress.value = ScanProgress(phase = ScanPhase.ERROR, message = e.message)
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    /** Remove images that were deleted from the in-memory result and tidy the groups. */
    fun removeImages(ids: Set<Long>) {
        val current = _result.value ?: return
        val groups = ArrayList<DuplicateGroup>(current.groups.size)
        for (g in current.groups) {
            val remaining = g.items.filter { it.image.id !in ids }
            if (remaining.isEmpty()) continue
            if (g.kind != MatchKind.BLURRY && remaining.size < 2) continue
            val fixed = if (g.kind != MatchKind.BLURRY && remaining.none { it.recommendedKeep }) {
                remaining.mapIndexed { i, item -> item.copy(recommendedKeep = i == 0) }
            } else {
                remaining
            }
            groups.add(g.copy(items = fixed))
        }
        _result.value = current.copy(groups = groups)
    }
}
