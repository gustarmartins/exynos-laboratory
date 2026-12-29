package com.mekki.exynos2200.overlay

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.mekki.exynos2200.perf.SharedPowerTelemetry

object TelemetryOverlayController {
    private const val TAG = "TelemetryOverlayCtrl"
    const val EXTRA_OPEN_OVERLAY_SETTINGS = "com.mekki.exynos2200.EXTRA_OPEN_OVERLAY_SETTINGS"

    private val commandQueue = OverlayCommandQueue()

    fun syncWithConfig(
        context: Context,
        config: OverlayConfig = OverlayPreferences.current(context),
    ) {
        val app = context.applicationContext ?: context
        commandQueue.enqueueSync {
            syncNow(app, config)
        }
    }

    fun nudgePosition(context: Context, dxPx: Int, dyPx: Int) {
        if (dxPx == 0 && dyPx == 0) return
        val app = context.applicationContext ?: context
        commandQueue.enqueueMoveBy(dxPx, dyPx) { totalDx, totalDy ->
            val current = OverlayPreferences.current(app)
            val isLandscape = app.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val screenW = app.resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val screenH = app.resources.displayMetrics.heightPixels.coerceAtLeast(1)

            val nextX = ((if (isLandscape) current.landscapeX else current.portraitX) + totalDx)
                .coerceIn(0, screenW)
            val nextY = ((if (isLandscape) current.landscapeY else current.portraitY) + totalDy)
                .coerceIn(0, screenH)

            val updated = OverlayPreferences.updatePositionIfDirty(
                context = app,
                isLandscape = isLandscape,
                x = nextX,
                y = nextY,
                force = true,
            )
            if (shouldRunService(app, updated)) {
                val intent = Intent(app, TelemetryOverlayService::class.java).setAction(
                    TelemetryOverlayService.ACTION_SYNC,
                )
                runCatching { app.startForegroundService(intent) }
            }
        }
    }

    fun canDrawOverlays(context: Context): Boolean =
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return nm.areNotificationsEnabled()
    }

    fun canPostPromotedNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        if (!hasNotificationPermission(context)) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
    }

    fun openOverlayPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        launchSettingsIntent(context, intent)
    }

    fun openNotificationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
        launchSettingsIntent(context, intent)
    }

    fun openPromotedNotificationSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 36) {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            if (tryStartActivity(context, intent)) return
        }
        openNotificationSettings(context)
    }

    private fun shouldRunService(context: Context, config: OverlayConfig): Boolean {
        if (!config.isAnyMonitorActive) return false
        val hasNotif = config.notificationStyle != OverlayNotificationStyle.OFF
        val hasOverlay = config.overlayEnabled && canDrawOverlays(context)
        return hasNotif || hasOverlay
    }

    private fun syncNow(app: Context, config: OverlayConfig) {
        if (shouldRunService(app, config)) {
            val intent = Intent(app, TelemetryOverlayService::class.java)
                .setAction(TelemetryOverlayService.ACTION_SYNC)
            try {
                app.startForegroundService(intent)
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to start TelemetryOverlayService right now: ${t.message}")
            }
        } else {
            SharedPowerTelemetry.setServiceActive(false)
            runCatching {
                app.stopService(Intent(app, TelemetryOverlayService::class.java))
            }
        }
    }

    private fun launchSettingsIntent(context: Context, primary: Intent) {
        if (tryStartActivity(context, primary)) return
        val fallback = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        )
        tryStartActivity(context, fallback)
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
