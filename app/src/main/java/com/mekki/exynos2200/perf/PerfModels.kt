package com.mekki.exynos2200.perf

import com.mekki.exynos2200.BuildConfig
import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import com.mekki.exynos2200.gos.GosUiState
import androidx.annotation.StringRes

import java.math.BigDecimal
import java.math.RoundingMode

internal fun perfMhz(raw: Long, hzMultiplier: Long = 1000L): String {
    if (raw <= 0L) return "0"
    val divisor = if (hzMultiplier <= 1L) BigDecimal(1_000_000L) else BigDecimal(1_000_000L / hzMultiplier)
    if (divisor <= BigDecimal.ZERO) return raw.toString()
    return BigDecimal(raw)
        .divide(divisor, 3, RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString()
}

internal fun perfRawFrequency(mhzText: String, hzMultiplier: Long = 1000L): Long? {
    val trimmed = mhzText.trim()
    if (trimmed.isEmpty()) return null
    val bd = trimmed.toBigDecimalOrNull() ?: return null
    if (bd < BigDecimal.ZERO) return null
    val factor = if (hzMultiplier <= 1L) BigDecimal(1_000_000L) else BigDecimal(1_000_000L / hzMultiplier)
    if (factor <= BigDecimal.ZERO) return null
    val scaled = bd.multiply(factor)
    return try {
        val exact = scaled.setScale(0, RoundingMode.HALF_UP)
        val value = exact.longValueExact()
        if (value >= 0L) value else null
    } catch (_: ArithmeticException) {
        null
    }
}

internal fun perfFrequencyArgument(mhzText: String, hzMultiplier: Long = 1000L): String? {
    val trimmed = mhzText.trim()
    if (trimmed.isEmpty()) return "keep"
    val raw = perfRawFrequency(trimmed, hzMultiplier) ?: return null
    return raw.toString()
}

/** Clock value meaning "no limit from Tweaks". Used by the controls, saved edits and presets. */
const val STOCK_CLOCK = "stock"

/** The kernel's own "no limit" CPU maximum. */
internal const val NO_CPU_LIMIT_KHZ = 2_147_483_647L

/**
 * The step a limit really allows. Samsung's heat control asks for "maximum minus 1 kHz", which the
 * kernel rounds down to the next step.
 */
internal fun List<Long>.stepUnder(limit: Long): Long = filter { it in 1..limit }.maxOrNull() ?: limit

enum class PriorityResource(val wireName: String, val controlKey: String, @StringRes private val labelRes: Int) {
    GPU("gpu", "gpu-priority", R.string.priority_gpu_title),
    CPU_UFC("cpu_ufc", "cpu-priority", R.string.priority_cpu_label),
    LITTLE_HEADROOM("little_headroom", "little-headroom", R.string.priority_little_title);

    val label get() = appString(labelRes)
}

enum class SamsungProcessingLevel(
    @StringRes private val labelRes: Int,
    val enhancedProcessing: Int,
    val cpuResponsiveness: Int,
) {
    OPTIMIZED(R.string.samsung_processing_optimized, 0, 0),
    HIGH(R.string.samsung_processing_high, 1, 0),
    MAXIMUM(R.string.samsung_processing_maximum, 2, 1),
    ;

    val label get() = appString(labelRes)

    companion object {
        fun fromSettings(enhanced: Int?, responsiveness: Int?): SamsungProcessingLevel? = when {
            enhanced == 2 -> MAXIMUM
            enhanced == 1 -> HIGH
            enhanced == 0 -> OPTIMIZED
            enhanced == null && responsiveness == 1 -> MAXIMUM
            else -> null
        }
    }
}

data class ModuleStatus(
    val installed: Boolean = false,
    val enabled: Boolean = false,
    val pendingReboot: Boolean = false,
    val version: String? = null,
    val versionCode: Int? = null,
    val ctlPath: String = "/data/adb/modules/exynos2200_perf/system/bin/exynos2200-perfctl",
) {
    val active: Boolean get() = installed && enabled

    /** The app bundles a newer module and it is not staged yet. */
    val outdated: Boolean
        get() = active && !pendingReboot && versionCode != null && versionCode < BuildConfig.MODULE_VERSION_CODE
}

enum class ThrottleSeverity {
    NONE,
    INFO_HOLD,
    THROTTLED,
}

data class ThrottleLimiter(
    val agent: String,
    val limitKhz: Long?,
    val severity: ThrottleSeverity,
    val detail: String = "",
)

data class ClusterTargetMemory(
    val governor: String? = null,
    val maxKhz: Long? = null,
    val pendingSync: Boolean = false,
)

data class GpuTargetMemory(
    val governor: String? = null,
    val min: Long? = null,
    val max: Long? = null,
    val pendingSync: Boolean = false,
)

data class UfcMaxRow(
    val vfreqKhz: Long,
    val littleMaxKhz: Long,
    val midMaxKhz: Long,
    val bigMaxKhz: Long,
)

data class ThermalBypassState(
    val supported: Boolean = true,
    /** Layers this kernel has, as reported by the controller. */
    val hasCpuLayer: Boolean = true,
    val hasGpuLayer: Boolean = true,
    val hasAuxLayer: Boolean = true,
    val hasDirectLimits: Boolean = true,
    val hasChargingGuard: Boolean = true,
    val active: Boolean = false,
    val cpuTmuBypass: Boolean = true,
    val gpuTmuBypass: Boolean = true,
    val auxTmuBypass: Boolean = false,
    val directLimitRelease: Boolean = true,
    val watchdogEnabled: Boolean = true,
    val watchdogBatMaxC: Int = 48,
    val watchdogSocMaxC: Int = 100,
    val watchdogAlive: Boolean = false,
    val chargingLrpGuard: Boolean = false,
    val chargingGuardBatMaxC: Int = 43,
    val chargingGuardActive: Boolean = false,
    val lrpTestValue: Int = 0,
    val activeLayersCount: Int = 0,
    val disabledZoneNames: List<String> = emptyList(),
    val orphanedDisabledZoneNames: List<String> = emptyList(),
    val stuckCdevs: List<String> = emptyList(),
    val staleStateDetected: Boolean = false,
    val lastTripMessage: String? = null,
    val warningToken: String? = null,
    val heatWarning: String? = null,
    val pauseToken: String? = null,
    val supportsHeatWarnings: Boolean = false,
    val supportsCameraCpu: Boolean = false,
    val liveLimitSession: String? = null,
    val acknowledgedWarning: Boolean = false,
)

data class PerfCluster(
    val id: String,
    val cores: String,
    val governor: String,
    val governors: List<String>,
    val currentKhz: Long,
    val minKhz: Long,
    val maxKhz: Long,
    val effectiveMaxKhz: Long,
    val requestedMaxKhz: Long?,
    val frequenciesKhz: List<Long>,
    val saved: Boolean = false,
    val bootEnabled: Boolean = false,
    val cflmWaltGuarded: Boolean = false,
    val activeLimiter: ThrottleLimiter? = null,
    /** Tweaks holds no maximum. [requestedMaxKhz] is then the top clock. */
    val stockMax: Boolean = false,
    /** Maximum saved before the last restart that was not applied since. */
    val idleMaxKhz: Long? = null,
    val stockGovernor: String? = null,
    /** Value that removes the maximum on this kernel. */
    val releaseMaxKhz: Long = NO_CPU_LIMIT_KHZ,
) {
    val displayTitle: String
        get() {
            val formatted = cores.trim().replace(Regex("\\s+"), ", ")
            val role = when (id) {
                "policy0" -> appString(R.string.cluster_little)
                "policy3", "policy4" -> appString(R.string.cluster_mid)
                "policy7" -> appString(R.string.cluster_prime)
                else -> id
            }
            return if (formatted.isNotEmpty()) appString(R.string.cluster_title, role, formatted) else id
        }

    /** Adds what the controller saved to a live reading. [directKhz] is a limit set without the module. */
    internal fun withSaved(saved: SavedPolicy, directKhz: Long? = null, vendorGovernor: String? = null, kernelGovernor: String? = null): PerfCluster {
        val limit = saved.maxKhz?.takeIf { it < releaseMaxKhz }
        val held = if (saved.inForce) limit else directKhz
        return copy(
            saved = saved.governor != null,
            bootEnabled = saved.atBoot,
            stockMax = held == null,
            requestedMaxKhz = held?.let { if (maxKhz > 0L) it.coerceAtMost(maxKhz) else it }
                ?: requestedMaxKhz ?: maxKhz.takeIf { it > 0L },
            idleMaxKhz = limit.takeUnless { saved.inForce },
            stockGovernor = PerfGovernorGuard.stockGovernor(governors, vendorGovernor, kernelGovernor, saved.firstGovernor),
        )
    }
}

/** Saved clocks of one CPU cluster. */
internal data class SavedPolicy(
    val governor: String? = null,
    val maxKhz: Long? = null,
    /** Applied since the last full restart. */
    val inForce: Boolean = false,
    /** Governor seen before the first change of this boot. */
    val firstGovernor: String? = null,
    val atBoot: Boolean = false,
)

data class PerfGpuControl(
    val kind: String,
    val path: String,
    val hzMultiplier: Long,
    val governor: String,
    val governors: List<String>,
    val current: Long,
    val min: Long,
    val max: Long,
    val requestedMin: Long? = null,
    val requestedMax: Long? = null,
    val busyPercent: Double? = null,
    val frequencies: List<Long>,
    val saved: Boolean = false,
    val bootEnabled: Boolean = false,
    val effectiveMax: Long? = null,
    val siopMax: Long? = null,
    val pmQosMax: Long? = null,
    val activeLimiter: ThrottleLimiter? = null,
    /** Tweaks holds no minimum or maximum. [requestedMin] and [requestedMax] are then the table's ends. */
    val stockMin: Boolean = false,
    val stockMax: Boolean = false,
    /** Saved before the last restart and not applied since. */
    val idleMin: Long? = null,
    val idleMax: Long? = null,
    val stockGovernor: String? = null,
) {
    val isExynosSgpu: Boolean get() = kind == "sgpu"

    /** Adds what the controller saved to a live reading. [direct] holds limits set without the module. */
    internal fun withSaved(governor: String?, min: Long?, max: Long?, inForce: Boolean, atBoot: Boolean, direct: Map<String, Long> = emptyMap()): PerfGpuControl {
        val savedMin = min?.takeIf { it > 0L }
        val savedMax = max?.takeIf { it > 0L }
        val heldMin = if (inForce) savedMin else direct[DirectClocks.GPU_MIN]
        val heldMax = if (inForce) savedMax else direct[DirectClocks.GPU_MAX]
        return copy(
            saved = governor != null,
            bootEnabled = atBoot,
            stockMin = heldMin == null,
            stockMax = heldMax == null,
            requestedMin = heldMin ?: frequencies.minOrNull(),
            requestedMax = heldMax ?: frequencies.maxOrNull(),
            idleMin = savedMin.takeUnless { inForce },
            idleMax = savedMax.takeUnless { inForce },
            stockGovernor = PerfGovernorGuard.stockGpuGovernor(governors),
        )
    }
}

data class PriorityLaneState(
    val resource: PriorityResource,
    val enabled: Boolean = false,
    val verifiedActive: Boolean = false,
    val maxKhz: Int? = null,
    val ceilingsKhz: List<Int> = emptyList(),
    val summary: String = appString(R.string.thermal_bypass_limit_off),
    val workerStopped: Boolean = false,
    val needsRecovery: Boolean = false,
    val supported: Boolean = true,
    val resourceRevision: Long = 0L,
    val workerSession: String? = null,
    val observedStatus: String = "UNKNOWN",
    val workerPhase: String = "UNKNOWN",
    val failureReason: String? = null,
    val sessionCurrentBoot: Boolean = true,
    val hasReadback: Boolean = false,
    val selectorByKhz: Map<Int, Int> = emptyMap(),
) {
    /** Saved as on, but nothing holds it. */
    val stopped: Boolean get() = enabled && (workerStopped || needsRecovery || !sessionCurrentBoot)
}

data class DisplayModeOption(
    val id: Int,
    val width: Int,
    val height: Int,
    val rateHz: Float,
)

data class DisplayRefreshState(
    val activeModeId: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val activeRateHz: Float? = null,
    val selected: String = "system",
    val availableModes: List<DisplayModeOption> = emptyList(),
    val capHash: String? = null,
    val priorHash: String? = null,
    val powerSupported: Boolean = false,
    val savedPowerChoice: Boolean = false,
    val powerSelected: String = "system",
    val powerHash: String? = null,
    val panelRateHz: Int? = null,
)

data class SamsungHyperProcess(val pid: Int, val start: Long, val command: String)

data class SamsungHyperRequest(
    val pid: Int,
    val requestId: Long,
    val token: Int,
    val created: String,
    val resource: String,
    val value: Int,
    val body: String,
    val indefinite: Boolean = true,
    val isGeneric: Boolean = false,
    val isSoftHint: Boolean = false,
) {
    val key: String get() = "$created|$pid|$requestId|$body"
    val controlId: String get() = "hyper:$pid:$token"
    val summaryLabel: String
        get() = when (resource) {
            "AMS_APP_SWITCH" -> appString(R.string.hyper_app_switch)
            "ANDROID_HINT_3" -> appString(R.string.hyper_framework)
            "HYPER_COMPOUND" -> body.substringBefore('#').trim()
            else -> if (value != 0) "$resource $value" else body.substringBefore('#').trim()
        }
}

data class SdhmsProcessIdentity(
    val pid: Int,
    val startTicks: Long? = null,
)

data class SdhmsThermalState(
    val hookActive: Boolean = false,
    val hookState: String = "inactive",
    val modemReady: Boolean = false,
    val modemState: String = "inactive",
    val hookPid: Int? = null,
    val liveProcessPid: Int? = null,
    val profileLabel: String? = null,
    val cpCooldownQualified: Boolean = false,
    val cpStateSummary: String? = null,
    val enabled: Boolean = false,
    val thermalDeltaC: Int = 0,
    val savedDeltaC: Int = 0,
    val liveDeltaC: Int? = null,
    val releaseBrightness: Boolean = false,
    val releaseModem: Boolean = false,
    val keepMultiWindow: Boolean = false,
    val releaseCpuCaps: Boolean = false,
    val releaseGpuCaps: Boolean = false,
    val releaseChargingCaps: Boolean = false,
    val featureLimits: List<String>? = null,
)

data class BatteryChargingTelemetry(
    val online: Boolean = false,
    val chargeType: String? = null,
    val iclMa: Int? = null,
    val fccMa: Int? = null,
    val siopLevel: Int? = null,
    val currentNowMa: Int? = null,
    val lrpTempC: Float? = null,
    val lrpTest: Int = 0,
    val batteryTempC: Float? = null,
    val lrpVoterActive: Boolean = false,
    val activeVoters: List<String> = emptyList(),
    val inputLimitOwner: String? = null,
    val chargeLimitOwner: String? = null,
)

data class SamsungControlsState(
    val isSamsung: Boolean = false,
    val lowHeatMode: Int? = null,
    val enhancedProcessing: Int? = null,
    val cpuResponsiveness: Int? = null,
    /** The firmware itself lists Processing speed as supported. */
    val processingInFirmware: Boolean = false,
    /** Support was requested through the SDHMS hook. */
    val processingSupportRequested: Boolean = false,
    /** The running SDHMS process got that answer. */
    val processingSupportApplied: Boolean = false,
    /** Current Exynos scheduler mode; null without emstune. */
    val activeMode: String? = null,
    val hyperOrphans: List<SamsungHyperRequest> = emptyList(),
    val hyperTotalActive: Int = 0,
    val hyperBinderCode: Int? = null,
    val hyperScanning: Boolean = false,
    val hyperReleasing: Boolean = false,
    val hyperLastSummary: String? = null,
) {
    val lightProfileEnabled: Boolean? get() = lowHeatMode?.let { it == 1 }
    val processingLevel: SamsungProcessingLevel?
        get() = SamsungProcessingLevel.fromSettings(enhancedProcessing, cpuResponsiveness)
    val processingWorks: Boolean get() = processingInFirmware || processingSupportApplied
}

data class PerfTelemetrySample(
    val cpuUsagePercent: Double? = null,
    val coreUsage: Map<Int, Double> = emptyMap(),
    val coreOnline: Map<Int, Boolean> = emptyMap(),
    val clusterCurrentKhz: Map<String, Long> = emptyMap(),
    val clusterMaxKhz: Map<String, Long> = emptyMap(),
    val clusterLimiters: Map<String, ThrottleLimiter> = emptyMap(),
    val gpuCurrent: Long? = null,
    val gpuBusyPercent: Double? = null,
    val gpuMin: Long? = null,
    val gpuMax: Long? = null,
    val gpuEffectiveMax: Long? = null,
    val gpuSiopMax: Long? = null,
    val gpuPmQosMax: Long? = null,
    val gpuLimiter: ThrottleLimiter? = null,
    val tmuActiveCdevs: List<String> = emptyList(),
    val chargingTelemetry: BatteryChargingTelemetry? = null,
    val panelRateHz: Int? = null,
    val samsungGpuMin: Long? = null,
    val devfreqGpuMin: Long? = null,
    val power: PowerTelemetrySnapshot? = null,
)

data class ControlFeedback(
    val message: String,
    val isError: Boolean,
    val requiresModule: Boolean = false,
)

data class PerfPreset(
    val id: String,
    val name: String,
    val summary: String,
    val values: Map<String, String>,
    val builtIn: Boolean = false,
    @StringRes val nameRes: Int? = null,
    @StringRes val summaryRes: Int? = null,
    /** Holds only the ticked settings; everything else stays as it is. */
    val picked: Boolean = false,
)

enum class HydrationPhase {
    HYDRATING,
    READY,
    NO_ROOT,
}

data class PerfTopologyHint(
    val clusterCount: Int = 3,
    val hasGpu: Boolean = true,
    val isSamsung: Boolean = true,
)

data class PresetRunState(
    val presetId: String,
    val presetName: String,
    val stepId: String? = null,
    val index: Int = 0,
    val total: Int = 0,
    val stopping: Boolean = false,
)

data class ExynosPerfUiState(
    val phase: HydrationPhase = HydrationPhase.HYDRATING,
    val topologyHint: PerfTopologyHint = PerfTopologyHint(),
    val deviceLabel: String = "",
    val socLabel: String = "",
    val bootId: String = "",
    val revision: Long = 0L,
    val priorityWorkerSession: String? = null,
    val hasRoot: Boolean? = null,
    val loading: Boolean = true,
    val monitoring: Boolean = false,
    val module: ModuleStatus = ModuleStatus(),
    val clusters: List<PerfCluster> = emptyList(),
    val gpu: PerfGpuControl? = null,
    val ufcMaxTable: List<UfcMaxRow> = emptyList(),
    val energyModel: EmsEnergyModel? = null,
    val priorities: Map<PriorityResource, PriorityLaneState> = emptyMap(),
    val display: DisplayRefreshState = DisplayRefreshState(),
    val readingDisplay: Boolean = false,
    val samsung: SamsungControlsState = SamsungControlsState(),
    val gos: GosUiState = GosUiState(),
    val sdhms: SdhmsThermalState = SdhmsThermalState(),
    val thermalBypass: ThermalBypassState = ThermalBypassState(),
    val thermal: HardwareThermalSnapshot? = null,
    val thermalError: String? = null,
    val sample: PerfTelemetrySample? = null,
    val clusterTargets: Map<String, ClusterTargetMemory> = emptyMap(),
    val gpuTarget: GpuTargetMemory? = null,
    val pendingSyncControls: Set<String> = emptySet(),
    val customPresets: List<PerfPreset> = emptyList(),
    val activePresetId: String? = null,
    /** Last applied preset. The strip shows "modified" once the state drifts from it. */
    val lastAppliedPresetId: String? = null,
    val presetRun: PresetRunState? = null,
    val presetResult: PresetOutcome? = null,
    val busyControls: Set<String> = emptySet(),
    /** Progress while "priority-recovery" is busy; null otherwise. */
    val priorityRecoveryStage: String? = null,
    val feedback: Map<String, ControlFeedback> = emptyMap(),
    val globalBanner: ControlFeedback? = null,
    val moduleExportStatus: String? = null,
    val recentLog: List<String> = emptyList(),
) {
    val isRootReady: Boolean get() = hasRoot == true
    val isExynos2200Topology: Boolean
        get() = gpu?.isExynosSgpu == true && clusters.map { it.id }.toSet() == setOf("policy0", "policy4", "policy7")
    val activePriorityCount: Int
        get() = priorities.values.count { it.enabled && !it.workerStopped && !it.needsRecovery }
    /**
     * Lanes left on that stopped by themselves. A lane being switched still shows its old readback,
     * so it is excluded.
     */
    private val stoppedLanes: List<PriorityLaneState>
        get() = if (!module.active || presetRun != null) emptyList()
        else priorities.values.filter { it.stopped && it.resource.controlKey !in busyControls }
    val priorityNeedsRecovery: Boolean get() = stoppedLanes.isNotEmpty()
    /** Session of a dead worker whose lanes are still on. */
    val deadPriorityWorker: String?
        get() = stoppedLanes.firstOrNull { it.workerStopped && it.sessionCurrentBoot }
            ?.let { it.workerSession ?: priorityWorkerSession }

    val activeThrottleAgents: List<String>
        get() {
            val agents = linkedSetOf<String>()
            val cLimiters = sample?.clusterLimiters.orEmpty()
            clusters.forEach { c ->
                val lim = cLimiters[c.id] ?: c.activeLimiter
                if (lim != null && lim.severity == ThrottleSeverity.THROTTLED) {
                    agents += lim.agent
                }
            }
            val gLim = sample?.gpuLimiter ?: gpu?.activeLimiter
            if (gLim != null && gLim.severity == ThrottleSeverity.THROTTLED) {
                agents += gLim.agent
            }
            if (sample?.tmuActiveCdevs?.isNotEmpty() == true) {
                agents += appString(R.string.limiter_tmu)
            }
            if (thermal?.mitigationActive == true) {
                agents += appString(R.string.limiter_hal)
            }
            return agents.toList()
        }
}
