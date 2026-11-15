package com.meclean.app.scan

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.meclean.app.model.MediaImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Perceptual signature of one video: [VideoSignature.FRAMES] frames taken at
 * [VideoSignature.FRAME_PERCENTS] of the duration. Per frame: orientation-0 dHash and pHash and the
 * mean luma (0..255). A frame that could not be extracted has luma [VideoSignature.UNKNOWN_LUMA];
 * frames darker than [VideoSignature.DARK_LUMA] are treated as unknown when comparing.
 */
class VideoSignature(
    val durationMs: Long,
    val dHash: LongArray,
    val pHash: LongArray,
    val luma: FloatArray,
) {
    /** Frames that take part in comparisons (extracted and not near-black). */
    fun usableFrames(): Int {
        var n = 0
        for (k in 0 until min(FRAMES, luma.size)) if (isUsable(k)) n++
        return n
    }

    fun isUsable(k: Int): Boolean = k < luma.size && luma[k] >= DARK_LUMA

    companion object {
        const val FRAMES = 5
        val FRAME_PERCENTS: IntArray = intArrayOf(10, 30, 50, 70, 90)
        const val UNKNOWN_LUMA = -1f
        const val DARK_LUMA = 12f
        private const val FRAME_BYTES = 8 + 8 + 4

        fun encode(sig: VideoSignature): ByteArray {
            val bb = ByteBuffer.allocate(FRAMES * FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            for (k in 0 until FRAMES) {
                bb.putLong(if (k < sig.dHash.size) sig.dHash[k] else 0L)
                bb.putLong(if (k < sig.pHash.size) sig.pHash[k] else 0L)
                bb.putFloat(if (k < sig.luma.size) sig.luma[k] else UNKNOWN_LUMA)
            }
            return bb.array()
        }

        fun decode(durationMs: Long, bytes: ByteArray?): VideoSignature? {
            if (bytes == null || bytes.size != FRAMES * FRAME_BYTES || durationMs <= 0L) return null
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val d = LongArray(FRAMES)
            val p = LongArray(FRAMES)
            val l = FloatArray(FRAMES)
            for (k in 0 until FRAMES) {
                d[k] = bb.getLong()
                p[k] = bb.getLong()
                val v = bb.getFloat()
                l[k] = if (v.isNaN()) UNKNOWN_LUMA else v
            }
            return VideoSignature(durationMs, d, p, l)
        }
    }
}

/**
 * Per-video scan cache (SQLite, "meclean_video_cache.db"). A row is valid only while
 * (mediaId, sizeBytes, dateModifiedSec) match the current MediaStore row. Writes are queued by
 * [put] (thread-safe) and written in batches; [flush] / [close] write the rest. Never throws.
 */
class VideoCache(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    class Entry(
        val mediaId: Long,
        val sizeBytes: Long,
        val dateModifiedSec: Long,
        val partialHash: String?,
        val fullHash: String?,
        val signature: VideoSignature?,
        val signatureFailed: Boolean,
    )

    private class Pending(val mediaId: Long, val sizeBytes: Long, val dateModifiedSec: Long) {
        var partialHash: String? = null
        var fullHash: String? = null
        var signature: VideoSignature? = null
        var signatureFailed: Boolean = false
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
                "duration_ms INTEGER NOT NULL DEFAULT 0, " +
                "frames BLOB, " +
                "sig_failed INTEGER NOT NULL DEFAULT 0)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE")
        onCreate(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE")
        onCreate(db)
    }

    // ------------------------------------------------------------------ reads

    /** Valid rows for [videos], keyed by media id. */
    fun loadAll(videos: Collection<MediaImage>): Map<Long, Entry> {
        val byId = HashMap<Long, MediaImage>(videos.size * 2 + 16)
        for (v in videos) byId[v.id] = v
        val out = HashMap<Long, Entry>(videos.size * 2 + 16)
        if (byId.isEmpty()) return out
        try {
            readableDatabase.rawQuery("SELECT $COLUMNS FROM $TABLE", null).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val v = byId[id] ?: continue
                    if (c.getLong(1) != v.sizeBytes || c.getLong(2) != v.dateModifiedSec) continue
                    out[id] = readEntry(c)
                }
            }
        } catch (e: Exception) {
            // cache unusable -> behave as empty
        }
        return out
    }

    // ------------------------------------------------------------------ writes

    /** Queues values for [video]; null / false arguments keep what is stored. Thread-safe. */
    fun put(
        video: MediaImage,
        partialHash: String? = null,
        fullHash: String? = null,
        signature: VideoSignature? = null,
        signatureFailed: Boolean = false,
    ) {
        val shouldFlush = synchronized(pendingLock) {
            val existing = pending[video.id]
            val p = if (existing != null &&
                existing.sizeBytes == video.sizeBytes &&
                existing.dateModifiedSec == video.dateModifiedSec
            ) {
                existing
            } else {
                Pending(video.id, video.sizeBytes, video.dateModifiedSec).also { pending[video.id] = it }
            }
            if (partialHash != null) p.partialHash = partialHash
            if (fullHash != null) p.fullHash = fullHash
            if (signature != null) p.signature = signature
            if (signatureFailed) p.signatureFailed = true
            pending.size >= BATCH_SIZE
        }
        if (shouldFlush) flush()
    }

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
                        db.execSQL(
                            "DELETE FROM $TABLE WHERE media_id IN (" +
                                stale.subList(start, end).joinToString(",") + ")"
                        )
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

    override fun close() {
        try {
            flush()
        } catch (e: Exception) {
            // ignore
        }
        try {
            super.close()
        } catch (e: Exception) {
            // ignore
        }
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
                        cv.put("has_sig", 1)
                        cv.put("duration_ms", sig.durationMs)
                        cv.put("frames", VideoSignature.encode(sig))
                        cv.put("sig_failed", 0)
                    } else if (p.signatureFailed) {
                        cv.put("sig_failed", 1)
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

    private fun readEntry(c: Cursor): Entry {
        val partial = if (c.isNull(3)) null else c.getString(3)
        val full = if (c.isNull(4)) null else c.getString(4)
        val sig: VideoSignature? = if (c.getInt(5) != 0 && !c.isNull(7)) {
            VideoSignature.decode(c.getLong(6), c.getBlob(7))
        } else {
            null
        }
        return Entry(
            mediaId = c.getLong(0),
            sizeBytes = c.getLong(1),
            dateModifiedSec = c.getLong(2),
            partialHash = partial,
            fullHash = full,
            signature = sig,
            signatureFailed = c.getInt(8) != 0,
        )
    }

    companion object {
        const val DB_NAME = "meclean_video_cache.db"
        private const val DB_VERSION = 1
        private const val TABLE = "video_cache"
        private const val BATCH_SIZE = 64
        private const val ID_CHUNK = 400

        // Column order is relied upon by readEntry (indices 0..8).
        private const val COLUMNS =
            "media_id, size_bytes, date_modified, partial_hash, full_hash, has_sig, duration_ms, frames, sig_failed"
    }
}
