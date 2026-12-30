package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import android.content.Context
import androidx.annotation.StringRes
import com.mekki.exynos2200.R
import org.json.JSONArray
import org.json.JSONObject

object PerfPresets {
    private const val PREFS = "exynos2200_custom_presets"
    private const val KEY_JSON = "presets_v1"
    /** "Make High and Maximum work". Derived from the processing level, so presets never store it. */
    const val PROCESSING_SUPPORT = "samsung.processingSupport"

    fun builtInPresets(state: ExynosPerfUiState): List<PerfPreset> {
        val clusters = state.clusters.sortedBy { it.id.removePrefix("policy").toIntOrNull() ?: Int.MAX_VALUE }
        if (clusters.isEmpty() || clusters.any { it.frequenciesKhz.none { f -> f > 0L } }) return emptyList()

        val exynos = exynos2200Presets(clusters, state.gpu)
        if (exynos.isNotEmpty()) return exynos

        val snapdragon = snapdragonSamsungPresets(clusters, state.gpu, state)
        if (snapdragon.isNotEmpty()) return snapdragon

        return genericPresets(clusters, state.gpu)
    }

    fun exynos2200Presets(clusters: List<PerfCluster>, gpu: PerfGpuControl?): List<PerfPreset> {
        val sgpu = gpu?.takeIf { it.kind == "sgpu" && it.hzMultiplier == 1000L && "sgpu_governor" in it.governors }
            ?: return emptyList()
        val expectedCores = mapOf(
            "policy0" to setOf("0", "1", "2", "3"),
            "policy4" to setOf("4", "5", "6"),
            "policy7" to setOf("7"),
        )
        if (clusters.size != expectedCores.size || clusters.map { it.id }.toSet() != expectedCores.keys) {
            return emptyList()
        }
        val byId = clusters.associateBy { it.id }
        if (expectedCores.any { (id, cores) ->
                byId.getValue(id).cores.trim().split(Regex("\\s+")).toSet() != cores
            }
        ) return emptyList()

        data class Spec(
            val id: String,
            @StringRes val nameRes: Int,
            @StringRes val summaryRes: Int,
            val gov: String,
            val cpuKhz: Map<String, Long>,
            val gpuMinKhz: Long,
            val gpuMaxKhz: Long,
            val littleHeadroom: Boolean,
            val cpuPriorityKhz: Long?,
            val gpuPriorityKhz: Long?,
            val samsungLight: Boolean,
            val samsungProcessing: SamsungProcessingLevel,
            val sdhmsGamingBoost: Boolean,
            val thermalBypassActive: Boolean,
        )

        val specs = listOf(
            Spec(
                id = "builtin:exynos2200-light",
                nameRes = R.string.preset_light_name,
                summaryRes = R.string.preset_light_summary,
                gov = "energy_step",
                cpuKhz = mapOf("policy0" to 1728000L, "policy4" to 1920000L, "policy7" to 2112000L),
                gpuMinKhz = 500000L,
                gpuMaxKhz = 711000L,
                littleHeadroom = false,
                cpuPriorityKhz = null,
                gpuPriorityKhz = null,
                samsungLight = true,
                samsungProcessing = SamsungProcessingLevel.OPTIMIZED,
                sdhmsGamingBoost = false,
                thermalBypassActive = false,
            ),
            Spec(
                id = "builtin:exynos2200-daily",
                nameRes = R.string.preset_daily_name,
                summaryRes = R.string.preset_daily_summary,
                gov = "energy_step",
                cpuKhz = mapOf("policy0" to 1728000L, "policy4" to 2016000L, "policy7" to 2304000L),
                gpuMinKhz = 500000L,
                gpuMaxKhz = 903000L,
                littleHeadroom = true,
                cpuPriorityKhz = 2707000L,
                gpuPriorityKhz = 903000L,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.OPTIMIZED,
                sdhmsGamingBoost = false,
                thermalBypassActive = false,
            ),
            Spec(
                id = "builtin:exynos2200-daily-heavy",
                nameRes = R.string.preset_daily_heavy_name,
                summaryRes = R.string.preset_daily_heavy_summary,
                gov = "energy_step",
                cpuKhz = mapOf("policy0" to 1728000L, "policy4" to 2208000L, "policy7" to 2400000L),
                gpuMinKhz = 500000L,
                gpuMaxKhz = 999000L,
                littleHeadroom = true,
                cpuPriorityKhz = 2707000L,
                gpuPriorityKhz = 999000L,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.HIGH,
                sdhmsGamingBoost = false,
                thermalBypassActive = false,
            ),
            Spec(
                id = "builtin:exynos2200-gaming-sustained",
                nameRes = R.string.preset_gaming_sustained_name,
                summaryRes = R.string.preset_gaming_sustained_summary,
                gov = "energy_step",
                cpuKhz = mapOf("policy0" to 1728000L, "policy4" to 2016000L, "policy7" to 2304000L),
                gpuMinKhz = 500000L,
                gpuMaxKhz = 903000L,
                littleHeadroom = true,
                cpuPriorityKhz = 2707000L,
                gpuPriorityKhz = 903000L,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.HIGH,
                sdhmsGamingBoost = true,
                thermalBypassActive = false,
            ),
            Spec(
                id = "builtin:exynos2200-gaming-high-fps",
                nameRes = R.string.preset_gaming_high_fps_name,
                summaryRes = R.string.preset_gaming_high_fps_summary,
                gov = "energy_step",
                cpuKhz = mapOf("policy0" to 1728000L, "policy4" to 2208000L, "policy7" to 2400000L),
                gpuMinKhz = 500000L,
                gpuMaxKhz = 1095000L,
                littleHeadroom = true,
                cpuPriorityKhz = 2707000L,
                gpuPriorityKhz = 1095000L,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.MAXIMUM,
                sdhmsGamingBoost = true,
                thermalBypassActive = false,
            ),
            Spec(
                id = "builtin:exynos2200-maximum",
                nameRes = R.string.preset_maximum_name,
                summaryRes = R.string.preset_maximum_summary,
                gov = "energy_aware",
                cpuKhz = mapOf("policy0" to 1824000L, "policy4" to 2515000L, "policy7" to 2803000L),
                gpuMinKhz = 500000L,
                gpuMaxKhz = 1306000L,
                littleHeadroom = true,
                cpuPriorityKhz = 2803000L,
                gpuPriorityKhz = 1306000L,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.MAXIMUM,
                sdhmsGamingBoost = true,
                thermalBypassActive = true,
            ),
        )

        return specs.mapNotNull { spec ->
            if (spec.gpuMinKhz !in sgpu.frequencies || spec.gpuMaxKhz !in sgpu.frequencies) return@mapNotNull null
            val values = linkedMapOf<String, String>()
            for ((id, khz) in spec.cpuKhz) {
                val cluster = byId.getValue(id)
                if (spec.gov !in cluster.governors || khz !in cluster.frequenciesKhz) return@mapNotNull null
                values["$id.governor"] = spec.gov
                values["$id.max"] = perfMhz(khz)
            }
            values["gpu.governor"] = "sgpu_governor"
            values["gpu.min"] = perfMhz(spec.gpuMinKhz, sgpu.hzMultiplier)
            values["gpu.max"] = perfMhz(spec.gpuMaxKhz, sgpu.hzMultiplier)
            values["littleHeadroom.enabled"] = spec.littleHeadroom.toString()
            if (spec.cpuPriorityKhz != null) {
                values["cpuPriority.enabled"] = "true"
                values["cpuPriority.maximum"] = perfMhz(spec.cpuPriorityKhz)
            } else {
                values["cpuPriority.enabled"] = "false"
            }
            if (spec.gpuPriorityKhz != null) {
                values["gpuPriority.enabled"] = "true"
                values["gpuPriority.maximum"] = perfMhz(spec.gpuPriorityKhz)
            } else {
                values["gpuPriority.enabled"] = "false"
            }
            values["samsung.lightProfile"] = spec.samsungLight.toString()
            values["samsung.processing"] = spec.samsungProcessing.name
            if (spec.sdhmsGamingBoost) {
                values["sdhms.enabled"] = "true"
                values["sdhms.thermalDeltaC"] = "6"
                values["sdhms.releaseBrightness"] = "true"
                values["sdhms.releaseCpuCaps"] = "true"
                values["sdhms.releaseGpuCaps"] = "true"
            }
            values["thermalBypass.active"] = spec.thermalBypassActive.toString()
            if (spec.thermalBypassActive) {
                values["thermalBypass.cpuTmu"] = "true"
                values["thermalBypass.gpuTmu"] = "true"
                values["thermalBypass.auxTmu"] = "false"
                values["thermalBypass.directLimits"] = "true"
                values["thermalBypass.watchdog"] = "true"
                values["thermalBypass.batLimitC"] = "48"
                values["thermalBypass.socLimitC"] = "105"
                values["thermalBypass.chargingGuard"] = "true"
                values["thermalBypass.chargingMaxC"] = "45"
            }
            PerfPreset(
                id = spec.id,
                name = appString(spec.nameRes),
                summary = appString(spec.summaryRes),
                values = values,
                builtIn = true,
                nameRes = spec.nameRes,
                summaryRes = spec.summaryRes,
            )
        }
    }

    /**
     * Universal One UI Snapdragon presets (8 Gen 2 / S23U, 8 Gen 3 / S24U, 8 Elite / S25U, and
     * other multi-cluster Qualcomm KGSL + WALT Samsung devices). Scales by real cluster OPP tables
     * so sustained ceilings stay below Qualcomm's ~85°C LMH knee while HyPer priority lanes keep
     * SDHMS from collapsing CPU/GPU clocks.
     */
    fun snapdragonSamsungPresets(
        clusters: List<PerfCluster>,
        gpu: PerfGpuControl?,
        state: ExynosPerfUiState,
    ): List<PerfPreset> {
        if (!state.samsung.isSamsung) return emptyList()
        val kgsl = gpu?.takeIf { it.kind == "kgsl" && it.frequencies.any { f -> f > 0L } } ?: return emptyList()
        if (clusters.size < 2) return emptyList()

        fun stepNearestBelow(table: List<Long>, fraction: Double): Long {
            val sorted = table.filter { it > 0L }.distinct().sorted()
            if (sorted.isEmpty()) return 0L
            if (fraction >= 0.999) return sorted.last()
            val target = sorted.last() * fraction
            return sorted.lastOrNull { it <= target } ?: sorted.first()
        }

        fun pickCpuGov(cluster: PerfCluster): String? {
            val allowed = PerfGovernorGuard.allowedGovernors(cluster)
            return listOf("walt", "schedutil", "energy_step", "energy_aware", "ondemand")
                .firstOrNull { it in allowed }
                ?: allowed.firstOrNull { it !in setOf("performance", "powersave", "userspace") }
                ?: allowed.firstOrNull()
        }

        val gpuGov = listOf("msm-adreno-tz", "simple_ondemand")
            .firstOrNull { it in kgsl.governors }
            ?: kgsl.governors.firstOrNull()
            ?: return emptyList()
        val gpuMinRaw = kgsl.frequencies.filter { it > 0L }.minOrNull() ?: return emptyList()
        val cpuCeilingsKhz = state.priorities[PriorityResource.CPU_UFC]?.ceilingsKhz
            ?.filter { it > 0 }?.map { it.toLong() }?.takeIf { it.isNotEmpty() }
            ?: clusters.last().frequenciesKhz
        val gpuCeilingsKhz = state.priorities[PriorityResource.GPU]?.ceilingsKhz
            ?.filter { it > 0 }?.map { it.toLong() }?.takeIf { it.isNotEmpty() }
            ?: kgsl.frequencies.filter { it > 0L }.map { if (kgsl.hzMultiplier <= 1L) it / 1000L else it }
        val littleHeadroomSupported = state.priorities[PriorityResource.LITTLE_HEADROOM]?.supported == true

        data class SdSpec(
            val id: String,
            @StringRes val nameRes: Int,
            @StringRes val summaryRes: Int,
            val smallRatio: Double,
            val midRatio: Double,
            val primeRatio: Double,
            val gpuMaxRatio: Double,
            val cpuPriorityRatio: Double?,
            val gpuPriority: Boolean,
            val littleHeadroom: Boolean,
            val samsungLight: Boolean,
            val samsungProcessing: SamsungProcessingLevel,
            val sdhmsGamingBoost: Boolean,
            val thermalBypassActive: Boolean,
        )

        val specs = listOf(
            SdSpec(
                id = "builtin:snapdragon-light",
                nameRes = R.string.preset_light_name,
                summaryRes = R.string.preset_sd_light_summary,
                smallRatio = 0.78,
                midRatio = 0.60,
                primeRatio = 0.56,
                gpuMaxRatio = 0.56,
                cpuPriorityRatio = null,
                gpuPriority = false,
                littleHeadroom = false,
                samsungLight = true,
                samsungProcessing = SamsungProcessingLevel.OPTIMIZED,
                sdhmsGamingBoost = false,
                thermalBypassActive = false,
            ),
            SdSpec(
                id = "builtin:snapdragon-daily",
                nameRes = R.string.preset_daily_name,
                summaryRes = R.string.preset_sd_daily_summary,
                smallRatio = 0.85,
                midRatio = 0.70,
                primeRatio = 0.68,
                gpuMaxRatio = 0.67,
                cpuPriorityRatio = 0.85,
                gpuPriority = true,
                littleHeadroom = true,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.OPTIMIZED,
                sdhmsGamingBoost = false,
                thermalBypassActive = false,
            ),
            SdSpec(
                id = "builtin:snapdragon-daily-heavy",
                nameRes = R.string.preset_daily_heavy_name,
                summaryRes = R.string.preset_sd_daily_heavy_summary,
                smallRatio = 0.90,
                midRatio = 0.79,
                primeRatio = 0.78,
                gpuMaxRatio = 0.78,
                cpuPriorityRatio = 0.90,
                gpuPriority = true,
                littleHeadroom = true,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.HIGH,
                sdhmsGamingBoost = false,
                thermalBypassActive = false,
            ),
            SdSpec(
                id = "builtin:snapdragon-gaming-sustained",
                nameRes = R.string.preset_gaming_sustained_name,
                summaryRes = R.string.preset_sd_gaming_sustained_summary,
                smallRatio = 0.78,
                midRatio = 0.65,
                primeRatio = 0.56,
                gpuMaxRatio = 0.86,
                cpuPriorityRatio = 0.85,
                gpuPriority = true,
                littleHeadroom = true,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.HIGH,
                sdhmsGamingBoost = true,
                thermalBypassActive = false,
            ),
            SdSpec(
                id = "builtin:snapdragon-gaming-high-fps",
                nameRes = R.string.preset_gaming_high_fps_name,
                summaryRes = R.string.preset_sd_gaming_high_fps_summary,
                smallRatio = 0.90,
                midRatio = 0.79,
                primeRatio = 0.78,
                gpuMaxRatio = 0.95,
                cpuPriorityRatio = 0.90,
                gpuPriority = true,
                littleHeadroom = true,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.MAXIMUM,
                sdhmsGamingBoost = true,
                thermalBypassActive = false,
            ),
            SdSpec(
                id = "builtin:snapdragon-maximum",
                nameRes = R.string.preset_maximum_name,
                summaryRes = R.string.preset_sd_maximum_summary,
                smallRatio = 1.0,
                midRatio = 1.0,
                primeRatio = 1.0,
                gpuMaxRatio = 1.0,
                cpuPriorityRatio = 1.0,
                gpuPriority = true,
                littleHeadroom = true,
                samsungLight = false,
                samsungProcessing = SamsungProcessingLevel.MAXIMUM,
                sdhmsGamingBoost = true,
                thermalBypassActive = true,
            ),
        )

        return specs.mapNotNull { spec ->
            val values = linkedMapOf<String, String>()
            clusters.forEachIndexed { index, cluster ->
                val gov = pickCpuGov(cluster) ?: return@mapNotNull null
                val ratio = when {
                    index == 0 -> spec.smallRatio
                    index == clusters.lastIndex -> spec.primeRatio
                    else -> spec.midRatio
                }
                val maxKhz = stepNearestBelow(cluster.frequenciesKhz, ratio)
                if (maxKhz <= 0L) return@mapNotNull null
                values["${cluster.id}.governor"] = gov
                values["${cluster.id}.max"] = perfMhz(maxKhz)
            }

            val gpuMaxRaw = stepNearestBelow(kgsl.frequencies, spec.gpuMaxRatio)
            if (gpuMaxRaw <= 0L) return@mapNotNull null
            values["gpu.governor"] = gpuGov
            values["gpu.min"] = perfMhz(gpuMinRaw, kgsl.hzMultiplier)
            values["gpu.max"] = perfMhz(gpuMaxRaw, kgsl.hzMultiplier)

            if (littleHeadroomSupported) {
                values["littleHeadroom.enabled"] = spec.littleHeadroom.toString()
            }
            if (spec.cpuPriorityRatio != null) {
                val cpuPrioKhz = stepNearestBelow(cpuCeilingsKhz, spec.cpuPriorityRatio)
                if (cpuPrioKhz > 0L) {
                    values["cpuPriority.enabled"] = "true"
                    values["cpuPriority.maximum"] = perfMhz(cpuPrioKhz)
                }
            } else {
                values["cpuPriority.enabled"] = "false"
            }
            if (spec.gpuPriority) {
                val gpuTargetKhz = if (kgsl.hzMultiplier <= 1L) gpuMaxRaw / 1000L else gpuMaxRaw
                val gpuPrioKhz = gpuCeilingsKhz.sorted().lastOrNull { it <= gpuTargetKhz } ?: gpuCeilingsKhz.minOrNull()
                if (gpuPrioKhz != null && gpuPrioKhz > 0L) {
                    values["gpuPriority.enabled"] = "true"
                    values["gpuPriority.maximum"] = perfMhz(gpuPrioKhz)
                }
            } else {
                values["gpuPriority.enabled"] = "false"
            }

            values["samsung.lightProfile"] = spec.samsungLight.toString()
            values["samsung.processing"] = spec.samsungProcessing.name
            if (spec.sdhmsGamingBoost) {
                values["sdhms.enabled"] = "true"
                values["sdhms.thermalDeltaC"] = "6"
                values["sdhms.releaseBrightness"] = "true"
                values["sdhms.releaseCpuCaps"] = "true"
                values["sdhms.releaseGpuCaps"] = "true"
            }
            if (state.thermalBypass.supported) {
                values["thermalBypass.active"] = spec.thermalBypassActive.toString()
                if (spec.thermalBypassActive) {
                    values["thermalBypass.cpuTmu"] = "true"
                    values["thermalBypass.gpuTmu"] = "true"
                    values["thermalBypass.auxTmu"] = "false"
                    values["thermalBypass.directLimits"] = "true"
                    values["thermalBypass.watchdog"] = "true"
                    values["thermalBypass.batLimitC"] = "48"
                    values["thermalBypass.socLimitC"] = "105"
                    values["thermalBypass.chargingGuard"] = "true"
                    values["thermalBypass.chargingMaxC"] = "45"
                }
            }

            PerfPreset(
                id = spec.id,
                name = appString(spec.nameRes),
                summary = appString(spec.summaryRes),
                values = values,
                builtIn = true,
                nameRes = spec.nameRes,
                summaryRes = spec.summaryRes,
            )
        }
    }

    private fun genericPresets(clusters: List<PerfCluster>, gpu: PerfGpuControl?): List<PerfPreset> {
        fun step(table: List<Long>, fraction: Double): Long {
            val sorted = table.filter { it > 0L }.sorted()
            val limit = sorted.last() * fraction
            return sorted.lastOrNull { it <= limit } ?: sorted.first()
        }

        fun pickGov(cluster: PerfCluster): String? {
            val allowed = PerfGovernorGuard.allowedGovernors(cluster)
            return listOf("energy_step", "energy_aware", "walt", "schedutil", "ondemand")
                .firstOrNull { it in allowed }
                ?: allowed.firstOrNull { it !in setOf("performance", "powersave", "userspace") }
                ?: allowed.firstOrNull()
        }

        return listOf("cool", "balanced", "performance").mapNotNull { id ->
            val values = linkedMapOf<String, String>()
            clusters.forEachIndexed { index, cluster ->
                val gov = pickGov(cluster) ?: return@mapNotNull null
                val fraction = when (id) {
                    "cool" -> if (index == 0) 0.65 else if (index == clusters.lastIndex) 0.70 else 0.75
                    "balanced" -> if (index == 0) 0.85 else if (index == clusters.lastIndex) 0.80 else 0.82
                    else -> 1.0
                }
                values["${cluster.id}.governor"] = gov
                values["${cluster.id}.max"] = perfMhz(step(cluster.frequenciesKhz, fraction))
            }
            gpu?.takeIf { it.frequencies.any { f -> f > 0L } }?.let { g ->
                val gov = listOf("sgpu_governor", "msm-adreno-tz", "simple_ondemand")
                    .firstOrNull { it in g.governors }
                    ?: g.governors.firstOrNull()
                if (gov != null) {
                    values["gpu.governor"] = gov
                    values["gpu.min"] = perfMhz(g.frequencies.filter { it > 0L }.min(), g.hzMultiplier)
                    values["gpu.max"] = perfMhz(
                        step(g.frequencies, when (id) { "cool" -> 0.50; "balanced" -> 0.65; else -> 1.0 }),
                        g.hzMultiplier,
                    )
                }
            }
            val nameRes = when (id) {
                "cool" -> R.string.preset_generic_cool_name
                "balanced" -> R.string.preset_generic_balanced_name
                else -> R.string.preset_generic_performance_name
            }
            val summaryRes = when (id) {
                "cool" -> R.string.preset_generic_cool_summary
                "balanced" -> R.string.preset_generic_balanced_summary
                else -> R.string.preset_generic_performance_summary
            }
            PerfPreset(
                id = "builtin:$id",
                name = appString(nameRes),
                summary = appString(summaryRes),
                values = values,
                builtIn = true,
                nameRes = nameRes,
                summaryRes = summaryRes,
            )
        }
    }

    fun captureCurrentValues(state: ExynosPerfUiState): Map<String, String> = buildMap {
        state.clusters.forEach { cluster ->
            put("${cluster.id}.governor", cluster.governor)
            val max = cluster.requestedMaxKhz ?: cluster.effectiveMaxKhz
            if (cluster.stockMax) put("${cluster.id}.max", STOCK_CLOCK)
            else if (max > 0L) put("${cluster.id}.max", perfMhz(max))
        }
        state.gpu?.let { gpu ->
            put("gpu.governor", gpu.governor)
            val min = gpu.requestedMin ?: gpu.min
            val max = gpu.requestedMax ?: gpu.max
            if (gpu.stockMin) put("gpu.min", STOCK_CLOCK)
            else if (min > 0L) put("gpu.min", perfMhz(min, gpu.hzMultiplier))
            if (gpu.stockMax) put("gpu.max", STOCK_CLOCK)
            else if (max > 0L) put("gpu.max", perfMhz(max, gpu.hzMultiplier))
        }
        if (state.module.active) {
            state.priorities[PriorityResource.GPU]?.let { lane ->
                put("gpuPriority.enabled", lane.enabled.toString())
                lane.maxKhz?.takeIf { it > 0 }?.let { put("gpuPriority.maximum", perfMhz(it.toLong())) }
            }
            state.priorities[PriorityResource.CPU_UFC]?.let { lane ->
                put("cpuPriority.enabled", lane.enabled.toString())
                lane.maxKhz?.takeIf { it > 0 }?.let { put("cpuPriority.maximum", perfMhz(it.toLong())) }
            }
            state.priorities[PriorityResource.LITTLE_HEADROOM]?.let { lane ->
                put("littleHeadroom.enabled", lane.enabled.toString())
            }
            if (state.display.availableModes.isNotEmpty() && state.display.selected.isNotBlank()) {
                put("display.refreshRate", state.display.selected)
            }
        }
        if (state.samsung.isSamsung) {
            state.samsung.lightProfileEnabled?.let { put("samsung.lightProfile", it.toString()) }
            state.samsung.processingLevel?.let { put("samsung.processing", it.name) }
        }
        put("sdhms.enabled", state.sdhms.enabled.toString())
        put("sdhms.thermalDeltaC", state.sdhms.thermalDeltaC.toString())
        put("sdhms.releaseBrightness", state.sdhms.releaseBrightness.toString())
        put("sdhms.releaseModem", state.sdhms.releaseModem.toString())
        put("sdhms.keepMultiWindow", state.sdhms.keepMultiWindow.toString())
        put("sdhms.releaseCpuCaps", state.sdhms.releaseCpuCaps.toString())
        put("sdhms.releaseGpuCaps", state.sdhms.releaseGpuCaps.toString())
        put("sdhms.releaseChargingCaps", state.sdhms.releaseChargingCaps.toString())
        if (state.thermalBypass.supported) {
            put("thermalBypass.active", state.thermalBypass.active.toString())
            put("thermalBypass.cpuTmu", state.thermalBypass.cpuTmuBypass.toString())
            put("thermalBypass.gpuTmu", state.thermalBypass.gpuTmuBypass.toString())
            put("thermalBypass.auxTmu", state.thermalBypass.auxTmuBypass.toString())
            put("thermalBypass.directLimits", state.thermalBypass.directLimitRelease.toString())
            put("thermalBypass.watchdog", state.thermalBypass.watchdogEnabled.toString())
            put("thermalBypass.batLimitC", state.thermalBypass.watchdogBatMaxC.toString())
            put("thermalBypass.socLimitC", state.thermalBypass.watchdogSocMaxC.toString())
            put("thermalBypass.chargingGuard", state.thermalBypass.chargingLrpGuard.toString())
            put("thermalBypass.chargingMaxC", state.thermalBypass.chargingGuardBatMaxC.toString())
        }
    }

    /** [captureCurrentValues] plus the switch a preset implies. */
    internal fun currentValues(state: ExynosPerfUiState): Map<String, String> =
        captureCurrentValues(state) + (PROCESSING_SUPPORT to state.samsung.processingWorks.toString())

    /**
     * High and Maximum do nothing without Samsung's feature flag, so such presets also turn on the
     * support switch where the hook can provide it.
     */
    fun withProcessingSupport(preset: PerfPreset, state: ExynosPerfUiState): PerfPreset {
        val level = preset.values["samsung.processing"]
        val needed = !preset.picked && state.samsung.isSamsung && !state.samsung.processingInFirmware &&
            state.sdhms.hookActive && (level == SamsungProcessingLevel.HIGH.name || level == SamsungProcessingLevel.MAXIMUM.name)
        return if (needed) preset.copy(values = preset.values + (PROCESSING_SUPPORT to "true")) else preset
    }

    /** Preset values that apply on this device, shared by matching and review. */
    fun relevantValues(source: PerfPreset, state: ExynosPerfUiState): Map<String, String> {
        val preset = withProcessingSupport(source, state)
        val expectTbOff = preset.values["thermalBypass.active"] == "false" && !state.thermalBypass.active
        val expectSdhmsOff = preset.values["sdhms.enabled"] == "false" && !state.sdhms.enabled
        return preset.values.filterKeys { key ->
            when {
                !state.module.active && (
                    key.startsWith("gpuPriority.") ||
                        key.startsWith("cpuPriority.") ||
                        key.startsWith("littleHeadroom.") ||
                        key.startsWith("display.")
                    ) -> false
                !state.samsung.isSamsung && key.startsWith("samsung.") -> false
                !state.thermalBypass.supported && key.startsWith("thermalBypass.") -> false
                expectTbOff && key.startsWith("thermalBypass.") && key != "thermalBypass.active" -> false
                expectSdhmsOff && key.startsWith("sdhms.") && key != "sdhms.enabled" -> false
                else -> true
            }
        }
    }

    fun valueMatches(key: String, expected: String, actual: String?): Boolean {
        if (actual == null) return false
        if (expected == STOCK_CLOCK || actual == STOCK_CLOCK) return expected == actual
        return if (key.endsWith(".max") || key.endsWith(".min") || key.endsWith(".maximum")) {
            perfRawFrequency(expected, 1) == perfRawFrequency(actual, 1)
        } else {
            expected == actual
        }
    }

    fun matchesState(preset: PerfPreset, state: ExynosPerfUiState): Boolean {
        val current = currentValues(state)
        val relevantKeys = relevantValues(preset, state)
        if (relevantKeys.isEmpty()) return false
        return relevantKeys.all { (key, expected) -> valueMatches(key, expected, current[key]) }
    }

    private const val KEY_LAST_APPLIED = "last_applied_v1"

    fun loadLastApplied(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_APPLIED, null)

    fun saveLastApplied(context: Context, id: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST_APPLIED, id).apply()
    }

    fun loadCustomPresets(context: Context): List<PerfPreset> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_JSON, null)
            ?: return emptyList()
        return parsePresetsJson(raw)
    }

    fun saveCustomPresets(context: Context, presets: List<PerfPreset>) {
        val json = serializePresetsJson(presets)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_JSON, json).apply()
    }

    internal fun serializePresetsJson(presets: List<PerfPreset>): String {
        val array = JSONArray()
        presets.filterNot { it.builtIn }.forEach { preset ->
            val obj = JSONObject()
            obj.put("id", preset.id)
            obj.put("name", preset.name)
            obj.put("summary", preset.summary)
            val vals = JSONObject()
            preset.values.forEach { (k, v) -> vals.put(k, v) }
            obj.put("values", vals)
            array.put(obj)
        }
        return array.toString()
    }

    internal fun parsePresetsJson(raw: String): List<PerfPreset> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val name = obj.optString("name").takeIf { it.isNotBlank() } ?: continue
                val summary = obj.optString("summary", appString(R.string.preset_custom_default_summary))
                val valsObj = obj.optJSONObject("values") ?: JSONObject()
                val values = linkedMapOf<String, String>()
                val keys = valsObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = valsObj.optString(k)
                    if (v.isNotBlank()) values[k] = v
                }
                if (values.isNotEmpty()) add(PerfPreset(id, name, summary, values, builtIn = false))
            }
        }
    }.getOrDefault(emptyList())
}
