package com.meclean.app.clean

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.meclean.app.model.syntheticId
import com.meclean.app.scan.StorageWalker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.PriorityQueue

/**
 * Device-cleaning scan ("ทำความสะอาดเครื่อง"): one walk of primary shared storage that finds
 * leftover app folders, APK files, temporary files and the largest files.
 *
 * Walk rules: start at the storage root; of root/Android only Android/media is entered (never
 * Android/data, Android/obb); symlinks are never followed (attributes are read with NOFOLLOW_LINKS);
 * ".MeCleanTrash" is skipped; dot-directories ARE entered (temp / thumbnail dirs are hidden);
 * depth <= [StorageWalker.MAX_DEPTH]; iterative. A failing entry is skipped; only
 * CancellationException escapes [scan].
 *
 * Installed apps: only what Android 11+ package visibility shows without QUERY_ALL_PACKAGES
 * (getInstalledPackages + launcher activities, the manifest declares a MAIN/LAUNCHER query). That
 * set is incomplete, so "not installed" verdicts are never recommended.
 */
class CleanScanner(context: Context) {

    private val appContext: Context = context.applicationContext
    private val pm: PackageManager = appContext.packageManager
    private val ownPackage: String = appContext.packageName

    /** Leftover-folder candidate; [bytes] collects the size of everything walked inside. */
    private class Orphan(
        val dir: File,
        val parentRel: String,
        val label: String,
        val packageName: String?,
    ) {
        var bytes = 0L
    }

    private class Large(
        val file: File,
        val parentRel: String,
        val size: Long,
        val mtimeMs: Long,
    )

    private class Frame(val dir: File, val depth: Int, val rel: String)

    /** Per-scan mutable state. */
    private class Run(
        val installed: Set<String>,
        val nowMs: Long,
        val onProgress: (Int, Int) -> Unit,
    ) {
        val orphans = ArrayList<Orphan>()
        val apks = ArrayList<CleanItem>()
        val temps = ArrayList<CleanItem>()
        val large = PriorityQueue<Large>(MAX_LARGE + 1, compareBy<Large> { it.size })
        var visited = 0
        var lastEmitMs = 0L
        val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale("th", "TH"))

        fun progress(done: Int, total: Int, force: Boolean) {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - lastEmitMs < PROGRESS_MS) return
            lastEmitMs = now
            try {
                onProgress(done, total)
            } catch (e: Exception) {
                // a faulty observer must not break the scan
            }
        }
    }

    suspend fun scan(onProgress: (done: Int, total: Int) -> Unit): CleanResult = withContext(Dispatchers.IO) {
        val installed = installedPackages()
        val run = Run(installed, System.currentTimeMillis(), onProgress)
        val root = StorageWalker.root()
        val rootKids = if (root == null) null else StorageWalker.listChildren(root)
        if (root != null && rootKids != null) {
            // first pass over the root: files now, directories counted for the progress total
            val topDirs = ArrayList<Pair<File, BasicFileAttributes>>()
            for (child in rootKids) {
                tick(run)
                try {
                    val a = attrs(child) ?: continue
                    if (a.isSymbolicLink) continue
                    if (a.isDirectory) {
                        if (child.name == StorageWalker.TRASH_DIR_NAME) continue
                        topDirs.add(child to a)
                    } else if (a.isRegularFile) {
                        handleFile(run, child, a, "", null)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // skip entry
                } catch (e: OutOfMemoryError) {
                    // skip entry
                }
            }
            val total = topDirs.size
            run.progress(0, total, true)
            for ((idx, pair) in topDirs.withIndex()) {
                val (dir, a) = pair
                try {
                    scanTopDir(run, dir, a)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // skip this folder
                } catch (e: OutOfMemoryError) {
                    // skip this folder
                }
                run.progress(idx + 1, total, idx + 1 == total)
            }
            if (total == 0) run.progress(0, 0, true)
        } else {
            run.progress(0, 0, true)
        }
        currentCoroutineContext().ensureActive()
        val appCache = appCacheBytes()
        CleanResult(
            items = buildItems(run),
            appCacheBytes = appCache,
            finishedAtMs = System.currentTimeMillis(),
        )
    }

    // =====================================================================================
    // walking
    // =====================================================================================

    private suspend fun tick(run: Run) {
        run.visited++
        if (run.visited % StorageWalker.TICK_EVERY == 0) currentCoroutineContext().ensureActive()
    }

    private suspend fun scanTopDir(run: Run, dir: File, a: BasicFileAttributes) {
        val name = dir.name
        val rel = "$name/"
        if (name.equals("Android", ignoreCase = true)) {
            scanAndroidMedia(run, dir)
            return
        }
        if (name.equals(THUMBNAILS, ignoreCase = true)) {
            reportThumbnails(run, dir, a, "", 1, null)
            return
        }
        val orphan = topLevelOrphan(run, dir, name)
        if (orphan != null) run.orphans.add(orphan)
        walk(run, dir, 1, rel, orphan)
    }

    /** root/Android: only Android/media is entered; its children may be leftover app folders. */
    private suspend fun scanAndroidMedia(run: Run, androidDir: File) {
        val kids = StorageWalker.listChildren(androidDir) ?: return
        var media: File? = null
        for (k in kids) {
            if (k.name.equals("media", ignoreCase = true)) {
                val a = attrs(k) ?: continue
                if (a.isDirectory && !a.isSymbolicLink) media = k
            }
        }
        val mediaDir = media ?: return
        val mediaRel = "${androidDir.name}/${mediaDir.name}/"
        val mediaKids = StorageWalker.listChildren(mediaDir) ?: return
        for (child in mediaKids) {
            tick(run)
            try {
                val a = attrs(child) ?: continue
                if (a.isSymbolicLink) continue
                if (a.isRegularFile) {
                    handleFile(run, child, a, mediaRel, null)
                    continue
                }
                if (!a.isDirectory) continue
                val name = child.name
                if (name == StorageWalker.TRASH_DIR_NAME) continue
                if (name.equals(THUMBNAILS, ignoreCase = true)) {
                    reportThumbnails(run, child, a, mediaRel, 3, null)
                    continue
                }
                var orphan: Orphan? = null
                if (PACKAGE_RE.matches(name) && !isInstalled(name, run.installed) && !isSystemLike(name)) {
                    orphan = Orphan(child, mediaRel, name, name)
                    run.orphans.add(orphan)
                }
                walk(run, child, 3, "$mediaRel$name/", orphan)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // skip entry
            } catch (e: OutOfMemoryError) {
                // skip entry
            }
        }
    }

    /** Iterative walk of the subtree under [start] (already accepted, at [startDepth], own rel [startRel]). */
    private suspend fun walk(run: Run, start: File, startDepth: Int, startRel: String, owner: Orphan?) {
        val stack = ArrayList<Frame>()
        stack.add(Frame(start, startDepth, startRel))
        while (stack.isNotEmpty()) {
            val f = stack.removeAt(stack.size - 1)
            val kids = StorageWalker.listChildren(f.dir) ?: continue
            for (child in kids) {
                tick(run)
                try {
                    val a = attrs(child) ?: continue
                    if (a.isSymbolicLink) continue
                    if (a.isRegularFile) {
                        handleFile(run, child, a, f.rel, owner)
                        continue
                    }
                    if (!a.isDirectory) continue
                    val name = child.name
                    if (name == StorageWalker.TRASH_DIR_NAME) continue
                    val depth = f.depth + 1
                    if (depth > StorageWalker.MAX_DEPTH) continue
                    if (name.equals(THUMBNAILS, ignoreCase = true)) {
                        reportThumbnails(run, child, a, f.rel, depth, owner)
                        continue
                    }
                    stack.add(Frame(child, depth, f.rel + name + "/"))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // skip entry
                } catch (e: OutOfMemoryError) {
                    // skip entry
                }
            }
        }
    }

    /** ".thumbnails": reported whole (size of its contents), never looked into for other kinds. */
    private suspend fun reportThumbnails(
        run: Run,
        dir: File,
        a: BasicFileAttributes,
        parentRel: String,
        depth: Int,
        owner: Orphan?,
    ) {
        val size = treeSize(dir, depth)
        if (owner != null) owner.bytes += size
        if (size <= 0L) return
        val path = dir.absolutePath
        run.temps.add(
            CleanItem(
                id = syntheticId(path),
                kind = CleanKind.TEMP,
                path = path,
                name = dir.name,
                relativePath = parentRel,
                sizeBytes = size,
                dateModifiedSec = a.lastModifiedTime().toMillis() / 1000L,
                isDir = true,
                info = "ตัวอย่างภาพที่ระบบสร้างใหม่ได้",
                recommended = true,
            )
        )
    }

    private fun handleFile(run: Run, file: File, a: BasicFileAttributes, parentRel: String, owner: Orphan?) {
        val size = a.size()
        if (owner != null) owner.bytes += size
        val name = file.name
        // Android 11+ system trash (".trashed-") and downloads still being written (".pending-"):
        // never offer them, moving them would break the system trash / the download.
        if (name.startsWith(".trashed-") || name.startsWith(".pending-")) return
        val ext = StorageWalker.extensionOf(name)
        val mtimeMs = a.lastModifiedTime().toMillis()
        when {
            ext == "apk" -> {
                if (size > 0L) run.apks.add(apkItem(file, parentRel, size, mtimeMs))
                return
            }
            ext in DOWNLOAD_EXTS || ext in TEMP_EXTS -> {
                if (size > 0L) {
                    val old = run.nowMs - mtimeMs > DAY_MS
                    val base = if (ext in DOWNLOAD_EXTS) "ดาวน์โหลดไม่ครบ" else "ไฟล์ชั่วคราว"
                    run.temps.add(
                        fileItem(
                            CleanKind.TEMP, file, parentRel, size, mtimeMs,
                            info = if (old) base else "$base · อาจกำลังดาวน์โหลด",
                            recommended = old,
                        )
                    )
                }
                return
            }
            ext == "log" && run.nowMs - mtimeMs > LOG_AGE_MS -> {
                if (size > 0L) {
                    run.temps.add(fileItem(CleanKind.TEMP, file, parentRel, size, mtimeMs, "ไฟล์บันทึก (log)", true))
                }
                return
            }
        }
        if (size >= LARGE_MIN_BYTES) {
            val q = run.large
            if (q.size < MAX_LARGE) {
                q.add(Large(file, parentRel, size, mtimeMs))
            } else {
                val smallest = q.peek()
                if (smallest != null && size > smallest.size) {
                    q.poll()
                    q.add(Large(file, parentRel, size, mtimeMs))
                }
            }
        }
    }

    /** Total size of regular files under [dir] (same walk rules, symlinks never followed). */
    private suspend fun treeSize(dir: File, depth: Int): Long {
        var total = 0L
        var n = 0
        val stack = ArrayList<Pair<File, Int>>()
        stack.add(dir to depth)
        while (stack.isNotEmpty()) {
            val (d, dd) = stack.removeAt(stack.size - 1)
            val kids = StorageWalker.listChildren(d) ?: continue
            for (child in kids) {
                n++
                if (n % StorageWalker.TICK_EVERY == 0) currentCoroutineContext().ensureActive()
                val a = attrs(child) ?: continue
                if (a.isSymbolicLink) continue
                if (a.isRegularFile) {
                    total += a.size()
                } else if (a.isDirectory) {
                    if (child.name == StorageWalker.TRASH_DIR_NAME) continue
                    if (dd + 1 > StorageWalker.MAX_DEPTH) continue
                    stack.add(child to (dd + 1))
                }
            }
        }
        return total
    }

    // =====================================================================================
    // classification helpers
    // =====================================================================================

    /** Leftover candidate for a depth-1 folder, or null. Size is filled in by the walk. */
    private fun topLevelOrphan(run: Run, dir: File, name: String): Orphan? {
        if (StorageWalker.isStandardTopDir(name)) return null
        if (name.equals(ownPackage, ignoreCase = true)) return null
        val lower = name.lowercase(Locale.ROOT)
        if (lower == "miui") return null
        val known = KNOWN_FOLDERS[lower]
        if (known != null) {
            if (known.isEmpty()) return null
            for (p in known) if (isInstalled(p, run.installed)) return null
            return Orphan(dir, "", name, known.first())
        }
        if (PACKAGE_RE.matches(name) && name.count { it == '.' } >= 2 &&
            !isInstalled(name, run.installed) && !isSystemLike(name)
        ) {
            return Orphan(dir, "", name, name)
        }
        return null
    }

    /** Packages that are often installed but hidden from package visibility: never call them leftovers. */
    private fun isSystemLike(pkg: String): Boolean {
        if (pkg == ownPackage) return true
        if (pkg.startsWith("android.") || pkg.startsWith("com.android.")) return true
        if (pkg.startsWith("com.google.android.gms") || pkg.startsWith("com.google.android.gsf")) return true
        return false
    }

    private fun isInstalled(pkg: String, installed: Set<String>): Boolean {
        if (pkg in installed) return true
        return installedInfo(pkg) != null
    }

    @Suppress("DEPRECATION")
    private fun installedInfo(pkg: String): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
        } else {
            pm.getPackageInfo(pkg, 0)
        }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    } catch (e: Exception) {
        null
    }

    @Suppress("DEPRECATION")
    private fun installedPackages(): Set<String> {
        val out = HashSet<String>()
        try {
            val pkgs = if (Build.VERSION.SDK_INT >= 33) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
            } else {
                    pm.getInstalledPackages(0)
            }
            for (p in pkgs) {
                val n = p.packageName
                if (!n.isNullOrEmpty()) out.add(n)
            }
        } catch (e: Exception) {
            // partial set is fine
        }
        try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val acts = if (Build.VERSION.SDK_INT >= 33) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                    pm.queryIntentActivities(intent, 0)
            }
            for (r in acts) {
                val n = r.activityInfo?.packageName
                if (!n.isNullOrEmpty()) out.add(n)
            }
        } catch (e: Exception) {
            // partial set is fine
        }
        out.add(ownPackage)
        return out
    }

    @Suppress("DEPRECATION")
    private fun versionOf(p: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) {
            p.longVersionCode
        } else {
            p.versionCode.toLong()
        }

    @Suppress("DEPRECATION")
    private fun archiveInfo(path: String): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0L))
        } else {
            pm.getPackageArchiveInfo(path, 0)
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    private fun apkItem(file: File, parentRel: String, size: Long, mtimeMs: Long): CleanItem {
        val info = archiveInfo(file.absolutePath)
        val pkg = info?.packageName
        if (info == null || pkg.isNullOrEmpty()) {
            return fileItem(CleanKind.APK, file, parentRel, size, mtimeMs, "ไฟล์ติดตั้งเสีย", false)
        }
        val installedPkg = installedInfo(pkg)
        val (text, rec) = when {
            installedPkg == null ->
                // not visible: may still be installed (package visibility), never recommended
                "ยังไม่ได้ติดตั้ง" to false
            versionOf(installedPkg) >= versionOf(info) -> "ติดตั้งแล้ว (รุ่นเดียวกันหรือใหม่กว่า)" to true
            else -> "ใหม่กว่ารุ่นที่ติดตั้ง" to false
        }
        return fileItem(CleanKind.APK, file, parentRel, size, mtimeMs, text, rec, pkg)
    }

    private fun fileItem(
        kind: CleanKind,
        file: File,
        parentRel: String,
        size: Long,
        mtimeMs: Long,
        info: String,
        recommended: Boolean,
        packageName: String? = null,
    ): CleanItem {
        val path = file.absolutePath
        return CleanItem(
            id = syntheticId(path),
            kind = kind,
            path = path,
            name = file.name,
            relativePath = parentRel,
            sizeBytes = size,
            dateModifiedSec = mtimeMs / 1000L,
            isDir = false,
            info = info,
            recommended = recommended,
            packageName = packageName,
        )
    }

    private fun buildItems(run: Run): List<CleanItem> {
        val orphanItems = ArrayList<CleanItem>()
        for (o in run.orphans) {
            if (o.bytes <= 0L) continue // empty folders belong to the empty-folder scanner
            val path = o.dir.absolutePath
            val mtime = try {
                o.dir.lastModified()
            } catch (e: Exception) {
                0L
            }
            orphanItems.add(
                CleanItem(
                    id = syntheticId(path),
                    kind = CleanKind.ORPHAN,
                    path = path,
                    name = o.dir.name,
                    relativePath = o.parentRel,
                    sizeBytes = o.bytes,
                    dateModifiedSec = mtime / 1000L,
                    isDir = true,
                    info = "ไม่พบแอปนี้ในเครื่อง · ${o.label}",
                    recommended = false,
                    packageName = o.packageName,
                )
            )
        }
        val largeItems = ArrayList<CleanItem>(run.large.size)
        for (l in run.large) {
            val folder = l.parentRel.trimEnd('/').ifEmpty { "/" }
            val date = try {
                run.dateFormat.format(Date(l.mtimeMs))
            } catch (e: Exception) {
                ""
            }
            largeItems.add(
                fileItem(
                    CleanKind.LARGE, l.file, l.parentRel, l.size, l.mtimeMs,
                    info = if (date.isEmpty()) folder else "$folder · $date",
                    recommended = false,
                )
            )
        }
        val out = ArrayList<CleanItem>()
        out.addAll(orphanItems.sortedByDescending { it.sizeBytes })
        out.addAll(run.apks.sortedByDescending { it.sizeBytes })
        out.addAll(run.temps.sortedByDescending { it.sizeBytes })
        out.addAll(largeItems.sortedByDescending { it.sizeBytes })
        return out
    }

    private fun appCacheBytes(): Long {
        var total = 0L
        for (d in CleanTools.cacheDirs(appContext)) total += CleanTools.sizeOf(d)
        return total
    }

    /** lstat-style attributes (symlinks not followed); null when unreadable. */
    private fun attrs(f: File): BasicFileAttributes? = try {
        Files.readAttributes(f.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val PROGRESS_MS = 100L
        const val DAY_MS = 86_400_000L
        const val LOG_AGE_MS = 7L * DAY_MS
        const val LARGE_MIN_BYTES = 50L * 1024L * 1024L
        const val MAX_LARGE = 50
        const val THUMBNAILS = ".thumbnails"

        val PACKAGE_RE = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
        val DOWNLOAD_EXTS = setOf("crdownload", "part", "partial", "download")
        val TEMP_EXTS = setOf("tmp", "temp")

        /** Lower-case top-level folder name -> packages that create it (empty = never report). */
        val KNOWN_FOLDERS: Map<String, List<String>> = mapOf(
            "telegram" to listOf("org.telegram.messenger", "org.telegram.plus", "org.thunderdog.challegram"),
            "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "viber" to listOf("com.viber.voip"),
            "kakaotalk" to listOf("com.kakao.talk"),
            "tencent" to listOf("com.tencent.mm", "com.tencent.mobileqq"),
            "snapseed" to listOf("com.niksoftware.snapseed"),
            "camscanner" to listOf("com.intsig.camscanner"),
            "shopee" to listOf("com.shopee.th"),
            "tiktok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
            "lazada" to listOf("com.lazada.android"),
            "miui" to emptyList(),
        )
    }
}

/** Helpers for this app's own cache. */
object CleanTools {

    /** cacheDir, codeCacheDir and externalCacheDir (when available). */
    fun cacheDirs(context: Context): List<File> {
        val out = ArrayList<File>(3)
        try {
            out.add(context.cacheDir)
        } catch (e: Exception) {
            // ignore
        }
        try {
            out.add(context.codeCacheDir)
        } catch (e: Exception) {
            // ignore
        }
        try {
            context.externalCacheDir?.let { out.add(it) }
        } catch (e: Exception) {
            // ignore
        }
        return out
    }

    /** Total size of regular files under [dir]; symlinks are not followed. Never throws. */
    fun sizeOf(dir: File): Long {
        var total = 0L
        try {
            val stack = ArrayList<File>()
            stack.add(dir)
            while (stack.isNotEmpty()) {
                val d = stack.removeAt(stack.size - 1)
                val kids = StorageWalker.listChildren(d) ?: continue
                for (k in kids) {
                    if (StorageWalker.isSymlink(k)) continue
                    if (k.isDirectory) stack.add(k) else total += k.length()
                }
            }
        } catch (e: Exception) {
            // partial total
        }
        return total
    }

    /**
     * Deletes the CONTENTS of cacheDir, codeCacheDir and externalCacheDir (the dirs themselves stay).
     * Returns the bytes freed. Never throws. Symlinks are removed, never followed.
     */
    fun clearAppCache(context: Context): Long {
        var freed = 0L
        for (d in cacheDirs(context)) {
            try {
                val kids = StorageWalker.listChildren(d) ?: continue
                for (k in kids) freed += deleteTree(k)
            } catch (e: Exception) {
                // keep going
            }
        }
        return freed
    }

    /** Deletes [top] (file, link or directory tree); returns bytes of the regular files deleted. */
    private fun deleteTree(top: File): Long {
        var freed = 0L
        try {
            if (StorageWalker.isSymlink(top) || !top.isDirectory) {
                val len = if (StorageWalker.isSymlink(top)) 0L else top.length()
                if (top.delete()) freed += len
                return freed
            }
            val dirs = ArrayList<File>() // pre-order
            val stack = ArrayList<File>()
            stack.add(top)
            while (stack.isNotEmpty()) {
                val d = stack.removeAt(stack.size - 1)
                dirs.add(d)
                val kids = StorageWalker.listChildren(d) ?: continue
                for (k in kids) {
                    try {
                        if (StorageWalker.isSymlink(k)) {
                            k.delete()
                        } else if (k.isDirectory) {
                            stack.add(k)
                        } else {
                            val len = k.length()
                            if (k.delete()) freed += len
                        }
                    } catch (e: Exception) {
                        // skip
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
        } catch (e: Exception) {
            // partial
        }
        return freed
    }
}

/** Same as [CleanTools.clearAppCache]. */
fun clearAppCache(context: Context): Long = CleanTools.clearAppCache(context)
