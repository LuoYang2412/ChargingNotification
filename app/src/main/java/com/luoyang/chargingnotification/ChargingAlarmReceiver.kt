package com.luoyang.chargingnotification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock

const val ACTION_CHECK_BATTERY = "com.luoyang.chargingnotification.action.CHECK_BATTERY"

const val ALERT_INTERVAL_MS = 30_000L

const val ALERT_START_LEVEL = 80
internal const val FINE_POLL_MIN_LEVEL = 70
internal const val MEDIUM_POLL_MIN_LEVEL = 50
internal const val FINE_POLL_INTERVAL_MS = 30_000L
internal const val MEDIUM_POLL_INTERVAL_MS = 5 * 60_000L
internal const val COARSE_POLL_INTERVAL_MS = 10 * 60_000L

internal const val CONNECT_CHECK_DELAY_MS = 30_000L
internal const val INITIAL_CHECK_DELAY_MS = 30_000L

private const val CHECK_REQUEST_CODE = 300

class ChargingAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_POWER_DISCONNECTED -> {
                ChargingNotifier.cancelAlert(context)
                cancelCheck(context)
            }
            Intent.ACTION_POWER_CONNECTED -> scheduleCheck(context, CONNECT_CHECK_DELAY_MS)
            Intent.ACTION_BOOT_COMPLETED,
            ACTION_CHECK_BATTERY -> handleBatteryCheck(context)
        }
    }

    private fun handleBatteryCheck(context: Context) {
        val state = readBatteryState(context)
        if (state.plugged == 0) {
            ChargingNotifier.cancelAlert(context)
            cancelCheck(context)
            return
        }
        if (state.level >= ALERT_START_LEVEL) {
            ChargingNotifier.showAlert(context)
        }
        scheduleCheck(context, nextPollDelayMs(state.level))
    }

    companion object {

        fun scheduleInitialCheck(context: Context) {
            scheduleCheck(context, INITIAL_CHECK_DELAY_MS)
        }

        fun scheduleCheck(context: Context, delayMs: Long) {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val pending = buildPendingIntent(context)
            val triggerAt = SystemClock.elapsedRealtime() + delayMs
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    pending
                )
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    pending
                )
            }
        }

        fun cancelCheck(context: Context) {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            alarmManager.cancel(buildPendingIntent(context))
        }

        private fun buildPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, ChargingAlarmReceiver::class.java)
                .setAction(ACTION_CHECK_BATTERY)
            return PendingIntent.getBroadcast(
                context,
                CHECK_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }
    }
}

data class BatteryState(val plugged: Int, val level: Int)

fun readBatteryState(context: Context): BatteryState {
    val sticky = stickyBatteryIntent(context) ?: return BatteryState(0, -1)
    val plugged = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
    val rawLevel = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val level = if (rawLevel < 0) {
        -1
    } else {
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        rawLevel * 100 / scale
    }
    return BatteryState(plugged, level)
}

private fun stickyBatteryIntent(context: Context): Intent? {
    val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        context.registerReceiver(null, filter, Context.RECEIVER_NOT_EXPORTED)
    } else {
        @Suppress("DEPRECATION")
        context.registerReceiver(null, filter)
    }
}

fun nextPollDelayMs(level: Int): Long = when {
    level >= ALERT_START_LEVEL -> ALERT_INTERVAL_MS
    level >= FINE_POLL_MIN_LEVEL -> FINE_POLL_INTERVAL_MS
    level >= MEDIUM_POLL_MIN_LEVEL -> MEDIUM_POLL_INTERVAL_MS
    else -> COARSE_POLL_INTERVAL_MS
}