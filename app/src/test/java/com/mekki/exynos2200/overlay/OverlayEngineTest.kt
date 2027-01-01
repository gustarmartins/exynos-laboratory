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
        assertEquals("CPU", byMetric[OverlayMetric.TEMP_CPU]?.label)
        assertEquals("44°", byMetric[OverlayMetric.TEMP_CPU]?.value)
        assertEquals("GPU", byMetric[OverlayMetric.TEMP_GPU]?.label)
        assertEquals("40°", byMetric[OverlayMetric.TEMP_GPU]?.value)
        assertEquals("C44° G40°", byMetric[OverlayMetric.TEMPS_CPU_GPU]?.value)
        assertEquals("BAT", byMetric[OverlayMetric.TEMP_BATTERY]?.label)
        assertEquals("34.2°", byMetric[OverlayMetric.TEMP_BATTERY]?.value)
        assertEquals("SKIN", byMetric[OverlayMetric.TEMP_SKIN]?.label)
        assertEquals("35.4°", byMetric[OverlayMetric.TEMP_SKIN]?.value)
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
    fun shortCriticalTextRespectsChipModesOneUi62dpWidthAndCyclesCleanly() {
        val preview = OverlayMetricsFormatter.samplePreviewSnapshot()
        val compactCfg = OverlayConfig(
            notificationStyle = OverlayNotificationStyle.LIVE_CHIP_PROMOTED,
            liveChipSize = LiveChipSize.COMPACT,
        )
        val compactPages = OverlayMetricsFormatter.formatChipPages(preview, compactCfg, preview.clusterPower)
        assertEquals(1, compactPages.size)
        val normalShort = OverlayMetricsFormatter.formatShortCriticalText(preview, compactCfg, preview.clusterPower)
        assertTrue("Expected <= 14 chars, got '$normalShort'", normalShort.length <= 14)
        assertEquals("-4.2W·44°", normalShort)
        assertTrue(
            "Compact pill should fit One UI 62dp width, was ${OverlayMetricsFormatter.estimateChipTextWidthDp(normalShort)}",
            OverlayMetricsFormatter.estimateChipTextWidthDp(normalShort) <= 65f,
        )

        // Exact FE repro case: Battery W + CPU load % in EXTENDED_MARQUEE must NEVER clip as "-6.3W · CP"
        val feReproSnap = preview.copy(
            battery = preview.battery?.copy(powerUw = -6_300_000L),
            cpuTotalBusyPercent = 68f,
        )
        val feMarqueeCfg = compactCfg.copy(
            liveChipSize = LiveChipSize.EXTENDED_MARQUEE,
            enabledChipMetrics = setOf(OverlayMetric.BATTERY_POWER, OverlayMetric.CPU_USAGE),
        )
        val fePages = OverlayMetricsFormatter.formatChipPages(feReproSnap, feMarqueeCfg, feReproSnap.clusterPower)
        assertEquals(listOf("-6.3W", "CPU 68%"), fePages)
        assertEquals("-6.3W", OverlayMetricsFormatter.formatShortCriticalText(feReproSnap, feMarqueeCfg, feReproSnap.clusterPower, pageIndex = 0))
        assertEquals("CPU 68%", OverlayMetricsFormatter.formatShortCriticalText(feReproSnap, feMarqueeCfg, feReproSnap.clusterPower, pageIndex = 1))
        assertEquals("-6.3W", OverlayMetricsFormatter.formatShortCriticalText(feReproSnap, feMarqueeCfg, feReproSnap.clusterPower, pageIndex = 2))
        assertEquals("-6.3W ▸ CPU 68%", OverlayMetricsFormatter.formatChipPreviewSummary(feReproSnap, feMarqueeCfg, feReproSnap.clusterPower))

        // STANDARD packs short metrics tightly per 62dp page and upgrades solo pages to labeled tokens
        val standardCfg = compactCfg.copy(
            liveChipSize = LiveChipSize.STANDARD,
            enabledChipMetrics = setOf(
                OverlayMetric.BATTERY_POWER,
                OverlayMetric.SOC_TOTAL_POWER,
                OverlayMetric.TEMPS_CPU_GPU,
            ),
        )
        val standardPages = OverlayMetricsFormatter.formatChipPages(preview, standardCfg, preview.clusterPower)
        assertEquals(listOf("-4.2W", "2.3W·44°"), standardPages)
        for (page in standardPages) {
            assertTrue(
                "Standard page '$page' exceeds One UI 62dp budget",
                OverlayMetricsFormatter.estimateChipTextWidthDp(page) <= OverlayMetricsFormatter.ONE_UI_CHIP_MAX_WIDTH_DP + 2.5f,
            )
        }

        // EXTENDED_MARQUEE rotates cleanly across ALL selected metrics without cutting any metric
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
        val marqueePages = OverlayMetricsFormatter.formatChipPages(preview, marqueeCfg, preview.clusterPower)
        assertEquals(6, marqueePages.size)
        assertEquals("-4.2W", marqueePages[0])
        assertEquals("L0.5W", marqueePages[1])
        assertEquals("M~0.7W", marqueePages[2])
        assertEquals("P~0.4W", marqueePages[3])
        assertEquals("1.5/2.1/2.5", marqueePages[4])
        assertEquals("C44° G40°", marqueePages[5])
        // Every single metric in OverlayMetric.entries fits within the calibrated 62dp chip budget
        val allMetricsCfg = compactCfg.copy(
            liveChipSize = LiveChipSize.EXTENDED_MARQUEE,
            enabledChipMetrics = OverlayMetric.entries.toSet(),
        )
        val allPages = OverlayMetricsFormatter.formatChipPages(preview, allMetricsCfg, preview.clusterPower)
        assertEquals(OverlayMetric.entries.size, allPages.size)
        for (page in allPages) {
            assertTrue(
                "Page '$page' too wide (${OverlayMetricsFormatter.estimateChipTextWidthDp(page)}dp) for 62dp One UI pill",
                OverlayMetricsFormatter.estimateChipTextWidthDp(page) <= 65.0f,
            )
        }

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

    @Test
    fun granularThermalTogglesSplitLegacyPreferencesWithoutDataLoss() {
        val legacy = setOf(
            OverlayMetric.CLUSTER_LITTLE_POWER,
            OverlayMetric.TEMPS_CPU_GPU,
            OverlayMetric.TEMP_BATTERY_SKIN,
        )
        assertTrue(OverlayConfig.isMetricSelectedInUi(legacy, OverlayMetric.TEMP_CPU))
        assertTrue(OverlayConfig.isMetricSelectedInUi(legacy, OverlayMetric.TEMP_GPU))
        assertTrue(OverlayConfig.isMetricSelectedInUi(legacy, OverlayMetric.TEMP_BATTERY))
        assertTrue(OverlayConfig.isMetricSelectedInUi(legacy, OverlayMetric.TEMP_SKIN))
        assertEquals(5, OverlayConfig.uiSelectedMetricCount(legacy))

        // Removing GPU °C splits TEMPS_CPU_GPU into TEMP_CPU only
        val noGpu = OverlayConfig.toggleMetricInUi(legacy, OverlayMetric.TEMP_GPU)
        assertFalse(OverlayMetric.TEMPS_CPU_GPU in noGpu)
        assertTrue(OverlayMetric.TEMP_CPU in noGpu)
        assertFalse(OverlayMetric.TEMP_GPU in noGpu)
        assertTrue(OverlayConfig.isMetricSelectedInUi(noGpu, OverlayMetric.TEMP_CPU))
        assertFalse(OverlayConfig.isMetricSelectedInUi(noGpu, OverlayMetric.TEMP_GPU))
        assertEquals(4, OverlayConfig.uiSelectedMetricCount(noGpu))

        // Removing Skin °C splits TEMP_BATTERY_SKIN into TEMP_BATTERY only
        val noSkin = OverlayConfig.toggleMetricInUi(noGpu, OverlayMetric.TEMP_SKIN)
        assertFalse(OverlayMetric.TEMP_BATTERY_SKIN in noSkin)
        assertTrue(OverlayMetric.TEMP_BATTERY in noSkin)
        assertFalse(OverlayMetric.TEMP_SKIN in noSkin)
        assertEquals(3, OverlayConfig.uiSelectedMetricCount(noSkin))
        assertEquals(
            setOf(PowerProbeSection.PMIC, PowerProbeSection.THERMALS, PowerProbeSection.BATTERY),
            OverlayConfig.sectionsForMetrics(noSkin),
        )
    }

    @Test
    fun compactLabelStylesDropRedundantPrefixesAndShrinkOverlayWidth() {
        val base = OverlayMetricsFormatter.samplePreviewSnapshot()
        val snap = base.copy(
            clusterClocksKhz = mapOf(
                "policy0" to 1_200_000,
                "policy4" to 2_000_000,
                "policy7" to 1_400_000,
            ),
            thermalZones = listOf(
                ThermalZoneReading(ThermalZoneKind.CPU, "BIG", 68_000),
                ThermalZoneReading(ThermalZoneKind.GPU, "G3D", 58_000),
                ThermalZoneReading(ThermalZoneKind.BATTERY, "battery", 42_100),
            ),
        )

        // Legacy combined metrics in SHORT/MINIMAL drop redundant TEMP and BAT° labels
        val legacyShort = OverlayMetricsFormatter.formatChips(
            snap,
            setOf(OverlayMetric.TEMPS_CPU_GPU, OverlayMetric.TEMP_BATTERY_SKIN),
            snap.clusterPower,
            OverlayLabelStyle.SHORT,
        ).associateBy { it.metric }
        assertEquals("", legacyShort[OverlayMetric.TEMPS_CPU_GPU]?.label)
        assertEquals("C68° G58°", legacyShort[OverlayMetric.TEMPS_CPU_GPU]?.value)
        assertEquals("", legacyShort[OverlayMetric.TEMP_BATTERY_SKIN]?.label)
        assertEquals("B42.1°", legacyShort[OverlayMetric.TEMP_BATTERY_SKIN]?.value)

        // Individual metrics (GPU °C removed) in SHORT & MINIMAL use L/M/P/C/B and trim extras
        val ownerMetrics = setOf(
            OverlayMetric.CLUSTER_LITTLE_POWER,
            OverlayMetric.CLUSTER_MID_POWER,
            OverlayMetric.CLUSTER_PRIME_POWER,
            OverlayMetric.CPU_FREQS,
            OverlayMetric.TEMP_CPU,
            OverlayMetric.TEMP_BATTERY,
        )
        val shortChips = OverlayMetricsFormatter.formatChips(
            snap,
            ownerMetrics,
            snap.clusterPower,
            OverlayLabelStyle.SHORT,
        ).associateBy { it.metric }
        assertEquals("L", shortChips[OverlayMetric.CLUSTER_LITTLE_POWER]?.label)
        assertEquals("0.48W", shortChips[OverlayMetric.CLUSTER_LITTLE_POWER]?.value)
        assertEquals("M", shortChips[OverlayMetric.CLUSTER_MID_POWER]?.label)
        assertEquals("~0.69W", shortChips[OverlayMetric.CLUSTER_MID_POWER]?.value)
        assertEquals("P", shortChips[OverlayMetric.CLUSTER_PRIME_POWER]?.label)
        assertEquals("~0.43W", shortChips[OverlayMetric.CLUSTER_PRIME_POWER]?.value)
        assertEquals("", shortChips[OverlayMetric.CPU_FREQS]?.label)
        assertEquals("1.2/2.0/1.4G", shortChips[OverlayMetric.CPU_FREQS]?.value)
        assertEquals("C", shortChips[OverlayMetric.TEMP_CPU]?.label)
        assertEquals("68°", shortChips[OverlayMetric.TEMP_CPU]?.value)
        assertEquals("B", shortChips[OverlayMetric.TEMP_BATTERY]?.label)
        assertEquals("42.1°", shortChips[OverlayMetric.TEMP_BATTERY]?.value)

        val minimalChips = OverlayMetricsFormatter.formatChips(
            snap,
            ownerMetrics,
            snap.clusterPower,
            OverlayLabelStyle.MINIMAL,
        ).associateBy { it.metric }
        assertEquals("0.5W", minimalChips[OverlayMetric.CLUSTER_LITTLE_POWER]?.value)
        assertEquals("~0.7W", minimalChips[OverlayMetric.CLUSTER_MID_POWER]?.value)
        assertEquals("~0.4W", minimalChips[OverlayMetric.CLUSTER_PRIME_POWER]?.value)
        assertEquals("", minimalChips[OverlayMetric.CPU_FREQS]?.label)
        assertEquals("1.2/2/1.4G", minimalChips[OverlayMetric.CPU_FREQS]?.value)
        assertEquals("42°", minimalChips[OverlayMetric.TEMP_BATTERY]?.value)

        // FloatingOverlayView width shrinks significantly: MINIMAL < SHORT < FULL
        val view = FloatingOverlayView(app, { _, _ -> }, { _, _ -> }, {})
        view.bindWindowAccessors(
            windowX = { 0 },
            windowY = { 0 },
            maxBounds = { 4000 to 2000 },
            maxWidth = { 4000 },
        )
        val fullCfg = OverlayConfig(
            overlayEnabled = true,
            layoutStyle = OverlayLayoutStyle.COMPACT_PILL,
            labelStyle = OverlayLabelStyle.FULL,
            enabledOverlayMetrics = setOf(
                OverlayMetric.CLUSTER_LITTLE_POWER,
                OverlayMetric.CLUSTER_MID_POWER,
                OverlayMetric.CLUSTER_PRIME_POWER,
                OverlayMetric.CPU_FREQS,
                OverlayMetric.TEMPS_CPU_GPU,
                OverlayMetric.TEMP_BATTERY_SKIN,
            ),
        )
        val fullChips = OverlayMetricsFormatter.formatChips(snap, fullCfg.enabledOverlayMetrics, snap.clusterPower, OverlayLabelStyle.FULL)
        view.render(fullChips, fullCfg)
        val fullW = view.preferredWindowWidth

        val shortCfg = fullCfg.copy(labelStyle = OverlayLabelStyle.SHORT, enabledOverlayMetrics = ownerMetrics)
        view.render(shortChips.values.toList(), shortCfg)
        val shortW = view.preferredWindowWidth

        val minimalCfg = fullCfg.copy(labelStyle = OverlayLabelStyle.MINIMAL, enabledOverlayMetrics = ownerMetrics)
        view.render(minimalChips.values.toList(), minimalCfg)
        val minimalW = view.preferredWindowWidth

        assertTrue("Expected SHORT ($shortW) narrower than FULL ($fullW)", shortW < fullW)
        assertTrue("Expected MINIMAL ($minimalW) narrower than SHORT ($shortW)", minimalW < shortW)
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

    @Test
    fun liveChipTickerCyclesPagesAcrossIntervalsEvenWhenTelemetryIsSteady() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(NotificationManager::class.java)
        val shadowNm = shadowOf(nm)
        val snap = OverlayMetricsFormatter.samplePreviewSnapshot().copy(
            battery = OverlayMetricsFormatter.samplePreviewSnapshot().battery?.copy(powerUw = -6_300_000L),
            cpuTotalBusyPercent = 68f,
        )
        val gate = NotificationThrottleGate()
        val marqueeCfg = OverlayConfig(
            overlayEnabled = false,
            notificationStyle = OverlayNotificationStyle.LIVE_CHIP_PROMOTED,
            liveChipSize = LiveChipSize.EXTENDED_MARQUEE,
            enabledChipMetrics = setOf(OverlayMetric.BATTERY_POWER, OverlayMetric.CPU_USAGE),
            notificationMinIntervalMs = 2_000,
        )

        // First post shows page 0 ("-6.3W") and advances nextChipPageIndex to 1
        assertTrue(
            OverlayNotificationBuilder.notifyIfChanged(
                context = app,
                gate = gate,
                snapshot = snap,
                config = marqueeCfg,
                nowMs = 1_000L,
            ),
        )
        assertEquals(
            "-6.3W",
            shadowNm.getNotification(OverlayNotificationBuilder.NOTIFICATION_ID)
                ?.extras
                ?.getString("android.shortCriticalText"),
        )
        assertEquals(0, gate.currentDisplayChipPageIndex)
        assertEquals(1, gate.nextChipPageIndex)

        // Within minIntervalMs -> throttled, does NOT skip page 1
        assertFalse(
            OverlayNotificationBuilder.notifyIfChanged(
                context = app,
                gate = gate,
                snapshot = snap,
                config = marqueeCfg,
                nowMs = 2_000L,
            ),
        )
        assertEquals(1, gate.nextChipPageIndex)

        // After minIntervalMs -> advances to page 1 ("CPU 68%") even with identical snapshot!
        assertTrue(
            OverlayNotificationBuilder.notifyIfChanged(
                context = app,
                gate = gate,
                snapshot = snap,
                config = marqueeCfg,
                nowMs = 3_000L,
            ),
        )
        assertEquals(
            "CPU 68%",
            shadowNm.getNotification(OverlayNotificationBuilder.NOTIFICATION_ID)
                ?.extras
                ?.getString("android.shortCriticalText"),
        )
        assertEquals(1, gate.currentDisplayChipPageIndex)
        assertEquals(2, gate.nextChipPageIndex)

        // Next interval wraps back to page 0 ("-6.3W") with fresh live values
        val updatedSnap = snap.copy(
            battery = snap.battery?.copy(powerUw = -4_900_000L),
        )
        assertTrue(
            OverlayNotificationBuilder.notifyIfChanged(
                context = app,
                gate = gate,
                snapshot = updatedSnap,
                config = marqueeCfg,
                nowMs = 5_000L,
            ),
        )
        assertEquals(
            "-4.9W",
            shadowNm.getNotification(OverlayNotificationBuilder.NOTIFICATION_ID)
                ?.extras
                ?.getString("android.shortCriticalText"),
        )
        assertEquals(2, gate.currentDisplayChipPageIndex)
        assertEquals(3, gate.nextChipPageIndex)

        // Paused posts "Paused" and does NOT advance chip page index
        val pageBeforePause = gate.nextChipPageIndex
        assertTrue(
            OverlayNotificationBuilder.notifyIfChanged(
                context = app,
                gate = gate,
                snapshot = updatedSnap,
                config = marqueeCfg,
                paused = true,
                nowMs = 5_500L,
                force = true,
            ),
        )
        assertEquals(
            "Paused",
            shadowNm.getNotification(OverlayNotificationBuilder.NOTIFICATION_ID)
                ?.extras
                ?.getString("android.shortCriticalText"),
        )
        assertEquals(pageBeforePause, gate.nextChipPageIndex)

        // Config change resetChipPage() restarts cleanly at page 0
        gate.resetChipPage()
        assertEquals(0, gate.nextChipPageIndex)
        assertEquals(0, gate.currentDisplayChipPageIndex)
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
                labelStyle = OverlayLabelStyle.SHORT,
                enabledOverlayMetrics = emptySet(), // explicit empty set must persist!
                enabledNotificationMetrics = setOf(OverlayMetric.BATTERY_POWER, OverlayMetric.TEMP_CPU, OverlayMetric.CPU_USAGE),
                enabledChipMetrics = setOf(OverlayMetric.BATTERY_POWER, OverlayMetric.CLUSTER_MID_POWER, OverlayMetric.TEMP_BATTERY),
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
    fun halSkinParserAndInjectorReadsSamsungThermalServiceCleanly() {
        val feDumpsys = """
            IsStatusOverride: false
            Thermal Status: 2
            Current temperatures from HAL:
            	Temperature{mValue=48.9, mType=0, mName=AP, mStatus=0}
            	Temperature{mValue=39.2, mType=2, mName=BAT, mStatus=0}
            	Temperature{mValue=50.2, mType=5, mName=PA, mStatus=0}
            	Temperature{mValue=40.4, mType=3, mName=SKIN, mStatus=2}
            	Temperature{mValue=33.2, mType=4, mName=USB, mStatus=0}
            Current cooling devices from HAL:
            Temperature static thresholds from HAL:
            	Temperature{mValue=99.0, mType=3, mName=SKIN_FAKE, mStatus=6}
        """.trimIndent()

        val parsed = TelemetryOverlayService.parseHalSkinTemperature(feDumpsys)
        assertEquals(ThermalZoneReading(ThermalZoneKind.SKIN, "SKIN", 40_400), parsed)

        // Injects when sysfs had no SKIN zone and reading is fresh
        val noSkinSnap = OverlayMetricsFormatter.samplePreviewSnapshot().copy(
            thermalZones = listOf(ThermalZoneReading(ThermalZoneKind.CPU, "BIG", 60_000)),
        )
        val injected = TelemetryOverlayService.injectHalSkinIfMissing(
            snapshot = noSkinSnap,
            halSkin = parsed,
            updatedMs = 10_000L,
            nowMs = 14_000L,
        )
        assertEquals(40.4f, injected.skinTempC!!, 0.01f)

        // Skips stale readings older than HAL_SKIN_STALE_MS
        val stale = TelemetryOverlayService.injectHalSkinIfMissing(
            snapshot = noSkinSnap,
            halSkin = parsed,
            updatedMs = 10_000L,
            nowMs = 35_000L,
        )
        assertEquals(null, stale.skinTempC)

        // Fresh HAL SKIN prefers calibrated HAL reading over noisier sysfs board proxy (e.g. S23U xo-therm)
        val s23uSysfsSnap = OverlayMetricsFormatter.samplePreviewSnapshot().copy(
            thermalZones = listOf(
                ThermalZoneReading(ThermalZoneKind.CPU, "cpu-1-5", 39_400),
                ThermalZoneReading(ThermalZoneKind.SKIN, "xo-therm", 34_636),
            ),
        )
        val s23uHal = ThermalZoneReading(ThermalZoneKind.SKIN, "SKIN", 33_000)
        val upgraded = TelemetryOverlayService.injectHalSkinIfMissing(
            snapshot = s23uSysfsSnap,
            halSkin = s23uHal,
            updatedMs = 10_000L,
            nowMs = 12_000L,
        )
        assertEquals(33.0f, upgraded.skinTempC!!, 0.01f)
        assertEquals(39.4f, upgraded.maxCpuTempC!!, 0.01f)

        // When HAL is stale/unavailable, sysfs fallback (xo-therm) is preserved cleanly
        val fallback = TelemetryOverlayService.injectHalSkinIfMissing(
            snapshot = s23uSysfsSnap,
            halSkin = s23uHal,
            updatedMs = 10_000L,
            nowMs = 35_000L,
        )
        assertEquals(34.636f, fallback.skinTempC!!, 0.01f)

        // Pixel multi-sensor HAL: primary VIRTUAL-SKIN beats VIRTUAL-SKIN-HINT & disp_therm
        val pixelDumpsys = """
            Current temperatures from HAL:
            	Temperature{mValue=38.0, mType=3, mName=disp_therm, mStatus=0}
            	Temperature{mValue=39.1, mType=3, mName=VIRTUAL-SKIN-HINT, mStatus=1}
            	Temperature{mValue=36.2, mType=3, mName=VIRTUAL-SKIN, mStatus=1}
            	Temperature{mValue=0.0, mType=3, mName=SUB_SKIN, mStatus=0}
            Current cooling devices from HAL:
        """.trimIndent()
        assertEquals(
            ThermalZoneReading(ThermalZoneKind.SKIN, "VIRTUAL-SKIN", 36_200),
            TelemetryOverlayService.parseHalSkinTemperature(pixelDumpsys),
        )

        // Xiaomi / Poco multi-sensor HAL: picks max among shell_* zones
        val xiaomiDumpsys = """
            Current temperatures from HAL:
            	Temperature{mValue=35.1, mType=3, mName=shell_front, mStatus=0}
            	Temperature{mValue=36.4, mType=3, mName=shell_back, mStatus=1}
            	Temperature{mValue=35.8, mType=3, mName=shell_frame, mStatus=0}
            	Temperature{mValue=39.5, mType=3, mName=xo-therm, mStatus=0}
            Current cooling devices from HAL:
        """.trimIndent()
        assertEquals(
            ThermalZoneReading(ThermalZoneKind.SKIN, "shell_back", 36_400),
            TelemetryOverlayService.parseHalSkinTemperature(xiaomiDumpsys),
        )

        // Falls back to Cached temperatures when Current temperatures from HAL is empty
        val cachedOnlyDumpsys = """
            Cached temperatures:
            	Temperature{mValue=37.5, mType=3, mName=skin-therm, mStatus=1}
            HAL Ready: false
        """.trimIndent()
        assertEquals(
            ThermalZoneReading(ThermalZoneKind.SKIN, "skin-therm", 37_500),
            TelemetryOverlayService.parseHalSkinTemperature(cachedOnlyDumpsys),
        )

        // Opt-in gating: only queries HAL when TEMP_SKIN or TEMP_BATTERY_SKIN is active
        assertFalse(
            OverlayConfig(
                overlayEnabled = true,
                enabledOverlayMetrics = setOf(OverlayMetric.TEMP_CPU, OverlayMetric.TEMP_BATTERY),
            ).needsSkinThermalHal,
        )
        assertTrue(
            OverlayConfig(
                overlayEnabled = true,
                enabledOverlayMetrics = setOf(OverlayMetric.TEMP_SKIN),
            ).needsSkinThermalHal,
        )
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
