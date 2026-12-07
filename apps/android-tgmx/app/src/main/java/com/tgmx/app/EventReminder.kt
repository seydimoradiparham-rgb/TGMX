package com.tgmx.app

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

object EventReminderScheduler {
    fun schedule(context: Context, eventId: String, title: String, atMillis: Long) {
        if (atMillis <= System.currentTimeMillis()) return
        val intent = Intent(context, EventReminderReceiver::class.java)
            .putExtra("eventId", eventId)
            .putExtra("title", title)
        val pending = PendingIntent.getBroadcast(
            context, eventId.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
    }
}

class EventReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "tgmx_event_reminders"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "یادآور رویدادها", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val title = intent.getStringExtra("title") ?: "رویداد TGMX"
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("یادآوری رویداد")
            .setContentText(title)
            .setAutoCancel(true)
            .build()
        manager.notify(intent.getStringExtra("eventId")?.hashCode() ?: System.currentTimeMillis().toInt(), notification)
    }
}
