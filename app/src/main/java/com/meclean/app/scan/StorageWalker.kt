package com.meclean.app.scan

import android.os.Environment
import android.os.SystemClock
import android.webkit.MimeTypeMap
import com.meclean.app.model.ScanPause
import com.meclean.app.model.ScanPhase
import com.meclean.app.model.ScanProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/**
 * Shared rules for walking primary shared storage with plain java.io.File (the app holds
 * "All files access" on Android 11+ or legacy storage permissions on 8..10; callers check that).
 *
 * Walk rules: start at [root]; never enter root/Android, the app trash dir, symlinked
 * directories (canonical path != parent canonical + name) or anything deeper than [MAX_DEPTH];
 * dot-directories only when explicitly allowed. Walks are iterative (explicit stack) and call
 * [checkpoint] (cancellation + [ScanPause]) every [TICK_EVERY] entries. Unreadable directories
 * (listFiles() == null) are skipped silently.
 */
internal object StorageWalker {

    const val MAX_DEPTH = 24
    const val TICK_EVERY = 100

    /** Name of the document trash directory (directly under [root]). */
    const val TRASH_DIR_NAME = ".MeCleanTrash"

    /** Depth-1 directories that are never reported / deleted (lower case). */
    private val STANDARD_TOP_DIRS: Set<String> = setOf(
        "dcim", "pictures", "download", "downloads", "documents", "movies", "music", "alarms",
        "notifications", "podcasts", "ringtones", "recordings", "audiobooks", "android", "screenshots",
    )

    /** Deeper standard directories that are never reported / deleted (lower case, no trailing '/'). */
    private val PROTECTED_REL: Set<String> = setOf("dcim/camera", "pictures/screenshots", "dcim/screenshots")

    private val MIME_BY_EXT: Map<String, String> = mapOf(
        "pdf" to "application/pdf",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "txt" to "text/plain",
        "csv" to "text/csv",
    )

    /** Primary shared storage root, or null if unavailable. */
    @Suppress("DEPRECATION")
    fun root(): File? = try {
        Environment.getExternalStorageDirectory()
    } catch (e: Exception) {
        null
    }

    fun canonical(f: File): String? = try {
        f.canonicalPath
    } catch (e: Exception) {
        null
    }

    /**
     * Canonical path of directory [child] when it is reached without a symlink, i.e. its canonical
     * path equals [parentCanonical] + "/" + name. Null for symlinks or unresolvable paths.
     */
    fun realChildDirCanonical(child: File, parentCanonical: String): String? {
        val c = canonical(child) ?: return null
        val expected = joinPath(parentCanonical, child.name)
        return if (c == expected) c else null
    }

    fun joinPath(parent: String, name: String): String =
        if (parent.endsWith("/")) parent + name else "$parent/$name"

    /** True when [f] itself is a symbolic link (never throws; false when unknown). */
    fun isSymlink(f: File): Boolean = try {
        java.nio.file.Files.isSymbolicLink(f.toPath())
    } catch (e: Exception) {
        false
    }

    fun isHiddenName(name: String): Boolean = name.startsWith(".")

    fun isStandardTopDir(name: String): Boolean = name.lowercase(Locale.ROOT) in STANDARD_TOP_DIRS

    /**
     * True for folders that must never be reported or deleted. [rel] is the folder's own path
     * relative to the root, with or without trailing '/', e.g. "DCIM/Camera/".
     */
    fun isProtectedFolder(rel: String): Boolean {
        val r = rel.trim('/')
        if (r.isEmpty()) return true
        val segs = r.split('/')
        if (segs[0].equals("Android", ignoreCase = true)) return true
        if (segs[0] == TRASH_DIR_NAME) return true
        if (segs.size == 1 && isStandardTopDir(segs[0])) return true
        return r.lowercase(Locale.ROOT) in PROTECTED_REL
    }

    /** Directory path relative to [rootPath] with trailing '/', "" for the root itself. */
    fun relativeDir(rootPath: String, dirPath: String): String {
        if (dirPath == rootPath) return ""
        val prefix = if (rootPath.endsWith("/")) rootPath else "$rootPath/"
        if (dirPath.startsWith(prefix)) {
            val rest = dirPath.substring(prefix.length).trim('/')
            return if (rest.isEmpty()) "" else "$rest/"
        }
        return if (dirPath.endsWith("/")) dirPath else "$dirPath/"
    }

    /** Lower-case extension without the dot, "" when none (".bashrc" has none). */
    fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return ""
        return name.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun mimeFor(ext: String): String {
        val e = ext.lowercase(Locale.ROOT)
        MIME_BY_EXT[e]?.let { return it }
        val m = try {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(e)
        } catch (e2: Exception) {
            null
        }
        return m ?: "application/octet-stream"
    }

    /** listFiles() that never throws; null when the directory cannot be read. */
    fun listChildren(dir: File): Array<File>? = try {
        dir.listFiles()
    } catch (e: Exception) {
        null
    }

    /** Cancellation + pause point. */
    suspend fun checkpoint() {
        currentCoroutineContext().ensureActive()
        ScanPause.await()
    }

    private class Dir(val file: File, val depth: Int, val rel: String, val canonical: String)

    /**
     * Iterative walk for regular files. [wantFile] filters by file name (cheap) before any stat;
     * [onFile] gets the file and its directory path relative to the root ("" or "A/B/").
     * Hidden files and dot-directories are only visited when [includeHidden].
     * [onTick] receives the number of visited entries every [TICK_EVERY] entries.
     */
    suspend fun walkFiles(
        includeHidden: Boolean,
        wantFile: (String) -> Boolean,
        onFile: (File, String) -> Unit,
        onTick: (Int) -> Unit,
    ) {
        val root = root() ?: return
        val rootCanon = canonical(root) ?: return
        val stack = ArrayList<Dir>()
        stack.add(Dir(root, 0, "", rootCanon))
        var visited = 0
        while (stack.isNotEmpty()) {
            val d = stack.removeAt(stack.size - 1)
            val children = listChildren(d.file) ?: continue
            for (child in children) {
                visited++
                if (visited % TICK_EVERY == 0) {
                    checkpoint()
                    onTick(visited)
                }
                val name = child.name
                val hidden = isHiddenName(name)
                if (hidden && !includeHidden) continue
                if (wantFile(name)) {
                    val isFile = try {
                        child.isFile && !isSymlink(child)
                    } catch (e: Exception) {
                        false
                    }
                    if (isFile) {
                        try {
                            onFile(child, d.rel)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // skip this file
                        }
                        continue
                    }
                }
                val isDir = try {
                    child.isDirectory
                } catch (e: Exception) {
                    false
                }
                if (!isDir) continue
                if (d.depth == 0 && name.equals("Android", ignoreCase = true)) continue
                if (name == TRASH_DIR_NAME) continue
                val depth = d.depth + 1
                if (depth > MAX_DEPTH) continue
                val canon = realChildDirCanonical(child, d.canonical) ?: continue
                stack.add(Dir(child, depth, d.rel + name + "/", canon))
            }
        }
        onTick(visited)
    }

    /**
     * Runs [body] for 0 until [count] on [workers] coroutines pulling indices from a shared
     * counter. Per-item failures (Exception / OutOfMemoryError) are swallowed; cancellation
     * propagates. Calls [ScanPause.await] between items.
     */
    suspend fun parallelFor(
        count: Int,
        workers: Int,
        dispatcher: CoroutineDispatcher,
        body: (Int) -> Unit,
    ) {
        if (count <= 0) return
        val next = AtomicInteger(0)
        coroutineScope {
            repeat(max(1, min(workers, count))) {
                launch(dispatcher) {
                    while (true) {
                        ensureActive()
                        ScanPause.await()
                        val k = next.getAndIncrement()
                        if (k >= count) break
                        try {
                            body(k)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // skip this item
                        } catch (e: OutOfMemoryError) {
                            // skip this item
                        }
                    }
                }
            }
        }
    }

    /** Thread-safe, throttled (~100 ms) progress sink for the category scanners. */
    class Progress(private val sink: (ScanProgress) -> Unit) {
        private val lock = Any()
        private var phase = ScanPhase.IDLE
        private var total = 0
        private var message: String? = null
        private var groupsFound = 0
        private var savable = 0L
        private var lastDone = 0
        private var lastEmitMs = 0L

        fun begin(phase: ScanPhase, total: Int, done: Int, message: String?) {
            synchronized(lock) {
                this.phase = phase
                this.total = max(0, total)
                this.message = message
                deliverLocked(done)
            }
        }

        fun setGroups(found: Int, savableBytes: Long) {
            synchronized(lock) {
                groupsFound = found
                savable = savableBytes
                deliverLocked(lastDone)
            }
        }

        fun tick(done: Int) {
            synchronized(lock) {
                val elapsed = SystemClock.elapsedRealtime() - lastEmitMs
                if ((total in 1..done) || elapsed >= INTERVAL_MS) deliverLocked(done)
            }
        }

        fun finish(phase: ScanPhase, message: String?) {
            synchronized(lock) {
                this.phase = phase
                this.message = message
                deliverLocked(lastDone)
            }
        }

        private fun deliverLocked(done: Int) {
            lastDone = done
            lastEmitMs = SystemClock.elapsedRealtime()
            val shownDone = if (total > 0) done.coerceIn(0, total) else max(0, done)
            val p = ScanProgress(
                phase = phase,
                done = shownDone,
                total = total,
                groupsFound = groupsFound,
                savableBytes = savable,
                message = message,
            )
            try {
                sink(p)
            } catch (e: Exception) {
                // a faulty observer must not break the scan
            }
        }

        private companion object {
            const val INTERVAL_MS = 100L
        }
    }
}
