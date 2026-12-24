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
 * leftover app folders, APK files, temporary / cache files, empty folders, old downloads and the
 * largest files.
 *
 * Walk rules: start at the storage root; of root/Android only Android/media is entered (never
 * Android/data, Android/obb); symlinks are never followed (attributes are read with NOFOLLOW_LINKS);
 * ".MeCleanTrash" is skipped; dot-directories ARE entered (temp / thumbnail dirs are hidden);
 * depth <= [StorageWalker.MAX_DEPTH]; iterative. A failing entry is skipped; only
 * CancellationException escapes [scan].
 *
 * Installed apps: the manifest declares QUERY_ALL_PACKAGES (granted at install), so on every
 * Android version the full list is visible, including apps uninstalled with "keep data". Only
 * then ([Run.fullVisibility]) are leftover folders of missing apps pre-ticked.
 *
 * Every path is listed at most once: anything inside a pre-ticked leftover folder goes with that
 * folder and is not listed again (except in LARGE, which is never pre-ticked).
 */
class CleanScanner(context: Context) {

    private val appContext: Context = context.applicationContext
    private val pm: PackageManager = appContext.packageManager
    private val ownPackage: String = appContext.packageName

    /** Leftover-folder candidate; [bytes] / [newestMs] are filled in by the walk. */
    private class Orphan(
        val dir: File,
        val parentRel: String,
        val kind: CleanKind,
        val label: String,
        val packageName: String?,
        val recommended: Boolean,
    ) {
        var bytes = 0L
        var newestMs = 0L
        /** Photos, videos, music, documents, archives or chat backups inside: never pre-ticked. */
        var hasUserFiles = false
    }

    private class Large(
        val file: File,
        val parentRel: String,
        val size: Long,
        val mtimeMs: Long,
    )

    private class Frame(val dir: File, val depth: Int, val rel: String)

    private class EmptyCand(val dir: File, val parentRel: String, val mtimeMs: Long)

    /** Per-scan mutable state. */
    private class Run(
        val installed: Set<String>,
        val fullVisibility: Boolean,
        val rootPath: String,
        val nowMs: Long,
        val onProgress: (Int, Int) -> Unit,
    ) {
        val orphans = ArrayList<Orphan>()
        val apks = ArrayList<CleanItem>()
        val temps = ArrayList<CleanItem>()
        val olds = ArrayList<CleanItem>()
        val large = PriorityQueue<Large>(MAX_LARGE + 1, compareBy<Large> { it.size })
        /** Folders that may be empty (absolute path -> candidate). */
        val emptyCands = HashMap<String, EmptyCand>()
        /** Folders that hold something (a file, a skipped entry, an unreadable part). */
        val hasContent = HashSet<String>()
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

        /** [dirPath] and every folder above it (up to the root) are not empty. */
        fun markContent(dirPath: String) {
            var p = dirPath.trimEnd('/')
            while (p.length > rootPath.length && hasContent.add(p)) {
                val cut = p.lastIndexOf('/')
                if (cut <= 0) break
                p = p.substring(0, cut)
            }
        }
    }

    suspend fun scan(onProgress: (done: Int, total: Int) -> Unit): CleanResult = withContext(Dispatchers.IO) {
        ApkProbe.recover(appContext) // an APK that crashed the last scan is never parsed again
        val installed = installedPackages()
        val full = (Build.VERSION.SDK_INT < 30 || hasQueryAllPackages()) && installed.size >= MIN_VISIBLE_APPS
        val root = StorageWalker.root()
        val run = Run(installed, full, root?.absolutePath?.trimEnd('/') ?: "", System.currentTimeMillis(), onProgress)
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
                    run.markContent(dir.absolutePath) // partly scanned: never call it empty
                } catch (e: OutOfMemoryError) {
                    run.markContent(dir.absolutePath)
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
            reportWholeDir(run, dir, a, "", 1, null, "ตัวอย่างภาพที่ระบบสร้างใหม่ได้", checkUserFiles = false)
            return
        }
        if (name.equals(LOST_DIR, ignoreCase = true)) {
            reportWholeDir(run, dir, a, "", 1, null, "ชิ้นส่วนไฟล์ที่ระบบกู้มา", regenerable = false)
            return
        }
        val orphan = topLevelOrphan(run, dir, name)?.let { checkedForUserFiles(it, 1) }
        if (orphan != null) run.orphans.add(orphan)
        // plain "cache" / "temp" folders count as cache only in a folder that is clearly an app's
        val lower = name.lowercase(Locale.ROOT)
        val appArea = (PACKAGE_RE.matches(name) && name.count { it == '.' } >= 2) || lower in KNOWN_FOLDERS
        walk(run, dir, 1, rel, orphan, appArea, emptyOk = true)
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
                    reportWholeDir(run, child, a, mediaRel, 3, null, "ตัวอย่างภาพที่ระบบสร้างใหม่ได้", checkUserFiles = false)
                    continue
                }
                var orphan: Orphan? = null
                if (PACKAGE_RE.matches(name) && !isInstalled(name, run.installed) && !isSystemLike(name)) {
                    orphan = checkedForUserFiles(Orphan(child, mediaRel, CleanKind.ORPHAN, appLabel(name), name, run.fullVisibility), 3)
                    run.orphans.add(orphan)
                }
                // empty folders are never looked for under Android/ (apps expect their own folders)
                walk(run, child, 3, "$mediaRel$name/", orphan, appArea = true, emptyOk = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // skip entry
            } catch (e: OutOfMemoryError) {
                // skip entry
            }
        }
    }

    /**
     * Iterative walk of the subtree under [start] (already accepted, at [startDepth], own rel
     * [startRel]). [appArea]: the subtree clearly belongs to an app (Android/media/<pkg>, a folder
     * named like a package or a known app folder), so plain "cache" / "temp" folders in it are cache;
     * elsewhere only dot-named ones (".cache", ".tmp") are. [emptyOk]: look for empty folders here.
     */
    private suspend fun walk(
        run: Run,
        start: File,
        startDepth: Int,
        startRel: String,
        owner: Orphan?,
        appArea: Boolean,
        emptyOk: Boolean,
    ) {
        val absorbed = owner?.recommended == true // everything inside goes with the folder
        val stack = ArrayList<Frame>()
        stack.add(Frame(start, startDepth, startRel))
        while (stack.isNotEmpty()) {
            val f = stack.removeAt(stack.size - 1)
            val dirPath = f.dir.absolutePath
            val kids = StorageWalker.listChildren(f.dir)
            if (kids == null) {
                run.markContent(dirPath)
                continue
            }
            if (emptyOk && !StorageWalker.isProtectedFolder(f.rel)) {
                val parentRel = f.rel.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                val mtime = try {
                    f.dir.lastModified()
                } catch (e: Exception) {
                    run.nowMs
                }
                run.emptyCands[dirPath] = EmptyCand(f.dir, parentRel, mtime)
            }
            for (child in kids) {
                tick(run)
                try {
                    val a = attrs(child)
                    if (a == null || a.isSymbolicLink || a.isOther) {
                        run.markContent(dirPath)
                        continue
                    }
                    if (a.isRegularFile) {
                        run.markContent(dirPath)
                        handleFile(run, child, a, f.rel, owner)
                        continue
                    }
                    if (!a.isDirectory) {
                        run.markContent(dirPath)
                        continue
                    }
                    val name = child.name
                    val depth = f.depth + 1
                    if (name == StorageWalker.TRASH_DIR_NAME || depth > StorageWalker.MAX_DEPTH) {
                        run.markContent(dirPath)
                        continue
                    }
                    if (name.equals(THUMBNAILS, ignoreCase = true)) {
                        run.markContent(dirPath)
                        reportWholeDir(run, child, a, f.rel, depth, owner, "ตัวอย่างภาพที่ระบบสร้างใหม่ได้", checkUserFiles = false)
                        continue
                    }
                    val lower = name.lowercase(Locale.ROOT)
                    if (lower in CACHE_DIR_NAMES && (name.startsWith(".") || appArea)) {
                        run.markContent(dirPath)
                        reportWholeDir(run, child, a, f.rel, depth, owner, "แคชที่แอปสร้างใหม่ได้")
                        continue
                    }
                    stack.add(Frame(child, depth, f.rel + name + "/"))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    run.markContent(dirPath)
                } catch (e: OutOfMemoryError) {
                    run.markContent(dirPath)
                }
            }
            if (absorbed) run.emptyCands.remove(dirPath)
        }
    }

    /** A folder reported whole (size of its contents) and never looked into for other kinds. */
    private suspend fun reportWholeDir(
        run: Run,
        dir: File,
        a: BasicFileAttributes,
        parentRel: String,
        depth: Int,
        owner: Orphan?,
        info: String,
        regenerable: Boolean = true,
        checkUserFiles: Boolean = true,
    ) {
        val (size, user) = treeScan(dir, depth)
        // a "cache" folder holding photos / documents (e.g. a hidden vault) is never deleted for
        // good: it still goes to the trash (30 days) like everything else
        val hasUser = checkUserFiles && user
        if (owner != null) {
            owner.bytes += size
            val m = a.lastModifiedTime().toMillis()
            if (size > 0L && m > owner.newestMs) owner.newestMs = m
            if (owner.recommended) return // goes with the leftover folder
        }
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
                info = if (hasUser) "$info · มีรูป/เอกสารข้างใน เข้าถังขยะ" else info,
                recommended = true,
                regenerable = regenerable && !hasUser,
            )
        )
    }

    private fun handleFile(run: Run, file: File, a: BasicFileAttributes, parentRel: String, owner: Orphan?) {
        val size = a.size()
        val mtimeMs = a.lastModifiedTime().toMillis()
        val name = file.name
        val ext = StorageWalker.extensionOf(name)
        if (owner != null) {
            owner.bytes += size
            if (mtimeMs > owner.newestMs) owner.newestMs = mtimeMs
            if (ext in USER_EXTS || ext.startsWith("crypt")) owner.hasUserFiles = true
        }
        // Android 11+ system trash (".trashed-") and downloads still being written (".pending-"):
        // never offer them, moving them would break the system trash / the download.
        if (name.startsWith(".trashed-") || name.startsWith(".pending-")) return
        val absorbed = owner?.recommended == true
        val age = run.nowMs - mtimeMs
        when {
            ext == "apk" -> {
                if (size > 0L && !absorbed) run.apks.add(apkItem(run, file, parentRel, size, mtimeMs))
                return
            }
            ext in DOWNLOAD_EXTS || ext in TEMP_EXTS -> {
                if (size > 0L && !absorbed) {
                    val old = age > DAY_MS
                    val base = if (ext in DOWNLOAD_EXTS) "ดาวน์โหลดไม่ครบ" else "ไฟล์ชั่วคราว"
                    run.temps.add(
                        fileItem(
                            CleanKind.TEMP, file, parentRel, size, mtimeMs,
                            info = if (old) base else "$base · อาจกำลังดาวน์โหลด",
                            recommended = old,
                        ).copy(regenerable = old && ext in DOWNLOAD_EXTS)
                    )
                }
                return
            }
            ext == "log" && age > LOG_AGE_MS -> {
                if (size > 0L && !absorbed) {
                    run.temps.add(fileItem(CleanKind.TEMP, file, parentRel, size, mtimeMs, "ไฟล์บันทึก (log)", true))
                }
                return
            }
            ext in BACKUP_EXTS && age > BACKUP_AGE_MS -> {
                if (size > 0L && !absorbed) {
                    run.olds.add(fileItem(CleanKind.OLD, file, parentRel, size, mtimeMs, "ไฟล์สำรองเก่า · ${dateText(run, mtimeMs)}", false))
                }
                return
            }
            !absorbed && size >= OLD_DOWNLOAD_MIN_BYTES && age > OLD_DOWNLOAD_AGE_MS && isDownloadRel(parentRel) -> {
                run.olds.add(fileItem(CleanKind.OLD, file, parentRel, size, mtimeMs, "ดาวน์โหลดเมื่อ ${dateText(run, mtimeMs)}", false))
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

    private fun isDownloadRel(parentRel: String): Boolean {
        val top = parentRel.substringBefore('/').lowercase(Locale.ROOT)
        return top == "download" || top == "downloads"
    }

    private fun dateText(run: Run, ms: Long): String = try {
        run.dateFormat.format(Date(ms))
    } catch (e: Exception) {
        ""
    }

    /** Total size of regular files under [dir] (same walk rules, symlinks never followed). */
    private suspend fun treeSize(dir: File, depth: Int): Long = treeScan(dir, depth).first

    /** (size, holds personal files: photos / videos / documents / archives ...). */
    private suspend fun treeScan(dir: File, depth: Int): Pair<Long, Boolean> {
        var user = false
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
                    if (!user) {
                        val e = StorageWalker.extensionOf(child.name)
                        if (e in USER_EXTS || e.startsWith("crypt")) user = true
                    }
                } else if (a.isDirectory) {
                    if (child.name == StorageWalker.TRASH_DIR_NAME) continue
                    if (dd + 1 > StorageWalker.MAX_DEPTH) continue
                    stack.add(child to (dd + 1))
                }
            }
        }
        return total to user
    }

    // =====================================================================================
    // classification helpers
    // =====================================================================================

    /** Leftover candidate for a depth-1 folder, or null. Size is filled in by the walk. */
    private fun topLevelOrphan(run: Run, dir: File, name: String): Orphan? {
        if (StorageWalker.isStandardTopDir(name)) return null
        if (name.equals(ownPackage, ignoreCase = true)) return null
        val lower = name.lowercase(Locale.ROOT)
        if (lower in NEVER_REPORT) return null
        val known = KNOWN_FOLDERS[lower]
        if (known != null) {
            for (p in known) if (isInstalled(p, run.installed)) return null
            return Orphan(dir, "", CleanKind.ORPHAN, appLabel(known.first()), known.first(), run.fullVisibility)
        }
        if (PACKAGE_RE.matches(name) && name.count { it == '.' } >= 2) {
            if (isInstalled(name, run.installed) || isSystemLike(name)) return null
            return Orphan(dir, "", CleanKind.ORPHAN, appLabel(name), name, run.fullVisibility)
        }
        // some other folder: maybe left by an app, maybe the user's own. Listed (never pre-ticked)
        // only when nothing inside changed for months, see buildItems.
        return Orphan(dir, "", CleanKind.UNKNOWN, name, null, recommended = false)
    }

    /**
     * Looks through the WHOLE leftover folder first (cache sub-folders too). With anything personal
     * inside it is not pre-ticked, and then its caches / installers are listed on their own.
     */
    private suspend fun checkedForUserFiles(o: Orphan, depth: Int): Orphan {
        if (!o.recommended || !treeScan(o.dir, depth).second) return o
        return Orphan(o.dir, o.parentRel, o.kind, o.label, o.packageName, recommended = false).also { it.hasUserFiles = true }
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

    private fun appLabel(pkg: String): String = APP_NAMES[pkg] ?: pkg

    private fun hasQueryAllPackages(): Boolean = try {
        appContext.checkSelfPermission(android.Manifest.permission.QUERY_ALL_PACKAGES) ==
            PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    @Suppress("DEPRECATION")
    private fun installedInfo(pkg: String): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(PKG_FLAGS.toLong()))
        } else {
            pm.getPackageInfo(pkg, PKG_FLAGS)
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
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PKG_FLAGS.toLong()))
            } else {
                pm.getInstalledPackages(PKG_FLAGS)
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

    private fun apkItem(run: Run, file: File, parentRel: String, size: Long, mtimeMs: Long): CleanItem {
        val path = file.absolutePath
        // Parsing an APK runs native code; a broken / half-written file can kill the whole app.
        // Skip files still being written and files that crashed a previous scan (ApkProbe).
        if (run.nowMs - mtimeMs < APK_SETTLE_MS || ApkProbe.isBad(appContext, path)) {
            return fileItem(CleanKind.APK, file, parentRel, size, mtimeMs, "ไฟล์ติดตั้ง (อ่านข้อมูลไม่ได้)", false)
        }
        ApkProbe.begin(appContext, path)
        val info = try {
            archiveInfo(path)
        } finally {
            ApkProbe.end(appContext)
        }
        val pkg = info?.packageName
        if (info == null || pkg.isNullOrEmpty()) {
            return fileItem(CleanKind.APK, file, parentRel, size, mtimeMs, "ไฟล์ติดตั้งเสีย", false)
        }
        // an app removed with "keep data" is not installed: its APK may be the only copy
        val installedPkg = installedInfo(pkg)?.takeIf {
            val ai = it.applicationInfo
            ai != null && (ai.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED) != 0
        }
        val (text, rec) = when {
            installedPkg == null -> "ยังไม่ได้ติดตั้ง" to false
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
        val takenDirs = ArrayList<String>() // pre-ticked leftover folders: nothing inside is listed again
        for (o in run.orphans) {
            if (o.bytes <= 0L) continue // empty: reported as an empty folder instead
            if (o.kind == CleanKind.UNKNOWN && (o.newestMs <= 0L || run.nowMs - o.newestMs < UNKNOWN_IDLE_MS)) continue
            val path = o.dir.absolutePath
            val mtime = try {
                o.dir.lastModified()
            } catch (e: Exception) {
                0L
            }
            // pre-ticked only when the app list is complete AND nothing personal is inside
            val rec = o.recommended && !o.hasUserFiles
            val info = when {
                o.kind == CleanKind.UNKNOWN -> "ไม่มีอะไรเปลี่ยนตั้งแต่ ${dateText(run, o.newestMs)} · ตรวจก่อนลบ"
                !run.fullVisibility -> "อาจไม่มีแอป ${o.label} ในเครื่องแล้ว · ตรวจก่อนลบ"
                o.hasUserFiles -> "${if (o.label != o.packageName) o.label else "แอปนี้"} ถูกลบไปแล้ว · มีรูป/วิดีโอ/เอกสารข้างใน ตรวจก่อนลบ"
                o.label != o.packageName -> "${o.label} ถูกลบไปแล้ว"
                else -> "ไม่พบแอปนี้ในเครื่องแล้ว"
            }
            if (o.recommended) takenDirs.add(path.trimEnd('/') + "/")
            orphanItems.add(
                CleanItem(
                    id = syntheticId(path),
                    kind = o.kind,
                    path = path,
                    name = o.dir.name,
                    relativePath = o.parentRel,
                    sizeBytes = o.bytes,
                    dateModifiedSec = mtime / 1000L,
                    isDir = true,
                    info = info,
                    recommended = rec,
                    packageName = o.packageName,
                )
            )
        }
        // empty folders: only the topmost one of an empty subtree, untouched for a day
        val emptyItems = ArrayList<CleanItem>()
        // a folder is listed when its whole subtree is empty, it is old enough and not inside a
        // pre-ticked leftover folder; then its empty sub-folders are not listed again
        // folders above an empty folder touched within a day must wait too
        val youngAbove = HashSet<String>()
        for ((path, c) in run.emptyCands) {
            if (run.nowMs - c.mtimeMs >= DAY_MS) continue
            var p = path.substringBeforeLast('/', "")
            while (p.length > run.rootPath.length && youngAbove.add(p)) p = p.substringBeforeLast('/', "")
        }
        fun eligible(path: String): Boolean {
            val c = run.emptyCands[path] ?: return false
            if (path in run.hasContent) return false
            if (run.nowMs - c.mtimeMs < DAY_MS) return false
            if (path in youngAbove) return false
            if (takenDirs.any { path.startsWith(it) }) return false
            return true
        }
        for ((path, c) in run.emptyCands) {
            if (!eligible(path)) continue
            var parent = path.substringBeforeLast('/', "")
            var covered = false
            while (parent.length > run.rootPath.length) {
                if (eligible(parent)) {
                    covered = true
                    break
                }
                parent = parent.substringBeforeLast('/', "")
            }
            if (covered) continue
            emptyItems.add(
                CleanItem(
                    id = syntheticId(path),
                    kind = CleanKind.EMPTY,
                    path = path,
                    name = c.dir.name,
                    relativePath = c.parentRel,
                    sizeBytes = 0L,
                    dateModifiedSec = c.mtimeMs / 1000L,
                    isDir = true,
                    info = c.parentRel.trimEnd('/').ifEmpty { "/" },
                    recommended = true,
                    regenerable = true,
                )
            )
        }
        val largeItems = ArrayList<CleanItem>(run.large.size)
        for (l in run.large) {
            val folder = l.parentRel.trimEnd('/').ifEmpty { "/" }
            val date = dateText(run, l.mtimeMs)
            largeItems.add(
                fileItem(
                    CleanKind.LARGE, l.file, l.parentRel, l.size, l.mtimeMs,
                    info = if (date.isEmpty()) folder else "$folder · $date",
                    recommended = false,
                )
            )
        }
        val out = ArrayList<CleanItem>()
        out.addAll(orphanItems.filter { it.kind == CleanKind.ORPHAN }.sortedByDescending { it.sizeBytes })
        out.addAll(orphanItems.filter { it.kind == CleanKind.UNKNOWN }.sortedByDescending { it.sizeBytes })
        out.addAll(run.apks.sortedByDescending { it.sizeBytes })
        out.addAll(run.temps.sortedByDescending { it.sizeBytes })
        out.addAll(emptyItems.sortedBy { it.path.lowercase(Locale.ROOT) }.take(MAX_EMPTY))
        out.addAll(run.olds.sortedByDescending { it.sizeBytes }.take(MAX_OLD))
        out.addAll(largeItems.sortedByDescending { it.sizeBytes })
        // one row per path (a list with a repeated id would crash the screen)
        val seen = HashSet<Long>()
        return out.filter { seen.add(it.id) }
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
        const val BACKUP_AGE_MS = 30L * DAY_MS
        const val OLD_DOWNLOAD_AGE_MS = 90L * DAY_MS
        const val OLD_DOWNLOAD_MIN_BYTES = 1L * 1024L * 1024L
        const val UNKNOWN_IDLE_MS = 180L * DAY_MS
        const val APK_SETTLE_MS = 60_000L
        const val LARGE_MIN_BYTES = 50L * 1024L * 1024L
        const val MAX_LARGE = 50
        const val MAX_EMPTY = 500
        const val MAX_OLD = 200
        /** Fewer visible apps than this means the list is cut down: never pre-tick leftovers. */
        const val MIN_VISIBLE_APPS = 15
        /** MATCH_DISABLED_COMPONENTS | MATCH_UNINSTALLED_PACKAGES (apps removed with "keep data"). */
        const val PKG_FLAGS = 0x00000200 or 0x00002000
        const val THUMBNAILS = ".thumbnails"
        const val LOST_DIR = "LOST.DIR"

        val PACKAGE_RE = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
        val DOWNLOAD_EXTS = setOf("crdownload", "part", "partial", "download")
        val TEMP_EXTS = setOf("tmp", "temp")
        val BACKUP_EXTS = setOf("bak", "old")
        /** Personal content: a leftover folder holding any of these is never pre-ticked. */
        val USER_EXTS = setOf(
            "jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "bmp", "dng", "raw",
            "mp4", "mkv", "mov", "3gp", "avi", "webm", "m4v",
            "mp3", "m4a", "aac", "opus", "ogg", "wav", "flac", "amr",
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "odt", "epub",
            "zip", "rar", "7z", "db", "vcf", "json", "xml", "key", "kdbx",
        )
        val CACHE_DIR_NAMES = setOf(".cache", "cache", ".caches", "caches", ".tmp", "tmp", ".temp", "temp")

        /** Top-level folders that belong to the system / phone maker: never listed. */
        val NEVER_REPORT = setOf("miui", "bluetooth", "lost.dir", ".thumbnails", "android")

        /** Lower-case top-level folder name -> packages that create it. */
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
            "line" to listOf("jp.naver.line.android"),
            "ucdownloads" to listOf("com.UCMobile.intl", "com.uc.browser.en"),
            "xender" to listOf("cn.xender"),
            "shareit" to listOf("com.lenovo.anyshare.gps"),
            "capcut" to listOf("com.lemon.lvoverseas"),
            "zalo" to listOf("com.zing.zalo"),
            "snapchat" to listOf("com.snapchat.android"),
        )

        /** Friendly names for leftover folders. */
        val APP_NAMES: Map<String, String> = mapOf(
            "org.telegram.messenger" to "Telegram",
            "com.whatsapp" to "WhatsApp",
            "com.viber.voip" to "Viber",
            "com.kakao.talk" to "KakaoTalk",
            "com.tencent.mm" to "WeChat",
            "com.niksoftware.snapseed" to "Snapseed",
            "com.intsig.camscanner" to "CamScanner",
            "com.shopee.th" to "Shopee",
            "com.zhiliaoapp.musically" to "TikTok",
            "com.ss.android.ugc.trill" to "TikTok",
            "com.lazada.android" to "Lazada",
            "jp.naver.line.android" to "LINE",
            "com.UCMobile.intl" to "UC Browser",
            "cn.xender" to "Xender",
            "com.lenovo.anyshare.gps" to "SHAREit",
            "com.lemon.lvoverseas" to "CapCut",
            "com.zing.zalo" to "Zalo",
            "com.snapchat.android" to "Snapchat",
            "com.facebook.katana" to "Facebook",
            "com.facebook.orca" to "Messenger",
            "com.instagram.android" to "Instagram",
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

    /** True when any regular file (or link / unreadable part) lies anywhere under [dir]. Never throws. */
    fun hasAnyFile(dir: File): Boolean {
        try {
            val stack = ArrayList<File>()
            stack.add(dir)
            var n = 0
            while (stack.isNotEmpty()) {
                val d = stack.removeAt(stack.size - 1)
                val kids = StorageWalker.listChildren(d) ?: return true
                for (k in kids) {
                    if (++n > 200_000) return true
                    if (StorageWalker.isSymlink(k)) return true
                    if (k.isDirectory) stack.add(k) else return true
                }
            }
            return false
        } catch (e: Exception) {
            return true
        }
    }

    /** Largest files under [dir] (path relative to [dir], size), largest first. Never throws. */
    fun largestInside(dir: File, limit: Int = 30): List<Pair<String, Long>> {
        val out = java.util.PriorityQueue<Pair<String, Long>>(limit + 1, compareBy { it.second })
        try {
            val base = dir.absolutePath.trimEnd('/') + "/"
            val stack = ArrayList<File>()
            stack.add(dir)
            var n = 0
            while (stack.isNotEmpty()) {
                val d = stack.removeAt(stack.size - 1)
                val kids = StorageWalker.listChildren(d) ?: continue
                for (k in kids) {
                    if (++n > 200_000) break
                    if (StorageWalker.isSymlink(k)) continue
                    if (k.isDirectory) {
                        stack.add(k)
                    } else {
                        val e = k.absolutePath.removePrefix(base) to k.length()
                        out.add(e)
                        if (out.size > limit) out.poll()
                    }
                }
            }
        } catch (e: Exception) {
            // partial list
        }
        return out.sortedByDescending { it.second }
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

    /**
     * Deletes a regenerable cleaning item for good (cache / temp / log / empty folder). Only paths
     * strictly under the storage root, reached without symlinks, never a protected folder or the
     * trash. An "empty" folder that got files since the scan is left alone. Returns the bytes
     * freed (the path may still exist after a partial delete), or -1 when it was refused.
     */
    fun deleteRegenerable(item: CleanItem): Long {
        try {
            val root = StorageWalker.root() ?: return -1L
            val rootCanon = StorageWalker.canonical(root) ?: return -1L
            val f = File(item.path)
            if (StorageWalker.isSymlink(f) || !f.exists()) return -1L
            val canon = StorageWalker.canonical(f) ?: return -1L
            if (!canon.startsWith("$rootCanon/")) return -1L
            val rel = canon.removePrefix("$rootCanon/")
            val segs = rel.split('/')
            if (segs.any { it.isEmpty() || it == "." || it == ".." }) return -1L
            if (segs[0] == StorageWalker.TRASH_DIR_NAME) return -1L
            if (segs[0].equals("Android", ignoreCase = true) &&
                (segs.size < 3 || !segs[1].equals("media", ignoreCase = true))
            ) return -1L
            if (item.isDir && !segs[0].equals("Android", ignoreCase = true) && StorageWalker.isProtectedFolder(rel)) return -1L
            if (item.kind == CleanKind.EMPTY && hasAnyFile(f)) return -1L
            if (!item.isDir && !f.isFile) return -1L
            // partial deletes return what was freed; the caller sees the path still exists
            return deleteTree(f)
        } catch (e: Exception) {
            return -1L
        }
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
