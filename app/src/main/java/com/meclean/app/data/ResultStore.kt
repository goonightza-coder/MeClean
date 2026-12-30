package com.meclean.app.data

import android.content.ContentResolver
import android.content.Context
import android.provider.MediaStore
import com.meclean.app.model.Category
import com.meclean.app.model.DuplicateGroup
import com.meclean.app.model.GroupItem
import com.meclean.app.model.MatchKind
import com.meclean.app.model.MediaImage
import com.meclean.app.model.ScanResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Keeps the last scan result on disk (JSON in app-private storage) so closing the app does not
 * lose it. Writes go to a temp file first, then rename, so a crash never leaves half a file.
 */
class ResultStore(private val context: Context) {
    private val file = File(context.filesDir, "last_result.json")
    private val lock = Any()

    fun save(r: ScanResult?) {
        synchronized(lock) {
            try {
                if (r == null) {
                    file.delete()
                    return
                }
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(toJson(r).toString())
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            } catch (e: Exception) {
                // a lost cache is not fatal: the user can scan again
            } catch (e: OutOfMemoryError) {
            }
        }
    }

    fun load(): ScanResult? = synchronized(lock) {
        try {
            if (!file.exists()) null else fromJson(JSONObject(file.readText()))
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    fun sizeBytes(): Long = if (file.exists()) file.length() else 0L

    /**
     * Drops members that no longer exist (deleted in another app since the scan) and groups that
     * became meaningless. Runs off the main thread.
     */
    fun dropMissing(r: ScanResult): ScanResult {
        // without (full) access MediaStore shows nothing: "not found" would then wipe the results
        val canSee = com.meclean.app.ui.Permissions.mediaGranted(context) && com.meclean.app.ui.Permissions.videoGranted(context)
        val filesOk = com.meclean.app.ui.Permissions.filesGranted(context)
        val media = r.groups.flatMap { it.items }
            .filter { it.image.category == Category.IMAGE || it.image.category == Category.VIDEO }
            .map { it.image.id }
        val alive = if (canSee) existingMediaIds(context.contentResolver, media) else media.toHashSet()
        val gone = HashSet<Long>()
        for (g in r.groups) for (it in g.items) {
            val img = it.image
            val exists = when (img.category) {
                Category.IMAGE, Category.VIDEO -> img.id in alive
                Category.FILE -> !filesOk || img.path?.let { File(it).isFile } ?: false
                Category.FOLDER -> !filesOk || img.path?.let { File(it).isDirectory } ?: false
            }
            if (!exists) gone.add(img.id)
        }
        return if (gone.isEmpty()) r else r.copy(groups = pruneGroups(r.groups, gone))
    }

    companion object {
        /**
         * Which of [ids] still are photos / videos the user can see. Files moved into MeClean's own
         * trash keep their MediaStore id, so their path is checked as well. A failing query calls
         * its ids [onError] (true = "assume they exist").
         */
        fun existingMediaIds(resolver: ContentResolver, ids: List<Long>, onError: Boolean = true): Set<Long> {
            val out = HashSet<Long>()
            if (ids.isEmpty()) return out
            val uri = MediaStore.Files.getContentUri("external")
            @Suppress("DEPRECATION")
            val cols = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA)
            for (chunk in ids.distinct().chunked(400)) {
                val sel = MediaStore.Files.FileColumns._ID + " IN (" + chunk.joinToString(",") + ")"
                try {
                    val c = resolver.query(uri, cols, sel, null, null)
                    if (c == null) {
                        if (onError) out.addAll(chunk)
                        continue
                    }
                    c.use {
                        while (it.moveToNext()) {
                            val path = if (it.isNull(1)) "" else it.getString(1) ?: ""
                            // Android 10 and older: rows of files just moved away are removed only later
                            val there = android.os.Build.VERSION.SDK_INT >= 30 || path.isEmpty() || File(path).exists()
                            if (there && !path.contains("/.MeCleanTrash/")) out.add(it.getLong(0))
                        }
                    }
                } catch (e: Exception) {
                    if (onError) out.addAll(chunk)
                }
            }
            return out
        }

        /** Removes [ids] from the groups and tidies them (same rules as after a deletion). */
        fun pruneGroups(groups: List<DuplicateGroup>, ids: Set<Long>): List<DuplicateGroup> {
            val out = ArrayList<DuplicateGroup>(groups.size)
            for (g in groups) {
                val remaining = g.items.filter { it.image.id !in ids }
                if (remaining.isEmpty()) continue
                val single = g.kind == MatchKind.BLURRY || g.kind == MatchKind.EMPTY || g.kind == MatchKind.HIDDEN_ONLY
                if (!single && remaining.size < 2) continue
                // the others were only compared with the one that is gone, not with each other
                if (g.kind == MatchKind.EDITED && remaining.none { it.recommendedKeep }) continue
                val fixed = if (!single && remaining.none { it.recommendedKeep }) {
                    remaining.mapIndexed { i, item -> item.copy(recommendedKeep = i == 0) }
                } else remaining
                out.add(g.copy(items = fixed))
            }
            return out
        }

        private fun toJson(r: ScanResult): JSONObject {
            val groups = JSONArray()
            for (g in r.groups) {
                val items = JSONArray()
                for (it in g.items) {
                    val m = it.image
                    val o = JSONObject()
                        .put("id", m.id).put("uri", m.uri).put("n", m.displayName).put("b", m.bucket)
                        .put("s", m.sizeBytes).put("w", m.width).put("h", m.height)
                        .put("dt", m.dateTakenMs).put("dm", m.dateModifiedSec).put("mi", m.mime)
                        .put("c", m.category.name).put("du", m.durationMs)
                        .put("k", it.recommendedKeep).put("sh", it.sharpness.toDouble())
                    if (m.relativePath != null) o.put("rp", m.relativePath)
                    if (m.path != null) o.put("p", m.path)
                    if (m.hiddenFiles.isNotEmpty()) o.put("hf", JSONArray(m.hiddenFiles))
                    items.put(o)
                }
                groups.put(
                    JSONObject().put("id", g.id).put("kind", g.kind.name).put("sim", g.similarityPercent)
                        .put("cat", g.category.name).put("items", items)
                )
            }
            return JSONObject()
                .put("v", 1)
                .put("total", r.totalImages).put("bytes", r.totalBytes).put("at", r.finishedAtMs)
                .put("cats", JSONArray(r.categories.map { it.name }))
                .put("groups", groups)
        }

        private fun fromJson(o: JSONObject): ScanResult {
            val cats = HashSet<Category>()
            o.optJSONArray("cats")?.let { a -> for (i in 0 until a.length()) cat(a.optString(i))?.let { cats.add(it) } }
            val ga = o.getJSONArray("groups")
            val groups = ArrayList<DuplicateGroup>(ga.length())
            for (i in 0 until ga.length()) {
                val g = ga.getJSONObject(i)
                val kind = MatchKind.values().firstOrNull { it.name == g.optString("kind") } ?: continue
                val category = cat(g.optString("cat")) ?: Category.IMAGE
                val ia = g.getJSONArray("items")
                val items = ArrayList<GroupItem>(ia.length())
                for (j in 0 until ia.length()) {
                    val m = ia.getJSONObject(j)
                    val hf = ArrayList<String>()
                    m.optJSONArray("hf")?.let { a -> for (k in 0 until a.length()) hf.add(a.optString(k)) }
                    items.add(
                        GroupItem(
                            image = MediaImage(
                                id = m.getLong("id"),
                                uri = m.getString("uri"),
                                displayName = m.optString("n"),
                                bucket = m.optString("b"),
                                relativePath = if (m.has("rp")) m.optString("rp") else null,
                                sizeBytes = m.optLong("s"),
                                width = m.optInt("w"),
                                height = m.optInt("h"),
                                dateTakenMs = m.optLong("dt"),
                                dateModifiedSec = m.optLong("dm"),
                                mime = m.optString("mi"),
                                category = cat(m.optString("c")) ?: category,
                                durationMs = m.optLong("du"),
                                path = if (m.has("p")) m.optString("p") else null,
                                hiddenFiles = hf,
                            ),
                            recommendedKeep = m.optBoolean("k"),
                            sharpness = m.optDouble("sh", 0.0).toFloat(),
                        )
                    )
                }
                if (items.isNotEmpty()) {
                    groups.add(DuplicateGroup(g.getLong("id"), kind, g.optInt("sim", 100), items, category))
                }
            }
            return ScanResult(
                groups = groups,
                totalImages = o.optInt("total"),
                totalBytes = o.optLong("bytes"),
                finishedAtMs = o.optLong("at"),
                categories = if (cats.isEmpty()) setOf(Category.IMAGE) else cats,
            )
        }

        private fun cat(name: String?): Category? = Category.values().firstOrNull { it.name == name }
    }
}

/**
 * Groups the user marked "not a duplicate". A new group is hidden when all its members belong to
 * one remembered set; if a new photo joins, the group shows again.
 * Also remembers blurry / dark photos the user chose to keep ("เก็บไว้"): those single photos are
 * not reported as blurry again. Kept separately so a "not a duplicate" pair never hides blur.
 */
class IgnoreStore(context: Context) {
    private val file = File(context.filesDir, "not_duplicates.json")
    private val keptFile = File(context.filesDir, "kept_blurry.json")
    private val lock = Any()
    private var sets: MutableList<Set<String>>? = null
    private var kept: MutableSet<String>? = null

    private fun loaded(): MutableList<Set<String>> {
        sets?.let { return it }
        val list = ArrayList<Set<String>>()
        try {
            if (file.exists()) {
                val a = JSONArray(file.readText())
                for (i in 0 until a.length()) {
                    val s = a.getJSONArray(i)
                    list.add((0 until s.length()).map { s.getString(it) }.toSet())
                }
            }
        } catch (e: Exception) {
        }
        sets = list
        return list
    }

    private fun keptLoaded(): MutableSet<String> {
        kept?.let { return it }
        val set = HashSet<String>()
        try {
            if (keptFile.exists()) {
                val a = JSONArray(keptFile.readText())
                for (i in 0 until a.length()) set.add(a.getString(i))
            }
        } catch (e: Exception) {
        }
        kept = set
        return set
    }

    private fun write(target: File, text: String) {
        try {
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.delete(); tmp.renameTo(target)
            }
        } catch (e: Exception) {
        }
    }

    private fun persist(list: List<Set<String>>) {
        val a = JSONArray()
        for (s in list) a.put(JSONArray(s.toList()))
        write(file, a.toString())
    }

    fun add(group: DuplicateGroup) = synchronized(lock) {
        if (group.kind == MatchKind.BLURRY) {
            val k = keptLoaded()
            group.items.forEach { k.add(it.image.uri) }
            write(keptFile, JSONArray(k.toList()).toString())
        } else {
            val list = loaded()
            list.add(group.items.map { it.image.uri }.toSet())
            persist(list)
        }
    }

    fun count(): Int = synchronized(lock) { loaded().size }

    fun keptCount(): Int = synchronized(lock) { keptLoaded().size }

    fun clear() = synchronized(lock) {
        sets = ArrayList()
        file.delete()
    }

    fun clearKept() = synchronized(lock) {
        kept = HashSet()
        keptFile.delete()
    }

    /** Groups not covered by a remembered "not a duplicate" set or a kept blurry photo. */
    fun filter(groups: List<DuplicateGroup>): List<DuplicateGroup> = synchronized(lock) {
        val list = loaded()
        val k = keptLoaded()
        if (list.isEmpty() && k.isEmpty()) return groups
        val byUri = HashMap<String, MutableList<Int>>()
        list.forEachIndexed { i, s -> for (u in s) byUri.getOrPut(u) { ArrayList() }.add(i) }
        groups.filter { g ->
            if (g.kind == MatchKind.BLURRY) return@filter g.items.any { it.image.uri !in k }
            if (g.items.size < 2) return@filter true
            val uris = g.items.map { it.image.uri }
            val candidates = byUri[uris.first()] ?: return@filter true
            candidates.none { idx -> list[idx].containsAll(uris) }
        }
    }
}
