package com.mekki.exynos2200

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.edit
import com.mekki.exynos2200.perf.ExynosPerfUiState
import com.mekki.exynos2200.perf.ActionResult
import com.mekki.exynos2200.perf.PerfBackend
import com.mekki.exynos2200.perf.PendingChanges
import com.mekki.exynos2200.perf.PriorityWatch
import com.mekki.exynos2200.perf.ThermalBypassController
import com.mekki.exynos2200.root.LibsuRootRunner
import kotlinx.coroutines.*

open class PerfMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val backend by lazy { PerfBackend(LibsuRootRunner) }
    private val thermal by lazy { ThermalBypassController(applicationContext, LibsuRootRunner) }
    private val watch by lazy { ThermalWatch(applicationContext) }
    private val pending by lazy { PendingChanges(applicationContext) }
    private val priorityWatch by lazy {
        PriorityWatch(
            probe = backend::probePriority,
            recover = ::recoverCurrentWorkers,
            restore = {
                if (backend.restorePriorityAfterReboot()) ActionResult.success(getString(R.string.priority_restored))
                else ActionResult.error(getString(R.string.priority_restore_waiting))
            },
            canRestore = Build.DEVICE == "r11s",
        )
    }
    private var polling: Job? = null
    private var recovering: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == STOP) {
            AppLog.write(this, appString(R.string.log_monitor_stop))
            preferences(this).edit { putBoolean(ENABLED, false) }
        }
        val optedIn = enabled(this)
        if (!optedIn) { polling?.cancel(); polling = null }
        val thermalAction = action == PAUSE_BYPASS || action == STOP_BYPASS
        val busy = thermalAction || action == RECOVER || recovering?.isActive == true
        if (!optedIn && !busy) {
            MonitorNotifications.dismissPaused(this)
            // startForegroundService() must be satisfied even if STOP arrived on a cold process.
            foreground(getString(R.string.monitor_stop), false)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!foreground(getString(if (busy) R.string.action_recovering else R.string.monitor_listening), busy)) {
            pauseQuietly(startId)
            return START_NOT_STICKY
        }
        if (optedIn && polling?.isActive != true) {
            polling = scope.launch {
                var lastReadSucceeded: Boolean? = null
                var checkClocks = Build.DEVICE == "r11s"
                var settled = false
                while (isActive) {
                    // START_STICKY can recreate only the service. Join the app's model only when an edit is unfinished.
                    if (pending.all().isNotEmpty() && enabled(this@PerfMonitorService)) {
                        (application as ExynosPerfApplication).performanceModel().resumePendingChanges()
                    }
                    withContext(Dispatchers.IO) { watch.deliverPending() }
                    if (watch.needsObservation()) {
                        val ticket = watch.generation()
                        val live = try {
                            withContext(Dispatchers.IO) {
                                if (!backend.hasRoot()) return@withContext null
                                val module = backend.readModuleStatusOrNull() ?: return@withContext null
                                val status = thermal.readStatus(module.active, module.ctlPath)
                                if (status != null && (status.pauseToken != null || (status.active && status.watchdogEnabled && !status.watchdogAlive)) &&
                                    watch.generation() == ticket) {
                                    thermal.reconcile(module.active, module.ctlPath)
                                } else status
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (e: Exception) { null }
                        // First result, then transitions only.
                        val readSucceeded = live != null
                        if (lastReadSucceeded != readSucceeded) {
                            lastReadSucceeded = readSucceeded
                            AppLog.write(this@PerfMonitorService, appString(if (readSucceeded) R.string.log_read_bypass_ok
                                else R.string.log_read_bypass_failed))
                        }
                        withContext(Dispatchers.IO) { watch.observe(ticket, live) }
                    }
                    if (checkClocks && enabled(this@PerfMonitorService) && backend.hasRoot()) {
                        backend.checkFrameworkClocks()
                        checkClocks = false
                    }
                    // Skip the first pass: after a boot the module is still restoring lanes itself.
                    if (settled && enabled(this@PerfMonitorService) && recovering?.isActive != true) keepPriorityRunning()
                    settled = true
                    delay(60_000)
                }
            }
        }
        if (thermalAction) {
            val token = intent.data?.schemeSpecificPart.orEmpty()
            scope.launch {
                val ticket = watch.generation()
                val status = try {
                    withContext(Dispatchers.IO) {
                        val module = backend.readModuleStatusOrNull() ?: return@withContext null
                        thermal.actOnWarning(module, token, action == PAUSE_BYPASS)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (status != null) watch.observe(ticket, status)
                else MonitorNotifications.recovery(this@PerfMonitorService, getString(R.string.thermal_action_failed), R.string.monitor_title)
                if (enabled(this@PerfMonitorService)) {
                    if (!foreground(getString(R.string.monitor_listening), false)) pauseQuietly(startId)
                } else stopSelf(startId)
            }
        }
        if (action == RECOVER && recovering?.isActive != true) {
            recovering = scope.launch {
                AppLog.write(this@PerfMonitorService, appString(R.string.log_priority_check))
                val message = try { withContext(Dispatchers.IO) { recoverCurrentWorkers().message } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (e: Exception) { e.localizedMessage ?: getString(R.string.monitor_read_failed) }
                AppLog.write(this@PerfMonitorService, message)
                if (enabled(this@PerfMonitorService)) {
                    if (!foreground(message, false)) pauseQuietly(null)
                } else {
                    MonitorNotifications.recovery(this@PerfMonitorService, message)
                    stopSelf()
                }
            }
        }
        return if (optedIn) START_STICKY else START_NOT_STICKY
    }

    /** Recovers stopped priority workers and alerts once per worker. */
    private suspend fun keepPriorityRunning() {
        val outcome = try {
            withContext(Dispatchers.IO) { if (backend.hasRoot()) priorityWatch.check() else null }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (e: Exception) { null } ?: return
        AppLog.write(this, appString(R.string.log_priority_auto, outcome.result.message))
        if (!outcome.result.ok && outcome.first) {
            MonitorNotifications.recovery(this, outcome.result.message, R.string.priority_recovery_notice, retry = true)
        }
    }

    private suspend fun recoverCurrentWorkers(): ActionResult {
        if (!backend.hasRoot()) return ActionResult.error(getString(R.string.status_root_required))
        val snap = backend.readFullState(includeCaps = false, includeDisplay = false, includeThermal = false)
        if (!snap.module.active || snap.bootId.isBlank() || snap.error != null ||
            snap.priorities.isEmpty() || snap.priorities.values.any { !it.hasReadback })
            return ActionResult.error(getString(R.string.monitor_read_failed))
        val current = ExynosPerfUiState(hasRoot = true, module = snap.module, bootId = snap.bootId,
            revision = snap.revision, priorityWorkerSession = snap.priorityWorkerSession, priorities = snap.priorities)
        if (!current.priorityNeedsRecovery) return ActionResult.success(getString(R.string.monitor_workers_ok))
        return backend.recoverPriority(current)
    }

    internal open fun enterForeground(notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(MonitorNotifications.ONGOING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(MonitorNotifications.ONGOING, notification)
    }

    private fun foreground(message: String, busy: Boolean): Boolean {
        val notification = MonitorNotifications.ongoing(this, message, enabled(this), busy)
        return try {
            enterForeground(notification)
            running = true
            MonitorNotifications.dismissPaused(this)
            true
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun pauseQuietly(startId: Int?) {
        running = false
        polling?.cancel()
        polling = null
        AppLog.write(this, appString(R.string.log_monitor_paused))
        if (enabled(this)) MonitorNotifications.paused(this)
        if (startId != null) stopSelf(startId) else stopSelf()
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        internal const val PAUSE_BYPASS = "com.mekki.exynos2200.PAUSE_BYPASS"
        internal const val STOP_BYPASS = "com.mekki.exynos2200.STOP_BYPASS"
        internal const val RECOVER = "com.mekki.exynos2200.RECOVER_WORKERS"
        internal const val STOP = "com.mekki.exynos2200.STOP_MONITOR"
        internal const val ENABLED = "enabled"
        private var running = false
        internal fun preferences(context: Context) = context.getSharedPreferences("foreground_monitor", Context.MODE_PRIVATE)
        fun enabled(context: Context) = preferences(context).getBoolean(ENABLED, false)

        private fun start(context: Context, action: String? = null): Boolean = try {
            context.startForegroundService(Intent(context, PerfMonitorService::class.java).setAction(action))
            true
        } catch (_: IllegalStateException) { false } catch (_: SecurityException) { false }

        fun setEnabled(context: Context, value: Boolean): Boolean {
            AppLog.write(context, if (value) appString(R.string.log_monitor_request) else appString(R.string.log_monitor_stop))
            preferences(context).edit { putBoolean(ENABLED, value) }
            if (!value) {
                MonitorNotifications.dismissPaused(context)
                if (running) start(context)
                return true
            }
            if (start(context)) {
                MonitorNotifications.dismissPaused(context)
                return true
            }
            preferences(context).edit { putBoolean(ENABLED, false) }
            return false
        }

        fun resumeIfEnabled(context: Context) {
            if (!running && enabled(context) && !start(context)) {
                AppLog.write(context, appString(R.string.log_monitor_paused))
                MonitorNotifications.paused(context)
            }
        }
    }
}

class MonitorBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            PerfMonitorService.resumeIfEnabled(context)
        }
    }
}

class ThermalEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "com.mekki.exynos2200.WORKER_RECOVERY_FAILED") {
            val reason = intent.getStringExtra("reason")?.let { com.mekki.exynos2200.perf.controllerMessage(it) } ?: return
            AppLog.write(context, reason)
            MonitorNotifications.recovery(context, reason, R.string.priority_recovery_notice, retry = true)
            return
        }
        if (intent.action != "com.mekki.exynos2200.THERMAL_CHANGED") return
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val watch = ThermalWatch(context)
                val ticket = watch.generation()
                val module = PerfBackend(LibsuRootRunner).readModuleStatusOrNull() ?: return@launch
                val status = ThermalBypassController(context, LibsuRootRunner).readStatus(module.active, module.ctlPath)
                watch.observe(ticket, status)
            } catch (e: Exception) {
                AppLog.write(context, appString(R.string.log_read_event_failed))
            } finally {
                result.finish()
            }
        }
    }
}
