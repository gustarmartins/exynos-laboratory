package com.mekki.exynos2200.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mekki.exynos2200.R
import com.mekki.exynos2200.perf.ExynosPerfUiState
import com.mekki.exynos2200.perf.PerfPresets
import com.mekki.exynos2200.perf.STOCK_CLOCK

@Composable
internal fun SaveCurrentPresetDialog(
    state: ExynosPerfUiState,
    onDismiss: () -> Unit,
    onSave: (name: String, summary: String, values: Map<String, String>) -> Unit,
) {
    val snapshot = remember(state) { PerfPresets.captureCurrentValues(state) }
    var name by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf("") }
    var showValues by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.preset_save_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.preset_name_label)) },
                    placeholder = { Text(stringResource(R.string.preset_name_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = summary,
                    onValueChange = { summary = it },
                    label = { Text(stringResource(R.string.preset_note_label)) },
                    placeholder = { Text(stringResource(R.string.preset_note_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { showValues = !showValues }) {
                    Text(if (showValues) stringResource(R.string.preset_values_hide)
                        else stringResource(R.string.preset_captured_values, snapshot.size))
                }
                if (showValues) snapshot.entries.forEach { (k, v) ->
                    Text(
                        stringResource(R.string.preset_entry, presetSettingLabel(k), presetSettingValue(state, k, v)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name.trim(), summary.trim(), snapshot); onDismiss() },
                enabled = name.isNotBlank() && snapshot.isNotEmpty(),
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
internal fun presetSettingLabel(key: String): String {
    val label = when (key) {
        "gpu.governor" -> R.string.preset_gpu_governor
        "gpu.min" -> R.string.priority_interaction_src_gpu_min
        "gpu.max" -> R.string.priority_interaction_src_gpu_max
        "gpuPriority.enabled" -> R.string.priority_gpu_title
        "gpuPriority.maximum" -> R.string.preset_gpu_priority_max
        "cpuPriority.enabled" -> R.string.priority_cpu_title
        "cpuPriority.maximum" -> R.string.priority_cpu_freq_label
        "littleHeadroom.enabled" -> R.string.priority_little_title
        "display.refreshRate" -> R.string.display_title
        "samsung.lightProfile" -> R.string.samsung_profile_light
        "samsung.processing" -> R.string.samsung_processing_label
        PerfPresets.PROCESSING_SUPPORT -> R.string.processing_support_title
        "sdhms.enabled" -> R.string.sdhms_title
        "sdhms.thermalDeltaC" -> R.string.sdhms_heat_threshold_label
        "sdhms.releaseBrightness" -> R.string.sdhms_brightness_title
        "sdhms.releaseModem" -> R.string.sdhms_modem_title
        "sdhms.keepMultiWindow" -> R.string.sdhms_multiwindow_title
        "sdhms.releaseCpuCaps" -> R.string.sdhms_cpu_cap_title
        "sdhms.releaseGpuCaps" -> R.string.sdhms_gpu_cap_title
        "sdhms.releaseChargingCaps" -> R.string.sdhms_charging_title
        "thermalBypass.active" -> R.string.thermal_bypass_title
        "thermalBypass.cpuTmu" -> R.string.thermal_bypass_cpu_tmu_title
        "thermalBypass.gpuTmu" -> R.string.thermal_bypass_gpu_tmu_title
        "thermalBypass.auxTmu" -> R.string.thermal_bypass_aux_tmu_title
        "thermalBypass.directLimits" -> R.string.thermal_bypass_direct_limits_title
        "thermalBypass.watchdog" -> R.string.thermal_bypass_watchdog_title
        "thermalBypass.batLimitC" -> R.string.thermal_bypass_bat_limit_label
        "thermalBypass.socLimitC" -> R.string.thermal_bypass_soc_limit_label
        "thermalBypass.chargingGuard" -> R.string.thermal_bypass_charging_guard_title
        "thermalBypass.chargingMaxC" -> R.string.thermal_bypass_charge_bat_limit_label
        else -> return stringResource(
            if (key.endsWith(".governor")) R.string.preset_cpu_governor else R.string.preset_cpu_ceiling,
            key.substringBefore('.'),
        )
    }
    return stringResource(label)
}

@Composable
internal fun presetSettingValue(state: ExynosPerfUiState, key: String, value: String): String = when {
    value == "true" -> stringResource(R.string.value_on)
    value == "false" -> stringResource(R.string.value_off)
    value == "system" -> stringResource(R.string.display_system)
    key == "samsung.processing" -> when (value) {
        "OPTIMIZED" -> stringResource(R.string.samsung_processing_optimized)
        "HIGH" -> stringResource(R.string.samsung_processing_high)
        "MAXIMUM" -> stringResource(R.string.samsung_processing_maximum)
        else -> value
    }
    value == STOCK_CLOCK -> stringResource(R.string.clock_stock)
    key.endsWith(".max") || key.endsWith(".min") || key.endsWith(".maximum") ->
        stringResource(R.string.freq_mhz_value, value)
    key.endsWith("LimitC") && value == "0" -> stringResource(R.string.thermal_bypass_limit_off)
    key.endsWith("C") -> stringResource(R.string.temperature_value, value)
    key == "display.refreshRate" -> {
        val rate = state.display.availableModes.find { it.id.toString() == value }?.rateHz
        if (rate == null) stringResource(R.string.preset_display_mode, value)
        else stringResource(R.string.display_hz_value, kotlin.math.round(rate).toInt())
    }
    else -> value
}
