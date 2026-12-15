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

/** 到达 80% 后的提醒间隔：30 秒重复一次响铃震动 */
const val ALERT_INTERVAL_MS = 30_000L

const val ALERT_START_LEVEL = 80
/** 距离 80% 越近，轮询越精细；越远，轮询越粗 */
internal const val FINE_POLL_MIN_LEVEL = 70
internal const val MEDIUM_POLL_MIN_LEVEL = 50
internal const val FINE_POLL_INTERVAL_MS = 30_000L
internal const val MEDIUM_POLL_INTERVAL_MS = 5 * 60_000L
internal const val COARSE_POLL_INTERVAL_MS = 10 * 60_000L

/** 前台服务负责精细轮询；闹钟退化为看门狗，周期性兜底拉起（进程被杀后也能恢复提醒链路） */
internal const val WATCHDOG_INTERVAL_MS = 5 * 60_000L

private const val CHECK_REQUEST_CODE = 300

/**
 * 充电状态检查器与看门狗。
 *
 * 未充电时不占资源；插入充电器（POWER_CONNECTED）/ 开机（BOOT_COMPLETED）时做单次检查，
 * 正在充电则拉起前台服务（由服务内轮询负责精细提醒），并按看门狗间隔重排兜底。
 * 拔出电源（POWER_DISCONNECTED）撤通知、停服务并取消看门狗。
 */
class ChargingAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_POWER_DISCONNECTED -> {
                // 拔出充电器：撤下通知、取消遗留闹钟，并停止保活服务，恢复闲置
                try {
                    ChargingNotifier.cancel(context)
                    cancelCheck(context)
                    ChargingMonitorService.stop(context)
                } catch (_: Exception) {
                }
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_POWER_CONNECTED,
            ACTION_CHECK_BATTERY -> {
                try {
                    checkAndRun(context)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun checkAndRun(context: Context) {
        val state = readBatteryState(context)
        val charging = state.plugged != 0

        if (!charging) {
            // 未充电：撤下通知、停止服务、取消看门狗，恢复闲置
            ChargingNotifier.cancel(context)
            ChargingMonitorService.stop(context)
            cancelCheck(context)
            return
        }

        // 正在充电：拉起前台服务，由服务内轮询循环负责精细提醒；本接收器按看门狗间隔重排兜底
        try {
            ChargingMonitorService.ensureRunning(context)
        } catch (_: Exception) {
        }
        scheduleCheck(context, WATCHDOG_INTERVAL_MS)
    }

    companion object {

        /** 首次启动/开机时调用：立即安排一次初始检查（若未充电则自动终止） */
        fun startWatching(context: Context) {
            scheduleCheck(context, FINE_POLL_INTERVAL_MS)
        }

        /** 读取当前是否正在充电（供 UI “开启监控”时及时拉起保活服务，让监控通知即时出现） */
        fun isChargingNow(context: Context): Boolean = readBatteryState(context).plugged != 0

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

        /** 取消已排程的检查闹钟（拔出充电器 / 停止监控时调用） */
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

/** 电量读数结果：plugged 为充电类型（0 表示未充电），level 为电量百分比 */
data class BatteryState(val plugged: Int, val level: Int)

/** 读取一次粘性电量广播，同时取出充电状态与电量百分比 */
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

/** 依据当前电量计算下一次轮询间隔（供前台服务轮询循环复用） */
fun nextPollDelayMs(level: Int): Long = when {
    level >= ALERT_START_LEVEL -> ALERT_INTERVAL_MS
    level >= FINE_POLL_MIN_LEVEL -> FINE_POLL_INTERVAL_MS
    level >= MEDIUM_POLL_MIN_LEVEL -> MEDIUM_POLL_INTERVAL_MS
    else -> COARSE_POLL_INTERVAL_MS
}