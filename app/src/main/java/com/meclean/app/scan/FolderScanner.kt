package com.meclean.app.scan

import android.content.Context
import com.meclean.app.model.Category
import com.meclean.app.model.CategoryScanner
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.GroupItem
import com.meclean.app.model.MatchKind
import com.meclean.app.model.MediaImage
import com.meclean.app.model.ScanPhase
import com.meclean.app.model.ScanProgress
import com.meclean.app.model.ScanSettings
import com.meclean.app.model.syntheticId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Finds folders on shared storage that hold no visible file at any depth (category FOLDER).
 *
 * A folder counts as empty when every child is a hidden file ('.' name), a hidden folder (never
 * entered) or a folder that is itself empty. Only the TOPMOST empty folder of an empty subtree is
 * reported. Never reported: the root, depth-1 standard folders (DCIM, Download, ...),
 * DCIM/Camera, Pictures/Screenshots, DCIM/Screenshots, anything inside Android/ or a dot-folder.
 * Unreadable folders, symlinks and folders deeper than [StorageWalker.MAX_DEPTH] count as
 * "not empty" so their parents are never reported.
 *
 * Kind EMPTY = nothing hidden inside; HIDDEN_ONLY = hidden files / folders inside (listed in
 * [MediaImage.hiddenFiles], relative to the reported folder, at most [MAX_HIDDEN_LISTED];
 * hidden folders end with '/'; sizeBytes = bytes of the hidden files, hidden folders not entered).
 */
class FolderScanner(private val context: Context) : CategoryScanner {

    override val category: Category get() = Category.FOLDER

    /** An empty folder (subtree without visible files). */
    private class Node(
        val dir: File,
        val name: String,
        val rel: String,
        val parentRel: String,
        val lastModifiedSec: Long,
        val hiddenNames: List<String>,
        val hiddenFileCount: Int,
        val hiddenDirCount: Int,
        val hiddenBytes: Long,
        val children: List<Node>,
    )

    private class Frame(
        val dir: File,
        val name: String,
        val depth: Int,
        val rel: String,
        val parentRel: String,
        val canonical: String,
        val children: Array<File>,
    ) {
        var index = 0
        var visible = false
        val hiddenNames = ArrayList<String>()
        var hiddenFileCount = 0
        var hiddenDirCount = 0
        var hiddenBytes = 0L
        val emptyChildren = ArrayList<Node>()
    }

    override suspend fun scan(
        settings: ScanSettings,
        groupIdBase: Long,
        onProgress: (ScanProgress) -> Unit,
    ): List<DuplicateGroup> = withContext(Dispatchers.IO) {
        val reporter = StorageWalker.Progress(onProgress)
        try {
            reporter.begin(ScanPhase.READING_METADATA, 0, 0, null)
            val found = findEmptyFolders(reporter)
            reporter.begin(ScanPhase.GROUPING, found.size, 0, null)
            val groups = ArrayList<DuplicateGroup>(found.size)
            val sorted = found.sortedWith(compareBy<Node> { it.parentRel.lowercase() }.thenBy { it.name.lowercase() })
            for ((idx, node) in sorted.withIndex()) {
                if ((idx and 127) == 0) {
                    StorageWalker.checkpoint()
                    reporter.tick(idx)
                }
                groups.add(buildGroup(groupIdBase + idx, node))
            }
            var bytes = 0L
            for (g in groups) bytes += g.items.sumOf { it.image.sizeBytes }
            reporter.setGroups(groups.size, bytes)
            reporter.begin(ScanPhase.GROUPING, max(1, groups.size), max(1, groups.size), null)
            groups
        } catch (e: CancellationException) {
            reporter.finish(ScanPhase.CANCELLED, null)
            throw e
        }
    }

    private suspend fun findEmptyFolders(reporter: StorageWalker.Progress): List<Node> {
        val root = StorageWalker.root() ?: return emptyList()
        val rootCanon = StorageWalker.canonical(root) ?: return emptyList()
        val rootKids = StorageWalker.listChildren(root) ?: return emptyList()
        val found = ArrayList<Node>()
        val stack = ArrayList<Frame>()
        stack.add(Frame(root, root.name, 0, "", "", rootCanon, rootKids))
        var visited = 0
        while (stack.isNotEmpty()) {
            val f = stack[stack.size - 1]
            if (f.index < f.children.size) {
                val child = f.children[f.index]
                f.index++
                visited++
                if (visited % StorageWalker.TICK_EVERY == 0) {
                    StorageWalker.checkpoint()
                    reporter.tick(visited)
                }
                visitChild(f, child, stack)
                continue
            }
            // frame finished
            stack.removeAt(stack.size - 1)
            val parent = if (stack.isEmpty()) null else stack[stack.size - 1]
            if (parent == null || f.visible) {
                if (parent != null) parent.visible = true
                for (c in f.emptyChildren) emit(c, found)
            } else {
                parent.emptyChildren.add(
                    Node(
                        dir = f.dir,
                        name = f.name,
                        rel = f.rel,
                        parentRel = f.parentRel,
                        lastModifiedSec = safeLastModified(f.dir) / 1000L,
                        hiddenNames = f.hiddenNames,
                        hiddenFileCount = f.hiddenFileCount,
                        hiddenDirCount = f.hiddenDirCount,
                        hiddenBytes = f.hiddenBytes,
                        children = f.emptyChildren,
                    )
                )
            }
        }
        reporter.tick(visited)
        return found
    }

    private fun visitChild(f: Frame, child: File, stack: ArrayList<Frame>) {
        val name = child.name
        val hidden = StorageWalker.isHiddenName(name)
        val isDir = try {
            child.isDirectory
        } catch (e: Exception) {
            false
        }
        if (!isDir) {
            if (hidden) {
                f.hiddenFileCount++
                f.hiddenBytes += try {
                    child.length()
                } catch (e: Exception) {
                    0L
                }
                if (f.hiddenNames.size < MAX_HIDDEN_LISTED) f.hiddenNames.add(name)
            } else {
                f.visible = true
            }
            return
        }
        if (hidden) {
            // never entered; makes the folder HIDDEN_ONLY
            f.hiddenDirCount++
            if (f.hiddenNames.size < MAX_HIDDEN_LISTED) f.hiddenNames.add("$name/")
            return
        }
        if (f.depth == 0 && name.equals("Android", ignoreCase = true)) {
            f.visible = true
            return
        }
        val depth = f.depth + 1
        if (depth > StorageWalker.MAX_DEPTH) {
            f.visible = true
            return
        }
        val canon = StorageWalker.realChildDirCanonical(child, f.canonical)
        if (canon == null) {
            f.visible = true // symlink / unresolvable: never treat as empty
            return
        }
        val kids = StorageWalker.listChildren(child)
        if (kids == null) {
            f.visible = true // unreadable: unknown content
            return
        }
        stack.add(Frame(child, name, depth, f.rel + name + "/", f.rel, canon, kids))
    }

    /** Reports [node] if allowed, otherwise looks for the topmost reportable empty folders inside. */
    private fun emit(node: Node, out: ArrayList<Node>) {
        if (!StorageWalker.isProtectedFolder(node.rel)) {
            out.add(node)
            return
        }
        for (c in node.children) emit(c, out)
    }

    private class Totals {
        val names = ArrayList<String>()
        var files = 0
        var dirs = 0
        var bytes = 0L
    }

    private fun collect(node: Node, prefix: String, t: Totals) {
        t.files += node.hiddenFileCount
        t.dirs += node.hiddenDirCount
        t.bytes += node.hiddenBytes
        for (n in node.hiddenNames) {
            if (t.names.size >= MAX_HIDDEN_LISTED) break
            t.names.add(prefix + n)
        }
        for (c in node.children) collect(c, prefix + c.name + "/", t)
    }

    private fun buildGroup(id: Long, node: Node): DuplicateGroup {
        val t = Totals()
        collect(node, "", t)
        val path = node.dir.absolutePath
        val parentName = node.dir.parentFile?.name ?: ""
        val kind = if (t.files == 0 && t.dirs == 0) MatchKind.EMPTY else MatchKind.HIDDEN_ONLY
        val image = MediaImage(
            id = syntheticId(path),
            uri = path,
            displayName = node.name,
            bucket = if (node.parentRel.isEmpty()) "" else parentName,
            relativePath = node.parentRel,
            sizeBytes = t.bytes,
            width = 0,
            height = 0,
            dateTakenMs = 0L,
            dateModifiedSec = node.lastModifiedSec,
            mime = FOLDER_MIME,
            category = Category.FOLDER,
            path = path,
            hiddenFiles = t.names.toList(),
        )
        return DuplicateGroup(
            id = id,
            kind = kind,
            similarityPercent = 100,
            items = listOf(GroupItem(image = image, recommendedKeep = false, sharpness = 0f)),
            category = Category.FOLDER,
        )
    }

    private fun safeLastModified(f: File): Long = try {
        f.lastModified()
    } catch (e: Exception) {
        0L
    }

    companion object {
        const val MAX_HIDDEN_LISTED = 20
        const val FOLDER_MIME = "inode/directory"
    }
}
