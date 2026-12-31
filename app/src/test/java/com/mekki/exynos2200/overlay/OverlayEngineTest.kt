package com.mekki.exynos2200.overlay

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.view.View
import android.view.WindowManager
import com.mekki.exynos2200.perf.BatteryPowerKind
import com.mekki.exynos2200.perf.BatteryPowerSample
import com.mekki.exynos2200.perf.BatteryPowerTone
import com.mekki.exynos2200.perf.ClusterPowerAttribution
import com.mekki.exynos2200.perf.PerfCluster
import com.mekki.exynos2200.perf.PowerMeasureKind
import com.mekki.exynos2200.perf.PowerProbeSection
import com.mekki.exynos2200.perf.PowerTelemetrySnapshot
import com.mekki.exynos2200.perf.SharedPowerTelemetry
import com.mekki.exynos2200.perf.SocPowerRails
import com.mekki.exynos2200.perf.ThermalZoneKind
import com.mekki.exynos2200.perf.ThermalZoneReading
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OverlayEngineTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        OverlayPreferences.resetForTests()
        OverlayNotificationBuilder.resetForTests()
        OverlayDiagnostics.resetForTests()
        SharedPowerTelemetry.resetForTests()
        app.getSharedPreferences("exynos2200_overlay_prefs", android.content.Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        OverlayPreferences.resetForTests()
        OverlayNotificationBuilder.resetForTests()
        OverlayDiagnostics.resetForTests()
        SharedPowerTelemetry.resetForTests()
    }

    // -------------------------------------------------------------------------
    // 1. OverlayConfig.requiredProbeSections()
    // -------------------------------------------------------------------------

    @Test
    fun configDefaultsAreStrictlyOptInAndInactiveRequestsNoProbeSections() {
        val defaults = OverlayConfig()
        assertFalse(defaults.overlayEnabled)
        assertEquals(OverlayNotificationStyle.OFF, defaults.notificationStyle)
        assertFalse(defaults.isAnyMonitorActive)
        assertFalse(defaults.touchInteractive)
        assertFalse(defaults.enableBlur)
        assertTrue(defaults.pauseWhenScreenOff)
        assertFalse(defaults.oledPixelShift)
        assertEquals(emptySet<PowerProbeSection>(), defaults.requiredProbeSections())
    }

    @Test
    fun requiredProbeSectionsComputesExactMinimalBitmask() {
        val batteryOnly = OverlayConfig(
            overlayEnabled = true,
            notificationStyle = OverlayNotificationStyle.OFF,
            enabledOverlayMetrics = setOf(OverlayMetric.BATTERY_POWER),
        )
        assertEquals(setOf(PowerProbeSection.BATTERY), batteryOnly.requiredProbeSections())
        assertFalse(batteryOnly.needsEmsAttribution)

        val midPower = OverlayConfig(
            overlayEnabled = true,
            notificationStyle = OverlayNotificationStyle.OFF,
            enabledOverlayMetrics = setOf(OverlayMetric.CLUSTER_MID_POWER),
        )
        assertEquals(
            setOf(
                PowerProbeSection.PMIC,
                PowerProbeSection.CPU_CLOCKS,
                PowerProbeSection.THERMALS,
                PowerProbeSection.CPU_STAT,
            ),
            midPower.requiredProbeSections(),
        )
        assertTrue(midPower.needsEmsAttribution)

        val primePower = OverlayConfig(
            overlayEnabled = false,
            notificationStyle = OverlayNotificationStyle.LIVE_CHIP_PROMOTED,
            enabledNotificationMetrics = setOf(OverlayMetric.CLUSTER_PRIME_POWER),
            enabledChipMetrics = setOf(OverlayMetric.CLUSTER_PRIME_POWER),
        )
        assertEquals(
            setOf(
                PowerProbeSection.PMIC,
                PowerProbeSection.CPU_CLOCKS,
                PowerProbeSection.THERMALS,
                PowerProbeSection.CPU_STAT,
            ),
            primePower.requiredProbeSections(),
        )
        assertTrue(primePower.needsEmsAttribution)

        val chipOnlyExtra = OverlayConfig(
            overlayEnabled = false,
            notificationStyle = OverlayNotificationStyle.LIVE_CHIP_PROMOTED,
            enabledNotificationMetrics = setOf(OverlayMetric.BATTERY_POWER),
            enabledChipMetrics = setOf(OverlayMetric.BATTERY_POWER, OverlayMetric.GPU_FREQ),
        )
        assertEquals(
            setOf(PowerProbeSection.BATTERY, PowerProbeSection.GPU),
            chipOnlyExtra.requiredProbeSections(),
        )

        val combined = OverlayConfig(
            overlayEnabled = true,
            notificationStyle = OverlayNotificationStyle.STANDARD_ONGOING,
            enabledOverlayMetrics = setOf(OverlayMetric.GPU_FREQ),
            enabledNotificationMetrics = setOf(OverlayMetric.CPU_USAGE, OverlayMetric.TEMPS_CPU_GPU),
        )
        assertEquals(
            setOf(
                PowerProbeSection.GPU,
                PowerProbeSection.CPU_STAT,
                PowerProbeSection.THERMALS,
            ),
            combined.requiredProbeSections(),
        )
    }

    // -------------------------------------------------------------------------
    // 2. OverlayMetricsFormatter (all metrics, avminfo parity, Mid~/Prime~, <=14 chars)
    // -------------------------------------------------------------------------

    @Test
    fun formatterRendersAllMetricsAndAvminfoWattageParity() {
        val preview = OverlayMetricsFormatter.samplePreviewSnapshot()
        val allChips = OverlayMetricsFormatter.formatChips(preview, OverlayMetric.entries.toSet())
        assertEquals(OverlayMetric.entries.size, allChips.size)

        val byMetric = allChips.associateBy { it.metric }
        assertEquals("-4.2W", byMetric[OverlayMetric.BATTERY_POWER]?.value)
        assertEquals(BatteryPowerTone.NORMAL, byMetric[OverlayMetric.BATTERY_POWER]?.tone)
        assertEquals("84% 4.06V -1035mA", byMetric[OverlayMetric.BATTERY_DETAILS]?.value)
        assertEquals("2.34W", byMetric[OverlayMetric.SOC_TOTAL_POWER]?.value)
        assertEquals("0.48W", byMetric[OverlayMetric.CLUSTER_LITTLE_POWER]?.value)
        assertEquals("~0.69W", byMetric[OverlayMetric.CLUSTER_MID_POWER]?.value)
        assertEquals("~0.43W", byMetric[OverlayMetric.CLUSTER_PRIME_POWER]?.value)
        assertEquals("0.31W", byMetric[OverlayMetric.GPU_POWER]?.value)
        assertEquals("1.5/2.1/2.5G", byMetric[OverlayMetric.CPU_FREQS]?.value)
        assertEquals("555M 28%", byMetric[OverlayMetric.GPU_FREQ]?.value)
        assertEquals("C44° G40°", byMetric[OverlayMetric.TEMPS_CPU_GPU]?.value)
        assertEquals("B34.2° S35.4°", byMetric[OverlayMetric.TEMP_BATTERY_SKIN]?.value)
        assertEquals("25%", byMetric[OverlayMetric.CPU_USAGE]?.value)

        // avminfo wattage parity: Super Fast charging, weak USB drain, near-zero hold, negotiated max
        val superFastSnap = preview.copy(
            battery = BatteryPowerSample(
                isSamsung = true,
                level = 42,
                status = "Charging",
                speed = "Super Fast",
                powerKind = BatteryPowerKind.LIVE,
                voltageUv = 4_180_000L,
                currentUa = 5_120_000L,
                powerUw = 21_401_600L,
                timeToFullSeconds = 3703,
            ),
        )
        val fastChip = OverlayMetricsFormatter.formatChips(
            superFastSnap,
            setOf(OverlayMetric.BATTERY_POWER, OverlayMetric.BATTERY_DETAILS),
        ).associateBy { it.metric }
        assertEquals("+21.4W", fastChip[OverlayMetric.BATTERY_POWER]?.value)
        assertEquals(BatteryPowerTone.ACCENT, fastChip[OverlayMetric.BATTERY_POWER]?.tone)
        assertEquals("42% 4.18V +5120mA ~1h02m", fastChip[OverlayMetric.BATTERY_DETAILS]?.value)

        val weakUsbSnap = preview.copy(
            battery = BatteryPowerSample(
                isSamsung = true,
                level = 18,
                status = "Charging",
                speed = "Slow",
                powerUw = -4_814_640L,
            ),
        )
        val weakChip = OverlayMetricsFormatter.formatChips(
            weakUsbSnap,
            setOf(OverlayMetric.BATTERY_POWER),
        ).single()
        assertEquals("-4.8W", weakChip.value)
        assertEquals(BatteryPowerTone.DANGER, weakChip.tone)

        val negotiatedSnap = preview.copy(
            battery = BatteryPowerSample(
                status = "Charging",
                speed = "Fast",
                powerUw = null,
                inputPowerUw = null,
                maxPowerUw = 27_000_000L,
            ),
        )
        val negChip = OverlayMetricsFormatter.formatChips(
            negotiatedSnap,
            setOf(OverlayMetric.BATTERY_POWER),
        ).single()
        assertEquals("≤27W", negChip.value)
    }

    @Test
    fun formatterUsesMidPrimeEmsAttributionAndConservesSharedRail() {
        val base = PowerTelemetrySnapshot(
            bootId = "00000000-0000-4000-8000-000000002200",
            mode = "stream",
            elapsedUs = 300L,
            rails = SocPowerRails(
                littleUw = 400_000L,
                midPrimeUw = 1_500_000L,
                gpuUw = 200_000L,
                socUw = 2_100_000L,
                midPrimeVoltageUv = 820_000L,
            ),
            clusterClocksKhz = mapOf(
                "policy0" to 1_536_000,
                "policy4" to 2_112_000,
                "policy7" to 2_784_000,
            ),
            coreBusyPercent = mapOf(4 to 40f, 5 to 30f, 6 to 20f, 7 to 80f),
        )
        val clusters = listOf(
            PerfCluster("policy0", "0 1 2 3", "energy_step", emptyList(), 1_536_000L, 400_000L, 1_824_000L, 1_824_000L, null, listOf(400_000L, 1_824_000L)),
            PerfCluster("policy4", "4 5 6", "energy_step", emptyList(), 2_112_000L, 528_000L, 2_520_000L, 2_520_000L, null, listOf(528_000L, 2_520_000L)),
            PerfCluster("policy7", "7", "energy_step", emptyList(), 2_784_000L, 672_000L, 2_800_000L, 2_800_000L, null, listOf(672_000L, 2_800_000L)),
        )
        val attributed = ClusterPowerAttribution.attribute(
            snapshot = base,
            clusters = clusters,
            clusterCurrentKhz = base.clusterClocksKhz.mapValues { it.value.toLong() },
            coreUsage = base.coreBusyPercent.mapValues { it.value.toDouble() },
            coreOnline = (0..7).associateWith { true },
            thermal = null,
            ems = null,
        )
        val mid = requireNotNull(attributed.clusterPower["policy4"])
        val prime = requireNotNull(attributed.clusterPower["policy7"])
        assertEquals(PowerMeasureKind.SHARED_RAIL_ESTIMATE, mid.kind)
        assertEquals(PowerMeasureKind.SHARED_RAIL_ESTIMATE, prime.kind)
        assertEquals(1_500_000L, mid.microWatts + prime.microWatts)

        val chips = OverlayMetricsFormatter.formatChips(
            attributed,
            setOf(OverlayMetric.CLUSTER_MID_POWER, OverlayMetric.CLUSTER_PRIME_POWER),
            attributed.clusterPower,
        ).associateBy { it.metric }
        assertTrue(chips[OverlayMetric.CLUSTER_MID_POWER]!!.value.startsWith("~"))
        assertTrue(chips[OverlayMetric.CLUSTER_PRIME_POWER]!!.value.startsWith("~"))
    }

    @Test
    fun shortCriticalTextRespectsChipSizeAndCustomChipMetrics() {
        val preview = OverlayMetricsFormatter.samplePreviewSnapshot()
        val compactCfg = OverlayConfig(
            notificationStyle = OverlayNotificationStyle.LIVE_CHIP_PROMOTED,
            liveChipSize = LiveChipSize.COMPACT,
        )
        val normalShort = OverlayMetricsFormatter.formatShortCriticalText(preview, compactCfg, preview.clusterPower)
        assertTrue("Expected <= 14 chars, got '$normalShort'", normalShort.length <= 14)
        assertEquals("-4.2W · 44°C", normalShort)

        val standardCfg = compactCfg.copy(
            liveChipSize = LiveChipSize.STANDARD,
            enabledChipMetrics = setOf(
                OverlayMetric.BATTERY_POWER,
                OverlayMetric.SOC_TOTAL_POWER,
                OverlayMetric.TEMPS_CPU_GPU,
            ),
        )
        val standardText = OverlayMetricsFormatter.formatShortCriticalText(preview, standardCfg, preview.clusterPower)
        assertTrue("Expected <= 26 chars, got '$standardText'", standardText.length <= LiveChipSize.STANDARD.maxChars)
        assertTrue(standardText.contains("-4.2W"))
        assertTrue(standardText.contains("SoC 2.3W"))

        val marqueeCfg = compactCfg.copy(
            liveChipSize = LiveChipSize.EXTENDED_MARQUEE,
            enabledChipMetrics = setOf(
                OverlayMetric.BATTERY_POWER,
                OverlayMetric.CLUSTER_LITTLE_POWER,
                OverlayMetric.CLUSTER_MID_POWER,
                OverlayMetric.CLUSTER_PRIME_POWER,
                OverlayMetric.CPU_FREQS,
                OverlayMetric.TEMPS_CPU_GPU,
            ),
        )
        val marqueeText = OverlayMetricsFormatter.formatShortCriticalText(preview, marqueeCfg, preview.clusterPower)
        assertTrue("Expected > 14 chars for marquee chip, got '$marqueeText'", marqueeText.length > 14)
        assertTrue(
            "Expected <= 48 chars for marquee chip, got '$marqueeText'",
            marqueeText.length <= LiveChipSize.EXTENDED_MARQUEE.maxChars,
        )
        assertTrue(marqueeText.contains("L0.5W"))
        assertTrue(marqueeText.contains("M~0.7W"))
        assertTrue(marqueeText.contains("P~0.4W"))

        val wideSnap = preview.copy(
            battery = BatteryPowerSample(
                status = "Charging",
                speed = "Super Fast",
                powerUw = 25_840_000L,
            ),
            thermalZones = listOf(
                ThermalZoneReading(ThermalZoneKind.CPU, "BIG", 105_400),
            ),
            cpuTotalBusyPercent = 100f,
        )
        val wideShort = OverlayMetricsFormatter.formatShortCriticalText(wideSnap, compactCfg)
        assertTrue("Expected <= 14 chars for wide values, got '$wideShort'", wideShort.length <= 14)

        val emptySnap = PowerTelemetrySnapshot(
            bootId = "00000000-0000-4000-8000-000000002200",
            mode = "once",
            elapsedUs = 10L,
        )
        val emptyShort = OverlayMetricsFormatter.formatShortCriticalText(emptySnap, compactCfg)
        assertTrue(emptyShort.isNotEmpty() && emptyShort.length <= 14)

        val title = OverlayMetricsFormatter.formatNotificationTitle(preview, compactCfg)
        val body = OverlayMetricsFormatter.formatNotificationBody(preview, compactCfg)
        assertTrue(title.contains("-4.2W"))
        assertTrue(body.contains("SoC 2.34W"))
        assertTrue(body.contains("C44° G40°"))
    }

    // -------------------------------------------------------------------------
    // 3. OverlayNotificationBuilder & NotificationThrottleGate
    // -------------------------------------------------------------------------

    @Test
    fun notificationThrottleGateDedupsSignaturesAndRespectsMinInterval() {
        val gate = NotificationThrottleGate()

        assertTrue(gate.shouldPost("sig-1", nowMs = 1_000L, minIntervalMs = 2_000))
        gate.recordPosted("sig-1", nowMs = 1_000L)

        // Identical signature skipped even after interval passes
        assertFalse(gate.shouldPost("sig-1", nowMs = 5_000L, minIntervalMs = 2_000))

        // Different signature blocked while within minIntervalMs
        assertFalse(gate.shouldPost("sig-2", nowMs = 2_500L, minIntervalMs = 2_000))

        // Different signature allowed once minIntervalMs elapsed
        assertTrue(gate.shouldPost("sig-2", nowMs = 3_000L, minIntervalMs = 2_000))
        gate.recordPosted("sig-2", nowMs = 3_000L)

        // Force bypasses both dedup and throttle (control / mode transitions)
        assertTrue(gate.shouldPost("sig-2", nowMs = 3_100L, minIntervalMs = 2_000, force = true))
    }

    @Test
    fun notificationBuilderSelectsSilentChannelsAndBuildsOngoingActions() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)
        val snap = OverlayMetricsFormatter.samplePreviewSnapshot()
        val gate = NotificationThrottleGate()

        val quietCfg = OverlayConfig(
            overlayEnabled = true,
            notificationStyle = OverlayNotificationStyle.STANDARD_ONGOING,
            notificationMinIntervalMs = 2000,
        )
        assertEquals(OverlayNotificationBuilder.CHANNEL_QUIET, OverlayNotificationBuilder.channelFor(quietCfg.notificationStyle))
        assertTrue(
            OverlayNotificationBuilder.notifyIfChanged(
                context = app,
                gate = gate,
                snapshot = snap,
                config = quietCfg,
                nowMs = 1_000L,
            ),
        )
        // Exact duplicate suppressed
        assertFalse(
            OverlayNotificationBuilder.notifyIfChanged(
                context = app,
                gate = gate,
                snapshot = snap,
                config = quietCfg,
                nowMs = 10_000L,
            ),
        )

        val quietChannel = requireNotNull(nm.getNotificationChannel(OverlayNotificationBuilder.CHANNEL_QUIET))
        val chipChannel = requireNotNull(nm.getNotificationChannel(OverlayNotificationBuilder.CHANNEL_LIVE_CHIP))
        assertEquals(NotificationManager.IMPORTANCE_LOW, quietChannel.importance)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, chipChannel.importance)
        assertFalse(quietChannel.canShowBadge())
        assertFalse(chipChannel.canShowBadge())
        assertEquals(null, chipChannel.sound)

        val liveChipCfg = quietCfg.copy(notificationStyle = OverlayNotificationStyle.LIVE_CHIP_PROMOTED)
        val (_, notification) = OverlayNotificationBuilder.buildForSnapshot(app, snap, liveChipCfg)
        assertEquals(OverlayNotificationBuilder.CHANNEL_LIVE_CHIP, notification.channelId)
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertTrue((notification.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
        // Pause + Hide + Stop actions when overlayEnabled == true
        assertEquals(3, notification.actions?.size)
        val contentIntent = shadowOf(notification.contentIntent).savedIntent
        assertTrue(contentIntent.getBooleanExtra(TelemetryOverlayController.EXTRA_OPEN_OVERLAY_SETTINGS, false))
    }

    // -------------------------------------------------------------------------
    // 4. Cryo CPU Self-Care Backoff State Machine
    // -------------------------------------------------------------------------

    @Test
    fun cpuSelfCareBackoffIgnoresForegroundAndRecoversQuickly() {
        val backoff = CpuSelfCareBackoff()
        assertEquals(1_000L, backoff.effectiveIntervalMs(1000))

        // Baseline seed
        backoff.recordCpuSample(elapsedCpuMs = 100L, wallMs = 1_000L)
        assertEquals(1, backoff.cpuMultiplier)

        // Foreground UI spike MUST NOT penalize the overlay
        assertFalse(backoff.recordCpuSample(elapsedCpuMs = 2_000L, wallMs = 2_000L, appForeground = true))
        assertEquals(1, backoff.cpuMultiplier)

        // 2 moderate background ticks (>= 50%) do NOT escalate yet (requires 3 consecutive)
        assertFalse(backoff.recordCpuSample(elapsedCpuMs = 2_550L, wallMs = 3_000L)) // 55%
        assertFalse(backoff.recordCpuSample(elapsedCpuMs = 3_100L, wallMs = 4_000L)) // 55%
        assertEquals(1, backoff.cpuMultiplier)
        // 3rd consecutive moderate -> doubles to 2x
        assertTrue(backoff.recordCpuSample(elapsedCpuMs = 3_650L, wallMs = 5_000L)) // 55%
        assertEquals(2, backoff.cpuMultiplier)
        assertEquals(2_000L, backoff.effectiveIntervalMs(1000))

        // Sustained >1 full core (>= 120%) doubles to 4x and caps at 4x (never 8x freeze)
        assertTrue(backoff.recordCpuSample(elapsedCpuMs = 4_950L, wallMs = 6_000L)) // 130%
        assertEquals(4, backoff.cpuMultiplier)
        assertFalse(backoff.recordCpuSample(elapsedCpuMs = 6_250L, wallMs = 7_000L)) // 130% -> capped at 4x
        assertEquals(4, backoff.cpuMultiplier)

        // Fast recovery: 1 calm tick (<= 25%) immediately halves 4x -> 2x -> 1x
        assertTrue(backoff.recordCpuSample(elapsedCpuMs = 6_350L, wallMs = 8_000L)) // 10%
        assertEquals(2, backoff.cpuMultiplier)
        assertTrue(backoff.recordCpuSample(elapsedCpuMs = 6_450L, wallMs = 9_000L)) // 10%
        assertEquals(1, backoff.cpuMultiplier)

        // > 4 consecutive probe failures applies 2x extra factor (capped at 4x total)
        repeat(4) { backoff.recordProbeResult(success = false) }
        assertEquals(1_000L, backoff.effectiveIntervalMs(1000))
        backoff.recordProbeResult(success = false) // 5th failure -> > 4
        assertEquals(2_000L, backoff.effectiveIntervalMs(1000))

        // Probe recovery clears failure multiplier immediately
        backoff.recordProbeResult(success = true)
        assertEquals(1_000L, backoff.effectiveIntervalMs(1000))
    }

    @Test
    fun diagnosticsTracksCountersAndCapsAnomalyRing() {
        OverlayDiagnostics.recordTick(probeMs = 14L, backoffMultiplier = 1)
        OverlayDiagnostics.recordTick(probeMs = 28L, backoffMultiplier = 1)
        assertEquals(2L, OverlayDiagnostics.snapshot().totalTicks)
        assertEquals(28L, OverlayDiagnostics.snapshot().lastProbeMs)
        assertEquals(28L, OverlayDiagnostics.snapshot().maxProbeMs)
        assertTrue(OverlayDiagnostics.snapshot().recentEvents.isEmpty())

        repeat(30) { i ->
            OverlayDiagnostics.recordStreamTimeout(budgetMs = 900L, coldStart = i == 0)
        }
        val snap = OverlayDiagnostics.snapshot()
        assertEquals(30L, snap.streamTimeouts)
        assertEquals(24, snap.recentEvents.size)
    }

    // -------------------------------------------------------------------------
    // 5. OverlayPreferences opt-in defaults & round-trip
    // -------------------------------------------------------------------------

    @Test
    fun overlayPreferencesOptInDefaultsRoundTripAndResetPosition() {
        val initial = OverlayPreferences.current(app)
        assertFalse(initial.overlayEnabled)
        assertEquals(OverlayNotificationStyle.OFF, initial.notificationStyle)

        val updated = OverlayPreferences.update(app) { cfg ->
            cfg.copy(
                overlayEnabled = true,
                notificationStyle = OverlayNotificationStyle.LIVE_CHIP_PROMOTED,
                layoutStyle = OverlayLayoutStyle.METRIC_GRID,
                enabledOverlayMetrics = emptySet(), // explicit empty set must persist!
                enabledNotificationMetrics = setOf(OverlayMetric.BATTERY_POWER, OverlayMetric.CPU_USAGE),
                enabledChipMetrics = setOf(OverlayMetric.BATTERY_POWER, OverlayMetric.CLUSTER_MID_POWER),
                liveChipSize = LiveChipSize.EXTENDED_MARQUEE,
                pollIntervalMs = 500,
                notificationMinIntervalMs = 3000,
                surfaceTheme = OverlaySurfaceTheme.LIGHT,
                textColorMode = OverlayTextColorMode.ACCENT,
                backgroundAlpha = 0.65f,
                textScale = 1.25f,
                textShadow = false,
                enableBlur = true,
                touchInteractive = true,
                lockPosition = true,
                pauseWhenScreenOff = false,
                oledPixelShift = true,
                portraitX = 120,
                portraitY = 340,
                landscapeX = 220,
                landscapeY = 90,
                horizontalAlignment = OverlayHorizontalAlignment.CENTER,
                verticalAnchor = OverlayVerticalAnchor.BELOW_STATUS_BAR,
            )
        }
        assertEquals(emptySet<OverlayMetric>(), updated.enabledOverlayMetrics)

        // Simulate process restart by resetting in-memory cache and re-reading SharedPreferences
        OverlayPreferences.resetForTests()
        val reloaded = OverlayPreferences.current(app)
        assertEquals(updated, reloaded)
        assertEquals(emptySet<OverlayMetric>(), reloaded.enabledOverlayMetrics)

        val reset = OverlayPreferences.resetPosition(app)
        assertEquals(OverlayConfig.DEFAULT_PORTRAIT_X, reset.portraitX)
        assertEquals(OverlayConfig.DEFAULT_PORTRAIT_Y, reset.portraitY)
        assertEquals(OverlayConfig.DEFAULT_LANDSCAPE_X, reset.landscapeX)
        assertEquals(OverlayConfig.DEFAULT_LANDSCAPE_Y, reset.landscapeY)
        assertEquals(OverlayHorizontalAlignment.MANUAL, reset.horizontalAlignment)
        assertEquals(OverlayVerticalAnchor.MANUAL, reset.verticalAnchor)
        // Non-position settings preserved
        assertTrue(reset.overlayEnabled)
        assertEquals(OverlayLayoutStyle.METRIC_GRID, reset.layoutStyle)
    }

    // -------------------------------------------------------------------------
    // 6. OverlayCommandQueue coalescing
    // -------------------------------------------------------------------------

    @Test
    fun commandQueueCoalescesRapidMovesAndSyncs() {
        val queued = ArrayDeque<Runnable>()
        val manualExecutor = Executor { queued.addLast(it) }
        val queue = OverlayCommandQueue(manualExecutor)

        val moves = mutableListOf<Pair<Int, Int>>()
        var syncRuns = 0

        queue.enqueueMoveBy(10, 0) { dx, dy -> moves.add(dx to dy) }
        queue.enqueueMoveBy(10, -5) { dx, dy -> moves.add(dx to dy) }
        queue.enqueueMoveBy(5, 15) { dx, dy -> moves.add(dx to dy) }
        queue.enqueueSync { syncRuns += 100 } // overwritten before drain
        queue.enqueueSync { syncRuns += 1 }

        assertEquals(1, queued.size)
        while (queued.isNotEmpty()) {
            queued.removeFirst().run()
        }

        assertEquals(listOf(25 to 10), moves)
        assertEquals(1, syncRuns)
    }

    // -------------------------------------------------------------------------
    // 7. FloatingOverlayView low-overhead rendering, WCAG contrast & pass-through alpha
    // -------------------------------------------------------------------------

    @Test
    fun floatingOverlayViewEnforcesSoftwareLayerPassThroughAlphaWcagAndDirtyCheck() {
        val passThroughCfg = OverlayConfig(
            overlayEnabled = true,
            layoutStyle = OverlayLayoutStyle.COMPACT_PILL,
            touchInteractive = false,
            enableBlur = false,
        )
        val passLp = FloatingOverlayView.buildLayoutParams(app, passThroughCfg, 20, 40)
        assertTrue((passLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertTrue((passLp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue("Pass-through alpha must be capped <= 0.8f for Android 12+", passLp.alpha in 0.01f..0.8f)

        val interactiveLp = FloatingOverlayView.buildLayoutParams(
            app,
            passThroughCfg.copy(touchInteractive = true),
            20,
            40,
        )
        assertEquals(0, interactiveLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertEquals(1f, interactiveLp.alpha, 0.0001f)

        // WCAG >= 4.5:1 contrast across both dark & light auto palettes
        for (theme in listOf(OverlaySurfaceTheme.DARK, OverlaySurfaceTheme.LIGHT)) {
            val palette = FloatingOverlayView.resolvePalette(
                passThroughCfg.copy(surfaceTheme = theme, textColorMode = OverlayTextColorMode.AUTO),
                systemNightMode = theme == OverlaySurfaceTheme.DARK,
            )
            for (tone in BatteryPowerTone.entries) {
                val ratio = FloatingOverlayView.contrastRatioInt(palette.colorForTone(tone), palette.surfaceRgb)
                assertTrue(
                    "Contrast for $theme/$tone should be >= 4.5, was $ratio",
                    ratio >= FloatingOverlayView.WCAG_MIN_CONTRAST - 0.05f,
                )
            }
        }

        val view = FloatingOverlayView(app, { _, _ -> }, { _, _ -> }, {})
        assertEquals(View.LAYER_TYPE_SOFTWARE, view.layerType)

        val snap1 = OverlayMetricsFormatter.samplePreviewSnapshot()
        val chips1 = OverlayMetricsFormatter.formatChips(snap1, passThroughCfg.enabledOverlayMetrics)
        view.render(chips1, passThroughCfg)
        assertEquals(1, view.rebuildCount)
        val initialMutations = view.textMutationCount
        assertTrue(initialMutations > 0)

        // Identical tick -> ZERO rebuilds, ZERO text/color mutations
        view.render(chips1, passThroughCfg)
        assertEquals(1, view.rebuildCount)
        assertEquals(initialMutations, view.textMutationCount)

        // Value-only change -> ZERO rebuilds, only changed text mutated
        val snap2 = snap1.copy(
            battery = snap1.battery?.copy(powerUw = -6_500_000L),
        )
        val chips2 = OverlayMetricsFormatter.formatChips(snap2, passThroughCfg.enabledOverlayMetrics)
        view.render(chips2, passThroughCfg)
        assertEquals(1, view.rebuildCount)
        assertTrue(view.textMutationCount > initialMutations)

        // Layout style change -> triggers structural rebuild
        val gridCfg = passThroughCfg.copy(layoutStyle = OverlayLayoutStyle.METRIC_GRID)
        view.render(chips2, gridCfg)
        assertEquals(2, view.rebuildCount)
    }

    @Test
    fun singleLineBarResistsStaleShrunkFrameAndRetainsHighWaterWidthForLoad() {
        val reportedWidths = mutableListOf<Int>()
        val view = FloatingOverlayView(app, { _, _ -> }, { _, _ -> }, {})
        view.bindWindowAccessors(
            windowX = { 34 },
            windowY = { 80 },
            maxBounds = { 1080 to 2340 },
            maxWidth = { 2400 },
            onPreferredWidthChanged = { reportedWidths.add(it) },
        )

        val barCfg = OverlayConfig(
            overlayEnabled = true,
            layoutStyle = OverlayLayoutStyle.SINGLE_LINE_BAR,
            enabledOverlayMetrics = setOf(
                OverlayMetric.CLUSTER_LITTLE_POWER,
                OverlayMetric.CLUSTER_MID_POWER,
                OverlayMetric.CLUSTER_PRIME_POWER,
                OverlayMetric.CPU_FREQS,
                OverlayMetric.GPU_FREQ,
                OverlayMetric.TEMP_BATTERY_SKIN,
                OverlayMetric.CPU_USAGE,
            ),
        )
        val wideSnap = OverlayMetricsFormatter.samplePreviewSnapshot().copy(
            gpuClockMhz = 1209,
            gpuBusyPercent = 100,
            cpuTotalBusyPercent = 100f,
        )
        val wideChips = OverlayMetricsFormatter.formatChips(wideSnap, barCfg.enabledOverlayMetrics, wideSnap.clusterPower)
        view.render(wideChips, barCfg)
        val fullWidth = view.preferredWindowWidth
        assertTrue("Expected positive preferred width for SINGLE_LINE_BAR", fullWidth > 0)
        assertEquals(fullWidth, reportedWidths.last())

        // Simulate a stale shrunk WindowManager frame: AT_MOST(halfWidth) must NOT clamp the bar.
        val staleHalfSpec = View.MeasureSpec.makeMeasureSpec(fullWidth / 2, View.MeasureSpec.AT_MOST)
        val wrapHeightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(staleHalfSpec, wrapHeightSpec)
        assertEquals(fullWidth, view.measuredWidth)

        // Shrinking values (e.g. GPU drops to idle, LOAD drops to 4%) keeps high-water width with zero WMS churn.
        val narrowSnap = wideSnap.copy(
            gpuClockMhz = null,
            gpuBusyPercent = 0,
            cpuTotalBusyPercent = 4f,
        )
        val narrowChips = OverlayMetricsFormatter.formatChips(narrowSnap, barCfg.enabledOverlayMetrics, narrowSnap.clusterPower)
        val reportsBeforeShrink = reportedWidths.size
        view.render(narrowChips, barCfg)
        assertEquals(fullWidth, view.preferredWindowWidth)
        assertEquals(reportsBeforeShrink, reportedWidths.size)

        // Growing back wider than high-water still expands immediately.
        view.measure(staleHalfSpec, wrapHeightSpec)
        assertEquals(fullWidth, view.measuredWidth)

        // Switching to a vertical layout resets window width back to WRAP_CONTENT.
        view.render(narrowChips, barCfg.copy(layoutStyle = OverlayLayoutStyle.MULTI_ROW_HUD))
        assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, view.preferredWindowWidth)
        assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, reportedWidths.last())
    }

    @Test
    fun resolveOverlayPositionCentersAndSnapsToStatusBarAccurately() {
        // Exact display centering for a 1019px bar on a 1080px screen -> (1080-1019)/2 = 30
        assertEquals(
            30 to 80,
            TelemetryOverlayService.resolveOverlayPosition(
                screenW = 1080,
                screenH = 2340,
                viewW = 1019,
                viewH = 48,
                statusBarTopPx = 76,
                edgeMarginPx = 17,
                statusBarGapPx = 8,
                baseX = 55,
                baseY = 80,
                shiftX = 0,
                shiftY = 0,
                horizontalAlignment = OverlayHorizontalAlignment.CENTER,
                verticalAnchor = OverlayVerticalAnchor.MANUAL,
            ),
        )
        // OLED pixel shift moves around the exact center line
        assertEquals(
            32 to 85,
            TelemetryOverlayService.resolveOverlayPosition(
                screenW = 1080,
                screenH = 2340,
                viewW = 1019,
                viewH = 48,
                statusBarTopPx = 76,
                edgeMarginPx = 17,
                statusBarGapPx = 8,
                baseX = 55,
                baseY = 80,
                shiftX = 2,
                shiftY = 1,
                horizontalAlignment = OverlayHorizontalAlignment.CENTER,
                verticalAnchor = OverlayVerticalAnchor.BELOW_STATUS_BAR,
            ),
        )
        // In-status-bar vertical centering & END horizontal alignment
        assertEquals(
            1080 - 400 - 17 to (76 - 40) / 2,
            TelemetryOverlayService.resolveOverlayPosition(
                screenW = 1080,
                screenH = 2340,
                viewW = 400,
                viewH = 40,
                statusBarTopPx = 76,
                edgeMarginPx = 17,
                statusBarGapPx = 8,
                baseX = 55,
                baseY = 120,
                shiftX = 0,
                shiftY = 0,
                horizontalAlignment = OverlayHorizontalAlignment.END,
                verticalAnchor = OverlayVerticalAnchor.IN_STATUS_BAR,
            ),
        )
        // TOP_EDGE pins flush to Y=0 above the status bar/cutout and combines with CENTER
        assertEquals(
            (1080 - 500) / 2 to 0,
            TelemetryOverlayService.resolveOverlayPosition(
                screenW = 1080,
                screenH = 2340,
                viewW = 500,
                viewH = 20,
                statusBarTopPx = 82,
                edgeMarginPx = 17,
                statusBarGapPx = 8,
                baseX = 55,
                baseY = 120,
                shiftX = 0,
                shiftY = 0,
                horizontalAlignment = OverlayHorizontalAlignment.CENTER,
                verticalAnchor = OverlayVerticalAnchor.TOP_EDGE,
            ),
        )
        assertEquals(0.50f, OverlayConfig(textScale = 0.50f).sanitized().textScale, 0.0001f)
        assertEquals(0.50f, OverlayConfig(textScale = 0.20f).sanitized().textScale, 0.0001f)
        // START alignment snaps to edgeMarginPx
        assertEquals(
            17 to 84,
            TelemetryOverlayService.resolveOverlayPosition(
                screenW = 1080,
                screenH = 2340,
                viewW = 600,
                viewH = 48,
                statusBarTopPx = 76,
                edgeMarginPx = 17,
                statusBarGapPx = 8,
                baseX = 55,
                baseY = 80,
                shiftX = 0,
                shiftY = 0,
                horizontalAlignment = OverlayHorizontalAlignment.START,
                verticalAnchor = OverlayVerticalAnchor.BELOW_STATUS_BAR,
            ),
        )
    }

    @Test
    fun singleLineBarAutoFitsOverflowingMetricsWithoutClipping() {
        val view = FloatingOverlayView(app, { _, _ -> }, { _, _ -> }, {})
        val allMetrics = OverlayMetric.entries.toSet()
        val cfg = OverlayConfig(
            overlayEnabled = true,
            layoutStyle = OverlayLayoutStyle.SINGLE_LINE_BAR,
            enabledOverlayMetrics = allMetrics,
            textScale = 1.2f,
        )
        val snap = OverlayMetricsFormatter.samplePreviewSnapshot()
        val chips = OverlayMetricsFormatter.formatChips(snap, allMetrics, snap.clusterPower)

        // First measure unconstrained to know its natural full width.
        view.bindWindowAccessors(
            windowX = { 0 },
            windowY = { 0 },
            maxBounds = { 4000 to 2000 },
            maxWidth = { 4000 },
        )
        view.render(chips, cfg)
        val unconstrainedW = view.preferredWindowWidth

        // Now force a narrower screen cap and verify Cryo-style auto-fit compacts padding & scale to fit.
        val tightMaxW = (unconstrainedW * 0.78f).toInt().coerceAtLeast(100)
        view.bindWindowAccessors(
            windowX = { 0 },
            windowY = { 0 },
            maxBounds = { tightMaxW to 2000 },
            maxWidth = { tightMaxW },
        )
        view.resetWidthHighWater()
        view.render(chips, cfg.copy(textScale = 1.21f))
        assertTrue(
            "Expected auto-fitted width <= $tightMaxW, got ${view.preferredWindowWidth}",
            view.preferredWindowWidth <= tightMaxW,
        )
    }

    // -------------------------------------------------------------------------
    // 8. Screen-off pause logic & Android 16 FGS immediate-promotion safety
    // -------------------------------------------------------------------------

    class RecordingOverlayService : TelemetryOverlayService() {
        var foregroundPromotions = 0
        override fun enterForeground(id: Int, notification: Notification) {
            foregroundPromotions++
            super.enterForeground(id, notification)
        }
    }

    @Test
    fun shouldPollTelemetryRespectsScreenOffAndLockscreenHardPause() {
        assertTrue(shouldPollTelemetry(isInteractive = true, isDeviceLocked = false, pauseWhenScreenOff = true))
        assertFalse(shouldPollTelemetry(isInteractive = false, isDeviceLocked = false, pauseWhenScreenOff = true))
        assertFalse(shouldPollTelemetry(isInteractive = true, isDeviceLocked = true, pauseWhenScreenOff = true))
        assertTrue(shouldPollTelemetry(isInteractive = false, isDeviceLocked = true, pauseWhenScreenOff = false))
    }

    @Test
    fun disabledServiceStillPromotesForegroundImmediatelyBeforeStoppingCleanly() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val controller = Robolectric.buildService(RecordingOverlayService::class.java).create()
        val service = controller.get()
        try {
            assertTrue("onCreate must call startForeground immediately", service.foregroundPromotions >= 1)
            val result = service.onStartCommand(
                Intent(app, RecordingOverlayService::class.java).setAction(TelemetryOverlayService.ACTION_SYNC),
                0,
                1,
            )
            assertEquals(Service.START_NOT_STICKY, result)
            assertTrue("onStartCommand must promote foreground before guards", service.foregroundPromotions >= 2)
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertFalse(SharedPowerTelemetry.isServiceActive.value)
        } finally {
            controller.destroy()
        }
    }
}
