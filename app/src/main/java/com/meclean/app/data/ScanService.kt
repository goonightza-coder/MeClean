package com.meclean.app.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.meclean.app.MainActivity
import com.meclean.app.MeCleanApp
import com.meclean.app.R
import com.meclean.app.model.ScanPhase
import com.meclean.app.model.ScanProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service whose only job is to keep the process alive (and show progress) while
 * ScanRepository runs the scan. It stops itself when the scan finishes.
 */
class ScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as MeCleanApp
        createChannel()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, buildProgress(app.scanRepo.progress.value), type)
        } catch (e: Exception) {
            // Android 12+ / daily time limit used up (15+): scan on without the notification
            stopSelf()
            return START_NOT_STICKY
        }

        watcher?.cancel()
        watcher = scope.launch {
            app.scanRepo.progress.collect { p ->
                when (p.phase) {
                    ScanPhase.DONE -> {
                        if (app.settings.state.value.notifyWhenDone) postDone(p)
                        stopForegroundAndSelf()
                    }
                    ScanPhase.CANCELLED, ScanPhase.ERROR, ScanPhase.IDLE -> stopForegroundAndSelf()
                    else -> notificationManager().notify(NOTIF_ID, buildProgress(p))
                }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+: a dataSync service may run 6 hours a day in the background. When the time is up
     * the system crashes the app unless the service stops at once. The scan keeps what it cached.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        watcher?.cancel()
        stopForegroundAndSelf()
    }

    private fun stopForegroundAndSelf() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(NOTIFICATION_SERVICE) as NotificationManager

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.scan_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            notificationManager().createNotificationChannel(ch)
        }
    }

    private fun openAppIntent(): PendingIntent {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun buildProgress(p: ScanProgress): Notification {
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("กำลังสแกนหาไฟล์ซ้ำ")
            .setContentIntent(openAppIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (p.total > 0) {
            b.setContentText("${p.done} / ${p.total} · พบ ${p.groupsFound} กลุ่ม")
            b.setProgress(p.total, p.done.coerceAtMost(p.total), false)
        } else {
            b.setContentText("กำลังเตรียมข้อมูล")
            b.setProgress(0, 0, true)
        }
        return b.build()
    }

    private fun postDone(p: ScanProgress) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val n = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("สแกนเสร็จแล้ว")
            .setContentText("พบ ${p.groupsFound} กลุ่ม ล้างได้ประมาณ ${formatBytes(p.savableBytes)}")
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        notificationManager().notify(DONE_ID, n)
    }

    companion object {
        private const val CHANNEL_ID = "scan"
        private const val NOTIF_ID = 1
        private const val DONE_ID = 2
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(java.util.Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(java.util.Locale.US, "%.1f MB", mb)
    return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
}
