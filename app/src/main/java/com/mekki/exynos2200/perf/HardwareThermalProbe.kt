package com.mekki.exynos2200.perf

import java.util.Locale

data class HardwareTemperature(val kind: String, val name: String, val milliC: Long)

data class HalCoolingDevice(val type: Int, val name: String, val value: Long)

data class HardwareThermalSnapshot(
    val boot: String,
    val temperatures: List<HardwareTemperature>,
    val thermalStatus: Int?,
    val halCoolingDevices: List<HalCoolingDevice> = emptyList(),
    val halSkinSeverity: Int? = null,
    val samsungInstallDelayMs: Int? = null,
) {
    fun temperature(kind: String): Long? = temperatures.filter { it.kind == kind }.maxOfOrNull { it.milliC }
    val mitigationActive: Boolean
        get() = thermalStatus?.let { it >= 1 } == true || halCoolingDevices.any { it.value > 0L }
    val strongWarning: Boolean get() = thermalStatus?.let { it >= 2 } == true
}

object HardwareThermalProbe {
    private val bootPattern = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private val token = Regex("[A-Za-z0-9_.-]{1,96}")
    private val kinds = setOf("CPU", "GPU", "BATTERY", "SKIN")

    fun command(includeHal: Boolean = true): String {
        val halRead = if (includeHal) {
            """
            delay_ms=${'$'}(getprop dev.ssrm.app.install.standby 2>/dev/null)
            case "${'$'}delay_ms" in
                -1) printf 'install_delay|0\n' ;;
                ''|*[!0-9]*) ;;
                *) printf 'install_delay|%s\n' "${'$'}delay_ms" ;;
            esac
            if hal=${'$'}(timeout 2 dumpsys thermalservice 2>/dev/null); then
                printf '%s\n' "${'$'}hal" | awk '
                    /^Thermal Status: [0-6]${'$'}/ { print "status|" ${'$'}3 }
                    /^Cached temperatures:/ { section="cached"; next }
                    /^Current temperatures from HAL:/ { section="temp"; next }
                    /^Current cooling devices from HAL:/ { section="cdev"; next }
                    /^Current cooling devices/ { section="cdev"; next }
                    /^[A-Z][A-Za-z ]+:/ && section != "" { section="" }
                    section=="temp" && /Temperature\{/ { print "hal|" ${'$'}0 }
                    section=="cached" && /Temperature\{/ { print "hal_cached|" ${'$'}0 }
                    section=="cdev" && /CoolingDevice\{/ { print "halcdev|" ${'$'}0 }
                '
            fi
            """.trimIndent()
        } else {
            ""
        }
        return """
            IFS= read -r boot_before < /proc/sys/kernel/random/boot_id || exit 1
            printf '%s\n' EXYNOS_THERMAL_V1 "boot|${'$'}boot_before"
            count=0
            value=''
            if IFS= read -r value < /sys/class/power_supply/battery/temp 2>/dev/null; then
                case "${'$'}value" in ''|*[!0-9-]*) ;; *)
                    if [ "${'$'}value" -ge -500 ] && [ "${'$'}value" -le 2000 ]; then
                        printf 'sensor|BATTERY|battery|%s\n' "${'$'}((value * 100))"
                        count=${'$'}((count + 1))
                    fi ;;
                esac
            fi
            seen=0
            for z in /sys/class/thermal/thermal_zone*; do
                seen=${'$'}((seen + 1))
                [ "${'$'}seen" -le 256 ] || break
                name=''; value=''; kind=''
                IFS= read -r name < "${'$'}z/type" 2>/dev/null || continue
                case "${'$'}name" in ''|*[!A-Za-z0-9_.-]*) continue ;; esac
                case "${'$'}name" in
                    BIG|MID|LITTLE|cpu*|CPU*|cluster*|CLUSTER*) kind=CPU ;;
                    G3D|gpu*|GPU*|gpuss*|GPUSS*|kgsl*|KGSL*) kind=GPU ;;
                    battery*|BATTERY*) kind=BATTERY ;;
                    skin*|SKIN*|virtual-skin*|virtual_skin*|VIRTUAL-SKIN*|VIRTUAL_SKIN*|shell_front*|shell-front*|shell_back*|shell-back*|shell_frame*|shell-frame*|tskin*|TSKIN*|soc_skin*|soc-skin*|surface_therm*|surface-therm*|case_therm*|case-therm*|back_temp*|front_temp*|quiet_therm*|quiet-therm*|board_therm*|board-therm*|sys_therm*|sys-therm*|xo_therm*|xo-therm*) kind=SKIN ;;
                    *) continue ;;
                esac
                IFS= read -r value < "${'$'}z/temp" 2>/dev/null || continue
                case "${'$'}value" in ''|*[!0-9-]*) continue ;; esac
                if [ "${'$'}value" -ge -50000 ] && [ "${'$'}value" -le 200000 ]; then
                    printf 'sensor|%s|%s|%s\n' "${'$'}kind" "${'$'}name" "${'$'}value"
                    count=${'$'}((count + 1))
                fi
            done
            printf 'sensors_end|%s\n' "${'$'}count"
            $halRead
            IFS= read -r boot_after < /proc/sys/kernel/random/boot_id || exit 1
            [ "${'$'}boot_before" = "${'$'}boot_after" ] || exit 1
            printf '%s\n' "end|${'$'}boot_after" EXYNOS_THERMAL_END
        """.trimIndent()
    }

    private val halTemperature = Regex(
        "Temperature\\{mValue=([-+0-9.eE]+), mType=([0-9]+), mName=([^,}]+), mStatus=([0-6])\\}",
    )

    private val halCooling = Regex(
        "CoolingDevice\\{mValue=([-+0-9]+), mType=([0-9]+), mName=([^,}]+)\\}",
    )

    fun parse(raw: String): HardwareThermalSnapshot? {
        if (raw.length > 64 * 1024) return null
        val rows = raw.trim().lines()
        if (rows.size !in 5..768 || rows.first() != "EXYNOS_THERMAL_V1" || rows.last() != "EXYNOS_THERMAL_END") {
            return null
        }
        val boot = rows[1].removePrefix("boot|")
        if (!rows[1].startsWith("boot|") || !bootPattern.matches(boot) || rows[rows.lastIndex - 1] != "end|$boot") {
            return null
        }
        val temperatures = mutableListOf<HardwareTemperature>()
        val hal = mutableListOf<HardwareTemperature>()
        val halCached = mutableListOf<HardwareTemperature>()
        val halCdevs = mutableListOf<HalCoolingDevice>()
        var count: Int? = null
        var status: Int? = null
        var skinSeverity: Int? = null
        var installDelay: Int? = null
        for (row in rows.subList(2, rows.lastIndex - 1)) {
            val parts = row.split('|')
            when (parts.first()) {
                "sensor" -> {
                    if (count != null || parts.size != 4 || parts[1] !in kinds || !token.matches(parts[2])) return null
                    val value = parts[3].toLongOrNull()?.takeIf { it in -50000L..200000L } ?: return null
                    temperatures += HardwareTemperature(parts[1], parts[2], value)
                }
                "sensors_end" -> {
                    if (parts.size != 2 || count != null) return null
                    count = parts[1].toIntOrNull() ?: return null
                    if (count != temperatures.size) return null
                }
                "install_delay" -> {
                    if (count == null || parts.size != 2) return null
                    installDelay = parts[1].toIntOrNull()?.takeIf { it >= 0 }
                }
                "status" -> {
                    if (count == null || status != null || parts.size != 2) return null
                    status = parts[1].toIntOrNull()?.takeIf { it in 0..6 } ?: return null
                }
                "hal", "hal_cached" -> {
                    if (count == null) return null
                    val match = halTemperature.find(row) ?: continue
                    val kind = when (match.groupValues[2]) {
                        "0" -> "CPU"; "1" -> "GPU"; "2" -> "BATTERY"; "3" -> "SKIN"; else -> continue
                    }
                    val degrees = match.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() && it in -50.0..200.0 }
                        ?: continue
                    if (kind == "SKIN") skinSeverity = maxOf(skinSeverity ?: 0, match.groupValues[4].toInt())
                    val reading = HardwareTemperature(kind, match.groupValues[3].trim().take(96), (degrees * 1000).toLong())
                    if (parts.first() == "hal") hal += reading else halCached += reading
                }
                "halcdev" -> {
                    if (count == null) return null
                    val match = halCooling.find(row) ?: continue
                    val value = match.groupValues[1].toLongOrNull() ?: continue
                    val type = match.groupValues[2].toIntOrNull() ?: continue
                    val name = match.groupValues[3].trim().take(96)
                    if (name.isNotEmpty()) halCdevs += HalCoolingDevice(type = type, name = name, value = value)
                }
                else -> return null
            }
        }
        if (count == null) return null
        val effectiveHal = hal.ifEmpty { halCached }
        val halSkin = selectPreferredSkin(effectiveHal.filter { it.kind == "SKIN" })
        if (halSkin != null) {
            // Android Thermal HAL TYPE_SKIN is the OEM's authoritative calibrated skin estimate
            // (e.g., Samsung SKIN on S23 FE/S23U, Pixel VIRTUAL-SKIN, Xiaomi shell_back), so prefer
            // it over raw sysfs board proxies like xo-therm when available.
            temperatures.removeAll { it.kind == "SKIN" }
            temperatures += halSkin
        } else {
            val sysfsSkin = selectPreferredSkin(temperatures.filter { it.kind == "SKIN" })
            if (sysfsSkin != null) {
                temperatures.removeAll { it.kind == "SKIN" }
                temperatures += sysfsSkin
            }
        }
        kinds.forEach { kind ->
            if (kind != "SKIN" && temperatures.none { it.kind == kind }) {
                temperatures += effectiveHal.filter { it.kind == kind }.distinct()
            }
        }
        return HardwareThermalSnapshot(boot, temperatures, status, halCdevs.distinct(), skinSeverity, installDelay)
    }

    private fun selectPreferredSkin(candidates: List<HardwareTemperature>): HardwareTemperature? {
        if (candidates.isEmpty()) return null
        val valid = candidates.filter { it.milliC in -30_000L..120_000L }
        if (valid.isEmpty()) return null
        val nonZero = valid.filterNot { it.milliC == 0L }
        val pool = nonZero.ifEmpty { valid }
        var bestPriority = Int.MAX_VALUE
        var best: HardwareTemperature? = null
        for (entry in pool) {
            val prio = PowerTelemetrySnapshot.skinZonePriority(entry.name)
            if (prio < bestPriority || (prio == bestPriority && (best == null || entry.milliC > best.milliC))) {
                bestPriority = prio
                best = entry
            }
        }
        return best
    }
}

internal fun hardwareTemperatureText(value: Long?): String = value?.let {
    String.format(Locale.ROOT, "%.1f °C", it / 1000.0)
} ?: "—"
