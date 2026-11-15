package com.meclean.app.trash

import android.content.ContentUris
import android.content.ContentResolver
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.meclean.app.model.Category

/**
 * Android 11+ (API 30) system trash. Nothing is copied, so moving to trash needs no extra free
 * space. Android keeps trashed media ~30 days, then deletes it. Every change goes through a
 * system confirmation dialog (IntentSender) because the photos belong to other apps.
 *
 * Items are exposed to the UI with a NEGATIVE id (-mediaId) so they never collide with the ids
 * of the older app-private trash rows (TrashManager, used on Android 8-10 and by MeClean 1.0).
 */
@RequiresApi(Build.VERSION_CODES.R)
object SystemTrash {

    fun trashRequest(context: Context, uris: List<Uri>): IntentSender =
        MediaStore.createTrashRequest(context.contentResolver, uris, true).intentSender

    fun restoreRequest(context: Context, uris: List<Uri>): IntentSender =
        MediaStore.createTrashRequest(context.contentResolver, uris, false).intentSender

    fun deleteRequest(context: Context, uris: List<Uri>): IntentSender =
        MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender

    /** Images and videos currently in the system trash (from any app), newest first. Never throws. */
    fun list(context: Context): List<TrashItem> {
        val out = ArrayList<TrashItem>()
        queryTrashed(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Category.IMAGE, "image/*", out)
        queryTrashed(context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Category.VIDEO, "video/*", out)
        // MediaStore ids are unique across collections, so -id never collides.
        out.sortByDescending { it.expiresAtMs }
        return out
    }

    /** Appends the trashed rows of [collection] to [out]. Never throws. */
    private fun queryTrashed(
        context: Context,
        collection: Uri,
        category: Category,
        defaultMime: String,
        out: MutableList<TrashItem>,
    ) {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_EXPIRES,
            MediaStore.MediaColumns.DATE_TAKEN,
        )
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.MediaColumns.DATE_EXPIRES + " DESC")
        }
        try {
            context.contentResolver.query(collection, projection, args, null)?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iPath = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iExp = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_EXPIRES)
                val iTaken = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val expiresMs = if (c.isNull(iExp)) 0L else c.getLong(iExp) * 1000L
                    out.add(
                        TrashItem(
                            id = -id,
                            batchId = 0L,
                            displayName = c.getString(iName) ?: "",
                            relativePath = c.getString(iPath),
                            mime = c.getString(iMime) ?: defaultMime,
                            sizeBytes = if (c.isNull(iSize)) 0L else c.getLong(iSize),
                            trashedAtMs = 0L,
                            dateTakenMs = if (c.isNull(iTaken)) 0L else c.getLong(iTaken),
                            filePath = "",
                            contentUri = ContentUris.withAppendedId(collection, id).toString(),
                            expiresAtMs = expiresMs,
                            category = category,
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // permission revoked or provider error: show nothing rather than crash
        }
    }
}
