package com.mekki.exynos2200

import android.app.*
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.SystemClock
import com.mekki.exynos2200.perf.ThermalBypassState
import com.topjohnwu.superuser.Shell
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs on a private display or a headless emulator. The debug app's shell has no root. */
class MonitorProbe : Instrumentation() {
    private lateinit var args: Bundle
    private val applicationReady = CountDownLatch(1)
    private val drawn = CountDownLatch(1)
    private var firstDraw = 0L

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        args = arguments ?: Bundle()
        start()
    }

    override fun callApplicationOnCreate(app: Application) {
        super.callApplicationOnCreate(app)
        Shell.setDefaultBuilder(Shell.Builder.create().setFlags(Shell.FLAG_NON_ROOT_SHELL))
        applicationReady.countDown()
    }

    override fun callActivityOnCreate(activity: Activity, state: Bundle?) {
        super.callActivityOnCreate(activity, state)
        activity.window.decorView.viewTreeObserver.addOnDrawListener {
            if (drawn.count > 0) {
                firstDraw = SystemClock.elapsedRealtime()
                drawn.countDown()
            }
        }
    }

    override fun onStart() {
        val result = Bundle()
        var activity: Activity? = null
        try {
            check(applicationReady.await(20, TimeUnit.SECONDS)) { "Application did not finish initialization" }
            check(targetContext.packageName == "com.mekki.exynos2200.debug")
            if (args.getString("headless") == "true") {
                check(!Shell.getShell().isRoot)
                checkMonitor(result)
                finish(-1, result)
                return
            }
            val id = args.getString("display")?.toInt() ?: error("Supply an isolated scrcpy display")
            val emulator = id == 0 && android.os.Build.HARDWARE == "ranchu" && android.os.Build.PRODUCT.startsWith("sdk")
            check(emulator || (id > 0 && targetContext.getSystemService(DisplayManager::class.java).getDisplay(id)?.name == "scrcpy"))
            val start = SystemClock.elapsedRealtime()
            val intent = Intent(targetContext, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            activity = startActivitySync(intent, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle())
            check(drawn.await(20, TimeUnit.SECONDS)) { "No drawn frame" }
            result.putLong("activityToFirstDrawMs", firstDraw - start)
            check(!Shell.getShell().isRoot) { "Test shell must be unprivileged" }
            if (args.getString("monitor") == "true") checkMonitor(result)
            result.putString("display", id.toString())
        } catch (e: Throwable) {
            result.putString("error", e.stackTraceToString().take(2000))
        } finally {
            activity?.let { runOnMainSync(it::finishAndRemoveTask) }
        }
        finish(if (result.containsKey("error")) 0 else -1, result)
    }

    private fun await(description: String, predicate: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15_000
        while (!predicate()) {
            check(SystemClock.elapsedRealtime() < until) { description }
            SystemClock.sleep(80)
        }
    }

    private fun checkMonitor(result: Bundle) {
        val c: Context = targetContext
        check(!PerfMonitorService.enabled(c))
        val nm = c.getSystemService(NotificationManager::class.java)
        check(MonitorNotifications.canPost(c)) { "Grant notifications to the test package" }
        nm.createNotificationChannel(NotificationChannel("thermal_events", "Test events", NotificationManager.IMPORTANCE_LOW))
        val watch = ThermalWatch(c)
        val ticket = watch.beginEnable()
        watch.finishEnable(ticket, true)
        watch.observe(ticket, ThermalBypassState(lastTripMessage = "Fixture watchdog"))
        val loss = nm.activeNotifications.single { it.notification.extras.getString(Notification.EXTRA_TEXT) == "Fixture watchdog" }
        val recover = loss.notification.actions.single()
        check(recover.title == c.getString(R.string.thermal_loss_recover))
        check(recover.actionIntent.isActivity && recover.actionIntent == loss.notification.contentIntent)
        watch.manualOff()
        check(PerfMonitorService.setEnabled(c, true))
        await("Missing ongoing monitor") { nm.activeNotifications.any { it.id == MonitorNotifications.ONGOING &&
            it.notification.actions.any { a -> a.title == c.getString(R.string.monitor_stop) } } }
        val ongoing = nm.activeNotifications.single { it.id == MonitorNotifications.ONGOING }.notification
        check(ongoing.flags and Notification.FLAG_FOREGROUND_SERVICE != 0)
        ongoing.actions.single { it.title == c.getString(R.string.monitor_recover) }.actionIntent.send()
        await("Missing priority recovery result") { nm.activeNotifications.any { it.id == MonitorNotifications.ONGOING &&
            it.notification.extras.getString(Notification.EXTRA_TEXT) == c.getString(R.string.status_root_required)
        } }
        ongoing.actions.single { it.title == c.getString(R.string.monitor_stop) }.actionIntent.send()
        await("Monitor did not stop") { !PerfMonitorService.enabled(c) &&
            nm.activeNotifications.none { it.id == MonitorNotifications.ONGOING } }
        nm.cancelAll()
        result.putString("monitor", "Off by default, thermal loss notification, recovery action, foreground service and Stop verified")
    }
}
