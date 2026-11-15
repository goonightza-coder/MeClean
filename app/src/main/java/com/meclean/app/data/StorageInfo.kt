package com.meclean.app.data

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager

/** Total / free bytes of the phone's main storage (no permission needed). */
data class StorageSnapshot(val totalBytes: Long, val freeBytes: Long) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
}

object StorageInfo {
    /**
     * Uses StorageStatsManager (the numbers the system Settings app shows, e.g. 128 GB) and falls
     * back to StatFs of the data partition. Never throws.
     */
    fun read(context: Context): StorageSnapshot {
        try {
            val ssm = context.getSystemService(StorageStatsManager::class.java)
            if (ssm != null) {
                val total = ssm.getTotalBytes(StorageManager.UUID_DEFAULT)
                val free = ssm.getFreeBytes(StorageManager.UUID_DEFAULT)
                if (total > 0L) return StorageSnapshot(total, free.coerceIn(0L, total))
            }
        } catch (e: Exception) {
            // fall through
        }
        return try {
            val st = StatFs(Environment.getDataDirectory().path)
            StorageSnapshot(st.totalBytes, st.availableBytes)
        } catch (e: Exception) {
            StorageSnapshot(0L, 0L)
        }
    }
}
