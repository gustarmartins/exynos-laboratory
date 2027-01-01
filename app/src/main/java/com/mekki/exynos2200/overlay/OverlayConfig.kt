package com.mekki.exynos2200.overlay

import com.mekki.exynos2200.perf.PowerProbeSection

enum class OverlayLayoutStyle {
    COMPACT_PILL,
    SINGLE_LINE_BAR,
    MULTI_ROW_HUD,
    METRIC_GRID,
}

enum class OverlaySurfaceTheme {
    AUTO,
    DARK,
    LIGHT,
    TRANSPARENT,
}

enum class OverlayTextColorMode {
    AUTO,
    WHITE,
    BLACK,
    ACCENT,
}

enum class OverlayNotificationStyle {
    OFF,
    STANDARD_ONGOING,
    LIVE_CHIP_PROMOTED,
}

enum class OverlayHorizontalAlignment {
    MANUAL,
    START,
    CENTER,
    END,
}

enum class OverlayVerticalAnchor {
    MANUAL,
    TOP_EDGE,
    IN_STATUS_BAR,
    BELOW_STATUS_BAR,
}

enum class OverlayLabelStyle {
    FULL,
    SHORT,
    MINIMAL,
}

enum class LiveChipSize(val maxChars: Int) {
    COMPACT(14),
    STANDARD(26),
    EXTENDED_MARQUEE(48),
}

enum class OverlayMetric {
    BATTERY_POWER,
    BATTERY_DETAILS,
    SOC_TOTAL_POWER,
    CLUSTER_LITTLE_POWER,
    CLUSTER_MID_POWER,
    CLUSTER_PRIME_POWER,
    GPU_POWER,
    CPU_FREQS,
    GPU_FREQ,
    TEMP_CPU,
    TEMP_GPU,
    TEMPS_CPU_GPU,
    TEMP_BATTERY,
    TEMP_SKIN,
    TEMP_BATTERY_SKIN,
    CPU_USAGE,
}

data class OverlayConfig(
    val overlayEnabled: Boolean = false,
    val notificationStyle: OverlayNotificationStyle = OverlayNotificationStyle.OFF,
    val layoutStyle: OverlayLayoutStyle = OverlayLayoutStyle.COMPACT_PILL,
    val labelStyle: OverlayLabelStyle = OverlayLabelStyle.FULL,
    val enabledOverlayMetrics: Set<OverlayMetric> = DEFAULT_OVERLAY_METRICS,
    val enabledNotificationMetrics: Set<OverlayMetric> = DEFAULT_NOTIFICATION_METRICS,
    val enabledChipMetrics: Set<OverlayMetric> = DEFAULT_CHIP_METRICS,
    val liveChipSize: LiveChipSize = LiveChipSize.COMPACT,
    val pollIntervalMs: Int = DEFAULT_POLL_INTERVAL_MS,
    val notificationMinIntervalMs: Int = DEFAULT_NOTIFICATION_MIN_INTERVAL_MS,
    val surfaceTheme: OverlaySurfaceTheme = OverlaySurfaceTheme.DARK,
    val textColorMode: OverlayTextColorMode = OverlayTextColorMode.AUTO,
    val backgroundAlpha: Float = DEFAULT_BACKGROUND_ALPHA,
    val textScale: Float = DEFAULT_TEXT_SCALE,
    val textShadow: Boolean = true,
    val enableBlur: Boolean = false,
    val touchInteractive: Boolean = false,
    val lockPosition: Boolean = false,
    val pauseWhenScreenOff: Boolean = true,
    val oledPixelShift: Boolean = false,
    val portraitX: Int = DEFAULT_PORTRAIT_X,
    val portraitY: Int = DEFAULT_PORTRAIT_Y,
    val landscapeX: Int = DEFAULT_LANDSCAPE_X,
    val landscapeY: Int = DEFAULT_LANDSCAPE_Y,
    val horizontalAlignment: OverlayHorizontalAlignment = OverlayHorizontalAlignment.MANUAL,
    val verticalAnchor: OverlayVerticalAnchor = OverlayVerticalAnchor.MANUAL,
) {
    val isAnyMonitorActive: Boolean
        get() = overlayEnabled || notificationStyle != OverlayNotificationStyle.OFF

    val activeMetrics: Set<OverlayMetric>
        get() {
            if (!isAnyMonitorActive) return emptySet()
            val out = LinkedHashSet<OverlayMetric>()
            if (overlayEnabled) out.addAll(enabledOverlayMetrics)
            if (notificationStyle != OverlayNotificationStyle.OFF) {
                out.addAll(enabledNotificationMetrics)
                if (notificationStyle == OverlayNotificationStyle.LIVE_CHIP_PROMOTED) {
                    out.addAll(enabledChipMetrics)
                }
            }
            return out
        }

    val needsEmsAttribution: Boolean
        get() {
            val active = activeMetrics
            return OverlayMetric.CLUSTER_MID_POWER in active || OverlayMetric.CLUSTER_PRIME_POWER in active
        }

    val needsSkinThermalHal: Boolean
        get() {
            val active = activeMetrics
            return OverlayMetric.TEMP_SKIN in active || OverlayMetric.TEMP_BATTERY_SKIN in active
        }

    /**
     * Computes the exact minimal native probe section bitmask required by the currently
     * active overlay and/or live notification metric selections so unused sysfs groups
     * are never read.
     */
    fun requiredProbeSections(): Set<PowerProbeSection> = sectionsForMetrics(activeMetrics)

    fun sanitized(): OverlayConfig = copy(
        pollIntervalMs = pollIntervalMs.coerceIn(MIN_POLL_INTERVAL_MS, MAX_POLL_INTERVAL_MS),
        notificationMinIntervalMs = notificationMinIntervalMs.coerceIn(
            MIN_NOTIFICATION_INTERVAL_MS,
            MAX_NOTIFICATION_INTERVAL_MS,
        ),
        backgroundAlpha = backgroundAlpha.coerceIn(0f, 1f),
        textScale = textScale.coerceIn(MIN_TEXT_SCALE, MAX_TEXT_SCALE),
    )

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 1000
        const val MIN_POLL_INTERVAL_MS = 250
        const val MAX_POLL_INTERVAL_MS = 10_000

        const val DEFAULT_NOTIFICATION_MIN_INTERVAL_MS = 2000
        const val MIN_NOTIFICATION_INTERVAL_MS = 500
        const val MAX_NOTIFICATION_INTERVAL_MS = 30_000

        const val DEFAULT_BACKGROUND_ALPHA = 0.78f
        const val DEFAULT_TEXT_SCALE = 1.0f
        const val MIN_TEXT_SCALE = 0.50f
        const val MAX_TEXT_SCALE = 1.5f

        const val DEFAULT_PORTRAIT_X = 24
        const val DEFAULT_PORTRAIT_Y = 110
        const val DEFAULT_LANDSCAPE_X = 24
        const val DEFAULT_LANDSCAPE_Y = 48

        val DEFAULT_OVERLAY_METRICS: Set<OverlayMetric> = setOf(
            OverlayMetric.BATTERY_POWER,
            OverlayMetric.TEMPS_CPU_GPU,
        )

        val DEFAULT_NOTIFICATION_METRICS: Set<OverlayMetric> = setOf(
            OverlayMetric.BATTERY_POWER,
            OverlayMetric.SOC_TOTAL_POWER,
            OverlayMetric.CPU_FREQS,
            OverlayMetric.TEMPS_CPU_GPU,
        )

        val DEFAULT_CHIP_METRICS: Set<OverlayMetric> = setOf(
            OverlayMetric.BATTERY_POWER,
            OverlayMetric.TEMPS_CPU_GPU,
        )

        fun sectionsForMetrics(metrics: Set<OverlayMetric>): Set<PowerProbeSection> {
            if (metrics.isEmpty()) return emptySet()
            val sections = LinkedHashSet<PowerProbeSection>()
            for (metric in metrics) {
                when (metric) {
                    OverlayMetric.BATTERY_POWER,
                    OverlayMetric.BATTERY_DETAILS,
                    -> sections.add(PowerProbeSection.BATTERY)

                    OverlayMetric.SOC_TOTAL_POWER,
                    OverlayMetric.CLUSTER_LITTLE_POWER,
                    OverlayMetric.GPU_POWER,
                    -> sections.add(PowerProbeSection.PMIC)

                    OverlayMetric.CLUSTER_MID_POWER,
                    OverlayMetric.CLUSTER_PRIME_POWER,
                    -> {
                        sections.add(PowerProbeSection.PMIC)
                        sections.add(PowerProbeSection.CPU_CLOCKS)
                        sections.add(PowerProbeSection.THERMALS)
                        sections.add(PowerProbeSection.CPU_STAT)
                    }

                    OverlayMetric.CPU_FREQS -> sections.add(PowerProbeSection.CPU_CLOCKS)
                    OverlayMetric.GPU_FREQ -> sections.add(PowerProbeSection.GPU)
                    OverlayMetric.TEMP_CPU,
                    OverlayMetric.TEMP_GPU,
                    OverlayMetric.TEMP_SKIN,
                    OverlayMetric.TEMPS_CPU_GPU,
                    -> sections.add(PowerProbeSection.THERMALS)
                    OverlayMetric.TEMP_BATTERY,
                    OverlayMetric.TEMP_BATTERY_SKIN,
                    -> {
                        sections.add(PowerProbeSection.THERMALS)
                        sections.add(PowerProbeSection.BATTERY)
                    }
                    OverlayMetric.CPU_USAGE -> sections.add(PowerProbeSection.CPU_STAT)
                }
            }
            return sections
        }

        private val UI_DISPLAY_METRICS: List<OverlayMetric> = listOf(
            OverlayMetric.BATTERY_POWER,
            OverlayMetric.BATTERY_DETAILS,
            OverlayMetric.SOC_TOTAL_POWER,
            OverlayMetric.CLUSTER_LITTLE_POWER,
            OverlayMetric.CLUSTER_MID_POWER,
            OverlayMetric.CLUSTER_PRIME_POWER,
            OverlayMetric.GPU_POWER,
            OverlayMetric.CPU_FREQS,
            OverlayMetric.GPU_FREQ,
            OverlayMetric.CPU_USAGE,
            OverlayMetric.TEMP_CPU,
            OverlayMetric.TEMP_GPU,
            OverlayMetric.TEMP_BATTERY,
            OverlayMetric.TEMP_SKIN,
        )

        /**
         * Maps UI selection state for granular thermal toggles while preserving
         * backward compatibility with legacy combined thermal preferences.
         */
        fun isMetricSelectedInUi(selected: Set<OverlayMetric>, metric: OverlayMetric): Boolean = when (metric) {
            OverlayMetric.TEMP_CPU, OverlayMetric.TEMP_GPU ->
                metric in selected || OverlayMetric.TEMPS_CPU_GPU in selected
            OverlayMetric.TEMP_BATTERY, OverlayMetric.TEMP_SKIN ->
                metric in selected || OverlayMetric.TEMP_BATTERY_SKIN in selected
            else -> metric in selected
        }

        /** Counts how many metric chips are currently selected in the settings UI. */
        fun uiSelectedMetricCount(selected: Set<OverlayMetric>): Int =
            UI_DISPLAY_METRICS.count { isMetricSelectedInUi(selected, it) }

        /**
         * Toggles [metric] in [current], splitting legacy combined thermal metrics
         * ([OverlayMetric.TEMPS_CPU_GPU] / [OverlayMetric.TEMP_BATTERY_SKIN]) into individual
         * sensors on first toggle so users can hide GPU °C or Skin °C independently.
         */
        fun toggleMetricInUi(current: Set<OverlayMetric>, metric: OverlayMetric): Set<OverlayMetric> {
            val next = current.toMutableSet()
            when (metric) {
                OverlayMetric.TEMP_CPU, OverlayMetric.TEMP_GPU -> {
                    if (OverlayMetric.TEMPS_CPU_GPU in next) {
                        next.remove(OverlayMetric.TEMPS_CPU_GPU)
                        next.add(OverlayMetric.TEMP_CPU)
                        next.add(OverlayMetric.TEMP_GPU)
                    }
                }
                OverlayMetric.TEMP_BATTERY, OverlayMetric.TEMP_SKIN -> {
                    if (OverlayMetric.TEMP_BATTERY_SKIN in next) {
                        next.remove(OverlayMetric.TEMP_BATTERY_SKIN)
                        next.add(OverlayMetric.TEMP_BATTERY)
                        next.add(OverlayMetric.TEMP_SKIN)
                    }
                }
                else -> Unit
            }
            if (!next.add(metric)) next.remove(metric)
            return next
        }
    }
}
