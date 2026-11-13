package com.meclean.app.trash

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Raw row of the `items` table. */
internal data class TrashItemRow(
    val id: Long,
    val batchId: Long,
    val originalUri: String,
    val displayName: String,
    val relativePath: String?,
    val mime: String,
    val sizeBytes: Long,
    val dateTakenMs: Long,
    val filePath: String,
    val trashedAtMs: Long,
)

/**
 * SQLite storage for the app trash. All methods are blocking; callers (TrashManager) run them on
 * Dispatchers.IO under a Mutex.
 */
internal class TrashDb(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $T_BATCHES (" +
                "$B_ID INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "$B_STATUS TEXT NOT NULL, " +
                "$B_CREATED INTEGER NOT NULL DEFAULT 0, " +
                "$B_COMMITTED INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $T_ITEMS (" +
                "$I_ID INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "$I_BATCH INTEGER NOT NULL, " +
                "$I_URI TEXT NOT NULL, " +
                "$I_NAME TEXT NOT NULL, " +
                "$I_REL TEXT, " +
                "$I_MIME TEXT NOT NULL, " +
                "$I_SIZE INTEGER NOT NULL DEFAULT 0, " +
                "$I_TAKEN INTEGER NOT NULL DEFAULT 0, " +
                "$I_PATH TEXT NOT NULL, " +
                "$I_TRASHED INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_batch ON $T_ITEMS($I_BATCH)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 only. Keep data: tables are created with IF NOT EXISTS.
        onCreate(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    // ---------------------------------------------------------------- batches

    fun insertBatch(status: String, createdAtMs: Long): Long {
        val cv = ContentValues()
        cv.put(B_STATUS, status)
        cv.put(B_CREATED, createdAtMs)
        cv.put(B_COMMITTED, 0L)
        return writableDatabase.insert(T_BATCHES, null, cv)
    }

    fun batchStatus(batchId: Long): String? {
        return readableDatabase.query(
            T_BATCHES, arrayOf(B_STATUS), "$B_ID = ?", arrayOf(batchId.toString()),
            null, null, null
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }

    fun batchIdsWithStatusCreatedBefore(status: String, cutoffMs: Long): List<Long> {
        val out = ArrayList<Long>()
        readableDatabase.query(
            T_BATCHES, arrayOf(B_ID), "$B_STATUS = ? AND $B_CREATED < ?",
            arrayOf(status, cutoffMs.toString()), null, null, "$B_ID ASC"
        ).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0))
        }
        return out
    }

    fun allBatchIds(): List<Long> {
        val out = ArrayList<Long>()
        readableDatabase.query(T_BATCHES, arrayOf(B_ID), null, null, null, null, null).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0))
        }
        return out
    }

    /** Batches with the given status that have no item rows left. */
    fun emptyBatchIds(status: String): List<Long> {
        val out = ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT b.$B_ID FROM $T_BATCHES b WHERE b.$B_STATUS = ? AND NOT EXISTS " +
                "(SELECT 1 FROM $T_ITEMS i WHERE i.$I_BATCH = b.$B_ID)",
            arrayOf(status)
        ).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0))
        }
        return out
    }

    /** Marks the batch COMMITTED and stamps every item's trashedAtMs. Returns batch rows updated. */
    fun commitBatch(batchId: Long, nowMs: Long): Int {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val b = ContentValues()
            b.put(B_STATUS, STATUS_COMMITTED)
            b.put(B_COMMITTED, nowMs)
            val n = db.update(T_BATCHES, b, "$B_ID = ?", arrayOf(batchId.toString()))
            val i = ContentValues()
            i.put(I_TRASHED, nowMs)
            db.update(T_ITEMS, i, "$I_BATCH = ?", arrayOf(batchId.toString()))
            db.setTransactionSuccessful()
            return n
        } finally {
            db.endTransaction()
        }
    }

    /** Deletes the batch row and all of its item rows. */
    fun deleteBatch(batchId: Long): Int {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(T_ITEMS, "$I_BATCH = ?", arrayOf(batchId.toString()))
            val n = db.delete(T_BATCHES, "$B_ID = ?", arrayOf(batchId.toString()))
            db.setTransactionSuccessful()
            return n
        } finally {
            db.endTransaction()
        }
    }

    // ---------------------------------------------------------------- items

    fun insertItem(
        batchId: Long,
        originalUri: String,
        displayName: String,
        relativePath: String?,
        mime: String,
        sizeBytes: Long,
        dateTakenMs: Long,
        filePath: String,
        trashedAtMs: Long,
    ): Long {
        val cv = ContentValues()
        cv.put(I_BATCH, batchId)
        cv.put(I_URI, originalUri)
        cv.put(I_NAME, displayName)
        if (relativePath != null) cv.put(I_REL, relativePath) else cv.putNull(I_REL)
        cv.put(I_MIME, mime)
        cv.put(I_SIZE, sizeBytes)
        cv.put(I_TAKEN, dateTakenMs)
        cv.put(I_PATH, filePath)
        cv.put(I_TRASHED, trashedAtMs)
        return writableDatabase.insert(T_ITEMS, null, cv)
    }

    fun updateItemFilePath(itemId: Long, filePath: String): Int {
        val cv = ContentValues()
        cv.put(I_PATH, filePath)
        return writableDatabase.update(T_ITEMS, cv, "$I_ID = ?", arrayOf(itemId.toString()))
    }

    fun deleteItem(itemId: Long): Int =
        writableDatabase.delete(T_ITEMS, "$I_ID = ?", arrayOf(itemId.toString()))

    fun itemsForBatch(batchId: Long): List<TrashItemRow> {
        val out = ArrayList<TrashItemRow>()
        readableDatabase.query(
            T_ITEMS, ITEM_COLUMNS, "$I_BATCH = ?", arrayOf(batchId.toString()),
            null, null, "$I_ID ASC"
        ).use { c ->
            while (c.moveToNext()) out.add(readItem(c))
        }
        return out
    }

    fun itemsByIds(ids: Collection<Long>): List<TrashItemRow> {
        if (ids.isEmpty()) return emptyList()
        val out = ArrayList<TrashItemRow>()
        for (chunk in ids.distinct().chunked(MAX_ARGS)) {
            val placeholders = chunk.joinToString(",") { "?" }
            val args = chunk.map { it.toString() }.toTypedArray()
            readableDatabase.query(
                T_ITEMS, ITEM_COLUMNS, "$I_ID IN ($placeholders)", args,
                null, null, "$I_ID ASC"
            ).use { c ->
                while (c.moveToNext()) out.add(readItem(c))
            }
        }
        return out
    }

    /** Items of COMMITTED batches, newest first. */
    fun committedItems(): List<TrashItemRow> {
        val out = ArrayList<TrashItemRow>()
        readableDatabase.rawQuery(
            "SELECT $QUALIFIED_ITEM_COLUMNS FROM $T_ITEMS i INNER JOIN $T_BATCHES b " +
                "ON i.$I_BATCH = b.$B_ID WHERE b.$B_STATUS = ? " +
                "ORDER BY i.$I_TRASHED DESC, i.$I_ID DESC",
            arrayOf(STATUS_COMMITTED)
        ).use { c ->
            while (c.moveToNext()) out.add(readItem(c))
        }
        return out
    }

    /** Items of COMMITTED batches trashed before [cutoffMs]. */
    fun expiredCommittedItems(cutoffMs: Long): List<TrashItemRow> {
        val out = ArrayList<TrashItemRow>()
        readableDatabase.rawQuery(
            "SELECT $QUALIFIED_ITEM_COLUMNS FROM $T_ITEMS i INNER JOIN $T_BATCHES b " +
                "ON i.$I_BATCH = b.$B_ID WHERE b.$B_STATUS = ? AND i.$I_TRASHED < ? " +
                "ORDER BY i.$I_ID ASC",
            arrayOf(STATUS_COMMITTED, cutoffMs.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readItem(c))
        }
        return out
    }

    /** "batchId/fileName" keys of every item row, used to detect orphan files. */
    fun allItemFileKeys(): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        readableDatabase.query(
            T_ITEMS, arrayOf(I_BATCH, I_PATH), null, null, null, null, null
        ).use { c ->
            while (c.moveToNext()) {
                val path = if (c.isNull(1)) "" else c.getString(1)
                out.add(Pair(c.getLong(0), path))
            }
        }
        return out
    }

    fun committedTotalBytes(): Long {
        return readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(i.$I_SIZE), 0) FROM $T_ITEMS i INNER JOIN $T_BATCHES b " +
                "ON i.$I_BATCH = b.$B_ID WHERE b.$B_STATUS = ?",
            arrayOf(STATUS_COMMITTED)
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        }
    }

    fun committedCount(): Int {
        return readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $T_ITEMS i INNER JOIN $T_BATCHES b " +
                "ON i.$I_BATCH = b.$B_ID WHERE b.$B_STATUS = ?",
            arrayOf(STATUS_COMMITTED)
        ).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0
        }
    }

    private fun readItem(c: Cursor): TrashItemRow {
        val relIdx = c.getColumnIndexOrThrow(I_REL)
        return TrashItemRow(
            id = c.getLong(c.getColumnIndexOrThrow(I_ID)),
            batchId = c.getLong(c.getColumnIndexOrThrow(I_BATCH)),
            originalUri = c.getString(c.getColumnIndexOrThrow(I_URI)) ?: "",
            displayName = c.getString(c.getColumnIndexOrThrow(I_NAME)) ?: "",
            relativePath = if (c.isNull(relIdx)) null else c.getString(relIdx),
            mime = c.getString(c.getColumnIndexOrThrow(I_MIME)) ?: "",
            sizeBytes = c.getLong(c.getColumnIndexOrThrow(I_SIZE)),
            dateTakenMs = c.getLong(c.getColumnIndexOrThrow(I_TAKEN)),
            filePath = c.getString(c.getColumnIndexOrThrow(I_PATH)) ?: "",
            trashedAtMs = c.getLong(c.getColumnIndexOrThrow(I_TRASHED)),
        )
    }

    companion object {
        const val DB_NAME = "meclean_trash.db"
        const val DB_VERSION = 1

        const val STATUS_PENDING = "PENDING"
        const val STATUS_COMMITTED = "COMMITTED"

        private const val MAX_ARGS = 500

        private const val T_BATCHES = "batches"
        private const val B_ID = "id"
        private const val B_STATUS = "status"
        private const val B_CREATED = "createdAtMs"
        private const val B_COMMITTED = "committedAtMs"

        private const val T_ITEMS = "items"
        private const val I_ID = "id"
        private const val I_BATCH = "batchId"
        private const val I_URI = "originalUri"
        private const val I_NAME = "displayName"
        private const val I_REL = "relativePath"
        private const val I_MIME = "mime"
        private const val I_SIZE = "sizeBytes"
        private const val I_TAKEN = "dateTakenMs"
        private const val I_PATH = "filePath"
        private const val I_TRASHED = "trashedAtMs"

        private val ITEM_COLUMNS = arrayOf(
            I_ID, I_BATCH, I_URI, I_NAME, I_REL, I_MIME, I_SIZE, I_TAKEN, I_PATH, I_TRASHED
        )

        private val QUALIFIED_ITEM_COLUMNS: String =
            ITEM_COLUMNS.joinToString(", ") { "i.$it AS $it" }
    }
}
