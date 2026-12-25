package com.mekki.exynos2200.perf

import com.mekki.exynos2200.R
import com.mekki.exynos2200.appString

/** Lets a running preset report progress, stop between steps and yield to manual changes. */
class PresetApplyHooks(
    val onStep: (stepId: String, index: Int, total: Int) -> Unit = { _, _, _ -> },
    val shouldStop: () -> Boolean = { false },
    /** True when the control behind [controlKey] was changed by hand while the preset ran. */
    val ownerTouched: (controlKey: String) -> Boolean = { false },
)

data class PresetStepFailure(val stepId: String, val reason: String) {
    val thermal: Boolean get() = stepId == PresetSteps.THERMAL
}

data class PresetOutcome(
    val presetId: String,
    val presetName: String,
    val applied: List<String> = emptyList(),
    val kept: List<String> = emptyList(),
    val failed: List<PresetStepFailure> = emptyList(),
    val stopped: List<String> = emptyList(),
    val skippedModuleLanes: Int = 0,
    /** A precondition refused the preset before any step ran. */
    val refused: String? = null,
    val refusedThermal: Boolean = false,
    /** Set for a partial apply, so Retry sends the same settings. */
    val picked: PerfPreset? = null,
) {
    val thermalFailed: Boolean get() = failed.any { it.thermal } || refusedThermal

    /** Summary for the Quick Settings tile and the app log. */
    fun toActionResult(): ActionResult = when {
        refused != null -> ActionResult.error(refused)
        failed.isNotEmpty() -> ActionResult.error(
            appString(
                R.string.preset_partial, applied.size, presetName,
                failed.joinToString("; ") { "${it.stepId}: ${it.reason}" },
            ),
        )
        skippedModuleLanes > 0 -> ActionResult.success(
            appString(R.string.preset_direct, presetName, skippedModuleLanes),
            showNotice = true,
        )
        else -> ActionResult.success(appString(R.string.preset_applied, presetName))
    }
}

object PresetSteps {
    const val THERMAL = "thermalBypass"

    /** Control key a manual edit uses for each preset step. */
    fun controlKey(stepId: String): String = when (stepId) {
        "cpuPriority" -> PriorityResource.CPU_UFC.controlKey
        "littleHeadroom" -> PriorityResource.LITTLE_HEADROOM.controlKey
        "gpuPriority" -> PriorityResource.GPU.controlKey
        "gpu" -> "gpu"
        "display" -> "display"
        "samsung.lightProfile" -> "samsung-profile"
        "samsung.processing" -> "samsung-processing"
        PerfPresets.PROCESSING_SUPPORT -> "samsung-support"
        "sdhms.enabled" -> "sdhms-enabled"
        "sdhms.thermalDeltaC" -> "sdhms-delta"
        "sdhms.releaseBrightness" -> "sdhms-brightness"
        "sdhms.releaseModem" -> "sdhms-modem"
        "sdhms.keepMultiWindow" -> "sdhms-multiwindow"
        "sdhms.releaseCpuCaps" -> "sdhms-cpu-caps"
        "sdhms.releaseGpuCaps" -> "sdhms-gpu-caps"
        "sdhms.releaseChargingCaps" -> "sdhms-charging"
        THERMAL -> "thermal-bypass"
        else -> stepId // CPU clusters use their policy id.
    }
}

internal class PresetStep(val id: String, val run: suspend () -> ActionResult)

/** Runs [steps] in order. Manual changes win; Stop ends the run between steps. */
internal suspend fun runPresetSteps(
    presetId: String,
    presetName: String,
    steps: List<PresetStep>,
    hooks: PresetApplyHooks,
    skippedModuleLanes: Int,
): PresetOutcome {
    val applied = mutableListOf<String>()
    val kept = mutableListOf<String>()
    val failed = mutableListOf<PresetStepFailure>()
    val stopped = mutableListOf<String>()
    for ((index, step) in steps.withIndex()) {
        if (hooks.shouldStop()) {
            stopped += steps.drop(index).map { it.id }
            break
        }
        val control = PresetSteps.controlKey(step.id)
        if (hooks.ownerTouched(control)) {
            kept += step.id
            continue
        }
        hooks.onStep(step.id, index + 1, steps.size)
        val result = step.run()
        when {
            // Changed by hand while the step ran; keep that value.
            hooks.ownerTouched(control) -> kept += step.id
            result.ok -> applied += step.id
            else -> failed += PresetStepFailure(step.id, result.message)
        }
    }
    return PresetOutcome(presetId, presetName, applied, kept, failed, stopped, skippedModuleLanes)
}
