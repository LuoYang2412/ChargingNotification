package com.luoyang.chargingnotification

import android.Manifest
import android.app.AlarmManager
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.luoyang.chargingnotification.ui.theme.ChargingNotificationTheme

class MainActivity : ComponentActivity() {

    /** 监控开关状态：开启/关闭后即时驱动 UI 刷新 */
    private var monitoringEnabledState by mutableStateOf(false)
    private var notificationGranted by mutableStateOf(false)
    private var exactAlarmGranted by mutableStateOf(false)
    private var batteryOptimizationExempt by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        monitoringEnabledState = isMonitoringEnabled()
        refreshPermissionStates()
        setContent {
            ChargingNotificationTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MainScreen(
                        monitoringEnabled = monitoringEnabledState,
                        exactAlarmGranted = exactAlarmGranted,
                        batteryOptimizationExempt = batteryOptimizationExempt,
                        notificationGranted = notificationGranted,
                        onNotificationSettings = { openAppDetailSettings() },
                        onExactAlarmSettings = { openExactAlarmSettings() },
                        onBatteryOptimizationSettings = { openBatteryOptimizationSettings() },
                        onAutoStartSettings = { openAutoStartSettings() },
                        onToggleMonitoring = { toggleMonitoring() }
                    )
                }
            }
        }
        maybeStart()
        maybeSelfWatch()
        maybePromptBatteryOptimization()
        maybePromptAutoStart()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStates()
    }

    /** 从系统设置返回后重新读取权限状态，驱动界面即时刷新 */
    private fun refreshPermissionStates() {
        notificationGranted = isNotificationGranted()
        exactAlarmGranted = isExactAlarmGranted()
        batteryOptimizationExempt = isBatteryOptimizationExempt()
    }

    /** 打开应用即自检：只要监控未被禁用，就重建监控链（保活服务由充电状态驱动拉起） */
    private fun maybeSelfWatch() {
        if (!isMonitoringEnabled()) return
        ChargingAlarmReceiver.startWatching(this)
    }

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                maybePromptExactAlarm()
            } else {
                maybePromptNotificationSettings()
            }
        }

    private fun maybeStart() {
        if (!isNotificationGranted()) {
            if (!prefs().getBoolean(KEY_NOTIFICATION_REQUESTED, false)) {
                // 初次启动：先弹运行时授权请求
                prefs().edit { putBoolean(KEY_NOTIFICATION_REQUESTED, true) }
                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
            // 已请求过但未授权（被拒 / 不再询问）：引导去系统设置开启，并继续后续权限流程
            maybePromptNotificationSettings()
            maybePromptExactAlarm()
            return
        }
        maybePromptExactAlarm()
    }

    /** 首次被拒绝通知权限时弹一次引导，去系统设置手动开启（用标志防重复打扰） */
    private fun maybePromptNotificationSettings() {
        if (prefs().getBoolean(KEY_NOTIFICATION_SETTINGS_PROMPTED, false)) return
        prefs().edit { putBoolean(KEY_NOTIFICATION_SETTINGS_PROMPTED, true) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_notification_title))
            .setMessage(getString(R.string.dialog_notification_message))
            .setPositiveButton(getString(R.string.btn_go_grant)) { _, _ -> openAppDetailSettings() }
            .setNegativeButton(getString(R.string.btn_later), null)
            .show()
    }

    /** 首次检测到未授权精确闹钟时引导一次（用标志防重复打扰） */
    private fun maybePromptExactAlarm() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (prefs().getBoolean(KEY_EXACT_ALARM_PROMPTED, false)) return
        if (isExactAlarmGranted()) return
        prefs().edit { putBoolean(KEY_EXACT_ALARM_PROMPTED, true) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_exact_alarm_title))
            .setMessage(getString(R.string.dialog_exact_alarm_message))
            .setPositiveButton(getString(R.string.btn_go_grant)) { _, _ -> openExactAlarmSettings() }
            .setNegativeButton(getString(R.string.btn_later), null)
            .show()
    }

    /** 首次检测到可优化但未加入电池白名单时引导一次（用标志防重复打扰） */
    private fun maybePromptBatteryOptimization() {
        if (isBatteryOptimizationExempt()) return
        if (prefs().getBoolean(KEY_BATTERY_OPTIMIZATION_PROMPTED, false)) return
        prefs().edit { putBoolean(KEY_BATTERY_OPTIMIZATION_PROMPTED, true) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_battery_optimization_title))
            .setMessage(getString(R.string.dialog_battery_optimization_message))
            .setPositiveButton(getString(R.string.btn_go_grant)) { _, _ -> openBatteryOptimizationSettings() }
            .setNegativeButton(getString(R.string.btn_later), null)
            .show()
    }

    /** 是否已被系统免除电池优化（白名单内，Doze/App Standby 对其不再受限） */
    private fun isBatteryOptimizationExempt(): Boolean {
        return getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(packageName)
    }

    /** 通知权限是否已授权（Android 12L 及以下无需运行时授权，视为已开启） */
    private fun isNotificationGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    /** 首次提示一次“自启动/后台白名单”设置（国产 ROM 关键但无判定 API，仅引导） */
    private fun maybePromptAutoStart() {
        if (prefs().getBoolean(KEY_AUTO_START_PROMPTED, false)) return
        prefs().edit { putBoolean(KEY_AUTO_START_PROMPTED, true) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_auto_start_title))
            .setMessage(getString(R.string.dialog_auto_start_message))
            .setPositiveButton(getString(R.string.btn_go_grant)) { _, _ -> openAutoStartSettings() }
            .setNegativeButton(getString(R.string.btn_later), null)
            .show()
    }

    /** 跳转到系统“电池优化白名单”设置页（部分厂商可能无此入口，需兜底） */
    private fun openBatteryOptimizationSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    "package:$packageName".toUri()
                )
            )
        } catch (_: Exception) {
        }
    }

    /** 跳转到厂商“自启动/后台运行”设置页；识别不到厂商入口时兜底打开应用详情页 */
    private fun openAutoStartSettings() {
        openOemSettings(OEM_AUTO_START_ACTIVITIES)
    }

    /** 依次尝试跳转厂商设置页的显式组件，全部失败则回退到本应用详情页 */
    private fun openOemSettings(targets: List<Pair<String, String>>) {
        for ((pkg, cls) in targets) {
            try {
                val intent = Intent().apply {
                    component = ComponentName(pkg, cls)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        openAppDetailSettings()
    }

    /** 开启/关闭监控切换：启用或停用接收器，并让保活服务与监控通知状态即时同步 */
    private fun toggleMonitoring() {
        if (monitoringEnabledState) {
            disableMonitoring()
        } else {
            enableMonitoring()
        }
    }

    /** 开启监控：启用接收器、重建监控链；若当前正在充电则立即拉起保活服务，让监控状态通知马上出现 */
    private fun enableMonitoring() {
        setMonitoringEnabled(true)
        monitoringEnabledState = true
        ChargingAlarmReceiver.startWatching(this)
        if (ChargingAlarmReceiver.isChargingNow(this)) {
            ChargingMonitorService.ensureRunning(this)
        }
    }

    /** 关闭监控：停用接收器、取消监控链、停止保活服务（onDestroy 自动撤销监控状态通知）并撤销提醒 */
    private fun disableMonitoring() {
        setMonitoringEnabled(false)
        monitoringEnabledState = false
        ChargingMonitorService.stop(this)
        ChargingAlarmReceiver.cancelCheck(this)
        ChargingNotifier.cancel(this)
    }

    private fun setMonitoringEnabled(enabled: Boolean) {
        packageManager.setComponentEnabledSetting(
            ComponentName(this, ChargingAlarmReceiver::class.java),
            if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            },
            PackageManager.DONT_KILL_APP
        )
    }

    /** 接收器默认可用；仅在被显式停用时才视为关闭 */
    private fun isMonitoringEnabled(): Boolean {
        val state = packageManager.getComponentEnabledSetting(
            ComponentName(this, ChargingAlarmReceiver::class.java)
        )
        return state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    private fun isExactAlarmGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    /** 跳转到系统本应用信息页（通知权限的管理入口） */
    private fun openAppDetailSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:$packageName".toUri()
                )
            )
        } catch (_: Exception) {
        }
    }

    /** 跳转到系统“闹钟和提醒”特殊访问设置页（精确闹钟权限的管理入口） */
    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            Toast.makeText(
                this,
                getString(R.string.toast_no_exact_alarm_needed),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    "package:$packageName".toUri()
                )
            )
        } catch (_: Exception) {
        }
    }

    private fun prefs(): android.content.SharedPreferences =
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "main_activity"
        private const val KEY_NOTIFICATION_REQUESTED = "notification_permission_requested"
        private const val KEY_NOTIFICATION_SETTINGS_PROMPTED = "notification_settings_prompted"
        private const val KEY_EXACT_ALARM_PROMPTED = "exact_alarm_prompted"
        private const val KEY_BATTERY_OPTIMIZATION_PROMPTED = "battery_optimization_prompted"
        private const val KEY_AUTO_START_PROMPTED = "auto_start_prompted"

        /** 国内主流厂商“自启动/后台运行”设置页的显式组件（按猜中率从高到低排列，逐个尝试） */
        private val OEM_AUTO_START_ACTIVITIES = listOf(
            // MIUI / HyperOS
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
            // EMUI / HarmonyOS / 荣耀
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            // ColorOS（OPPO / 一加）
            "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
            "com.oplus.safecenter" to "com.oplus.safecenter.startupapp.StartupAppListActivity",
            // OriginOS / FuntouchOS（vivo / iQOO）
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
            // 三星
            "com.samsung.android.sm" to "com.samsung.android.sm.ui.battery.BatteryActivity"
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(
    monitoringEnabled: Boolean,
    exactAlarmGranted: Boolean,
    batteryOptimizationExempt: Boolean,
    notificationGranted: Boolean,
    onNotificationSettings: () -> Unit,
    onExactAlarmSettings: () -> Unit,
    onBatteryOptimizationSettings: () -> Unit,
    onAutoStartSettings: () -> Unit,
    onToggleMonitoring: () -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            MonitoringSwitch(
                monitoringEnabled = monitoringEnabled,
                onToggle = onToggleMonitoring
            )
            ActionButton(
                stringResource(
                    if (notificationGranted) R.string.status_notification_ok
                    else R.string.status_notification_missing
                ),
                onNotificationSettings
            )
            ActionButton(
                stringResource(
                    if (exactAlarmGranted) R.string.status_exact_alarm_ok
                    else R.string.status_exact_alarm_missing
                ),
                onExactAlarmSettings
            )
            ActionButton(
                stringResource(
                    if (batteryOptimizationExempt) R.string.status_battery_optimization_ok
                    else R.string.status_battery_optimization_missing
                ),
                onBatteryOptimizationSettings
            )
            ActionButton(stringResource(R.string.btn_auto_start_settings), onAutoStartSettings)
        }
    }
}

@Composable
private fun MonitoringSwitch(monitoringEnabled: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.label_monitoring),
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = monitoringEnabled,
            onCheckedChange = { onToggle() }
        )
    }
}

@Composable
private fun ActionButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
    ) {
        Text(text)
    }
}