package com.meclean.app.clean

import android.content.Context
import java.io.File

/**
 * Breadcrumb around the native APK parser: the path is written before parsing and removed after.
 * If the app dies while parsing, the file survives; the next scan ([recover]) moves that path to a
 * "never parse again" list, so one broken APK cannot crash every scan. Never throws.
 */
object ApkProbe {
    private const val FILE = "apk_probe.txt"
    private const val PREFS = "apk_probe"
    private const val KEY_BAD = "bad"
    private const val KEY_LAST = "last_bad"

    @Volatile private var bad: Set<String>? = null

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun begin(c: Context, path: String) {
        try {
            File(c.applicationContext.filesDir, FILE).writeText(path)
        } catch (e: Exception) {
            // best effort
        }
    }

    fun end(c: Context) {
        try {
            File(c.applicationContext.filesDir, FILE).delete()
        } catch (e: Exception) {
            // best effort
        }
    }

    fun recover(c: Context) {
        try {
            val f = File(c.applicationContext.filesDir, FILE)
            if (f.isFile) {
                val path = f.readText().trim()
                f.delete()
                if (path.isNotEmpty()) {
                    val set = HashSet(prefs(c).getStringSet(KEY_BAD, emptySet()) ?: emptySet())
                    set.add(path)
                    prefs(c).edit().putStringSet(KEY_BAD, set).putString(KEY_LAST, path).apply()
                }
            }
            bad = HashSet(prefs(c).getStringSet(KEY_BAD, emptySet()) ?: emptySet())
        } catch (e: Exception) {
            bad = emptySet()
        }
    }

    fun isBad(c: Context, path: String): Boolean {
        val b = bad ?: run { recover(c); bad } ?: return false
        return path in b
    }

    /** The APK being parsed when the app died (for the crash report), or null. */
    fun crashedPath(c: Context): String? = try {
        val f = File(c.applicationContext.filesDir, FILE)
        if (f.isFile) f.readText().trim().ifEmpty { null } else prefs(c).getString(KEY_LAST, null)
    } catch (e: Exception) {
        null
    }
}
