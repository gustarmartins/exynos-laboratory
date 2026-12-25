package com.mekki.exynos2200

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import com.mekki.exynos2200.ui.screens.batteryOptimizationIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerfMonitorServiceTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    class BlockedMonitorService : PerfMonitorService() {
        var blockForeground = true
        override fun enterForeground(notification: Notification) {
            if (blockForeground) throw IllegalStateException("ForegroundServiceStartNotAllowedException")
            super.enterForeground(notification)
        }
    }

    @Test
    fun refusedForegroundStartPausesQuietlyInsteadOfCrashLoopingAndClearsOnResume() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        PerfMonitorService.preferences(app).edit().putBoolean(PerfMonitorService.ENABLED, true).commit()

        val controller = Robolectric.buildService(BlockedMonitorService::class.java).create()
        val service = controller.get()
        try {
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
            assertTrue(PerfMonitorService.enabled(app))
            assertTrue(shadowOf(service).isStoppedBySelf)
            val paused = manager.activeNotifications.find { it.id == MonitorNotifications.PAUSED }
            assertTrue("Expected tap-to-resume notification when foreground start is refused", paused != null)

            service.blockForeground = false
            assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 2))
            assertTrue(manager.activeNotifications.none { it.id == MonitorNotifications.PAUSED })
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun refusedStartForegroundServiceOnBootPostsPausedNoticeWithoutCrashing() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        PerfMonitorService.preferences(app).edit().putBoolean(PerfMonitorService.ENABLED, true).commit()

        val blockedContext = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent?): ComponentName? {
                throw IllegalStateException("ForegroundServiceStartNotAllowedException")
            }
        }
        PerfMonitorService.resumeIfEnabled(blockedContext)
        assertTrue(PerfMonitorService.enabled(app))
        assertTrue(manager.activeNotifications.any { it.id == MonitorNotifications.PAUSED })
    }

    @Test
    fun batteryOptimizationIntentTargetsCurrentPackage() {
        val intent = batteryOptimizationIntent(app)
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, intent.action)
        assertEquals("package:${app.packageName}", intent.dataString)
        assertFalse(intent.dataString.isNullOrBlank())
    }
}
