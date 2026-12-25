package com.luoyang.chargingnotification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val ALERT_CHANNEL_ID = "charging_alert_v2"
const val ALERT_NOTIFICATION_ID = 1

object ChargingNotifier {

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                ALERT_CHANNEL_ID,
                context.getString(R.string.alert_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.alert_channel_description)
            }
        )
    }

    fun showAlert(context: Context) {
        createChannels(context)
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val title = context.getString(R.string.alert_title)
        val text = context.getString(R.string.alert_text)
        val textWithTime = context.getString(R.string.alert_text_with_time, text, time)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, ALERT_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
                .setPriority(Notification.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_SOUND or Notification.DEFAULT_VIBRATE)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(textWithTime)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setWhen(System.currentTimeMillis())
            .build()
        context.getSystemService(NotificationManager::class.java)
            .notify(ALERT_NOTIFICATION_ID, notification)
    }

    fun cancelAlert(context: Context) {
        context.getSystemService(NotificationManager::class.java)
            .cancel(ALERT_NOTIFICATION_ID)
    }
}