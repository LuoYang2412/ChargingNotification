package com.luoyang.chargingnotification

import android.Manifest
import android.app.AlarmManager
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.luoyang.chargingnotification.ui.theme.ChargingNotificationTheme
import com.luoyang.chargingnotification.ui.theme.OnWarningAmber
import com.luoyang.chargingnotification.ui.theme.SuccessGreen
import com.luoyang.chargingnotification.ui.theme.WarningAmber

class MainActivity : ComponentActivity() {

    /** 以接收器启用状态为持久化依据 */
    private var monitoringActive by mutableStateOf(false)
    private var notificationGranted by mutableStateOf(false)
    private var exactAlarmGranted by mutableStateOf(false)
    private var batteryOptimizationExempt by mutableStateOf(false)
    private var powerReceiver: ChargingAlarmReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        monitoringActive = isMonitoringActive()
        refreshPermissionStates()
        setContent {
            ChargingNotificationTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MainScreen(
                        monitoringActive = monitoringActive,
                        exactAlarmGranted = exactAlarmGranted,
                        batteryOptimizationExempt = batteryOptimizationExempt,
                        notificationGranted = notificationGranted,
                        onNotificationSettings = { openAppDetailSettings() },
                        onExactAlarmSettings = { openExactAlarmSettings() },
                        onBatteryOptimizationSettings = { openBatteryOptimizationSettings() },
                        onAutoStartSettings = { openAutoStartSettings() },
                        onStopMonitoring = { stopMonitoring() },
                        onStartMonitoring = { startMonitoring() }
                    )
                }
            }
        }
        maybeStart()
        if (monitoringActive) {
            activateMonitoring()
        }
        maybePromptBatteryOptimization()
        maybePromptAutoStart()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStates()
        if (monitoringActive) {
            registerPowerReceiver()
        }
    }

    override fun onDestroy() {
        unregisterPowerReceiver()
        super.onDestroy()
    }

    /** 回到前台时刷新权限状态 */
    private fun refreshPermissionStates() {
        notificationGranted = isNotificationGranted()
        exactAlarmGranted = isExactAlarmGranted()
        batteryOptimizationExempt = isBatteryOptimizationExempt()
    }

    /** 读取监听开关：接收器启用状态，重启后仍保留 */
    private fun isMonitoringActive(): Boolean {
        val state = packageManager.getComponentEnabledSetting(
            ComponentName(this, ChargingAlarmReceiver::class.java)
        )
        return state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
                state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
    }

    /** 开启监听：启用接收器并安排首次检查 */
    private fun activateMonitoring() {
        setReceiverEnabled(true)
        registerPowerReceiver()
        ChargingAlarmReceiver.scheduleInitialCheck(this)
    }

    private fun startMonitoring() {
        monitoringActive = true
        activateMonitoring()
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
                // 首次启动：请求通知权限
                prefs().edit { putBoolean(KEY_NOTIFICATION_REQUESTED, true) }
                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
            // 曾被拒绝：引导去系统设置开启
            maybePromptNotificationSettings()
            maybePromptExactAlarm()
            return
        }
        maybePromptExactAlarm()
    }

    /** 仅首次弹引导，指引去系统设置开启通知 */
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

    /** 仅首次弹引导，开通精确闹钟权限 */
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

    /** 仅首次弹引导，加入电池优化白名单 */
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

    /** 是否已加入电池优化白名单 */
    private fun isBatteryOptimizationExempt(): Boolean {
        return getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(packageName)
    }

    /** TIRAMISU 以下无需运行时通知权限 */
    private fun isNotificationGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    /** 国产 ROM 需手动设置自启动，仅首次引导（无判定 API） */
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

    /** 跳转系统设置页，由用户手动选择（不直接请求豁免） */
    private fun openBatteryOptimizationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Exception) {
        }
    }

    /** 跳转厂商自启动设置页，无入口时回退应用详情页 */
    private fun openAutoStartSettings() {
        openOemSettings(OEM_AUTO_START_ACTIVITIES)
    }

    /** 逐个尝试厂商入口，全部失败则打开应用详情页 */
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

    /** 停止监听：停用接收器、取消检查并撤销提醒 */
    private fun stopMonitoring() {
        setReceiverEnabled(false)
        monitoringActive = false
        unregisterPowerReceiver()
        ChargingAlarmReceiver.cancelCheck(this)
        ChargingNotifier.cancelAlert(this)
        Toast.makeText(this, getString(R.string.toast_monitoring_stopped), Toast.LENGTH_SHORT).show()
    }

    private fun registerPowerReceiver() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        if (powerReceiver != null) return
        val receiver = ChargingAlarmReceiver()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        powerReceiver = receiver
    }

    private fun unregisterPowerReceiver() {
        val receiver = powerReceiver ?: return
        powerReceiver = null
        unregisterReceiver(receiver)
    }

    private fun setReceiverEnabled(enabled: Boolean) {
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

    private fun isExactAlarmGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    /** 跳转本应用系统设置页 */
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

    /** 跳转系统“闹钟和提醒”设置页 */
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

        /** 主流厂商自启动设置页组件，优先度从高到低 */
        private val OEM_AUTO_START_ACTIVITIES = listOf(
            // 小米 / 红米
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
            // 华为 / 荣耀
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            // OPPO / 一加
            "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
            "com.oplus.safecenter" to "com.oplus.safecenter.startupapp.StartupAppListActivity",
            // vivo / iQOO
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
    monitoringActive: Boolean,
    exactAlarmGranted: Boolean,
    batteryOptimizationExempt: Boolean,
    notificationGranted: Boolean,
    onNotificationSettings: () -> Unit,
    onExactAlarmSettings: () -> Unit,
    onBatteryOptimizationSettings: () -> Unit,
    onAutoStartSettings: () -> Unit,
    onStopMonitoring: () -> Unit,
    onStartMonitoring: () -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            StatusCard(monitoringActive = monitoringActive)
            ToggleButton(
                active = monitoringActive,
                onStop = onStopMonitoring,
                onStart = onStartMonitoring
            )
            PermissionCard(
                notificationGranted = notificationGranted,
                exactAlarmGranted = exactAlarmGranted,
                batteryOptimizationExempt = batteryOptimizationExempt,
                onNotificationSettings = onNotificationSettings,
                onExactAlarmSettings = onExactAlarmSettings,
                onBatteryOptimizationSettings = onBatteryOptimizationSettings,
                onAutoStartSettings = onAutoStartSettings
            )
        }
    }
}

@Composable
private fun StatusCard(monitoringActive: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (monitoringActive) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(
                            if (monitoringActive) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline
                        )
                )
                Text(
                    text = stringResource(
                        if (monitoringActive) R.string.status_monitoring_active
                        else R.string.status_monitoring_stopped
                    ),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = stringResource(
                    if (monitoringActive) R.string.status_monitoring_hint
                    else R.string.status_monitoring_hint_stopped
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ToggleButton(active: Boolean, onStop: () -> Unit, onStart: () -> Unit) {
    Button(
        onClick = if (active) onStop else onStart,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        shape = RoundedCornerShape(16.dp),
        colors = if (active) {
            ButtonDefaults.buttonColors(
                containerColor = WarningAmber,
                contentColor = OnWarningAmber
            )
        } else {
            ButtonDefaults.buttonColors()
        }
    ) {
        Text(
            text = stringResource(
                if (active) R.string.btn_stop_monitoring else R.string.btn_start_monitoring
            ),
            style = MaterialTheme.typography.titleMedium
        )
    }
}

@Composable
private fun PermissionCard(
    notificationGranted: Boolean,
    exactAlarmGranted: Boolean,
    batteryOptimizationExempt: Boolean,
    onNotificationSettings: () -> Unit,
    onExactAlarmSettings: () -> Unit,
    onBatteryOptimizationSettings: () -> Unit,
    onAutoStartSettings: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.section_settings),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 8.dp)
            )
            PermissionItem(
                title = stringResource(R.string.title_notification),
                granted = notificationGranted,
                onClick = onNotificationSettings
            )
            PermissionItem(
                title = stringResource(R.string.title_exact_alarm),
                granted = exactAlarmGranted,
                onClick = onExactAlarmSettings
            )
            PermissionItem(
                title = stringResource(R.string.title_battery_optimization),
                granted = batteryOptimizationExempt,
                onClick = onBatteryOptimizationSettings
            )
            PermissionItem(
                title = stringResource(R.string.title_auto_start),
                granted = null,
                onClick = onAutoStartSettings
            )
        }
    }
}

@Composable
private fun PermissionItem(title: String, granted: Boolean?, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(statusDotColor(granted))
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f)
        )
        StatusBadge(granted = granted)
    }
}

@Composable
private fun statusDotColor(granted: Boolean?): Color = when (granted) {
    true -> SuccessGreen
    false -> WarningAmber
    null -> MaterialTheme.colorScheme.primary
}

@Composable
private fun StatusBadge(granted: Boolean?) {
    val (textRes, color) = when (granted) {
        true -> R.string.badge_granted to SuccessGreen
        false -> R.string.badge_missing to WarningAmber
        null -> R.string.badge_action to MaterialTheme.colorScheme.primary
    }
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.labelMedium,
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.15f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    )
}