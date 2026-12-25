package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
internal data class FreqQosEntry(
    val policyId: String,
    val limitKhz: Long,
    val holder: String,
)

internal data class ThrottleSignals(
    val fqosEntries: List<FreqQosEntry> = emptyList(),
    val activeTmuCdevs: Map<String, Int> = emptyMap(),
    val ufcMaxLimitKhz: Long? = null,
    val ufcLittleMaxLimitKhz: Long? = null,
    /** Snapdragon: one shared limit drives every cluster and no holder is listed per cluster. */
    val sharedLimitOnly: Boolean = false,
    val gpuDevfreqMax: Long? = null,
    val gpuSiopMax: Long? = null,
    val gpuPmQosMax: Long? = null,
)

internal object ThrottleAttribution {
    private const val UNBOUNDED_LIMIT = 2_000_000_000L
    private const val STOCK_LITTLE_HOLD_KHZ = 1_728_000L

    private val fqosLinePattern = Regex("^\\d+:\\s*(\\d+):\\s*Active\\(([^)]+)\\)")

    /** Fork-free sh snippet for freq-qos-tracer, cooling devices, UFCC and SGPU limits. No-op elsewhere. */
    fun shellSnippet(): String = """
        for _d in 0 4 7; do
            _f="/sys/devices/platform/freq-qos-tracer/domain${'$'}_d/max_limit"
            [ -r "${'$'}_f" ] || continue
            while IFS= read -r _ln; do
                case "${'$'}_ln" in
                    *Active\(*) printf 'FQOS|policy%s|%s\n' "${'$'}_d" "${'$'}_ln" ;;
                esac
            done < "${'$'}_f"
        done
        for _cd in /sys/class/thermal/cooling_device*; do
            [ -d "${'$'}_cd" ] || continue
            _ct=''; _cc=''
            IFS= read -r _ct < "${'$'}_cd/type" 2>/dev/null || continue
            IFS= read -r _cc < "${'$'}_cd/cur_state" 2>/dev/null || continue
            case "${'$'}_cc" in ''|*[!0-9]*) continue ;; esac
            if [ "${'$'}_cc" -gt 0 ]; then
                printf 'CDEV|%s|%s\n' "${'$'}_ct" "${'$'}_cc"
            fi
        done
        if IFS= read -r _v < /sys/devices/platform/exynos-ufcc/ufc/cpufreq_max_limit 2>/dev/null; then
            printf 'UFC_MAX=%s\n' "${'$'}_v"
        elif IFS= read -r _v < /sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit 2>/dev/null; then
            printf 'UFC_MAX=%s\nUFC_SHARED=1\n' "${'$'}_v"
        fi
        if IFS= read -r _v < /sys/devices/platform/exynos-ufcc/ufc/little_max_limit 2>/dev/null; then
            printf 'UFC_LIT=%s\n' "${'$'}_v"
        fi
        if IFS= read -r _v < /sys/kernel/gpu/gpu_siop_max_clock 2>/dev/null; then
            printf 'GPU_SIOP=%s\n' "${'$'}_v"
        fi
        if IFS= read -r _v < /sys/devices/virtual/sec/sec_pm_cpufreq/gpu_freq_max_pm_qos 2>/dev/null; then
            printf 'GPU_PMQOS=%s\n' "${'$'}_v"
        fi
        if IFS= read -r _v < /sys/class/devfreq/16e00000.sgpu/max_freq 2>/dev/null; then
            printf 'GPU_DEVFREQ_MAX=%s\n' "${'$'}_v"
        fi
    """.trimIndent()

    fun parseSignals(raw: String): ThrottleSignals {
        val entries = mutableListOf<FreqQosEntry>()
        val cdevs = linkedMapOf<String, Int>()
        var ufcMax: Long? = null
        var ufcLit: Long? = null
        var shared = false
        var gpuDevfreqMax: Long? = null
        var gpuSiop: Long? = null
        var gpuPmQos: Long? = null

        for (line in raw.lines()) {
            when {
                line.startsWith("FQOS|") -> {
                    val parts = line.split('|', limit = 3)
                    if (parts.size == 3) {
                        val m = fqosLinePattern.find(parts[2].trim())
                        if (m != null) {
                            val freq = m.groupValues[1].toLongOrNull()
                            val holder = m.groupValues[2].trim()
                            if (freq != null && freq > 0L && freq < UNBOUNDED_LIMIT && holder.isNotEmpty()) {
                                entries += FreqQosEntry(parts[1], freq, holder)
                            }
                        }
                    }
                }
                line.startsWith("CDEV|") -> {
                    val parts = line.split('|')
                    val type = parts.getOrNull(1)?.trim().orEmpty()
                    val cur = parts.getOrNull(2)?.trim()?.toIntOrNull() ?: 0
                    if (type.isNotEmpty() && cur > 0) {
                        cdevs[type] = cur
                    }
                }
                line.startsWith("UFC_MAX=") -> {
                    ufcMax = line.removePrefix("UFC_MAX=").trim().toLongOrNull()?.takeIf { it > 0L }
                }
                line == "UFC_SHARED=1" -> shared = true
                line.startsWith("UFC_LIT=") -> {
                    ufcLit = line.removePrefix("UFC_LIT=").trim().toLongOrNull()?.takeIf { it > 0L }
                }
                line.startsWith("GPU_DEVFREQ_MAX=") -> {
                    gpuDevfreqMax = line.removePrefix("GPU_DEVFREQ_MAX=").trim().toLongOrNull()?.takeIf { it > 0L }
                }
                line.startsWith("GPU_SIOP=") -> {
                    gpuSiop = line.removePrefix("GPU_SIOP=").trim().toLongOrNull()?.takeIf { it > 0L }
                }
                line.startsWith("GPU_PMQOS=") -> {
                    gpuPmQos = line.removePrefix("GPU_PMQOS=").trim().toLongOrNull()
                        ?.takeIf { it in 1L until UNBOUNDED_LIMIT }
                }
            }
        }
        return ThrottleSignals(
            fqosEntries = entries,
            activeTmuCdevs = cdevs,
            ufcMaxLimitKhz = ufcMax,
            ufcLittleMaxLimitKhz = ufcLit,
            sharedLimitOnly = shared,
            gpuDevfreqMax = gpuDevfreqMax,
            gpuSiopMax = gpuSiop,
            gpuPmQosMax = gpuPmQos,
        )
    }

    /** Active CPU/GPU cooling devices. Skips thermal-dev-0, whose NPU baseline is cur_state=1, and the ISP. */
    fun activeCpuGpuTmuCdevs(signals: ThrottleSignals): List<String> =
        signals.activeTmuCdevs.keys.filter { type ->
            type != "thermal-dev-0" &&
                type != "thermal-isp-0" &&
                (type.startsWith("thermal-cpufreq-") ||
                    type.startsWith("thermal-gpufreq-") ||
                    type.startsWith("cpufreq-cpu") ||
                    type.startsWith("cpu-cluster") ||
                    type == "gpu" ||
                    type.contains("kgsl"))
        }

    fun classifyClusterLimiter(
        policyId: String,
        hwMaxKhz: Long,
        userTargetMaxKhz: Long?,
        effectiveMaxKhz: Long?,
        signals: ThrottleSignals,
    ): ThrottleLimiter? {
        if (hwMaxKhz <= 0L) return null
        val refKhz = minOf(hwMaxKhz, userTargetMaxKhz?.takeIf { it > 0L } ?: hwMaxKhz)

        // Skip init_freq_qos, which holds the user's own sysfs writes.
        val externalHolders = signals.fqosEntries
            .filter { it.policyId == policyId && !it.holder.startsWith("init_freq_qos") && it.limitKhz < refKhz }

        if (externalHolders.isNotEmpty()) {
            val minLimit = externalHolders.minOf { it.limitKhz }
            val lowestHolders = externalHolders.filter { it.limitKhz == minLimit }
            // On a tie, prefer thermal, AFM or UFCC over a generic entry.
            val primary = lowestHolders.minByOrNull { holderPriority(it.holder) } ?: lowestHolders.first()
            val (agent, severity) = classifyFqosHolder(
                policyId = policyId,
                limitKhz = primary.limitKhz,
                holder = primary.holder,
                ufcMaxLimitKhz = signals.ufcMaxLimitKhz,
                ufcLittleMaxLimitKhz = signals.ufcLittleMaxLimitKhz,
            )
            return ThrottleLimiter(
                agent = agent,
                limitKhz = primary.limitKhz,
                severity = severity,
                detail = primary.holder,
            )
        }

        // Fallback: kernel TMU cooling devices.
        val tmuCdev = when (policyId) {
            "policy0" -> "thermal-cpufreq-0"
            "policy4" -> "thermal-cpufreq-1"
            "policy7" -> "thermal-cpufreq-2"
            else -> null
        }.takeUnless { signals.sharedLimitOnly } ?: "cpufreq-cpu${policyId.removePrefix("policy")}"
        val cdevState = signals.activeTmuCdevs[tmuCdev] ?: 0
        if (cdevState > 0) {
            return ThrottleLimiter(
                agent = appString(R.string.limiter_tmu),
                limitKhz = effectiveMaxKhz?.takeIf { it > 0L },
                severity = ThrottleSeverity.THROTTLED,
                detail = "$tmuCdev state=$cdevState",
            )
        }

        // Fallback: clamped below target with no tracer entry.
        if (effectiveMaxKhz != null && effectiveMaxKhz > 0L && effectiveMaxKhz < refKhz) {
            val ufcActive = when {
                signals.sharedLimitOnly -> signals.ufcMaxLimitKhz != null
                policyId == "policy0" -> (signals.ufcLittleMaxLimitKhz != null && signals.ufcLittleMaxLimitKhz < refKhz) ||
                    (signals.ufcMaxLimitKhz != null && signals.ufcMaxLimitKhz < hwMaxKhz)
                else -> signals.ufcMaxLimitKhz != null && signals.ufcMaxLimitKhz < refKhz
            }
            val agent = if (ufcActive) appString(R.string.limiter_ufcc) else appString(R.string.limiter_kernel_thermal)
            return ThrottleLimiter(
                agent = agent,
                limitKhz = effectiveMaxKhz,
                severity = ThrottleSeverity.THROTTLED,
            )
        }
        return null
    }

    fun classifyGpuLimiter(
        gpu: PerfGpuControl,
        userTargetMax: Long?,
        liveMax: Long?,
        signals: ThrottleSignals,
    ): Pair<Long?, ThrottleLimiter?> {
        val hwMax = gpu.frequencies.maxOrNull() ?: gpu.max
        if (hwMax <= 0L) return liveMax to null
        val refMax = minOf(hwMax, userTargetMax?.takeIf { it > 0L } ?: hwMax)

        val candidates = listOfNotNull(
            liveMax?.takeIf { it > 0L },
            signals.gpuDevfreqMax?.takeIf { it > 0L },
            signals.gpuSiopMax?.takeIf { it > 0L },
            signals.gpuPmQosMax?.takeIf { it > 0L },
        )
        val effectiveMax = candidates.minOrNull() ?: liveMax

        val tmuState = signals.activeTmuCdevs["thermal-gpufreq-0"] ?: 0
        if (tmuState > 0) {
            return effectiveMax to ThrottleLimiter(
                agent = appString(R.string.limiter_tmu),
                limitKhz = effectiveMax,
                severity = ThrottleSeverity.THROTTLED,
                detail = "thermal-gpufreq-0 state=$tmuState",
            )
        }
        val siop = signals.gpuSiopMax
        if (siop != null && siop < refMax) {
            return effectiveMax to ThrottleLimiter(
                agent = appString(R.string.limiter_siop),
                limitKhz = siop,
                severity = ThrottleSeverity.THROTTLED,
                detail = "gpu_siop_max_clock",
            )
        }
        val pmQos = signals.gpuPmQosMax
        if (pmQos != null && pmQos < refMax) {
            return effectiveMax to ThrottleLimiter(
                agent = appString(R.string.limiter_power),
                limitKhz = pmQos,
                severity = ThrottleSeverity.THROTTLED,
                detail = "gpu_freq_max_pm_qos",
            )
        }
        val dfMax = signals.gpuDevfreqMax
        if (dfMax != null && dfMax < refMax) {
            return effectiveMax to ThrottleLimiter(
                agent = appString(R.string.limiter_gpu),
                limitKhz = dfMax,
                severity = ThrottleSeverity.THROTTLED,
                detail = "devfreq max_freq",
            )
        }
        if (effectiveMax != null && effectiveMax < refMax) {
            return effectiveMax to ThrottleLimiter(
                agent = appString(R.string.limiter_hyper),
                limitKhz = effectiveMax,
                severity = ThrottleSeverity.THROTTLED,
            )
        }
        return effectiveMax to null
    }

    private fun holderPriority(holder: String): Int = when {
        holder.startsWith("__cpufreq_cooling_register") || holder.startsWith("thermal_freq_qos_init") -> 0
        holder.startsWith("init_afm_domain") -> 1
        holder.startsWith("ufc_init_freq_qos") -> 2
        holder.startsWith("__sec_pm_cpufreq_register") -> 3
        else -> 4
    }

    private fun classifyFqosHolder(
        policyId: String,
        limitKhz: Long,
        holder: String,
        ufcMaxLimitKhz: Long?,
        ufcLittleMaxLimitKhz: Long?,
    ): Pair<String, ThrottleSeverity> = when {
        holder.startsWith("__cpufreq_cooling_register") || holder.startsWith("thermal_freq_qos_init") ->
            appString(R.string.limiter_tmu) to ThrottleSeverity.THROTTLED
        holder.startsWith("init_afm_domain") ->
            appString(R.string.limiter_afm) to ThrottleSeverity.THROTTLED
        holder.startsWith("ufc_init_freq_qos:1461") &&
            policyId == "policy0" &&
            limitKhz == STOCK_LITTLE_HOLD_KHZ &&
            ufcMaxLimitKhz == null &&
            ufcLittleMaxLimitKhz == null ->
            appString(R.string.limiter_ufcc_hold) to ThrottleSeverity.INFO_HOLD
        holder.startsWith("ufc_init_freq_qos") ->
            appString(R.string.limiter_ufcc) to ThrottleSeverity.THROTTLED
        holder.startsWith("__sec_pm_cpufreq_register") ->
            appString(R.string.limiter_smpl) to ThrottleSeverity.THROTTLED
        holder.startsWith("npu_qos_") ->
            appString(R.string.limiter_npu) to ThrottleSeverity.THROTTLED
        holder.startsWith("pago_fqos_") ->
            appString(R.string.limiter_pago) to ThrottleSeverity.THROTTLED
        else ->
            appString(R.string.limiter_qos) to ThrottleSeverity.THROTTLED
    }
}

object ChargingTelemetryParser {
    fun shellSnippet(): String = """
        _ps=/sys/class/power_supply
        _ac=0; [ -r "${'$'}_ps/ac/online" ] && IFS= read -r _ac < "${'$'}_ps/ac/online" 2>/dev/null
        _usb=0; [ -r "${'$'}_ps/usb/online" ] && IFS= read -r _usb < "${'$'}_ps/usb/online" 2>/dev/null
        _pd=0; [ -r "${'$'}_ps/pd/online" ] && IFS= read -r _pd < "${'$'}_ps/pd/online" 2>/dev/null
        _wls=0; [ -r "${'$'}_ps/wireless/online" ] && IFS= read -r _wls < "${'$'}_ps/wireless/online" 2>/dev/null
        _ct=''; [ -r "${'$'}_ps/battery/charge_type" ] && IFS= read -r _ct < "${'$'}_ps/battery/charge_type" 2>/dev/null
        if [ -r "${'$'}_ps/battery/charging_type" ]; then
            IFS= read -r _protocol < "${'$'}_ps/battery/charging_type"
            case "${'$'}_protocol" in PDIC_APDO) _ct='USB PD PPS' ;; PDIC) _ct='USB PD' ;; esac
        fi
        _siop=''; [ -r "${'$'}_ps/battery/siop_level" ] && IFS= read -r _siop < "${'$'}_ps/battery/siop_level" 2>/dev/null
        _cnow=''; [ -r "${'$'}_ps/battery/current_now" ] && IFS= read -r _cnow < "${'$'}_ps/battery/current_now" 2>/dev/null
        _cua=''; [ -r "${'$'}_ps/battery/batt_current_ua_now" ] && IFS= read -r _cua < "${'$'}_ps/battery/batt_current_ua_now"
        _bt=''; [ -r "${'$'}_ps/battery/temp" ] && IFS= read -r _bt < "${'$'}_ps/battery/temp" 2>/dev/null
        _lrp=''; [ -r "${'$'}_ps/battery/lrp" ] && IFS= read -r _lrp < "${'$'}_ps/battery/lrp" 2>/dev/null
        _btt=''; [ -r "${'$'}_ps/battery/batt_temp_test" ] && IFS= read -r _btt < "${'$'}_ps/battery/batt_temp_test" 2>/dev/null
        printf 'CHG|ac=%s|usb=%s|pd=%s|wls=%s|type=%s|siop=%s|cnow=%s|cua=%s|temp=%s|lrp=%s|btt=%s\n' \
            "${'$'}_ac" "${'$'}_usb" "${'$'}_pd" "${'$'}_wls" "${'$'}_ct" "${'$'}_siop" "${'$'}_cnow" "${'$'}_cua" "${'$'}_bt" "${'$'}_lrp" "${'$'}_btt"
        if [ -r "${'$'}_ps/battery/voter_status" ]; then
            while IFS= read -r _vl || [ -n "${'$'}_vl" ]; do
                case "${'$'}_vl" in
                    "ICL: voter="*|"FCC: voter="*|"ICL: VOTER_"*|"FCC: VOTER_"*)
                        printf 'CHGVOTER|%s\n' "${'$'}_vl" ;;
                esac
            done < "${'$'}_ps/battery/voter_status" 2>/dev/null
        fi
    """.trimIndent()

    fun parse(raw: String): BatteryChargingTelemetry? {
        var online = false
        var chargeType: String? = null
        var siopLevel: Int? = null
        var currentNowMa: Int? = null
        var batteryTempC: Float? = null
        var lrpTempC: Float? = null
        var lrpTest = 0
        var inputOwner: String? = null
        var chargeOwner: String? = null
        var iclMa: Int? = null
        var fccMa: Int? = null
        var lrpVoterActive = false
        val voters = linkedSetOf<String>()
        var sawLine = false

        val summaryRegex = Regex("""^(ICL|FCC):\s+voter=([A-Za-z0-9_]+)\s+type=\S+\s+v=(\d+)""")
        val detailRegex = Regex("""^(ICL|FCC):\s+(VOTER_[A-Z0-9_]+):\s+en=1\s+v=(\d+)""")

        for (line in raw.lineSequence()) {
            if (line.startsWith("CHG|")) {
                sawLine = true
                var ac = false
                var usb = false
                var pd = false
                var wls = false
                for (part in line.removePrefix("CHG|").split('|')) {
                    val eq = part.indexOf('=')
                    if (eq <= 0) continue
                    val k = part.substring(0, eq)
                    val v = part.substring(eq + 1).trim()
                    when (k) {
                        "ac" -> ac = v == "1"
                        "usb" -> usb = v == "1"
                        "pd" -> pd = v == "1"
                        "wls" -> wls = v == "1"
                        "type" -> if (v.isNotEmpty() && v != "N/A") chargeType = v
                        "siop" -> siopLevel = v.toIntOrNull()
                        "cnow" -> v.toIntOrNull()?.let { rawCur ->
                            currentNowMa = if (kotlin.math.abs(rawCur) >= 20_000) rawCur / 1000 else rawCur
                        }
                        "cua" -> v.toIntOrNull()?.let { currentNowMa = it / 1000 }
                        "temp" -> v.toIntOrNull()?.let { batteryTempC = it / 10f }
                        "lrp" -> v.toIntOrNull()?.let { lrpTempC = it / 10f }
                        "btt" -> {
                            val fields = v.split(Regex("""\s+""")).filter { it.isNotEmpty() }
                            lrpTest = fields.getOrNull(6)?.toIntOrNull() ?: 0
                        }
                    }
                }
                online = ac || usb || pd || wls
            } else if (line.startsWith("CHGVOTER|")) {
                sawLine = true
                val body = line.removePrefix("CHGVOTER|").trim()
                val summary = summaryRegex.find(body)
                if (summary != null) {
                    val axis = summary.groupValues[1]
                    val winner = summary.groupValues[2]
                    val valueMa = summary.groupValues[3].toIntOrNull()
                    if (axis == "ICL") {
                        iclMa = valueMa
                        inputOwner = winner.takeUnless { it == "None" }
                    } else {
                        fccMa = valueMa
                        chargeOwner = winner.takeUnless { it == "None" }
                    }
                    if (winner != "None") {
                        voters.add(winner)
                        if (winner == "VOTER_LRP_TEMP") lrpVoterActive = true
                    }
                } else {
                    val detail = detailRegex.find(body)
                    if (detail != null) {
                        val name = detail.groupValues[2]
                        if (name == "VOTER_LRP_TEMP") lrpVoterActive = true
                        if (name == "VOTER_LRP_TEMP" || name == "VOTER_SIOP" ||
                            name == "VOTER_CHG_TEMP" || name == "VOTER_MIX_LIMIT" ||
                            name == "VOTER_BAT_TEMP") {
                            voters.add(name)
                        }
                    }
                }
            }
        }
        if (!sawLine) return null
        return BatteryChargingTelemetry(
            online = online,
            chargeType = chargeType,
            iclMa = iclMa,
            fccMa = fccMa,
            siopLevel = siopLevel,
            currentNowMa = currentNowMa,
            lrpTempC = lrpTempC,
            lrpTest = lrpTest,
            batteryTempC = batteryTempC,
            lrpVoterActive = lrpVoterActive,
            activeVoters = voters.toList(),
            inputLimitOwner = inputOwner,
            chargeLimitOwner = chargeOwner,
        )
    }
}
