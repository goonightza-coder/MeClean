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
            val last = am.getHistoricalProcessExitReasons(context.packageName, 0, 8).maxByOrNull { it.timestamp } ?: return
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_SEEN_EXIT, last.timestamp).apply()
        } catch (e: Exception) {
            // ignore
        }
    }

    /** Android 11+: the newest crash / native crash / ANR of an earlier process not shown yet. */
    private fun exitReport(context: Context): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        return try {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val seen = prefs.getLong(KEY_SEEN_EXIT, 0L)
            val all = am.getHistoricalProcessExitReasons(context.packageName, 0, 8)
            val newest = all.maxOfOrNull { it.timestamp } ?: return null
            if (newest > seen) prefs.edit().putLong(KEY_SEEN_EXIT, newest).apply()
            // background kills by the system (low memory etc.) are normal and not reported
            val info = all.filter {
                it.timestamp > seen && (
                    it.reason == ApplicationExitInfo.REASON_CRASH ||
                        it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                        it.reason == ApplicationExitInfo.REASON_ANR
                    )
            }.maxByOrNull { it.timestamp } ?: return null
            val kind = when (info.reason) {
                ApplicationExitInfo.REASON_CRASH -> "crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                else -> "ANR (ค้าง)"
            }
            val trace = try {
                when {
                    info.reason == ApplicationExitInfo.REASON_ANR ->
                        info.traceInputStream?.use { it.readBytes().decodeToString().take(MAX_CHARS) } ?: ""
                    // API 31+: a binary tombstone; its readable strings name the library / function
                    info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE && Build.VERSION.SDK_INT >= 31 ->
                        info.traceInputStream?.use { printable(it.readBytes()) } ?: ""
                    else -> ""
                }
            } catch (e: Exception) {
                ""
            }
            val apk = com.meclean.app.clean.ApkProbe.crashedPath(context)
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(info.timestamp))
            header(context) + "exit: $kind · $time\n" + (info.description ?: "") + "\n" +
                (if (apk != null) "apk: $apk\n" else "") + trace
        } catch (e: Exception) {
            null
        }
    }

    /** Runs of 6+ printable ASCII characters, one per line, capped. */
    private fun printable(bytes: ByteArray): String {
        val out = StringBuilder()
        val run = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 0x20..0x7E) {
                run.append(c.toChar())
            } else {
                if (run.length >= 6) out.append(run).append('\n')
                run.setLength(0)
                if (out.length > MAX_CHARS) break
            }
        }
        if (run.length >= 6) out.append(run)
        return out.toString().take(MAX_CHARS)
    }
}
