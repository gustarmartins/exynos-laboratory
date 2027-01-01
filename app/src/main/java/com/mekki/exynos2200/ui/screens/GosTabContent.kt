package com.mekki.exynos2200.ui.screens

import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.mekki.exynos2200.R
import com.mekki.exynos2200.gos.GosAutoTempMode
import com.mekki.exynos2200.gos.GosFeatureFlag
import com.mekki.exynos2200.gos.GosGamePolicy
import com.mekki.exynos2200.gos.GosGlobalState
import com.mekki.exynos2200.gos.GosSavedPrefs
import com.mekki.exynos2200.gos.GosSiopMode
import com.mekki.exynos2200.perf.ExynosPerfUiState
import com.mekki.exynos2200.perf.ExynosPerfViewModel
import com.mekki.exynos2200.perf.PriorityResource
import com.mekki.exynos2200.ui.theme.LocalExynosColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private const val GOS_GAMES_COLLAPSED_LIMIT = 6

private enum class GosGameFilter { ALL, MODIFIED, GOS_SCALED }

private object GosAppIconCache {
    private val cache = LruCache<String, ImageBitmap>(64)

    fun get(packageName: String): ImageBitmap? = synchronized(cache) { cache.get(packageName) }

    fun put(packageName: String, icon: ImageBitmap) = synchronized(cache) { cache.put(packageName, icon) }
}

@Composable
private fun rememberGameIcon(packageName: String): ImageBitmap? {
    val context = LocalContext.current
    val cached = remember(packageName) { GosAppIconCache.get(packageName) }
    val state = produceState(initialValue = cached, key1 = packageName) {
        if (value != null) return@produceState
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager
                    .getApplicationIcon(packageName)
                    .toBitmap(width = 96, height = 96)
                    .asImageBitmap()
            }.getOrNull()
        }
        if (loaded != null) {
            GosAppIconCache.put(packageName, loaded)
            value = loaded
        }
    }
    return state.value
}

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
                                val effectiveC = baseC + (g.effectiveAllowMoreHeatValue / 10f)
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

        // 2. Quick GOS Power Profiles Card
        gos.global?.let { global ->
            GosQuickPresetsCard(
                busy = anyGosBusy,
                savedPrefs = gos.savedPrefs,
                moduleActive = ui.module.active,
                onApplyMaxPerf = { vm.applyGosPowerPreset(withFrameBooster = false) },
                onApplyMaxFrameBoost = { vm.applyGosPowerPreset(withFrameBooster = true) },
                onReapplySaved = vm::reapplySavedGosPrefs,
                onClearSaved = vm::clearSavedGosPrefs,
                onToggleApplyOnBoot = vm::setGosApplyOnBoot,
            )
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
                ipmActive = gos.global?.ipmEnabled == true,
                busyControls = ui.busyControls,
                anyBusy = anyGosBusy,
                onUnlockAllNative = vm::unlockAllDownscaledGosGames,
                onSetResolution = vm::applyGosGameResolution,
                onSetFpsCap = vm::applyGosGameFpsCap,
                onSetMode = vm::applyGosGameMode,
                onSetFrameBooster = vm::applyGosGameFrameBooster,
            )
        }

        // 4. Collapsible Feature Flags Drawer
        gos.global?.featureFlags?.takeIf { it.isNotEmpty() }?.let { flags ->
            GosFeatureFlagsCard(
                flags = flags,
                busy = anyGosBusy,
                onToggleFlag = vm::toggleGosFeatureFlag,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GosQuickPresetsCard(
    busy: Boolean,
    savedPrefs: GosSavedPrefs,
    moduleActive: Boolean,
    onApplyMaxPerf: () -> Unit,
    onApplyMaxFrameBoost: () -> Unit,
    onReapplySaved: () -> Unit,
    onClearSaved: () -> Unit,
    onToggleApplyOnBoot: (Boolean) -> Unit,
) {
    GosSurfaceCard {
        Text(
            text = stringResource(R.string.gos_presets_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = stringResource(R.string.gos_presets_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                onClick = onApplyMaxPerf,
                enabled = !busy,
                modifier = Modifier.testTag("gos-preset-max-perf"),
            ) {
                Text(stringResource(R.string.gos_preset_max_perf))
            }
            FilledTonalButton(
                onClick = onApplyMaxFrameBoost,
                enabled = !busy,
                modifier = Modifier.testTag("gos-preset-max-frame-boost"),
            ) {
                Text(stringResource(R.string.gos_preset_max_frame_boost))
            }
            if (savedPrefs.hasAny) {
                FilledTonalButton(
                    onClick = onReapplySaved,
                    enabled = !busy,
                    modifier = Modifier.testTag("gos-reapply-saved"),
                ) {
                    Text(stringResource(R.string.gos_saved_reapply, savedPrefs.overrideCount))
                }
                TextButton(
                    onClick = onClearSaved,
                    enabled = !busy,
                    modifier = Modifier.testTag("gos-clear-saved"),
                ) {
                    Text(stringResource(R.string.gos_saved_clear))
                }
            }
        }
        if (savedPrefs.hasAny) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.gos_saved_boot_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = stringResource(
                            if (moduleActive) R.string.gos_saved_boot_summary else R.string.gos_saved_boot_needs_module,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = savedPrefs.applyOnBoot,
                    onCheckedChange = onToggleApplyOnBoot,
                    enabled = !busy && moduleActive,
                    modifier = Modifier.testTag("gos-boot-replay-switch"),
                )
            }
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
    ipmActive: Boolean,
    busyControls: Set<String>,
    anyBusy: Boolean,
    onUnlockAllNative: () -> Unit,
    onSetResolution: (String, Float?) -> Unit,
    onSetFpsCap: (String, Float?) -> Unit,
    onSetMode: (String, GosSiopMode?) -> Unit,
    onSetFrameBooster: (String, Boolean) -> Unit,
) {
    val colors = LocalExynosColors.current
    var expandedPkg by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var activeFilterName by rememberSaveable { mutableStateOf(GosGameFilter.ALL.name) }
    var showAllGames by rememberSaveable { mutableStateOf(false) }

    val modifiedCount = remember(games) {
        games.count { it.resolutionUsingPkgValue || it.dfsUsingPkgValue || it.siopUsingPkgValue || it.gfiEnabled }
    }
    val activeFilter = remember(activeFilterName, modifiedCount, downscaledCount) {
        val requested = GosGameFilter.entries.firstOrNull { it.name == activeFilterName } ?: GosGameFilter.ALL
        when {
            requested == GosGameFilter.MODIFIED && modifiedCount == 0 -> GosGameFilter.ALL
            requested == GosGameFilter.GOS_SCALED && downscaledCount == 0 -> GosGameFilter.ALL
            else -> requested
        }
    }
    val normalizedQuery = searchQuery.trim()
    val filteredGames = remember(games, normalizedQuery, activeFilter) {
        games.filter { g ->
            val matchesFilter = when (activeFilter) {
                GosGameFilter.ALL -> true
                GosGameFilter.MODIFIED -> g.resolutionUsingPkgValue || g.dfsUsingPkgValue || g.siopUsingPkgValue || g.gfiEnabled
                GosGameFilter.GOS_SCALED -> g.isGosForcedDownscale
            }
            if (!matchesFilter) return@filter false
            if (normalizedQuery.isEmpty()) return@filter true
            g.appLabel.contains(normalizedQuery, ignoreCase = true) ||
                g.packageName.contains(normalizedQuery, ignoreCase = true)
        }
    }
    val shouldCollapse = normalizedQuery.isEmpty() &&
        activeFilter == GosGameFilter.ALL &&
        !showAllGames &&
        filteredGames.size > GOS_GAMES_COLLAPSED_LIMIT
    val visibleGames = remember(filteredGames, shouldCollapse, expandedPkg) {
        if (!shouldCollapse) {
            filteredGames
        } else {
            val top = filteredGames.take(GOS_GAMES_COLLAPSED_LIMIT)
            val open = expandedPkg?.let { pkg -> filteredGames.firstOrNull { it.packageName == pkg } }
            if (open != null && top.none { it.packageName == open.packageName }) top + open else top
        }
    }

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

        if (games.size > 4) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                placeholder = { Text(stringResource(R.string.gos_games_search_placeholder)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.gos_games_search_clear),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                textStyle = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("gos-games-search"),
            )
        }

        if (games.isNotEmpty() && (modifiedCount > 0 || downscaledCount > 0)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = activeFilter == GosGameFilter.ALL,
                    onClick = { activeFilterName = GosGameFilter.ALL.name },
                    label = { Text(stringResource(R.string.gos_games_filter_all, games.size)) },
                )
                if (modifiedCount > 0) {
                    FilterChip(
                        selected = activeFilter == GosGameFilter.MODIFIED,
                        onClick = { activeFilterName = GosGameFilter.MODIFIED.name },
                        label = { Text(stringResource(R.string.gos_games_filter_modified, modifiedCount)) },
                    )
                }
                if (downscaledCount > 0) {
                    FilterChip(
                        selected = activeFilter == GosGameFilter.GOS_SCALED,
                        onClick = { activeFilterName = GosGameFilter.GOS_SCALED.name },
                        label = { Text(stringResource(R.string.gos_games_filter_scaled, downscaledCount)) },
                    )
                }
            }
        }

        if (games.isEmpty()) {
            Text(
                text = stringResource(R.string.gos_games_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (visibleGames.isEmpty()) {
            Text(
                text = stringResource(R.string.gos_games_search_no_matches),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            visibleGames.forEachIndexed { idx, game ->
                if (idx > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
                val expanded = expandedPkg == game.packageName
                val rowBusy = anyBusy || "gos-game:${game.packageName}" in busyControls
                GosGameRow(
                    game = game,
                    ipmActive = ipmActive,
                    expanded = expanded,
                    busy = rowBusy,
                    onToggle = { expandedPkg = if (expanded) null else game.packageName },
                    onSetResolution = { onSetResolution(game.packageName, it) },
                    onSetFpsCap = { onSetFpsCap(game.packageName, it) },
                    onSetMode = { onSetMode(game.packageName, it) },
                    onSetFrameBooster = { onSetFrameBooster(game.packageName, it) },
                )
            }

            if (normalizedQuery.isEmpty() && activeFilter == GosGameFilter.ALL && filteredGames.size > GOS_GAMES_COLLAPSED_LIMIT) {
                val hiddenCount = (filteredGames.size - visibleGames.size).coerceAtLeast(0)
                TextButton(
                    onClick = { showAllGames = !showAllGames },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("gos-games-toggle-all"),
                ) {
                    Text(
                        text = if (showAllGames) {
                            stringResource(R.string.gos_games_show_fewer)
                        } else {
                            stringResource(R.string.gos_games_show_all, filteredGames.size, hiddenCount)
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GosGameRow(
    game: GosGamePolicy,
    ipmActive: Boolean,
    expanded: Boolean,
    busy: Boolean,
    onToggle: () -> Unit,
    onSetResolution: (Float?) -> Unit,
    onSetFpsCap: (Float?) -> Unit,
    onSetMode: (GosSiopMode?) -> Unit,
    onSetFrameBooster: (Boolean) -> Unit,
) {
    val colors = LocalExynosColors.current
    val icon = rememberGameIcon(game.packageName)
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
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Image(
                    bitmap = icon,
                    contentDescription = game.appLabel,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.SportsEsports,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = game.appLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val (resText, resBg, resFg) = when {
                        game.isGosForcedDownscale -> Triple(
                            stringResource(R.string.gos_game_res_gos_badge, dssLabel),
                            colors.warning.copy(alpha = 0.18f),
                            colors.warning,
                        )
                        game.isUserCustomDownscale -> Triple(
                            stringResource(R.string.gos_game_res_custom_badge, dssLabel),
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        else -> Triple(
                            stringResource(R.string.gos_game_res_badge, dssLabel),
                            colors.success.copy(alpha = 0.14f),
                            colors.success,
                        )
                    }
                    GosBadge(text = resText, container = resBg, content = resFg)
                    if (game.siopUsingPkgValue) {
                        val (modeBg, modeFg) = when (game.customSiopMode) {
                            GosSiopMode.PERFORMANCE -> MaterialTheme.colorScheme.primaryContainer to
                                MaterialTheme.colorScheme.onPrimaryContainer
                            GosSiopMode.BALANCED -> MaterialTheme.colorScheme.secondaryContainer to
                                MaterialTheme.colorScheme.onSecondaryContainer
                            GosSiopMode.BATTERY_SAVER -> colors.warning.copy(alpha = 0.18f) to colors.warning
                        }
                        GosBadge(
                            text = stringResource(game.customSiopMode.shortLabelRes),
                            container = modeBg,
                            content = modeFg,
                        )
                    }
                    if (game.isMisconfiguredDfs120) {
                        GosBadge(
                            text = stringResource(R.string.gos_game_fps_clamp_badge),
                            container = colors.warning.copy(alpha = 0.22f),
                            content = colors.warning,
                        )
                    } else if (game.isFpsCapped) {
                        GosBadge(
                            text = stringResource(R.string.gos_game_fps_badge, game.effectiveFpsCap.roundToInt()),
                            container = colors.warning.copy(alpha = 0.18f),
                            content = colors.warning,
                        )
                    }
                    if (game.gfiEnabled) {
                        GosBadge(
                            text = stringResource(R.string.gos_game_gfi_badge),
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            content = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = game.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Resolution (DSS) quick chips
                Text(
                    text = stringResource(R.string.gos_game_res_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = game.resolutionUsingPkgValue && game.customDss >= 99.5f,
                        onClick = { onSetResolution(100f) },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.gos_game_res_native)) },
                    )
                    listOf(85f, 80f, 75f).forEach { pct ->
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

                // Frame rate cap (DFS limiter) quick chips
                Text(
                    text = stringResource(R.string.gos_game_fps_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = !game.isDfsLimiterActive,
                        onClick = { onSetFpsCap(null) },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.gos_game_fps_uncapped)) },
                    )
                    listOf(60f, 50f, 40f, 30f).forEach { fps ->
                        FilterChip(
                            selected = game.isDfsLimiterActive && !game.isMisconfiguredDfs120 &&
                                kotlin.math.abs(game.customDfs - fps) < 1f,
                            onClick = { onSetFpsCap(fps) },
                            enabled = !busy,
                            label = { Text("${fps.roundToInt()} FPS") },
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.gos_game_fps_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Per-game Frame Booster (GFI interpolation)
                Text(
                    text = stringResource(R.string.gos_game_gfi_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = !game.gfiEnabled,
                        onClick = { onSetFrameBooster(false) },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.gos_game_gfi_off)) },
                    )
                    FilterChip(
                        selected = game.gfiEnabled,
                        onClick = { onSetFrameBooster(true) },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.gos_game_gfi_on)) },
                    )
                }
                if (!ipmActive || game.gfiEnabled) {
                    Text(
                        text = stringResource(R.string.gos_game_gfi_needs_ipm),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (!ipmActive && game.gfiEnabled) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Per-game GOS mode
                Text(
                    text = stringResource(R.string.gos_game_mode_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun GosFeatureFlagsCard(
    flags: Map<String, GosFeatureFlag>,
    busy: Boolean,
    onToggleFlag: (GosFeatureFlag) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var inspectedName by rememberSaveable { mutableStateOf<String?>(null) }
    val colors = LocalExynosColors.current
    val haptics = LocalHapticFeedback.current
    val ordered = flags.values.sortedBy { it.name }
    val inspected = inspectedName?.let { flags[it] }

    GosSurfaceCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.gos_flags_title, ordered.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.gos_flags_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AnimatedVisibility(visible = inspected != null) {
                    inspected?.let { flag ->
                        val (title, description) = gosFeatureFlagInfo(flag.name)
                        val actionHint = when {
                            !flag.available -> stringResource(R.string.gos_flag_detail_unavailable)
                            flag.forced -> stringResource(R.string.gos_flag_detail_forced_hint)
                            flag.effectiveEnabled -> stringResource(R.string.gos_flag_detail_toggle_off_hint)
                            else -> stringResource(R.string.gos_flag_detail_toggle_on_hint)
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth().testTag("gos-flag-detail"),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = flag.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "avail=${flag.available} · forced=${flag.forced} · server=${flag.enabledByServer} · user=${flag.enabledByUser}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = actionHint,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (flag.forced) colors.warning else MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ordered.forEach { f ->
                        val status = when {
                            !f.available -> stringResource(R.string.gos_flag_unavail)
                            f.forced -> stringResource(R.string.gos_flag_forced)
                            f.effectiveEnabled -> stringResource(R.string.gos_flag_on)
                            else -> stringResource(R.string.gos_flag_off)
                        }
                        val (bg, fg) = when {
                            !f.available -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f) to
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            f.forced -> colors.warning.copy(alpha = 0.16f) to colors.warning
                            f.effectiveEnabled -> colors.success.copy(alpha = 0.14f) to colors.success
                            else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        val selected = inspectedName == f.name
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = bg,
                            border = if (selected) {
                                BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                            } else {
                                BorderStroke(1.dp, fg.copy(alpha = 0.22f))
                            },
                            modifier = Modifier.testTag("gos-flag-${f.name}"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .combinedClickable(
                                        enabled = !busy,
                                        onClick = {
                                            inspectedName = if (selected) null else f.name
                                        },
                                        onLongClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            inspectedName = f.name
                                            onToggleFlag(f)
                                        },
                                    )
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    text = "${f.name} · $status",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = fg,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun gosFeatureFlagInfo(name: String): Pair<String, String> = when (name) {
    "ipm" -> "Samsung Performance Assistant (SPA)" to
        "Native C++ game governor (libipm.so) that takes over CPU, GPU, and MIF memory bus limits from SDHMS during games, targeting ~42°C LRPST (+3°C with Alternate Thermal Headroom). Turning it off hands gaming thermals back to SDHMS."
    "resolution" -> "Dynamic Surface Scaling (DSS)" to
        "Allows GOS to downscale a game's render resolution below 100% (e.g. 61.5% on Genshin Impact) via SemPackageConfiguration."
    "dfs" -> "Dynamic FPS Scaling (DFS)" to
        "Caps game frame rates through SurfaceFlinger (SemGameManager.setTargetFrameRate), including the 30 FPS cap in GOS Battery Saver mode."
    "siop_mode" -> "Performance Profile (siop_mode)" to
        "Enables GOS's Battery (-1), Balanced (0 / Dynamic SPA), and Performance (1 / Profile.ULTRA +2 CPU level) switching."
    "allow_more_heat" -> "Alternate Thermal Headroom (+3°C)" to
        "Adds +3.0°C (allow_more_heat_value = 30) to GOS SPA's LRPST temperature ceiling before aggressive clock drops."
    "auto_control" -> "Game Auto Temperature Control" to
        "Independently steps down brightness (90→70→50%), speaker volume, and FPS (60→50→45) at PST +0/+2/+4°C outside SDHMS."
    "vrr" -> "Variable Refresh Rate (VRR / DRR)" to
        "Lets GOS cap or dynamically adjust display refresh rate per game via DrrCore."
    "tsp" -> "Touch Screen Panel Game Mode" to
        "Broadcasts set_game_mode, set_scan_rate, and set_fast_response commands to the touchscreen driver during games."
    "boost_touch" -> "Touch Input Booster" to
        "Triggers short CPU/GPU frequency boosts on touch events inside games (hardware-gated on some models)."
    "launch_boost" -> "Game Launch Boost" to
        "Pins CPU min, MIF memory bus min, and LPMDisable for 10s on cold game startup to shorten loading screens (does not touch GPU and respects your CPU ceilings)."
    "resume_boost" -> "Game Resume Boost" to
        "Applies a short CPU/bus floor boost when returning to an already-open game if a server or custom resumeBoostPolicy is configured (no-op when policy is empty)."
    "clear_bg_process" -> "Background Process Policy (MARs)" to
        "Triggers Samsung MARs game-mode policy on fullscreen game launch (independent of SLMK/lmkd): freezes background apps via Freecess Calm Mode on S21/S23/S24/S25 flagships (unfreezing on exit), or kills non-surviving background apps via MARs on other models (keeping recent LRU & active audio apps)."
    "gallery_cmh_stop" -> "Pause Gallery CMH Indexing" to
        "Suspends Samsung's Content Management Hub media indexer while gaming to prevent background CPU and I/O spikes."
    "gfi" -> "Game Frame Interpolation" to
        "Samsung's Frame Booster interpolation pipeline inside libipm.so for generating intermediate frames on supported titles."
    "iff" -> "Intelligent Frame Pacing (IFF)" to
        "Frame-pacing policy controller applied by GOS to smooth frame delivery on supported games."
    "external_sdk" -> "GameSDK / Engine Integration" to
        "Allows games built with Samsung GameSDK or ADPF plugins to exchange scene importance and boost hints with GOS."
    "ringlog" -> "Session RingLog Telemetry" to
        "Records per-second FPS, load, and temperature ring buffers consumed by SPA and Game Plugins (Perf Z)."
    "volume_control" -> "Thermal Volume Limiter" to
        "Allows Auto Temperature Control to cap speaker amplifier output when the phone gets hot."
    "md_switch_wifi" -> "Block Wi-Fi / Mobile Data Switch" to
        "Prevents automatic Wi-Fi to mobile-data handovers mid-match to avoid multiplayer disconnects."
    "gamepad" -> "Gamepad Policy" to
        "Applies controller-specific game profiles and input handling when a physical gamepad is connected."
    "dwd" -> "Display Workload / Dimming (DWD)" to
        "Hardware-gated display power optimization during gameplay (unavailable on some chipsets)."
    "pif_api" -> "Performance Info Framework API" to
        "Hardware-gated telemetry interface for external performance monitoring tools."
    else -> name to "Samsung GOS internal feature flag stored in GlobalFeatureFlag."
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
