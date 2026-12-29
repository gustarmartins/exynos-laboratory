package com.mekki.exynos2200.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mekki.exynos2200.R
import com.mekki.exynos2200.gos.GosAutoTempMode
import com.mekki.exynos2200.gos.GosFeatureFlag
import com.mekki.exynos2200.gos.GosGamePolicy
import com.mekki.exynos2200.gos.GosGlobalState
import com.mekki.exynos2200.gos.GosSiopMode
import com.mekki.exynos2200.perf.ExynosPerfUiState
import com.mekki.exynos2200.perf.ExynosPerfViewModel
import com.mekki.exynos2200.perf.PriorityResource
import com.mekki.exynos2200.ui.theme.LocalExynosColors
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GosTabContent(
    ui: ExynosPerfUiState,
    vm: ExynosPerfViewModel,
) {
    val gos = ui.gos
    val colors = LocalExynosColors.current
    val anyGosBusy = ui.busyControls.any { it.startsWith("gos") }
    val cpuGpuLanesActive = ui.priorities[PriorityResource.CPU_UFC]?.verifiedActive == true &&
        ui.priorities[PriorityResource.GPU]?.verifiedActive == true

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gos-tab-content"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. Header & Priority Interaction Status Card
        GosSurfaceCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.gos_card_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        gos.versionName?.let { ver ->
                            GosBadge(
                                text = stringResource(R.string.gos_version_badge, ver),
                                container = MaterialTheme.colorScheme.surfaceContainerHighest,
                                content = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        gos.global?.let { g ->
                            val (spaText, spaBg, spaFg) = when {
                                g.ipmForced -> Triple(
                                    stringResource(R.string.gos_spa_forced),
                                    colors.warning.copy(alpha = 0.16f),
                                    colors.warning,
                                )
                                g.ipmEnabled -> Triple(
                                    stringResource(R.string.gos_spa_active),
                                    MaterialTheme.colorScheme.primaryContainer,
                                    MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                else -> Triple(
                                    stringResource(R.string.gos_spa_off),
                                    MaterialTheme.colorScheme.surfaceContainerHighest,
                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            GosBadge(text = spaText, container = spaBg, content = spaFg)
                            g.ipmTargetTempDeciC?.let { deci ->
                                val baseC = deci / 10f
                                val effectiveC = baseC + (g.allowMoreHeatValue / 10f)
                                val label = String.format(Locale.ROOT, "%.0f°C LRPST", effectiveC)
                                GosBadge(
                                    text = label,
                                    container = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    content = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                IconButton(
                    onClick = { vm.refreshGos(force = true) },
                    enabled = !gos.loading && !anyGosBusy,
                    modifier = Modifier.testTag("gos-refresh-button"),
                ) {
                    if (gos.loading) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.gos_refresh),
                        )
                    }
                }
            }

            // Live interaction banner with Exynos Lab priority lanes
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (cpuGpuLanesActive) {
                    colors.success.copy(alpha = 0.12f)
                } else {
                    colors.warning.copy(alpha = 0.12f)
                },
                border = BorderStroke(
                    1.dp,
                    if (cpuGpuLanesActive) colors.success.copy(alpha = 0.3f) else colors.warning.copy(alpha = 0.3f),
                ),
            ) {
                Text(
                    text = stringResource(
                        if (cpuGpuLanesActive) R.string.gos_lanes_override_ok else R.string.gos_lanes_override_off,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (cpuGpuLanesActive) colors.success else colors.warning,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }

            // Feedback banner for GOS writes
            val gosFeedback = ui.feedback.entries.firstOrNull { it.key.startsWith("gos") }?.value
            if (gosFeedback != null) {
                Text(
                    text = gosFeedback.message,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (gosFeedback.isError) MaterialTheme.colorScheme.error else colors.success,
                )
            }
            if (gos.error != null) {
                Text(
                    text = gos.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (gos.loading && !gos.loadedOnce) {
                Text(
                    text = stringResource(R.string.gos_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (gos.loadedOnce && !gos.installed) {
                Text(
                    text = stringResource(R.string.gos_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 2. Global GOS Policy Card
        gos.global?.let { global ->
            GosGlobalControlsCard(
                global = global,
                busy = anyGosBusy,
                onMode = vm::applyGosGlobalMode,
                onAllowMoreHeat = vm::applyGosAllowMoreHeat,
                onAutoTemp = vm::applyGosAutoTempControl,
            )
        }

        // 3. Installed Games & Silent Scaling Audit Card
        if (gos.loadedOnce && gos.installed && gos.enabled) {
            GosGamesCard(
                games = gos.games,
                downscaledCount = gos.downscaledCount,
                busyControls = ui.busyControls,
                anyBusy = anyGosBusy,
                onUnlockAllNative = vm::unlockAllDownscaledGosGames,
                onSetResolution = vm::applyGosGameResolution,
                onSetFpsCap = vm::applyGosGameFpsCap,
                onSetMode = vm::applyGosGameMode,
            )
        }

        // 4. Collapsible Feature Flags Drawer
        gos.global?.featureFlags?.takeIf { it.isNotEmpty() }?.let { flags ->
            GosFeatureFlagsCard(flags = flags)
        }
    }
}

@Composable
private fun GosGlobalControlsCard(
    global: GosGlobalState,
    busy: Boolean,
    onMode: (GosSiopMode) -> Unit,
    onAllowMoreHeat: (Boolean) -> Unit,
    onAutoTemp: (GosAutoTempMode) -> Unit,
) {
    GosSurfaceCard {
        Text(
            text = stringResource(R.string.gos_global_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.gos_mode_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().testTag("gos-siop-mode-row"),
            ) {
                GosSiopMode.entries.forEachIndexed { idx, mode ->
                    SegmentedButton(
                        selected = global.siopMode == mode,
                        onClick = { onMode(mode) },
                        enabled = !busy,
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = GosSiopMode.entries.size),
                        icon = {},
                        label = { Text(stringResource(mode.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
            Text(
                text = stringResource(global.siopMode.summaryRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        // Alternate thermal headroom (+3C / allow_more_heat_value)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = stringResource(R.string.gos_more_heat_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = stringResource(R.string.gos_more_heat_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = global.allowMoreHeatEnabled,
                onCheckedChange = onAllowMoreHeat,
                enabled = !busy,
                modifier = Modifier.testTag("gos-more-heat-switch"),
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        // Game Auto Temperature Control (secure setting)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.gos_auto_temp_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(R.string.gos_auto_temp_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().testTag("gos-autotemp-row"),
            ) {
                GosAutoTempMode.entries.forEachIndexed { idx, mode ->
                    SegmentedButton(
                        selected = global.autoTempControl == mode,
                        onClick = { onAutoTemp(mode) },
                        enabled = !busy,
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = GosAutoTempMode.entries.size),
                        icon = {},
                        label = { Text(stringResource(mode.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GosGamesCard(
    games: List<GosGamePolicy>,
    downscaledCount: Int,
    busyControls: Set<String>,
    anyBusy: Boolean,
    onUnlockAllNative: () -> Unit,
    onSetResolution: (String, Float?) -> Unit,
    onSetFpsCap: (String, Float?) -> Unit,
    onSetMode: (String, GosSiopMode?) -> Unit,
) {
    val colors = LocalExynosColors.current
    var expandedPkg by rememberSaveable { mutableStateOf<String?>(null) }

    GosSurfaceCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.gos_games_title, games.size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            if (downscaledCount > 0) {
                FilledTonalButton(
                    onClick = onUnlockAllNative,
                    enabled = !anyBusy,
                    modifier = Modifier.testTag("gos-unlock-all-native"),
                ) {
                    Text(stringResource(R.string.gos_unlock_all_native))
                }
            }
        }

        if (downscaledCount > 0) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.warning.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.35f)),
            ) {
                Text(
                    text = stringResource(R.string.gos_games_downscaled_banner, downscaledCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warning,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }

        if (games.isEmpty()) {
            Text(
                text = stringResource(R.string.gos_games_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            games.forEachIndexed { idx, game ->
                if (idx > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
                val expanded = expandedPkg == game.packageName
                val rowBusy = anyBusy || "gos-game:${game.packageName}" in busyControls
                GosGameRow(
                    game = game,
                    expanded = expanded,
                    busy = rowBusy,
                    onToggle = { expandedPkg = if (expanded) null else game.packageName },
                    onSetResolution = { onSetResolution(game.packageName, it) },
                    onSetFpsCap = { onSetFpsCap(game.packageName, it) },
                    onSetMode = { onSetMode(game.packageName, it) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GosGameRow(
    game: GosGamePolicy,
    expanded: Boolean,
    busy: Boolean,
    onToggle: () -> Unit,
    onSetResolution: (Float?) -> Unit,
    onSetFpsCap: (Float?) -> Unit,
    onSetMode: (GosSiopMode?) -> Unit,
) {
    val colors = LocalExynosColors.current
    val dssLabel = if (game.effectiveDssPercent >= 99.5f) {
        "100"
    } else {
        String.format(Locale.ROOT, "%.1f", game.effectiveDssPercent).removeSuffix(".0")
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = game.appLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (game.appLabel != game.packageName) {
                    Text(
                        text = game.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GosBadge(
                    text = stringResource(R.string.gos_game_res_badge, dssLabel),
                    container = if (game.isDownscaled) {
                        colors.warning.copy(alpha = 0.18f)
                    } else {
                        colors.success.copy(alpha = 0.14f)
                    },
                    content = if (game.isDownscaled) colors.warning else colors.success,
                )
                if (game.isFpsCapped) {
                    GosBadge(
                        text = stringResource(R.string.gos_game_fps_badge, game.effectiveFpsCap.roundToInt()),
                        container = colors.warning.copy(alpha = 0.18f),
                        content = colors.warning,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Resolution (DSS) quick chips
                Text(
                    text = stringResource(R.string.gos_game_res_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = game.resolutionUsingPkgValue && game.customDss >= 99.5f,
                        onClick = { onSetResolution(100f) },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.gos_game_res_native)) },
                    )
                    listOf(85f, 75f).forEach { pct ->
                        FilterChip(
                            selected = game.resolutionUsingPkgValue && kotlin.math.abs(game.customDss - pct) < 1f,
                            onClick = { onSetResolution(pct) },
                            enabled = !busy,
                            label = { Text("${pct.roundToInt()}%") },
                        )
                    }
                    FilterChip(
                        selected = !game.resolutionUsingPkgValue,
                        onClick = { onSetResolution(null) },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.gos_game_res_default)) },
                    )
                }

                // Frame rate cap (DFS) quick chips
                Text(
                    text = stringResource(R.string.gos_game_fps_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(120f, 90f, 60f).forEach { fps ->
                        FilterChip(
                            selected = game.dfsUsingPkgValue && kotlin.math.abs(game.customDfs - fps) < 1f,
                            onClick = { onSetFpsCap(fps) },
                            enabled = !busy,
                            label = { Text("${fps.roundToInt()} FPS") },
                        )
                    }
                    FilterChip(
                        selected = !game.dfsUsingPkgValue,
                        onClick = { onSetFpsCap(null) },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.gos_game_fps_default)) },
                    )
                }

                // Per-game GOS mode
                Text(
                    text = stringResource(R.string.gos_game_mode_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = !game.siopUsingPkgValue,
                        onClick = { onSetMode(null) },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.gos_game_mode_global)) },
                    )
                    GosSiopMode.entries.forEach { mode ->
                        FilterChip(
                            selected = game.siopUsingPkgValue && game.customSiopMode == mode,
                            onClick = { onSetMode(mode) },
                            enabled = !busy,
                            label = { Text(stringResource(mode.labelRes)) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GosFeatureFlagsCard(flags: Map<String, GosFeatureFlag>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val colors = LocalExynosColors.current
    val ordered = flags.values.sortedBy { it.name }

    GosSurfaceCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.gos_flags_title, ordered.size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ordered.forEach { f ->
                    val status = when {
                        f.forced -> stringResource(R.string.gos_flag_forced)
                        f.effectiveEnabled -> stringResource(R.string.gos_flag_on)
                        else -> stringResource(R.string.gos_flag_off)
                    }
                    val (bg, fg) = when {
                        f.forced -> colors.warning.copy(alpha = 0.16f) to colors.warning
                        f.effectiveEnabled -> colors.success.copy(alpha = 0.14f) to colors.success
                        else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    GosBadge(text = "${f.name} · $status", container = bg, content = fg)
                }
            }
        }
    }
}

@Composable
private fun GosSurfaceCard(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun GosBadge(
    text: String,
    container: Color,
    content: Color,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = container,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
