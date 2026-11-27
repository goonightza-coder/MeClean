package com.meclean.app.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the last crash so the next launch can show it ("แอปปิดไปเมื่อครั้งก่อน") and the user can
 * copy the text. Java/Kotlin crashes are written by an uncaught-exception handler; native crashes
 * (and anything the handler missed) come from ApplicationExitInfo on Android 11+.
 * Nothing leaves the device.
 */
object CrashLog {
    private const val FILE = "last_crash.txt"
    private const val PREFS = "crash_log"
    private const val KEY_SEEN_EXIT = "seen_exit_ts"
    private const val MAX_CHARS = 6000

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                val text = header(app) + "thread: ${t.name}\n" + sw.toString().take(MAX_CHARS)
                File(app.filesDir, FILE).writeText(text)
            } catch (x: Throwable) {
                // never block the crash
            }
            previous?.uncaughtException(t, e)
        }
    }

    /** The saved report (once: it is deleted / marked seen), or null. Never throws. */
    fun takeReport(context: Context): String? {
        val app = context.applicationContext
        try {
            val f = File(app.filesDir, FILE)
            if (f.isFile) {
                val text = f.readText()
                f.delete()
                markExitsSeen(app)
                if (text.isNotBlank()) return text
            }
        } catch (e: Exception) {
            // fall through
        }
        return exitReport(app)
    }

    private fun header(context: Context): String {
        val ver = try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return "MeClean $ver · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
            "${Build.MANUFACTURER} ${Build.MODEL} · $time\n"
    }

    private fun markExitsSeen(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val am = context.getSystemService(ActivityManager::class.java) ?: return
            val last = am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_SEEN_EXIT, last.timestamp).apply()
        } catch (e: Exception) {
            // ignore
        }
    }

    /** Android 11+: a crash / native crash of the previous process that was not shown yet. */
    private fun exitReport(context: Context): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        return try {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val info = am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return null
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (info.timestamp <= prefs.getLong(KEY_SEEN_EXIT, 0L)) return null
            prefs.edit().putLong(KEY_SEEN_EXIT, info.timestamp).apply()
            val kind = when (info.reason) {
                ApplicationExitInfo.REASON_CRASH -> "crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                ApplicationExitInfo.REASON_ANR -> "ANR (ค้าง)"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "หน่วยความจำไม่พอ"
                else -> return null
            }
            // native crashes give a binary tombstone: only the ANR trace is text
            val trace = if (info.reason == ApplicationExitInfo.REASON_ANR) {
                try {
                    info.traceInputStream?.use { it.readBytes().decodeToString().take(MAX_CHARS) } ?: ""
                } catch (e: Exception) {
                    ""
                }
            } else {
                ""
            }
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(info.timestamp))
            header(context) + "exit: $kind · $time\n" + (info.description ?: "") + "\n" + trace
        } catch (e: Exception) {
            null
        }
    }
}
