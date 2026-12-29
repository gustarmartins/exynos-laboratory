package com.mekki.exynos2200

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import com.mekki.exynos2200.perf.ThermalBypassState

internal object MonitorNotifications {
    const val ONGOING = 2200
    private const val LOSS = 2201
    private const val RECOVERY = 2202
    private const val WARNING = 2203
    const val PAUSED = 2204
    private const val STATUS_CHANNEL = "monitor_status"
    private const val ALERT_CHANNEL = "thermal_events"

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    fun canPost(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED) && manager(context).areNotificationsEnabled()

    fun canShowAlerts(context: Context) = canPost(context) &&
            manager(context).getNotificationChannel(ALERT_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    private fun openApp(context: Context): PendingIntent {
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun builder(context: Context, channel: String): Notification.Builder {
        val status = channel == STATUS_CHANNEL
        manager(context).createNotificationChannel(NotificationChannel(channel,
            context.getString(if (status) R.string.monitor_status_channel else R.string.monitor_alert_channel),
            if (status) NotificationManager.IMPORTANCE_LOW else NotificationManager.IMPORTANCE_DEFAULT))
        return Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_perf_tile)
            .setContentIntent(openApp(context))
    }

    private fun action(context: Context, command: String, title: Int, token: String? = null): Notification.Action {
        val intent = Intent(context, PerfMonitorService::class.java).setAction(command)
        if (token != null) intent.data = Uri.fromParts("thermal", token, null)
        val pending = PendingIntent.getForegroundService(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(null, context.getString(title), pending).build()
    }

    fun ongoing(context: Context, message: String, enabled: Boolean, recovering: Boolean): Notification =
        builder(context, STATUS_CHANNEL).setContentTitle(context.getString(R.string.monitor_title))
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setOnlyAlertOnce(true).setOngoing(true).setShowWhen(false)
            .apply {
                if (!recovering) addAction(action(context, PerfMonitorService.RECOVER, R.string.monitor_recover))
                if (enabled) addAction(action(context, PerfMonitorService.STOP, R.string.monitor_stop))
            }.build()

    fun dismissPaused(context: Context) { manager(context).cancel(PAUSED) }

    @SuppressLint("MissingPermission")
    fun paused(context: Context): Boolean {
        if (!canPost(context)) return false
        val body = context.getString(R.string.monitor_paused_body)
        val notice = builder(context, STATUS_CHANNEL)
            .setContentTitle(context.getString(R.string.monitor_paused_title))
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        if (manager(context).getNotificationChannel(STATUS_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        return try { manager(context).notify(PAUSED, notice); true } catch (_: SecurityException) { false }
    }

    fun dismissLoss(context: Context) { manager(context).cancel(LOSS) }

    @SuppressLint("MissingPermission")
    fun loss(context: Context, reason: String?): Boolean {
        if (!canPost(context)) return false
        val body = ThermalLoss(0, reason).explanation ?: context.getString(R.string.monitor_loss_body)
        val trip = ThermalLoss.isWatchdogTrip(reason)
        val title = if (trip) R.string.thermal_loss_watchdog else R.string.monitor_loss_title
        val notice = builder(context, ALERT_CHANNEL).setContentTitle(context.getString(title))
            .setContentText(body).setStyle(Notification.BigTextStyle().bigText(body))
            .setAutoCancel(true).addAction(Notification.Action.Builder(null,
                context.getString(R.string.thermal_loss_recover), openApp(context)).build()).build()
        if (manager(context).getNotificationChannel(ALERT_CHANNEL).importance == NotificationManager.IMPORTANCE_NONE) return false
        return try { manager(context).notify(LOSS, notice); true } catch (_: SecurityException) { false }
    }

    fun dismissWarning(context: Context) { manager(context).cancel(WARNING) }

    @SuppressLint("MissingPermission")
    fun warning(context: Context, status: ThermalBypassState, token: String): Boolean {
        if (!canPost(context)) return false
        val paused = status.pauseToken != null
        val body = if (paused) context.getString(R.string.thermal_pause_detail)
            else context.getString(R.string.thermal_heat_detail, heatWarningText(status.heatWarning ?: return false))
        val notice = builder(context, ALERT_CHANNEL)
            .setContentTitle(context.getString(if (paused) R.string.thermal_paused else R.string.thermal_danger))
            .setContentText(body).setStyle(Notification.BigTextStyle().bigText(body))
            .apply { if (!paused) addAction(action(context, PerfMonitorService.PAUSE_BYPASS, R.string.thermal_pause_action, token)) }
            .addAction(action(context, PerfMonitorService.STOP_BYPASS, R.string.thermal_stop_action, token))
            .build()
        if (!canShowAlerts(context)) return false
        return try { manager(context).notify(WARNING, notice); true } catch (_: SecurityException) { false }
    }

    @SuppressLint("MissingPermission")
    fun recovery(context: Context, message: String, title: Int = R.string.monitor_recover, retry: Boolean = false) {
        if (canPost(context)) {
            val notice = builder(context, ALERT_CHANNEL).setContentTitle(context.getString(title))
                .setContentText(message).setStyle(Notification.BigTextStyle().bigText(message)).setAutoCancel(true)
                .apply { if (retry) addAction(action(context, PerfMonitorService.RECOVER, R.string.monitor_recover)) }.build()
            try { manager(context).notify(RECOVERY, notice) } catch (_: SecurityException) { }
        }
    }
}
