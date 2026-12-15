package com.luoyang.chargingnotification

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * 充电监控的前台服务：进程存活时承担精细轮询与提醒。
 *
 * 以低优先级静音通知常驻前台保证进程存活，并在服务内用 Handler 循环按电量分档
 * 轮询电量：到达 80% 触发提醒，拔出充电器自动停止。闹钟退化为看门狗兜底，
 * 仅在进程被杀后周期性重新拉起本服务，恢复轮询链路。
 */
class ChargingMonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())

    private val pollRunnable = object : Runnable {
        override fun run() {
            pollOnce()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        startPolling()
        return START_STICKY
    }

    private fun startForegroundCompat() {
        ChargingNotifier.createChannels(this)
        val notification = ChargingNotifier.monitoringNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                MONITORING_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(MONITORING_NOTIFICATION_ID, notification)
        }
    }

    /** 启动服务内轮询循环：立即执行一次，之后按电量分档间隔自调度 */
    private fun startPolling() {
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
    }

    private fun stopPolling() {
        handler.removeCallbacks(pollRunnable)
    }

    /** 单次轮询：读取电量、判断充电状态、到达 80% 提醒，并按结果自调度下一次 */
    private fun pollOnce() {
        val state = readBatteryState(this)
        if (state.plugged == 0) {
            // 未充电：撤下提醒、取消看门狗并停止服务，恢复闲置
            ChargingNotifier.cancel(this)
            ChargingAlarmReceiver.cancelCheck(this)
            stopSelf()
            return
        }
        if (state.level >= ALERT_START_LEVEL) {
            ChargingNotifier.alert(this)
        }
        scheduleNext(state.level)
    }

    private fun scheduleNext(level: Int) {
        handler.postDelayed(pollRunnable, nextPollDelayMs(level))
    }

    override fun onDestroy() {
        stopPolling()
        ChargingNotifier.cancelMonitoring(this)
        super.onDestroy()
    }

    companion object {

        fun ensureRunning(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, ChargingMonitorService::class.java)
                )
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ChargingMonitorService::class.java))
        }
    }
}