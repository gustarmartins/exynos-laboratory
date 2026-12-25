package com.mekki.exynos2200.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.mekki.exynos2200.MonitorNotifications
import com.mekki.exynos2200.PerfMonitorService
import com.mekki.exynos2200.R

internal fun isIgnoringBatteryOptimizations(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)
        ?.isIgnoringBatteryOptimizations(context.packageName) == true

@SuppressLint("BatteryLife")
internal fun batteryOptimizationIntent(context: Context): Intent =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        .setData(Uri.parse("package:${context.packageName}"))

internal fun requestUnrestrictedBattery(context: Context) {
    if (isIgnoringBatteryOptimizations(context)) return
    runCatching { context.startActivity(batteryOptimizationIntent(context)) }
        .onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
}

private fun needsNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

@Composable
internal fun notificationPermissionRequest(onResult: () -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onResult() }
    return {
        if (needsNotificationPermission(context)) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Composable
internal fun MonitorSettings() {
    val context = LocalContext.current
    val prefs = remember(context) { PerfMonitorService.preferences(context) }
    var enabled by remember { mutableStateOf(PerfMonitorService.enabled(context)) }
    var canNotify by remember { mutableStateOf(MonitorNotifications.canShowAlerts(context)) }
    var unrestrictedBattery by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var pendingBatteryPrompt by remember { mutableStateOf(false) }
    val requestPermission = notificationPermissionRequest {
        canNotify = MonitorNotifications.canShowAlerts(context)
        if (pendingBatteryPrompt) {
            pendingBatteryPrompt = false
            requestUnrestrictedBattery(context)
        }
    }
    LifecycleResumeEffect(context) {
        enabled = PerfMonitorService.enabled(context)
        canNotify = MonitorNotifications.canShowAlerts(context)
        unrestrictedBattery = isIgnoringBatteryOptimizations(context)
        onPauseOrDispose { }
    }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == PerfMonitorService.ENABLED) enabled = PerfMonitorService.enabled(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.monitor_title), modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall)
            Switch(checked = enabled, onCheckedChange = { on ->
                if (!PerfMonitorService.setEnabled(context, on)) {
                    Toast.makeText(context, R.string.monitor_start_failed, Toast.LENGTH_LONG).show()
                } else if (on) {
                    if (needsNotificationPermission(context)) {
                        pendingBatteryPrompt = true
                        requestPermission()
                    } else {
                        requestUnrestrictedBattery(context)
                    }
                }
                enabled = PerfMonitorService.enabled(context)
            })
        }
        Text(stringResource(R.string.monitor_description), style = MaterialTheme.typography.bodySmall)
        if (!canNotify) TextButton(onClick = {
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }) { Text(stringResource(R.string.monitor_notification_settings)) }
        if (enabled && !unrestrictedBattery) TextButton(onClick = {
            requestUnrestrictedBattery(context)
        }) { Text(stringResource(R.string.monitor_battery_settings)) }
    }
}
