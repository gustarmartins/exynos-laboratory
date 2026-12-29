package com.mekki.exynos2200.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mekki.exynos2200.R
import com.mekki.exynos2200.perf.ExynosPerfUiState
import com.mekki.exynos2200.perf.PerfPreset
import com.mekki.exynos2200.perf.PerfPresets
import com.mekki.exynos2200.perf.PresetChangeRow
import com.mekki.exynos2200.perf.PresetDiff
import com.mekki.exynos2200.perf.PresetOutcome
import com.mekki.exynos2200.perf.PresetSteps
import com.mekki.exynos2200.perf.STOCK_CLOCK
import com.mekki.exynos2200.perf.SamsungProcessingLevel
import com.mekki.exynos2200.ui.theme.LocalExynosColors

@Composable
internal fun presetDisplayName(preset: PerfPreset): String = preset.nameRes?.let { stringResource(it) } ?: preset.name

@Composable
private fun clusterName(id: String): String = when (id) {
    "policy0" -> stringResource(R.string.cluster_little)
    "policy3", "policy4" -> stringResource(R.string.cluster_mid)
    "policy7" -> stringResource(R.string.cluster_prime)
    else -> id
}

@Composable
internal fun presetStepLabel(stepId: String): String = when {
    stepId == "cpuPriority" -> stringResource(R.string.priority_cpu_title)
    stepId == "littleHeadroom" -> stringResource(R.string.priority_little_title)
    stepId == "gpuPriority" -> stringResource(R.string.priority_gpu_title)
    stepId == "gpu" -> stringResource(R.string.preset_row_gpu)
    stepId == "display" -> stringResource(R.string.display_title)
    stepId == "samsung.lightProfile" -> stringResource(R.string.samsung_profile_label)
    stepId == PresetSteps.THERMAL -> stringResource(R.string.thermal_bypass_title)
    stepId.startsWith("policy") -> clusterName(stepId)
    else -> presetSettingLabel(stepId)
}

@Composable
internal fun presetRowLabel(row: PresetChangeRow): String = when {
    row.id == "cpuPriority" -> stringResource(R.string.priority_cpu_title)
    row.id == "gpuPriority" -> stringResource(R.string.priority_gpu_title)
    row.id == "littleHeadroom" -> stringResource(R.string.priority_little_title)
    row.id == "cpu.governor" -> stringResource(R.string.preset_row_cpu_governor)
    row.id == "gpu.range" -> stringResource(R.string.preset_row_gpu_range)
    row.id == "samsung.lightProfile" -> stringResource(R.string.samsung_profile_label)
    row.id == PresetSteps.THERMAL -> stringResource(R.string.thermal_bypass_title)
    row.id.startsWith("policy") && row.id.endsWith(".max") ->
        stringResource(R.string.preset_row_cluster_max, clusterName(row.id.substringBefore('.')))
    row.id.startsWith("policy") && row.id.endsWith(".governor") ->
        stringResource(R.string.preset_row_cluster_governor, clusterName(row.id.substringBefore('.')))
    else -> presetSettingLabel(row.id)
}

/** The current ([target] false) or preset ([target] true) side of a row. */
@Composable
internal fun presetRowValue(row: PresetChangeRow, state: ExynosPerfUiState, target: Boolean): String {
    fun pick(key: String): String? = if (target) row.targetOf(key) else row.currentOf(key)
    val unknown = stringResource(R.string.preset_value_unknown)
    return when (row.id) {
        "cpuPriority", "gpuPriority" -> {
            val prefix = row.id
            val enabled = pick("$prefix.enabled")
            val max = pick("$prefix.maximum")
            when {
                enabled == null -> unknown
                enabled == "false" -> stringResource(R.string.value_off)
                max != null -> stringResource(R.string.freq_mhz_value, max)
                else -> stringResource(R.string.value_on)
            }
        }
        "cpu.governor" -> pick(row.keys.first()) ?: unknown
        "gpu.range" -> {
            val min = pick("gpu.min")
            val max = pick("gpu.max")
            when {
                min == STOCK_CLOCK && max == STOCK_CLOCK -> stringResource(R.string.clock_stock)
                min != null && max != null && STOCK_CLOCK in listOf(min, max) -> stringResource(
                    R.string.preset_value_range_mixed,
                    presetSettingValue(state, "gpu.min", min),
                    presetSettingValue(state, "gpu.max", max),
                )
                min != null && max != null -> stringResource(R.string.preset_value_range, min, max)
                max != null -> presetSettingValue(state, "gpu.max", max)
                min != null -> presetSettingValue(state, "gpu.min", min)
                else -> unknown
            }
        }
        "sdhms.thermalDeltaC" -> pick("sdhms.thermalDeltaC")?.toIntOrNull()?.let {
            stringResource(R.string.preset_value_delta, if (it > 0) "+$it" else "$it")
        } ?: unknown
        "samsung.lightProfile" -> when (pick("samsung.lightProfile")) {
            "true" -> stringResource(R.string.samsung_profile_light)
            "false" -> stringResource(R.string.samsung_profile_standard)
            else -> unknown
        }
        PresetSteps.THERMAL -> thermalSummary(row, target) ?: unknown
        else -> {
            val key = row.keys.first()
            pick(key)?.let { presetSettingValue(state, key, it) } ?: unknown
        }
    }
}

@Composable
private fun thermalSummary(row: PresetChangeRow, target: Boolean): String? {
    fun pick(key: String): String? = if (target) row.targetOf(key) else row.currentOf(key)
    val active = pick("thermalBypass.active") ?: return null
    if (active != "true") return stringResource(R.string.value_off)
    val layers = buildList {
        if (pick("thermalBypass.cpuTmu") == "true") add(stringResource(R.string.preset_tb_layer_cpu))
        if (pick("thermalBypass.gpuTmu") == "true") add(stringResource(R.string.preset_tb_layer_gpu))
        if (pick("thermalBypass.auxTmu") == "true") add(stringResource(R.string.preset_tb_layer_aux))
        if (pick("thermalBypass.directLimits") == "true") add(stringResource(R.string.preset_tb_layer_caps))
    }
    val bat = pick("thermalBypass.batLimitC")?.toIntOrNull() ?: 0
    val soc = pick("thermalBypass.socLimitC")?.toIntOrNull() ?: 0
    val watchdog = pick("thermalBypass.watchdog") != "false"
    val limits = when {
        !watchdog -> stringResource(R.string.preset_tb_no_watchdog)
        bat > 0 && soc > 0 -> stringResource(
            R.string.preset_tb_limits,
            stringResource(R.string.temperature_value, bat.toString()),
            stringResource(R.string.temperature_value, soc.toString()),
        )
        bat > 0 -> stringResource(R.string.preset_tb_battery_only, stringResource(R.string.temperature_value, bat.toString()))
        soc > 0 -> stringResource(R.string.preset_tb_chip_only, stringResource(R.string.temperature_value, soc.toString()))
        else -> stringResource(R.string.preset_tb_alerts_only)
    }
    val detail = (layers + limits).joinToString(" · ")
    return stringResource(R.string.preset_tb_on, detail)
}

@Composable
private fun ReviewRow(
    row: PresetChangeRow,
    state: ExynosPerfUiState,
    showFrom: Boolean,
    checked: Boolean = true,
    onCheckedChange: ((Boolean) -> Unit)? = null,
) {
    val colors = LocalExynosColors.current
    val tint = when {
        !checked -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        row.warning -> colors.warning
        else -> MaterialTheme.colorScheme.onSurface
    }
    val base = Modifier.fillMaxWidth().testTag("preset-row-${row.id}")
    Row(
        if (onCheckedChange == null) base.padding(vertical = 3.dp)
        else base.heightIn(min = 44.dp).toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange),
        verticalAlignment = if (onCheckedChange == null) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (onCheckedChange != null) Checkbox(checked = checked, onCheckedChange = null)
        if (row.warning) {
            Icon(Icons.Outlined.WarningAmber, null, Modifier.size(16.dp).padding(top = 2.dp), tint = tint)
        }
        Text(presetRowLabel(row), style = MaterialTheme.typography.bodyMedium, color = tint, modifier = Modifier.weight(1f))
        val to = presetRowValue(row, state, target = true)
        Text(
            if (showFrom) "${presetRowValue(row, state, target = false)} → $to" else to,
            style = MaterialTheme.typography.bodyMedium,
            color = if (showFrom) tint else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Nothing changes until Apply, and only ticked rows are sent. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PresetReviewSheet(
    preset: PerfPreset,
    state: ExynosPerfUiState,
    onDismiss: () -> Unit,
    onApply: (PerfPreset) -> Unit,
    onUpdate: (() -> Unit)? = null,
    onRename: ((String) -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        PresetReviewContent(preset, state, onDismiss, onApply, onUpdate, onRename, onDelete)
    }
}

@Composable
internal fun PresetReviewContent(
    preset: PerfPreset,
    state: ExynosPerfUiState,
    onDismiss: () -> Unit,
    onApply: (PerfPreset) -> Unit,
    onUpdate: (() -> Unit)? = null,
    onRename: ((String) -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val diff = remember(preset, state) { PresetDiff.of(preset, state) }
    // Keyed by setting, not by row: governor rows fold and split as the live state changes.
    var skipped by rememberSaveable(preset.id) { mutableStateOf(emptyList<String>()) }
    val chosen = diff.changes.filter { row -> row.keys.none { it in skipped } }
    var showUnchanged by rememberSaveable(preset.id) { mutableStateOf(false) }
    var confirmDelete by remember(preset.id) { mutableStateOf(false) }
    var confirmUpdate by remember(preset.id) { mutableStateOf(false) }
    var renaming by rememberSaveable(preset.id) { mutableStateOf(false) }
    var newName by rememberSaveable(preset.id) { mutableStateOf(preset.name) }
    val busy = state.presetRun != null

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 12.dp)
            .navigationBarsPadding()
            .testTag("preset-review-sheet"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(presetDisplayName(preset), style = MaterialTheme.typography.titleLarge)
        val summary = preset.summaryRes?.let { stringResource(it) } ?: preset.summary
        if (summary.isNotBlank()) {
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider()
        if (diff.changes.isEmpty()) {
            Text(stringResource(R.string.preset_review_none), style = MaterialTheme.typography.bodyMedium)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (chosen.size == diff.changes.size) stringResource(R.string.preset_review_changes)
                    else stringResource(R.string.preset_review_selected, chosen.size, diff.changes.size),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        skipped = if (chosen.size < diff.changes.size) emptyList() else diff.changes.flatMap { it.keys }
                    },
                    modifier = Modifier.testTag("preset-review-select-all"),
                ) {
                    Text(
                        stringResource(
                            if (chosen.size < diff.changes.size) R.string.preset_review_select_all
                            else R.string.preset_review_select_none,
                        ),
                    )
                }
            }
            diff.changes.forEach { row ->
                ReviewRow(row, state, showFrom = true, checked = row in chosen, onCheckedChange = { on ->
                    // The support switch only serves the speed above it, so it follows that row.
                    val keys = if (row.id == "samsung.processing") row.keys + PerfPresets.PROCESSING_SUPPORT else row.keys
                    skipped = if (on) skipped - keys.toSet() else skipped + (keys - skipped.toSet())
                })
            }
            if (chosen.size < diff.changes.size) {
                Text(
                    stringResource(R.string.preset_review_untouched),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val speed = preset.values["samsung.processing"]
        if (state.samsung.isSamsung && !state.samsung.processingWorks && !state.sdhms.hookActive &&
            (speed == SamsungProcessingLevel.HIGH.name || speed == SamsungProcessingLevel.MAXIMUM.name)
        ) {
            Text(
                stringResource(R.string.preset_review_speed_needs_hook),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (diff.unchanged.isNotEmpty()) {
            TextButton(
                onClick = { showUnchanged = !showUnchanged },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp),
            ) {
                Text(stringResource(R.string.preset_review_unchanged, diff.unchanged.size) + if (showUnchanged) "  ▴" else "  ▸")
            }
            if (showUnchanged) diff.unchanged.forEach { ReviewRow(it, state, showFrom = false) }
        }

        if (!preset.builtIn && (onUpdate != null || onRename != null || onDelete != null)) {
            HorizontalDivider()
            if (renaming && onRename != null) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text(stringResource(R.string.preset_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { renaming = false; newName = preset.name }) { Text(stringResource(R.string.action_cancel)) }
                    TextButton(
                        onClick = { onRename(newName.trim()); renaming = false },
                        enabled = newName.isNotBlank(),
                    ) { Text(stringResource(R.string.action_save)) }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    onUpdate?.let { update ->
                        TextButton(
                            onClick = {
                                if (confirmUpdate) {
                                    update()
                                    confirmUpdate = false
                                } else confirmUpdate = true
                            },
                            enabled = !busy,
                        ) {
                            Text(stringResource(if (confirmUpdate) R.string.preset_review_update_confirm else R.string.preset_review_update))
                        }
                    }
                    onRename?.let { TextButton(onClick = { renaming = true }) { Text(stringResource(R.string.preset_review_rename)) } }
                    onDelete?.let { delete ->
                        TextButton(onClick = { if (confirmDelete) delete() else confirmDelete = true }) {
                            Text(
                                stringResource(if (confirmDelete) R.string.preset_review_delete_confirm else R.string.preset_review_delete),
                                color = if (confirmDelete) LocalExynosColors.current.danger else Color.Unspecified,
                            )
                        }
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onDismiss) {
                Text(stringResource(if (diff.changes.isEmpty()) R.string.action_close else R.string.action_cancel))
            }
            if (diff.changes.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onApply(if (chosen.size == diff.changes.size) preset else diff.pick(preset, chosen)) },
                    enabled = !busy && chosen.isNotEmpty(),
                    modifier = Modifier.testTag("preset-review-apply"),
                ) { Text(pluralStringResource(R.plurals.preset_review_apply, chosen.size, chosen.size)) }
            }
        }
    }
}

/** Progress, result or "modified" line under the preset chips. */
@Composable
internal fun PresetStatusLine(
    ui: ExynosPerfUiState,
    presets: List<PerfPreset>,
    onStop: () -> Unit,
    onRetry: (PerfPreset) -> Unit,
    onDismissResult: () -> Unit,
    onSaveAsNew: () -> Unit,
) {
    val run = ui.presetRun
    val result = ui.presetResult
    when {
        run != null -> Column(Modifier.fillMaxWidth().testTag("preset-progress"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                val name = presets.firstOrNull { it.id == run.presetId }?.let { presetDisplayName(it) } ?: run.presetName
                Text(
                    when {
                        run.stopping -> stringResource(R.string.preset_stopping)
                        run.stepId != null && run.total > 0 ->
                            stringResource(R.string.preset_running_step, name, run.index, run.total, presetStepLabel(run.stepId))
                        else -> stringResource(R.string.preset_running, name)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onStop,
                    enabled = !run.stopping,
                    modifier = Modifier.heightIn(min = 30.dp).testTag("preset-stop"),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) { Text(stringResource(R.string.preset_stop)) }
            }
            if (run.total > 0) {
                LinearProgressIndicator(progress = { run.index.toFloat() / run.total }, modifier = Modifier.fillMaxWidth())
            }
        }
        result != null -> PresetResultLine(result, presets, onRetry, onDismissResult)
        else -> {
            val active = presets.firstOrNull { it.id == ui.activePresetId }
            val last = presets.firstOrNull { it.id == ui.lastAppliedPresetId }
            if (active != null) {
                Text(
                    active.summaryRes?.let { stringResource(it) } ?: active.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (last != null) {
                val changed = remember(last, ui) { PresetDiff.of(last, ui).changes.take(2) }
                if (changed.isNotEmpty()) {
                    val names = changed.map { "${presetRowLabel(it)} ${presetRowValue(it, ui, target = false)}" }
                    Row(
                        Modifier.fillMaxWidth().testTag("preset-modified"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.preset_modified, presetDisplayName(last), names.joinToString(", ")),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onSaveAsNew,
                            modifier = Modifier.heightIn(min = 30.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) { Text(stringResource(R.string.preset_save_as_new)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetResultLine(
    result: PresetOutcome,
    presets: List<PerfPreset>,
    onRetry: (PerfPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalExynosColors.current
    val preset = presets.firstOrNull { it.id == result.presetId }
    val name = preset?.let { presetDisplayName(it) } ?: result.presetName
    var expanded by remember(result) { mutableStateOf(false) }
    val problem = result.refused != null || result.failed.isNotEmpty()
    val tint = when {
        result.thermalFailed -> colors.danger
        problem -> colors.warning
        else -> colors.success
    }
    Column(Modifier.fillMaxWidth().testTag("preset-result"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
                if (problem) Icons.Outlined.WarningAmber else Icons.Outlined.CheckCircle,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(14.dp),
            )
            val text = when {
                result.refused != null -> result.refused
                result.failed.isNotEmpty() ->
                    pluralStringResource(R.plurals.preset_result_failed, result.failed.size, result.failed.size, name)
                else -> buildList {
                    add(
                        if (result.applied.isEmpty() && result.kept.isEmpty() && result.stopped.isEmpty()) {
                            stringResource(R.string.preset_result_nothing, name)
                        } else if (result.picked != null) {
                            pluralStringResource(R.plurals.preset_result_picked, result.applied.size, result.applied.size, name)
                        } else stringResource(R.string.preset_result_applied, name),
                    )
                    if (result.kept.isNotEmpty()) {
                        add(pluralStringResource(R.plurals.preset_result_kept, result.kept.size, result.kept.size))
                    }
                    if (result.stopped.isNotEmpty()) {
                        add(pluralStringResource(R.plurals.preset_result_stopped, result.stopped.size, result.stopped.size))
                    }
                    if (result.skippedModuleLanes > 0) {
                        add(
                            pluralStringResource(
                                R.plurals.preset_result_needs_module,
                                result.skippedModuleLanes,
                                result.skippedModuleLanes,
                            ),
                        )
                    }
                }.joinToString(" · ")
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = tint, modifier = Modifier.weight(1f))
            if (result.failed.isNotEmpty()) {
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.heightIn(min = 28.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) { Text(stringResource(if (expanded) R.string.preset_result_hide else R.string.preset_result_details)) }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(22.dp)) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.cd_dismiss_message),
                    tint = tint.copy(alpha = 0.75f),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        if (expanded) {
            result.failed.forEach { failure ->
                Text(
                    "${presetStepLabel(failure.stepId)}: ${failure.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 20.dp),
                )
            }
            if (preset != null) {
                TextButton(onClick = { onRetry(result.picked ?: preset) }, modifier = Modifier.padding(start = 12.dp)) {
                    Text(stringResource(R.string.preset_result_retry))
                }
            }
        }
    }
}
