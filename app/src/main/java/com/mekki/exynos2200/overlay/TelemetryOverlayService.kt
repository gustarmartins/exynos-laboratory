package com.mekki.exynos2200.overlay

import android.app.KeyguardManager
import android.app.Notification
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.WindowInsets
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.mekki.exynos2200.MainActivity
import com.mekki.exynos2200.perf.ClusterPowerAttribution
import com.mekki.exynos2200.perf.EmsEnergyModel
import com.mekki.exynos2200.perf.HardwareTemperature
import com.mekki.exynos2200.perf.HardwareThermalSnapshot
import com.mekki.exynos2200.perf.NativePowerStream
import com.mekki.exynos2200.perf.PerfCluster
import com.mekki.exynos2200.perf.PowerTelemetrySnapshot
import com.mekki.exynos2200.perf.SharedPowerTelemetry
import com.mekki.exynos2200.perf.ThermalZoneKind
import com.mekki.exynos2200.perf.ThermalZoneReading
import com.mekki.exynos2200.root.LibsuRootRunner
import com.mekki.exynos2200.root.ShellLane
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Cryo-inspired runaway-CPU and probe-failure self-care backoff state machine.
 *
 * Compares process CPU delta (`Process.getElapsedCpuTime()`) against wall time delta
 * (`SystemClock.elapsedRealtime()`) each tick while the app UI is backgrounded:
 * - Foreground UI ticks reset the baseline and never penalize the overlay for Compose/GC work.
 * - Sustained background CPU >= 120% (over 1 full core) or 3 consecutive >= 50% ticks:
 *   doubles poll interval up to 4x.
 * - 1 calm tick (<= 25%): halves poll interval immediately back toward 1x (fast recovery).
 * - > 4 consecutive probe failures: applies an additional 2x failure backoff (capped at 4x total).
 */
internal class CpuSelfCareBackoff {
    var cpuMultiplier: Int = 1
        private set
    var consecutiveModerate: Int = 0
        private set
    var consecutiveCalm: Int = 0
        private set
    var consecutiveFailures: Int = 0
        private set
    var lastCpuPct: Int = 0
        private set

    private var prevCpuMs: Long = Long.MIN_VALUE
    private var prevWallMs: Long = Long.MIN_VALUE

    /**
     * Records a CPU sample. Returns true if [cpuMultiplier] changed.
     * When [appForeground] is true, refreshes the baseline without penalizing the overlay.
     */
    fun recordCpuSample(
        elapsedCpuMs: Long,
        wallMs: Long,
        appForeground: Boolean = false,
    ): Boolean {
        if (appForeground || prevCpuMs == Long.MIN_VALUE || prevWallMs == Long.MIN_VALUE) {
            prevCpuMs = elapsedCpuMs
            prevWallMs = wallMs
            consecutiveModerate = 0
            return false
        }
        val wallDelta = wallMs - prevWallMs
        val cpuDelta = elapsedCpuMs - prevCpuMs
        prevCpuMs = elapsedCpuMs
        prevWallMs = wallMs
        if (wallDelta <= 0L || cpuDelta < 0L) return false

        val oldMultiplier = cpuMultiplier
        val cpuPct = (cpuDelta.toDouble() * 100.0) / wallDelta.toDouble()
        lastCpuPct = cpuPct.roundToInt()
        when {
            cpuPct >= HIGH_CPU_PCT -> {
                cpuMultiplier = (cpuMultiplier * 2).coerceAtMost(MAX_CPU_MULTIPLIER)
                consecutiveModerate = 0
                consecutiveCalm = 0
            }

            cpuPct >= MODERATE_CPU_PCT -> {
                consecutiveCalm = 0
                consecutiveModerate++
                if (consecutiveModerate >= MODERATE_TICKS_TO_BACKOFF) {
                    cpuMultiplier = (cpuMultiplier * 2).coerceAtMost(MAX_CPU_MULTIPLIER)
                    consecutiveModerate = 0
                }
            }

            cpuPct <= CALM_CPU_PCT -> {
                consecutiveModerate = 0
                consecutiveCalm++
                if (consecutiveCalm >= CALM_TICKS_TO_RECOVER) {
                    if (cpuMultiplier > 1) {
                        cpuMultiplier = (cpuMultiplier / 2).coerceAtLeast(1)
                    }
                    consecutiveCalm = 0
                }
            }

            else -> {
                consecutiveModerate = 0
                consecutiveCalm = 0
            }
        }
        return cpuMultiplier != oldMultiplier
    }

    fun recordProbeResult(success: Boolean) {
        if (success) {
            consecutiveFailures = 0
        } else {
            consecutiveFailures++
        }
    }

    fun effectiveIntervalMs(baseIntervalMs: Int): Long {
        val safeBase = baseIntervalMs.coerceAtLeast(OverlayConfig.MIN_POLL_INTERVAL_MS).toLong()
        val failFactor = if (consecutiveFailures > FAILURE_THRESHOLD) 2L else 1L
        val totalFactor = (cpuMultiplier.toLong() * failFactor).coerceAtMost(MAX_CPU_MULTIPLIER.toLong())
        return safeBase * totalFactor
    }

    fun reset() {
        cpuMultiplier = 1
        consecutiveModerate = 0
        consecutiveCalm = 0
        consecutiveFailures = 0
        lastCpuPct = 0
        prevCpuMs = Long.MIN_VALUE
        prevWallMs = Long.MIN_VALUE
    }

    companion object {
        const val MAX_CPU_MULTIPLIER = 4
        const val FAILURE_THRESHOLD = 4
        const val HIGH_CPU_PCT = 120.0
        const val MODERATE_CPU_PCT = 50.0
        const val CALM_CPU_PCT = 25.0
        const val MODERATE_TICKS_TO_BACKOFF = 3
        const val CALM_TICKS_TO_RECOVER = 1
    }
}

internal fun shouldPollTelemetry(
    isInteractive: Boolean,
    isDeviceLocked: Boolean,
    pauseWhenScreenOff: Boolean,
): Boolean = !pauseWhenScreenOff || (isInteractive && !isDeviceLocked)

open class TelemetryOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    private val keyguardManager by lazy { getSystemService(KeyguardManager::class.java) }

    private val powerStream by lazy {
        NativePowerStream(
            context = applicationContext,
            runner = LibsuRootRunner,
            onEvent = { event ->
                when (event) {
                    is NativePowerStream.StreamEvent.Timeout ->
                        OverlayDiagnostics.recordStreamTimeout(event.budgetMs, event.coldStart)
                    is NativePowerStream.StreamEvent.Restart ->
                        OverlayDiagnostics.recordStreamRestart(event.reason)
                    is NativePowerStream.StreamEvent.FallbackOnce ->
                        OverlayDiagnostics.recordFallbackOnce(event.success)
                }
            },
        )
    }
    private val cpuBackoff = CpuSelfCareBackoff()
    private val notificationGate = NotificationThrottleGate()

    private val displayUsable = MutableStateFlow(true)
    private val userPaused = MutableStateFlow(false)
    private val overlayHiddenByUser = MutableStateFlow(false)

    private var overlayView: FloatingOverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayAttached = false
    private var lastTouchInteractive: Boolean? = null

    private var pollingJob: Job? = null
    private var configObserverJob: Job? = null
    private var unlockRecheckJob: Job? = null
    private var receiverRegistered = false

    private var lastSnapshot: PowerTelemetrySnapshot? = null
    private var lastDensityDpi: Int = 0
    private var lastIsLandscape: Boolean = false
    private var lastChannelId: String? = null
    private var lastNotifConfigKey: NotifConfigKey? = null

    private data class NotifConfigKey(
        val style: OverlayNotificationStyle,
        val liveChipSize: LiveChipSize,
        val chipMetrics: Set<OverlayMetric>,
        val notificationMetrics: Set<OverlayMetric>,
        val minIntervalMs: Int,
    )

    private fun notifConfigKey(config: OverlayConfig) = NotifConfigKey(
        style = config.notificationStyle,
        liveChipSize = config.liveChipSize,
        chipMetrics = config.enabledChipMetrics,
        notificationMetrics = config.enabledNotificationMetrics,
        minIntervalMs = config.notificationMinIntervalMs,
    )

    // OLED pixel-shift state (1-2px cyclic offset every 60s when opt-in enabled)
    private var pixelShiftIndex = 0
    private var lastPixelShiftMs = 0L

    // Cached EMS attribution tables (loaded once only when Mid~/Prime~ W is enabled)
    @Volatile
    private var emsLoadedAttempted = false
    @Volatile
    private var emsModel: EmsEnergyModel? = null
    @Volatile
    private var cachedClusters: List<PerfCluster> = defaultExynos2200Clusters()

    // Cached Thermal HAL SKIN reading (Samsung Exynos 2200 exposes SKIN via Thermal HAL, not sysfs)
    @Volatile
    private var cachedHalSkinReading: ThermalZoneReading? = null
    @Volatile
    private var cachedHalSkinUpdatedMs: Long = 0L
    @Volatile
    private var lastHalSkinAttemptMs: Long = 0L
    private var halSkinRefreshJob: Job? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: "broadcast"
            val cfg = OverlayPreferences.current(this@TelemetryOverlayService)
            refreshDisplayUsable(cfg, trigger = action.substringAfterLast('.'))
            if (action == Intent.ACTION_SCREEN_OFF) {
                unlockRecheckJob?.cancel()
                unlockRecheckJob = null
            } else if (!displayUsable.value && cfg.pauseWhenScreenOff) {
                startInteractiveUnlockWatcher()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lastDensityDpi = resources.configuration.densityDpi
        lastIsLandscape = isLandscapeConfig(resources.configuration)

        // Android 16 ForegroundServiceDidNotStartInTimeException safety:
        // ALWAYS promote immediately in onCreate() BEFORE opt-in or permission checks.
        val initialConfig = OverlayPreferences.current(this)
        if (!promoteForegroundImmediate(initialConfig)) {
            stopCleanly()
            return
        }

        registerScreenReceiver()
        refreshDisplayUsable(initialConfig)

        configObserverJob = serviceScope.launch {
            OverlayPreferences.observe(this@TelemetryOverlayService).collect { config ->
                onConfigUpdated(config)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            val stoppedConfig = OverlayPreferences.update(this) { cfg ->
                cfg.copy(
                    overlayEnabled = false,
                    notificationStyle = OverlayNotificationStyle.OFF,
                )
            }
            // Must still satisfy startForeground() on cold start before stopping!
            promoteForegroundImmediate(stoppedConfig)
            stopCleanly()
            return START_NOT_STICKY
        }

        if (action == ACTION_TOGGLE_PAUSE) {
            userPaused.value = !userPaused.value
        } else if (action == ACTION_TOGGLE_OVERLAY_VISIBILITY) {
            overlayHiddenByUser.value = !overlayHiddenByUser.value
        } else if (action == ACTION_NUDGE) {
            val dx = intent.getIntExtra(EXTRA_DX_PX, 0)
            val dy = intent.getIntExtra(EXTRA_DY_PX, 0)
            if (dx != 0 || dy != 0) {
                applyPositionNudge(dx, dy)
            }
        }

        val config = OverlayPreferences.current(this)
        // Always satisfy Android 16 FGS contract on every onStartCommand() BEFORE guards!
        if (!promoteForegroundImmediate(config)) {
            stopCleanly()
            return START_NOT_STICKY
        }

        if (!shouldStayAlive(config)) {
            stopCleanly()
            return START_NOT_STICKY
        }

        refreshDisplayUsable(config)
        applyConfigToUiAndNotification(config, forceNotification = action != ACTION_NUDGE)
        ensurePollingLoop()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val newDpi = newConfig.densityDpi
        if (lastDensityDpi > 0 && newDpi > 0 && newDpi != lastDensityDpi) {
            val ratio = newDpi.toFloat() / lastDensityDpi.toFloat()
            OverlayPreferences.update(this) { cfg ->
                cfg.copy(
                    portraitX = (cfg.portraitX * ratio).roundToInt().coerceAtLeast(0),
                    portraitY = (cfg.portraitY * ratio).roundToInt().coerceAtLeast(0),
                    landscapeX = (cfg.landscapeX * ratio).roundToInt().coerceAtLeast(0),
                    landscapeY = (cfg.landscapeY * ratio).roundToInt().coerceAtLeast(0),
                )
            }
            lastDensityDpi = newDpi
        }
        lastIsLandscape = isLandscapeConfig(newConfig)

        val config = OverlayPreferences.current(this)
        if (overlayAttached) {
            overlayView?.resetWidthHighWater()
            updateOverlayPositionFromConfig(config)
            lastSnapshot?.let { snap ->
                overlayView?.render(
                    OverlayMetricsFormatter.formatChips(
                        snap,
                        config.enabledOverlayMetrics,
                        snap.clusterPower,
                        config.labelStyle,
                    ),
                    config,
                )
            }
        }
    }

    override fun onDestroy() {
        SharedPowerTelemetry.setServiceActive(false)
        unregisterScreenReceiver()
        detachOverlay()
        pollingJob?.cancel()
        pollingJob = null
        clearHalSkinCache()
        configObserverJob?.cancel()
        configObserverJob = null
        unlockRecheckJob?.cancel()
        unlockRecheckJob = null
        serviceScope.cancel()
        powerStream.shutdown()
        super.onDestroy()
    }

    protected open fun enterForeground(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(id, notification)
        }
    }

    private fun promoteForegroundImmediate(config: OverlayConfig): Boolean {
        val channelId = OverlayNotificationBuilder.channelFor(config.notificationStyle)
        val snap = lastSnapshot
        val notification = if (snap != null && config.isAnyMonitorActive) {
            OverlayNotificationBuilder.buildForSnapshot(
                context = this,
                snapshot = snap,
                config = config,
                clusterAttribution = snap.clusterPower,
                paused = userPaused.value,
                overlayHidden = overlayHiddenByUser.value,
                chipPageIndex = notificationGate.currentDisplayChipPageIndex,
            ).second
        } else {
            OverlayNotificationBuilder.buildAnchor(
                context = this,
                config = config,
                paused = userPaused.value,
                overlayHidden = overlayHiddenByUser.value,
            )
        }
        return try {
            enterForeground(OverlayNotificationBuilder.NOTIFICATION_ID, notification)
            lastChannelId = channelId
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Foreground promotion rejected: ${t.message}")
            false
        }
    }

    private fun shouldStayAlive(config: OverlayConfig): Boolean {
        if (!config.isAnyMonitorActive) return false
        val hasNotif = config.notificationStyle != OverlayNotificationStyle.OFF
        val canOverlay = config.overlayEnabled && TelemetryOverlayController.canDrawOverlays(this)
        return hasNotif || canOverlay
    }

    private fun stopCleanly() {
        SharedPowerTelemetry.setServiceActive(false)
        pollingJob?.cancel()
        pollingJob = null
        clearHalSkinCache()
        detachOverlay()
        notificationGate.reset()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun onConfigUpdated(config: OverlayConfig) {
        if (!shouldStayAlive(config)) {
            stopCleanly()
            return
        }
        refreshDisplayUsable(config)
        val desiredChannel = OverlayNotificationBuilder.channelFor(config.notificationStyle)
        val channelChanged = lastChannelId != null && lastChannelId != desiredChannel
        val nextNotifKey = notifConfigKey(config)
        val notifConfigChanged = lastNotifConfigKey != null && lastNotifConfigKey != nextNotifKey
        lastNotifConfigKey = nextNotifKey
        if (channelChanged) {
            // Re-promote on the new notification channel (quiet <-> Android 16 live chip)
            notificationGate.reset()
            promoteForegroundImmediate(config)
        } else if (notifConfigChanged) {
            notificationGate.resetChipPage()
        }
        if (config.needsSkinThermalHal) {
            if (cachedHalSkinUpdatedMs == 0L && displayUsable.value && !userPaused.value) {
                maybeScheduleHalSkinRefresh(SystemClock.elapsedRealtime())
            }
        } else {
            clearHalSkinCache()
        }
        applyConfigToUiAndNotification(config, forceNotification = channelChanged || notifConfigChanged)
        ensurePollingLoop()
    }

    private fun applyConfigToUiAndNotification(
        config: OverlayConfig,
        forceNotification: Boolean,
    ) {
        val wantOverlay = config.overlayEnabled &&
            !overlayHiddenByUser.value &&
            TelemetryOverlayController.canDrawOverlays(this)

        if (wantOverlay) {
            attachOrUpdateOverlay(config)
            lastSnapshot?.let { snap ->
                val chips = OverlayMetricsFormatter.formatChips(
                    snap,
                    config.enabledOverlayMetrics,
                    snap.clusterPower,
                    config.labelStyle,
                )
                overlayView?.render(chips, config)
            }
        } else {
            detachOverlay()
        }

        val snap = lastSnapshot
        if (snap != null) {
            OverlayNotificationBuilder.notifyIfChanged(
                context = this,
                gate = notificationGate,
                snapshot = snap,
                config = config,
                clusterAttribution = snap.clusterPower,
                paused = userPaused.value,
                overlayHidden = overlayHiddenByUser.value,
                nowMs = SystemClock.elapsedRealtime(),
                force = forceNotification,
            )
        } else if (forceNotification) {
            promoteForegroundImmediate(config)
        }
    }

    private fun ensurePollingLoop() {
        if (pollingJob?.isActive == true) return
        pollingJob = serviceScope.launch {
            var lastCompletedTickWallMs = 0L
            var lastPlannedDelayMs = OverlayConfig.DEFAULT_POLL_INTERVAL_MS.toLong()
            while (isActive) {
                val config = OverlayPreferences.current(this@TelemetryOverlayService)
                if (!shouldStayAlive(config)) {
                    stopCleanly()
                    return@launch
                }

                if (!displayUsable.value || userPaused.value) {
                    // Hard screen-off / lockscreen / user pause: close native root child immediately!
                    SharedPowerTelemetry.setServiceActive(false)
                    powerStream.closeStream()
                    clearHalSkinCache()
                    cpuBackoff.reset()
                    lastCompletedTickWallMs = 0L
                    combine(displayUsable, userPaused) { usable, paused -> usable && !paused }
                        .first { it }
                    if (overlayAttached) {
                        overlayView?.postInvalidate()
                    }
                    continue
                }

                val sections = config.requiredProbeSections()
                if (sections.isEmpty()) {
                    SharedPowerTelemetry.setServiceActive(false)
                    powerStream.closeStream()
                    lastCompletedTickWallMs = 0L
                    delay(config.pollIntervalMs.toLong())
                    continue
                }

                SharedPowerTelemetry.setServiceActive(true)
                if (config.needsEmsAttribution && !emsLoadedAttempted) {
                    loadEmsTablesOnce()
                }

                val probeStartMs = SystemClock.elapsedRealtime()
                val rawSnap = try {
                    powerStream.sample(sections = sections)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
                val probeEndMs = SystemClock.elapsedRealtime()
                val probeElapsedMs = (probeEndMs - probeStartMs).coerceAtLeast(0L)

                val prevMult = cpuBackoff.cpuMultiplier
                val appForeground = isAppForeground()
                val multChanged = cpuBackoff.recordCpuSample(
                    elapsedCpuMs = Process.getElapsedCpuTime(),
                    wallMs = probeEndMs,
                    appForeground = appForeground,
                )
                cpuBackoff.recordProbeResult(rawSnap != null)
                if (multChanged) {
                    OverlayDiagnostics.recordBackoffChange(
                        oldMultiplier = prevMult,
                        newMultiplier = cpuBackoff.cpuMultiplier,
                        cpuPct = cpuBackoff.lastCpuPct,
                        failures = cpuBackoff.consecutiveFailures,
                    )
                }

                val stallThresholdMs = maxOf(2_500L, (lastPlannedDelayMs * 5L) / 2L)
                if (lastCompletedTickWallMs > 0L) {
                    val gapMs = probeEndMs - lastCompletedTickWallMs
                    if (gapMs > stallThresholdMs) {
                        OverlayDiagnostics.recordStall(
                            gapMs = gapMs,
                            expectedMs = lastPlannedDelayMs,
                            backoffMultiplier = cpuBackoff.cpuMultiplier,
                            probeMs = probeElapsedMs,
                        )
                    }
                }
                lastCompletedTickWallMs = probeEndMs
                OverlayDiagnostics.recordTick(
                    probeMs = probeElapsedMs,
                    backoffMultiplier = cpuBackoff.cpuMultiplier,
                )

                if (rawSnap != null) {
                    val attributedBase = if (config.needsEmsAttribution && rawSnap.rails?.midPrimeUw != null) {
                        attributeMidPrime(rawSnap)
                    } else {
                        rawSnap
                    }
                    val attributed = if (config.needsSkinThermalHal) {
                        maybeScheduleHalSkinRefresh(probeEndMs)
                        injectHalSkinIfMissing(
                            snapshot = attributedBase,
                            halSkin = cachedHalSkinReading,
                            updatedMs = cachedHalSkinUpdatedMs,
                            nowMs = probeEndMs,
                        )
                    } else {
                        attributedBase
                    }
                    lastSnapshot = attributed
                    SharedPowerTelemetry.publish(attributed, fromService = true)

                    val freshConfig = OverlayPreferences.current(this@TelemetryOverlayService)
                    if (overlayAttached) {
                        val chips = OverlayMetricsFormatter.formatChips(
                            attributed,
                            freshConfig.enabledOverlayMetrics,
                            attributed.clusterPower,
                            freshConfig.labelStyle,
                        )
                        overlayView?.render(chips, freshConfig)
                        maybeApplyOledPixelShift(freshConfig)
                    }

                    if (freshConfig.notificationStyle != OverlayNotificationStyle.OFF) {
                        val pausedNow = userPaused.value
                        val hiddenNow = overlayHiddenByUser.value
                        withContext(Dispatchers.IO) {
                            OverlayNotificationBuilder.notifyIfChanged(
                                context = this@TelemetryOverlayService,
                                gate = notificationGate,
                                snapshot = attributed,
                                config = freshConfig,
                                clusterAttribution = attributed.clusterPower,
                                paused = pausedNow,
                                overlayHidden = hiddenNow,
                                nowMs = SystemClock.elapsedRealtime(),
                                force = false,
                            )
                        }
                    }
                }

                val nextDelay = cpuBackoff.effectiveIntervalMs(
                    OverlayPreferences.current(this@TelemetryOverlayService).pollIntervalMs,
                )
                lastPlannedDelayMs = nextDelay
                delay(nextDelay)
            }
        }
    }

    private suspend fun loadEmsTablesOnce() = withContext(Dispatchers.IO) {
        emsLoadedAttempted = true
        val script = buildString {
            append(ClusterPowerAttribution.shellSnippet())
            append('\n')
            for (policy in listOf("policy0", "policy4", "policy7")) {
                append("if [ -r /sys/devices/system/cpu/cpufreq/$policy/scaling_available_frequencies ]; then\n")
                append("  printf '===OPP_$policy===\\n'\n")
                append("  cat /sys/devices/system/cpu/cpufreq/$policy/scaling_available_frequencies 2>/dev/null\n")
                append("fi\n")
            }
        }
        val res = runCatching { LibsuRootRunner.run(ShellLane.TELEMETRY, script) }.getOrNull()
        if (res == null || !res.isSuccess || res.stdout.isBlank()) return@withContext

        val sections = splitMarkedSections(res.stdout)
        emsModel = ClusterPowerAttribution.parseEmsTables(
            energyRaw = sections["EMS_ENERGY"],
            staticRaw = sections["EMS_STATIC"],
            dsuRaw = sections["EMS_DSU"],
            debugfsRaw = sections["DEBUGFS_EM"],
            metaRaw = sections["CPU_EM_META"],
        )

        val oppMap = mapOf(
            "policy0" to parseOppList(sections["OPP_policy0"]),
            "policy4" to parseOppList(sections["OPP_policy4"]),
            "policy7" to parseOppList(sections["OPP_policy7"]),
        )
        cachedClusters = defaultExynos2200Clusters(oppMap)
    }

    private fun clearHalSkinCache() {
        halSkinRefreshJob?.cancel()
        halSkinRefreshJob = null
        cachedHalSkinReading = null
        cachedHalSkinUpdatedMs = 0L
        lastHalSkinAttemptMs = 0L
    }

    private fun maybeScheduleHalSkinRefresh(nowMs: Long) {
        if (halSkinRefreshJob?.isActive == true) return
        if (lastHalSkinAttemptMs > 0L && nowMs - lastHalSkinAttemptMs < HAL_SKIN_POLL_INTERVAL_MS) return
        lastHalSkinAttemptMs = nowMs
        halSkinRefreshJob = serviceScope.launch(Dispatchers.IO) {
            val res = runCatching {
                LibsuRootRunner.run(ShellLane.TELEMETRY, "timeout 2 dumpsys thermalservice 2>/dev/null")
            }.getOrNull()
            if (res != null && res.isSuccess && res.stdout.isNotBlank()) {
                val parsed = parseHalSkinTemperature(res.stdout)
                if (parsed != null) {
                    cachedHalSkinReading = parsed
                    cachedHalSkinUpdatedMs = SystemClock.elapsedRealtime()
                }
            }
        }
    }

    private fun attributeMidPrime(snapshot: PowerTelemetrySnapshot): PowerTelemetrySnapshot {
        val currentKhz = snapshot.clusterClocksKhz.mapValues { it.value.toLong() }
        val coreUsage = snapshot.coreBusyPercent.mapValues { it.value.toDouble() }
        val coreOnline = (0..7).associateWith { core -> core in snapshot.coreBusyPercent || coreUsage.isEmpty() }
        val thermalSnap = if (snapshot.thermalZones.isNotEmpty()) {
            HardwareThermalSnapshot(
                boot = snapshot.bootId,
                temperatures = snapshot.thermalZones.map { z ->
                    val kindName = when (z.kind) {
                        ThermalZoneKind.CPU -> "CPU"
                        ThermalZoneKind.GPU -> "GPU"
                        ThermalZoneKind.BATTERY -> "BATTERY"
                        ThermalZoneKind.SKIN -> "SKIN"
                    }
                    HardwareTemperature(kindName, z.name, z.tempMilliC.toLong())
                },
                thermalStatus = null,
            )
        } else {
            null
        }
        return ClusterPowerAttribution.attribute(
            snapshot = snapshot,
            clusters = cachedClusters,
            clusterCurrentKhz = currentKhz,
            coreUsage = coreUsage,
            coreOnline = coreOnline,
            thermal = thermalSnap,
            ems = emsModel,
        )
    }

    private fun attachOrUpdateOverlay(config: OverlayConfig) {
        val wm = windowManager ?: return
        val (baseX, baseY) = activeCoordinates(config)
        val (shiftX, shiftY) = currentShiftOffset(config)
        val (clampedX, clampedY) = resolveCurrentOverlayPosition(config, viewW = 0, viewH = 0)

        if (!overlayAttached || overlayView == null) {
            val view = FloatingOverlayView(
                context = this,
                onDragMove = { newX, newY ->
                    val lp = overlayParams ?: return@FloatingOverlayView
                    val cfg = OverlayPreferences.current(this)
                    val (dragX, dragY) = resolveDraggedOverlayPosition(cfg, newX, newY)
                    lp.x = dragX
                    lp.y = dragY
                    runCatching { wm.updateViewLayout(overlayView, lp) }
                },
                onDragEnd = { finalX, finalY ->
                    val cfg = OverlayPreferences.current(this)
                    val saveX = if (cfg.horizontalAlignment == OverlayHorizontalAlignment.MANUAL) finalX else activeCoordinates(cfg).first
                    val saveY = if (cfg.verticalAnchor == OverlayVerticalAnchor.MANUAL) finalY else activeCoordinates(cfg).second
                    OverlayPreferences.updatePositionIfDirty(
                        context = this,
                        isLandscape = lastIsLandscape,
                        x = saveX,
                        y = saveY,
                        force = true,
                    )
                },
                onTap = { openOverlaySettings() },
            )
            val params = FloatingOverlayView.buildLayoutParams(this, config, clampedX, clampedY)
            view.bindWindowAccessors(
                windowX = { overlayParams?.x ?: activeCoordinates(OverlayPreferences.current(this)).first },
                windowY = { overlayParams?.y ?: activeCoordinates(OverlayPreferences.current(this)).second },
                maxBounds = { currentMaxOverlayBounds() },
                maxWidth = { currentDisplaySize().first },
                onPreferredWidthChanged = { widthPx -> applyOverlayPreferredWidth(widthPx) },
            )
            val initialChips = lastSnapshot?.let { snap ->
                OverlayMetricsFormatter.formatChips(
                    snap,
                    config.enabledOverlayMetrics,
                    snap.clusterPower,
                    config.labelStyle,
                )
            }.orEmpty()
            view.render(initialChips, config)
            val initW = view.preferredWindowWidth.takeIf { it > 0 } ?: 0
            if (view.preferredWindowWidth > 0) {
                params.width = view.preferredWindowWidth
            }
            val (initX, initY) = resolveCurrentOverlayPosition(config, viewW = initW, viewH = 0)
            params.x = initX
            params.y = initY

            try {
                wm.addView(view, params)
                overlayView = view
                overlayParams = params
                overlayAttached = true
                lastTouchInteractive = config.touchInteractive
                view.post { view.applyBlurPostAttach(wm) }
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to add floating overlay window: ${t.message}")
                overlayView = null
                overlayParams = null
                overlayAttached = false
            }
            return
        }

        val view = overlayView ?: return
        val params = overlayParams ?: return
        val effectiveW = params.width.takeIf { it > 0 } ?: view.width
        val (resolvedX, resolvedY) = resolveCurrentOverlayPosition(config, viewW = effectiveW, viewH = view.height)
        var layoutChanged = false

        if (lastTouchInteractive != config.touchInteractive) {
            val rebuilt = FloatingOverlayView.buildLayoutParams(this, config, resolvedX, resolvedY)
            params.flags = rebuilt.flags
            params.alpha = rebuilt.alpha
            lastTouchInteractive = config.touchInteractive
            layoutChanged = true
        }
        if (params.x != resolvedX || params.y != resolvedY) {
            params.x = resolvedX
            params.y = resolvedY
            layoutChanged = true
        }
        if (layoutChanged) {
            runCatching { wm.updateViewLayout(view, params) }
        }
        view.post { view.applyBlurPostAttach(wm) }
    }

    private fun detachOverlay() {
        val view = overlayView
        if (overlayAttached && view != null) {
            runCatching { windowManager?.removeViewImmediate(view) }
        }
        overlayView = null
        overlayParams = null
        overlayAttached = false
        lastTouchInteractive = null
    }

    private fun applyPositionNudge(dxPx: Int, dyPx: Int) {
        val config = OverlayPreferences.current(this)
        val (curX, curY) = activeCoordinates(config)
        val effDx = if (config.horizontalAlignment == OverlayHorizontalAlignment.MANUAL) dxPx else 0
        val effDy = if (config.verticalAnchor == OverlayVerticalAnchor.MANUAL) dyPx else 0
        val (newX, newY) = clampCoordinates(curX + effDx, curY + effDy)
        OverlayPreferences.updatePositionIfDirty(
            context = this,
            isLandscape = lastIsLandscape,
            x = newX,
            y = newY,
            force = true,
        )
        updateOverlayPositionFromConfig(OverlayPreferences.current(this))
    }

    private fun updateOverlayPositionFromConfig(config: OverlayConfig) {
        val view = overlayView ?: return
        val params = overlayParams ?: return
        if (!overlayAttached) return
        val effectiveW = params.width.takeIf { it > 0 } ?: view.width
        val (clampedX, clampedY) = resolveCurrentOverlayPosition(config, viewW = effectiveW, viewH = view.height)
        if (params.x != clampedX || params.y != clampedY) {
            params.x = clampedX
            params.y = clampedY
            runCatching { windowManager?.updateViewLayout(view, params) }
        }
    }

    private fun maybeApplyOledPixelShift(config: OverlayConfig) {
        if (!config.oledPixelShift) {
            if (pixelShiftIndex != 0) {
                pixelShiftIndex = 0
                updateOverlayPositionFromConfig(config)
            }
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (lastPixelShiftMs == 0L) {
            lastPixelShiftMs = now
            return
        }
        if (now - lastPixelShiftMs >= OLED_PIXEL_SHIFT_INTERVAL_MS) {
            lastPixelShiftMs = now
            pixelShiftIndex = (pixelShiftIndex + 1) % OLED_SHIFT_OFFSETS.size
            updateOverlayPositionFromConfig(config)
        }
    }

    private fun currentShiftOffset(config: OverlayConfig): Pair<Int, Int> =
        if (config.oledPixelShift) OLED_SHIFT_OFFSETS[pixelShiftIndex] else 0 to 0

    private fun activeCoordinates(config: OverlayConfig): Pair<Int, Int> =
        if (lastIsLandscape) config.landscapeX to config.landscapeY else config.portraitX to config.portraitY

    private fun applyOverlayPreferredWidth(widthPx: Int) {
        if (!overlayAttached) return
        val wm = windowManager ?: return
        val view = overlayView ?: return
        val params = overlayParams ?: return
        val config = OverlayPreferences.current(this)
        val effectiveW = if (widthPx > 0) widthPx else view.width
        val (targetX, targetY) = resolveCurrentOverlayPosition(config, viewW = effectiveW, viewH = view.height)
        if (params.width != widthPx || params.x != targetX || params.y != targetY) {
            params.width = widthPx
            params.x = targetX
            params.y = targetY
            runCatching { wm.updateViewLayout(view, params) }
        }
    }

    private fun resolveCurrentOverlayPosition(
        config: OverlayConfig,
        viewW: Int,
        viewH: Int,
    ): Pair<Int, Int> {
        val (baseX, baseY) = activeCoordinates(config)
        val (shiftX, shiftY) = currentShiftOffset(config)
        val (screenW, screenH) = currentDisplaySize()
        val statusBarTopPx = currentStatusBarTopPx()
        val density = resources.displayMetrics.density
        return resolveOverlayPosition(
            screenW = screenW,
            screenH = screenH,
            viewW = viewW,
            viewH = viewH,
            statusBarTopPx = statusBarTopPx,
            edgeMarginPx = (8f * density).roundToInt(),
            statusBarGapPx = (4f * density).roundToInt(),
            baseX = baseX,
            baseY = baseY,
            shiftX = shiftX,
            shiftY = shiftY,
            horizontalAlignment = config.horizontalAlignment,
            verticalAnchor = config.verticalAnchor,
        )
    }

    private fun resolveDraggedOverlayPosition(
        config: OverlayConfig,
        dragX: Int,
        dragY: Int,
    ): Pair<Int, Int> {
        val view = overlayView
        val effectiveW = overlayParams?.width?.takeIf { it > 0 } ?: (view?.width ?: 0)
        val effectiveH = view?.height ?: 0
        val (alignedX, alignedY) = resolveCurrentOverlayPosition(config, effectiveW, effectiveH)
        val outX = if (config.horizontalAlignment == OverlayHorizontalAlignment.MANUAL) dragX else alignedX
        val outY = if (config.verticalAnchor == OverlayVerticalAnchor.MANUAL) dragY else alignedY
        return outX to outY
    }

    private fun currentStatusBarTopPx(): Int = runCatching {
        windowManager?.currentWindowMetrics?.windowInsets
            ?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
            ?.top
            ?: 0
    }.getOrDefault(0).coerceAtLeast(0)

    private fun currentDisplaySize(): Pair<Int, Int> {
        val bounds = runCatching { windowManager?.currentWindowMetrics?.bounds }.getOrNull()
        val screenW = (bounds?.width() ?: resources.displayMetrics.widthPixels).coerceAtLeast(1)
        val screenH = (bounds?.height() ?: resources.displayMetrics.heightPixels).coerceAtLeast(1)
        return screenW to screenH
    }

    private fun currentMaxOverlayBounds(): Pair<Int, Int> {
        val (screenW, screenH) = currentDisplaySize()
        val viewW = maxOf(
            overlayView?.width ?: 0,
            overlayParams?.width?.takeIf { it > 0 } ?: 0,
        )
        val viewH = overlayView?.height ?: 0
        return (screenW - viewW).coerceAtLeast(0) to (screenH - viewH).coerceAtLeast(0)
    }

    private fun clampCoordinates(x: Int, y: Int): Pair<Int, Int> {
        val (maxX, maxY) = currentMaxOverlayBounds()
        return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
    }

    private fun openOverlaySettings() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
            putExtra(TelemetryOverlayController.EXTRA_OPEN_OVERLAY_SETTINGS, true)
        }
        runCatching { startActivity(intent) }
    }

    private fun refreshDisplayUsable(config: OverlayConfig, trigger: String = "sync") {
        val interactive = runCatching { powerManager?.isInteractive ?: true }.getOrDefault(true)
        val locked = runCatching { keyguardManager?.isDeviceLocked ?: false }.getOrDefault(false)
        val next = shouldPollTelemetry(interactive, locked, config.pauseWhenScreenOff)
        val prev = displayUsable.value
        displayUsable.value = next
        if (next || !interactive) {
            unlockRecheckJob?.cancel()
            unlockRecheckJob = null
        } else if (config.pauseWhenScreenOff) {
            startInteractiveUnlockWatcher()
        }
        if (next != prev) {
            OverlayDiagnostics.recordDisplayState(
                usable = next,
                interactive = interactive,
                locked = locked,
                trigger = trigger,
            )
        }
    }

    /**
     * Samsung One UI / Android 16 can suppress or delay ACTION_USER_PRESENT after
     * spending time on the lockscreen (or unlocking via biometric/Extend Unlock).
     * While the display is interactive AND still locked, poll only KeyguardManager
     * every 500ms (zero root/sysfs I/O) and exit immediately once unlocked OR
     * when the display turns off (zero wakeups while screen is off).
     */
    private fun startInteractiveUnlockWatcher() {
        if (unlockRecheckJob?.isActive == true) return
        unlockRecheckJob = serviceScope.launch {
            while (isActive) {
                delay(UNLOCK_WATCH_INTERVAL_MS)
                val cfg = OverlayPreferences.current(this@TelemetryOverlayService)
                val interactive = runCatching { powerManager?.isInteractive ?: false }.getOrDefault(false)
                if (!interactive || !cfg.pauseWhenScreenOff) {
                    refreshDisplayUsable(cfg, trigger = "unlock_watch_stop")
                    break
                }
                refreshDisplayUsable(cfg, trigger = "unlock_watch")
                if (displayUsable.value) break
            }
        }
    }

    private fun isAppForeground(): Boolean = runCatching {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }.getOrDefault(false)

    private fun registerScreenReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_USER_UNLOCKED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            // Protected system/SystemUI broadcasts (SCREEN_ON/OFF, USER_PRESENT, USER_UNLOCKED)
            // require RECEIVER_EXPORTED on Android 14+ so ACTION_USER_PRESENT is never dropped.
            registerReceiver(screenReceiver, filter, RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(screenReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun unregisterScreenReceiver() {
        if (!receiverRegistered) return
        runCatching { unregisterReceiver(screenReceiver) }
        receiverRegistered = false
    }

    companion object {
        private const val TAG = "TelemetryOverlayService"

        const val ACTION_SYNC = "com.mekki.exynos2200.overlay.ACTION_SYNC"
        const val ACTION_STOP = "com.mekki.exynos2200.overlay.ACTION_STOP"
        const val ACTION_TOGGLE_PAUSE = "com.mekki.exynos2200.overlay.ACTION_TOGGLE_PAUSE"
        const val ACTION_TOGGLE_OVERLAY_VISIBILITY =
            "com.mekki.exynos2200.overlay.ACTION_TOGGLE_OVERLAY_VISIBILITY"
        const val ACTION_NUDGE = "com.mekki.exynos2200.overlay.ACTION_NUDGE"
        const val EXTRA_DX_PX = "dx_px"
        const val EXTRA_DY_PX = "dy_px"

        private const val OLED_PIXEL_SHIFT_INTERVAL_MS = 60_000L
        private const val UNLOCK_WATCH_INTERVAL_MS = 500L
        internal const val HAL_SKIN_POLL_INTERVAL_MS = 5_000L
        internal const val HAL_SKIN_STALE_MS = 20_000L
        private val HAL_SKIN_TEMP_PATTERN = Regex(
            "Temperature\\{mValue=([-+0-9.eE]+), mType=([0-9]+), mName=([^,}]+), mStatus=([0-6])\\}",
        )

        internal fun parseHalSkinTemperature(raw: String): ThermalZoneReading? {
            var section = ""
            val currentHal = ArrayList<ThermalZoneReading>(4)
            val cachedHal = ArrayList<ThermalZoneReading>(4)
            for (line in raw.lineSequence()) {
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("Current temperatures from HAL:") -> {
                        section = "current"
                        continue
                    }
                    trimmed.startsWith("Cached temperatures:") -> {
                        section = "cached"
                        continue
                    }
                    section.isNotEmpty() && trimmed.endsWith(":") && trimmed.firstOrNull()?.isUpperCase() == true -> {
                        section = ""
                        continue
                    }
                }
                if (section.isEmpty()) continue
                val match = HAL_SKIN_TEMP_PATTERN.find(trimmed) ?: continue
                if (match.groupValues[2] != "3") continue // Temperature.TYPE_SKIN
                val deg = match.groupValues[1].toDoubleOrNull()
                    ?.takeIf { it.isFinite() && it in -30.0..120.0 } ?: continue
                val name = match.groupValues[3].trim().ifEmpty { "SKIN" }.take(64)
                val milliC = (deg * 1000.0).roundToInt()
                val reading = ThermalZoneReading(ThermalZoneKind.SKIN, name, milliC)
                if (section == "current") currentHal.add(reading) else cachedHal.add(reading)
            }
            val source = currentHal.ifEmpty { cachedHal }
            if (source.isEmpty()) return null
            val nonZero = source.filterNot { it.tempMilliC == 0 }
            val pool = nonZero.ifEmpty { source }
            var bestPriority = Int.MAX_VALUE
            var best: ThermalZoneReading? = null
            for (reading in pool) {
                val prio = PowerTelemetrySnapshot.skinZonePriority(reading.name)
                if (prio < bestPriority || (prio == bestPriority && (best == null || reading.tempMilliC > best.tempMilliC))) {
                    bestPriority = prio
                    best = reading
                }
            }
            return best
        }

        /**
         * Prefers a fresh Android Thermal HAL `TYPE_SKIN` reading over raw sysfs board proxies
         * (e.g., `xo-therm` on S23 Ultra / Snapdragon), while falling back seamlessly to sysfs
         * `SKIN` zones whenever Thermal HAL is unavailable or stale.
         */
        internal fun injectHalSkinIfMissing(
            snapshot: PowerTelemetrySnapshot,
            halSkin: ThermalZoneReading?,
            updatedMs: Long,
            nowMs: Long,
        ): PowerTelemetrySnapshot {
            if (halSkin == null) return snapshot
            if (updatedMs <= 0L || nowMs - updatedMs > HAL_SKIN_STALE_MS) return snapshot
            val withoutSysfsSkin = snapshot.thermalZones.filterNot { it.kind == ThermalZoneKind.SKIN }
            return snapshot.copy(thermalZones = withoutSysfsSkin + halSkin)
        }
        private val OLED_SHIFT_OFFSETS = arrayOf(
            0 to 0,
            1 to 0,
            2 to 0,
            2 to 1,
            1 to 2,
            0 to 1,
            -1 to 1,
            -1 to 0,
        )

        private fun isLandscapeConfig(config: Configuration): Boolean =
            config.orientation == Configuration.ORIENTATION_LANDSCAPE

        internal fun resolveOverlayPosition(
            screenW: Int,
            screenH: Int,
            viewW: Int,
            viewH: Int,
            statusBarTopPx: Int,
            edgeMarginPx: Int,
            statusBarGapPx: Int,
            baseX: Int,
            baseY: Int,
            shiftX: Int,
            shiftY: Int,
            horizontalAlignment: OverlayHorizontalAlignment,
            verticalAnchor: OverlayVerticalAnchor,
        ): Pair<Int, Int> {
            val safeW = viewW.coerceAtLeast(0)
            val safeH = viewH.coerceAtLeast(0)
            val maxX = (screenW - safeW).coerceAtLeast(0)
            val maxY = (screenH - safeH).coerceAtLeast(0)
            val rawX = when (horizontalAlignment) {
                OverlayHorizontalAlignment.MANUAL -> baseX
                OverlayHorizontalAlignment.START -> edgeMarginPx
                OverlayHorizontalAlignment.CENTER -> (screenW - safeW) / 2
                OverlayHorizontalAlignment.END -> screenW - safeW - edgeMarginPx
            }
            val rawY = when (verticalAnchor) {
                OverlayVerticalAnchor.MANUAL -> baseY
                OverlayVerticalAnchor.TOP_EDGE -> 0
                OverlayVerticalAnchor.IN_STATUS_BAR ->
                    if (statusBarTopPx > 0) ((statusBarTopPx - safeH) / 2).coerceAtLeast(0) else baseY
                OverlayVerticalAnchor.BELOW_STATUS_BAR ->
                    if (statusBarTopPx > 0) statusBarTopPx + statusBarGapPx else baseY
            }
            return (rawX + shiftX).coerceIn(0, maxX) to (rawY + shiftY).coerceIn(0, maxY)
        }

        private fun splitMarkedSections(raw: String): Map<String, String> {
            val out = LinkedHashMap<String, StringBuilder>()
            var current: String? = null
            for (line in raw.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("===") && trimmed.endsWith("===") && trimmed.length > 6) {
                    current = trimmed.removePrefix("===").removeSuffix("===")
                    out.getOrPut(current) { StringBuilder() }
                } else if (current != null) {
                    out[current]?.append(line)?.append('\n')
                }
            }
            return out.mapValues { it.value.toString() }
        }

        private fun parseOppList(raw: String?): List<Long> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.trim()
                .split(Regex("""\s+"""))
                .mapNotNull { it.toLongOrNull()?.takeIf { f -> f > 0L } }
                .sorted()
        }

        private fun defaultExynos2200Clusters(
            opps: Map<String, List<Long>> = emptyMap(),
        ): List<PerfCluster> {
            val littleOpps = opps["policy0"].orEmpty().ifEmpty {
                listOf(
                    400_000L, 576_000L, 768_000L, 960_000L, 1_152_000L,
                    1_344_000L, 1_536_000L, 1_728_000L, 1_824_000L,
                )
            }
            val midOpps = opps["policy4"].orEmpty().ifEmpty {
                listOf(
                    528_000L, 720_000L, 912_000L, 1_104_000L, 1_296_000L,
                    1_488_000L, 1_680_000L, 1_872_000L, 2_064_000L, 2_256_000L,
                    2_448_000L, 2_520_000L,
                )
            }
            val primeOpps = opps["policy7"].orEmpty().ifEmpty {
                listOf(
                    672_000L, 864_000L, 1_056_000L, 1_248_000L, 1_440_000L,
                    1_632_000L, 1_824_000L, 2_016_000L, 2_208_000L, 2_400_000L,
                    2_592_000L, 2_784_000L, 2_800_000L,
                )
            }
            return listOf(
                PerfCluster(
                    id = "policy0",
                    cores = "0 1 2 3",
                    governor = "energy_step",
                    governors = emptyList(),
                    currentKhz = littleOpps.first(),
                    minKhz = littleOpps.first(),
                    maxKhz = littleOpps.last(),
                    effectiveMaxKhz = littleOpps.last(),
                    requestedMaxKhz = null,
                    frequenciesKhz = littleOpps,
                ),
                PerfCluster(
                    id = "policy4",
                    cores = "4 5 6",
                    governor = "energy_step",
                    governors = emptyList(),
                    currentKhz = midOpps.first(),
                    minKhz = midOpps.first(),
                    maxKhz = midOpps.last(),
                    effectiveMaxKhz = midOpps.last(),
                    requestedMaxKhz = null,
                    frequenciesKhz = midOpps,
                ),
                PerfCluster(
                    id = "policy7",
                    cores = "7",
                    governor = "energy_step",
                    governors = emptyList(),
                    currentKhz = primeOpps.first(),
                    minKhz = primeOpps.first(),
                    maxKhz = primeOpps.last(),
                    effectiveMaxKhz = primeOpps.last(),
                    requestedMaxKhz = null,
                    frequenciesKhz = primeOpps,
                ),
            )
        }
    }
}
