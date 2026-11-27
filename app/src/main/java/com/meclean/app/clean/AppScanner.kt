package com.meclean.app.clean

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One installed app as shown in "แอปในเครื่อง". Sizes are -1 when Android did not give them. */
data class AppEntry(
    val packageName: String,
    val label: String,
    val appBytes: Long,
    val dataBytes: Long,
    val cacheBytes: Long,
    /** Last time the app was in the foreground (0 = not in the usage history, i.e. a long time). */
    val lastUsedMs: Long,
    val installedMs: Long,
) {
    val totalBytes: Long get() = appBytes.coerceAtLeast(0L) + dataBytes.coerceAtLeast(0L)
}

/**
 * Sizes and last use of the user's apps (needs "Usage access", PACKAGE_USAGE_STATS, which the
 * user turns on in Settings). System apps without an update and MeClean itself are left out.
 * Android does not let an app clear another app's cache or uninstall it silently: the UI opens
 * the system pages for that ([detailsIntent], [uninstallIntent]).
 */
class AppScanner(context: Context) {
    private val ctx = context.applicationContext
    private val pm = ctx.packageManager

    suspend fun scan(): List<AppEntry> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val lastUsed = lastUsedMap(now)
        val ssm = ctx.getSystemService(StorageStatsManager::class.java)
        val user = Process.myUserHandle()
        val out = ArrayList<AppEntry>()
        @Suppress("DEPRECATION")
        val apps: List<ApplicationInfo> = try {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                pm.getInstalledApplications(0)
            }
        } catch (e: Exception) {
            emptyList()
        }
        for (ai in apps) {
            currentCoroutineContext().ensureActive()
            try {
                val pkg = ai.packageName ?: continue
                if (pkg == ctx.packageName) continue
                val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
                val updated = ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
                if (system && !updated) continue
                if (pm.getLaunchIntentForPackage(pkg) == null && system) continue
                var appB = -1L
                var dataB = -1L
                var cacheB = -1L
                if (ssm != null) {
                    try {
                        val st = ssm.queryStatsForPackage(ai.storageUuid ?: StorageManager.UUID_DEFAULT, pkg, user)
                        appB = st.appBytes
                        cacheB = st.cacheBytes
                        dataB = st.dataBytes // includes the cache
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // no usage access / not found: sizes stay unknown
                    }
                }
                val installed = try {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0).firstInstallTime
                } catch (e: Exception) {
                    0L
                }
                val label = try {
                    pm.getApplicationLabel(ai).toString()
                } catch (e: Exception) {
                    pkg
                }
                out.add(AppEntry(pkg, label, appB, dataB, cacheB, lastUsed[pkg] ?: 0L, installed))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // skip this app
            }
        }
        out.sortedByDescending { it.totalBytes }
    }

    private fun lastUsedMap(now: Long): Map<String, Long> {
        val out = HashMap<String, Long>()
        try {
            val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return out
            val stats = usm.queryAndAggregateUsageStats(now - YEAR_MS, now) ?: return out
            for ((pkg, s) in stats) {
                if (s.lastTimeUsed > 0L) out[pkg] = s.lastTimeUsed
            }
        } catch (e: Exception) {
            // no usage access
        }
        return out
    }

    companion object {
        private const val YEAR_MS = 365L * 86_400_000L

        /** "Usage access" is on for MeClean. */
        fun hasUsageAccess(context: Context): Boolean = try {
            val ops = context.getSystemService(AppOpsManager::class.java)
            val mode = if (Build.VERSION.SDK_INT >= 29) {
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION")
                ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) {
            false
        }

        /** Opens the "Usage access" settings page; false when no screen handles it. */
        fun openUsageSettings(context: Context): Boolean {
            val tries = listOf(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:" + context.packageName)),
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
            )
            for (i in tries) {
                try {
                    context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return true
                } catch (e: Exception) {
                    // next
                }
            }
            return false
        }

        /** System "App info" page (Storage -> Clear cache is there). */
        fun detailsIntent(pkg: String): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** System uninstall dialog; the user confirms there. */
        @Suppress("DEPRECATION")
        fun uninstallIntent(pkg: String): Intent =
            Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
