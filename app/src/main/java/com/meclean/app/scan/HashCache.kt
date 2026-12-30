package com.meclean.app.scan

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.meclean.app.model.MediaImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Per-image scan cache (SQLite, "meclean_scan_cache.db"). A row is valid only while
 * (mediaId, sizeBytes, dateModifiedSec) match the current MediaStore row; otherwise it is ignored
 * on read and replaced on write.
 *
 * Writes are queued by [put] (thread-safe, merged per image) and written in one transaction per
 * batch of [BATCH_SIZE]; call [flush] (or [close]) to write the rest. Reads do not see queued rows.
 *
 * Embeddings are stored compactly as int8 + one float scale (4x smaller than float32, cosine error
 * ~1e-3) and returned as a FloatArray.
 */
class HashCache(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    /**
     * One valid cache row. When loaded via [loadAll], [ImageSignature.gray32] is [NO_GRAY] and
     * [embedding] is null (use [getGray32] / [forEachEmbedding]); [get] loads everything.
     */
    class Entry(
        val mediaId: Long,
        val sizeBytes: Long,
        val dateModifiedSec: Long,
        val partialHash: String?,
        val fullHash: String?,
        val signature: ImageSignature?,
        val signatureFailed: Boolean,
        val hasEmbedding: Boolean,
        val embedding: FloatArray?,
        val embeddingFailed: Boolean,
        /** The vector of the copy model is stored ([forEachCopyVector]) / could not be made. */
        val hasCopy: Boolean = false,
        val copyFailed: Boolean = false,
    )

    private class Pending(val mediaId: Long, val sizeBytes: Long, val dateModifiedSec: Long) {
        var partialHash: String? = null
        var fullHash: String? = null
        var signature: ImageSignature? = null
        var signatureFailed: Boolean = false
        var embedding: ByteArray? = null
        var embeddingFailed: Boolean = false
        var copy: ByteArray? = null
        var copyFailed: Boolean = false
    }

    private val pendingLock = Any()
    private val writeLock = Any()
    private var pending = LinkedHashMap<Long, Pending>()

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE (" +
                "media_id INTEGER PRIMARY KEY NOT NULL, " +
                "size_bytes INTEGER NOT NULL, " +
                "date_modified INTEGER NOT NULL, " +
                "partial_hash TEXT, " +
                "full_hash TEXT, " +
                "has_sig INTEGER NOT NULL DEFAULT 0, " +
                "d_hash INTEGER NOT NULL DEFAULT 0, " +
                "p_hash INTEGER NOT NULL DEFAULT 0, " +
                "a_hash INTEGER NOT NULL DEFAULT 0, " +
                "d_variants BLOB, " +
                "p_variants BLOB, " +
                "sharpness REAL NOT NULL DEFAULT 0, " +
                "mean_luma REAL NOT NULL DEFAULT 0, " +
                "sig_failed INTEGER NOT NULL DEFAULT 0, " +
                "emb_failed INTEGER NOT NULL DEFAULT 0, " +
                "gray32 BLOB, " +
                "embedding BLOB, " +
                "sig_ver INTEGER NOT NULL DEFAULT 2, " +
                "copy_emb BLOB, " +
                "copy_failed INTEGER NOT NULL DEFAULT 0)"
        )
        createPairs(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v2: transparent pictures are analysed over grey. Old rows get sig_ver 1; [loadAll] ignores
        // them for formats that can be transparent, everything else keeps its cached work.
        // v3: vectors of the copy model and what the comparison of two pictures said.
        if (oldVersion == 1 || oldVersion == 2) {
            if (oldVersion == 1) db.execSQL("ALTER TABLE $TABLE ADD COLUMN sig_ver INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE $TABLE ADD COLUMN copy_emb BLOB")
            db.execSQL("ALTER TABLE $TABLE ADD COLUMN copy_failed INTEGER NOT NULL DEFAULT 0")
            createPairs(db)
        } else {
            db.execSQL("DROP TABLE IF EXISTS $TABLE")
            db.execSQL("DROP TABLE IF EXISTS $PAIRS")
            onCreate(db)
        }
    }

    private fun createPairs(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS $PAIRS (a INTEGER NOT NULL, b INTEGER NOT NULL, mark INTEGER NOT NULL, result INTEGER NOT NULL, PRIMARY KEY (a, b))")
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE")
        db.execSQL("DROP TABLE IF EXISTS $PAIRS")
        onCreate(db)
    }

    // ------------------------------------------------------------------ reads

    /** Full row (including gray32 and embedding) if still valid for [image]. */
    fun get(image: MediaImage): Entry? {
        return try {
            readableDatabase.rawQuery(
                "SELECT $FULL_COLUMNS FROM $TABLE WHERE media_id=?",
                arrayOf(image.id.toString()),
            ).use { c ->
                if (c.moveToFirst() &&
                    c.getLong(1) == image.sizeBytes &&
                    c.getLong(2) == image.dateModifiedSec
                ) {
                    readEntry(c, true)
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Streams the whole table once and returns the valid light-weight rows for [images]
     * (no gray32 / embedding payloads, keeps memory flat).
     */
    fun loadAll(images: Collection<MediaImage>): Map<Long, Entry> {
        val byId = HashMap<Long, MediaImage>(images.size * 2 + 16)
        for (img in images) byId[img.id] = img
        val out = HashMap<Long, Entry>(images.size * 2 + 16)
        try {
            readableDatabase.rawQuery("SELECT $LIGHT_COLUMNS, sig_ver, (copy_emb IS NOT NULL), copy_failed FROM $TABLE", null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val img = byId[id] ?: continue
                    if (c.getLong(1) != img.sizeBytes || c.getLong(2) != img.dateModifiedSec) continue
                    val e = readEntry(c, false)
                    val old = c.getInt(16) < SIG_VERSION && img.mime in ALPHA_MIMES
                    out[id] = Entry(
                        mediaId = e.mediaId, sizeBytes = e.sizeBytes, dateModifiedSec = e.dateModifiedSec,
                        partialHash = e.partialHash, fullHash = e.fullHash,
                        signature = if (old) null else e.signature, signatureFailed = !old && e.signatureFailed,
                        hasEmbedding = !old && e.hasEmbedding, embedding = null, embeddingFailed = !old && e.embeddingFailed,
                        hasCopy = c.getInt(17) != 0, copyFailed = c.getInt(18) != 0,
                    )
                }
            }
        } catch (e: Exception) {
            // cache unusable -> behave as empty
        }
        return out
    }

    /** 32x32 gray grid of [mediaId] or null. */
    fun getGray32(mediaId: Long): ByteArray? {
        return try {
            readableDatabase.rawQuery(
                "SELECT gray32 FROM $TABLE WHERE media_id=?",
                arrayOf(mediaId.toString()),
            ).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) {
                    val g = c.getBlob(0)
                    if (g != null && g.size == PerceptualHash.GRAY_BYTES) g else null
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Embedding of [image] if cached and still valid. */
    fun getEmbedding(image: MediaImage): FloatArray? = get(image)?.embedding

    /**
     * Streams cached embeddings for [ids] (validity must already be known, e.g. from [loadAll]).
     * Ids without an embedding are skipped.
     */
    fun forEachEmbedding(ids: List<Long>, action: (mediaId: Long, embedding: FloatArray) -> Unit) = forEachVector("embedding", ids, action)

    /** The same for the vectors of the copy model. */
    fun forEachCopyVector(ids: List<Long>, action: (mediaId: Long, vector: FloatArray) -> Unit) = forEachVector("copy_emb", ids, action)

    private fun forEachVector(column: String, ids: List<Long>, action: (Long, FloatArray) -> Unit) {
        if (ids.isEmpty()) return
        try {
            val db = readableDatabase
            var start = 0
            while (start < ids.size) {
                val end = min(ids.size, start + ID_CHUNK)
                val inList = ids.subList(start, end).joinToString(",")
                db.rawQuery(
                    "SELECT media_id, $column FROM $TABLE WHERE $column IS NOT NULL AND media_id IN ($inList)",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        val vec = decodeEmbedding(if (c.isNull(1)) null else c.getBlob(1)) ?: continue
                        action(c.getLong(0), vec)
                    }
                }
                start = end
            }
        } catch (e: Exception) {
            // ignore: missing embeddings are recomputed or skipped
        }
    }

    // ------------------------------------------------------------------ writes

    /**
     * Queues values for [image]; null / false arguments keep whatever is already stored.
     * Thread-safe. Auto-flushes every [BATCH_SIZE] images.
     */
    fun put(
        image: MediaImage,
        partialHash: String? = null,
        fullHash: String? = null,
        signature: ImageSignature? = null,
        signatureFailed: Boolean = false,
        embedding: FloatArray? = null,
        embeddingFailed: Boolean = false,
        copy: FloatArray? = null,
        copyFailed: Boolean = false,
    ) {
        val encodedCopy = if (copy != null) encodeEmbedding(copy) else null
        val encodedEmbedding = if (embedding != null) encodeEmbedding(embedding) else null
        val shouldFlush = synchronized(pendingLock) {
            val existing = pending[image.id]
            val p = if (existing != null &&
                existing.sizeBytes == image.sizeBytes &&
                existing.dateModifiedSec == image.dateModifiedSec
            ) {
                existing
            } else {
                Pending(image.id, image.sizeBytes, image.dateModifiedSec).also { pending[image.id] = it }
            }
            if (partialHash != null) p.partialHash = partialHash
            if (fullHash != null) p.fullHash = fullHash
            if (signature != null) p.signature = signature
            if (signatureFailed) p.signatureFailed = true
            if (encodedEmbedding != null) p.embedding = encodedEmbedding
            if (embeddingFailed) p.embeddingFailed = true
            if (encodedCopy != null) p.copy = encodedCopy
            if (copyFailed) p.copyFailed = true
            pending.size >= BATCH_SIZE
        }
        if (shouldFlush) flush()
    }

    /** Writes all queued rows in one transaction. */
    fun flush() {
        val batch: List<Pending> = synchronized(pendingLock) {
            if (pending.isEmpty()) {
                emptyList()
            } else {
                val b = ArrayList<Pending>(pending.values)
                pending = LinkedHashMap()
                b
            }
        }
        if (batch.isEmpty()) return
        synchronized(writeLock) { writeBatch(batch) }
    }

    /**
     * What earlier comparisons of two pictures said: key (the smaller and the bigger media id) -> mark, result.
     * The mark changes with either file; a result with another mark is void.
     */
    fun loadPairs(): Map<Pair<Long, Long>, LongArray> {
        val out = HashMap<Pair<Long, Long>, LongArray>()
        try {
            readableDatabase.rawQuery("SELECT a, b, mark, result FROM $PAIRS", null).use { c ->
                while (c.moveToNext()) out[c.getLong(0) to c.getLong(1)] = longArrayOf(c.getLong(2), c.getLong(3))
            }
        } catch (e: Exception) {
            // compared again
        }
        return out
    }

    /** Replaces all stored pairs, so pairs of deleted pictures do not pile up. */
    fun savePairs(rows: Map<Pair<Long, Long>, LongArray>) {
        try {
            synchronized(writeLock) {
                val db = writableDatabase
                db.beginTransaction()
                try {
                    db.delete(PAIRS, null, null)
                    db.compileStatement("INSERT OR REPLACE INTO $PAIRS (a, b, mark, result) VALUES (?, ?, ?, ?)").use { st ->
                        for ((k, v) in rows) {
                            st.bindLong(1, k.first)
                            st.bindLong(2, k.second)
                            st.bindLong(3, v[0])
                            st.bindLong(4, v[1])
                            st.executeInsert()
                        }
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        } catch (e: Exception) {
            // cache write failure is never fatal
        }
    }

    /** Deletes rows whose media id is not in [validIds]. */
    fun pruneMissing(validIds: Set<Long>) {
        try {
            val stale = ArrayList<Long>()
            readableDatabase.rawQuery("SELECT media_id FROM $TABLE", null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    if (id !in validIds) stale.add(id)
                }
            }
            if (stale.isEmpty()) return
            synchronized(writeLock) {
                val db = writableDatabase
                db.beginTransaction()
                try {
                    var start = 0
                    while (start < stale.size) {
                        val end = min(stale.size, start + ID_CHUNK)
                        db.execSQL("DELETE FROM $TABLE WHERE media_id IN (${stale.subList(start, end).joinToString(",")})")
                        start = end
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        } catch (e: Exception) {
            // ignore
        }
    }

    /** Drops every cached row. */
    fun clear() {
        synchronized(pendingLock) { pending = LinkedHashMap() }
        try {
            synchronized(writeLock) {
                writableDatabase.delete(TABLE, null, null)
                writableDatabase.delete(PAIRS, null, null)
            }
        } catch (e: Exception) {
            // ignore
        }
    }

    override fun close() {
        try {
            flush()
        } catch (e: Exception) {
            // ignore
        }
        super.close()
    }

    private fun writeBatch(batch: List<Pending>) {
        try {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for (p in batch) {
                    val idArg = p.mediaId.toString()
                    db.delete(
                        TABLE,
                        "media_id=? AND (size_bytes<>? OR date_modified<>?)",
                        arrayOf(idArg, p.sizeBytes.toString(), p.dateModifiedSec.toString()),
                    )
                    val base = ContentValues(3)
                    base.put("media_id", p.mediaId)
                    base.put("size_bytes", p.sizeBytes)
                    base.put("date_modified", p.dateModifiedSec)
                    db.insertWithOnConflict(TABLE, null, base, SQLiteDatabase.CONFLICT_IGNORE)

                    val cv = ContentValues()
                    val partial = p.partialHash
                    if (partial != null) cv.put("partial_hash", partial)
                    val full = p.fullHash
                    if (full != null) cv.put("full_hash", full)
                    val sig = p.signature
                    if (sig != null) {
                        cv.put("has_sig", FLAG_ON)
                        cv.put("d_hash", sig.dHash)
                        cv.put("p_hash", sig.pHash)
                        cv.put("a_hash", sig.aHash)
                        cv.put("d_variants", longsToBytes(sig.dHashVariants))
                        cv.put("p_variants", longsToBytes(sig.pHashVariants))
                        cv.put("sig_ver", SIG_VERSION)
                        if (p.embedding == null) cv.putNull("embedding") // belongs to the older analysis
                        cv.put("sharpness", sig.sharpness)
                        cv.put("mean_luma", sig.meanLuma)
                        cv.put("sig_failed", FLAG_OFF)
                        if (sig.gray32.size == PerceptualHash.GRAY_BYTES) cv.put("gray32", sig.gray32)
                    } else if (p.signatureFailed) {
                        cv.put("sig_failed", FLAG_ON)
                    }
                    val emb = p.embedding
                    if (emb != null) {
                        cv.put("embedding", emb)
                        cv.put("emb_failed", FLAG_OFF)
                    } else if (p.embeddingFailed) {
                        cv.put("emb_failed", FLAG_ON)
                    }
                    val copy = p.copy
                    if (copy != null) {
                        cv.put("copy_emb", copy)
                        cv.put("copy_failed", FLAG_OFF)
                    } else if (p.copyFailed) {
                        cv.put("copy_failed", FLAG_ON)
                    }
                    if (cv.size() > 0) db.update(TABLE, cv, "media_id=?", arrayOf(idArg))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (e: Exception) {
            // cache write failure is never fatal
        }
    }

    // ------------------------------------------------------------------ row parsing

    private fun readEntry(c: Cursor, full: Boolean): Entry {
        val id = c.getLong(0)
        val size = c.getLong(1)
        val modified = c.getLong(2)
        val partial = if (c.isNull(3)) null else c.getString(3)
        val fullHash = if (c.isNull(4)) null else c.getString(4)
        var sig: ImageSignature? = null
        if (c.getInt(5) != 0 && !c.isNull(9) && !c.isNull(10)) {
            val dv = bytesToLongs(c.getBlob(9))
            val pv = bytesToLongs(c.getBlob(10))
            if (dv != null && pv != null &&
                dv.size == PerceptualHash.ORIENTATIONS && pv.size == PerceptualHash.ORIENTATIONS
            ) {
                val grayBlob: ByteArray? = if (full && !c.isNull(16)) c.getBlob(16) else null
                val gray = if (grayBlob != null && grayBlob.size == PerceptualHash.GRAY_BYTES) grayBlob else NO_GRAY
                sig = ImageSignature(
                    dHash = c.getLong(6),
                    pHash = c.getLong(7),
                    dHashVariants = dv,
                    pHashVariants = pv,
                    sharpness = c.getFloat(11),
                    meanLuma = c.getFloat(12),
                    gray32 = gray,
                    aHash = c.getLong(8),
                )
            }
        }
        val sigFailed = c.getInt(13) != 0
        val hasEmb = c.getInt(14) != 0
        val embFailed = c.getInt(15) != 0
        val emb: FloatArray? = if (full && !c.isNull(17)) decodeEmbedding(c.getBlob(17)) else null
        return Entry(
            mediaId = id,
            sizeBytes = size,
            dateModifiedSec = modified,
            partialHash = partial,
            fullHash = fullHash,
            signature = sig,
            signatureFailed = sigFailed,
            hasEmbedding = hasEmb,
            embedding = emb,
            embeddingFailed = embFailed,
        )
    }

    companion object {
        const val DB_NAME = "meclean_scan_cache.db"
        private const val DB_VERSION = 3
        private const val SIG_VERSION: Int = 2
        private val ALPHA_MIMES = setOf("image/png", "image/webp", "image/gif", "image/avif")
        private const val TABLE = "image_cache"
        private const val PAIRS = "copy_pairs"
        private const val BATCH_SIZE = 256
        private const val ID_CHUNK = 400
        private const val FLAG_ON: Int = 1
        private const val FLAG_OFF: Int = 0

        /** Placeholder gray grid for signatures loaded without their 32x32 grid. */
        @JvmField
        val NO_GRAY: ByteArray = ByteArray(0)

        // Column order is relied upon by readEntry (indices 0..17).
        private const val LIGHT_COLUMNS =
            "media_id, size_bytes, date_modified, partial_hash, full_hash, has_sig, d_hash, p_hash, " +
                "a_hash, d_variants, p_variants, sharpness, mean_luma, sig_failed, " +
                "(embedding IS NOT NULL) AS has_emb, emb_failed"
        private const val FULL_COLUMNS = "$LIGHT_COLUMNS, gray32, embedding"

        private fun longsToBytes(values: LongArray): ByteArray {
            val bb = ByteBuffer.allocate(values.size * 8).order(ByteOrder.LITTLE_ENDIAN)
            for (v in values) bb.putLong(v)
            return bb.array()
        }

        private fun bytesToLongs(bytes: ByteArray?): LongArray? {
            if (bytes == null || bytes.size % 8 != 0) return null
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return LongArray(bytes.size / 8) { bb.getLong(it * 8) }
        }

        /** [scale:float32 LE][int8 x D]. Null for empty / all-zero / non-finite vectors. */
        private fun encodeEmbedding(v: FloatArray): ByteArray? {
            if (v.isEmpty()) return null
            var maxAbs = 0f
            for (x in v) {
                if (x.isNaN() || x.isInfinite()) return null
                val a = abs(x)
                if (a > maxAbs) maxAbs = a
            }
            if (maxAbs <= 0f) return null
            val scale = maxAbs / 127f
            val bb = ByteBuffer.allocate(4 + v.size).order(ByteOrder.LITTLE_ENDIAN)
            bb.putFloat(scale)
            for (x in v) bb.put((x / scale).roundToInt().coerceIn(-127, 127).toByte())
            return bb.array()
        }

        private fun decodeEmbedding(bytes: ByteArray?): FloatArray? {
            if (bytes == null || bytes.size < 5) return null
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val scale = bb.getFloat(0)
            if (scale.isNaN() || scale <= 0f) return null
            val d = bytes.size - 4
            return FloatArray(d) { bytes[4 + it] * scale }
        }
    }
}
