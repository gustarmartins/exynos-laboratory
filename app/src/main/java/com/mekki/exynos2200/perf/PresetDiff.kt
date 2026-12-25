package com.mekki.exynos2200.perf

/**
 * One review line. [keys] are the preset values it covers; [current] and [target] hold raw values in
 * the same order. A null current means unknown.
 */
data class PresetChangeRow(
    val id: String,
    val keys: List<String>,
    val current: List<String?>,
    val target: List<String>,
    val warning: Boolean = false,
) {
    fun currentOf(key: String): String? = keys.indexOf(key).takeIf { it >= 0 }?.let { current[it] }
    fun targetOf(key: String): String? = keys.indexOf(key).takeIf { it >= 0 }?.let { target[it] }
}

data class PresetDiffResult(
    val changes: List<PresetChangeRow>,
    val unchanged: List<PresetChangeRow>,
) {
    val thermalWarning: Boolean get() = changes.any { it.warning }

    /** The preset cut down to [rows]. Other settings are not sent. */
    fun pick(preset: PerfPreset, rows: List<PresetChangeRow>): PerfPreset = preset.copy(
        values = rows.flatMap { it.keys.zip(it.target) }.toMap(linkedMapOf()),
        picked = true,
    )
}

/** What a preset would change, folded into readable rows. */
object PresetDiff {
    private val CLUSTER_ORDER = listOf("policy0", "policy4", "policy7")

    fun of(preset: PerfPreset, state: ExynosPerfUiState): PresetDiffResult {
        val relevant = PerfPresets.relevantValues(preset, state)
        val current = PerfPresets.currentValues(state)
        val changes = mutableListOf<PresetChangeRow>()
        val unchanged = mutableListOf<PresetChangeRow>()
        fun same(key: String) = PerfPresets.valueMatches(key, relevant.getValue(key), current[key])
        fun add(id: String, keys: List<String>, warning: (Map<String, String>) -> Boolean = { false }) {
            val present = keys.filter { it in relevant }
            if (present.isEmpty()) return
            val row = PresetChangeRow(
                id = id,
                keys = present,
                current = present.map { current[it] },
                target = present.map { relevant.getValue(it) },
                warning = warning(relevant),
            )
            if (present.all(::same)) unchanged += row else changes += row
        }

        add("cpuPriority", listOf("cpuPriority.enabled", "cpuPriority.maximum"))
        add("littleHeadroom", listOf("littleHeadroom.enabled"))
        add("gpuPriority", listOf("gpuPriority.enabled", "gpuPriority.maximum"))

        val clusterIds = (CLUSTER_ORDER + state.clusters.map { it.id }).distinct()
            .filter { id -> relevant.keys.any { it.startsWith("$id.") } }
        for (id in clusterIds) add("$id.max", listOf("$id.max"))
        val governorKeys = clusterIds.map { "$it.governor" }.filter { it in relevant }
        val changedGovernors = governorKeys.filterNot(::same)
        val foldable = governorKeys.size > 1 && changedGovernors.size == governorKeys.size &&
            governorKeys.map { relevant.getValue(it) }.distinct().size == 1 &&
            governorKeys.map { current[it] }.distinct().size == 1
        if (foldable) add("cpu.governor", governorKeys)
        else governorKeys.forEach { add(it, listOf(it)) }

        add("gpu.range", listOf("gpu.min", "gpu.max"))
        add("gpu.governor", listOf("gpu.governor"))
        add("display.refreshRate", listOf("display.refreshRate"))
        add("samsung.lightProfile", listOf("samsung.lightProfile"))
        add("samsung.processing", listOf("samsung.processing"))
        add(PerfPresets.PROCESSING_SUPPORT, listOf(PerfPresets.PROCESSING_SUPPORT))
        for (key in SDHMS_KEYS) add(key, listOf(key))
        add("thermalBypass", relevant.keys.filter { it.startsWith("thermalBypass.") }.sortedBy {
            THERMAL_ORDER.indexOf(it).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE
        }) { it["thermalBypass.active"] == "true" }

        val covered = (changes + unchanged).flatMapTo(mutableSetOf()) { it.keys }
        relevant.keys.filterNot { it in covered }.forEach { add(it, listOf(it)) }
        return PresetDiffResult(changes, unchanged)
    }

    val SDHMS_KEYS = listOf(
        "sdhms.enabled", "sdhms.thermalDeltaC", "sdhms.releaseBrightness", "sdhms.releaseModem",
        "sdhms.keepMultiWindow", "sdhms.releaseCpuCaps", "sdhms.releaseGpuCaps", "sdhms.releaseChargingCaps",
    )

    val THERMAL_ORDER = listOf(
        "thermalBypass.active", "thermalBypass.cpuTmu", "thermalBypass.gpuTmu", "thermalBypass.auxTmu",
        "thermalBypass.directLimits", "thermalBypass.watchdog", "thermalBypass.batLimitC",
        "thermalBypass.socLimitC", "thermalBypass.chargingGuard", "thermalBypass.chargingMaxC",
    )
}
