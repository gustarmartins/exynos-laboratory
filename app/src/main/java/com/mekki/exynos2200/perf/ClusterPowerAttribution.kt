package com.mekki.exynos2200.perf

import kotlin.math.roundToLong

data class EmsStaticTable(
    val tempsC: List<Int>,
    val rows: List<Pair<Int, List<Int>>>,
) {
    /** Bilinear interpolation of per-core static leakage (mW) for (voltageMv, tempC). */
    fun lookupMw(voltageMv: Double, tempC: Double): Double {
        if (tempsC.isEmpty() || rows.isEmpty()) return 0.0
        val col = bracket(tempsC.map { it.toDouble() }, tempC)
        val row = bracket(rows.map { it.first.toDouble() }, voltageMv)
        val r0 = rows[row.i0].second
        val r1 = rows[row.i1].second
        if (col.i1 >= r0.size || col.i1 >= r1.size) return 0.0
        val top = r0[col.i0] + (r0[col.i1] - r0[col.i0]) * col.t
        val bot = r1[col.i0] + (r1[col.i1] - r1[col.i0]) * col.t
        return (top + (bot - top) * row.t).coerceAtLeast(0.0)
    }

    private data class Bracket(val i0: Int, val i1: Int, val t: Double)

    private fun bracket(axis: List<Double>, value: Double): Bracket {
        if (axis.size == 1 || value <= axis.first()) return Bracket(0, 0, 0.0)
        if (value >= axis.last()) return Bracket(axis.lastIndex, axis.lastIndex, 0.0)
        for (i in 0 until axis.lastIndex) {
            val a = axis[i]
            val b = axis[i + 1]
            if (value in a..b && b > a) {
                return Bracket(i, i + 1, (value - a) / (b - a))
            }
        }
        return Bracket(axis.lastIndex, axis.lastIndex, 0.0)
    }
}

/** Kernel EMS energy & static power tables (/sys/kernel/ems/ems_{energy,static_power}_table). */
data class EmsEnergyModel(
    val dynamicPowerMw: Map<String, List<Int>> = emptyMap(),
    val staticTables: Map<String, EmsStaticTable> = emptyMap(),
) {
    val isAvailable: Boolean get() = dynamicPowerMw.isNotEmpty()

    /** Looks up per-core dynamic power (mW at 100% load) for a cluster OPP frequency. */
    fun dynamicMw(policyId: String, freqKhz: Long, frequenciesKhz: List<Long>): Double? {
        val table = dynamicPowerMw[policyId] ?: return null
        if (table.isEmpty() || frequenciesKhz.isEmpty()) return null
        if (table.size == frequenciesKhz.size) {
            val exact = frequenciesKhz.indexOf(freqKhz)
            if (exact >= 0) return table[exact].toDouble()
            val nearest = frequenciesKhz.indices.minByOrNull { kotlin.math.abs(frequenciesKhz[it] - freqKhz) } ?: 0
            return table[nearest].toDouble()
        }
        val minF = frequenciesKhz.first().toDouble()
        val maxF = frequenciesKhz.last().toDouble()
        if (maxF <= minF) return table.last().toDouble()
        val frac = ((freqKhz - minF) / (maxF - minF)).coerceIn(0.0, 1.0)
        val pos = frac * table.lastIndex
        val i0 = pos.toInt().coerceIn(0, table.lastIndex)
        val i1 = (i0 + 1).coerceAtMost(table.lastIndex)
        val t = pos - i0
        return table[i0] + (table[i1] - table[i0]) * t
    }
}

object ClusterPowerAttribution {
    private val energyHeader = Regex("""^\[Energy Table:\s*cpu(\d+)]""")
    private val dynPowerRegex = Regex("""dyn-power\s*=\s*(\d+)""")
    private val staticHeader = Regex("""^\[cpu(\d+)]""")
    private val tempRegex = Regex("""(\d+)\s*℃""")
    private val voltRowRegex = Regex("""^\s*(\d+)\s*mV\s+(.+)$""")

    fun shellSnippet(): String = """
        if [ -r /sys/kernel/ems/ems_energy_table ]; then
            printf '%s\n' '===EMS_ENERGY==='
            cat /sys/kernel/ems/ems_energy_table 2>/dev/null
        fi
        if [ -r /sys/kernel/ems/ems_static_power_table ]; then
            printf '%s\n' '===EMS_STATIC==='
            cat /sys/kernel/ems/ems_static_power_table 2>/dev/null
        fi
    """.trimIndent()

    fun parseEmsTables(energyRaw: String?, staticRaw: String?): EmsEnergyModel? {
        val dyn = linkedMapOf<String, MutableList<Int>>()
        var currentPolicy: String? = null
        if (!energyRaw.isNullOrBlank()) {
            for (line in energyRaw.lineSequence()) {
                val trimmed = line.trim()
                val header = energyHeader.find(trimmed)
                if (header != null) {
                    val policy = "policy${header.groupValues[1]}"
                    currentPolicy = policy
                    dyn.getOrPut(policy) { mutableListOf() }
                    continue
                }
                if (trimmed.startsWith("[")) {
                    currentPolicy = null
                    continue
                }
                val policy = currentPolicy ?: continue
                val m = dynPowerRegex.find(trimmed) ?: continue
                m.groupValues[1].toIntOrNull()?.let { dyn[policy]?.add(it) }
            }
        }

        val sta = linkedMapOf<String, EmsStaticTable>()
        if (!staticRaw.isNullOrBlank()) {
            var policy: String? = null
            var temps = emptyList<Int>()
            var rows = mutableListOf<Pair<Int, List<Int>>>()
            fun flush() {
                val p = policy
                if (p != null && temps.isNotEmpty() && rows.isNotEmpty()) {
                    sta[p] = EmsStaticTable(temps, rows.toList())
                }
                temps = emptyList()
                rows = mutableListOf()
            }
            for (line in staticRaw.lineSequence()) {
                val trimmed = line.trim()
                val header = staticHeader.find(trimmed)
                if (header != null) {
                    flush()
                    policy = "policy${header.groupValues[1]}"
                    continue
                }
                if (policy == null) continue
                val foundTemps = tempRegex.findAll(trimmed).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
                if (foundTemps.size >= 3) {
                    temps = foundTemps
                    continue
                }
                val vr = voltRowRegex.find(line)
                if (vr != null && temps.isNotEmpty()) {
                    val mv = vr.groupValues[1].toIntOrNull() ?: continue
                    val vals = vr.groupValues[2].trim().split(Regex("""\s+""")).mapNotNull { it.toIntOrNull() }
                    if (vals.size >= temps.size) {
                        rows.add(mv to vals.take(temps.size))
                    }
                }
            }
            flush()
        }

        val cleanDyn = dyn.filterValues { it.isNotEmpty() }.mapValues { it.value.toList() }
        if (cleanDyn.isEmpty() && sta.isEmpty()) return null
        return EmsEnergyModel(cleanDyn, sta)
    }

    /**
     * Maps hardware PMIC power rails onto CPU clusters and GPU:
     * - LITTLE (`policy0`) and GPU (`Xclipse 920`) use direct dedicated hardware rails.
     * - Mid (`policy4`) and Prime (`policy7`) share `vdd_cpucl1_big_mid` (PM25 CH5 [0x08]).
     *   Their per-cluster W is partitioned from the exact hardware rail using the kernel's
     *   EMS dynamic + static energy tables weighted by live per-core busy% and temperature,
     *   strictly conserving `mid + prime == mid_prime` and marked as SHARED_RAIL_ESTIMATE.
     */
    fun attribute(
        snapshot: PowerTelemetrySnapshot,
        clusters: List<PerfCluster>,
        clusterCurrentKhz: Map<String, Long>,
        coreUsage: Map<Int, Double>,
        coreOnline: Map<Int, Boolean>,
        thermal: HardwareThermalSnapshot?,
        ems: EmsEnergyModel?,
    ): PowerTelemetrySnapshot {
        val rails = snapshot.rails ?: return snapshot
        val map = LinkedHashMap<String, ClusterPowerReading>()

        rails.littleUw?.let { uw ->
            map["policy0"] = ClusterPowerReading(uw, PowerMeasureKind.HARDWARE)
        }

        val bmUw = rails.midPrimeUw
        val midCluster = clusters.firstOrNull { it.id == "policy4" }
        val primeCluster = clusters.firstOrNull { it.id == "policy7" }
        if (bmUw != null && midCluster != null && primeCluster != null) {
            val midCores = parseCores(midCluster.cores).ifEmpty { listOf(4, 5, 6) }
            val primeCores = parseCores(primeCluster.cores).ifEmpty { listOf(7) }
            val hasCoreUsage = midCores.any { it in coreUsage } || primeCores.any { it in coreUsage }

            if (hasCoreUsage) {
                val midFreq = clusterCurrentKhz["policy4"] ?: midCluster.currentKhz
                val primeFreq = clusterCurrentKhz["policy7"] ?: primeCluster.currentKhz
                val voltageMv = (rails.midPrimeVoltageUv ?: estimateSharedRailUv(midFreq, primeFreq)) / 1000.0
                val midTempC = thermal?.temperatures?.firstOrNull { it.name.equals("MID", ignoreCase = true) }
                    ?.milliC?.div(1000.0)
                    ?: thermal?.temperature("CPU")?.div(1000.0)
                    ?: 45.0
                val primeTempC = thermal?.temperatures?.firstOrNull { it.name.equals("BIG", ignoreCase = true) }
                    ?.milliC?.div(1000.0)
                    ?: thermal?.temperature("CPU")?.div(1000.0)
                    ?: 45.0

                val wMid = clusterWeight(
                    policyId = "policy4",
                    cores = midCores,
                    freqKhz = midFreq,
                    frequenciesKhz = midCluster.frequenciesKhz,
                    coreUsage = coreUsage,
                    coreOnline = coreOnline,
                    voltageMv = voltageMv,
                    tempC = midTempC,
                    ems = ems,
                    fallbackScale = 1.0,
                )
                val wPrime = clusterWeight(
                    policyId = "policy7",
                    cores = primeCores,
                    freqKhz = primeFreq,
                    frequenciesKhz = primeCluster.frequenciesKhz,
                    coreUsage = coreUsage,
                    coreOnline = coreOnline,
                    voltageMv = voltageMv,
                    tempC = primeTempC,
                    ems = ems,
                    fallbackScale = 1.52,
                )
                val totalWeight = wMid + wPrime
                if (totalWeight > 0.0) {
                    val midUw = (bmUw * (wMid / totalWeight)).roundToLong().coerceIn(0L, bmUw)
                    val primeUw = bmUw - midUw
                    map["policy4"] = ClusterPowerReading(
                        microWatts = midUw,
                        kind = PowerMeasureKind.SHARED_RAIL_ESTIMATE,
                        sharedRailUw = bmUw,
                    )
                    map["policy7"] = ClusterPowerReading(
                        microWatts = primeUw,
                        kind = PowerMeasureKind.SHARED_RAIL_ESTIMATE,
                        sharedRailUw = bmUw,
                    )
                }
            }
        }

        val gpuReading = rails.gpuUw?.let { ClusterPowerReading(it, PowerMeasureKind.HARDWARE) }
        return snapshot.copy(clusterPower = map, gpuPower = gpuReading)
    }

    private fun clusterWeight(
        policyId: String,
        cores: List<Int>,
        freqKhz: Long,
        frequenciesKhz: List<Long>,
        coreUsage: Map<Int, Double>,
        coreOnline: Map<Int, Boolean>,
        voltageMv: Double,
        tempC: Double,
        ems: EmsEnergyModel?,
        fallbackScale: Double,
    ): Double {
        val onlineCores = cores.filter { coreOnline[it] != false }
        if (onlineCores.isEmpty()) return 0.0
        val busySum = onlineCores.sumOf { core -> ((coreUsage[core] ?: 0.0) / 100.0).coerceIn(0.0, 1.0) }
        val dynPerCore = ems?.dynamicMw(policyId, freqKhz, frequenciesKhz)
            ?: fallbackDynamicMw(freqKhz, voltageMv, fallbackScale)
        val staPerCore = ems?.staticTables?.get(policyId)?.lookupMw(voltageMv, tempC)
            ?: (35.0 * fallbackScale)
        return (dynPerCore * busySum) + (staPerCore * onlineCores.size)
    }

    private fun fallbackDynamicMw(freqKhz: Long, voltageMv: Double, scale: Double): Double {
        val fGhz = (freqKhz.coerceAtLeast(400_000L) / 1_000_000.0)
        val v = (voltageMv / 1000.0).coerceIn(0.5, 1.2)
        return 520.0 * scale * fGhz * v * v
    }

    private fun estimateSharedRailUv(midFreqKhz: Long, primeFreqKhz: Long): Long {
        val peak = maxOf(midFreqKhz, primeFreqKhz)
        return when {
            peak >= 2_700_000L -> 950_000L
            peak >= 2_400_000L -> 860_000L
            peak >= 2_000_000L -> 760_000L
            peak >= 1_500_000L -> 680_000L
            else -> 600_000L
        }
    }

    private fun parseCores(raw: String): List<Int> =
        raw.trim().split(Regex("""\s+""")).mapNotNull { it.toIntOrNull() }
}
