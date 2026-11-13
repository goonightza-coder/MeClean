package com.meclean.app.trash

import android.content.IntentSender
import com.meclean.app.model.MediaImage

data class TrashItem(
    val id: Long,
    val batchId: Long,
    val displayName: String,
    val relativePath: String?,
    val mime: String,
    val sizeBytes: Long,
    val trashedAtMs: Long,
    val dateTakenMs: Long,
    /** absolute path of the copy inside app-private storage */
    val filePath: String,
) {
    fun daysLeft(nowMs: Long, keepDays: Int = 30): Int {
        val ageDays = ((nowMs - trashedAtMs) / 86_400_000L).toInt()
        return (keepDays - ageDays).coerceAtLeast(0)
    }
}

data class StageResult(
    val batchId: Long,
    /** images whose bytes were copied into the app trash AND size-verified */
    val staged: List<MediaImage>,
    /** images that could not be copied; their originals must NOT be deleted */
    val failed: List<MediaImage>,
)

/**
 * Flow for "move to trash" (Android cannot silently delete other apps' media):
 *  1. [stage]           copy bytes to app trash, verify size, record batch as PENDING
 *  2. [deleteRequestFor] (API 30+) returns an IntentSender for the system confirm dialog;
 *                        on API 26..29 returns null and the caller uses [deleteOriginalsDirect]
 *  3a. user confirmed  -> [commit]   (batch becomes COMMITTED, shows in trash list)
 *  3b. user declined   -> [rollback] (staged copies removed, nothing lost)
 *  4. [undo] restores a whole COMMITTED batch back into MediaStore.
 */
interface TrashStore {
    suspend fun stage(images: List<MediaImage>): StageResult
    fun deleteRequestFor(batchId: Long): IntentSender?

    /** API 26..29 path. Returns true if every original was deleted. May throw nothing; returns false on failure. */
    suspend fun deleteOriginalsDirect(batchId: Long): Boolean
    suspend fun commit(batchId: Long)
    suspend fun rollback(batchId: Long)
    suspend fun undo(batchId: Long): Int
    suspend fun list(): List<TrashItem>
    suspend fun restore(ids: List<Long>): Int
    suspend fun deletePermanently(ids: List<Long>): Int
    suspend fun purgeExpired(keepDays: Int = 30): Int
    suspend fun totalBytes(): Long
    suspend fun count(): Int
}
