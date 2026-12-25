package com.mekki.exynos2200

import android.app.Application
import com.mekki.exynos2200.perf.ThermalBypassState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThermalWatchTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val off = ThermalBypassState()
    private val on = off.copy(active = true)

    @Test fun onlyConfirmedLossAlertsOnceAcrossInstances() {
        val watch = ThermalWatch(app)
        val events = mutableListOf<String?>()
        val post = { reason: String? -> events.add(reason) }
        watch.observe(watch.generation(), off, post)
        val ticket = watch.beginEnable()
        watch.observe(ticket, off, post)
        watch.finishEnable(ticket, true)
        ThermalWatch(app).observe(ticket, null, post)
        watch.observe(ticket, off.copy(supported = false), post)
        watch.observe(ticket, on, post)
        assertTrue(events.isEmpty())
        ThermalWatch(app).observe(ticket, off.copy(lastTripMessage = "Watchdog restored stock"), post)
        watch.observe(ticket, off, post)
        assertEquals(listOf("Watchdog restored stock"), events)
    }

    @Test fun manualRestoreInvalidatesInflightReadsAndFailedEnableDoesNotArm() {
        val watch = ThermalWatch(app)
        val old = watch.beginEnable()
        watch.finishEnable(old, true)
        watch.manualOff()
        val reject: (String?) -> Boolean = { throw AssertionError("Unexpected bypass alert") }
        watch.observe(old, off, reject)
        watch.observe(watch.generation(), on, reject)
        watch.observe(watch.generation(), off, reject)
        val failed = watch.beginEnable()
        watch.finishEnable(failed, false)
        watch.observe(failed, off, reject)
        assertFalse(watch.needsObservation())
    }

    @Test fun existingActiveSessionAndPermissionRetryRetainTheOriginalReason() {
        val watch = ThermalWatch(app)
        val initial = watch.generation()
        watch.observe(initial, on) { false }
        watch.observe(initial, off.copy(lastTripMessage = "Battery")) { false }
        var delivered: String? = null
        ThermalWatch(app).observe(initial, null) { delivered = it; true }
        assertEquals("Battery", delivered)
        val next = watch.beginEnable()
        watch.finishEnable(next, true)
        var posts = 0
        watch.observe(initial, off) { posts++; true }
        watch.observe(next, off) { posts++; true }
        assertEquals(1, posts)
    }

    @Test fun recoverySurvivesRestartAndOnlyTheCurrentAlertCanRecover() {
        val watch = ThermalWatch(app)
        val ticket = watch.beginEnable()
        watch.finishEnable(ticket, true)
        val trip = off.copy(lastTripMessage = "Battery reached 48C (limit 48C)")
        watch.observe(ticket, trip) { true }
        val reopened = ThermalWatch(app)
        val loss = reopened.lossFor(ticket, off)!!
        assertTrue(loss.watchdogTrip)
        val attempt = reopened.beginRecovery(loss)!!
        assertNull(watch.beginRecovery(loss))
        reopened.finishEnable(attempt, false)
        assertEquals(loss.reason, reopened.lossFor(attempt, off)?.reason)
        val retry = reopened.lossFor(attempt, off)!!
        val next = reopened.beginRecovery(retry)!!
        reopened.finishEnable(next, true)
        assertTrue(reopened.needsObservation())
        reopened.observe(next, off) { true }
        val ordinary = reopened.lossFor(next, off)!!
        assertFalse(ordinary.watchdogTrip)
        reopened.keepOff(ordinary)
        assertNull(reopened.beginRecovery(ordinary))
    }

    @Test fun cleanupAndWorkerExitAreDifferentFromHeatTrips() {
        for (reason in listOf(null, "Cleaned up stale thermal state from previous boot",
            "Watchdog exited; stock controls restored", "Watchdog died unexpectedly; stock thermal & charging restored",
            "Watchdog died. Charging guard restored stock charging and cooling.",
            "Watchdog stopped responding. Charging guard restored stock charging and cooling.")) {
            assertFalse(ThermalLoss.isWatchdogTrip(reason))
        }
        assertTrue(ThermalLoss.isWatchdogTrip("Android skin estimate reached confirmed critical or emergency severity (5)"))
        assertTrue(ThermalLoss.isWatchdogTrip("Watchdog temperature unavailable"))
    }

    @Test fun resumedSessionInvalidatesOutstandingLoss() {
        val watch = ThermalWatch(app)
        val ticket = watch.beginEnable()
        watch.finishEnable(ticket, true)
        watch.observe(ticket, off) { false }
        val loss = watch.lossFor(ticket, off)!!
        watch.observe(ticket, on) { error("Already active") }
        assertNull(watch.beginRecovery(loss))
        assertTrue(watch.needsObservation())
    }

    @Test fun dismissedHeatWarningOnlyReturnsOnTheNextTemperatureEvent() {
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        val watch = ThermalWatch(app)
        val ticket = watch.beginEnable()
        watch.finishEnable(ticket, true)
        val first = on.copy(warningToken = "boot:11:22:1", heatWarning = "Battery reached 50°C.")
        watch.observe(ticket, first)
        val notification = manager.activeNotifications.single()
        assertEquals(listOf("Pause for 15 minutes", "Stop"), notification.notification.actions.map { it.title })
        val action = org.robolectric.Shadows.shadowOf(notification.notification.actions.first().actionIntent).savedIntent
        assertEquals(PerfMonitorService.PAUSE_BYPASS, action.action)
        assertEquals(first.warningToken, action.data?.schemeSpecificPart)
        manager.cancel(notification.id)
        ThermalWatch(app).observe(ticket, first)
        assertTrue(manager.activeNotifications.isEmpty())
        val hotter = first.copy(warningToken = "boot:11:22:2", heatWarning = "Battery reached 55°C.")
        watch.observe(ticket, hotter)
        assertTrue(manager.activeNotifications.single().notification.extras
            .getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("55°C"))
        watch.observe(ticket, off.copy(pauseToken = hotter.warningToken))
        assertEquals(listOf("Stop"), manager.activeNotifications.single().notification.actions.map { it.title })
    }

    @Test fun manualPauseIsNotAnUnexpectedLossAndHotExpiryIsExplained() {
        val watch = ThermalWatch(app)
        val ticket = watch.beginEnable()
        watch.finishEnable(ticket, true)
        watch.observe(ticket, off.copy(pauseToken = "boot:11:22:1")) { error("Manual pause") }
        watch.observe(ticket, off) { error("Stale status read") }
        val hot = "The pause ended. The phone was still hot. Thermal bypass stayed off."
        var reason: String? = null
        watch.observe(watch.generation(), off.copy(lastTripMessage = hot)) { reason = it; true }
        assertEquals(hot, reason)
    }

    @Test fun plainStopMessagesUnderstandLegacyAndNewReasons() {
        assertEquals("Battery reached 50°C. The watchdog turned thermal bypass off.",
            ThermalLoss(0, "Battery reached 50C (limit 48C)").explanation)
        assertEquals("Chip reached 100.2°C. The watchdog turned thermal bypass off.",
            ThermalLoss(0, "SoC reached 100.2°C (limit 100C)").explanation)
        assertEquals("Android reported critical heat at the surface of the phone. Battery measured 46.3°C. The watchdog turned thermal bypass off.",
            ThermalLoss(0, "Android skin severity 4. Battery measured 46.3°C.").explanation)
        assertTrue(ThermalLoss(0, "Android skin estimate reached confirmed critical or emergency severity (5)").explanation!!.contains("emergency heat"))
    }

    @Test fun presetStopIsIntentionalAndDoesNotAlert() {
        val watch = ThermalWatch(app)
        val ticket = watch.beginEnable()
        watch.finishEnable(ticket, true)
        watch.observe(ticket, off.copy(lastTripMessage = ThermalLoss.PRESET_STOP_REASON)) {
            throw AssertionError("Preset stop must not alert")
        }
        assertFalse(watch.needsObservation())
        assertTrue(ThermalLoss.isIntentionalStop(ThermalLoss.PRESET_STOP_REASON))
        assertTrue(ThermalLoss.isIntentionalStop(ThermalLoss.MANUAL_STOP_REASON))
        assertFalse(ThermalLoss.isIntentionalStop("Battery reached 48C (limit 48C)"))
        assertFalse(ThermalLoss.isIntentionalStop(null))
        assertEquals(
            "A preset turned thermal bypass off.",
            ThermalLoss(0, ThermalLoss.PRESET_STOP_REASON).explanation,
        )
    }

    @Test fun logKeepsShortLinesAcrossRotation() = kotlinx.coroutines.runBlocking {
        val file = java.io.File(app.filesDir, "events.log")
        file.writeText("old entry\n".repeat(3300))
        AppLog.write(app, "Recover bypass.\nWith saved settings.")
        val log = AppLog.read(app)
        assertTrue(log.startsWith("old entry"))
        assertTrue(log.endsWith("Recover bypass. With saved settings."))
        assertTrue(file.length() < 150)
    }
}
