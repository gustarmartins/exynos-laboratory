package com.mekki.exynos2200.overlay

import com.mekki.exynos2200.perf.BatteryPowerKind
import com.mekki.exynos2200.perf.BatteryPowerSample
import com.mekki.exynos2200.perf.BatteryPowerTone
import com.mekki.exynos2200.perf.ClusterPowerReading
import com.mekki.exynos2200.perf.PowerMeasureKind
import com.mekki.exynos2200.perf.PowerTelemetrySnapshot
import com.mekki.exynos2200.perf.SocPowerRails
import com.mekki.exynos2200.perf.ThermalZoneKind
import com.mekki.exynos2200.perf.ThermalZoneReading
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object OverlayMetricsFormatter {
    const val MAX_SHORT_CRITICAL_CHARS = 14

    data class MetricChip(
        val metric: OverlayMetric,
        val label: String,
        val value: String,
        val tone: BatteryPowerTone,
    )

    fun samplePreviewSnapshot(): PowerTelemetrySnapshot = PowerTelemetrySnapshot(
        bootId = "00000000-0000-4000-8000-000000002200",
        mode = "preview",
        elapsedUs = 420L,
        battery = BatteryPowerSample(
            isSamsung = true,
            level = 84,
            tempDeciC = 342,
            status = "Discharging",
            speed = "Disch",
            powerKind = BatteryPowerKind.LIVE,
            voltageUv = 4_060_000L,
            currentUa = -1_035_000L,
            powerUw = -4_202_100L,
            siopLevel = 100,
        ),
        rails = SocPowerRails(
            littleUw = 480_000L,
            midPrimeUw = 1_120_000L,
            gpuUw = 310_000L,
            memUw = 290_000L,
            mifSramUw = 140_000L,
            socUw = 2_340_000L,
            midPrimeVoltageUv = 780_000L,
        ),
        clusterPower = mapOf(
            "policy0" to ClusterPowerReading(480_000L, PowerMeasureKind.HARDWARE),
            "policy4" to ClusterPowerReading(690_000L, PowerMeasureKind.SHARED_RAIL_ESTIMATE, 1_120_000L),
            "policy7" to ClusterPowerReading(430_000L, PowerMeasureKind.SHARED_RAIL_ESTIMATE, 1_120_000L),
        ),
        gpuPower = ClusterPowerReading(310_000L, PowerMeasureKind.HARDWARE),
        clusterClocksKhz = mapOf(
            "policy0" to 1_536_000,
            "policy4" to 2_112_000,
            "policy7" to 2_496_000,
        ),
        gpuClockMhz = 555,
        gpuBusyPercent = 28,
        thermalZones = listOf(
            ThermalZoneReading(ThermalZoneKind.CPU, "BIG", 44_200),
            ThermalZoneReading(ThermalZoneKind.CPU, "MID", 41_800),
            ThermalZoneReading(ThermalZoneKind.GPU, "G3D", 39_500),
            ThermalZoneReading(ThermalZoneKind.BATTERY, "battery", 34_200),
            ThermalZoneReading(ThermalZoneKind.SKIN, "skin", 35_400),
        ),
        cpuTotalBusyPercent = 24.5f,
        coreBusyPercent = mapOf(
            0 to 18f,
            1 to 14f,
            2 to 12f,
            3 to 15f,
            4 to 34f,
            5 to 31f,
            6 to 28f,
            7 to 44f,
        ),
    )

    fun formatChips(
        snapshot: PowerTelemetrySnapshot,
        metrics: Set<OverlayMetric>,
        clusterAttribution: Map<String, ClusterPowerReading> = emptyMap(),
    ): List<MetricChip> {
        if (metrics.isEmpty()) return emptyList()
        val chips = ArrayList<MetricChip>(metrics.size)
        for (metric in OverlayMetric.entries) {
            if (metric !in metrics) continue
            chips.add(formatSingleChip(snapshot, metric, clusterAttribution))
        }
        return chips
    }

    fun formatNotificationTitle(
        snapshot: PowerTelemetrySnapshot,
        config: OverlayConfig,
        clusterAttribution: Map<String, ClusterPowerReading> = emptyMap(),
    ): String {
        val chips = formatChips(snapshot, config.enabledNotificationMetrics, clusterAttribution)
            .filter { it.value != "--" }
        if (chips.isEmpty()) return "Exynos Telemetry"
        return chips.take(3).joinToString(" · ") { chip ->
            when (chip.metric) {
                OverlayMetric.BATTERY_POWER -> chip.value
                OverlayMetric.TEMPS_CPU_GPU,
                OverlayMetric.TEMP_BATTERY_SKIN,
                -> chip.value
                else -> "${chip.label} ${chip.value}"
            }
        }
    }

    fun formatNotificationBody(
        snapshot: PowerTelemetrySnapshot,
        config: OverlayConfig,
        clusterAttribution: Map<String, ClusterPowerReading> = emptyMap(),
    ): String {
        val chips = formatChips(snapshot, config.enabledNotificationMetrics, clusterAttribution)
        if (chips.isEmpty()) return "Waiting for telemetry"
        val valid = chips.filter { it.value != "--" }.ifEmpty { chips }
        return valid.joinToString(" · ") { chip ->
            when (chip.metric) {
                OverlayMetric.TEMP_BATTERY_SKIN -> chip.value
                else -> "${chip.label} ${chip.value}"
            }
        }
    }

    /**
     * Produces a customizable status-bar / Android 16 Live Updates chip string respecting
     * [OverlayConfig.enabledChipMetrics] and [OverlayConfig.liveChipSize] (supports compact
     * non-scrolling pills up to 14 chars as well as extended multi-metric marquee tickers on
     * One UI 8+ status-bar chips up to 48 chars).
     */
    fun formatShortCriticalText(
        snapshot: PowerTelemetrySnapshot,
        config: OverlayConfig,
        clusterAttribution: Map<String, ClusterPowerReading> = emptyMap(),
    ): String {
        val maxChars = config.liveChipSize.maxChars.coerceAtLeast(MAX_SHORT_CRITICAL_CHARS)
        val compact = config.liveChipSize == LiveChipSize.COMPACT
        val chosen = config.enabledChipMetrics.ifEmpty { config.enabledNotificationMetrics }

        val tokens = ArrayList<String>(chosen.size)
        for (metric in OverlayMetric.entries) {
            if (metric !in chosen) continue
            formatShortMetricToken(snapshot, metric, clusterAttribution, compact)?.let(tokens::add)
        }

        if (tokens.isEmpty()) {
            val fallback = snapshot.battery?.formattedPower()
                ?: snapshot.rails?.socUw?.let { formatShortWatts(it) }
                ?: maxOfNullable(snapshot.maxCpuTempC, snapshot.maxGpuTempC)?.let { "${it.roundToInt()}°C" }
                ?: "Exynos"
            return fallback.take(maxChars)
        }

        val sep = if (compact) " · " else " · "
        val joined = StringBuilder(maxChars)
        for (token in tokens) {
            if (joined.isEmpty()) {
                if (token.length <= maxChars) {
                    joined.append(token)
                } else {
                    joined.append(token.take(maxChars))
                    break
                }
            } else {
                val withSpaced = joined.length + sep.length + token.length
                if (withSpaced <= maxChars) {
                    joined.append(sep).append(token)
                } else if (compact && joined.length + 1 + token.length <= maxChars) {
                    joined.append('·').append(token)
                } else {
                    // Stop cleanly on metric boundary instead of cutting a metric mid-token.
                    break
                }
            }
        }
        return joined.toString().ifEmpty { "Exynos" }
    }

    private fun formatShortMetricToken(
        snapshot: PowerTelemetrySnapshot,
        metric: OverlayMetric,
        clusterAttribution: Map<String, ClusterPowerReading>,
        compact: Boolean,
    ): String? = when (metric) {
        OverlayMetric.BATTERY_POWER -> snapshot.battery?.formattedPower()
        OverlayMetric.BATTERY_DETAILS -> {
            val batt = snapshot.battery
            val lvl = batt?.level?.let { "$it%" }
            if (compact) {
                lvl ?: batt?.formattedVoltage()
            } else {
                listOfNotNull(lvl, batt?.formattedVoltage(), batt?.formattedCurrent())
                    .take(2)
                    .joinToString(" ")
                    .ifEmpty { null }
            }
        }

        OverlayMetric.SOC_TOTAL_POWER -> snapshot.rails?.socUw?.let {
            if (compact) formatShortWatts(it) else "SoC ${formatShortWatts(it)}"
        }

        OverlayMetric.CLUSTER_LITTLE_POWER -> {
            val r = clusterAttribution["policy0"]
                ?: snapshot.clusterPower["policy0"]
                ?: snapshot.rails?.littleUw?.let { ClusterPowerReading(it, PowerMeasureKind.HARDWARE) }
            r?.let { "L${formatShortWatts(it.microWatts)}" }
        }

        OverlayMetric.CLUSTER_MID_POWER -> {
            val r = clusterAttribution["policy4"] ?: snapshot.clusterPower["policy4"]
            r?.let {
                val p = if (it.kind == PowerMeasureKind.SHARED_RAIL_ESTIMATE) "~" else ""
                "M$p${formatShortWatts(it.microWatts)}"
            }
        }

        OverlayMetric.CLUSTER_PRIME_POWER -> {
            val r = clusterAttribution["policy7"] ?: snapshot.clusterPower["policy7"]
            r?.let {
                val p = if (it.kind == PowerMeasureKind.SHARED_RAIL_ESTIMATE) "~" else ""
                "P$p${formatShortWatts(it.microWatts)}"
            }
        }

        OverlayMetric.GPU_POWER -> {
            val uw = snapshot.gpuPower?.microWatts ?: snapshot.rails?.gpuUw
            uw?.let { "G${formatShortWatts(it)}" }
        }

        OverlayMetric.CPU_FREQS -> {
            val clocks = snapshot.clusterClocksKhz
            val ordered = listOf("policy0", "policy4", "policy7")
                .filter { it in clocks }
                .ifEmpty { clocks.keys.sorted() }
                .mapNotNull { clocks[it]?.takeIf { khz -> khz > 0 } }
            if (ordered.isEmpty()) {
                null
            } else if (compact) {
                "${formatGhzShort(ordered.max())}G"
            } else {
                ordered.joinToString("/") { formatGhzShort(it) } + "G"
            }
        }

        OverlayMetric.GPU_FREQ -> {
            val mhz = snapshot.gpuClockMhz?.takeIf { it > 0 }
            val busy = snapshot.gpuBusyPercent?.coerceIn(0, 100)
            when {
                !compact && mhz != null && busy != null -> "${mhz}M ${busy}%"
                mhz != null -> "${mhz}M"
                busy != null -> "G${busy}%"
                else -> null
            }
        }

        OverlayMetric.TEMPS_CPU_GPU -> {
            val cpu = snapshot.maxCpuTempC
            val gpu = snapshot.maxGpuTempC
            when {
                compact -> maxOfNullable(cpu, gpu)?.let { "${it.roundToInt()}°C" }
                cpu != null && gpu != null -> "C${cpu.roundToInt()}° G${gpu.roundToInt()}°"
                cpu != null -> "C${cpu.roundToInt()}°"
                gpu != null -> "G${gpu.roundToInt()}°"
                else -> null
            }
        }

        OverlayMetric.TEMP_BATTERY_SKIN -> {
            val batt = snapshot.batteryTempC ?: snapshot.battery?.tempC?.toFloat()
            val skin = snapshot.skinTempC
            when {
                compact -> (batt ?: skin)?.let { "B${it.roundToInt()}°" }
                batt != null -> "B${formatDeciTemp(batt)}°"
                skin != null -> "S${formatDeciTemp(skin)}°"
                else -> null
            }
        }

        OverlayMetric.CPU_USAGE -> snapshot.cpuTotalBusyPercent?.let {
            val pct = it.roundToInt().coerceIn(0, 100)
            if (compact) "$pct%" else "CPU $pct%"
        }
    }

    private fun formatSingleChip(
        snapshot: PowerTelemetrySnapshot,
        metric: OverlayMetric,
        clusterAttribution: Map<String, ClusterPowerReading>,
    ): MetricChip = when (metric) {
        OverlayMetric.BATTERY_POWER -> {
            val batt = snapshot.battery
            MetricChip(
                metric = metric,
                label = "BAT",
                value = batt?.formattedPower() ?: "--",
                tone = batt?.powerTone() ?: BatteryPowerTone.NORMAL,
            )
        }

        OverlayMetric.BATTERY_DETAILS -> {
            val batt = snapshot.battery
            val parts = ArrayList<String>(4)
            batt?.level?.let { parts.add("$it%") }
            batt?.formattedVoltage()?.let { parts.add(it) }
            batt?.formattedCurrent()?.let { parts.add(it) }
            batt?.formattedEta()?.let { parts.add(it) }
            MetricChip(
                metric = metric,
                label = "CELL",
                value = if (parts.isEmpty()) "--" else parts.joinToString(" "),
                tone = batt?.levelTone() ?: BatteryPowerTone.NORMAL,
            )
        }

        OverlayMetric.SOC_TOTAL_POWER -> {
            val socUw = snapshot.rails?.socUw
            MetricChip(
                metric = metric,
                label = "SoC",
                value = socUw?.let { formatCompactWatts(it) } ?: "--",
                tone = railTone(socUw, warnUw = 3_500_000L, dangerUw = 6_000_000L),
            )
        }

        OverlayMetric.CLUSTER_LITTLE_POWER -> {
            val reading = clusterAttribution["policy0"]
                ?: snapshot.clusterPower["policy0"]
                ?: snapshot.rails?.littleUw?.let { ClusterPowerReading(it, PowerMeasureKind.HARDWARE) }
            MetricChip(
                metric = metric,
                label = "LIT",
                value = reading?.let { formatClusterReading(it) } ?: "--",
                tone = railTone(reading?.microWatts, warnUw = 1_200_000L, dangerUw = 2_200_000L),
            )
        }

        OverlayMetric.CLUSTER_MID_POWER -> {
            val reading = clusterAttribution["policy4"] ?: snapshot.clusterPower["policy4"]
            MetricChip(
                metric = metric,
                label = "MID",
                value = reading?.let { formatClusterReading(it) } ?: "--",
                tone = railTone(reading?.microWatts, warnUw = 2_200_000L, dangerUw = 4_000_000L),
            )
        }

        OverlayMetric.CLUSTER_PRIME_POWER -> {
            val reading = clusterAttribution["policy7"] ?: snapshot.clusterPower["policy7"]
            MetricChip(
                metric = metric,
                label = "PRM",
                value = reading?.let { formatClusterReading(it) } ?: "--",
                tone = railTone(reading?.microWatts, warnUw = 2_000_000L, dangerUw = 3_800_000L),
            )
        }

        OverlayMetric.GPU_POWER -> {
            val reading = snapshot.gpuPower
                ?: snapshot.rails?.gpuUw?.let { ClusterPowerReading(it, PowerMeasureKind.HARDWARE) }
            MetricChip(
                metric = metric,
                label = "GPU W",
                value = reading?.let { formatClusterReading(it) } ?: "--",
                tone = railTone(reading?.microWatts, warnUw = 2_500_000L, dangerUw = 4_500_000L),
            )
        }

        OverlayMetric.CPU_FREQS -> {
            val clocks = snapshot.clusterClocksKhz
            val orderedKeys = listOf("policy0", "policy4", "policy7")
                .filter { it in clocks }
                .ifEmpty { clocks.keys.sorted() }
            val freqs = orderedKeys.mapNotNull { clocks[it]?.takeIf { khz -> khz > 0 } }
            val value = if (freqs.isEmpty()) {
                "--"
            } else {
                freqs.joinToString("/") { formatGhzShort(it) } + "G"
            }
            val peakKhz = freqs.maxOrNull() ?: 0
            val tone = when {
                peakKhz >= 2_400_000 -> BatteryPowerTone.ACCENT
                else -> BatteryPowerTone.NORMAL
            }
            MetricChip(metric = metric, label = "CPU", value = value, tone = tone)
        }

        OverlayMetric.GPU_FREQ -> {
            val mhz = snapshot.gpuClockMhz?.takeIf { it > 0 }
            val busy = snapshot.gpuBusyPercent?.coerceIn(0, 100)
            val value = when {
                mhz != null && busy != null -> "${mhz}M ${busy}%"
                mhz != null -> "${mhz}M"
                busy != null -> "${busy}%"
                else -> "--"
            }
            val tone = when {
                busy != null && busy >= 85 -> BatteryPowerTone.WARNING
                busy != null && busy >= 50 -> BatteryPowerTone.ACCENT
                else -> BatteryPowerTone.NORMAL
            }
            MetricChip(metric = metric, label = "GPU", value = value, tone = tone)
        }

        OverlayMetric.TEMPS_CPU_GPU -> {
            val cpu = snapshot.maxCpuTempC
            val gpu = snapshot.maxGpuTempC
            val value = when {
                cpu != null && gpu != null -> "C${cpu.roundToInt()}° G${gpu.roundToInt()}°"
                cpu != null -> "C${cpu.roundToInt()}°"
                gpu != null -> "G${gpu.roundToInt()}°"
                else -> "--"
            }
            val hottest = maxOfNullable(cpu, gpu)
            val tone = when {
                hottest == null -> BatteryPowerTone.NORMAL
                hottest >= 75f -> BatteryPowerTone.DANGER
                hottest >= 60f -> BatteryPowerTone.WARNING
                hottest <= 42f -> BatteryPowerTone.SUCCESS
                else -> BatteryPowerTone.NORMAL
            }
            MetricChip(metric = metric, label = "TEMP", value = value, tone = tone)
        }

        OverlayMetric.TEMP_BATTERY_SKIN -> {
            val batt = snapshot.batteryTempC ?: snapshot.battery?.tempC?.toFloat()
            val skin = snapshot.skinTempC
            val value = when {
                batt != null && skin != null -> "B${formatDeciTemp(batt)}° S${formatDeciTemp(skin)}°"
                batt != null -> "B${formatDeciTemp(batt)}°"
                skin != null -> "S${formatDeciTemp(skin)}°"
                else -> "--"
            }
            val tone = when {
                (batt != null && batt >= 43f) || (skin != null && skin >= 45f) -> BatteryPowerTone.DANGER
                (batt != null && batt >= 39f) || (skin != null && skin >= 41f) -> BatteryPowerTone.WARNING
                batt != null || skin != null -> BatteryPowerTone.SUCCESS
                else -> BatteryPowerTone.NORMAL
            }
            MetricChip(metric = metric, label = "BAT°", value = value, tone = tone)
        }

        OverlayMetric.CPU_USAGE -> {
            val busy = snapshot.cpuTotalBusyPercent?.coerceIn(0f, 100f)
            val value = busy?.let { "${it.roundToInt()}%" } ?: "--"
            val tone = when {
                busy == null -> BatteryPowerTone.NORMAL
                busy >= 85f -> BatteryPowerTone.DANGER
                busy >= 60f -> BatteryPowerTone.WARNING
                else -> BatteryPowerTone.NORMAL
            }
            MetricChip(metric = metric, label = "LOAD", value = value, tone = tone)
        }
    }

    private fun formatClusterReading(reading: ClusterPowerReading): String {
        val prefix = if (reading.kind == PowerMeasureKind.SHARED_RAIL_ESTIMATE) "~" else ""
        return prefix + formatCompactWatts(reading.microWatts)
    }

    internal fun formatCompactWatts(microWatts: Long): String {
        val w = microWatts / 1_000_000.0
        return if (abs(w) >= 10.0) {
            String.format(Locale.ROOT, "%.1fW", w)
        } else {
            String.format(Locale.ROOT, "%.2fW", w)
        }
    }

    private fun formatShortWatts(microWatts: Long): String {
        val w = microWatts / 1_000_000.0
        return String.format(Locale.ROOT, "%.1fW", w)
    }

    private fun formatGhzShort(khz: Int): String =
        String.format(Locale.ROOT, "%.1f", khz / 1_000_000.0)

    private fun formatDeciTemp(tempC: Float): String =
        String.format(Locale.ROOT, "%.1f", tempC)

    private fun railTone(microWatts: Long?, warnUw: Long, dangerUw: Long): BatteryPowerTone = when {
        microWatts == null -> BatteryPowerTone.NORMAL
        microWatts >= dangerUw -> BatteryPowerTone.DANGER
        microWatts >= warnUw -> BatteryPowerTone.WARNING
        else -> BatteryPowerTone.NORMAL
    }

    private fun maxOfNullable(a: Float?, b: Float?): Float? = when {
        a != null && b != null -> maxOf(a, b)
        a != null -> a
        else -> b
    }
}
