package com.mekki.exynos2200.perf

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class BatteryPowerKind {
    LIVE,
    INPUT,
    NEGOTIATED,
}

enum class PowerMeasureKind {
    HARDWARE,
    SHARED_RAIL_ESTIMATE,
}

enum class BatteryPowerTone {
    NORMAL,
    ACCENT,
    SUCCESS,
    WARNING,
    DANGER,
}

data class BatteryPowerSample(
    val isSamsung: Boolean = false,
    val level: Int? = null,
    val tempDeciC: Int? = null,
    val status: String? = null,
    val plugged: String? = null,
    val speed: String? = null,
    val powerKind: BatteryPowerKind? = null,
    val voltageUv: Long? = null,
    val currentUa: Long? = null,
    val powerUw: Long? = null,
    val inputPowerUw: Long? = null,
    val maxPowerUw: Long? = null,
    val siopLevel: Int? = null,
    val timeToFullSeconds: Int? = null,
) {
    val tempC: Double? get() = tempDeciC?.div(10.0)
    val voltageV: Double? get() = voltageUv?.div(1_000_000.0)
    val currentMa: Double? get() = currentUa?.div(1_000.0)
    val powerW: Double? get() = powerUw?.div(1_000_000.0)
    val inputPowerW: Double? get() = inputPowerUw?.div(1_000_000.0)
    val maxPowerW: Double? get() = maxPowerUw?.div(1_000_000.0)

    val hasAnyData: Boolean
        get() = level != null || tempDeciC != null || powerUw != null ||
            inputPowerUw != null || maxPowerUw != null || speed != null

    /** Matches avminfo's battery wattage string: "0.0W", "-2.4W", "+21.4W", or "≤27W". */
    fun formattedPower(): String? = when {
        powerW != null -> {
            val w = powerW!!
            if (abs(w) < 0.05) "0.0W" else String.format(Locale.ROOT, "%+.1fW", w)
        }
        inputPowerW != null -> String.format(Locale.ROOT, "+%.1fW", inputPowerW!!)
        maxPowerW != null && status == "Charging" -> String.format(Locale.ROOT, "≤%.0fW", maxPowerW!!)
        else -> null
    }

    fun formattedVoltage(): String? = voltageV?.let { String.format(Locale.ROOT, "%.2fV", it) }

    fun formattedCurrent(): String? = currentMa?.let { ma ->
        if (abs(ma) < 0.5) "0mA" else String.format(Locale.ROOT, "%+.0fmA", ma)
    }

    /** Matches avminfo's format_battery_eta(): "<1m", "~42m", "~1h02m". */
    fun formattedEta(): String? {
        if (status != "Charging") return null
        val s = timeToFullSeconds?.takeIf { it in 1..86_400 } ?: return null
        if (s < 60) return "<1m"
        val mins = (s / 60.0).roundToInt()
        val hours = mins / 60
        val rem = mins % 60
        return if (hours > 0) String.format(Locale.ROOT, "~%dh%02dm", hours, rem) else "~${rem}m"
    }

    fun levelTone(): BatteryPowerTone = when {
        level == null -> BatteryPowerTone.NORMAL
        level < 20 -> BatteryPowerTone.DANGER
        level < 40 -> BatteryPowerTone.WARNING
        else -> BatteryPowerTone.SUCCESS
    }

    fun speedTone(): BatteryPowerTone = when (status) {
        "Charging" -> when (speed) {
            "SFC 2.0", "Super Fast" -> BatteryPowerTone.ACCENT
            "Fast", "Fast WL" -> BatteryPowerTone.SUCCESS
            "Slow" -> BatteryPowerTone.WARNING
            else -> BatteryPowerTone.NORMAL
        }
        "Not charging" -> BatteryPowerTone.ACCENT
        "Full" -> BatteryPowerTone.SUCCESS
        else -> BatteryPowerTone.NORMAL
    }

    /** Exact avminfo color thresholds for signed battery wattage. */
    fun powerTone(): BatteryPowerTone = when {
        status == "Charging" && powerW != null && powerW!! <= -0.3 -> BatteryPowerTone.DANGER
        status == "Charging" -> speedTone()
        status == "Discharging" && powerW != null && powerW!! <= -8.0 -> BatteryPowerTone.DANGER
        status == "Discharging" && powerW != null && powerW!! <= -4.5 -> BatteryPowerTone.WARNING
        status == "Not charging" -> BatteryPowerTone.ACCENT
        status == "Full" -> BatteryPowerTone.SUCCESS
        else -> BatteryPowerTone.NORMAL
    }
}

data class SocPowerRails(
    val littleUw: Long? = null,
    val midPrimeUw: Long? = null,
    val gpuUw: Long? = null,
    val memUw: Long? = null,
    val mifSramUw: Long? = null,
    val socUw: Long? = null,
    val midPrimeVoltageUv: Long? = null,
) {
    val cpuTotalUw: Long?
        get() = if (littleUw != null && midPrimeUw != null) littleUw + midPrimeUw else null

    val memTotalUw: Long?
        get() = when {
            memUw != null && mifSramUw != null -> memUw + mifSramUw
            memUw != null -> memUw
            mifSramUw != null -> mifSramUw
            else -> null
        }

    val hasAnyRail: Boolean
        get() = littleUw != null || midPrimeUw != null || gpuUw != null ||
            memUw != null || mifSramUw != null || socUw != null
}

data class ClusterPowerReading(
    val microWatts: Long,
    val kind: PowerMeasureKind,
    val sharedRailUw: Long? = null,
) {
    val watts: Double get() = microWatts / 1_000_000.0

    fun formatted(): String {
        val prefix = if (kind == PowerMeasureKind.SHARED_RAIL_ESTIMATE) "~" else ""
        return prefix + formatRailWatts(microWatts)
    }
}

internal fun formatRailWatts(microWatts: Long): String {
    val w = microWatts / 1_000_000.0
    return if (abs(w) >= 10.0) {
        String.format(Locale.ROOT, "%.1f W", w)
    } else {
        String.format(Locale.ROOT, "%.2f W", w)
    }
}

internal fun formatCompactWatts(microWatts: Long): String {
    val w = microWatts / 1_000_000.0
    return if (abs(w) >= 10.0) {
        String.format(Locale.ROOT, "%.1fW", w)
    } else {
        String.format(Locale.ROOT, "%.2fW", w)
    }
}

enum class PowerProbeSection(val maskBit: Int) {
    BATTERY(1 shl 0),
    PMIC(1 shl 1),
    CPU_CLOCKS(1 shl 2),
    GPU(1 shl 3),
    THERMALS(1 shl 4),
    CPU_STAT(1 shl 5),
    DISPLAY(1 shl 6);

    companion object {
        val POWER_ONLY: Set<PowerProbeSection> = setOf(BATTERY, PMIC)
        val OVERLAY_SECTIONS: Set<PowerProbeSection> = setOf(
            BATTERY, PMIC, CPU_CLOCKS, GPU, THERMALS, CPU_STAT,
        )
        val ALL: Set<PowerProbeSection> = entries.toSet()

        fun toMask(sections: Set<PowerProbeSection>): Int =
            sections.fold(0) { acc, s -> acc or s.maskBit }
    }
}

data class DisplayProbeSample(
    val panelRateHz: Int? = null,
    val panelActive: Boolean? = null,
    val width: Int? = null,
    val height: Int? = null,
    val source: String? = null,
)

enum class ThermalZoneKind {
    CPU,
    GPU,
    BATTERY,
    SKIN,
}

data class ThermalZoneReading(
    val kind: ThermalZoneKind,
    val name: String,
    val tempMilliC: Int,
) {
    val tempC: Float get() = tempMilliC / 1000f
}

data class PowerTelemetrySnapshot(
    val bootId: String,
    val mode: String,
    val elapsedUs: Long,
    val battery: BatteryPowerSample? = null,
    val rails: SocPowerRails? = null,
    val clusterPower: Map<String, ClusterPowerReading> = emptyMap(),
    val gpuPower: ClusterPowerReading? = null,
    val clusterClocksKhz: Map<String, Int> = emptyMap(),
    val gpuClockMhz: Int? = null,
    val gpuBusyPercent: Int? = null,
    val thermalZones: List<ThermalZoneReading> = emptyList(),
    val cpuTotalBusyPercent: Float? = null,
    val coreBusyPercent: Map<Int, Float> = emptyMap(),
    val display: DisplayProbeSample? = null,
) {
    val maxCpuTempC: Float?
        get() = thermalZones.asSequence()
            .filter { it.kind == ThermalZoneKind.CPU }
            .maxOfOrNull { it.tempC }

    val maxGpuTempC: Float?
        get() = thermalZones.asSequence()
            .filter { it.kind == ThermalZoneKind.GPU }
            .maxOfOrNull { it.tempC }

    val batteryTempC: Float?
        get() = thermalZones.asSequence()
            .filter { it.kind == ThermalZoneKind.BATTERY }
            .maxOfOrNull { it.tempC }
            ?: battery?.tempC?.toFloat()

    val skinTempC: Float?
        get() {
            var bestPriority = Int.MAX_VALUE
            var bestTemp: Float? = null
            for (z in thermalZones) {
                if (z.kind != ThermalZoneKind.SKIN) continue
                val prio = skinZonePriority(z.name)
                val temp = z.tempC
                if (prio < bestPriority || (prio == bestPriority && (bestTemp == null || temp > bestTemp))) {
                    bestPriority = prio
                    bestTemp = temp
                }
            }
            return bestTemp
        }

    companion object {
        /**
         * Ranks skin sensors so authoritative calibrated skin zones (HAL `SKIN` / `VIRTUAL-SKIN`,
         * dedicated `skin*` / `shell_*`) always take precedence over raw board proxies (`xo-therm`,
         * `quiet-therm`, `board-therm`, `sys-therm`) when both exist on the same device.
         */
        internal fun skinZonePriority(name: String): Int {
            val n = name.trim().lowercase(Locale.ROOT)
            return when {
                n == "skin" || n == "virtual-skin" || n == "virtual_skin" -> 0
                (n.startsWith("skin") || n.startsWith("virtual-skin") || n.startsWith("virtual_skin") ||
                    n.startsWith("tskin") || n.startsWith("soc_skin") || n.startsWith("soc-skin") ||
                    n.startsWith("surface_therm") || n.startsWith("surface-therm") ||
                    n.startsWith("case_therm") || n.startsWith("case-therm")) &&
                    !n.contains("hint") && !n.startsWith("sub") -> 1
                n.startsWith("shell_") || n.startsWith("shell-") ||
                    n.startsWith("back_temp") || n.startsWith("front_temp") -> 2
                n.startsWith("quiet_therm") || n.startsWith("quiet-therm") ||
                    n.startsWith("board_therm") || n.startsWith("board-therm") ||
                    n.startsWith("sys_therm") || n.startsWith("sys-therm") -> 3
                n.startsWith("xo_therm") || n.startsWith("xo-therm") -> 4
                else -> 5
            }
        }
    }
}

object PowerProbeParser {
    private val bootPattern = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private const val MAX_FRAME_LINES = 256
    private const val MAX_FRAME_BYTES = 32_768

    fun parse(raw: String): PowerTelemetrySnapshot? {
        if (raw.length > MAX_FRAME_BYTES) return null
        val rows = raw.trim().lines().filter { it.isNotEmpty() }
        if (rows.size !in 4..MAX_FRAME_LINES) return null
        if (rows.first() != "EXYNOS_POWER_V1" || rows.last() != "EXYNOS_POWER_END") return null
        val bootRow = rows[1]
        if (!bootRow.startsWith("boot|")) return null
        val boot = bootRow.removePrefix("boot|")
        if (!bootPattern.matches(boot) || rows[rows.lastIndex - 1] != "end|$boot") return null

        var mode = "once"
        var elapsedUs = 0L
        var battery: BatteryPowerSample? = null
        var littleUw: Long? = null
        var midPrimeUw: Long? = null
        var gpuUw: Long? = null
        var memUw: Long? = null
        var mifSramUw: Long? = null
        var socUw: Long? = null
        var bmVoltageUv: Long? = null
        val clusterClocksKhz = LinkedHashMap<String, Int>()
        var gpuClockMhz: Int? = null
        var gpuBusyPercent: Int? = null
        val thermalZones = ArrayList<ThermalZoneReading>()
        var cpuTotalBusyPercent: Float? = null
        val coreBusyPercent = LinkedHashMap<Int, Float>()
        var display: DisplayProbeSample? = null

        for (row in rows.subList(2, rows.lastIndex - 1)) {
            when {
                row.startsWith("meta|") -> {
                    val p = row.split('|')
                    if (p.size >= 3) {
                        mode = p[1].ifBlank { "once" }
                        elapsedUs = p[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    }
                }
                row.startsWith("BATT|") -> {
                    battery = parseBatteryRow(row.removePrefix("BATT|"))
                }
                row.startsWith("RAIL|") -> {
                    val p = row.split('|')
                    if (p.size >= 4) {
                        val uw = p[2].toLongOrNull()?.takeIf { it in 0L..100_000_000L } ?: continue
                        when (p[1]) {
                            "little" -> littleUw = uw
                            "mid_prime" -> midPrimeUw = uw
                            "gpu" -> gpuUw = uw
                            "mem" -> memUw = uw
                            "mif_sram" -> mifSramUw = uw
                            "soc" -> socUw = uw
                        }
                    }
                }
                row.startsWith("REG|") -> {
                    val p = row.split('|')
                    if (p.size >= 3 && p[1] == "vdd_cpucl1_big_mid_uv") {
                        bmVoltageUv = p[2].toLongOrNull()?.takeIf { it in 300_000L..1_500_000L }
                    }
                }
                row.startsWith("CLK|") -> {
                    val p = row.split('|')
                    if (p.size >= 3) {
                        val policy = p[1].trim()
                        val khz = p[2].trim().toIntOrNull()?.takeIf { it in 1..10_000_000 }
                        if (policy.isNotEmpty() && khz != null) {
                            clusterClocksKhz[policy] = khz
                        }
                    }
                }
                row.startsWith("GPU|") -> {
                    for (part in row.removePrefix("GPU|").split('|')) {
                        val eq = part.indexOf('=')
                        if (eq <= 0) continue
                        val k = part.substring(0, eq)
                        val v = part.substring(eq + 1).trim()
                        when (k) {
                            "cur_mhz" -> gpuClockMhz = v.toIntOrNull()?.takeIf { it in 1..5_000 }
                            "busy" -> gpuBusyPercent = v.toIntOrNull()?.takeIf { it in 0..100 }
                        }
                    }
                }
                row.startsWith("TEMP|") -> {
                    val p = row.split('|')
                    if (p.size >= 4) {
                        val kind = when (p[1]) {
                            "CPU" -> ThermalZoneKind.CPU
                            "GPU" -> ThermalZoneKind.GPU
                            "BATTERY" -> ThermalZoneKind.BATTERY
                            "SKIN" -> ThermalZoneKind.SKIN
                            else -> null
                        } ?: continue
                        val name = p[2].trim().takeIf { it.isNotEmpty() } ?: continue
                        val milliC = p[3].trim().toIntOrNull()?.takeIf { it in -40_000..150_000 } ?: continue
                        thermalZones += ThermalZoneReading(kind, name, milliC)
                    }
                }
                row.startsWith("CPU|") -> {
                    for (part in row.removePrefix("CPU|").split('|')) {
                        val eq = part.indexOf('=')
                        if (eq <= 0) continue
                        val k = part.substring(0, eq)
                        val v = part.substring(eq + 1).trim()
                        when (k) {
                            "total" -> cpuTotalBusyPercent = v.toIntOrNull()?.takeIf { it in 0..1000 }?.div(10f)
                            "cores" -> if (v.isNotEmpty()) {
                                for (entry in v.split(',')) {
                                    val colon = entry.indexOf(':')
                                    if (colon <= 0) continue
                                    val idx = entry.substring(0, colon).trim().toIntOrNull()?.takeIf { it in 0..63 } ?: continue
                                    val dpct = entry.substring(colon + 1).trim().toIntOrNull()?.takeIf { it in 0..1000 } ?: continue
                                    coreBusyPercent[idx] = dpct / 10f
                                }
                            }
                        }
                    }
                }
                row.startsWith("DISP|") -> {
                    var panelHz: Int? = null
                    var active: Boolean? = null
                    var width: Int? = null
                    var height: Int? = null
                    var src: String? = null
                    for (part in row.removePrefix("DISP|").split('|')) {
                        val eq = part.indexOf('=')
                        if (eq <= 0) continue
                        val k = part.substring(0, eq)
                        val v = part.substring(eq + 1).trim()
                        when (k) {
                            "panel_hz" -> panelHz = v.toIntOrNull()?.takeIf { it in 1..1000 }
                            "active" -> active = when (v) {
                                "1" -> true
                                "0" -> false
                                else -> null
                            }
                            "w" -> width = v.toIntOrNull()?.takeIf { it > 0 }
                            "h" -> height = v.toIntOrNull()?.takeIf { it > 0 }
                            "src" -> src = v.takeIf { it.isNotEmpty() }
                        }
                    }
                    if (active == false) panelHz = null
                    if (panelHz != null || active != null || src != null) {
                        display = DisplayProbeSample(
                            panelRateHz = panelHz,
                            panelActive = active,
                            width = width,
                            height = height,
                            source = src,
                        )
                    }
                }
            }
        }

        val rails = SocPowerRails(
            littleUw = littleUw,
            midPrimeUw = midPrimeUw,
            gpuUw = gpuUw,
            memUw = memUw,
            mifSramUw = mifSramUw,
            socUw = socUw,
            midPrimeVoltageUv = bmVoltageUv,
        ).takeIf { it.hasAnyRail || it.midPrimeVoltageUv != null }

        return PowerTelemetrySnapshot(
            bootId = boot,
            mode = mode,
            elapsedUs = elapsedUs,
            battery = battery?.takeIf { it.hasAnyData },
            rails = rails,
            clusterPower = buildMap {
                littleUw?.let { put("policy0", ClusterPowerReading(it, PowerMeasureKind.HARDWARE)) }
            },
            gpuPower = gpuUw?.let { ClusterPowerReading(it, PowerMeasureKind.HARDWARE) },
            clusterClocksKhz = clusterClocksKhz,
            gpuClockMhz = gpuClockMhz,
            gpuBusyPercent = gpuBusyPercent,
            thermalZones = thermalZones,
            cpuTotalBusyPercent = cpuTotalBusyPercent,
            coreBusyPercent = coreBusyPercent,
            display = display,
        )
    }

    private fun parseBatteryRow(payload: String): BatteryPowerSample {
        var isSamsung = false
        var level: Int? = null
        var tempDeciC: Int? = null
        var status: String? = null
        var plugged: String? = null
        var speed: String? = null
        var kind: BatteryPowerKind? = null
        var voltUv: Long? = null
        var currUa: Long? = null
        var powerUw: Long? = null
        var inputUw: Long? = null
        var maxUw: Long? = null
        var siop: Int? = null
        var ttf: Int? = null

        for (part in payload.split('|')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val k = part.substring(0, eq)
            val v = part.substring(eq + 1).trim()
            when (k) {
                "samsung" -> isSamsung = v == "1"
                "level" -> level = v.toIntOrNull()?.takeIf { it in 0..100 }
                "temp_dc" -> tempDeciC = v.toIntOrNull()?.takeIf { it in -500..1200 }
                "status" -> status = v.takeIf { it.isNotEmpty() }
                "plugged" -> plugged = v.takeIf { it.isNotEmpty() }
                "speed" -> speed = v.takeIf { it.isNotEmpty() }
                "kind" -> kind = when (v) {
                    "live" -> BatteryPowerKind.LIVE
                    "input" -> BatteryPowerKind.INPUT
                    "negotiated" -> BatteryPowerKind.NEGOTIATED
                    else -> null
                }
                "volt_uv" -> voltUv = v.toLongOrNull()?.takeIf { it in 100_000L..30_000_000L }
                "curr_ua" -> currUa = v.toLongOrNull()?.takeIf { abs(it) <= 50_000_000L }
                "power_uw" -> powerUw = v.toLongOrNull()?.takeIf { abs(it) <= 250_000_000L }
                "input_uw" -> inputUw = v.toLongOrNull()?.takeIf { it in 50_000L..250_000_000L }
                "max_uw" -> maxUw = v.toLongOrNull()?.takeIf { it in 500_000L..250_000_000L }
                "siop" -> siop = v.toIntOrNull()?.takeIf { it in 0..100 }
                "ttf_s" -> ttf = v.toIntOrNull()?.takeIf { it in 1..86_400 }
            }
        }
        return BatteryPowerSample(
            isSamsung = isSamsung,
            level = level,
            tempDeciC = tempDeciC,
            status = status,
            plugged = plugged,
            speed = speed,
            powerKind = kind,
            voltageUv = voltUv,
            currentUa = currUa,
            powerUw = powerUw,
            inputPowerUw = inputUw,
            maxPowerUw = maxUw,
            siopLevel = siop,
            timeToFullSeconds = ttf,
        )
    }
}
