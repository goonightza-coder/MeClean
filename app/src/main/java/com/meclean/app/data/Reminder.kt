package com.meclean.app.data

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** The weekly reminder was removed in 1.6: cancels the alarm an older version may have set. */
object Reminder {
    fun cancelOld(context: Context) {
        val i = Intent("com.meclean.app.WEEKLY_REMINDER")
            .setClassName(context, "com.meclean.app.data.ReminderReceiver")
        val pi = PendingIntent.getBroadcast(context, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
        if (pi != null) {
            context.getSystemService(AlarmManager::class.java)?.cancel(pi)
            pi.cancel()
        }
        context.getSystemService(NotificationManager::class.java)?.deleteNotificationChannel("weekly")
    }
}
