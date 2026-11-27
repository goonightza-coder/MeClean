package com.meclean.app.clean

import com.meclean.app.model.Category
import com.meclean.app.model.MediaImage
import com.meclean.app.scan.StorageWalker
import java.io.File

/**
 * What the device-cleaning scan found.
 *  ORPHAN  folder left behind by an app that is (probably) no longer installed
 *  APK     installer file (.apk)
 *  TEMP    thumbnails cache folder, unfinished downloads, temporary files, old logs
 *  LARGE   one of the largest regular files on the device
 */
enum class CleanKind { ORPHAN, APK, TEMP, LARGE }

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
