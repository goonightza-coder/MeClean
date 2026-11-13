package com.meclean.app.scan

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.meclean.app.model.MediaImage

/**
 * Reads image rows from MediaStore. Column names are used as literal strings (they are stable
 * public column names) so no API-level lint issues arise from constants that moved between
 * interfaces in API 29.
 *
 * Zero-byte rows are kept (they are junk the engine reports); width/height are clamped to >= 0.
 * Never throws: on SecurityException / provider errors an empty (or partial) list is returned.
 */
object MediaStoreReader {

    /** Bucket label used when MediaStore has no BUCKET_DISPLAY_NAME for a row. */
    const val UNKNOWN_BUCKET = "Other"

    private const val COL_ID = "_id"
    private const val COL_DISPLAY_NAME = "_display_name"
    private const val COL_BUCKET = "bucket_display_name"
    private const val COL_SIZE = "_size"
    private const val COL_WIDTH = "width"
    private const val COL_HEIGHT = "height"
    private const val COL_DATE_TAKEN = "datetaken"
    private const val COL_DATE_ADDED = "date_added"
    private const val COL_DATE_MODIFIED = "date_modified"
    private const val COL_MIME = "mime_type"
    private const val COL_RELATIVE_PATH = "relative_path" // API 29+

    /** Empty [includedBuckets] = all buckets. */
    fun queryImages(context: Context, includedBuckets: Set<String>): List<MediaImage> {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val projection = ArrayList<String>(11)
        projection.add(COL_ID)
        projection.add(COL_DISPLAY_NAME)
        projection.add(COL_BUCKET)
        projection.add(COL_SIZE)
        projection.add(COL_WIDTH)
        projection.add(COL_HEIGHT)
        projection.add(COL_DATE_TAKEN)
        projection.add(COL_DATE_ADDED)
        projection.add(COL_DATE_MODIFIED)
        projection.add(COL_MIME)
        if (hasRelativePath) projection.add(COL_RELATIVE_PATH)

        val out = ArrayList<MediaImage>()
        try {
            resolver.query(collection, projection.toTypedArray(), null, null, "$COL_ID ASC")?.use { c ->
                val iId = c.getColumnIndexOrThrow(COL_ID)
                val iName = c.getColumnIndexOrThrow(COL_DISPLAY_NAME)
                val iBucket = c.getColumnIndexOrThrow(COL_BUCKET)
                val iSize = c.getColumnIndexOrThrow(COL_SIZE)
                val iWidth = c.getColumnIndexOrThrow(COL_WIDTH)
                val iHeight = c.getColumnIndexOrThrow(COL_HEIGHT)
                val iTaken = c.getColumnIndexOrThrow(COL_DATE_TAKEN)
                val iAdded = c.getColumnIndexOrThrow(COL_DATE_ADDED)
                val iModified = c.getColumnIndexOrThrow(COL_DATE_MODIFIED)
                val iMime = c.getColumnIndexOrThrow(COL_MIME)
                val iRel = if (hasRelativePath) c.getColumnIndexOrThrow(COL_RELATIVE_PATH) else -1

                while (c.moveToNext()) {
                    val bucket = if (c.isNull(iBucket)) UNKNOWN_BUCKET else (c.getString(iBucket) ?: UNKNOWN_BUCKET)
                    if (includedBuckets.isNotEmpty() && bucket !in includedBuckets) continue
                    val id = c.getLong(iId)
                    val name = if (c.isNull(iName)) "" else (c.getString(iName) ?: "")
                    val size = if (c.isNull(iSize)) 0L else c.getLong(iSize).coerceAtLeast(0L)
                    val width = if (c.isNull(iWidth)) 0 else c.getInt(iWidth).coerceAtLeast(0)
                    val height = if (c.isNull(iHeight)) 0 else c.getInt(iHeight).coerceAtLeast(0)
                    val added = if (c.isNull(iAdded)) 0L else c.getLong(iAdded)
                    val modified = if (c.isNull(iModified)) 0L else c.getLong(iModified)
                    var taken = if (c.isNull(iTaken)) 0L else c.getLong(iTaken)
                    if (taken <= 0L) taken = if (added > 0L) added * 1000L else modified.coerceAtLeast(0L) * 1000L
                    val mime = if (c.isNull(iMime)) "" else (c.getString(iMime) ?: "")
                    val rel: String? = if (iRel >= 0 && !c.isNull(iRel)) c.getString(iRel) else null
                    out.add(
                        MediaImage(
                            id = id,
                            uri = ContentUris.withAppendedId(collection, id).toString(),
                            displayName = name,
                            bucket = bucket,
                            relativePath = rel,
                            sizeBytes = size,
                            width = width,
                            height = height,
                            dateTakenMs = taken,
                            dateModifiedSec = modified,
                            mime = mime,
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            // Permission missing: return what we have (normally nothing).
        } catch (e: Exception) {
            // Provider failure: return what we have.
        }
        return out
    }

    /** All buckets with their image counts, largest first. */
    fun listBuckets(context: Context): List<Pair<String, Int>> {
        val counts = HashMap<String, Int>()
        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(COL_BUCKET),
                null,
                null,
                null,
            )?.use { c ->
                val iBucket = c.getColumnIndexOrThrow(COL_BUCKET)
                while (c.moveToNext()) {
                    val bucket = if (c.isNull(iBucket)) UNKNOWN_BUCKET else (c.getString(iBucket) ?: UNKNOWN_BUCKET)
                    counts[bucket] = (counts[bucket] ?: 0) + 1
                }
            }
        } catch (e: SecurityException) {
            // ignore
        } catch (e: Exception) {
            // ignore
        }
        return counts.entries
            .map { Pair(it.key, it.value) }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first.lowercase() })
    }
}
