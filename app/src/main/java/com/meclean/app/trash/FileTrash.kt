package com.meclean.app.trash

import org.json.JSONObject
import org.json.JSONArray
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaScannerConnection
import com.meclean.app.model.Category
import com.meclean.app.model.MediaImage
import com.meclean.app.scan.StorageWalker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** Ids of [FileTrash] items in [TrashItem.id] are -(FILE_TRASH_ID_BASE + rowid). */
const val FILE_TRASH_ID_BASE: Long = 1L shl 50

/** Result of [FileTrash.moveToTrash]. [batchId] is -1 when nothing was moved. */
data class FileTrashResult(val batchId: Long, val moved: List<MediaImage>, val failed: List<MediaImage>)

/**
 * Trash for documents (category FILE) on shared storage, and for whole folders found by the
 * device-cleaning scan (MediaImage with path of a directory, mime "inode/directory").
 *
 * Files are moved with File.renameTo into "<storage root>/.MeCleanTrash" (same volume: instant,
 * no extra space; the folder holds a ".nomedia" file). If renameTo fails the file is copied,
 * the copy's size verified and the original deleted; if that delete fails the copy is removed
 * and the item reported as failed. An index row (SQLite "meclean_file_trash.db") is written
 * before each move, so a trashed file always has its original path recorded.
 *
 * Folders are moved with renameTo only (no copy fallback); their content size at trash time is
 * stored in the index (column is_dir marks them). Permanent delete of a folder never follows
 * symlinks and never leaves the trash dir.
 *
 * The index is app-private and dies with the app, the files do not. A copy ([INDEX_NAME]) is kept
 * next to them, and [recoverIndex] brings back entries after a re-install.
 *
 * All suspend functions run on Dispatchers.IO under one Mutex and never throw.
 */
class FileTrash(context: Context) {

    private val appContext: Context = context.applicationContext
    private val db = Db(appContext)
    private val mutex = Mutex()
    private var recovered = false

    // =====================================================================================
    // public API
    // =====================================================================================

    suspend fun moveToTrash(items: List<MediaImage>): FileTrashResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            recoverIndex()
            try {
                moveBlocking(items)
            } finally {
                writeIndex()
            }
        }
    }

    /** Restores a whole batch. Returns the number of files restored. */
    suspend fun undo(batchId: Long): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val n = restoreRows(db.itemsForBatch(batchId))
                db.deleteEmptyBatches()
                writeIndex()
                n
            } catch (e: Exception) {
                0
            }
        }
    }

    suspend fun list(): List<TrashItem> = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                recoverIndex()
                listBlocking()
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    /** [ids] as returned by [list]; ids not owned by this trash are ignored. */
    suspend fun restore(ids: List<Long>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val n = restoreRows(db.itemsByIds(toRowIds(ids)))
                db.deleteEmptyBatches()
                writeIndex()
                n
            } catch (e: Exception) {
                0
            }
        }
    }

    suspend fun deletePermanently(ids: List<Long>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val n = deleteRows(db.itemsByIds(toRowIds(ids)))
                db.deleteEmptyBatches()
                writeIndex()
                n
            } catch (e: Exception) {
                0
            }
        }
    }

    /** Deletes items trashed more than [keepDays] days ago. Returns the number of files deleted. */
    suspend fun purgeExpired(keepDays: Int = 30): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                if (!storageVisible()) return@withLock 0
                recoverIndex()
                val cutoff = System.currentTimeMillis() - keepDays.coerceAtLeast(0).toLong() * DAY_MS
                val dir = trashDir()
                val all = db.allItems()
                val expired = ArrayList<Row>()
                for (r in all) {
                    if (dir == null) break
                    if (r.trashedAtMs < cutoff) {
                        expired.add(r)
                    } else if (!File(dir, r.trashedName).exists()) {
                        db.deleteItem(r.id) // file vanished: drop the stale row
                    }
                }
                val n = deleteRows(expired)
                db.deleteEmptyBatches()
                writeIndex()
                n
            } catch (e: Exception) {
                0
            }
        }
    }

    /** True for ids produced by [list]. */
    fun owns(id: Long): Boolean {
        if (id >= 0L || id == Long.MIN_VALUE) return false
        val v = -id
        return v > FILE_TRASH_ID_BASE && v < (FILE_TRASH_ID_BASE shl 1)
    }

    // =====================================================================================
    // implementation (blocking, called under the mutex on IO)
    // =====================================================================================

    private fun toItemId(rowId: Long): Long = -(FILE_TRASH_ID_BASE + rowId)

    private fun toRowIds(ids: List<Long>): List<Long> {
        val out = ArrayList<Long>(ids.size)
        for (id in ids) if (owns(id)) out.add(-id - FILE_TRASH_ID_BASE)
        return out
    }

    /**
     * True only when the app can really see shared storage right now. If "All files access" was
     * switched off, every trashed file looks missing; the index must then be left alone, or the
     * files in .MeCleanTrash could never be restored again.
     */
    private fun storageVisible(): Boolean {
        val granted = if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.os.Environment.isExternalStorageManager()
        } else {
            appContext.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (!granted) return false
        val dir = trashDir() ?: return false
        return !dir.exists() || dir.listFiles() != null
    }

    /** Writes the copy of the index into the trash folder (temp file + rename). Best effort. */
    private fun writeIndex() {
        try {
            if (!recovered || !storageVisible()) return // never overwrite an index not read yet
            val dir = trashDir() ?: return
            if (!dir.isDirectory) return
            val rows = JSONArray()
            for (r in db.allItems()) {
                rows.put(
                    JSONObject().put("o", r.originalPath).put("t", r.trashedName).put("s", r.sizeBytes)
                        .put("n", r.displayName).put("m", r.mime).put("at", r.trashedAtMs).put("d", r.isDir)
                )
            }
            val tmp = File(dir, "$INDEX_NAME.tmp")
            tmp.writeText(JSONObject().put("v", 1).put("items", rows).toString())
            if (!tmp.renameTo(File(dir, INDEX_NAME))) tmp.delete()
        } catch (e: Exception) {
            // the database is still the main index
        }
    }

    /**
     * Once per run: files in the trash folder the database does not know (the app was re-installed
     * or its data cleared) are added again, from the index copy when there is one. Without it the
     * original folder is unknown: such files are restored to Download/MeClean Restored, and their
     * 30 days start now.
     */
    private fun recoverIndex() {
        if (recovered || !storageVisible()) return
        try {
            val dir = trashDir() ?: return
            val files = dir.listFiles()
            if (files == null) {
                recovered = !dir.exists()
                return
            }
            val known = db.allItems().map { it.trashedName }.toHashSet()
            val unknown = files.filter { it.name !in known && !it.name.startsWith(".") }
            if (unknown.isNotEmpty()) {
                val saved = readIndex(dir)
                val root = StorageWalker.root()?.absolutePath ?: return
                val now = System.currentTimeMillis()
                val batchId = db.insertBatch(now)
                if (batchId <= 0L) return
                for (f in unknown) {
                    if (StorageWalker.isSymlink(f)) continue
                    val o = saved[f.name]
                    val isDir = f.isDirectory
                    val name = f.name.replaceFirst(TRASH_PREFIX, "").ifEmpty { f.name }
                    db.insertItem(
                        batchId = batchId,
                        originalPath = o?.optString("o")?.takeIf { safeOriginal(it, root) } ?: "$root/Download/MeClean Restored/$name",
                        trashedName = f.name,
                        sizeBytes = if (isDir) treeSize(f).coerceAtLeast(0L) else f.length(),
                        displayName = o?.optString("n")?.ifEmpty { null } ?: name,
                        mime = if (isDir) DIR_MIME else StorageWalker.mimeFor(StorageWalker.extensionOf(name)),
                        trashedAtMs = o?.optLong("at")?.takeIf { it in 1L..now } ?: now,
                        isDir = isDir,
                    )
                }
                db.deleteEmptyBatches()
            }
            recovered = true
            writeIndex()
        } catch (e: Exception) {
            // try again next time
        }
    }

    /** The index copy lies on shared storage, any app may edit it: accept only plain paths below root. */
    private fun safeOriginal(path: String, root: String): Boolean {
        if (!path.startsWith("$root/")) return false
        val segs = path.substring(root.length + 1).split('/')
        if (segs.any { it.isEmpty() || it == "." || it == ".." } || segs[0] == StorageWalker.TRASH_DIR_NAME) return false
        val rootCanon = StorageWalker.canonical(File(root)) ?: return false
        val canon = StorageWalker.canonical(File(path)) ?: return false
        return canon.startsWith("$rootCanon/")
    }

    private fun readIndex(dir: File): Map<String, JSONObject> {
        val out = HashMap<String, JSONObject>()
        try {
            val f = File(dir, INDEX_NAME)
            if (!f.isFile) return out
            val a = JSONObject(f.readText()).getJSONArray("items")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out[o.getString("t")] = o
            }
        } catch (e: Exception) {
            // unreadable: the files are still recovered, without their old folder
        }
        return out
    }

    private fun trashDir(): File? {
        val root = StorageWalker.root() ?: return null
        return File(root, StorageWalker.TRASH_DIR_NAME)
    }

    /** Creates the trash dir and its .nomedia file. Null if impossible. */
    private fun ensureTrashDir(): File? {
        return try {
            val dir = trashDir() ?: return null
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return null
            val noMedia = File(dir, ".nomedia")
            if (!noMedia.exists()) {
                try {
                    noMedia.createNewFile()
                } catch (e: Exception) {
                    // not fatal
                }
            }
            dir
        } catch (e: Exception) {
            null
        }
    }

    private fun moveBlocking(items: List<MediaImage>): FileTrashResult {
        val moved = ArrayList<MediaImage>()
        val failed = ArrayList<MediaImage>()
        if (items.isEmpty()) return FileTrashResult(-1L, moved, failed)
        val dir = ensureTrashDir()
        val now = System.currentTimeMillis()
        val batchId = if (dir == null) -1L else try {
            db.insertBatch(now)
        } catch (e: Exception) {
            -1L
        }
        if (dir == null || batchId <= 0L) {
            failed.addAll(items)
            return FileTrashResult(-1L, moved, failed)
        }
        val scanPaths = ArrayList<String>()
        for ((idx, item) in items.withIndex()) {
            val ok = try {
                moveOne(item, dir, batchId, idx, now, scanPaths)
            } catch (e: Exception) {
                false
            }
            if (ok) moved.add(item) else failed.add(item)
        }
        if (moved.isEmpty()) {
            try {
                db.deleteBatch(batchId)
            } catch (e: Exception) {
                // ignore
            }
        }
        notifyScanner(scanPaths)
        return FileTrashResult(if (moved.isEmpty()) -1L else batchId, moved, failed)
    }

    private fun moveOne(
        item: MediaImage,
        dir: File,
        batchId: Long,
        idx: Int,
        now: Long,
        scanPaths: ArrayList<String>,
    ): Boolean {
        val path = item.path ?: item.uri
        if (path.isEmpty() || path.startsWith("content:")) return false
        val src = File(path)
        if (StorageWalker.isSymlink(src)) {
            if (src.isDirectory) return false // never move a linked folder
        } else if (src.isDirectory) {
            return moveDirOne(item, src, dir, batchId, idx, now, scanPaths)
        }
        if (!src.isFile) return false
        val srcCanon = StorageWalker.canonical(src) ?: return false
        val dirCanon = StorageWalker.canonical(dir) ?: return false
        if (srcCanon.startsWith("$dirCanon/")) return false // already in the trash
        val size = src.length()
        // The scan may be days old (results are kept on disk): if the file was edited since,
        // it is not the file the user saw in the group, so leave it alone.
        if (item.sizeBytes > 0L && size != item.sizeBytes) return false
        if (item.dateModifiedSec > 0L && kotlin.math.abs(src.lastModified() / 1000L - item.dateModifiedSec) > 2L) return false
        val trashedName = uniqueTrashName(dir, batchId, idx, src.name)
        val display = item.displayName.ifEmpty { src.name }
        val mime = item.mime.ifEmpty { StorageWalker.mimeFor(StorageWalker.extensionOf(src.name)) }
        val rowId = db.insertItem(batchId, src.absolutePath, trashedName, size, display, mime, now, false)
        if (rowId <= 0L) return false
        val dst = File(dir, trashedName)
        if (!moveFile(src, dst)) {
            try {
                db.deleteItem(rowId)
            } catch (e: Exception) {
                // ignore
            }
            return false
        }
        scanPaths.add(src.absolutePath)
        return true
    }

    /**
     * Moves folder [src] into the trash with renameTo (same volume only, no copy fallback). It must
     * lie strictly under the storage root, be reached without symlinks, and not be the root,
     * root/Android (only Android/media/<x> below it), a standard depth-1 folder, DCIM/Camera & co
     * or anything in the trash. No size / mtime check: the scan size is a content total.
     */
    private fun moveDirOne(
        item: MediaImage,
        src: File,
        dir: File,
        batchId: Long,
        idx: Int,
        now: Long,
        scanPaths: ArrayList<String>,
    ): Boolean {
        val root = StorageWalker.root() ?: return false
        val rootPath = root.absolutePath
        val rootCanon = StorageWalker.canonical(root) ?: return false
        val dirCanon = StorageWalker.canonical(dir) ?: return false
        val rel = relativeTo(src.absolutePath, rootPath) ?: relativeTo(src.absolutePath, rootCanon) ?: return false
        val segs = rel.split('/')
        for (seg in segs) if (seg.isEmpty() || seg == "." || seg == "..") return false
        if (segs[0] == StorageWalker.TRASH_DIR_NAME) return false
        if (segs[0].equals("Android", ignoreCase = true)) {
            // only app folders in Android/media may go (never Android/data, Android/obb, ...)
            if (segs.size < 3 || !segs[1].equals("media", ignoreCase = true)) return false
        } else if (StorageWalker.isProtectedFolder(rel)) {
            return false
        }
        val srcCanon = StorageWalker.canonical(src) ?: return false
        if (srcCanon != StorageWalker.joinPath(rootCanon, rel)) return false // symlink on the way
        if (srcCanon == dirCanon || srcCanon.startsWith("$dirCanon/")) return false
        if (dirCanon.startsWith("$srcCanon/")) return false // would move the trash into itself
        val size = treeSize(src).let { if (it < 0L) item.sizeBytes.coerceAtLeast(0L) else it }
        val trashedName = uniqueTrashName(dir, batchId, idx, src.name)
        val display = item.displayName.ifEmpty { src.name }
        val rowId = db.insertItem(batchId, src.absolutePath, trashedName, size, display, DIR_MIME, now, true)
        if (rowId <= 0L) return false
        val dst = File(dir, trashedName)
        val ok = !dst.exists() && try {
            src.renameTo(dst)
        } catch (e: Exception) {
            false
        }
        if (!ok) {
            try {
                db.deleteItem(rowId)
            } catch (e: Exception) {
                // ignore
            }
            return false
        }
        scanPaths.add(src.absolutePath)
        return true
    }

    /** Size of the regular files under [top], symlinks not followed; -1 when too large to count. */
    private fun treeSize(top: File): Long {
        var total = 0L
        var entries = 0
        val stack = ArrayList<File>()
        stack.add(top)
        while (stack.isNotEmpty()) {
            val d = stack.removeAt(stack.size - 1)
            val kids = StorageWalker.listChildren(d) ?: continue
            for (k in kids) {
                if (++entries > MAX_TREE_ENTRIES) return -1L
                try {
                    if (StorageWalker.isSymlink(k)) continue
                    if (k.isDirectory) stack.add(k) else total += k.length()
                } catch (e: Exception) {
                    // skip
                }
            }
        }
        return total
    }

    /** Path of [path] below [base] without leading / trailing '/', or null if not strictly below. */
    private fun relativeTo(path: String, base: String): String? {
        val prefix = if (base.endsWith("/")) base else "$base/"
        if (!path.startsWith(prefix)) return null
        val rest = path.substring(prefix.length).trim('/')
        return if (rest.isEmpty()) null else rest
    }

    private fun listBlocking(): List<TrashItem> {
        val dir = trashDir() ?: return emptyList()
        val rootPath = StorageWalker.root()?.absolutePath ?: ""
        val out = ArrayList<TrashItem>()
        for (r in db.allItems()) {
            val f = File(dir, r.trashedName)
            if (!f.exists()) continue
            val parent = File(r.originalPath).parent ?: ""
            out.add(
                TrashItem(
                    id = toItemId(r.id),
                    batchId = r.batchId,
                    displayName = r.displayName,
                    relativePath = if (rootPath.isEmpty()) parent else StorageWalker.relativeDir(rootPath, parent),
                    mime = if (r.isDir) DIR_MIME else r.mime,
                    sizeBytes = r.sizeBytes,
                    trashedAtMs = r.trashedAtMs,
                    dateTakenMs = 0L,
                    filePath = f.absolutePath,
                    contentUri = null,
                    expiresAtMs = 0L,
                    category = Category.FILE,
                )
            )
        }
        out.sortByDescending { it.trashedAtMs }
        return out
    }

    private fun restoreRows(rows: List<Row>): Int {
        val dir = trashDir() ?: return 0
        var n = 0
        val scanPaths = ArrayList<String>()
        for (r in rows) {
            val ok = try {
                restoreOne(r, dir, scanPaths)
            } catch (e: Exception) {
                false
            }
            if (ok) n++
        }
        notifyScanner(scanPaths)
        return n
    }

    private fun restoreOne(r: Row, dir: File, scanPaths: ArrayList<String>): Boolean {
        val src = File(dir, r.trashedName)
        if (!src.exists()) {
            db.deleteItem(r.id) // nothing left to restore
            return false
        }
        val original = File(r.originalPath)
        val parent = original.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return false
        val target: File
        if (original.exists()) {
            target = restoredName(original, r.isDir) ?: return false
        } else {
            target = original
        }
        if (r.isDir) {
            // folders: rename only (never copied); the trashed entry must be a real folder
            if (StorageWalker.isSymlink(src) || !src.isDirectory) return false
            if (target.exists()) return false
            val ok = try {
                src.renameTo(target)
            } catch (e: Exception) {
                false
            }
            if (!ok) return false
        } else if (!moveFile(src, target)) {
            return false
        }
        db.deleteItem(r.id)
        scanPaths.add(target.absolutePath)
        return true
    }

    /**
     * "name (restored).ext", then "name (restored 2).ext", ... Folders: "name (restored)" (no
     * extension split). Null if all are taken.
     */
    private fun restoredName(original: File, isDir: Boolean = false): File? {
        val parent = original.parentFile ?: return null
        val name = original.name
        val dot = if (isDir) -1 else name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        for (k in 1..999) {
            val suffix = if (k == 1) " (restored)" else " (restored $k)"
            val f = File(parent, base + suffix + ext)
            if (!f.exists()) return f
        }
        return null
    }

    private fun deleteRows(rows: List<Row>): Int {
        val dir = trashDir() ?: return 0
        if (!storageVisible()) return 0
        var n = 0
        for (r in rows) {
            try {
                val f = File(dir, r.trashedName)
                val gone = if (r.isDir && f.exists()) {
                    deleteTreeInTrash(f, dir) || !f.exists()
                } else {
                    !f.exists() || f.delete() || !f.exists()
                }
                if (gone) {
                    db.deleteItem(r.id)
                    n++
                }
            } catch (e: Exception) {
                // keep the row; try again later
            }
        }
        return n
    }

    /**
     * Deletes trashed folder [top] and everything in it. Symlinks are deleted as links (targets
     * untouched); every folder entered must be reached without a symlink and lie inside [trashDir].
     * Returns true when [top] is gone.
     */
    private fun deleteTreeInTrash(top: File, trashDir: File): Boolean {
        val trashCanon = StorageWalker.canonical(trashDir) ?: return false
        if (StorageWalker.isSymlink(top)) return top.delete() || !top.exists()
        val topCanon = StorageWalker.canonical(top) ?: return false
        if (topCanon != StorageWalker.joinPath(trashCanon, top.name)) return false
        val dirs = ArrayList<File>() // pre-order: parents before children
        val stack = ArrayList<Pair<File, String>>()
        stack.add(top to topCanon)
        var entries = 0
        while (stack.isNotEmpty()) {
            val (d, dCanon) = stack.removeAt(stack.size - 1)
            if (!dCanon.startsWith("$trashCanon/")) return false
            dirs.add(d)
            val kids = StorageWalker.listChildren(d) ?: continue
            for (k in kids) {
                if (++entries > MAX_TREE_ENTRIES * 4) return false
                try {
                    if (StorageWalker.isSymlink(k)) {
                        k.delete()
                    } else if (k.isDirectory) {
                        val kc = StorageWalker.realChildDirCanonical(k, dCanon)
                        if (kc != null && kc.startsWith("$trashCanon/")) stack.add(k to kc)
                    } else {
                        k.delete()
                    }
                } catch (e: Exception) {
                    // the final delete reports failure
                }
            }
        }
        var i = dirs.size - 1
        while (i >= 0) {
            try {
                dirs[i].delete()
            } catch (e: Exception) {
                // not empty / no permission
            }
            i--
        }
        return !top.exists()
    }

    /** Rename, else copy + verify size + delete source. Never leaves two copies behind. */
    private fun moveFile(src: File, dst: File): Boolean {
        if (dst.exists()) return false
        try {
            if (src.renameTo(dst)) return true
        } catch (e: Exception) {
            // fall back to copy
        }
        val expected = src.length()
        try {
            FileInputStream(src).use { input ->
                FileOutputStream(dst).use { output ->
                    input.copyTo(output, COPY_BUFFER)
                    output.flush()
                    try {
                        output.fd.sync()
                    } catch (e: Exception) {
                        // best effort
                    }
                }
            }
            if (dst.length() != expected || src.length() != expected) {
                dst.delete()
                return false
            }
            try {
                dst.setLastModified(src.lastModified())
            } catch (e: Exception) {
                // cosmetic
            }
            if (!src.delete() && src.exists()) {
                dst.delete()
                return false
            }
            return true
        } catch (e: Exception) {
            try {
                dst.delete()
            } catch (e2: Exception) {
                // ignore
            }
            return false
        }
    }

    /** "b<batch>_<idx>_<original name>" (name cut to keep the file name short), unique in [dir]. */
    private fun uniqueTrashName(dir: File, batchId: Long, idx: Int, name: String): String {
        val safe = shortName(name.replace('/', '_'), MAX_NAME_BYTES)
        val base = "b${batchId}_${idx}_"
        var candidate = base + safe
        var k = 1
        while (File(dir, candidate).exists() && k < 10_000) {
            candidate = "${base}${k}_$safe"
            k++
        }
        return candidate
    }

    /** Cuts [name] to at most [maxBytes] UTF-8 bytes, keeping a short extension. */
    private fun shortName(name: String, maxBytes: Int): String {
        if (name.toByteArray(Charsets.UTF_8).size <= maxBytes) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0 && name.length - dot <= 12) name.substring(dot) else ""
        val base = if (ext.isEmpty()) name else name.substring(0, dot)
        var budget = maxBytes - ext.toByteArray(Charsets.UTF_8).size
        val sb = StringBuilder()
        var i = 0
        while (i < base.length) {
            val cp = base.codePointAt(i)
            val len = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (len > budget) break
            sb.appendCodePoint(cp)
            budget -= len
            i += Character.charCount(cp)
        }
        return sb.toString() + ext
    }

    private fun notifyScanner(paths: List<String>) {
        if (paths.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(appContext, paths.toTypedArray(), null, null)
        } catch (e: Exception) {
            // MediaStore catches up on its own
        }
    }

    // =====================================================================================
    // SQLite index
    // =====================================================================================

    private class Row(
        val id: Long,
        val batchId: Long,
        val originalPath: String,
        val trashedName: String,
        val sizeBytes: Long,
        val displayName: String,
        val mime: String,
        val trashedAtMs: Long,
        val isDir: Boolean,
    )

    private class Db(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS $T_BATCHES (" +
                    "$B_ID INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "$B_CREATED INTEGER NOT NULL DEFAULT 0)"
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS $T_ITEMS (" +
                    "$I_ID INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "$I_BATCH INTEGER NOT NULL, " +
                    "$I_ORIG TEXT NOT NULL, " +
                    "$I_TRASHED_NAME TEXT NOT NULL, " +
                    "$I_SIZE INTEGER NOT NULL DEFAULT 0, " +
                    "$I_NAME TEXT NOT NULL, " +
                    "$I_MIME TEXT NOT NULL, " +
                    "$I_TRASHED_AT INTEGER NOT NULL DEFAULT 0, " +
                    "$I_IS_DIR INTEGER NOT NULL DEFAULT 0)"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_file_items_batch ON $T_ITEMS($I_BATCH)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            onCreate(db)
            // v2: is_dir column (existing rows are files)
            if (!hasColumn(db, T_ITEMS, I_IS_DIR)) {
                db.execSQL("ALTER TABLE $T_ITEMS ADD COLUMN $I_IS_DIR INTEGER NOT NULL DEFAULT 0")
            }
        }

        private fun hasColumn(db: SQLiteDatabase, table: String, column: String): Boolean {
            db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                val idx = c.getColumnIndex("name")
                if (idx < 0) return false
                while (c.moveToNext()) {
                    if (column.equals(c.getString(idx), ignoreCase = true)) return true
                }
            }
            return false
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            onCreate(db)
            if (!hasColumn(db, T_ITEMS, I_IS_DIR)) {
                db.execSQL("ALTER TABLE $T_ITEMS ADD COLUMN $I_IS_DIR INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun insertBatch(createdAtMs: Long): Long {
            val cv = ContentValues()
            cv.put(B_CREATED, createdAtMs)
            return writableDatabase.insert(T_BATCHES, null, cv)
        }

        fun deleteBatch(batchId: Long) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete(T_ITEMS, "$I_BATCH = ?", arrayOf(batchId.toString()))
                db.delete(T_BATCHES, "$B_ID = ?", arrayOf(batchId.toString()))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        fun deleteEmptyBatches() {
            writableDatabase.execSQL(
                "DELETE FROM $T_BATCHES WHERE NOT EXISTS " +
                    "(SELECT 1 FROM $T_ITEMS WHERE $T_ITEMS.$I_BATCH = $T_BATCHES.$B_ID)"
            )
        }

        fun insertItem(
            batchId: Long,
            originalPath: String,
            trashedName: String,
            sizeBytes: Long,
            displayName: String,
            mime: String,
            trashedAtMs: Long,
            isDir: Boolean,
        ): Long {
            val cv = ContentValues()
            cv.put(I_BATCH, batchId)
            cv.put(I_ORIG, originalPath)
            cv.put(I_TRASHED_NAME, trashedName)
            cv.put(I_SIZE, sizeBytes)
            cv.put(I_NAME, displayName)
            cv.put(I_MIME, mime)
            cv.put(I_TRASHED_AT, trashedAtMs)
            cv.put(I_IS_DIR, if (isDir) 1 else 0)
            return writableDatabase.insert(T_ITEMS, null, cv)
        }

        fun deleteItem(rowId: Long): Int =
            writableDatabase.delete(T_ITEMS, "$I_ID = ?", arrayOf(rowId.toString()))

        fun allItems(): List<Row> = query(null, null)

        fun itemsForBatch(batchId: Long): List<Row> = query("$I_BATCH = ?", arrayOf(batchId.toString()))

        fun itemsByIds(rowIds: List<Long>): List<Row> {
            if (rowIds.isEmpty()) return emptyList()
            val out = ArrayList<Row>()
            for (chunk in rowIds.distinct().chunked(MAX_ARGS)) {
                val placeholders = chunk.joinToString(",") { "?" }
                val args = Array(chunk.size) { chunk[it].toString() }
                out.addAll(query("$I_ID IN ($placeholders)", args))
            }
            return out
        }

        private fun query(selection: String?, args: Array<String>?): List<Row> {
            val out = ArrayList<Row>()
            readableDatabase.query(T_ITEMS, COLUMNS, selection, args, null, null, "$I_ID ASC").use { c ->
                while (c.moveToNext()) out.add(read(c))
            }
            return out
        }

        private fun read(c: Cursor): Row = Row(
            id = c.getLong(0),
            batchId = c.getLong(1),
            originalPath = c.getString(2) ?: "",
            trashedName = c.getString(3) ?: "",
            sizeBytes = c.getLong(4),
            displayName = c.getString(5) ?: "",
            mime = c.getString(6) ?: "application/octet-stream",
            trashedAtMs = c.getLong(7),
            isDir = c.getInt(8) != 0,
        )

        companion object {
            const val DB_NAME = "meclean_file_trash.db"
            const val DB_VERSION = 2
            const val T_BATCHES = "batches"
            const val B_ID = "_id"
            const val B_CREATED = "created_ms"
            const val T_ITEMS = "items"
            const val I_ID = "_id"
            const val I_BATCH = "batch_id"
            const val I_ORIG = "original_path"
            const val I_TRASHED_NAME = "trashed_name"
            const val I_SIZE = "size_bytes"
            const val I_NAME = "display_name"
            const val I_MIME = "mime"
            const val I_TRASHED_AT = "trashed_at_ms"
            const val I_IS_DIR = "is_dir"
            const val MAX_ARGS = 500
            val COLUMNS = arrayOf(I_ID, I_BATCH, I_ORIG, I_TRASHED_NAME, I_SIZE, I_NAME, I_MIME, I_TRASHED_AT, I_IS_DIR)
        }
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        const val COPY_BUFFER = 64 * 1024
        const val MAX_NAME_BYTES = 150
        const val MAX_TREE_ENTRIES = 500_000
        const val DIR_MIME = "inode/directory"
        const val INDEX_NAME = ".meclean-index.json"
        /** "b<batch>_<n>_" put in front by [uniqueTrashName]. */
        val TRASH_PREFIX = Regex("^b\\d+_\\d+_")
    }
}
