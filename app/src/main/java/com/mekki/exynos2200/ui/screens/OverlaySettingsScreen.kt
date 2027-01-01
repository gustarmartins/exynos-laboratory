package com.mekki.exynos2200.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mekki.exynos2200.R
import com.mekki.exynos2200.overlay.LiveChipSize
import com.mekki.exynos2200.overlay.OverlayConfig
import com.mekki.exynos2200.overlay.OverlayDiagSnapshot
import com.mekki.exynos2200.overlay.OverlayDiagnostics
import com.mekki.exynos2200.overlay.OverlayHorizontalAlignment
import com.mekki.exynos2200.overlay.OverlayLabelStyle
import com.mekki.exynos2200.overlay.OverlayLayoutStyle
import com.mekki.exynos2200.overlay.OverlayMetric
import com.mekki.exynos2200.overlay.OverlayMetricsFormatter
import com.mekki.exynos2200.overlay.OverlayNotificationStyle
import com.mekki.exynos2200.overlay.OverlayPreferences
import com.mekki.exynos2200.overlay.OverlaySurfaceTheme
import com.mekki.exynos2200.overlay.OverlayTextColorMode
import com.mekki.exynos2200.overlay.OverlayVerticalAnchor
import com.mekki.exynos2200.overlay.TelemetryOverlayController
import com.mekki.exynos2200.perf.BatteryPowerTone
import com.mekki.exynos2200.perf.PowerProbeSection
import com.mekki.exynos2200.perf.PowerTelemetrySnapshot
import com.mekki.exynos2200.perf.SharedPowerTelemetry
import com.mekki.exynos2200.ui.theme.ContrastBody
import com.mekki.exynos2200.ui.theme.ExynosColorsDark
import com.mekki.exynos2200.ui.theme.ExynosColorsLight
import com.mekki.exynos2200.ui.theme.LocalExynosColors
import com.mekki.exynos2200.ui.theme.ensureContrast
import kotlin.math.roundToInt

private val POWER_METRICS = listOf(
    OverlayMetric.BATTERY_POWER,
    OverlayMetric.BATTERY_DETAILS,
    OverlayMetric.SOC_TOTAL_POWER,
    OverlayMetric.CLUSTER_LITTLE_POWER,
    OverlayMetric.CLUSTER_MID_POWER,
    OverlayMetric.CLUSTER_PRIME_POWER,
    OverlayMetric.GPU_POWER,
)

private val CLOCK_LOAD_METRICS = listOf(
    OverlayMetric.CPU_FREQS,
    OverlayMetric.GPU_FREQ,
    OverlayMetric.CPU_USAGE,
)

private val THERMAL_METRICS = listOf(
    OverlayMetric.TEMP_CPU,
    OverlayMetric.TEMP_GPU,
    OverlayMetric.TEMP_BATTERY,
    OverlayMetric.TEMP_SKIN,
)

private val POLL_CADENCES_MS = listOf(500, 1000, 2000, 3000, 5000)
private val NOTIFICATION_CADENCES_MS = listOf(1000, 2000, 3000, 5000)

internal data class OverlayPermissionState(
    val canDrawOverlays: Boolean,
    val hasNotificationPermission: Boolean,
    val canPostPromotedNotifications: Boolean,
)

internal fun overlayLayoutLabelRes(style: OverlayLayoutStyle): Int = when (style) {
    OverlayLayoutStyle.COMPACT_PILL -> R.string.overlay_layout_compact_pill
    OverlayLayoutStyle.SINGLE_LINE_BAR -> R.string.overlay_layout_single_line_bar
    OverlayLayoutStyle.MULTI_ROW_HUD -> R.string.overlay_layout_multi_row_hud
    OverlayLayoutStyle.METRIC_GRID -> R.string.overlay_layout_metric_grid
}

internal fun overlayNotificationLabelRes(style: OverlayNotificationStyle): Int = when (style) {
    OverlayNotificationStyle.OFF -> R.string.overlay_notif_style_off
    OverlayNotificationStyle.STANDARD_ONGOING -> R.string.overlay_notif_style_standard
    OverlayNotificationStyle.LIVE_CHIP_PROMOTED -> R.string.overlay_notif_style_live_chip
}

internal fun overlayNotificationShortLabelRes(style: OverlayNotificationStyle): Int = when (style) {
    OverlayNotificationStyle.OFF -> R.string.overlay_notif_style_off
    OverlayNotificationStyle.STANDARD_ONGOING -> R.string.overlay_notif_style_standard
    OverlayNotificationStyle.LIVE_CHIP_PROMOTED -> R.string.overlay_notif_style_live_chip_short
}

private fun overlayMetricLabelRes(metric: OverlayMetric): Int = when (metric) {
    OverlayMetric.BATTERY_POWER -> R.string.overlay_metric_battery_power
    OverlayMetric.BATTERY_DETAILS -> R.string.overlay_metric_battery_details
    OverlayMetric.SOC_TOTAL_POWER -> R.string.overlay_metric_soc_total_power
    OverlayMetric.CLUSTER_LITTLE_POWER -> R.string.overlay_metric_cluster_little_power
    OverlayMetric.CLUSTER_MID_POWER -> R.string.overlay_metric_cluster_mid_power
    OverlayMetric.CLUSTER_PRIME_POWER -> R.string.overlay_metric_cluster_prime_power
    OverlayMetric.GPU_POWER -> R.string.overlay_metric_gpu_power
    OverlayMetric.CPU_FREQS -> R.string.overlay_metric_cpu_freqs
    OverlayMetric.GPU_FREQ -> R.string.overlay_metric_gpu_freq
    OverlayMetric.TEMP_CPU -> R.string.overlay_metric_temp_cpu
    OverlayMetric.TEMP_GPU -> R.string.overlay_metric_temp_gpu
    OverlayMetric.TEMPS_CPU_GPU -> R.string.overlay_metric_temps_cpu_gpu
    OverlayMetric.TEMP_BATTERY -> R.string.overlay_metric_temp_battery
    OverlayMetric.TEMP_SKIN -> R.string.overlay_metric_temp_skin
    OverlayMetric.TEMP_BATTERY_SKIN -> R.string.overlay_metric_temp_battery_skin
    OverlayMetric.CPU_USAGE -> R.string.overlay_metric_cpu_usage
}

private fun labelStyleLabelRes(style: OverlayLabelStyle): Int = when (style) {
    OverlayLabelStyle.FULL -> R.string.overlay_label_style_full
    OverlayLabelStyle.SHORT -> R.string.overlay_label_style_short
    OverlayLabelStyle.MINIMAL -> R.string.overlay_label_style_minimal
}

private fun surfaceThemeLabelRes(theme: OverlaySurfaceTheme): Int = when (theme) {
    OverlaySurfaceTheme.AUTO -> R.string.overlay_surface_auto
    OverlaySurfaceTheme.DARK -> R.string.overlay_surface_dark
    OverlaySurfaceTheme.LIGHT -> R.string.overlay_surface_light
    OverlaySurfaceTheme.TRANSPARENT -> R.string.overlay_surface_transparent
}

private fun textColorModeLabelRes(mode: OverlayTextColorMode): Int = when (mode) {
    OverlayTextColorMode.AUTO -> R.string.overlay_text_color_auto
    OverlayTextColorMode.WHITE -> R.string.overlay_text_color_white
    OverlayTextColorMode.BLACK -> R.string.overlay_text_color_black
    OverlayTextColorMode.ACCENT -> R.string.overlay_text_color_accent
}

private fun liveChipSizeLabelRes(size: LiveChipSize): Int = when (size) {
    LiveChipSize.COMPACT -> R.string.overlay_chip_size_compact
    LiveChipSize.STANDARD -> R.string.overlay_chip_size_standard
    LiveChipSize.EXTENDED_MARQUEE -> R.string.overlay_chip_size_marquee
}

private fun cadenceLabelRes(ms: Int): Int = when (ms) {
    500 -> R.string.overlay_cadence_500ms
    1000 -> R.string.overlay_cadence_1s
    2000 -> R.string.overlay_cadence_2s
    3000 -> R.string.overlay_cadence_3s
    else -> R.string.overlay_cadence_5s
}

@Composable
internal fun OverlaySettingsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val config by OverlayPreferences.observe(context).collectAsStateWithLifecycle()
    val liveSnapshot by SharedPowerTelemetry.latest.collectAsStateWithLifecycle()
    val diagnostics by OverlayDiagnostics.state.collectAsStateWithLifecycle()

    var permissions by remember(context) {
        mutableStateOf(
            OverlayPermissionState(
                canDrawOverlays = TelemetryOverlayController.canDrawOverlays(context),
                hasNotificationPermission = TelemetryOverlayController.hasNotificationPermission(context),
                canPostPromotedNotifications = TelemetryOverlayController.canPostPromotedNotifications(context),
            ),
        )
    }
    var pendingEnableOverlay by rememberSaveable { mutableStateOf(false) }
    var promptedNotifRuntime by rememberSaveable { mutableStateOf(false) }

    fun updateConfig(transform: (OverlayConfig) -> OverlayConfig) {
        val updated = OverlayPreferences.update(context, transform)
        TelemetryOverlayController.syncWithConfig(context, updated)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissions = permissions.copy(
            hasNotificationPermission = granted || TelemetryOverlayController.hasNotificationPermission(context),
            canPostPromotedNotifications = TelemetryOverlayController.canPostPromotedNotifications(context),
        )
        if (granted) {
            TelemetryOverlayController.syncWithConfig(context, OverlayPreferences.current(context))
        }
    }

    fun requestNotificationAccess() {
        if (Build.VERSION.SDK_INT >= 33 && !promptedNotifRuntime) {
            promptedNotifRuntime = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            TelemetryOverlayController.openNotificationSettings(context)
        }
    }

    LifecycleResumeEffect(context) {
        val refreshed = OverlayPermissionState(
            canDrawOverlays = TelemetryOverlayController.canDrawOverlays(context),
            hasNotificationPermission = TelemetryOverlayController.hasNotificationPermission(context),
            canPostPromotedNotifications = TelemetryOverlayController.canPostPromotedNotifications(context),
        )
        permissions = refreshed
        if (pendingEnableOverlay) {
            pendingEnableOverlay = false
            if (refreshed.canDrawOverlays) {
                updateConfig { it.copy(overlayEnabled = true) }
            }
        }
        onPauseOrDispose { }
    }

    OverlaySettingsContent(
        config = config,
        liveSnapshot = liveSnapshot,
        diagnostics = diagnostics,
        permissions = permissions,
        onBack = onBack,
        onToggleOverlay = { enabled ->
            if (enabled && !TelemetryOverlayController.canDrawOverlays(context)) {
                pendingEnableOverlay = true
                TelemetryOverlayController.openOverlayPermissionSettings(context)
            } else {
                updateConfig { it.copy(overlayEnabled = enabled) }
            }
        },
        onSelectNotificationStyle = { style ->
            updateConfig { it.copy(notificationStyle = style) }
            if (style != OverlayNotificationStyle.OFF && !TelemetryOverlayController.hasNotificationPermission(context)) {
                requestNotificationAccess()
            }
        },
        onUpdateConfig = ::updateConfig,
        onRequestOverlayPermission = {
            TelemetryOverlayController.openOverlayPermissionSettings(context)
        },
        onRequestNotificationPermission = ::requestNotificationAccess,
        onRequestPromotedPermission = {
            TelemetryOverlayController.openPromotedNotificationSettings(context)
        },
        onNudgePosition = { dxPx, dyPx ->
            TelemetryOverlayController.nudgePosition(context, dxPx, dyPx)
        },
        onResetPosition = {
            val reset = OverlayPreferences.resetPosition(context)
            TelemetryOverlayController.syncWithConfig(context, reset)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OverlaySettingsContent(
    config: OverlayConfig,
    liveSnapshot: PowerTelemetrySnapshot?,
    permissions: OverlayPermissionState,
    onBack: () -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onSelectNotificationStyle: (OverlayNotificationStyle) -> Unit,
    onUpdateConfig: ((OverlayConfig) -> OverlayConfig) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestPromotedPermission: () -> Unit,
    onNudgePosition: (dxPx: Int, dyPx: Int) -> Unit,
    onResetPosition: () -> Unit,
    initialExpandedGroups: Set<String> = emptySet(),
    diagnostics: OverlayDiagSnapshot = OverlayDiagSnapshot(),
) {
    BackHandler(onBack = onBack)

    // Local transient slider state prevents live preference updates from clobbering active drags.
    var draftAlpha by remember { mutableFloatStateOf(config.backgroundAlpha) }
    var draggingAlpha by remember { mutableStateOf(false) }
    LaunchedEffect(config.backgroundAlpha, draggingAlpha) {
        if (!draggingAlpha) draftAlpha = config.backgroundAlpha
    }

    var draftTextScale by remember { mutableFloatStateOf(config.textScale) }
    var draggingTextScale by remember { mutableStateOf(false) }
    LaunchedEffect(config.textScale, draggingTextScale) {
        if (!draggingTextScale) draftTextScale = config.textScale
    }

    val previewConfig = remember(config, draftAlpha, draftTextScale) {
        config.copy(backgroundAlpha = draftAlpha, textScale = draftTextScale)
    }

    var liveChipGroupExpanded by rememberSaveable {
        mutableStateOf(
            "live-chip" in initialExpandedGroups ||
                config.notificationStyle == OverlayNotificationStyle.LIVE_CHIP_PROMOTED,
        )
    }
    var notificationGroupExpanded by rememberSaveable {
        mutableStateOf(
            "notification" in initialExpandedGroups ||
                config.notificationStyle != OverlayNotificationStyle.OFF,
        )
    }
    var appearanceExpanded by rememberSaveable { mutableStateOf("appearance" in initialExpandedGroups) }
    var placementExpanded by rememberSaveable { mutableStateOf("placement" in initialExpandedGroups) }
    var efficiencyExpanded by rememberSaveable { mutableStateOf("efficiency" in initialExpandedGroups) }
    var nudgeStepPx by rememberSaveable { mutableIntStateOf(2) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.overlay_settings_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("overlay-back")) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.overlay_cd_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OverlayLivePreviewCard(
                config = previewConfig,
                liveSnapshot = liveSnapshot,
            )

            PermissionBannersSection(
                config = config,
                permissions = permissions,
                onRequestOverlayPermission = onRequestOverlayPermission,
                onRequestNotificationPermission = onRequestNotificationPermission,
                onRequestPromotedPermission = onRequestPromotedPermission,
            )

            MasterTogglesCard(
                config = config,
                onToggleOverlay = onToggleOverlay,
                onSelectNotificationStyle = onSelectNotificationStyle,
            )

            OverlayStyleAndMetricsCard(
                config = config,
                onSelectLayout = { style -> onUpdateConfig { it.copy(layoutStyle = style) } },
                onSelectLabelStyle = { style -> onUpdateConfig { it.copy(labelStyle = style) } },
                onToggleMetric = { metric ->
                    onUpdateConfig { current ->
                        current.copy(
                            enabledOverlayMetrics = OverlayConfig.toggleMetricInUi(
                                current.enabledOverlayMetrics,
                                metric,
                            ),
                        )
                    }
                },
            )

            OverlayControlGroup(
                title = stringResource(R.string.overlay_chip_group_title),
                summary = stringResource(
                    R.string.overlay_chip_group_summary,
                    stringResource(liveChipSizeLabelRes(config.liveChipSize)),
                    OverlayConfig.uiSelectedMetricCount(config.enabledChipMetrics),
                ),
                icon = Icons.Outlined.Notifications,
                expanded = liveChipGroupExpanded,
                onToggle = { liveChipGroupExpanded = !liveChipGroupExpanded },
                tag = "overlay-group-live-chip",
            ) {
                Text(
                    stringResource(R.string.overlay_chip_size_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LiveChipSize.entries.forEach { size ->
                        FilterChip(
                            selected = config.liveChipSize == size,
                            onClick = { onUpdateConfig { it.copy(liveChipSize = size) } },
                            label = { Text(stringResource(liveChipSizeLabelRes(size))) },
                        )
                    }
                }
                Text(
                    stringResource(R.string.overlay_chip_size_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                Text(
                    stringResource(R.string.overlay_chip_metrics_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MetricSelectionGroups(
                    selected = config.enabledChipMetrics,
                    onToggle = { metric ->
                        onUpdateConfig { current ->
                            current.copy(
                                enabledChipMetrics = OverlayConfig.toggleMetricInUi(
                                    current.enabledChipMetrics,
                                    metric,
                                ),
                            )
                        }
                    },
                )
            }

            OverlayControlGroup(
                title = stringResource(R.string.overlay_notif_group_title),
                summary = stringResource(
                    R.string.overlay_notif_group_summary,
                    OverlayConfig.uiSelectedMetricCount(config.enabledNotificationMetrics),
                    stringResource(cadenceLabelRes(config.notificationMinIntervalMs)),
                ),
                icon = Icons.Outlined.Notifications,
                expanded = notificationGroupExpanded,
                onToggle = { notificationGroupExpanded = !notificationGroupExpanded },
                tag = "overlay-group-notification",
            ) {
                Text(
                    stringResource(R.string.overlay_notif_metrics_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MetricSelectionGroups(
                    selected = config.enabledNotificationMetrics,
                    onToggle = { metric ->
                        onUpdateConfig { current ->
                            current.copy(
                                enabledNotificationMetrics = OverlayConfig.toggleMetricInUi(
                                    current.enabledNotificationMetrics,
                                    metric,
                                ),
                            )
                        }
                    },
                )
                HorizontalDivider()
                Text(
                    stringResource(R.string.overlay_notif_cadence_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    NOTIFICATION_CADENCES_MS.forEach { cadenceMs ->
                        FilterChip(
                            selected = config.notificationMinIntervalMs == cadenceMs,
                            onClick = { onUpdateConfig { it.copy(notificationMinIntervalMs = cadenceMs) } },
                            label = { Text(stringResource(cadenceLabelRes(cadenceMs))) },
                        )
                    }
                }
                Text(
                    stringResource(R.string.overlay_notif_cadence_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OverlayControlGroup(
                title = stringResource(R.string.overlay_appearance_group_title),
                summary = stringResource(
                    R.string.overlay_appearance_group_summary,
                    stringResource(surfaceThemeLabelRes(config.surfaceTheme)),
                    (draftAlpha * 100f).roundToInt(),
                    (draftTextScale * 100f).roundToInt(),
                ),
                icon = Icons.Outlined.Palette,
                expanded = appearanceExpanded,
                onToggle = { appearanceExpanded = !appearanceExpanded },
                tag = "overlay-group-appearance",
            ) {
                Text(
                    stringResource(R.string.overlay_surface_theme_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OverlaySurfaceTheme.entries.forEach { theme ->
                        FilterChip(
                            selected = config.surfaceTheme == theme,
                            onClick = { onUpdateConfig { it.copy(surfaceTheme = theme) } },
                            label = { Text(stringResource(surfaceThemeLabelRes(theme))) },
                        )
                    }
                }

                Text(
                    stringResource(R.string.overlay_text_color_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OverlayTextColorMode.entries.forEach { mode ->
                        FilterChip(
                            selected = config.textColorMode == mode,
                            onClick = { onUpdateConfig { it.copy(textColorMode = mode) } },
                            label = { Text(stringResource(textColorModeLabelRes(mode))) },
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.overlay_opacity_label),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(R.string.overlay_percent_value, (draftAlpha * 100f).roundToInt()),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Slider(
                        value = draftAlpha.coerceIn(0f, 1f),
                        onValueChange = { value ->
                            draggingAlpha = true
                            draftAlpha = value.coerceIn(0f, 1f)
                        },
                        onValueChangeFinished = {
                            draggingAlpha = false
                            val committed = draftAlpha.coerceIn(0f, 1f)
                            onUpdateConfig { it.copy(backgroundAlpha = committed) }
                        },
                        valueRange = 0f..1f,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.overlay_text_scale_label),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(R.string.overlay_percent_value, (draftTextScale * 100f).roundToInt()),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Slider(
                        value = draftTextScale.coerceIn(OverlayConfig.MIN_TEXT_SCALE, OverlayConfig.MAX_TEXT_SCALE),
                        onValueChange = { value ->
                            draggingTextScale = true
                            draftTextScale = value.coerceIn(OverlayConfig.MIN_TEXT_SCALE, OverlayConfig.MAX_TEXT_SCALE)
                        },
                        onValueChangeFinished = {
                            draggingTextScale = false
                            val committed = draftTextScale.coerceIn(OverlayConfig.MIN_TEXT_SCALE, OverlayConfig.MAX_TEXT_SCALE)
                            onUpdateConfig { it.copy(textScale = committed) }
                        },
                        valueRange = OverlayConfig.MIN_TEXT_SCALE..OverlayConfig.MAX_TEXT_SCALE,
                    )
                }

                SwitchSettingRow(
                    title = stringResource(R.string.overlay_text_shadow_title),
                    description = stringResource(R.string.overlay_text_shadow_desc),
                    checked = config.textShadow,
                    onCheckedChange = { checked -> onUpdateConfig { it.copy(textShadow = checked) } },
                )

                SwitchSettingRow(
                    title = stringResource(R.string.overlay_blur_title),
                    description = stringResource(R.string.overlay_blur_desc),
                    checked = config.enableBlur,
                    onCheckedChange = { checked -> onUpdateConfig { it.copy(enableBlur = checked) } },
                )
            }

            OverlayControlGroup(
                title = stringResource(R.string.overlay_placement_group_title),
                summary = stringResource(
                    when {
                        !config.touchInteractive -> R.string.overlay_placement_summary_passthrough
                        config.lockPosition -> R.string.overlay_placement_summary_locked
                        else -> R.string.overlay_placement_summary_interactive
                    },
                ),
                icon = Icons.Outlined.OpenWith,
                expanded = placementExpanded,
                onToggle = { placementExpanded = !placementExpanded },
                tag = "overlay-group-placement",
            ) {
                SwitchSettingRow(
                    title = stringResource(R.string.overlay_touch_interactive_title),
                    description = stringResource(R.string.overlay_touch_passthrough_desc),
                    checked = config.touchInteractive,
                    onCheckedChange = { checked -> onUpdateConfig { it.copy(touchInteractive = checked) } },
                )

                if (config.touchInteractive) {
                    val colors = LocalExynosColors.current
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = colors.warningContainer,
                        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("overlay-touch-warning"),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                Icons.Outlined.Warning,
                                contentDescription = null,
                                tint = colors.warning,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                stringResource(R.string.overlay_touch_warning_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                SwitchSettingRow(
                    title = stringResource(R.string.overlay_lock_position_title),
                    description = stringResource(R.string.overlay_lock_position_desc),
                    checked = config.lockPosition,
                    onCheckedChange = { checked -> onUpdateConfig { it.copy(lockPosition = checked) } },
                )

                HorizontalDivider()
                Text(
                    stringResource(R.string.overlay_align_horizontal_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OverlayHorizontalAlignment.entries.forEach { align ->
                        FilterChip(
                            selected = config.horizontalAlignment == align,
                            onClick = { onUpdateConfig { it.copy(horizontalAlignment = align) } },
                            label = { Text(stringResource(horizontalAlignmentLabelRes(align))) },
                            modifier = Modifier.testTag("overlay-align-h-${align.name.lowercase()}"),
                        )
                    }
                }
                Text(
                    stringResource(R.string.overlay_align_vertical_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OverlayVerticalAnchor.entries.forEach { anchor ->
                        FilterChip(
                            selected = config.verticalAnchor == anchor,
                            onClick = { onUpdateConfig { it.copy(verticalAnchor = anchor) } },
                            label = { Text(stringResource(verticalAnchorLabelRes(anchor))) },
                            modifier = Modifier.testTag("overlay-anchor-v-${anchor.name.lowercase()}"),
                        )
                    }
                }
                val xManual = config.horizontalAlignment == OverlayHorizontalAlignment.MANUAL
                val yManual = config.verticalAnchor == OverlayVerticalAnchor.MANUAL
                if (!xManual || !yManual) {
                    Text(
                        stringResource(R.string.overlay_align_locked_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                HorizontalDivider()
                Text(
                    stringResource(R.string.overlay_nudge_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val xLabelP = if (xManual) config.portraitX.toString() else stringResource(horizontalAlignmentLabelRes(config.horizontalAlignment))
                val yLabelP = if (yManual) config.portraitY.toString() else stringResource(verticalAnchorLabelRes(config.verticalAnchor))
                val xLabelL = if (xManual) config.landscapeX.toString() else stringResource(horizontalAlignmentLabelRes(config.horizontalAlignment))
                val yLabelL = if (yManual) config.landscapeY.toString() else stringResource(verticalAnchorLabelRes(config.verticalAnchor))
                Text(
                    stringResource(
                        R.string.overlay_nudge_coords,
                        xLabelP,
                        yLabelP,
                        xLabelL,
                        yLabelL,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(1, 2, 8, 24).forEach { step ->
                        FilterChip(
                            selected = nudgeStepPx == step,
                            onClick = { nudgeStepPx = step },
                            label = { Text(stringResource(R.string.overlay_nudge_step_px, step)) },
                            modifier = Modifier.testTag("overlay-nudge-step-$step"),
                        )
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilledTonalIconButton(
                        onClick = { onNudgePosition(0, -nudgeStepPx) },
                        enabled = yManual,
                        modifier = Modifier.testTag("overlay-nudge-up"),
                    ) {
                        Icon(
                            Icons.Outlined.KeyboardArrowUp,
                            contentDescription = stringResource(R.string.overlay_cd_nudge_up),
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalIconButton(
                            onClick = { onNudgePosition(-nudgeStepPx, 0) },
                            enabled = xManual,
                            modifier = Modifier.testTag("overlay-nudge-left"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                                contentDescription = stringResource(R.string.overlay_cd_nudge_left),
                            )
                        }
                        Text(
                            text = stringResource(R.string.overlay_nudge_step_center, nudgeStepPx),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        FilledTonalIconButton(
                            onClick = { onNudgePosition(nudgeStepPx, 0) },
                            enabled = xManual,
                            modifier = Modifier.testTag("overlay-nudge-right"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                contentDescription = stringResource(R.string.overlay_cd_nudge_right),
                            )
                        }
                    }
                    FilledTonalIconButton(
                        onClick = { onNudgePosition(0, nudgeStepPx) },
                        enabled = yManual,
                        modifier = Modifier.testTag("overlay-nudge-down"),
                    ) {
                        Icon(
                            Icons.Outlined.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.overlay_cd_nudge_down),
                        )
                    }
                }

                OutlinedButton(
                    onClick = onResetPosition,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("overlay-reset-position"),
                ) {
                    Text(stringResource(R.string.overlay_reset_position))
                }
            }

            OverlayControlGroup(
                title = stringResource(R.string.overlay_efficiency_group_title),
                summary = stringResource(
                    if (config.pauseWhenScreenOff) {
                        R.string.overlay_efficiency_summary_pause
                    } else {
                        R.string.overlay_efficiency_summary_always
                    },
                    stringResource(cadenceLabelRes(config.pollIntervalMs)),
                ),
                icon = Icons.Outlined.Speed,
                expanded = efficiencyExpanded,
                onToggle = { efficiencyExpanded = !efficiencyExpanded },
                tag = "overlay-group-efficiency",
            ) {
                Text(
                    stringResource(R.string.overlay_poll_cadence_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    POLL_CADENCES_MS.forEach { cadenceMs ->
                        FilterChip(
                            selected = config.pollIntervalMs == cadenceMs,
                            onClick = { onUpdateConfig { it.copy(pollIntervalMs = cadenceMs) } },
                            label = { Text(stringResource(cadenceLabelRes(cadenceMs))) },
                        )
                    }
                }
                Text(
                    stringResource(R.string.overlay_poll_cadence_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                SwitchSettingRow(
                    title = stringResource(R.string.overlay_pause_screen_off_title),
                    description = stringResource(R.string.overlay_pause_screen_off_desc),
                    checked = config.pauseWhenScreenOff,
                    onCheckedChange = { checked -> onUpdateConfig { it.copy(pauseWhenScreenOff = checked) } },
                )
                SwitchSettingRow(
                    title = stringResource(R.string.overlay_oled_shift_title),
                    description = stringResource(R.string.overlay_oled_shift_desc),
                    checked = config.oledPixelShift,
                    onCheckedChange = { checked -> onUpdateConfig { it.copy(oledPixelShift = checked) } },
                )
                HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.overlay_diag_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(
                            R.string.overlay_diag_summary,
                            diagnostics.totalTicks,
                            diagnostics.lastProbeMs,
                            diagnostics.maxProbeMs,
                            diagnostics.stallEvents,
                            diagnostics.streamTimeouts,
                            diagnostics.streamRestarts,
                            diagnostics.currentBackoffMultiplier,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (diagnostics.recentEvents.isEmpty()) {
                        Text(
                            stringResource(R.string.overlay_diag_clean),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        diagnostics.recentEvents.takeLast(3).forEach { ev ->
                            Text(
                                ev,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayLivePreviewCard(
    config: OverlayConfig,
    liveSnapshot: PowerTelemetrySnapshot?,
) {
    val colors = LocalExynosColors.current
    val snapshot = liveSnapshot ?: remember { OverlayMetricsFormatter.samplePreviewSnapshot() }
    val isLive = liveSnapshot != null
    val chips = remember(snapshot, config.enabledOverlayMetrics, config.labelStyle) {
        OverlayMetricsFormatter.formatChips(
            snapshot = snapshot,
            metrics = config.enabledOverlayMetrics,
            clusterAttribution = snapshot.clusterPower,
            labelStyle = config.labelStyle,
        )
    }
    val notificationTitle = remember(snapshot, config) {
        OverlayMetricsFormatter.formatNotificationTitle(snapshot, config)
    }
    val notificationBody = remember(snapshot, config) {
        OverlayMetricsFormatter.formatNotificationBody(snapshot, config)
    }
    val chipPages = remember(snapshot, config) {
        OverlayMetricsFormatter.formatChipPages(snapshot, config, snapshot.clusterPower)
    }
    val shortChipPreview = remember(snapshot, config) {
        OverlayMetricsFormatter.formatChipPreviewSummary(snapshot, config, snapshot.clusterPower)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay-preview-card"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    stringResource(R.string.overlay_preview_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    stringResource(
                        if (isLive) R.string.overlay_preview_source_live else R.string.overlay_preview_source_sample,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isLive) colors.success else colors.muted,
                )
            }

            PreviewBackdropStrip(
                backdropColor = Color(0xFF0E1117),
                backdropLabel = stringResource(R.string.overlay_preview_backdrop_dark),
                backdropLabelColor = Color(0xFF9DA7B3),
                isDarkBackdrop = true,
                config = config,
                chips = chips,
            )

            PreviewBackdropStrip(
                backdropColor = Color(0xFFE9EDF5),
                backdropLabel = stringResource(R.string.overlay_preview_backdrop_light),
                backdropLabelColor = Color(0xFF47505E),
                isDarkBackdrop = false,
                config = config,
                chips = chips,
            )

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.overlay_preview_notification_header),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (shortChipPreview.isNotBlank()) {
                    val effectiveCycleMs = maxOf(config.pollIntervalMs, config.notificationMinIntervalMs)
                    val chipPreviewText = if (chipPages.size > 1) {
                        stringResource(
                            R.string.overlay_preview_live_chip_cycle_label,
                            stringResource(cadenceLabelRes(effectiveCycleMs)),
                            shortChipPreview,
                        )
                    } else {
                        stringResource(R.string.overlay_preview_live_chip_label, shortChipPreview)
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colors.accentContainer,
                    ) {
                        Text(
                            chipPreviewText,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                if (notificationTitle.isNotBlank()) {
                    Text(
                        notificationTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (notificationBody.isNotBlank()) {
                    Text(
                        notificationBody,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewBackdropStrip(
    backdropColor: Color,
    backdropLabel: String,
    backdropLabelColor: Color,
    isDarkBackdrop: Boolean,
    config: OverlayConfig,
    chips: List<OverlayMetricsFormatter.MetricChip>,
) {
    val surfaceColor = when (config.surfaceTheme) {
        OverlaySurfaceTheme.TRANSPARENT -> Color.Transparent
        OverlaySurfaceTheme.DARK -> Color(0xFF14181F).copy(alpha = config.backgroundAlpha.coerceIn(0f, 1f))
        OverlaySurfaceTheme.LIGHT -> Color(0xFFF6F8FB).copy(alpha = config.backgroundAlpha.coerceIn(0f, 1f))
        OverlaySurfaceTheme.AUTO -> (if (isDarkBackdrop) Color(0xFF14181F) else Color(0xFFF6F8FB))
            .copy(alpha = config.backgroundAlpha.coerceIn(0f, 1f))
    }
    val effectiveBackground = if (surfaceColor.alpha > 0f) {
        surfaceColor.compositeOver(backdropColor)
    } else {
        backdropColor
    }
    val surfaceIsDark = effectiveBackground.red * 0.299f + effectiveBackground.green * 0.587f + effectiveBackground.blue * 0.114f < 0.5f
    val palette = if (surfaceIsDark) ExynosColorsDark else ExynosColorsLight
    val baseFontSize = (12f * config.textScale.coerceIn(OverlayConfig.MIN_TEXT_SCALE, OverlayConfig.MAX_TEXT_SCALE)).sp
    val shadow = if (config.textShadow) {
        Shadow(
            color = if (surfaceIsDark) Color.Black.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.7f),
            offset = Offset(0f, 1f),
            blurRadius = 3f,
        )
    } else {
        null
    }

    fun chipColor(tone: BatteryPowerTone): Color {
        val raw = when (config.textColorMode) {
            OverlayTextColorMode.WHITE -> Color.White
            OverlayTextColorMode.BLACK -> Color.Black
            OverlayTextColorMode.ACCENT -> palette.accent
            OverlayTextColorMode.AUTO -> when (tone) {
                BatteryPowerTone.NORMAL -> if (surfaceIsDark) Color(0xFFF0F3F7) else Color(0xFF171A1F)
                BatteryPowerTone.ACCENT -> palette.accent
                BatteryPowerTone.SUCCESS -> palette.success
                BatteryPowerTone.WARNING -> palette.warning
                BatteryPowerTone.DANGER -> palette.danger
            }
        }
        return if (config.textColorMode == OverlayTextColorMode.AUTO || config.textColorMode == OverlayTextColorMode.ACCENT) {
            raw.ensureContrast(effectiveBackground, ContrastBody)
        } else {
            raw
        }
    }

    val labelMutedColor = (if (surfaceIsDark) Color(0xFFB8C0CC) else Color(0xFF4F5765))
        .ensureContrast(effectiveBackground, ContrastBody)

    val containerShape = when (config.layoutStyle) {
        OverlayLayoutStyle.COMPACT_PILL -> RoundedCornerShape(18.dp)
        OverlayLayoutStyle.SINGLE_LINE_BAR -> RoundedCornerShape(10.dp)
        OverlayLayoutStyle.MULTI_ROW_HUD,
        OverlayLayoutStyle.METRIC_GRID,
        -> RoundedCornerShape(12.dp)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = backdropColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                backdropLabel,
                style = MaterialTheme.typography.labelSmall,
                color = backdropLabelColor,
            )
            Surface(
                shape = containerShape,
                color = surfaceColor,
                border = if (config.surfaceTheme == OverlaySurfaceTheme.TRANSPARENT) {
                    BorderStroke(1.dp, backdropLabelColor.copy(alpha = 0.25f))
                } else {
                    null
                },
            ) {
                if (chips.isEmpty()) {
                    Text(
                        stringResource(R.string.overlay_preview_empty),
                        style = MaterialTheme.typography.bodySmall.copy(shadow = shadow),
                        color = labelMutedColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                } else {
                    val clampedScale = config.textScale.coerceIn(
                        OverlayConfig.MIN_TEXT_SCALE,
                        OverlayConfig.MAX_TEXT_SCALE,
                    )
                    val baseTextStyle = MaterialTheme.typography.labelMedium.copy(
                        fontSize = baseFontSize,
                        lineHeight = (15f * clampedScale).sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                        shadow = shadow,
                    )
                    val inlineLabelStyle = baseTextStyle.copy(
                        fontSize = (9.5f * clampedScale).sp,
                        lineHeight = (12f * clampedScale).sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val chipGap = when (config.labelStyle) {
                        OverlayLabelStyle.MINIMAL -> 5.dp
                        OverlayLabelStyle.SHORT -> 6.5.dp
                        OverlayLabelStyle.FULL -> 8.dp
                    }
                    val labelGap = when (config.labelStyle) {
                        OverlayLabelStyle.MINIMAL -> 1.dp
                        OverlayLabelStyle.SHORT -> 2.dp
                        OverlayLabelStyle.FULL -> 3.dp
                    }
                    when (config.layoutStyle) {
                        OverlayLayoutStyle.COMPACT_PILL -> {
                            FlowRow(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(chipGap),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                chips.forEach { chip ->
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(labelGap),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (chip.label.isNotEmpty()) {
                                            Text(
                                                text = chip.label,
                                                style = inlineLabelStyle,
                                                color = labelMutedColor,
                                            )
                                        }
                                        Text(
                                            text = chip.value,
                                            style = baseTextStyle,
                                            color = chipColor(chip.tone),
                                        )
                                    }
                                }
                            }
                        }

                        OverlayLayoutStyle.SINGLE_LINE_BAR -> {
                            FlowRow(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(chipGap + 2.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                chips.forEach { chip ->
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(labelGap),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (chip.label.isNotEmpty()) {
                                            Text(
                                                text = chip.label,
                                                style = inlineLabelStyle,
                                                color = labelMutedColor,
                                            )
                                        }
                                        Text(
                                            text = chip.value,
                                            style = baseTextStyle,
                                            color = chipColor(chip.tone),
                                        )
                                    }
                                }
                            }
                        }

                        OverlayLayoutStyle.MULTI_ROW_HUD -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                chips.forEach { chip ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (chip.label.isNotEmpty()) {
                                            Text(
                                                text = chip.label,
                                                style = baseTextStyle.copy(fontWeight = FontWeight.Medium),
                                                color = labelMutedColor,
                                                modifier = Modifier.weight(0.38f),
                                            )
                                            Text(
                                                text = chip.value,
                                                style = baseTextStyle,
                                                color = chipColor(chip.tone),
                                                textAlign = TextAlign.End,
                                                modifier = Modifier.weight(0.62f),
                                            )
                                        } else {
                                            Text(
                                                text = chip.value,
                                                style = baseTextStyle,
                                                color = chipColor(chip.tone),
                                                textAlign = TextAlign.End,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        OverlayLayoutStyle.METRIC_GRID -> {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                chips.forEach { chip ->
                                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        if (chip.label.isNotEmpty()) {
                                            Text(
                                                text = chip.label,
                                                style = baseTextStyle.copy(
                                                    fontSize = (10f * clampedScale).sp,
                                                    lineHeight = (12f * clampedScale).sp,
                                                    fontWeight = FontWeight.Medium,
                                                ),
                                                color = labelMutedColor,
                                            )
                                        }
                                        Text(
                                            text = chip.value,
                                            style = baseTextStyle,
                                            color = chipColor(chip.tone),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionBannersSection(
    config: OverlayConfig,
    permissions: OverlayPermissionState,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestPromotedPermission: () -> Unit,
) {
    val showOverlayPerm = !permissions.canDrawOverlays
    val showNotifPerm = !permissions.hasNotificationPermission
    val showPromotedPerm = config.notificationStyle == OverlayNotificationStyle.LIVE_CHIP_PROMOTED &&
        !permissions.canPostPromotedNotifications

    if (!showOverlayPerm && !showNotifPerm && !showPromotedPerm) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay-permissions-banner"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showOverlayPerm) {
            PermissionBannerCard(
                title = stringResource(R.string.overlay_perm_draw_title),
                body = stringResource(R.string.overlay_perm_draw_body),
                actionLabel = stringResource(R.string.overlay_perm_draw_action),
                onAction = onRequestOverlayPermission,
            )
        }
        if (showNotifPerm) {
            PermissionBannerCard(
                title = stringResource(R.string.overlay_perm_notif_title),
                body = stringResource(R.string.overlay_perm_notif_body),
                actionLabel = stringResource(R.string.overlay_perm_notif_action),
                onAction = onRequestNotificationPermission,
            )
        }
        if (showPromotedPerm) {
            PermissionBannerCard(
                title = stringResource(R.string.overlay_perm_promoted_title),
                body = stringResource(R.string.overlay_perm_promoted_body),
                actionLabel = stringResource(R.string.overlay_perm_promoted_action),
                onAction = onRequestPromotedPermission,
            )
        }
    }
}

@Composable
private fun PermissionBannerCard(
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val colors = LocalExynosColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.warningContainer,
        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.warning)
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Button(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun MasterTogglesCard(
    config: OverlayConfig,
    onToggleOverlay: (Boolean) -> Unit,
    onSelectNotificationStyle: (OverlayNotificationStyle) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay-master-card"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.overlay_master_title),
                style = MaterialTheme.typography.titleSmall,
            )
            SwitchSettingRow(
                title = stringResource(R.string.overlay_toggle_title),
                description = stringResource(R.string.overlay_toggle_desc),
                checked = config.overlayEnabled,
                onCheckedChange = onToggleOverlay,
                switchTag = "overlay-master-switch",
            )
            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.overlay_notif_mode_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    stringResource(R.string.overlay_notif_mode_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OverlayNotificationStyle.entries.forEach { style ->
                        FilterChip(
                            selected = config.notificationStyle == style,
                            onClick = { onSelectNotificationStyle(style) },
                            label = { Text(stringResource(overlayNotificationLabelRes(style))) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayStyleAndMetricsCard(
    config: OverlayConfig,
    onSelectLayout: (OverlayLayoutStyle) -> Unit,
    onSelectLabelStyle: (OverlayLabelStyle) -> Unit,
    onToggleMetric: (OverlayMetric) -> Unit,
) {
    val activeSections = remember(config) {
        if (config.isAnyMonitorActive) {
            config.requiredProbeSections().size
        } else {
            OverlayConfig.sectionsForMetrics(config.enabledOverlayMetrics).size
        }
    }
    val totalSections = PowerProbeSection.OVERLAY_SECTIONS.size

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay-style-metrics-card"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Layers,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.overlay_style_section_title),
                    style = MaterialTheme.typography.titleSmall,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.overlay_layout_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OverlayLayoutStyle.entries.forEach { style ->
                        FilterChip(
                            selected = config.layoutStyle == style,
                            onClick = { onSelectLayout(style) },
                            label = { Text(stringResource(overlayLayoutLabelRes(style))) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.overlay_label_style_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OverlayLabelStyle.entries.forEach { style ->
                        FilterChip(
                            selected = config.labelStyle == style,
                            onClick = { onSelectLabelStyle(style) },
                            label = { Text(stringResource(labelStyleLabelRes(style))) },
                            modifier = Modifier.testTag("overlay-label-style-${style.name.lowercase()}"),
                        )
                    }
                }
                Text(
                    stringResource(R.string.overlay_label_style_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider()

            MetricSelectionGroups(
                selected = config.enabledOverlayMetrics,
                onToggle = onToggleMetric,
            )

            Text(
                stringResource(R.string.overlay_probe_efficiency_hint, activeSections, totalSections),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MetricSelectionGroups(
    selected: Set<OverlayMetric>,
    onToggle: (OverlayMetric) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MetricChipGroup(
            title = stringResource(R.string.overlay_metric_group_power),
            metrics = POWER_METRICS,
            selected = selected,
            onToggle = onToggle,
        )
        MetricChipGroup(
            title = stringResource(R.string.overlay_metric_group_clocks),
            metrics = CLOCK_LOAD_METRICS,
            selected = selected,
            onToggle = onToggle,
        )
        MetricChipGroup(
            title = stringResource(R.string.overlay_metric_group_thermals),
            metrics = THERMAL_METRICS,
            selected = selected,
            onToggle = onToggle,
        )
    }
}

@Composable
private fun MetricChipGroup(
    title: String,
    metrics: List<OverlayMetric>,
    selected: Set<OverlayMetric>,
    onToggle: (OverlayMetric) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            metrics.forEach { metric ->
                FilterChip(
                    selected = OverlayConfig.isMetricSelectedInUi(selected, metric),
                    onClick = { onToggle(metric) },
                    label = { Text(stringResource(overlayMetricLabelRes(metric))) },
                )
            }
        }
    }
}

@Composable
private fun OverlayControlGroup(
    title: String,
    summary: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggle: () -> Unit,
    tag: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HorizontalDivider()
                    content()
                }
            }
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTag: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (switchTag != null) Modifier.testTag(switchTag) else Modifier,
        )
    }
}

private fun horizontalAlignmentLabelRes(alignment: OverlayHorizontalAlignment): Int = when (alignment) {
    OverlayHorizontalAlignment.MANUAL -> R.string.overlay_align_manual
    OverlayHorizontalAlignment.START -> R.string.overlay_align_start
    OverlayHorizontalAlignment.CENTER -> R.string.overlay_align_center
    OverlayHorizontalAlignment.END -> R.string.overlay_align_end
}

private fun verticalAnchorLabelRes(anchor: OverlayVerticalAnchor): Int = when (anchor) {
    OverlayVerticalAnchor.MANUAL -> R.string.overlay_anchor_manual
    OverlayVerticalAnchor.TOP_EDGE -> R.string.overlay_anchor_top_edge
    OverlayVerticalAnchor.IN_STATUS_BAR -> R.string.overlay_anchor_in_bar
    OverlayVerticalAnchor.BELOW_STATUS_BAR -> R.string.overlay_anchor_below_bar
}
