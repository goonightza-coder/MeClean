package com.meclean.app.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.meclean.app.MainActivity
import com.meclean.app.MeCleanApp
import com.meclean.app.face.PeoplePhase
import com.meclean.app.face.PeopleProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the process alive and the processor awake while PeopleRepository looks for faces, which can
 * take long the first time. Shows the progress and stops itself at the end.
 */
class PeopleService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repo = (application as MeCleanApp).people
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "ค้นหาคนในรูป", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            ServiceCompat.startForeground(this, ID, notification(repo.progress.value), type)
        } catch (e: Exception) {
            stopSelf() // the search goes on while the app is open
            return START_NOT_STICKY
        }
        watcher?.cancel()
        watcher = scope.launch {
            repo.progress.collect { p ->
                if (p.running) {
                    stayAwake()
                    manager.notify(ID, notification(p))
                } else {
                    end()
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Renewed with every progress step, so it can never outlive a search that hangs by much. */
    private fun stayAwake() {
        val w = awake ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeClean:people").also { it.setReferenceCounted(false); awake = it }
        w.acquire(5 * 60_000L)
    }

    /** Android 15+: 6 hours a day are over. What was found is saved; the next start goes on from there. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as MeCleanApp).people.stop()
        end()
    }

    private fun end() {
        watcher?.cancel()
        awake?.let { if (it.isHeld) it.release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        awake?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(p: PeopleProgress): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("กำลังค้นหาคนในรูป")
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (p.phase == PeoplePhase.FACES && p.total > 0) {
            b.setContentText("${p.done} / ${p.total} รูป · พบ ${p.faces} ใบหน้า").setProgress(p.total, p.done, false)
        } else {
            b.setContentText(if (p.phase == PeoplePhase.GROUPING) "กำลังแยกแต่ละคน" else "กำลังเตรียมข้อมูล").setProgress(0, 0, true)
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL = "people"
        private const val ID = 3

        /** Only while the app is on screen: Android 12+ refuses it from the background. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, PeopleService::class.java))
            } catch (e: Exception) {
                // the search still runs; only the notification and keep-alive are missing
            }
        }
    }
}
