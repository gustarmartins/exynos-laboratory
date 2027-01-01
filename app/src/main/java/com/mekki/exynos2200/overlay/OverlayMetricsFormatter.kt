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

    /**
     * One UI 8/8.5 `OngoingChipAdapter` clamps status-bar Live Chip text to
     * `ongoing_activity_expanded_chip_max_width = 62dp` (at `12dp` semibold `sec` font)
     * and disables native TextView marquee on notification updates (`mNeedMarquee = false`).
     * Keeping each rendered page within this calibrated dp budget prevents permanent
     * mid-word clipping (e.g. `-6.3W · CP`).
     */
    const val ONE_UI_CHIP_MAX_WIDTH_DP = 62.0f
    private const val COMPACT_CHIP_PACK_WIDTH_DP = 65.0f
    private const val PAIRED_PAGE_MAX_WIDTH_DP = 60.0f
    private const val LABELED_PAGE_MAX_WIDTH_DP = 62.0f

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
        labelStyle: OverlayLabelStyle = OverlayLabelStyle.FULL,
    ): List<MetricChip> {
        if (metrics.isEmpty()) return emptyList()
        val chips = ArrayList<MetricChip>(metrics.size)
        for (metric in OverlayMetric.entries) {
            if (metric !in metrics) continue
            chips.add(formatSingleChip(snapshot, metric, clusterAttribution, labelStyle))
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
     * Estimates rendered width in dp for One UI 8+ status-bar Live Chip text
     * (`12dp`, `sec` weight 600), calibrated against live `SM-S711B` One UI 8.5 captures.
     */
    internal fun estimateChipTextWidthDp(text: String): Float {
        var width = 0f
        for (ch in text) {
            width += when (ch) {
                'W', 'M' -> 11.5f
                '%' -> 10.0f
                'G', 'U', 'C', 'S', 'P', 'B', 'D', 'O', 'H', 'V', 'A', 'R', 'N', 'K' -> 8.0f
                'L', 'T', 'F', 'E', 'I', 'J' -> 7.0f
                in '0'..'9' -> 7.4f
                '+', '~' -> 7.2f
                '-' -> 5.2f
                '°' -> 5.0f
                '/' -> 4.8f
                '·' -> 4.6f
                ' ' -> 4.2f
                '.', ',', ':' -> 3.5f
                in 'a'..'z' -> 6.5f
                else -> 7.5f
            }
        }
        return width
    }

    /**
     * Builds the ordered list of 62dp-safe status-bar Live Chip pages for [config]:
     * - [LiveChipSize.COMPACT]: single static tightly-packed pill (never cycles, fits 62dp).
     * - [LiveChipSize.STANDARD]: greedily packs short metrics into 62dp pages and cycles pages
     *   on each notification interval; solo-metric pages upgrade to full labeled tokens.
     * - [LiveChipSize.EXTENDED_MARQUEE]: cycles every selected metric one clear, labeled
     *   62dp-safe page at a time so nothing is ever clipped or stuck on One UI 8+.
     */
    fun formatChipPages(
        snapshot: PowerTelemetrySnapshot,
        config: OverlayConfig,
        clusterAttribution: Map<String, ClusterPowerReading> = emptyMap(),
    ): List<String> {
        val maxChars = config.liveChipSize.maxChars.coerceAtLeast(MAX_SHORT_CRITICAL_CHARS)
        val chosen = config.enabledChipMetrics.ifEmpty { config.enabledNotificationMetrics }
        val orderedMetrics = OverlayMetric.entries.filter { it in chosen }

        val fallback: () -> List<String> = {
            val fb = snapshot.battery?.formattedPower()
                ?: snapshot.rails?.socUw?.let { formatShortWatts(it) }
                ?: maxOfNullable(snapshot.maxCpuTempC, snapshot.maxGpuTempC)?.let { "${it.roundToInt()}°C" }
                ?: "Exynos"
            listOf(fb.take(maxChars))
        }

        return when (config.liveChipSize) {
            LiveChipSize.COMPACT -> {
                val available = orderedMetrics.mapNotNull { metric ->
                    formatCompactChipToken(snapshot, metric, clusterAttribution, solo = false)?.let { metric to it }
                }
                if (available.isEmpty()) return fallback()
                if (available.size == 1) {
                    val solo = formatCompactChipToken(snapshot, available[0].first, clusterAttribution, solo = true)
                        ?: available[0].second
                    return listOf(solo.take(maxChars))
                }
                val joined = StringBuilder(maxChars)
                for ((_, token) in available) {
                    if (joined.isEmpty()) {
                        joined.append(token.take(maxChars))
                    } else {
                        val candidateTight = "$joined·$token"
                        val candidateSpaced = "$joined · $token"
                        if (candidateSpaced.length <= maxChars &&
                            estimateChipTextWidthDp(candidateSpaced) <= 56.0f
                        ) {
                            joined.append(" · ").append(token)
                        } else if (candidateTight.length <= maxChars &&
                            estimateChipTextWidthDp(candidateTight) <= COMPACT_CHIP_PACK_WIDTH_DP
                        ) {
                            joined.append('·').append(token)
                        } else {
                            break
                        }
                    }
                }
                listOf(joined.toString().ifEmpty { "Exynos" })
            }

            LiveChipSize.STANDARD -> {
                val items = orderedMetrics.mapNotNull { metric ->
                    val compact = formatCompactChipToken(snapshot, metric, clusterAttribution, solo = false)
                    val labeled = formatLabeledChipToken(snapshot, metric, clusterAttribution)
                    val base = compact ?: labeled
                    if (base == null) null else Triple(metric, compact ?: base, labeled ?: base)
                }
                if (items.isEmpty()) return fallback()

                val pages = ArrayList<String>(items.size)
                var idx = 0
                while (idx < items.size) {
                    val first = items[idx]
                    val group = ArrayList<Triple<OverlayMetric, String, String>>(2)
                    group.add(first)
                    var packed = first.second
                    var nextIdx = idx + 1
                    while (nextIdx < items.size) {
                        val candidate = "$packed·${items[nextIdx].second}"
                        if (candidate.length <= MAX_SHORT_CRITICAL_CHARS &&
                            estimateChipTextWidthDp(candidate) <= PAIRED_PAGE_MAX_WIDTH_DP
                        ) {
                            packed = candidate
                            group.add(items[nextIdx])
                            nextIdx++
                        } else {
                            break
                        }
                    }
                    if (group.size == 1) {
                        pages.add(first.third.take(maxChars))
                    } else {
                        pages.add(packed.take(maxChars))
                    }
                    idx = nextIdx
                }
                pages.ifEmpty { fallback() }
            }

            LiveChipSize.EXTENDED_MARQUEE -> {
                val pages = orderedMetrics.mapNotNull { metric ->
                    formatLabeledChipToken(snapshot, metric, clusterAttribution)?.take(maxChars)
                }
                pages.ifEmpty { fallback() }
            }
        }
    }

    /**
     * Produces the active status-bar / Android 16 Live Updates chip string for [pageIndex],
     * cycling cleanly across [formatChipPages] when multiple pages are active.
     */
    fun formatShortCriticalText(
        snapshot: PowerTelemetrySnapshot,
        config: OverlayConfig,
        clusterAttribution: Map<String, ClusterPowerReading> = emptyMap(),
        pageIndex: Int = 0,
    ): String {
        val pages = formatChipPages(snapshot, config, clusterAttribution)
        if (pages.isEmpty()) return "Exynos"
        val safeIdx = Math.floorMod(pageIndex, pages.size)
        return pages[safeIdx]
    }

    /**
     * Formats all Live Chip pages for the in-app Settings preview pill (e.g. `-6.3W ▸ CPU 68%`).
     */
    fun formatChipPreviewSummary(
        snapshot: PowerTelemetrySnapshot,
        config: OverlayConfig,
        clusterAttribution: Map<String, ClusterPowerReading> = emptyMap(),
    ): String = formatChipPages(snapshot, config, clusterAttribution).joinToString(" ▸ ")

    private fun formatCompactChipToken(
        snapshot: PowerTelemetrySnapshot,
        metric: OverlayMetric,
        clusterAttribution: Map<String, ClusterPowerReading>,
        solo: Boolean,
    ): String? = when (metric) {
        OverlayMetric.BATTERY_POWER -> snapshot.battery?.formattedPower()
        OverlayMetric.BATTERY_DETAILS -> {
            val batt = snapshot.battery
            batt?.level?.let { "$it%" } ?: batt?.formattedVoltage()
        }

        OverlayMetric.SOC_TOTAL_POWER -> snapshot.rails?.socUw?.let { formatShortWatts(it) }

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
            val peak = orderedClusterClocksKhz(snapshot).maxOrNull()
            peak?.let { "${formatGhzShort(it)}G" }
        }

        OverlayMetric.GPU_FREQ -> {
            val mhz = snapshot.gpuClockMhz?.takeIf { it > 0 }
            val busy = snapshot.gpuBusyPercent?.coerceIn(0, 100)
            when {
                mhz != null -> "${mhz}M"
                busy != null -> "G${busy}%"
                else -> null
            }
        }

        OverlayMetric.TEMPS_CPU_GPU -> maxOfNullable(snapshot.maxCpuTempC, snapshot.maxGpuTempC)?.let {
            if (solo) "${it.roundToInt()}°C" else "${it.roundToInt()}°"
        }

        OverlayMetric.TEMP_CPU -> snapshot.maxCpuTempC?.let {
            if (solo) "C${it.roundToInt()}°" else "${it.roundToInt()}°"
        }

        OverlayMetric.TEMP_GPU -> snapshot.maxGpuTempC?.let {
            "G${it.roundToInt()}°"
        }

        OverlayMetric.TEMP_BATTERY -> (snapshot.batteryTempC ?: snapshot.battery?.tempC?.toFloat())?.let {
            "B${it.roundToInt()}°"
        }

        OverlayMetric.TEMP_SKIN -> snapshot.skinTempC?.let {
            "S${it.roundToInt()}°"
        }

        OverlayMetric.TEMP_BATTERY_SKIN -> {
            val batt = snapshot.batteryTempC ?: snapshot.battery?.tempC?.toFloat()
            val skin = snapshot.skinTempC
            (batt ?: skin)?.let { "B${it.roundToInt()}°" }
        }

        OverlayMetric.CPU_USAGE -> snapshot.cpuTotalBusyPercent?.let {
            "${it.roundToInt().coerceIn(0, 100)}%"
        }
    }

    private fun formatLabeledChipToken(
        snapshot: PowerTelemetrySnapshot,
        metric: OverlayMetric,
        clusterAttribution: Map<String, ClusterPowerReading>,
    ): String? = when (metric) {
        OverlayMetric.BATTERY_POWER -> snapshot.battery?.formattedPower()
        OverlayMetric.BATTERY_DETAILS -> {
            val batt = snapshot.battery
            val lvl = batt?.level?.let { "$it%" }
            val shortVolt = batt?.voltageUv?.takeIf { it > 0L }?.let {
                String.format(Locale.ROOT, "%.1fV", it / 1_000_000.0)
            }
            when {
                lvl != null && shortVolt != null -> "$lvl $shortVolt"
                lvl != null -> lvl
                else -> batt?.formattedVoltage() ?: batt?.formattedCurrent()
            }
        }

        OverlayMetric.SOC_TOTAL_POWER -> snapshot.rails?.socUw?.let { "SoC ${formatShortWatts(it)}" }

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
            val ordered = orderedClusterClocksKhz(snapshot)
            if (ordered.isEmpty()) {
                null
            } else if (ordered.size == 1) {
                "CPU ${formatGhzShort(ordered[0])}G"
            } else {
                val compactGhz = ordered.joinToString("/") { formatGhzTrimmed(it) }
                val withUnit = "${compactGhz}G"
                when {
                    estimateChipTextWidthDp(withUnit) <= LABELED_PAGE_MAX_WIDTH_DP -> withUnit
                    estimateChipTextWidthDp(compactGhz) <= LABELED_PAGE_MAX_WIDTH_DP + 2.5f -> compactGhz
                    else -> "CPU ${formatGhzShort(ordered.max())}G"
                }
            }
        }

        OverlayMetric.GPU_FREQ -> {
            val mhz = snapshot.gpuClockMhz?.takeIf { it > 0 }
            val busy = snapshot.gpuBusyPercent?.coerceIn(0, 100)
            when {
                mhz != null && busy != null -> {
                    val spaced = "${mhz}M ${busy}%"
                    if (estimateChipTextWidthDp(spaced) <= LABELED_PAGE_MAX_WIDTH_DP + 1.5f) {
                        spaced
                    } else {
                        "${mhz}M·${busy}%"
                    }
                }
                mhz != null -> "${mhz}M"
                busy != null -> "GPU ${busy}%"
                else -> null
            }
        }

        OverlayMetric.TEMPS_CPU_GPU -> {
            val cpu = snapshot.maxCpuTempC
            val gpu = snapshot.maxGpuTempC
            when {
                cpu != null && gpu != null -> "C${cpu.roundToInt()}° G${gpu.roundToInt()}°"
                cpu != null -> "C${cpu.roundToInt()}°"
                gpu != null -> "G${gpu.roundToInt()}°"
                else -> null
            }
        }

        OverlayMetric.TEMP_CPU -> snapshot.maxCpuTempC?.let { "CPU ${it.roundToInt()}°" }

        OverlayMetric.TEMP_GPU -> snapshot.maxGpuTempC?.let { "GPU ${it.roundToInt()}°" }

        OverlayMetric.TEMP_BATTERY -> (snapshot.batteryTempC ?: snapshot.battery?.tempC?.toFloat())?.let {
            "B${formatDeciTemp(it)}°"
        }

        OverlayMetric.TEMP_SKIN -> snapshot.skinTempC?.let { "S${formatDeciTemp(it)}°" }

        OverlayMetric.TEMP_BATTERY_SKIN -> {
            val batt = snapshot.batteryTempC ?: snapshot.battery?.tempC?.toFloat()
            val skin = snapshot.skinTempC
            when {
                batt != null -> "B${formatDeciTemp(batt)}°"
                skin != null -> "S${formatDeciTemp(skin)}°"
                else -> null
            }
        }

        OverlayMetric.CPU_USAGE -> snapshot.cpuTotalBusyPercent?.let {
            "CPU ${it.roundToInt().coerceIn(0, 100)}%"
        }
    }

    private fun orderedClusterClocksKhz(snapshot: PowerTelemetrySnapshot): List<Int> {
        val clocks = snapshot.clusterClocksKhz
        return listOf("policy0", "policy4", "policy7")
            .filter { it in clocks }
            .ifEmpty { clocks.keys.sorted() }
            .mapNotNull { clocks[it]?.takeIf { khz -> khz > 0 } }
    }

    private fun formatGhzTrimmed(khz: Int): String =
        formatGhzShort(khz).removeSuffix(".0")

    private fun formatSingleChip(
        snapshot: PowerTelemetrySnapshot,
        metric: OverlayMetric,
        clusterAttribution: Map<String, ClusterPowerReading>,
        labelStyle: OverlayLabelStyle = OverlayLabelStyle.FULL,
    ): MetricChip {
        val minimal = labelStyle == OverlayLabelStyle.MINIMAL
        val compactLabel = labelStyle != OverlayLabelStyle.FULL
        return when (metric) {
            OverlayMetric.BATTERY_POWER -> {
                val batt = snapshot.battery
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "" else "BAT",
                    value = batt?.formattedPower() ?: "--",
                    tone = batt?.powerTone() ?: BatteryPowerTone.NORMAL,
                )
            }

            OverlayMetric.BATTERY_DETAILS -> {
                val batt = snapshot.battery
                val parts = ArrayList<String>(4)
                batt?.level?.let { parts.add("$it%") }
                if (minimal) {
                    batt?.voltageUv?.takeIf { it > 0L }?.let {
                        parts.add(String.format(Locale.ROOT, "%.1fV", it / 1_000_000.0))
                    }
                } else {
                    batt?.formattedVoltage()?.let { parts.add(it) }
                    batt?.formattedCurrent()?.let { parts.add(it) }
                    batt?.formattedEta()?.let { parts.add(it) }
                }
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "" else "CELL",
                    value = if (parts.isEmpty()) "--" else parts.joinToString(" "),
                    tone = batt?.levelTone() ?: BatteryPowerTone.NORMAL,
                )
            }

            OverlayMetric.SOC_TOTAL_POWER -> {
                val socUw = snapshot.rails?.socUw
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "S" else "SoC",
                    value = socUw?.let { if (minimal) formatShortWatts(it) else formatCompactWatts(it) } ?: "--",
                    tone = railTone(socUw, warnUw = 3_500_000L, dangerUw = 6_000_000L),
                )
            }

            OverlayMetric.CLUSTER_LITTLE_POWER -> {
                val reading = clusterAttribution["policy0"]
                    ?: snapshot.clusterPower["policy0"]
                    ?: snapshot.rails?.littleUw?.let { ClusterPowerReading(it, PowerMeasureKind.HARDWARE) }
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "L" else "LIT",
                    value = reading?.let { formatClusterReading(it, minimal) } ?: "--",
                    tone = railTone(reading?.microWatts, warnUw = 1_200_000L, dangerUw = 2_200_000L),
                )
            }

            OverlayMetric.CLUSTER_MID_POWER -> {
                val reading = clusterAttribution["policy4"] ?: snapshot.clusterPower["policy4"]
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "M" else "MID",
                    value = reading?.let { formatClusterReading(it, minimal) } ?: "--",
                    tone = railTone(reading?.microWatts, warnUw = 2_200_000L, dangerUw = 4_000_000L),
                )
            }

            OverlayMetric.CLUSTER_PRIME_POWER -> {
                val reading = clusterAttribution["policy7"] ?: snapshot.clusterPower["policy7"]
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "P" else "PRM",
                    value = reading?.let { formatClusterReading(it, minimal) } ?: "--",
                    tone = railTone(reading?.microWatts, warnUw = 2_000_000L, dangerUw = 3_800_000L),
                )
            }

            OverlayMetric.GPU_POWER -> {
                val reading = snapshot.gpuPower
                    ?: snapshot.rails?.gpuUw?.let { ClusterPowerReading(it, PowerMeasureKind.HARDWARE) }
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "G" else "GPU W",
                    value = reading?.let { formatClusterReading(it, minimal) } ?: "--",
                    tone = railTone(reading?.microWatts, warnUw = 2_500_000L, dangerUw = 4_500_000L),
                )
            }

            OverlayMetric.CPU_FREQS -> {
                val freqs = orderedClusterClocksKhz(snapshot)
                val value = if (freqs.isEmpty()) {
                    "--"
                } else if (minimal) {
                    freqs.joinToString("/") { formatGhzTrimmed(it) } + "G"
                } else {
                    freqs.joinToString("/") { formatGhzShort(it) } + "G"
                }
                val peakKhz = freqs.maxOrNull() ?: 0
                val tone = when {
                    peakKhz >= 2_400_000 -> BatteryPowerTone.ACCENT
                    else -> BatteryPowerTone.NORMAL
                }
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "" else "CPU",
                    value = value,
                    tone = tone,
                )
            }

            OverlayMetric.GPU_FREQ -> {
                val mhz = snapshot.gpuClockMhz?.takeIf { it > 0 }
                val busy = snapshot.gpuBusyPercent?.coerceIn(0, 100)
                val value = when {
                    minimal && mhz != null -> "${mhz}M"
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
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "G" else "GPU",
                    value = value,
                    tone = tone,
                )
            }

            OverlayMetric.TEMP_CPU -> {
                val cpu = snapshot.maxCpuTempC
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "C" else "CPU",
                    value = cpu?.let { "${it.roundToInt()}°" } ?: "--",
                    tone = socTempTone(cpu),
                )
            }

            OverlayMetric.TEMP_GPU -> {
                val gpu = snapshot.maxGpuTempC
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "G" else "GPU",
                    value = gpu?.let { "${it.roundToInt()}°" } ?: "--",
                    tone = socTempTone(gpu),
                )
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
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "" else "TEMP",
                    value = value,
                    tone = socTempTone(maxOfNullable(cpu, gpu)),
                )
            }

            OverlayMetric.TEMP_BATTERY -> {
                val batt = snapshot.batteryTempC ?: snapshot.battery?.tempC?.toFloat()
                val value = batt?.let {
                    if (minimal) "${it.roundToInt()}°" else "${formatDeciTemp(it)}°"
                } ?: "--"
                val tone = when {
                    batt == null -> BatteryPowerTone.NORMAL
                    batt >= 43f -> BatteryPowerTone.DANGER
                    batt >= 39f -> BatteryPowerTone.WARNING
                    else -> BatteryPowerTone.SUCCESS
                }
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "B" else "BAT",
                    value = value,
                    tone = tone,
                )
            }

            OverlayMetric.TEMP_SKIN -> {
                val skin = snapshot.skinTempC
                val value = skin?.let {
                    if (minimal) "${it.roundToInt()}°" else "${formatDeciTemp(it)}°"
                } ?: "--"
                val tone = when {
                    skin == null -> BatteryPowerTone.NORMAL
                    skin >= 45f -> BatteryPowerTone.DANGER
                    skin >= 41f -> BatteryPowerTone.WARNING
                    else -> BatteryPowerTone.SUCCESS
                }
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "S" else "SKIN",
                    value = value,
                    tone = tone,
                )
            }

            OverlayMetric.TEMP_BATTERY_SKIN -> {
                val batt = snapshot.batteryTempC ?: snapshot.battery?.tempC?.toFloat()
                val skin = snapshot.skinTempC
                val value = when {
                    batt != null && skin != null -> if (minimal) {
                        "B${batt.roundToInt()}° S${skin.roundToInt()}°"
                    } else {
                        "B${formatDeciTemp(batt)}° S${formatDeciTemp(skin)}°"
                    }
                    batt != null -> if (minimal) "B${batt.roundToInt()}°" else "B${formatDeciTemp(batt)}°"
                    skin != null -> if (minimal) "S${skin.roundToInt()}°" else "S${formatDeciTemp(skin)}°"
                    else -> "--"
                }
                val tone = when {
                    (batt != null && batt >= 43f) || (skin != null && skin >= 45f) -> BatteryPowerTone.DANGER
                    (batt != null && batt >= 39f) || (skin != null && skin >= 41f) -> BatteryPowerTone.WARNING
                    batt != null || skin != null -> BatteryPowerTone.SUCCESS
                    else -> BatteryPowerTone.NORMAL
                }
                MetricChip(
                    metric = metric,
                    label = if (compactLabel) "" else "BAT°",
                    value = value,
                    tone = tone,
                )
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
                MetricChip(
                    metric = metric,
                    label = when (labelStyle) {
                        OverlayLabelStyle.FULL -> "LOAD"
                        OverlayLabelStyle.SHORT -> "C"
                        OverlayLabelStyle.MINIMAL -> ""
                    },
                    value = value,
                    tone = tone,
                )
            }
        }
    }

    private fun socTempTone(tempC: Float?): BatteryPowerTone = when {
        tempC == null -> BatteryPowerTone.NORMAL
        tempC >= 75f -> BatteryPowerTone.DANGER
        tempC >= 60f -> BatteryPowerTone.WARNING
        tempC <= 42f -> BatteryPowerTone.SUCCESS
        else -> BatteryPowerTone.NORMAL
    }

    private fun formatClusterReading(reading: ClusterPowerReading, minimal: Boolean = false): String {
        val prefix = if (reading.kind == PowerMeasureKind.SHARED_RAIL_ESTIMATE) "~" else ""
        return prefix + if (minimal) formatShortWatts(reading.microWatts) else formatCompactWatts(reading.microWatts)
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
