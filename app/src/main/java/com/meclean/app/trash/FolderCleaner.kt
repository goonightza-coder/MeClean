package com.meclean.app.trash

import com.meclean.app.model.MediaImage
import com.meclean.app.scan.StorageWalker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Deletes (apparently) empty folders reported by FolderScanner. Not reversible, so every folder
 * is re-checked at delete time:
 *  - it must lie strictly under the storage root, reached without symlinks, and must not be the
 *    root, a depth-1 standard folder, DCIM/Camera & co, anything in Android/ or the app trash;
 *  - a full walk (symlinks never followed) must find no visible file, i.e. no file whose path
 *    below the folder has no '.'-named component. Otherwise the folder is skipped as failed.
 * Then hidden files are deleted, sub-folders bottom-up, and finally the folder itself.
 */
object FolderCleaner {

    private const val MAX_ENTRIES = 100_000

    /** Returns (deletedCount, failed). Folders already gone count as deleted. Never throws. */
    suspend fun delete(folders: List<MediaImage>): Pair<Int, List<MediaImage>> = withContext(Dispatchers.IO) {
        var deleted = 0
        val failed = ArrayList<MediaImage>()
        val root = StorageWalker.root()
        val rootPath = root?.absolutePath
        val rootCanon = root?.let { StorageWalker.canonical(it) }
        for (folder in folders) {
            val ok = if (rootPath == null || rootCanon == null) {
                false
            } else {
                try {
                    deleteOne(folder, rootPath, rootCanon)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
            }
            if (ok) deleted++ else failed.add(folder)
        }
        Pair(deleted, failed)
    }

    private class Entry(val file: File, val canonical: String, val depth: Int, val hidden: Boolean)

    private fun deleteOne(folder: MediaImage, rootPath: String, rootCanon: String): Boolean {
        val path = folder.path ?: folder.uri
        if (path.isEmpty() || path.startsWith("content:")) return false
        val rel = relativeTo(path, rootPath) ?: relativeTo(path, rootCanon) ?: return false
        val segs = rel.split('/')
        if (segs.isEmpty()) return false
        for (s in segs) if (s.isEmpty() || s == "." || s == "..") return false
        if (StorageWalker.isProtectedFolder(rel)) return false
        if (segs.any { StorageWalker.isHiddenName(it) }) return false // never inside dot-folders

        val dir = File(StorageWalker.joinPath(rootPath, rel))
        if (!dir.exists()) return true // already gone
        if (!dir.isDirectory || StorageWalker.isSymlink(dir)) return false
        val canon = StorageWalker.canonical(dir) ?: return false
        if (canon != StorageWalker.joinPath(rootCanon, rel)) return false // symlink somewhere on the way

        // ---- walk and re-check (no visible files), collecting what to delete
        val files = ArrayList<File>()
        val dirs = ArrayList<File>() // pre-order: parents before children
        val stack = ArrayList<Entry>()
        stack.add(Entry(dir, canon, 0, false))
        while (stack.isNotEmpty()) {
            val e = stack.removeAt(stack.size - 1)
            val kids = StorageWalker.listChildren(e.file) ?: return false
            for (child in kids) {
                if (files.size + dirs.size > MAX_ENTRIES) return false
                val name = child.name
                val hidden = e.hidden || StorageWalker.isHiddenName(name)
                if (StorageWalker.isSymlink(child)) {
                    if (!hidden) return false
                    files.add(child) // deleting a link never touches its target
                    continue
                }
                if (child.isDirectory) {
                    val depth = e.depth + 1
                    if (depth > StorageWalker.MAX_DEPTH) return false
                    val cc = StorageWalker.realChildDirCanonical(child, e.canonical) ?: return false
                    dirs.add(child)
                    stack.add(Entry(child, cc, depth, hidden))
                } else {
                    if (!hidden) return false // a visible file appeared: keep the folder
                    files.add(child)
                }
            }
        }

        // ---- delete: hidden files, then sub-folders deepest first, then the folder
        for (f in files) {
            if (!f.delete() && f.exists()) return false
        }
        var k = dirs.size - 1
        while (k >= 0) {
            val d = dirs[k]
            if (!d.delete() && d.exists()) return false
            k--
        }
        return dir.delete() || !dir.exists()
    }

    /** Path of [path] below [base] without leading / trailing '/', or null if not strictly below. */
    private fun relativeTo(path: String, base: String): String? {
        val prefix = if (base.endsWith("/")) base else "$base/"
        if (!path.startsWith(prefix)) return null
        val rest = path.substring(prefix.length).trim('/')
        return if (rest.isEmpty()) null else rest
    }
}
