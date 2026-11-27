package com.meclean.app.data

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.meclean.app.MainActivity
import com.meclean.app.MeCleanApp
import java.util.Calendar

/**
 * Weekly reminder. Uses an inexact repeating alarm (no exact-alarm permission needed, so the
 * system may deliver it a little late to save battery). It does not scan in the background:
 * it only counts photos / videos added since the last scan, which is cheap.
 */
object Reminder {
    private const val CHANNEL_ID = "weekly"
    private const val NOTIF_ID = 42
    const val ACTION = "com.meclean.app.WEEKLY_REMINDER"

    private fun pending(context: Context): PendingIntent {
        val i = Intent(context, ReminderReceiver::class.java).setAction(ACTION)
        return PendingIntent.getBroadcast(
            context, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** Applies the current settings: schedules or cancels the alarm. Safe to call often. */
    fun apply(context: Context) {
        val app = context.applicationContext as MeCleanApp
        val s = app.settings.state.value
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = pending(context)
        am.cancel(pi)
        if (!s.reminderEnabled) return
        val next = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_WEEK, s.reminderDay)
            set(Calendar.HOUR_OF_DAY, s.reminderHour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        while (next.timeInMillis <= System.currentTimeMillis()) next.add(Calendar.DAY_OF_YEAR, 7)
        try {
            am.setInexactRepeating(AlarmManager.RTC, next.timeInMillis, AlarmManager.INTERVAL_DAY * 7, pi)
        } catch (e: Exception) {
            // alarm limits reached on some devices: no reminder rather than a crash
        }
    }

    /** Photos + videos added after [sinceMs]. */
    private fun countNew(context: Context, sinceMs: Long): Int {
        return try {
            val sel = "(" + MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE +
                " OR " + MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO +
                ") AND " + MediaStore.Files.FileColumns.DATE_ADDED + ">?"
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns._ID), sel, arrayOf((sinceMs / 1000L).toString()), null,
            )?.use { it.count } ?: 0
        } catch (e: Exception) {
            0
        }
    }

    fun post(context: Context) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val app = context.applicationContext as MeCleanApp
        val last = app.settings.lastScanMs
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "เตือนประจำสัปดาห์", NotificationManager.IMPORTANCE_DEFAULT))
        val text = if (last <= 0L) {
            "ยังไม่เคยสแกน แตะเพื่อหารูป วิดีโอ และไฟล์ซ้ำ"
        } else {
            val n = countNew(context, last)
            if (n > 0) "มีรูปและวิดีโอใหม่ $n รายการตั้งแต่สแกนล่าสุด แตะเพื่อสแกน"
            else "ถึงเวลาตรวจรูป วิดีโอ และไฟล์ซ้ำประจำสัปดาห์"
        }.let { base ->
            // junk found by the last device-cleaning scan (only a hint, files may have changed since)
            val junk = app.settings.cleanJunkBytes
            if (app.settings.cleanScannedMs > 0L && junk >= 50L * 1024L * 1024L) {
                "$base\nขยะที่พบครั้งล่าสุด ${formatBytes(junk)} · แตะเพื่อทำความสะอาดเครื่อง"
            } else {
                base
            }
        }
        val open = PendingIntent.getActivity(
            context, 8, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("MeClean")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(NOTIF_ID, n)
        } catch (e: SecurityException) {
        }
    }
}

/** Receives the weekly alarm, and re-arms it after a reboot or an app update. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Reminder.ACTION -> Reminder.post(context)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Reminder.apply(context)
        }
    }
}
