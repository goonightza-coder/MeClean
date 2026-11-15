package com.meclean.app.trash

import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.BaseColumns
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import com.meclean.app.model.Category
import com.meclean.app.model.MediaImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/**
 * App-private trash. Copies live in `filesDir/trash/<batchId>/<itemId>_<sanitisedName>`.
 *
 * Safety rules:
 *  - an original is only ever handed to the system for deletion after its bytes were copied
 *    and size-verified;
 *  - a trash copy is only discarded when its original is verifiably still present
 *    (rollback / failed direct delete), when it was verifiably restored, or on explicit
 *    permanent delete / expiry.
 */
class TrashManager(private val context: Context) : TrashStore {

    private val appContext: Context = context.applicationContext ?: context
    private val db = TrashDb(appContext)
    private val mutex = Mutex()

    // ===================================================================== public API

    override suspend fun stage(images: List<MediaImage>): StageResult = locked {
        stageInternal(images)
    }

    override fun deleteRequestFor(batchId: Long): IntentSender? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            buildDeleteRequest(batchId)
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun deleteOriginalsDirect(batchId: Long): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return false
        return locked { deleteOriginalsDirectInternal(batchId) }
    }

    override suspend fun commit(batchId: Long) {
        locked { commitInternal(batchId) }
    }

    override suspend fun rollback(batchId: Long) {
        locked { rollbackInternal(batchId) }
    }

    override suspend fun undo(batchId: Long): Int = locked { undoInternal(batchId) }

    override suspend fun list(): List<TrashItem> = locked {
        db.committedItems().map { row ->
            TrashItem(
                id = row.id,
                batchId = row.batchId,
                displayName = row.displayName,
                relativePath = row.relativePath,
                mime = row.mime,
                sizeBytes = row.sizeBytes,
                trashedAtMs = row.trashedAtMs,
                dateTakenMs = row.dateTakenMs,
                filePath = fileOf(row).absolutePath,
                category = if (isVideo(row)) Category.VIDEO else Category.IMAGE,
            )
        }
    }

    override suspend fun restore(ids: List<Long>): Int = locked {
        restoreRows(committedRows(ids))
    }

    override suspend fun deletePermanently(ids: List<Long>): Int = locked {
        var count = 0
        for (row in committedRows(ids)) {
            fileOf(row).delete()
            count += db.deleteItem(row.id)
        }
        cleanupEmptyBatches()
        count
    }

    override suspend fun purgeExpired(keepDays: Int): Int = locked {
        purgeInternal(keepDays)
    }

    override suspend fun totalBytes(): Long = locked { db.committedTotalBytes() }

    override suspend fun count(): Int = locked { db.committedCount() }

    // ===================================================================== stage

    private suspend fun stageInternal(images: List<MediaImage>): StageResult {
        val now = System.currentTimeMillis()
        val batchId = db.insertBatch(TrashDb.STATUS_PENDING, now)
        if (batchId <= 0L) return StageResult(batchId, emptyList(), images.toList())

        val staged = ArrayList<MediaImage>(images.size)
        val failed = ArrayList<MediaImage>()
        try {
            val dir = batchDir(batchId)
            if (!dir.isDirectory && !dir.mkdirs()) {
                failed.addAll(images)
            } else {
                for ((index, image) in images.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    if (stageOne(batchId, dir, index, image, now)) staged.add(image) else failed.add(image)
                }
            }
        } catch (e: Throwable) {
            // cancellation or unexpected error: nothing has been deleted yet, drop everything
            hardDeleteBatch(batchId)
            throw e
        }
        if (staged.isEmpty()) hardDeleteBatch(batchId)
        return StageResult(batchId, staged, failed)
    }

    /** Copies one image into [dir] and records it. Returns true only for a verified copy. */
    private suspend fun stageOne(
        batchId: Long,
        dir: File,
        index: Int,
        image: MediaImage,
        nowMs: Long,
    ): Boolean {
        val tmp = File(dir, ".part_$index")
        var itemId = -1L
        var finalFile: File? = null
        try {
            val expectedSize = if (image.sizeBytes > 0L) image.sizeBytes else 0L
            if (dir.usableSpace < expectedSize + MIN_FREE_BYTES) return false

            val input = appContext.contentResolver.openInputStream(Uri.parse(image.uri))
                ?: return false
            val copied: Long = input.use { ins ->
                FileOutputStream(tmp).use { out ->
                    val n = copyStream(ins, out)
                    out.flush()
                    out.fd.sync()
                    n
                }
            }
            val actual = tmp.length()
            // A 0-byte file is valid junk to trash, but only if the real file is verifiably empty
            // (MediaStore SIZE can be stale); any other empty copy is a failed read.
            val emptyOk = copied == 0L && image.sizeBytes <= 0L && realSizeOf(image.uri) == 0L
            if ((copied <= 0L && !emptyOk) || copied != actual || (image.sizeBytes > 0L && copied != image.sizeBytes)) {
                tmp.delete()
                return false
            }

            itemId = db.insertItem(
                batchId = batchId,
                originalUri = image.uri,
                displayName = image.displayName,
                relativePath = image.relativePath,
                mime = image.mime,
                sizeBytes = copied,
                dateTakenMs = image.dateTakenMs,
                filePath = "",
                trashedAtMs = nowMs,
            )
            if (itemId <= 0L) {
                tmp.delete()
                return false
            }
            val target = File(dir, itemId.toString() + "_" + sanitizeName(image.displayName))
            finalFile = target
            if (!tmp.renameTo(target) || target.length() != copied ||
                db.updateItemFilePath(itemId, target.absolutePath) != 1
            ) {
                tmp.delete()
                target.delete()
                db.deleteItem(itemId)
                return false
            }
            return true
        } catch (e: Exception) {
            tmp.delete()
            finalFile?.delete()
            if (itemId > 0L) {
                try {
                    db.deleteItem(itemId)
                } catch (ignored: Exception) {
                }
            }
            if (e is CancellationException) throw e
            return false
        }
    }

    // ===================================================================== delete originals

    @RequiresApi(Build.VERSION_CODES.R)
    private fun buildDeleteRequest(batchId: Long): IntentSender? {
        val uris: List<Uri> = db.itemsForBatch(batchId).map { Uri.parse(it.originalUri) }
        if (uris.isEmpty()) return null
        return MediaStore.createDeleteRequest(appContext.contentResolver, uris).intentSender
    }

    /**
     * API 26..29. Deletes every original of the batch. Items whose original could not be deleted
     * and is verifiably still present are dropped from the batch (their copy is redundant), so a
     * following commit() only lists what was really removed.
     */
    private fun deleteOriginalsDirectInternal(batchId: Long): Boolean {
        if (db.batchStatus(batchId) != TrashDb.STATUS_PENDING) return false
        val items = db.itemsForBatch(batchId)
        if (items.isEmpty()) return false
        val resolver = appContext.contentResolver
        var allOk = true
        for (row in items) {
            val ok = try {
                resolver.delete(Uri.parse(row.originalUri), null, null) > 0
            } catch (e: SecurityException) {
                false
            } catch (e: Exception) {
                false
            }
            if (!ok) {
                allOk = false
                if (originalExists(row.originalUri)) {
                    fileOf(row).delete()
                    db.deleteItem(row.id)
                }
            }
        }
        return allOk
    }

    // ===================================================================== commit / rollback / undo

    private fun commitInternal(batchId: Long) {
        if (db.batchStatus(batchId) == null) return
        db.commitBatch(batchId, System.currentTimeMillis())
        if (db.itemsForBatch(batchId).isEmpty()) hardDeleteBatch(batchId)
    }

    /**
     * Discards a PENDING batch. Copies whose original has disappeared (e.g. the user confirmed the
     * system dialog but the app died, or a partial direct delete) are kept and the batch is
     * committed with only those items, so nothing can ever be lost. COMMITTED batches are never
     * touched.
     */
    private fun rollbackInternal(batchId: Long) {
        val status = db.batchStatus(batchId)
        if (status == null) {
            batchDir(batchId).deleteRecursively()
            return
        }
        if (status != TrashDb.STATUS_PENDING) return
        val items = db.itemsForBatch(batchId)
        val keep = items.filter { fileOf(it).isFile && !originalExists(it.originalUri) }
        if (keep.isEmpty()) {
            hardDeleteBatch(batchId)
            return
        }
        val keepIds = keep.map { it.id }.toHashSet()
        for (row in items) {
            if (row.id !in keepIds) {
                fileOf(row).delete()
                db.deleteItem(row.id)
            }
        }
        db.commitBatch(batchId, System.currentTimeMillis())
    }

    private suspend fun undoInternal(batchId: Long): Int {
        val status = db.batchStatus(batchId) ?: return 0
        if (status == TrashDb.STATUS_PENDING) {
            // originals still present stay untouched; missing ones get kept and restored below
            rollbackInternal(batchId)
        }
        if (db.batchStatus(batchId) != TrashDb.STATUS_COMMITTED) return 0
        return restoreRows(db.itemsForBatch(batchId))
    }

    // ===================================================================== restore

    private suspend fun restoreRows(rows: List<TrashItemRow>): Int {
        var restored = 0
        try {
            for (row in rows) {
                currentCoroutineContext().ensureActive()
                if (restoreOne(row)) restored++
            }
        } finally {
            cleanupEmptyBatches()
        }
        return restored
    }

    private suspend fun restoreOne(row: TrashItemRow): Boolean {
        val src = fileOf(row)
        if (!src.isFile) {
            // nothing left to restore: drop the dangling row
            db.deleteItem(row.id)
            return false
        }
        val expected = src.length()
        if (expected <= 0L) return false
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            restoreViaMediaStore(row, src, expected)
        } else {
            restoreLegacy(row, src, expected)
        }
        if (ok) {
            src.delete()
            db.deleteItem(row.id)
        }
        return ok
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun restoreViaMediaStore(row: TrashItemRow, src: File, expected: Long): Boolean {
        val resolver = appContext.contentResolver
        val values = ContentValues()
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, restoreDisplayName(row))
        values.put(MediaStore.MediaColumns.MIME_TYPE, restoreMime(row))
        val video = isVideo(row)
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, restoreRelativePath(row.relativePath, video))
        if (row.dateTakenMs > 0L) values.put(MediaStore.MediaColumns.DATE_TAKEN, row.dateTakenMs)
        values.put(MediaStore.MediaColumns.IS_PENDING, 1)

        var inserted: Uri? = null
        try {
            val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val target: Uri = resolver.insert(collection, values)
                ?: return false
            inserted = target
            val out = resolver.openOutputStream(target) ?: throw IOException("no output stream")
            val written: Long = out.use { o ->
                FileInputStream(src).use { i ->
                    val n = copyStream(i, o)
                    o.flush()
                    n
                }
            }
            if (written != expected) throw IOException("size mismatch $written != $expected")
            val statSize: Long = resolver.openFileDescriptor(target, "r")?.use { it.statSize } ?: -1L
            if (statSize >= 0L && statSize != expected) {
                throw IOException("stat size mismatch $statSize != $expected")
            }
            val done = ContentValues()
            done.put(MediaStore.MediaColumns.IS_PENDING, 0)
            if (resolver.update(target, done, null, null) <= 0) throw IOException("publish failed")
            inserted = null
            return true
        } catch (e: Exception) {
            val leftover = inserted
            if (leftover != null) {
                try {
                    resolver.delete(leftover, null, null)
                } catch (ignored: Exception) {
                }
            }
            if (e is CancellationException) throw e
            return false
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun restoreLegacy(row: TrashItemRow, src: File, expected: Long): Boolean {
        var target: File? = null
        try {
            val publicDir = if (isVideo(row)) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
            val base = Environment.getExternalStoragePublicDirectory(publicDir)
            val dir = File(base, RESTORE_FOLDER)
            if (!dir.isDirectory && !dir.mkdirs()) return false
            if (dir.usableSpace < expected + MIN_FREE_BYTES) return false
            val file = uniqueFile(dir, sanitizeName(restoreDisplayName(row)))
            target = file
            val written: Long = FileOutputStream(file).use { o ->
                FileInputStream(src).use { i ->
                    val n = copyStream(i, o)
                    o.flush()
                    o.fd.sync()
                    n
                }
            }
            if (written != expected || file.length() != expected) {
                file.delete()
                return false
            }
            if (row.dateTakenMs > 0L) file.setLastModified(row.dateTakenMs)
            target = null
            MediaScannerConnection.scanFile(
                appContext,
                arrayOf(file.absolutePath),
                arrayOf(restoreMime(row)),
                null
            )
            return true
        } catch (e: Exception) {
            target?.delete()
            if (e is CancellationException) throw e
            return false
        }
    }

    // ===================================================================== purge / cleanup

    private suspend fun purgeInternal(keepDays: Int): Int {
        val now = System.currentTimeMillis()
        val cutoff = now - keepDays.coerceAtLeast(0).toLong() * DAY_MS
        var purged = 0
        try {
            for (row in db.expiredCommittedItems(cutoff)) {
                currentCoroutineContext().ensureActive()
                fileOf(row).delete()
                purged += db.deleteItem(row.id)
            }
            for (batchId in db.batchIdsWithStatusCreatedBefore(TrashDb.STATUS_PENDING, now - DAY_MS)) {
                currentCoroutineContext().ensureActive()
                rollbackInternal(batchId)
            }
        } finally {
            cleanupEmptyBatches()
            sweepOrphanFiles()
        }
        return purged
    }

    private fun cleanupEmptyBatches() {
        try {
            for (batchId in db.emptyBatchIds(TrashDb.STATUS_COMMITTED)) hardDeleteBatch(batchId)
        } catch (ignored: Exception) {
        }
    }

    /** Removes directories/files under trash/ that no batch/item row references. */
    private fun sweepOrphanFiles() {
        try {
            val dirs = trashRoot().listFiles() ?: return
            val knownBatches = db.allBatchIds().toHashSet()
            val referenced = HashSet<String>()
            for ((batchId, path) in db.allItemFileKeys()) {
                if (path.isNotEmpty()) referenced.add(batchId.toString() + "/" + File(path).name)
            }
            for (d in dirs) {
                val id = d.name.toLongOrNull()
                if (!d.isDirectory || id == null || id !in knownBatches) {
                    d.deleteRecursively()
                    continue
                }
                val files = d.listFiles() ?: continue
                for (f in files) {
                    if ((d.name + "/" + f.name) !in referenced) f.deleteRecursively()
                }
            }
        } catch (ignored: Exception) {
        }
    }

    private fun hardDeleteBatch(batchId: Long) {
        try {
            batchDir(batchId).deleteRecursively()
        } catch (ignored: Exception) {
        }
        db.deleteBatch(batchId)
    }

    // ===================================================================== helpers

    private suspend fun <T> locked(block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock { block() }
        }

    /** Only rows that belong to COMMITTED batches (what the trash screen shows). */
    private fun committedRows(ids: List<Long>): List<TrashItemRow> {
        if (ids.isEmpty()) return emptyList()
        val statusCache = HashMap<Long, String?>()
        return db.itemsByIds(ids).filter { row ->
            val status = statusCache.getOrPut(row.batchId) { db.batchStatus(row.batchId) }
            status == TrashDb.STATUS_COMMITTED
        }
    }

    private fun trashRoot(): File = File(appContext.filesDir, TRASH_DIR)

    private fun batchDir(batchId: Long): File = File(trashRoot(), batchId.toString())

    /** Stored path, or the same file name inside the batch dir if the absolute path moved. */
    private fun fileOf(row: TrashItemRow): File {
        if (row.filePath.isNotEmpty()) {
            val stored = File(row.filePath)
            if (stored.exists()) return stored
            val relocated = File(batchDir(row.batchId), stored.name)
            if (relocated.exists()) return relocated
            return stored
        }
        return File(batchDir(row.batchId), ".missing_" + row.id)
    }

    /**
     * True only if the MediaStore row is positively found. Any error counts as "not present" so
     * that callers keep the trash copy (never lose data).
     */
    private fun originalExists(uriString: String): Boolean {
        return try {
            appContext.contentResolver.query(
                Uri.parse(uriString), arrayOf(BaseColumns._ID), null, null, null
            )?.use { it.moveToFirst() } ?: false
        } catch (e: Exception) {
            false
        }
    }

    /** Size reported by the file descriptor of [uriString], or -1 if it cannot be read. */
    private fun realSizeOf(uriString: String): Long {
        return try {
            appContext.contentResolver.openFileDescriptor(Uri.parse(uriString), "r")?.use { it.statSize } ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }

    private suspend fun copyStream(input: InputStream, output: OutputStream): Long {
        val ctx = currentCoroutineContext()
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n > 0) {
                output.write(buffer, 0, n)
                total += n.toLong()
            }
            ctx.ensureActive()
        }
        return total
    }

    private fun restoreDisplayName(row: TrashItemRow): String {
        val name = row.displayName.trim()
        if (name.isNotEmpty()) return name
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(restoreMime(row))
            ?: if (isVideo(row)) "mp4" else "jpg"
        return "restored_" + row.id + "." + ext
    }

    private fun restoreMime(row: TrashItemRow): String {
        val m = row.mime.trim().lowercase(Locale.ROOT)
        if (m.startsWith("image/") || m.startsWith("video/")) return m
        val ext = row.displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val guessed = if (ext.isNotEmpty()) MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) else null
        return if (guessed != null && (guessed.startsWith("image/") || guessed.startsWith("video/"))) guessed else "image/jpeg"
    }

    /** Videos are restored into the video collection / Movies folder, everything else as images. */
    private fun isVideo(row: TrashItemRow): Boolean = restoreMime(row).startsWith("video/")

    private fun restoreRelativePath(original: String?, video: Boolean = false): String {
        val r = original?.trim()?.trimStart('/').orEmpty()
        val allowed = r.startsWith("Pictures/") || r.startsWith("DCIM/") || (video && r.startsWith("Movies/"))
        if (allowed) {
            return if (r.endsWith("/")) r else "$r/"
        }
        val top = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        return top + "/" + RESTORE_FOLDER + "/"
    }

    private fun uniqueFile(dir: File, name: String): File {
        val first = File(dir, name)
        if (!first.exists()) return first
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (n < 10_000) {
            val candidate = File(dir, "$base ($n)$ext")
            if (!candidate.exists()) return candidate
            n++
        }
        return File(dir, base + "_" + System.currentTimeMillis() + ext)
    }

    companion object {
        private const val TRASH_DIR = "trash"
        private const val RESTORE_FOLDER = "MeClean Restored"
        private const val BUFFER_SIZE = 64 * 1024
        private const val MIN_FREE_BYTES = 32L * 1024L * 1024L
        private const val DAY_MS = 86_400_000L
        private const val MAX_NAME_CHARS = 60
        private val INVALID_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")

        /** File-system safe name, keeps the extension, short enough for a 255-byte limit. */
        internal fun sanitizeName(displayName: String): String {
            var s = displayName.replace(INVALID_NAME_CHARS, "_").trim().trimStart('.')
            if (s.isEmpty()) s = "image"
            if (s.length <= MAX_NAME_CHARS) return s
            val dot = s.lastIndexOf('.')
            val ext = if (dot > 0 && s.length - dot <= 10) s.substring(dot) else ""
            val base = s.substring(0, if (ext.isEmpty()) s.length else dot)
            return base.take(MAX_NAME_CHARS - ext.length) + ext
        }
    }
}
