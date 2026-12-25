package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
data class PriorityInteractionRow(
    val cols: List<String>,
    val highlighted: Boolean = false,
    val warning: Boolean = false,
)

data class PriorityInteractionNotice(
    val chipText: String,
    val detailText: String,
    val headers: List<String>,
    val rows: List<PriorityInteractionRow>,
    val isWarning: Boolean = true,
)

data class PriorityInteractionStrings(
    val cpuChip: (little: String, mid: String, big: String) -> String = { l, m, b -> appString(R.string.priority_interaction_cpu_chip, l, m, b) },
    val cpuDetail: (selected: String) -> String = { s -> appString(R.string.priority_interaction_cpu_detail, s) },
    val cpuDetailLittleHint: (minVfreq: String, hwMax: String) -> String = { v, h -> appString(R.string.priority_interaction_cpu_detail_little_hint, v, h) },
    val hdrPriority: String = appString(R.string.priority_interaction_hdr_priority),
    val hdrLittle: String = appString(R.string.priority_interaction_hdr_little),
    val hdrMid: String = appString(R.string.priority_interaction_hdr_mid),
    val hdrBig: String = appString(R.string.priority_interaction_hdr_big),
    val littleChip: (little: String, cpuPrio: String) -> String = { l, c -> appString(R.string.priority_interaction_little_chip, l, c) },
    val littleDetail: (cpuPrio: String, little: String) -> String = { c, l -> appString(R.string.priority_interaction_little_detail, c, l) },
    val littleDetailHint: (minVfreq: String, hwMax: String) -> String = { v, h -> appString(R.string.priority_interaction_little_detail_hint, v, h) },
    val hdrCpuPriority: String = appString(R.string.priority_interaction_hdr_cpu_priority),
    val hdrLittleMax: String = appString(R.string.priority_interaction_hdr_little_max),
    val hdrEffect: String = appString(R.string.priority_interaction_hdr_effect),
    val statusActiveCap: String = appString(R.string.priority_interaction_status_active_cap),
    val statusFullHeadroom: String = appString(R.string.priority_interaction_status_full_headroom),
    val statusCapped: String = appString(R.string.priority_interaction_status_capped),
    val gpuChip: (eff: String) -> String = { e -> appString(R.string.priority_interaction_gpu_chip, e) },
    val gpuChipMax: (v: String) -> String = { v -> appString(R.string.priority_interaction_gpu_chip_max, v) },
    val gpuChipMin: (v: String) -> String = { v -> appString(R.string.priority_interaction_gpu_chip_min, v) },
    val gpuChipSiop: (v: String) -> String = { v -> appString(R.string.priority_interaction_gpu_chip_siop, v) },
    val gpuChipPmQos: (v: String) -> String = { v -> appString(R.string.priority_interaction_gpu_chip_pmqos, v) },
    val gpuDetail: String = appString(R.string.priority_interaction_gpu_detail),
    val hdrSource: String = appString(R.string.priority_interaction_hdr_source),
    val hdrClock: String = appString(R.string.priority_interaction_hdr_clock),
    val srcGpuPriority: String = appString(R.string.priority_interaction_src_gpu_priority),
    val srcGpuMax: String = appString(R.string.priority_interaction_src_gpu_max),
    val srcGpuMin: String = appString(R.string.priority_interaction_src_gpu_min),
    val srcGpuSiop: String = appString(R.string.priority_interaction_src_gpu_siop),
    val srcGpuPmQos: String = appString(R.string.priority_interaction_src_gpu_pmqos),
    val srcEffectiveMax: String = appString(R.string.priority_interaction_src_effective_max),
    val effCapsClockMax: String = appString(R.string.priority_interaction_eff_caps_clock_max),
    val effWorkerCeiling: String = appString(R.string.priority_interaction_eff_worker_ceiling),
    val effLimitedByPriority: String = appString(R.string.priority_interaction_eff_limited_by_priority),
    val effConfigured: String = appString(R.string.priority_interaction_eff_configured),
    val effAbovePriority: String = appString(R.string.priority_interaction_eff_above_priority),
    val effActiveThermalCap: String = appString(R.string.priority_interaction_eff_active_thermal_cap),
    val effActiveFrameworkCap: String = appString(R.string.priority_interaction_eff_active_framework_cap),
    val effHigherThanPriority: String = appString(R.string.priority_interaction_eff_higher_than_priority),
    val effLowestActiveCap: String = appString(R.string.priority_interaction_eff_lowest_active_cap),
)

object PriorityInteractionAnalyzer {

    internal fun parseUfcMaxTable(raw: String): List<UfcMaxRow> {
        if (raw.isBlank()) return emptyList()
        // Snapdragon's cpufreq_limit prints the table as "selector prime gold silver".
        val vtable = raw.lines().mapNotNull { line ->
            line.trim().takeIf { it.startsWith("VTABLE=") }?.removePrefix("VTABLE=")
                ?.split(' ')?.mapNotNull(String::toLongOrNull)?.takeIf { it.size == 4 && it.all { v -> v > 0L } }
                ?.let { (selector, prime, gold, silver) -> UfcMaxRow(selector, littleMaxKhz = silver, midMaxKhz = gold, bigMaxKhz = prime) }
        }
        if (vtable.isNotEmpty()) return vtable.sortedByDescending { it.vfreqKhz }
        var order = listOf("vfreq", "big", "mid", "lit")
        var colCount = 0
        var tableHex = ""
        for (line in raw.lines()) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("ORDER=") -> {
                    val tokens = trimmed.removePrefix("ORDER=")
                        .trim()
                        .split(Regex("\\s+"))
                        .filter { it.isNotEmpty() }
                    if (tokens.isNotEmpty()) order = tokens
                }
                trimmed.startsWith("COL_HEX=") -> {
                    val hex = trimmed.removePrefix("COL_HEX=").trim()
                    if (hex.length >= 8) {
                        colCount = hex.substring(0, 8).toLongOrNull(16)?.toInt() ?: 0
                    }
                }
                trimmed.startsWith("TABLE_HEX=") -> {
                    tableHex = trimmed.removePrefix("TABLE_HEX=").trim()
                }
            }
        }
        if (tableHex.length < 32) return emptyList()
        val effectiveCols = when {
            colCount >= 4 -> colCount
            order.size >= 4 -> order.size
            else -> 6
        }
        val vfreqIdx = order.indexOfFirst { it.equals("vfreq", ignoreCase = true) }.takeIf { it >= 0 } ?: 0
        val bigIdx = order.indexOfFirst { it.equals("big", ignoreCase = true) }.takeIf { it >= 0 } ?: 1
        val midIdx = order.indexOfFirst { it.equals("mid", ignoreCase = true) }.takeIf { it >= 0 } ?: 2
        val litIdx = order.indexOfFirst { it.equals("lit", ignoreCase = true) || it.equals("little", ignoreCase = true) }
            .takeIf { it >= 0 } ?: 3
        val maxIdx = maxOf(vfreqIdx, bigIdx, midIdx, litIdx)
        if (maxIdx >= effectiveCols) return emptyList()

        val cellCount = tableHex.length / 8
        val rowCount = cellCount / effectiveCols
        if (rowCount <= 0) return emptyList()

        val cells = LongArray(rowCount * effectiveCols) { idx ->
            tableHex.substring(idx * 8, idx * 8 + 8).toLongOrNull(16) ?: 0L
        }
        return buildList(rowCount) {
            for (r in 0 until rowCount) {
                val base = r * effectiveCols
                val vfreq = cells[base + vfreqIdx]
                val big = cells[base + bigIdx]
                val mid = cells[base + midIdx]
                val lit = cells[base + litIdx]
                if (vfreq > 0L) {
                    add(UfcMaxRow(vfreqKhz = vfreq, littleMaxKhz = lit, midMaxKhz = mid, bigMaxKhz = big))
                }
            }
        }.sortedByDescending { it.vfreqKhz }
    }

    internal fun lookupUfcRow(table: List<UfcMaxRow>, vfreqKhz: Long): UfcMaxRow? {
        if (table.isEmpty() || vfreqKhz <= 0L) return null
        val sorted = table.sortedByDescending { it.vfreqKhz }
        sorted.firstOrNull { it.vfreqKhz == vfreqKhz }?.let { return it }
        // Values below the lowest DT row clamp to it.
        val lowest = sorted.last()
        if (vfreqKhz < lowest.vfreqKhz) return lowest
        // Otherwise the highest row <= vfreqKhz.
        return sorted.firstOrNull { it.vfreqKhz <= vfreqKhz } ?: sorted.first()
    }

    internal fun tableClusters(clusters: List<PerfCluster>): List<PerfCluster?> {
        val sorted = clusters.sortedBy { it.id.removePrefix("policy").toIntOrNull() ?: Int.MAX_VALUE }
        return if (sorted.size == 3) sorted else listOf("policy0", "policy4", "policy7").map { id -> clusters.firstOrNull { it.id == id } }
    }

    fun forCpuPriority(
        selectedKhz: Long?,
        ui: ExynosPerfUiState,
        strings: PriorityInteractionStrings = PriorityInteractionStrings(),
    ): PriorityInteractionNotice? {
        if (ui.ufcMaxTable.isEmpty() || selectedKhz == null || selectedKhz <= 0L) return null
        val row = lookupUfcRow(ui.ufcMaxTable, selectedKhz) ?: return null

        // Slowest first: policy0/4/7 on Exynos 2200, policy0/3/7 on Snapdragon 8 Gen 2.
        val (p0, p4, p7) = tableClusters(ui.clusters)
        val littleTarget = ui.clusterTargets[p0?.id]?.maxKhz ?: p0?.requestedMaxKhz ?: p0?.frequenciesKhz?.maxOrNull() ?: row.littleMaxKhz
        val midTarget = ui.clusterTargets[p4?.id]?.maxKhz ?: p4?.requestedMaxKhz ?: p4?.frequenciesKhz?.maxOrNull() ?: row.midMaxKhz
        val bigTarget = ui.clusterTargets[p7?.id]?.maxKhz ?: p7?.requestedMaxKhz ?: p7?.frequenciesKhz?.maxOrNull() ?: row.bigMaxKhz

        val capsLittle = row.littleMaxKhz in 1 until littleTarget
        val capsMid = row.midMaxKhz in 1 until midTarget
        val capsBig = row.bigMaxKhz in 1 until bigTarget
        if (!capsLittle && !capsMid && !capsBig) return null

        val littleHwMax = ui.ufcMaxTable.maxOf { it.littleMaxKhz }
        val minFullLittleVfreq = ui.ufcMaxTable
            .filter { it.littleMaxKhz >= littleHwMax }
            .minOfOrNull { it.vfreqKhz }

        val chipText = strings.cpuChip(perfMhz(row.littleMaxKhz), perfMhz(row.midMaxKhz), perfMhz(row.bigMaxKhz))
        val detailText = buildString {
            append(strings.cpuDetail(perfMhz(selectedKhz)))
            if (capsLittle && minFullLittleVfreq != null && minFullLittleVfreq > selectedKhz) {
                append(strings.cpuDetailLittleHint(perfMhz(minFullLittleVfreq), perfMhz(littleHwMax)))
            }
        }

        val sorted = ui.ufcMaxTable.sortedByDescending { it.vfreqKhz }
        val rows = sorted.map { r ->
            PriorityInteractionRow(
                cols = listOf(
                    appString(R.string.freq_mhz_value, perfMhz(r.vfreqKhz)),
                    "${perfMhz(r.littleMaxKhz)}",
                    "${perfMhz(r.midMaxKhz)}",
                    "${perfMhz(r.bigMaxKhz)}",
                ),
                highlighted = r.vfreqKhz == row.vfreqKhz,
                warning = r.littleMaxKhz < littleHwMax,
            )
        }
        return PriorityInteractionNotice(
            chipText = chipText,
            detailText = detailText,
            headers = listOf(strings.hdrPriority, strings.hdrLittle, strings.hdrMid, strings.hdrBig),
            rows = rows,
            isWarning = capsLittle || capsMid,
        )
    }

    fun forLittleHeadroom(
        ui: ExynosPerfUiState,
        strings: PriorityInteractionStrings = PriorityInteractionStrings(),
    ): PriorityInteractionNotice? {
        if (ui.ufcMaxTable.isEmpty()) return null
        val cpuLane = ui.priorities[PriorityResource.CPU_UFC] ?: return null
        if (!cpuLane.enabled) return null
        val cpuMaxKhz = cpuLane.maxKhz?.toLong() ?: return null
        val row = lookupUfcRow(ui.ufcMaxTable, cpuMaxKhz) ?: return null

        val p0 = ui.clusters.firstOrNull { it.id == "policy0" }
        val littleHwMax = p0?.frequenciesKhz?.maxOrNull() ?: ui.ufcMaxTable.maxOf { it.littleMaxKhz }
        if (row.littleMaxKhz >= littleHwMax) return null

        // Group the table into runs with the same LITTLE ceiling.
        val sorted = ui.ufcMaxTable.sortedByDescending { it.vfreqKhz }
        val tiers = mutableListOf<Triple<Long, Long, Long>>() // (maxVfreq, minVfreq, littleCap)
        for (entry in sorted) {
            val last = tiers.lastOrNull()
            if (last != null && last.third == entry.littleMaxKhz) {
                tiers[tiers.lastIndex] = Triple(last.first, entry.vfreqKhz, last.third)
            } else {
                tiers.add(Triple(entry.vfreqKhz, entry.vfreqKhz, entry.littleMaxKhz))
            }
        }

        val minFullLittleVfreq = sorted
            .filter { it.littleMaxKhz >= littleHwMax }
            .minOfOrNull { it.vfreqKhz }

        val chipText = strings.littleChip(perfMhz(row.littleMaxKhz), perfMhz(cpuMaxKhz))
        val detailText = buildString {
            append(strings.littleDetail(perfMhz(cpuMaxKhz), perfMhz(row.littleMaxKhz)))
            if (minFullLittleVfreq != null) {
                append(strings.littleDetailHint(perfMhz(minFullLittleVfreq), perfMhz(littleHwMax)))
            }
        }

        val rows = tiers.map { (hi, lo, cap) ->
            val rangeText = if (hi == lo) appString(R.string.freq_mhz_value, perfMhz(hi)) else appString(R.string.gpu_clock_range, perfMhz(lo), perfMhz(hi))
            val isCurrent = row.littleMaxKhz == cap
            val status = when {
                isCurrent -> strings.statusActiveCap
                cap >= littleHwMax -> strings.statusFullHeadroom
                else -> strings.statusCapped
            }
            PriorityInteractionRow(
                cols = listOf(rangeText, appString(R.string.freq_mhz_value, perfMhz(cap)), status),
                highlighted = isCurrent,
                warning = cap < littleHwMax,
            )
        }
        return PriorityInteractionNotice(
            chipText = chipText,
            detailText = detailText,
            headers = listOf(strings.hdrCpuPriority, strings.hdrLittleMax, strings.hdrEffect),
            rows = rows,
            isWarning = true,
        )
    }

    fun forGpuPriority(
        selectedKhz: Long?,
        ui: ExynosPerfUiState,
        strings: PriorityInteractionStrings = PriorityInteractionStrings(),
    ): PriorityInteractionNotice? {
        val gpu = ui.gpu ?: return null
        if (selectedKhz == null || selectedKhz <= 0L) return null
        val mult = gpu.hzMultiplier
        val selectedRaw = if (mult <= 1L) selectedKhz * 1000L else selectedKhz
        val hwMaxRaw = gpu.frequencies.maxOrNull() ?: 0L
        val targetMaxRaw = ui.gpuTarget?.max ?: gpu.requestedMax ?: gpu.max
        val targetMinRaw = ui.gpuTarget?.min ?: gpu.requestedMin ?: gpu.min
        val siopRaw = gpu.siopMax?.takeIf { it > 0L && (hwMaxRaw <= 0L || it < hwMaxRaw) }
        val pmQosRaw = gpu.pmQosMax?.takeIf { it > 0L && (hwMaxRaw <= 0L || it < hwMaxRaw) }

        val capsTargetMax = targetMaxRaw > 0L && selectedRaw < targetMaxRaw
        val belowTargetMin = targetMinRaw > 0L && selectedRaw < targetMinRaw
        val siopCapsPriority = siopRaw != null && siopRaw < selectedRaw
        val pmQosCapsPriority = pmQosRaw != null && pmQosRaw < selectedRaw
        if (!capsTargetMax && !belowTargetMin && !siopCapsPriority && !pmQosCapsPriority) return null

        val effectiveRaw = listOfNotNull(
            selectedRaw,
            targetMaxRaw.takeIf { it > 0L },
            siopRaw,
            pmQosRaw,
        ).minOrNull() ?: selectedRaw

        val chipParts = mutableListOf(strings.gpuChip(perfMhz(effectiveRaw, mult)))
        if (capsTargetMax) chipParts.add(strings.gpuChipMax(perfMhz(targetMaxRaw, mult)))
        if (belowTargetMin) chipParts.add(strings.gpuChipMin(perfMhz(targetMinRaw, mult)))
        if (siopCapsPriority) chipParts.add(strings.gpuChipSiop(perfMhz(siopRaw, mult)))
        if (pmQosCapsPriority) chipParts.add(strings.gpuChipPmQos(perfMhz(pmQosRaw, mult)))

        val rows = buildList {
            add(
                PriorityInteractionRow(
                    cols = listOf(
                        strings.srcGpuPriority,
                        appString(R.string.freq_mhz_value, perfMhz(selectedRaw, mult)),
                        if (capsTargetMax) strings.effCapsClockMax else strings.effWorkerCeiling,
                    ),
                    highlighted = effectiveRaw == selectedRaw,
                    warning = capsTargetMax || belowTargetMin,
                ),
            )
            if (targetMaxRaw > 0L) {
                add(
                    PriorityInteractionRow(
                        cols = listOf(
                            strings.srcGpuMax,
                            appString(R.string.freq_mhz_value, perfMhz(targetMaxRaw, mult)),
                            if (capsTargetMax) strings.effLimitedByPriority else strings.effConfigured,
                        ),
                    ),
                )
            }
            if (targetMinRaw > 0L && belowTargetMin) {
                add(
                    PriorityInteractionRow(
                        cols = listOf(
                            strings.srcGpuMin,
                            appString(R.string.freq_mhz_value, perfMhz(targetMinRaw, mult)),
                            strings.effAbovePriority,
                        ),
                        warning = true,
                    ),
                )
            }
            if (siopRaw != null) {
                add(
                    PriorityInteractionRow(
                        cols = listOf(
                            strings.srcGpuSiop,
                            appString(R.string.freq_mhz_value, perfMhz(siopRaw, mult)),
                            if (siopCapsPriority) strings.effActiveThermalCap else strings.effHigherThanPriority,
                        ),
                        highlighted = effectiveRaw == siopRaw,
                        warning = siopCapsPriority,
                    ),
                )
            }
            if (pmQosRaw != null) {
                add(
                    PriorityInteractionRow(
                        cols = listOf(
                            strings.srcGpuPmQos,
                            appString(R.string.freq_mhz_value, perfMhz(pmQosRaw, mult)),
                            if (pmQosCapsPriority) strings.effActiveFrameworkCap else strings.effHigherThanPriority,
                        ),
                        highlighted = effectiveRaw == pmQosRaw,
                        warning = pmQosCapsPriority,
                    ),
                )
            }
            add(
                PriorityInteractionRow(
                    cols = listOf(strings.srcEffectiveMax, appString(R.string.freq_mhz_value, perfMhz(effectiveRaw, mult)), strings.effLowestActiveCap),
                    highlighted = true,
                ),
            )
        }

        return PriorityInteractionNotice(
            chipText = chipParts.joinToString(" | "),
            detailText = strings.gpuDetail,
            headers = listOf(strings.hdrSource, strings.hdrClock, strings.hdrEffect),
            rows = rows,
            isWarning = belowTargetMin || siopCapsPriority || pmQosCapsPriority || capsTargetMax,
        )
    }
}
