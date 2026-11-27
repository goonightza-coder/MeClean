package com.meclean.app.clean

import com.meclean.app.model.Category
import com.meclean.app.model.MediaImage
import com.meclean.app.scan.StorageWalker
import java.io.File

/**
 * What the device-cleaning scan found.
 *  ORPHAN   folder of an app that is no longer installed (checked against the full app list)
 *  UNKNOWN  folder whose owner app is unknown and nothing inside changed for months (never pre-ticked)
 *  APK      installer file (.apk)
 *  TEMP     thumbnails, hidden cache folders, LOST.DIR, unfinished downloads, temp files, old logs
 *  EMPTY    folder with no files anywhere inside (nothing to gain in bytes, just tidier)
 *  OLD      old downloads and backup files (never pre-ticked)
 *  LARGE    one of the largest regular files on the device (never pre-ticked)
 */
enum class CleanKind { ORPHAN, UNKNOWN, APK, TEMP, EMPTY, OLD, LARGE }

data class CleanItem(
    /** [com.meclean.app.model.syntheticId] of [path]. */
    val id: Long,
    val kind: CleanKind,
    /** Absolute path. */
    val path: String,
    val name: String,
    /** Parent folder relative to the storage root, trailing '/', "" at the root. */
    val relativePath: String,
    /** Files: file size. Folders: total size of the contents. */
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val isDir: Boolean,
    /** Thai subtitle shown under the name. */
    val info: String,
    /** Pre-ticked by "เลือกที่แนะนำ". */
    val recommended: Boolean,
    val packageName: String? = null,
    /** Cache / temp the system or an app recreates: deleted for good instead of going to the trash. */
    val regenerable: Boolean = false,
)

data class CleanResult(
    /** Grouped by [CleanKind] (enum order), each group sorted by size, largest first. */
    val items: List<CleanItem>,
    /** Bytes in this app's own cache dirs (cache, code cache, external cache). */
    val appCacheBytes: Long,
    val finishedAtMs: Long,
)

/** As a FILE item, so it can go through FileTrash (folders carry mime "inode/directory"). */
fun CleanItem.toMediaImage(): MediaImage {
    val parentName = File(path).parentFile?.name ?: ""
    val mime = if (isDir) {
        CLEAN_DIR_MIME
    } else {
        StorageWalker.mimeFor(StorageWalker.extensionOf(name))
    }
    return MediaImage(
        id = id,
        uri = path,
        displayName = name,
        bucket = parentName,
        relativePath = relativePath,
        sizeBytes = sizeBytes,
        width = 0,
        height = 0,
        dateTakenMs = 0L,
        dateModifiedSec = dateModifiedSec,
        mime = mime,
        category = Category.FILE,
        path = path,
    )
}

const val CLEAN_DIR_MIME = "inode/directory"

/** Bytes of the pre-ticked ("แนะนำ") items; nested items are never listed twice by the scanner. */
fun CleanResult.recommendedBytes(): Long = items.filter { it.recommended }.sumOf { it.sizeBytes }

/**
 * "คะแนนความสะอาด" 5..100: junk costs up to 70 points (12 points per GB), a nearly full storage up
 * to 20 more (free < 10 % -> 10, free < 5 % -> 20).
 */
fun cleanScore(junkBytes: Long, totalBytes: Long, freeBytes: Long): Int {
    val gb = junkBytes.coerceAtLeast(0L).toDouble() / (1024.0 * 1024.0 * 1024.0)
    val junkPenalty = kotlin.math.min(70.0, gb * 12.0)
    val freeRatio = if (totalBytes > 0L) freeBytes.toDouble() / totalBytes.toDouble() else 1.0
    val fullPenalty = when {
        freeRatio < 0.05 -> 20.0
        freeRatio < 0.10 -> 10.0
        else -> 0.0
    }
    return (100.0 - junkPenalty - fullPenalty).toInt().coerceIn(5, 100)
}

/**
 * Ticked items without the ones lying inside another ticked folder (those go with the folder).
 * Cost: items x path depth (a HashSet lookup per parent), fine on the main thread.
 */
fun pickedItems(items: List<CleanItem>, selected: Set<Long>): List<CleanItem> {
    val tickedDirs = HashSet<String>()
    for (it in items) if (it.isDir && it.id in selected) tickedDirs.add(it.path.trimEnd('/'))
    if (tickedDirs.isEmpty()) return items.filter { it.id in selected }
    return items.filter { item ->
        if (item.id !in selected) return@filter false
        var p = item.path.trimEnd('/').substringBeforeLast('/', "")
        while (p.isNotEmpty()) {
            if (p in tickedDirs) return@filter false
            p = p.substringBeforeLast('/', "")
        }
        true
    }
}
