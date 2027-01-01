package com.mekki.exynos2200.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mekki.exynos2200.R
import com.mekki.exynos2200.perf.ControlFeedback
import com.mekki.exynos2200.perf.ExynosPerfUiState
import com.mekki.exynos2200.perf.ExynosPerfViewModel
import com.mekki.exynos2200.perf.HydrationPhase
import com.mekki.exynos2200.perf.PerfCluster
import com.mekki.exynos2200.perf.PerfGovernorGuard
import com.mekki.exynos2200.perf.PerfGpuControl
import com.mekki.exynos2200.perf.PerfPreset
import com.mekki.exynos2200.perf.PerfPresets
import com.mekki.exynos2200.perf.PerfTopologyHint
import com.mekki.exynos2200.perf.PriorityInteractionAnalyzer
import com.mekki.exynos2200.perf.PriorityInteractionNotice
import com.mekki.exynos2200.perf.PriorityInteractionStrings
import com.mekki.exynos2200.perf.PriorityLaneState
import com.mekki.exynos2200.perf.PriorityResource
import com.mekki.exynos2200.perf.SamsungControlsState
import com.mekki.exynos2200.perf.SamsungCombo
import com.mekki.exynos2200.perf.SamsungProcessingLevel
import com.mekki.exynos2200.perf.BatteryChargingTelemetry
import com.mekki.exynos2200.perf.BatteryPowerSample
import com.mekki.exynos2200.perf.BatteryPowerTone
import com.mekki.exynos2200.perf.PowerTelemetrySnapshot
import com.mekki.exynos2200.perf.SocPowerRails
import com.mekki.exynos2200.perf.ThermalBypassController
import com.mekki.exynos2200.perf.ThermalBypassState
import com.mekki.exynos2200.perf.ThrottleLimiter
import com.mekki.exynos2200.perf.ThrottleSeverity
import com.mekki.exynos2200.perf.formatCompactWatts
import com.mekki.exynos2200.perf.hardwareTemperatureText
import com.mekki.exynos2200.perf.STOCK_CLOCK
import com.mekki.exynos2200.perf.stepUnder
import com.mekki.exynos2200.perf.perfFrequencyArgument
import com.mekki.exynos2200.perf.perfMhz
import com.mekki.exynos2200.perf.perfRawFrequency
import com.mekki.exynos2200.ui.components.PerfFrequencyControl
import com.mekki.exynos2200.ui.components.PresetReviewSheet
import com.mekki.exynos2200.ui.components.PresetStatusLine
import com.mekki.exynos2200.ui.components.SaveCurrentPresetDialog
import com.mekki.exynos2200.ui.components.OutdatedModuleLabel
import com.mekki.exynos2200.ui.components.presetDisplayName
import com.mekki.exynos2200.ui.guide.GUIDE_INCLUDED
import com.mekki.exynos2200.ui.guide.GuideInfoButton
import com.mekki.exynos2200.ui.guide.GuideTopics
import com.mekki.exynos2200.ui.guide.LocalOpenGuide
import com.mekki.exynos2200.ui.guide.PerfGuideDialog
import com.mekki.exynos2200.ui.guide.guideMoreLabel
import com.mekki.exynos2200.ui.theme.LocalExynosColors
import com.mekki.exynos2200.ui.theme.ThemeController
import com.mekki.exynos2200.AppLog
import com.mekki.exynos2200.ThermalLoss
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

private enum class PerfTab(val labelRes: Int) {
    CLOCKS(R.string.tab_clocks),
    PRIORITY(R.string.tab_priority),
    GOS(R.string.tab_gos),
    SYSTEM(R.string.tab_system),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExynosPerfScreen(
    vm: ExynosPerfViewModel,
    openOverlaySettingsSignal: Int = 0,
) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var live by rememberSaveable { mutableStateOf(true) }
    var selectedTab by rememberSaveable { mutableStateOf(PerfTab.CLOCKS) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showOverlaySettings by rememberSaveable { mutableStateOf(false) }
    var showEnergyMap by rememberSaveable { mutableStateOf(false) }
    var showSavePreset by rememberSaveable { mutableStateOf(false) }
    var showGuide by rememberSaveable { mutableStateOf(false) }
    var guideArticle by rememberSaveable { mutableStateOf<String?>(null) }
    val openGuide: (String?) -> Unit = remember {
        { id ->
            guideArticle = id
            showGuide = true
        }
    }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showHyperPopup by rememberSaveable { mutableStateOf(false) }
    val backdropBlur by animateDpAsState(
        targetValue = if (showHyperPopup) 16.dp else 0.dp,
        animationSpec = tween(durationMillis = 220),
        label = "hyper-backdrop-blur",
    )

    LaunchedEffect(openOverlaySettingsSignal) {
        if (openOverlaySettingsSignal > 0) {
            showSettings = false
            showEnergyMap = false
            showOverlaySettings = true
        }
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.refreshOnResume()
            awaitCancellation()
        }
    }
    LaunchedEffect(live, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.setLiveMonitoring(live)
            try {
                awaitCancellation()
            } finally {
                vm.stopMonitoring()
            }
        }
    }
    LaunchedEffect(selectedTab, ui.phase, ui.bootId, ui.module.active, ui.samsung.isSamsung) {
        if (ui.phase == HydrationPhase.READY) {
            when (selectedTab) {
                PerfTab.PRIORITY -> vm.refreshPriorityStates()
                PerfTab.GOS -> vm.refreshGos()
                PerfTab.SYSTEM -> vm.refreshDisplayState()
                else -> Unit
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose { vm.stopMonitoring() }
    }

    val thermalLoss by vm.thermalLoss.collectAsStateWithLifecycle()
    thermalLoss?.takeIf { ui.hasRoot == true && "thermal-bypass" !in ui.busyControls }?.let { loss ->
        ThermalLossDialog(
            loss = loss,
            error = ui.feedback["thermal-bypass"]?.takeIf { it.isError }?.message,
            onRecover = { withoutWatchdog ->
                selectedTab = PerfTab.SYSTEM
                vm.recoverThermalBypass(loss, withoutWatchdog = withoutWatchdog)
            },
            onKeepOff = { vm.keepThermalBypassOff(loss) },
            onDefer = { vm.deferThermalRecovery(loss) },
        )
    }

    if (showSettings) {
        SettingsSheet(
            state = ui,
            onDismiss = { showSettings = false },
            onExportModule = vm::exportModuleZip,
            onInstallModule = vm::installModuleViaRootManager,
            onActivateModule = vm::activateModule,
            onRestartDevice = vm::restartDevice,
            onPollingInterval = vm::setPollingInterval,
            onRestoreDefaults = vm::restoreStockDefaults,
            onOpenGuide = {
                showSettings = false
                openGuide(null)
            },
            onOpenOverlaySettings = {
                showSettings = false
                showOverlaySettings = true
            },
        )
    }

    if (showSavePreset) {
        SaveCurrentPresetDialog(
            state = ui,
            onDismiss = { showSavePreset = false },
            onSave = { name, summary, values -> vm.saveCustomPreset(name, summary, values) },
        )
    }

    if (showGuide) {
        PerfGuideDialog(
            startId = guideArticle,
            ufcTable = ui.ufcMaxTable,
            onDismiss = { showGuide = false },
        )
    }

    if (showHyperPopup && ui.samsung.isSamsung) {
        HyperOrphanPopup(
            samsung = ui.samsung,
            onScan = vm::scanHyperOrphans,
            onRelease = vm::releaseHyperOrphans,
            onDismiss = { showHyperPopup = false },
        )
    }

    if (showOverlaySettings) {
        OverlaySettingsScreen(onBack = { showOverlaySettings = false })
    } else if (showEnergyMap) {
        EnergyMapScreen(ui = ui, onBack = { showEnergyMap = false })
    } else Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (backdropBlur > 0.dp) Modifier.blur(backdropBlur) else Modifier),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium)
                            val rate = stringResource(ThemeController.pollingInterval.labelRes)
                            val liveOrPaused = if (ui.monitoring) {
                                stringResource(R.string.status_live_rate, rate)
                            } else {
                                stringResource(R.string.status_paused)
                            }
                            val modeLabel = when (ui.phase) {
                                HydrationPhase.HYDRATING -> stringResource(R.string.status_reading_hardware)
                                HydrationPhase.NO_ROOT -> stringResource(R.string.status_root_required)
                                HydrationPhase.READY -> when {
                                    ui.module.active && ui.module.pendingReboot ->
                                        stringResource(R.string.status_update_pending_reboot, liveOrPaused)
                                    ui.module.active ->
                                        stringResource(
                                            R.string.status_module_version,
                                            liveOrPaused,
                                            ui.module.version ?: stringResource(R.string.status_module_active),
                                        )
                                    ui.module.pendingReboot ->
                                        stringResource(R.string.status_module_staged_reboot, liveOrPaused)
                                    else ->
                                        stringResource(R.string.status_direct_root, liveOrPaused)
                                }
                            }
                            if (ui.phase == HydrationPhase.READY && ui.module.outdated) {
                                OutdatedModuleLabel(ui.module.version, onUpdate = { showSettings = true })
                            } else {
                                Text(
                                    modeLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        if (ui.phase == HydrationPhase.READY && ui.samsung.isSamsung) {
                            HyperCleanerTopButton(
                                staleCount = ui.samsung.hyperOrphans.size,
                                scanning = ui.samsung.hyperScanning,
                                onClick = {
                                    showHyperPopup = true
                                    if (!ui.samsung.hyperScanning && !ui.samsung.hyperReleasing) {
                                        vm.scanHyperOrphans()
                                    }
                                },
                            )
                        }
                        if (ui.phase == HydrationPhase.READY) {
                            IconButton(
                                onClick = { showEnergyMap = true },
                                modifier = Modifier.size(40.dp).testTag("open-energy-map"),
                            ) {
                                Icon(
                                    Icons.Outlined.Insights,
                                    contentDescription = stringResource(R.string.cd_energy_map),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            val colors = LocalExynosColors.current
                            IconButton(
                                onClick = { live = !live },
                                modifier = Modifier.size(40.dp).testTag("polling-toggle"),
                            ) {
                                Icon(
                                    if (live) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                    contentDescription = stringResource(
                                        if (live) R.string.cd_pause_polling else R.string.cd_resume_polling,
                                    ),
                                    tint = if (live) colors.success else colors.warning,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        IconButton(
                            onClick = vm::refresh,
                            enabled = !ui.loading,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Refresh,
                                contentDescription = stringResource(R.string.cd_refresh_hardware),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            onClick = { showSettings = true },
                            modifier = Modifier.size(40.dp).testTag("open-settings"),
                        ) {
                            Icon(
                                Icons.Outlined.Settings,
                                contentDescription = stringResource(R.string.cd_settings),
                                modifier = Modifier.size(20.dp),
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
            CompositionLocalProvider(
                LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                LocalOpenGuide provides openGuide,
            ) {
                Crossfade(
                    targetState = ui.phase,
                    animationSpec = tween(durationMillis = 200),
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    label = "hydration-phase",
                ) { phase ->
                    when (phase) {
                        HydrationPhase.HYDRATING -> HydratingSkeleton(ui.topologyHint)
                        HydrationPhase.NO_ROOT -> NoRootView(
                            banner = ui.globalBanner,
                            onRetry = vm::refresh,
                            onOpenSettings = { showSettings = true },
                            onDismissBanner = vm::dismissGlobalBanner,
                        )
                        HydrationPhase.READY -> ReadyContent(
                            ui = ui,
                            selectedTab = selectedTab,
                            showDiagnostics = showDiagnostics,
                            onSelectTab = { selectedTab = it },
                            onToggleDiagnostics = { showDiagnostics = !showDiagnostics },
                            onOpenSettings = { showSettings = true },
                            onSavePreset = { showSavePreset = true },
                            onDismissBanner = vm::dismissGlobalBanner,
                            vm = vm,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HydratingSkeleton(hint: PerfTopologyHint) {
    val transition = rememberInfiniteTransition(label = "skeleton-pulse")
    val pulse by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "skeleton-alpha",
    )
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("hydrating-skeleton"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SkeletonCard(Modifier.weight(1f).height(76.dp), pulse)
            SkeletonCard(Modifier.weight(1f).height(76.dp), pulse)
        }
        SkeletonCard(Modifier.fillMaxWidth().height(38.dp), pulse)
        SkeletonCard(Modifier.fillMaxWidth().height(82.dp), pulse)
        SkeletonCard(Modifier.fillMaxWidth().height(42.dp), pulse)
        repeat(hint.clusterCount.coerceIn(1, 4)) {
            SkeletonCard(Modifier.fillMaxWidth().height(108.dp), pulse)
        }
        if (hint.hasGpu) {
            SkeletonCard(Modifier.fillMaxWidth().height(156.dp), pulse)
        }
    }
}

@Composable
private fun SkeletonCard(modifier: Modifier, alpha: Float) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.alpha(alpha),
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(0.42f)
                    .height(12.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(6.dp)),
            )
            Box(
                Modifier
                    .fillMaxWidth(0.85f)
                    .height(10.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(6.dp)),
            )
        }
    }
}

@Composable
private fun NoRootView(
    banner: ControlFeedback?,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        banner?.let {
            BannerCard(feedback = it, onOpenSettings = null, onDismiss = onDismissBanner)
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.no_root_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.no_root_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.no_root_retry)) }
                    OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.action_open_settings)) }
                }
            }
        }
    }
}

@Composable
private fun ReadyContent(
    ui: ExynosPerfUiState,
    selectedTab: PerfTab,
    showDiagnostics: Boolean,
    onSelectTab: (PerfTab) -> Unit,
    onToggleDiagnostics: () -> Unit,
    onOpenSettings: () -> Unit,
    onSavePreset: () -> Unit,
    onDismissBanner: () -> Unit,
    vm: ExynosPerfViewModel,
) {
    val scrollState = rememberScrollState()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ui.globalBanner?.let { banner ->
            BannerCard(
                feedback = banner,
                onOpenSettings = if (banner.requiresModule) onOpenSettings else null,
                onDismiss = onDismissBanner,
            )
        }

        LiveOverviewStrip(ui)

        PriorityRecoveryArea(
            ui = ui,
            onRecover = vm::recoverPriority,
            onDismissFeedback = { vm.dismissFeedback("priority-recovery") },
        )

        val builtInPresets = remember(ui.clusters, ui.gpu) { PerfPresets.builtInPresets(ui) }
        val allPresets = builtInPresets + ui.customPresets
        var reviewingId by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingPreset by remember { mutableStateOf<PerfPreset?>(null) }
        var deletedPreset by remember { mutableStateOf<Pair<PerfPreset, Int>?>(null) }
        val requestAlerts = notificationPermissionRequest()
        fun applySelection(preset: PerfPreset) {
            vm.applyPreset(preset)
            if (preset.values["thermalBypass.active"] == "true") requestAlerts()
        }
        fun confirmApply(preset: PerfPreset) {
            if (preset.values["thermalBypass.active"] == "true" && !ui.thermalBypass.acknowledgedWarning) {
                pendingPreset = preset
            } else applySelection(preset)
        }
        pendingPreset?.let { preset ->
            BypassWarningDialog(
                onDismiss = { pendingPreset = null },
                onConfirm = {
                    pendingPreset = null
                    vm.acknowledgeThermalBypassWarning()
                    applySelection(preset)
                },
            )
        }
        allPresets.firstOrNull { it.id == reviewingId }?.let { preset ->
            val custom = !preset.builtIn
            PresetReviewSheet(
                preset = preset,
                state = ui,
                onDismiss = { reviewingId = null },
                onApply = { chosen ->
                    reviewingId = null
                    confirmApply(chosen)
                },
                onUpdate = if (custom) {
                    {
                        vm.saveCustomPreset(
                            preset.name,
                            preset.summary,
                            PerfPresets.captureCurrentValues(ui),
                            editingId = preset.id,
                        )
                    }
                } else null,
                onRename = if (custom) {
                    { name -> vm.saveCustomPreset(name, preset.summary, preset.values, editingId = preset.id) }
                } else null,
                onDelete = if (custom) {
                    {
                        deletedPreset = preset to ui.customPresets.indexOfFirst { it.id == preset.id }
                        reviewingId = null
                        vm.deleteCustomPreset(preset.id)
                    }
                } else null,
            )
        }
        deletedPreset?.let { pair ->
            LaunchedEffect(pair) {
                delay(6_000L)
                if (deletedPreset === pair) deletedPreset = null
            }
        }
        CompactPresetsStrip(
            ui = ui,
            presets = allPresets,
            deleted = deletedPreset?.first,
            onOpenPreset = { reviewingId = it.id },
            onSaveCurrent = onSavePreset,
            onUndoDelete = {
                deletedPreset?.let { (preset, index) -> vm.restoreCustomPreset(preset, index) }
                deletedPreset = null
            },
            onStop = vm::stopPreset,
            onRetry = { confirmApply(it) },
            onDismissResult = vm::dismissPresetResult,
            onDismissFeedback = { vm.dismissFeedback("preset") },
            onOpenSettings = onOpenSettings,
        )

        val visibleTabs = remember(ui.samsung.isSamsung) {
            if (ui.samsung.isSamsung) PerfTab.entries else PerfTab.entries.filter { it != PerfTab.GOS }
        }
        val activeTab = if (selectedTab in visibleTabs) selectedTab else PerfTab.CLOCKS
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth().testTag("section-tabs"),
        ) {
            visibleTabs.forEachIndexed { index, tab ->
                val tabLabel = when {
                    tab == PerfTab.PRIORITY && ui.priorityNeedsRecovery -> stringResource(R.string.tab_priority_alert)
                    tab == PerfTab.PRIORITY && ui.activePriorityCount > 0 ->
                        stringResource(R.string.tab_priority_count, ui.activePriorityCount)
                    else -> stringResource(tab.labelRes)
                }
                SegmentedButton(
                    selected = activeTab == tab,
                    onClick = { onSelectTab(tab) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = visibleTabs.size),
                    icon = {},
                    modifier = Modifier.testTag("tab-${tab.name.lowercase(Locale.ROOT)}"),
                    label = {
                        Text(
                            text = tabLabel,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }

        when (activeTab) {
            PerfTab.CLOCKS -> ClocksTabContent(ui, vm, onOpenSettings)
            PerfTab.PRIORITY -> PriorityTabContent(ui, vm, onOpenSettings)
            PerfTab.GOS -> GosTabContent(ui, vm)
            PerfTab.SYSTEM -> SystemTabContent(ui, vm, showDiagnostics, onToggleDiagnostics, onOpenSettings)
        }
    }
}

@Composable
private fun ClocksTabContent(
    ui: ExynosPerfUiState,
    vm: ExynosPerfViewModel,
    onOpenSettings: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ui.clusters.forEach { cluster ->
            key(cluster.id) {
                CpuPolicyCard(
                    cluster = cluster,
                    ui = ui,
                    onApplyPolicy = { gov, max -> vm.applyCpuPolicy(cluster, gov, max) },
                    onBootToggle = { vm.applyBootPolicy(cluster.id, it) },
                    onDismissFeedback = {
                        vm.dismissFeedback(cluster.id)
                        vm.dismissFeedback("boot-${cluster.id}")
                    },
                    onOpenSettings = onOpenSettings,
                )
            }
        }
        ui.gpu?.let { gpu ->
            GpuPolicyCard(
                gpu = gpu,
                ui = ui,
                onApplyGpu = { gov, min, max -> vm.applyGpuPolicy(gpu, gov, min, max) },
                onBootToggle = vm::applyBootGpu,
                onDismissFeedback = {
                    vm.dismissFeedback("gpu")
                    vm.dismissFeedback("boot-gpu")
                },
                onOpenSettings = onOpenSettings,
            )
        }
    }
}

@Composable
private fun PriorityTabContent(
    ui: ExynosPerfUiState,
    vm: ExynosPerfViewModel,
    onOpenSettings: () -> Unit,
) {
    PriorityLanesSection(
        ui = ui,
        onToggleLane = vm::applyPriorityLane,
        onDismissFeedback = vm::dismissFeedback,
        onOpenSettings = onOpenSettings,
    )
}

@Composable
private fun SystemTabContent(
    ui: ExynosPerfUiState,
    vm: ExynosPerfViewModel,
    showDiagnostics: Boolean,
    onToggleDiagnostics: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DisplayRefreshSection(
            ui = ui,
            onSelectMode = vm::applyDisplayRate,
            onSelectPower = vm::applyDisplayPower,
            onRefreshModes = vm::refreshDisplayState,
            onDismissFeedback = {
                vm.dismissFeedback("display")
                vm.dismissFeedback("display-power")
            },
            onOpenSettings = onOpenSettings,
        )
        SamsungControlsSection(
            ui = ui,
            onLightProfileChange = vm::applySamsungLightProfile,
            onProcessingChange = vm::applySamsungProcessing,
            onProcessingSupportChange = vm::setProcessingSupport,
            onDismissFeedback = vm::dismissFeedback,
        )
        SdhmsThermalSection(
            ui = ui,
            onToggleEnabled = vm::setSdhmsEnabled,
            onSetDelta = vm::setSdhmsThermalDelta,
            onToggleBrightness = vm::setSdhmsBrightnessRelease,
            onToggleModem = vm::setSdhmsModemRelease,
            onToggleMultiWindow = vm::setSdhmsMultiWindowRelease,
            onToggleCpuCaps = vm::setSdhmsCpuCapRelease,
            onToggleGpuCaps = vm::setSdhmsGpuCapRelease,
            onToggleCharging = vm::setSdhmsChargingRelease,
            onDismissFeedback = {
                vm.dismissFeedback("sdhms-enabled")
                vm.dismissFeedback("sdhms-delta")
                vm.dismissFeedback("sdhms-brightness")
                vm.dismissFeedback("sdhms-modem")
                vm.dismissFeedback("sdhms-multiwindow")
                vm.dismissFeedback("sdhms-cpu-caps")
                vm.dismissFeedback("sdhms-gpu-caps")
                vm.dismissFeedback("sdhms-charging")
            },
        )
        val requestNotifications = notificationPermissionRequest()
        LowLevelThermalBypassSection(
            ui = ui,
            onAcknowledgeWarning = vm::acknowledgeThermalBypassWarning,
            onToggleMaster = { enabled ->
                vm.setThermalBypassEnabled(enabled)
                if (enabled) requestNotifications()
            },
            onUpdateConfig = vm::updateThermalBypassConfig,
            onRestore = vm::restoreThermalBypass,
            onDismissFeedback = { vm.dismissFeedback("thermal-bypass") },
        )
        TextButton(
            onClick = onToggleDiagnostics,
            modifier = Modifier.testTag("perf-diagnostics"),
        ) {
            Text(stringResource(if (showDiagnostics) R.string.diagnostics_hide else R.string.diagnostics_show))
        }
        if (showDiagnostics) {
            DiagnosticsSection(ui)
        }
    }
}

@Composable
private fun BannerCard(
    feedback: ControlFeedback,
    onOpenSettings: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val colors = LocalExynosColors.current
    val bg = if (feedback.requiresModule || feedback.isError) colors.warningContainer else colors.accentContainer
    val fg = if (feedback.requiresModule || feedback.isError) colors.warning else colors.accent
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bg,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(feedback.message, style = MaterialTheme.typography.bodySmall, color = fg)
                if (onOpenSettings != null) {
                    TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.action_open_settings_module)) }
                }
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_dismiss))
            }
        }
    }
}

@Composable
private fun LiveOverviewStrip(ui: ExynosPerfUiState) {
    val sample = ui.sample
    val thermal = ui.thermal
    val power = sample?.power
    val colors = LocalExynosColors.current

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val cpuMaxCur = sample?.clusterCurrentKhz?.values?.maxOrNull()
            ?: ui.clusters.maxOfOrNull { it.currentKhz }
        val gpuCur = sample?.gpuCurrent ?: ui.gpu?.current
        val gpuMhzText = if (gpuCur != null && ui.gpu != null && gpuCur > 0L) {
            stringResource(R.string.freq_mhz_value, perfMhz(gpuCur, ui.gpu.hzMultiplier))
        } else "—"

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LoadPanel(
                title = stringResource(R.string.overview_cpu),
                usage = sample?.cpuUsagePercent,
                clock = cpuMaxCur?.takeIf { it > 0L }?.let { stringResource(R.string.freq_mhz_value, perfMhz(it)) } ?: "—",
                temperature = hardwareTemperatureText(thermal?.temperature("CPU")),
                modifier = Modifier.weight(1f),
            )
            LoadPanel(
                title = stringResource(R.string.overview_gpu),
                usage = sample?.gpuBusyPercent ?: ui.gpu?.busyPercent,
                clock = gpuMhzText,
                temperature = hardwareTemperatureText(thermal?.temperature("GPU")),
                modifier = Modifier.weight(1f),
            )
        }

        val activeAgents = ui.activeThrottleAgents
        val thermalColor = when {
            thermal?.strongWarning == true || activeAgents.any { it.contains("TMU") || it.contains("AFM") } -> colors.danger
            activeAgents.isNotEmpty() || thermal?.mitigationActive == true -> colors.warning
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val statusText = when {
            activeAgents.isNotEmpty() -> stringResource(R.string.thermal_throttled_by, activeAgents.take(2).joinToString(" + "))
            ui.thermalError != null -> ui.thermalError
            thermal == null -> stringResource(R.string.thermal_reading)
            thermal.strongWarning -> stringResource(R.string.thermal_throttling)
            thermal.mitigationActive -> stringResource(R.string.thermal_mitigation)
            thermal.thermalStatus == 0 -> stringResource(R.string.thermal_none)
            else -> stringResource(R.string.thermal_live)
        }
        val battTemp = thermal?.temperature("BATTERY")
            ?: power?.battery?.tempDeciC?.let { it * 100L }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth().testTag("overview-power"),
        ) {
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                var statusLines by remember { mutableIntStateOf(1) }
                val roomy = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale >= 380f
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(R.string.overview_bat_temp, hardwareTemperatureText(battTemp)),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(
                        stringResource(R.string.overview_skin_temp, hardwareTemperatureText(thermal?.temperature("SKIN"))),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(
                        statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = thermalColor,
                        textAlign = if (roomy) TextAlign.End else TextAlign.Start,
                        minLines = statusLines,
                        onTextLayout = { if (it.lineCount > statusLines) statusLines = it.lineCount },
                        modifier = (if (roomy) Modifier.weight(1f) else Modifier.fillMaxWidth()).testTag("overview-status"),
                    )
                }

                val batteryPower = power?.battery
                val rails = power?.rails
                if (batteryPower != null || rails?.hasAnyRail == true) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
                }
                if (batteryPower != null) {
                    BatteryPowerLine(batteryPower)
                }
                if (rails != null && rails.hasAnyRail) {
                    SocPowerRailsLine(rails)
                }
            }
        }
    }
}

@Composable
private fun BatteryPowerTone.toColor() = when (this) {
    BatteryPowerTone.ACCENT -> LocalExynosColors.current.accent
    BatteryPowerTone.SUCCESS -> LocalExynosColors.current.success
    BatteryPowerTone.WARNING -> LocalExynosColors.current.warning
    BatteryPowerTone.DANGER -> LocalExynosColors.current.danger
    BatteryPowerTone.NORMAL -> MaterialTheme.colorScheme.onSurface
}

@Composable
private fun BatteryPowerLine(battery: BatteryPowerSample) {
    val colors = LocalExynosColors.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val pwrText = battery.formattedPower()
    val speed = battery.speed
    val status = battery.status
    val netDrainingWhileCharging = status == "Charging" && battery.powerW != null && battery.powerW!! <= -0.3

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxWidth().testTag("overview-battery-power"),
    ) {
        battery.level?.let { lvl ->
            Text(
                "$lvl%",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = battery.levelTone().toColor(),
            )
        }
        if (speed != null || pwrText != null) {
            Text(
                buildAnnotatedString {
                    when {
                        netDrainingWhileCharging -> {
                            if (speed != null) {
                                withStyle(SpanStyle(color = battery.speedTone().toColor(), fontWeight = FontWeight.Medium)) {
                                    append(speed)
                                }
                                append(" ")
                            }
                            if (pwrText != null) {
                                withStyle(SpanStyle(color = colors.danger, fontWeight = FontWeight.SemiBold)) {
                                    append(pwrText)
                                }
                            }
                        }
                        status == "Discharging" -> {
                            withStyle(SpanStyle(color = muted)) { append(speed ?: "Disch") }
                            if (pwrText != null) {
                                append(" ")
                                withStyle(SpanStyle(color = battery.powerTone().toColor(), fontWeight = FontWeight.SemiBold)) {
                                    append(pwrText)
                                }
                            }
                        }
                        else -> {
                            val combo = listOfNotNull(speed, pwrText).joinToString(" ")
                            withStyle(SpanStyle(color = battery.powerTone().toColor(), fontWeight = FontWeight.SemiBold)) {
                                append(combo)
                            }
                        }
                    }
                },
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.testTag("overview-battery-watts"),
            )
        }
        battery.formattedVoltage()?.let { v ->
            Text(v, style = MaterialTheme.typography.labelMedium, color = muted)
        }
        battery.formattedCurrent()?.let { ma ->
            Text(ma, style = MaterialTheme.typography.labelMedium, color = muted)
        }
        battery.siopLevel?.takeIf { it < 100 }?.let { siop ->
            Text(
                stringResource(R.string.overview_power_siop, siop),
                style = MaterialTheme.typography.labelMedium,
                color = colors.warning,
            )
        }
        battery.formattedEta()?.let { eta ->
            Text(eta, style = MaterialTheme.typography.labelMedium, color = muted)
        }
    }
}

@Composable
private fun SocPowerRailsLine(rails: SocPowerRails) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val items = buildList {
        rails.socUw?.let { add(stringResource(R.string.overview_rail_soc, formatCompactWatts(it))) }
        rails.cpuTotalUw?.let { add(stringResource(R.string.overview_rail_cpu, formatCompactWatts(it))) }
        rails.gpuUw?.let { add(stringResource(R.string.overview_rail_gpu, formatCompactWatts(it))) }
        rails.memTotalUw?.let { add(stringResource(R.string.overview_rail_mem, formatCompactWatts(it))) }
    }
    if (items.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxWidth().testTag("overview-soc-rails"),
    ) {
        items.forEach { entry ->
            Text(
                entry,
                style = MaterialTheme.typography.labelSmall,
                color = muted,
            )
        }
    }
}

@Composable
private fun CompactPresetsStrip(
    ui: ExynosPerfUiState,
    presets: List<PerfPreset>,
    deleted: PerfPreset?,
    onOpenPreset: (PerfPreset) -> Unit,
    onSaveCurrent: () -> Unit,
    onUndoDelete: () -> Unit,
    onStop: () -> Unit,
    onRetry: (PerfPreset) -> Unit,
    onDismissResult: () -> Unit,
    onDismissFeedback: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val feedback = ui.feedback["preset"]

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val title = stringResource(R.string.presets_title)
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    GuideInfoButton(GuideTopics.PRESETS, title)
                }
                TextButton(
                    onClick = onSaveCurrent,
                    enabled = ui.clusters.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.heightIn(min = 30.dp),
                ) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_save), style = MaterialTheme.typography.labelLarge)
                }
            }

            if (presets.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(presets, key = { it.id }) { preset ->
                        val running = ui.presetRun?.presetId == preset.id
                        FilterChip(
                            selected = running || (ui.presetRun == null && ui.activePresetId == preset.id),
                            onClick = { onOpenPreset(preset) },
                            label = { Text(presetDisplayName(preset), maxLines = 1) },
                            modifier = Modifier.testTag("preset-chip-${preset.id}"),
                        )
                    }
                }
                PresetStatusLine(
                    ui = ui,
                    presets = presets,
                    onStop = onStop,
                    onRetry = onRetry,
                    onDismissResult = onDismissResult,
                    onSaveAsNew = onSaveCurrent,
                )
            }
            if (deleted != null) {
                Row(
                    Modifier.fillMaxWidth().testTag("preset-deleted"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.preset_deleted, presetDisplayName(deleted)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onUndoDelete,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 30.dp),
                    ) { Text(stringResource(R.string.preset_undo)) }
                }
            }
            InlineFeedback(feedback, onOpenSettings, onDismissFeedback)
        }
    }
}

@Composable
private fun PerfCluster.shortTitle(): String = when (id) {
    "policy0" -> stringResource(R.string.cluster_little)
    "policy3", "policy4" -> stringResource(R.string.cluster_mid)
    "policy7" -> stringResource(R.string.cluster_prime)
    else -> id
}

@Composable
private fun PerfCluster.compactCoreRange(): String {
    val nums = cores.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
    return when {
        nums.isEmpty() -> ""
        nums.size == 1 -> stringResource(R.string.cluster_cores_single, nums.first())
        else -> stringResource(R.string.cluster_cores_range, nums.first(), nums.last())
    }
}

@Composable
private fun CpuPolicyCard(
    cluster: PerfCluster,
    ui: ExynosPerfUiState,
    onApplyPolicy: (governor: String, maxMhz: String) -> Unit,
    onBootToggle: (Boolean) -> Unit,
    onDismissFeedback: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val targetMem = ui.clusterTargets[cluster.id]
    val pendingSync = cluster.id in ui.pendingSyncControls || targetMem?.pendingSync == true
    val liveMax = ui.sample?.clusterMaxKhz?.get(cluster.id) ?: cluster.effectiveMaxKhz
    // The slider stays on the chosen target; active caps are shown below it.
    val anchoredMax = targetMem?.maxKhz ?: cluster.requestedMaxKhz?.takeIf { it > 0L } ?: liveMax
    val anchoredGov = targetMem?.governor ?: cluster.governor
    val observedCur = ui.sample?.clusterCurrentKhz?.get(cluster.id) ?: cluster.currentKhz
    val limiter = ui.sample?.clusterLimiters?.get(cluster.id) ?: cluster.activeLimiter
    val targetText = if (anchoredMax > 0L && !cluster.stockMax) perfMhz(anchoredMax) else ""
    val feedback = ui.feedback[cluster.id] ?: ui.feedback["boot-${cluster.id}"]
    val guarded = PerfGovernorGuard.isCflmWaltGuarded(cluster)
    val safeGovs = remember(cluster, anchoredGov) {
        PerfGovernorGuard.allowedGovernors(cluster).let { safe ->
            if (anchoredGov.isNotBlank() && anchoredGov !in safe && anchoredGov in cluster.governors) safe + anchoredGov else safe
        }
    }

    Surface(
        Modifier.fillMaxWidth().testTag("policy-${cluster.id}"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp).animateContentSize(spring(stiffness = Spring.StiffnessMedium)),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PerfFrequencyControl(
                id = "${cluster.id}-max",
                label = stringResource(R.string.cluster_max_label),
                value = targetText,
                choices = cluster.frequenciesKhz.map { perfMhz(it) },
                enabled = ui.isRootReady,
                pendingSync = pendingSync,
                stepChoices = true,
                pickerTitle = stringResource(R.string.cluster_max_picker_title, cluster.displayTitle),
                onStock = { onApplyPolicy(anchoredGov, STOCK_CLOCK) },
                onValue = {},
                onSettle = { settled -> onApplyPolicy(anchoredGov, settled) },
                headerPrefix = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(cluster.shortTitle(), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                        val rangeLabel = cluster.compactCoreRange()
                        if (rangeLabel.isNotEmpty()) {
                            Text(
                                rangeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                },
                supporting = {
                    val clusterPower = ui.sample?.power?.clusterPower?.get(cluster.id)?.formatted()
                    LiveClockLine(
                        current = perfMhz(observedCur),
                        power = clusterPower,
                        hold = when {
                            limiter != null -> ClockHold(
                                perfMhz(cluster.frequenciesKhz.stepUnder(limiter.limitKhz ?: liveMax)),
                                limiter.agent,
                                throttled = limiter.severity == ThrottleSeverity.THROTTLED,
                            )
                            !pendingSync && liveMax > 0L && anchoredMax > 0L && liveMax != anchoredMax ->
                                ClockHold(perfMhz(liveMax), null, throttled = liveMax < anchoredMax)
                            else -> null
                        },
                        tag = "live-cap-${cluster.id}",
                    )
                },
            )
            cluster.idleMaxKhz?.let { saved ->
                IdleClockRow(perfMhz(saved), "idle-${cluster.id}", ui.isRootReady) { onApplyPolicy(anchoredGov, perfMhz(saved)) }
            }

            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                InlineGovernorChip(
                    value = anchoredGov,
                    stock = cluster.stockGovernor,
                    choices = safeGovs,
                    enabled = ui.isRootReady,
                    tag = "gov-${cluster.id}",
                    onSelect = { nextGov -> onApplyPolicy(nextGov, "") },
                )
                if (ui.module.active) {
                    CompactBootPill(
                        enabled = true,
                        bootEnabled = cluster.bootEnabled,
                        tag = "boot-${cluster.id}",
                        onToggle = { onBootToggle(!cluster.bootEnabled) },
                    )
                }
            }

            if (guarded) {
                Text(
                    stringResource(R.string.cluster_walt_guard_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalExynosColors.current.warning,
                )
            } else {
                PerfGovernorGuard.exynosGovernorHint(cluster, anchoredGov)?.let { hint ->
                    Text(hint, style = MaterialTheme.typography.bodySmall, color = LocalExynosColors.current.warning)
                }
            }
            InlineFeedback(feedback, onOpenSettings, onDismissFeedback)
        }
    }
}

private data class ClockHold(val mhz: String, val agent: String?, val throttled: Boolean)

/** The live clock, optional rail wattage, and what limits it. Has a line of its own, so any screen and font size can wrap it. */
@Composable
private fun LiveClockLine(current: String, power: String? = null, hold: ClockHold?, tag: String) {
    val colors = LocalExynosColors.current
    // Limits come and go twice a second. Keep the tallest height so the page does not jump.
    var lines by remember { mutableIntStateOf(1) }
    val now = stringResource(R.string.live_clock_now, current)
    val limit = when {
        hold == null -> ""
        hold.agent == null -> stringResource(
            if (hold.throttled) R.string.live_clock_throttled else R.string.live_clock_limited, hold.mhz,
        )
        else -> stringResource(
            if (hold.throttled) R.string.live_clock_throttled_by else R.string.live_clock_limited_by, hold.mhz, hold.agent,
        )
    }
    Text(
        buildAnnotatedString {
            append(now)
            if (!power.isNullOrEmpty()) {
                append(" · ")
                withStyle(SpanStyle(color = colors.accent, fontWeight = FontWeight.Medium)) {
                    append(power)
                }
            }
            if (limit.isNotEmpty()) {
                append(" · ")
                withStyle(SpanStyle(color = if (hold?.throttled == true) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant)) {
                    append(limit)
                }
            }
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        minLines = lines,
        onTextLayout = { if (it.lineCount > lines) lines = it.lineCount },
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

@Composable
private fun GpuPolicyCard(
    gpu: PerfGpuControl,
    ui: ExynosPerfUiState,
    onApplyGpu: (governor: String, minMhz: String, maxMhz: String) -> Unit,
    onBootToggle: (Boolean) -> Unit,
    onDismissFeedback: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val targetMem = ui.gpuTarget
    val pendingSync = "gpu" in ui.pendingSyncControls || targetMem?.pendingSync == true
    val liveMin = ui.sample?.gpuMin?.takeIf { it > 0L } ?: gpu.min
    val liveMax = ui.sample?.gpuMax?.takeIf { it > 0L } ?: gpu.max
    val effectiveCap = ui.sample?.gpuEffectiveMax?.takeIf { it > 0L } ?: gpu.effectiveMax?.takeIf { it > 0L } ?: liveMax
    val anchoredMin = targetMem?.min ?: gpu.requestedMin?.takeIf { it > 0L } ?: liveMin
    val anchoredMax = targetMem?.max ?: gpu.requestedMax?.takeIf { it > 0L } ?: liveMax
    val anchoredGov = targetMem?.governor ?: gpu.governor
    val obsCur = ui.sample?.gpuCurrent ?: gpu.current
    val limiter = ui.sample?.gpuLimiter ?: gpu.activeLimiter
    val minText = if (anchoredMin > 0L && !gpu.stockMin) perfMhz(anchoredMin, gpu.hzMultiplier) else ""
    val maxText = if (anchoredMax > 0L && !gpu.stockMax) perfMhz(anchoredMax, gpu.hzMultiplier) else ""
    val feedback = ui.feedback["gpu"] ?: ui.feedback["boot-gpu"]
    val frequencies = remember(gpu.frequencies, gpu.hzMultiplier) {
        gpu.frequencies.map { perfMhz(it, gpu.hzMultiplier) }
    }

    Surface(
        Modifier.fillMaxWidth().testTag("policy-gpu"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp).animateContentSize(spring(stiffness = Spring.StiffnessMedium)),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column {
                Text(
                    if (gpu.isExynosSgpu) {
                        stringResource(R.string.gpu_title_xclipse)
                    } else {
                        stringResource(R.string.gpu_title_generic, gpu.kind)
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                val rangeMoved = (liveMin > 0L && anchoredMin > 0L && liveMin != anchoredMin) ||
                    (effectiveCap > 0L && anchoredMax > 0L && effectiveCap != anchoredMax)
                LiveClockLine(
                    current = if (obsCur > 0L) perfMhz(obsCur, gpu.hzMultiplier) else "0",
                    power = ui.sample?.power?.gpuPower?.formatted(),
                    hold = when {
                        limiter != null -> ClockHold(
                            perfMhz(gpu.frequencies.stepUnder(limiter.limitKhz ?: effectiveCap), gpu.hzMultiplier),
                            limiter.agent,
                            throttled = limiter.severity == ThrottleSeverity.THROTTLED,
                        )
                        !pendingSync && rangeMoved -> ClockHold(
                            stringResource(
                                R.string.live_clock_range,
                                perfMhz(liveMin, gpu.hzMultiplier), perfMhz(effectiveCap, gpu.hzMultiplier),
                            ),
                            null,
                            throttled = effectiveCap in 1 until anchoredMax,
                        )
                        else -> null
                    },
                    tag = "live-cap-gpu",
                )
            }

            val samsungMin = ui.sample?.samsungGpuMin
            val devfreqMin = ui.sample?.devfreqGpuMin
            if (gpu.isExynosSgpu && samsungMin != null && devfreqMin != null && samsungMin != devfreqMin) {
                Text(
                    stringResource(R.string.gpu_floor_sources, perfMhz(samsungMin, 1000), perfMhz(devfreqMin, 1000)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            PerfFrequencyControl(
                id = "gpu-min",
                label = stringResource(R.string.gpu_min_label),
                value = minText,
                choices = frequencies,
                enabled = ui.isRootReady,
                pendingSync = pendingSync,
                hzMultiplier = gpu.hzMultiplier,
                stepChoices = true,
                pickerTitle = stringResource(R.string.gpu_min_picker_title),
                onStock = { onApplyGpu(anchoredGov, STOCK_CLOCK, "") },
                onValue = {},
                onSettle = { settled -> onApplyGpu(anchoredGov, settled, "") },
            )
            PerfGovernorGuard.exynosGpuMinHint(gpu, anchoredMin)?.let { hint ->
                Text(hint, style = MaterialTheme.typography.bodySmall, color = LocalExynosColors.current.warning)
            }

            PerfFrequencyControl(
                id = "gpu-max",
                label = stringResource(R.string.gpu_max_label),
                value = maxText,
                choices = frequencies,
                enabled = ui.isRootReady,
                pendingSync = pendingSync,
                hzMultiplier = gpu.hzMultiplier,
                stepChoices = true,
                pickerTitle = stringResource(R.string.gpu_max_picker_title),
                onStock = { onApplyGpu(anchoredGov, "", STOCK_CLOCK) },
                onValue = {},
                onSettle = { settled -> onApplyGpu(anchoredGov, "", settled) },
            )
            if (gpu.idleMin != null || gpu.idleMax != null) {
                val low = gpu.idleMin?.let { perfMhz(it, gpu.hzMultiplier) }
                val high = gpu.idleMax?.let { perfMhz(it, gpu.hzMultiplier) }
                IdleClockRow(listOfNotNull(low, high).joinToString("–"), "idle-gpu", ui.isRootReady) {
                    onApplyGpu(anchoredGov, low.orEmpty(), high.orEmpty())
                }
            }

            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                InlineGovernorChip(
                    value = anchoredGov,
                    stock = gpu.stockGovernor,
                    choices = gpu.governors,
                    enabled = ui.isRootReady,
                    tag = "gov-gpu",
                    onSelect = { nextGov -> onApplyGpu(nextGov, "", "") },
                )
                if (ui.module.active) {
                    CompactBootPill(
                        enabled = true,
                        bootEnabled = gpu.bootEnabled,
                        tag = "boot-gpu",
                        onToggle = { onBootToggle(!gpu.bootEnabled) },
                    )
                }
            }

            InlineFeedback(feedback, onOpenSettings, onDismissFeedback)
        }
    }
}

@Composable
private fun IdleClockRow(clock: String, tag: String, enabled: Boolean, onUse: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.clock_saved_idle, clock),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onUse, enabled = enabled) { Text(stringResource(R.string.action_use)) }
    }
}

@Composable
private fun InlineGovernorChip(
    value: String,
    stock: String?,
    choices: List<String>,
    enabled: Boolean,
    tag: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { if (enabled && choices.isNotEmpty()) expanded = true },
            enabled = enabled && choices.isNotEmpty(),
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.heightIn(min = 30.dp).testTag(tag),
        ) {
            Row(
                Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    stringResource(if (value == stock) R.string.gov_chip_stock else R.string.gov_chip_label, value),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(Icons.Outlined.ArrowDropDown, contentDescription = stringResource(R.string.cd_change_governor), modifier = Modifier.size(16.dp))
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            choices.sortedByDescending { it == stock }.forEach { gov ->
                DropdownMenuItem(
                    text = { Text(gov) },
                    trailingIcon = if (gov == stock) {
                        { Text(stringResource(R.string.clock_stock), style = MaterialTheme.typography.labelMedium) }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(gov)
                    },
                )
            }
        }
    }
}

/** Stopped-worker card, then its result once lanes recover. */
@Composable
private fun PriorityRecoveryArea(
    ui: ExynosPerfUiState,
    onRecover: () -> Unit,
    onDismissFeedback: () -> Unit,
) {
    val busy = "priority-recovery" in ui.busyControls
    val feedback = ui.feedback["priority-recovery"]
    if (ui.priorityNeedsRecovery || busy) {
        PriorityRecoveryCard(
            busy = busy,
            stageMessage = ui.priorityRecoveryStage,
            feedback = feedback,
            onRecover = onRecover,
            onDismissFeedback = onDismissFeedback,
        )
    } else if (feedback != null) {
        InlineFeedback(feedback, null, onDismissFeedback)
    }
}

@Composable
internal fun PriorityRecoveryCard(
    busy: Boolean,
    stageMessage: String?,
    feedback: ControlFeedback?,
    onRecover: () -> Unit,
    onDismissFeedback: () -> Unit,
) {
    val colors = LocalExynosColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.warningContainer,
        modifier = Modifier.fillMaxWidth().testTag("priority-recovery-banner"),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.priority_worker_stopped_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.warning,
                    )
                    Text(
                        stringResource(R.string.priority_worker_stopped_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalButton(
                    onClick = onRecover,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("priority-recover-button"),
                ) {
                    if (busy) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp).testTag("priority-recover-progress"),
                                strokeWidth = 2.dp,
                            )
                            Text(stringResource(R.string.action_recovering))
                        }
                    } else {
                        Text(stringResource(R.string.action_recover))
                    }
                }
            }
            if (busy && !stageMessage.isNullOrBlank()) {
                Text(
                    stageMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("priority-recovery-stage"),
                )
            }
            InlineFeedback(feedback, null, onDismissFeedback)
        }
    }
}

@Composable
private fun CompactBootPill(
    enabled: Boolean,
    bootEnabled: Boolean,
    tag: String,
    onToggle: () -> Unit,
) {
    val colors = LocalExynosColors.current
    Surface(
        onClick = onToggle,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        color = if (bootEnabled) colors.accentContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (bootEnabled) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.heightIn(min = 30.dp).testTag(tag),
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(
                        if (bootEnabled) colors.accent else MaterialTheme.colorScheme.outline,
                        CircleShape,
                    ),
            )
            Text(
                stringResource(if (bootEnabled) R.string.boot_on else R.string.boot_off),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
internal fun PriorityLanesSection(
    ui: ExynosPerfUiState,
    onToggleLane: (PriorityResource, Boolean, String) -> Unit,
    onDismissFeedback: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = LocalExynosColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = when {
                ui.module.active -> MaterialTheme.colorScheme.surfaceContainer
                ui.module.pendingReboot -> colors.warningContainer
                else -> MaterialTheme.colorScheme.surfaceContainer
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .background(
                                when {
                                    ui.priorityNeedsRecovery -> colors.warning
                                    ui.module.active -> colors.success
                                    ui.module.pendingReboot -> colors.warning
                                    else -> colors.muted
                                },
                                CircleShape,
                            ),
                    )
                    Text(
                        when {
                            ui.priorityNeedsRecovery -> stringResource(R.string.priority_header_stopped)
                            ui.module.active -> stringResource(R.string.priority_header_active, ui.activePriorityCount)
                            ui.module.pendingReboot -> stringResource(R.string.priority_header_staged)
                            else -> stringResource(R.string.priority_header_requires_module)
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                    GuideInfoButton(GuideTopics.PRIORITY, stringResource(R.string.tab_priority))
                }
                if (!ui.module.active) {
                    TextButton(
                        onClick = onOpenSettings,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 30.dp),
                    ) {
                        Text(stringResource(R.string.action_module))
                    }
                }
            }
        }

        val cpuLane = ui.priorities[PriorityResource.CPU_UFC]?.takeIf {
            ui.gpu?.kind != "kgsl" || it.supported || it.enabled
        }
        if (cpuLane != null) {
            PriorityLaneCard(
                resource = PriorityResource.CPU_UFC,
                lane = cpuLane,
                title = stringResource(R.string.priority_cpu_title),
                detail = stringResource(R.string.priority_cpu_detail),
                freqLabel = stringResource(R.string.priority_cpu_freq_label),
                ui = ui,
                onToggle = { enabled, max -> onToggleLane(PriorityResource.CPU_UFC, enabled, max) },
                onDismissFeedback = { onDismissFeedback(PriorityResource.CPU_UFC.controlKey) },
                onOpenSettings = onOpenSettings,
            )
        }

        val littleLane = ui.priorities[PriorityResource.LITTLE_HEADROOM]?.takeIf {
            ui.gpu?.kind != "kgsl" || it.supported || it.enabled
        }
        if (littleLane != null) {
            val feedback = ui.feedback[PriorityResource.LITTLE_HEADROOM.controlKey]
            val littleSyncing = PriorityResource.LITTLE_HEADROOM.controlKey in ui.busyControls
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth().testTag("little-headroom-card"),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PerfSwitch(
                        label = stringResource(R.string.priority_little_title),
                        checked = littleLane.enabled,
                        enabled = littleLane.supported || littleLane.enabled || !ui.module.active,
                        loading = littleSyncing,
                        detail = stringResource(R.string.priority_little_detail),
                        guideArticle = GuideTopics.LITTLE_HEADROOM,
                        onChange = { onToggleLane(PriorityResource.LITTLE_HEADROOM, it, "") },
                    )
                    PriorityStatusBadge(lane = littleLane, syncing = littleSyncing)
                    val littleStrings = rememberPriorityInteractionStrings()
                    PriorityInteractionNoticeChip(
                        notice = PriorityInteractionAnalyzer.forLittleHeadroom(ui, littleStrings),
                        testTagPrefix = "little-headroom-interaction",
                    )
                    InlineFeedback(feedback, onOpenSettings) {
                        onDismissFeedback(PriorityResource.LITTLE_HEADROOM.controlKey)
                    }
                }
            }
        }

        val gpuLane = ui.priorities[PriorityResource.GPU]
        if (gpuLane != null) {
            PriorityLaneCard(
                resource = PriorityResource.GPU,
                lane = gpuLane,
                title = stringResource(R.string.priority_gpu_title),
                detail = stringResource(R.string.priority_gpu_detail),
                freqLabel = stringResource(R.string.priority_gpu_freq_label),
                ui = ui,
                onToggle = { enabled, max -> onToggleLane(PriorityResource.GPU, enabled, max) },
                onDismissFeedback = { onDismissFeedback(PriorityResource.GPU.controlKey) },
                onOpenSettings = onOpenSettings,
            )
        }
    }
}

@Composable
private fun PriorityStatusBadge(
    lane: PriorityLaneState,
    syncing: Boolean = false,
) {
    val colors = LocalExynosColors.current
    val statusText = when {
        !lane.supported -> lane.summary
        syncing -> if (lane.enabled) {
            lane.maxKhz?.takeIf { lane.resource != PriorityResource.LITTLE_HEADROOM }?.let {
                stringResource(R.string.priority_status_turning_on_mhz, perfMhz(it.toLong()))
            } ?: stringResource(R.string.priority_status_turning_on)
        } else {
            stringResource(R.string.priority_status_turning_off)
        }
        !lane.enabled -> lane.summary
        lane.stopped -> {
            val detail = lane.failureReason?.takeIf { it.isNotBlank() }
            if (detail != null) stringResource(R.string.priority_stopped_detail, stringResource(R.string.priority_status_stopped), detail)
            else stringResource(R.string.priority_status_stopped)
        }
        lane.observedStatus.equals("PENDING", ignoreCase = true) ||
            lane.workerPhase.equals("starting", ignoreCase = true) ->
            stringResource(R.string.priority_status_starting)
        lane.workerPhase.equals("retrying", ignoreCase = true) ->
            stringResource(R.string.priority_status_retrying)
        lane.verifiedActive -> lane.maxKhz?.let {
            stringResource(R.string.priority_status_active_mhz, perfMhz(it.toLong()))
        } ?: stringResource(R.string.priority_status_active)
        else -> lane.summary
    }
    val tint = when {
        syncing -> colors.accent
        lane.stopped -> colors.warning
        lane.enabled && (lane.observedStatus.equals("PENDING", ignoreCase = true) || lane.workerPhase.equals("retrying", ignoreCase = true)) -> colors.accent
        lane.verifiedActive || lane.enabled -> colors.success
        !lane.supported -> colors.muted
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        statusText,
        style = MaterialTheme.typography.labelMedium,
        color = tint,
    )
}

@Composable
private fun PriorityLaneCard(
    resource: PriorityResource,
    lane: PriorityLaneState,
    title: String,
    detail: String,
    freqLabel: String,
    ui: ExynosPerfUiState,
    onToggle: (Boolean, String) -> Unit,
    onDismissFeedback: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val defaultMax = lane.maxKhz?.let { perfMhz(it.toLong()) }
        ?: lane.ceilingsKhz.lastOrNull()?.let { perfMhz(it.toLong()) }
        ?: ""
    var draftMax by remember(resource, lane.maxKhz, lane.ceilingsKhz) { mutableStateOf(defaultMax) }
    val feedback = ui.feedback[resource.controlKey]
    val syncing = resource.controlKey in ui.busyControls
    val selectedKhz = perfRawFrequency(draftMax)?.takeIf { it > 0L } ?: lane.maxKhz?.toLong()
    val interactionStrings = rememberPriorityInteractionStrings()
    val interactionNotice = when (resource) {
        PriorityResource.CPU_UFC -> PriorityInteractionAnalyzer.forCpuPriority(selectedKhz, ui, interactionStrings)
        PriorityResource.GPU -> PriorityInteractionAnalyzer.forGpuPriority(selectedKhz, ui, interactionStrings)
        else -> null
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().testTag("${resource.controlKey}-card"),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PerfSwitch(
                label = title,
                checked = lane.enabled,
                enabled = lane.supported || lane.enabled || !ui.module.active,
                loading = syncing,
                detail = detail,
                guideArticle = if (resource == PriorityResource.GPU) GuideTopics.GPU_PRIORITY else GuideTopics.CPU_PRIORITY,
                onChange = { onToggle(it, draftMax) },
            )
            PerfFrequencyControl(
                id = "${resource.controlKey}-max",
                label = freqLabel,
                value = draftMax,
                enabled = lane.supported || !ui.module.active,
                choices = lane.ceilingsKhz.map { perfMhz(it.toLong()) },
                pendingSync = syncing,
                keepBlank = false,
                stepChoices = true,
                validValue = { perfFrequencyArgument(it)?.toLongOrNull()?.let { v -> v > 0L } == true },
                onValue = { draftMax = it },
                onSettle = { settled ->
                    draftMax = settled
                    if (lane.enabled || !ui.module.active) onToggle(true, settled)
                },
            )
            PriorityStatusBadge(lane = lane, syncing = syncing)
            if (resource == PriorityResource.CPU_UFC && ui.isExynos2200Topology && lane.verifiedActive &&
                !syncing && "policy7" !in ui.pendingSyncControls) {
                val cpu7 = ui.clusters.firstOrNull { it.id == "policy7" && it.saved }?.requestedMaxKhz
                if (cpu7 != null && cpu7 > 0 && cpu7 < (lane.maxKhz ?: 0)) {
                    Text(
                        stringResource(R.string.priority_cpu_separate_max, perfMhz(cpu7)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            PriorityInteractionNoticeChip(
                notice = interactionNotice,
                testTagPrefix = "${resource.controlKey}-interaction",
            )
            InlineFeedback(feedback, onOpenSettings, onDismissFeedback)
        }
    }
}

@Composable
private fun rememberPriorityInteractionStrings(): PriorityInteractionStrings {
    val res = LocalContext.current.resources
    return remember(res) {
        PriorityInteractionStrings(
            cpuChip = { l, m, b -> res.getString(R.string.priority_interaction_cpu_chip, l, m, b) },
            cpuDetail = { s -> res.getString(R.string.priority_interaction_cpu_detail, s) },
            cpuDetailLittleHint = { v, h -> res.getString(R.string.priority_interaction_cpu_detail_little_hint, v, h) },
            hdrPriority = res.getString(R.string.priority_interaction_hdr_priority),
            hdrLittle = res.getString(R.string.priority_interaction_hdr_little),
            hdrMid = res.getString(R.string.priority_interaction_hdr_mid),
            hdrBig = res.getString(R.string.priority_interaction_hdr_big),
            littleChip = { l, c -> res.getString(R.string.priority_interaction_little_chip, l, c) },
            littleDetail = { c, l -> res.getString(R.string.priority_interaction_little_detail, c, l) },
            littleDetailHint = { v, h -> res.getString(R.string.priority_interaction_little_detail_hint, v, h) },
            hdrCpuPriority = res.getString(R.string.priority_interaction_hdr_cpu_priority),
            hdrLittleMax = res.getString(R.string.priority_interaction_hdr_little_max),
            hdrEffect = res.getString(R.string.priority_interaction_hdr_effect),
            statusActiveCap = res.getString(R.string.priority_interaction_status_active_cap),
            statusFullHeadroom = res.getString(R.string.priority_interaction_status_full_headroom),
            statusCapped = res.getString(R.string.priority_interaction_status_capped),
            gpuChip = { e -> res.getString(R.string.priority_interaction_gpu_chip, e) },
            gpuChipMax = { v -> res.getString(R.string.priority_interaction_gpu_chip_max, v) },
            gpuChipMin = { v -> res.getString(R.string.priority_interaction_gpu_chip_min, v) },
            gpuChipSiop = { v -> res.getString(R.string.priority_interaction_gpu_chip_siop, v) },
            gpuChipPmQos = { v -> res.getString(R.string.priority_interaction_gpu_chip_pmqos, v) },
            gpuDetail = res.getString(R.string.priority_interaction_gpu_detail),
            hdrSource = res.getString(R.string.priority_interaction_hdr_source),
            hdrClock = res.getString(R.string.priority_interaction_hdr_clock),
            srcGpuPriority = res.getString(R.string.priority_interaction_src_gpu_priority),
            srcGpuMax = res.getString(R.string.priority_interaction_src_gpu_max),
            srcGpuMin = res.getString(R.string.priority_interaction_src_gpu_min),
            srcGpuSiop = res.getString(R.string.priority_interaction_src_gpu_siop),
            srcGpuPmQos = res.getString(R.string.priority_interaction_src_gpu_pmqos),
            srcEffectiveMax = res.getString(R.string.priority_interaction_src_effective_max),
            effCapsClockMax = res.getString(R.string.priority_interaction_eff_caps_clock_max),
            effWorkerCeiling = res.getString(R.string.priority_interaction_eff_worker_ceiling),
            effLimitedByPriority = res.getString(R.string.priority_interaction_eff_limited_by_priority),
            effConfigured = res.getString(R.string.priority_interaction_eff_configured),
            effAbovePriority = res.getString(R.string.priority_interaction_eff_above_priority),
            effActiveThermalCap = res.getString(R.string.priority_interaction_eff_active_thermal_cap),
            effActiveFrameworkCap = res.getString(R.string.priority_interaction_eff_active_framework_cap),
            effHigherThanPriority = res.getString(R.string.priority_interaction_eff_higher_than_priority),
            effLowestActiveCap = res.getString(R.string.priority_interaction_eff_lowest_active_cap),
        )
    }
}

@Composable
private fun PriorityInteractionNoticeChip(
    notice: PriorityInteractionNotice?,
    testTagPrefix: String,
) {
    val colors = LocalExynosColors.current
    var expanded by rememberSaveable(testTagPrefix) { mutableStateOf(false) }

    AnimatedVisibility(visible = notice != null) {
        val activeNotice = notice ?: return@AnimatedVisibility
        val accent = if (activeNotice.isWarning) colors.warning else colors.accent
        Column(
            modifier = Modifier.fillMaxWidth().animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = accent.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
                modifier = Modifier
                    .testTag("$testTagPrefix-chip")
                    .clickable(role = Role.Button) { expanded = !expanded },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = accent,
                        modifier = Modifier.size(16.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                "!",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.surface,
                            )
                        }
                    }
                    Text(
                        activeNotice.chipText,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth().testTag("$testTagPrefix-table"),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            activeNotice.detailText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            activeNotice.headers.forEachIndexed { idx, header ->
                                Text(
                                    header,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(if (idx == 0) 1.35f else 1f),
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            activeNotice.rows.forEach { row ->
                                val rowBg = if (row.highlighted) {
                                    accent.copy(alpha = 0.18f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(rowBg, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 4.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    row.cols.forEachIndexed { idx, cell ->
                                        Text(
                                            cell,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = if (row.highlighted) FontWeight.Bold else FontWeight.Normal,
                                            color = when {
                                                row.highlighted -> MaterialTheme.colorScheme.onSurface
                                                row.warning && idx == 1 -> colors.warning
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(if (idx == 0) 1.35f else 1f),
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
private fun SamsungControlsSection(
    ui: ExynosPerfUiState,
    onLightProfileChange: (Boolean) -> Unit,
    onProcessingChange: (SamsungProcessingLevel) -> Unit,
    onProcessingSupportChange: (Boolean) -> Unit,
    onDismissFeedback: (String) -> Unit,
) {
    val samsung = ui.samsung
    if (!samsung.isSamsung) return
    val context = LocalContext.current
    val nativeIntent = remember {
        Intent("com.samsung.android.sm.ACTION_ENHANCED_PROCESSING")
            .setPackage("com.samsung.android.lool")
    }
    val canOpenNative = remember(context) { nativeIntent.resolveActivity(context.packageManager) != null }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val title = stringResource(R.string.samsung_perf_title)
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                GuideInfoButton(GuideTopics.SAMSUNG, title)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.samsung_profile_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = samsung.lightProfileEnabled == false,
                        onClick = { onLightProfileChange(false) },
                        label = { Text(stringResource(R.string.samsung_profile_standard)) },
                    )
                    FilterChip(
                        selected = samsung.lightProfileEnabled == true,
                        onClick = { onLightProfileChange(true) },
                        label = { Text(stringResource(R.string.samsung_profile_light)) },
                    )
                }
                InlineFeedback(ui.feedback["samsung-profile"], null) { onDismissFeedback("samsung-profile") }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.samsung_processing_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SamsungProcessingLevel.entries.forEach { level ->
                        val levelLabel = when (level) {
                            SamsungProcessingLevel.OPTIMIZED -> stringResource(R.string.samsung_processing_optimized)
                            SamsungProcessingLevel.HIGH -> stringResource(R.string.samsung_processing_high)
                            SamsungProcessingLevel.MAXIMUM -> stringResource(R.string.samsung_processing_maximum)
                        }
                        FilterChip(
                            selected = samsung.processingLevel == level,
                            onClick = { onProcessingChange(level) },
                            label = { Text(levelLabel) },
                        )
                    }
                }
                InlineFeedback(ui.feedback["samsung-processing"], null) { onDismissFeedback("samsung-processing") }
                SamsungCombo.hint(
                    samsung.lightProfileEnabled,
                    samsung.processingLevel,
                    works = samsung.processingWorks,
                    exynosModes = samsung.activeMode != null,
                )?.let { hint ->
                    val openGuide = LocalOpenGuide.current
                    val more = guideMoreLabel()
                    Text(
                        text = if (more == null) hint else "$hint $more",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (more == null) Modifier
                                else Modifier.clickable(role = Role.Button) { openGuide(GuideTopics.IF_SAMSUNG) },
                            )
                            .padding(vertical = 4.dp)
                            .testTag("samsung-combo-hint"),
                    )
                }
                if (!samsung.processingInFirmware) {
                    PerfSwitch(
                        label = stringResource(R.string.processing_support_title),
                        checked = samsung.processingSupportRequested,
                        enabled = ui.sdhms.hookActive || samsung.processingSupportRequested,
                        loading = "samsung-support" in ui.busyControls,
                        detail = stringResource(
                            when {
                                !ui.sdhms.hookActive && !samsung.processingSupportRequested ->
                                    R.string.processing_support_needs_hook
                                samsung.processingSupportRequested && !samsung.processingSupportApplied &&
                                    "samsung-support" !in ui.busyControls -> R.string.processing_support_not_applied
                                else -> R.string.processing_support_detail
                            },
                        ),
                        modifier = Modifier.testTag("samsung-support-switch"),
                        onChange = onProcessingSupportChange,
                    )
                    InlineFeedback(ui.feedback["samsung-support"], null) { onDismissFeedback("samsung-support") }
                }
                samsung.activeMode?.let { mode ->
                    Text(
                        stringResource(R.string.processing_active_now, SamsungCombo.modeLabel(mode)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("samsung-active-mode"),
                    )
                }
            }

            if (canOpenNative) {
                TextButton(
                    onClick = {
                        runCatching { context.startActivity(nativeIntent) }.onFailure {
                            Toast.makeText(
                                context,
                                R.string.samsung_device_care_failed,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Text(stringResource(R.string.samsung_open_device_care))
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SdhmsThermalSection(
    ui: ExynosPerfUiState,
    onToggleEnabled: (Boolean) -> Unit,
    onSetDelta: (Int) -> Unit,
    onToggleBrightness: (Boolean) -> Unit,
    onToggleModem: (Boolean) -> Unit,
    onToggleMultiWindow: (Boolean) -> Unit,
    onToggleCpuCaps: (Boolean) -> Unit,
    onToggleGpuCaps: (Boolean) -> Unit,
    onToggleCharging: (Boolean) -> Unit,
    onDismissFeedback: () -> Unit,
) {
    if (!ui.samsung.isSamsung) return
    val sdhms = ui.sdhms
    val colors = LocalExynosColors.current
    var draftDelta by remember(sdhms.thermalDeltaC) { mutableIntStateOf(sdhms.thermalDeltaC) }
    var dragging by remember { mutableStateOf(false) }
    val shownDelta = if (dragging) draftDelta else sdhms.thermalDeltaC
    val deltaText = when {
        shownDelta > 0 -> "+${shownDelta}°C"
        shownDelta == 0 -> stringResource(R.string.sdhms_delta_stock)
        else -> "${shownDelta}°C"
    }
    val statusLabel = when {
        sdhms.hookActive && sdhms.enabled && sdhms.modemReady -> sdhms.profileLabel?.let {
            stringResource(R.string.sdhms_status_active_profile, it)
        } ?: stringResource(R.string.sdhms_status_active)
        sdhms.hookActive && sdhms.enabled && sdhms.modemState.startsWith("pending:") ->
            stringResource(R.string.sdhms_status_active_modem_pending)
        sdhms.hookActive && sdhms.enabled ->
            stringResource(R.string.sdhms_status_active_modem_unavailable)
        sdhms.hookActive && !sdhms.modemReady ->
            stringResource(R.string.sdhms_status_loaded_modem_unavailable)
        sdhms.hookActive -> sdhms.profileLabel?.let {
            stringResource(R.string.sdhms_status_loaded_profile, it)
        } ?: stringResource(R.string.sdhms_status_loaded)
        sdhms.hookState.startsWith("stale:") -> stringResource(R.string.sdhms_status_restarting)
        sdhms.hookState.startsWith("pending:") -> stringResource(R.string.sdhms_status_initializing)
        sdhms.hookState.startsWith("unavailable:") -> stringResource(R.string.sdhms_status_unavailable)
        else -> stringResource(R.string.sdhms_status_inactive)
    }
    val statusBg = when {
        sdhms.hookActive && sdhms.enabled && sdhms.modemReady -> colors.success.copy(alpha = 0.14f)
        sdhms.hookActive && sdhms.enabled -> colors.warningContainer
        sdhms.hookActive -> MaterialTheme.colorScheme.surfaceContainerHigh
        sdhms.hookState.startsWith("pending:") || sdhms.hookState.startsWith("stale:") || sdhms.hookState.startsWith("unavailable:") ->
            colors.warningContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val statusFg = when {
        sdhms.hookActive && sdhms.enabled && sdhms.modemReady -> colors.success
        sdhms.hookActive && sdhms.enabled -> colors.warning
        sdhms.hookState.startsWith("pending:") || sdhms.hookState.startsWith("stale:") || sdhms.hookState.startsWith("unavailable:") ->
            colors.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val feedback = ui.feedback["sdhms-enabled"]
        ?: ui.feedback["sdhms-delta"]
        ?: ui.feedback["sdhms-brightness"]
        ?: ui.feedback["sdhms-modem"]
        ?: ui.feedback["sdhms-multiwindow"]
        ?: ui.feedback["sdhms-cpu-caps"]
        ?: ui.feedback["sdhms-gpu-caps"]
        ?: ui.feedback["sdhms-charging"]

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().testTag("sdhms-thermal-card"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.sdhms_title), style = MaterialTheme.typography.titleSmall)
                        Surface(shape = RoundedCornerShape(999.dp), color = statusBg, modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = statusFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        GuideInfoButton(GuideTopics.DEVICE_HEALTH, stringResource(R.string.sdhms_title))
                    }
                    Text(
                        stringResource(R.string.sdhms_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if ("sdhms-enabled" in ui.busyControls) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                    Switch(
                        checked = sdhms.enabled,
                        onCheckedChange = onToggleEnabled,
                        modifier = Modifier.testTag("sdhms-master-switch"),
                    )
                }
            }

            if (sdhms.enabled && !sdhms.hookActive) {
                val inactiveText = if (sdhms.hookState.startsWith("unavailable:") || sdhms.hookState.startsWith("stale:")) {
                    stringResource(R.string.sdhms_core_unavailable_hint, sdhms.hookState)
                } else {
                    stringResource(R.string.sdhms_inactive_hint)
                }
                Text(
                    inactiveText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (sdhms.enabled) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            stringResource(R.string.sdhms_heat_threshold_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (shownDelta != 0 && sdhms.enabled && sdhms.hookActive) {
                                TextButton(
                                    onClick = {
                                        draftDelta = 0
                                        onSetDelta(0)
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    modifier = Modifier.heightIn(min = 26.dp).testTag("sdhms-delta-reset"),
                                ) {
                                    Text(stringResource(R.string.action_reset), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (sdhms.enabled && sdhms.hookActive) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                contentColor = if (sdhms.enabled && sdhms.hookActive) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.testTag("sdhms-delta-value"),
                            ) {
                                Text(
                                    deltaText,
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                    Slider(
                        value = shownDelta.toFloat(),
                        onValueChange = {
                            dragging = true
                            draftDelta = it.roundToInt().coerceIn(-5, 6)
                        },
                        onValueChangeFinished = {
                            val settled = draftDelta
                            dragging = false
                            onSetDelta(settled)
                        },
                        valueRange = -5f..6f,
                        steps = 10,
                        enabled = sdhms.enabled && sdhms.hookActive,
                        modifier = Modifier.fillMaxWidth().testTag("sdhms-delta-slider"),
                    )
                    if (sdhms.enabled && sdhms.hookActive) {
                        val savedFmt = if (sdhms.savedDeltaC > 0) "+${sdhms.savedDeltaC}°C" else "${sdhms.savedDeltaC}°C"
                        val liveVal = sdhms.liveDeltaC
                        val deltaNote = when {
                            liveVal == null -> stringResource(R.string.sdhms_delta_live_unavailable, savedFmt)
                            liveVal != sdhms.savedDeltaC -> {
                                val liveFmt = if (liveVal > 0) "+${liveVal}°C" else "${liveVal}°C"
                                stringResource(R.string.sdhms_delta_live_saved_diff, liveFmt, savedFmt)
                            }
                            else -> null
                        }
                        if (deltaNote != null) {
                            Text(
                                deltaNote,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.warning,
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

                PerfSwitch(
                    label = stringResource(R.string.sdhms_brightness_title),
                    checked = sdhms.releaseBrightness,
                    enabled = sdhms.enabled,
                    loading = "sdhms-brightness" in ui.busyControls,
                    modifier = Modifier.testTag("sdhms-brightness-switch"),
                    onChange = onToggleBrightness,
                )
                PerfSwitch(
                    label = stringResource(R.string.sdhms_modem_title),
                    checked = sdhms.releaseModem,
                    enabled = sdhms.enabled,
                    loading = "sdhms-modem" in ui.busyControls,
                    detail = when {
                        sdhms.hookActive && !sdhms.modemReady && sdhms.modemState.startsWith("pending:") ->
                            stringResource(R.string.sdhms_modem_detail_pending)
                        sdhms.hookActive && !sdhms.modemReady ->
                            stringResource(R.string.sdhms_modem_detail_unavailable, sdhms.modemState)
                        else -> null
                    },
                    modifier = Modifier.testTag("sdhms-modem-switch"),
                    onChange = onToggleModem,
                )
                PerfSwitch(
                    label = stringResource(R.string.sdhms_multiwindow_title),
                    checked = sdhms.keepMultiWindow,
                    enabled = sdhms.enabled,
                    loading = "sdhms-multiwindow" in ui.busyControls,
                    modifier = Modifier.testTag("sdhms-multiwindow-switch"),
                    onChange = onToggleMultiWindow,
                )
                PerfSwitch(
                    label = stringResource(R.string.sdhms_cpu_cap_title),
                    checked = sdhms.releaseCpuCaps,
                    enabled = sdhms.enabled,
                    loading = "sdhms-cpu-caps" in ui.busyControls,
                    modifier = Modifier.testTag("sdhms-cpu-cap-switch"),
                    onChange = onToggleCpuCaps,
                )
                PerfSwitch(
                    label = stringResource(R.string.sdhms_gpu_cap_title),
                    checked = sdhms.releaseGpuCaps,
                    enabled = sdhms.enabled,
                    loading = "sdhms-gpu-caps" in ui.busyControls,
                    modifier = Modifier.testTag("sdhms-gpu-cap-switch"),
                    onChange = onToggleGpuCaps,
                )
                PerfSwitch(
                    label = stringResource(R.string.sdhms_charging_title),
                    checked = sdhms.releaseChargingCaps,
                    enabled = sdhms.enabled,
                    loading = "sdhms-charging" in ui.busyControls,
                    detail = stringResource(R.string.sdhms_charging_detail, ui.thermalBypass.chargingGuardBatMaxC),
                    modifier = Modifier.testTag("sdhms-charging-switch"),
                    onChange = onToggleCharging,
                )
            }

            InlineFeedback(feedback, null, onDismissFeedback)
        }
    }
}

@Composable
private fun BypassWarningDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.thermal_bypass_warning_title)) },
        text = {
            Text(
                stringResource(R.string.thermal_bypass_warning_body),
                style = MaterialTheme.typography.bodySmall,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("thermal-bypass-warning-confirm"),
            ) {
                Text(stringResource(R.string.thermal_bypass_warning_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun LowLevelThermalBypassSection(
    ui: ExynosPerfUiState,
    onAcknowledgeWarning: () -> Unit,
    onToggleMaster: (Boolean) -> Unit,
    onUpdateConfig: ((ThermalBypassState) -> ThermalBypassState) -> Unit,
    onRestore: () -> Unit,
    onDismissFeedback: () -> Unit,
) {
    val tb = ui.thermalBypass
    if (!tb.supported) return
    val colors = LocalExynosColors.current
    val busy = "thermal-bypass" in ui.busyControls
    val editingLimits = "thermal-limits" in ui.busyControls
    val limitsEnabled = !busy || editingLimits
    var showWarningDialog by remember { mutableStateOf(false) }

    if (showWarningDialog) {
        BypassWarningDialog(
            onDismiss = { showWarningDialog = false },
            onConfirm = {
                showWarningDialog = false
                onAcknowledgeWarning()
                onToggleMaster(true)
            },
        )
    }

    val unexpectedTrip = tb.lastTripMessage?.takeUnless(ThermalLoss::isIntentionalStop)
    val statusLabel = when {
        busy -> stringResource(R.string.thermal_bypass_status_applying)
        tb.pauseToken != null -> stringResource(R.string.thermal_paused)
        ThermalLoss.isWatchdogTrip(unexpectedTrip) -> stringResource(R.string.thermal_bypass_status_tripped)
        unexpectedTrip != null -> stringResource(R.string.monitor_loss_title)
        tb.active && tb.watchdogEnabled && tb.watchdogAlive && tb.supportsHeatWarnings &&
            tb.watchdogBatMaxC == 0 && tb.watchdogSocMaxC == 0 ->
            stringResource(R.string.thermal_bypass_status_warn_only, tb.activeLayersCount)
        tb.active && tb.watchdogEnabled && tb.watchdogAlive ->
            stringResource(R.string.thermal_bypass_status_active_guarded, tb.activeLayersCount)
        tb.active -> stringResource(R.string.thermal_bypass_status_active_unguarded, tb.activeLayersCount)
        tb.disabledZoneNames.isNotEmpty() ->
            stringResource(R.string.thermal_bypass_status_external, tb.disabledZoneNames.size)
        else -> stringResource(R.string.thermal_bypass_status_stock)
    }
    val statusBg = when {
        unexpectedTrip != null -> colors.danger.copy(alpha = 0.14f)
        tb.active && tb.watchdogEnabled && tb.watchdogAlive -> colors.warningContainer
        tb.active || tb.disabledZoneNames.isNotEmpty() -> colors.danger.copy(alpha = 0.14f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val statusFg = when {
        unexpectedTrip != null -> colors.danger
        tb.active && tb.watchdogEnabled && tb.watchdogAlive -> colors.warning
        tb.active || tb.disabledZoneNames.isNotEmpty() -> colors.danger
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().testTag("thermal-bypass-card"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.thermal_bypass_title), style = MaterialTheme.typography.titleSmall)
                        Surface(shape = RoundedCornerShape(999.dp), color = statusBg, modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = statusFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                        GuideInfoButton(GuideTopics.BYPASS, stringResource(R.string.thermal_bypass_title))
                    }
                    Text(
                        stringResource(R.string.thermal_bypass_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                    Switch(
                        checked = tb.active,
                        enabled = !busy || editingLimits,
                        onCheckedChange = { want ->
                            if (want && !tb.acknowledgedWarning) {
                                showWarningDialog = true
                            } else {
                                onToggleMaster(want)
                            }
                        },
                        modifier = Modifier.testTag("thermal-bypass-master-switch"),
                    )
                }
            }

            if (tb.staleStateDetected || tb.orphanedDisabledZoneNames.isNotEmpty() || tb.stuckCdevs.isNotEmpty()) {
                val res = LocalContext.current.resources
                val reasons = buildList {
                    if (tb.orphanedDisabledZoneNames.isNotEmpty()) {
                        add(res.getString(R.string.thermal_bypass_stale_orphaned_zones, tb.orphanedDisabledZoneNames.joinToString(", ")))
                    }
                    if (tb.lrpTestValue != 0 && !tb.watchdogAlive) {
                        add(res.getString(R.string.thermal_bypass_stale_lrp_test, tb.lrpTestValue))
                    }
                    if (tb.active && tb.watchdogEnabled && !tb.watchdogAlive) {
                        add(res.getString(R.string.thermal_bypass_stale_watchdog_offline))
                    }
                    if (tb.stuckCdevs.isNotEmpty()) {
                        add(res.getString(R.string.thermal_bypass_stale_stuck_cdevs, tb.stuckCdevs.joinToString(", ")))
                    }
                }.ifEmpty { listOf(res.getString(R.string.thermal_bypass_stale_generic)) }.joinToString(" · ")
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.danger.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth().testTag("thermal-bypass-stale-banner"),
                ) {
                    Text(
                        stringResource(R.string.thermal_bypass_stale_banner, reasons),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }

            unexpectedTrip?.let { trip ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.danger.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth().testTag("thermal-bypass-trip-banner"),
                ) {
                    Text(
                        ThermalLoss(0, trip).explanation ?: trip,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.danger,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            if (tb.hasCpuLayer) {
                PerfSwitch(
                    label = stringResource(R.string.thermal_bypass_cpu_tmu_title),
                    checked = tb.cpuTmuBypass,
                    enabled = !busy,
                    modifier = Modifier.testTag("thermal-bypass-cpu-tmu-switch"),
                    onChange = { v -> onUpdateConfig { it.copy(cpuTmuBypass = v) } },
                )
            }
            if (tb.hasGpuLayer) {
                PerfSwitch(
                    label = stringResource(R.string.thermal_bypass_gpu_tmu_title),
                    checked = tb.gpuTmuBypass,
                    enabled = !busy,
                    modifier = Modifier.testTag("thermal-bypass-gpu-tmu-switch"),
                    onChange = { v -> onUpdateConfig { it.copy(gpuTmuBypass = v) } },
                )
            }
            if (tb.hasAuxLayer) {
                PerfSwitch(
                    label = stringResource(R.string.thermal_bypass_aux_tmu_title),
                    detail = stringResource(
                        when {
                            tb.supportsCameraCpu -> R.string.thermal_bypass_camera_cpu_detail
                            ui.gpu?.kind == "kgsl" -> R.string.thermal_bypass_nsp_detail
                            else -> R.string.thermal_bypass_aux_tmu_detail
                        },
                    ),
                    checked = tb.auxTmuBypass,
                    enabled = !busy,
                    modifier = Modifier.testTag("thermal-bypass-aux-tmu-switch"),
                    onChange = { v -> onUpdateConfig { it.copy(auxTmuBypass = v) } },
                )
            }
            if (tb.hasDirectLimits) {
                PerfSwitch(
                    label = stringResource(R.string.thermal_bypass_direct_limits_title),
                    detail = stringResource(R.string.thermal_bypass_direct_limits_detail),
                    checked = tb.directLimitRelease,
                    enabled = !busy,
                    modifier = Modifier.testTag("thermal-bypass-direct-limits-switch"),
                    onChange = { v -> onUpdateConfig { it.copy(directLimitRelease = v) } },
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            PerfSwitch(
                label = stringResource(R.string.thermal_bypass_watchdog_title),
                checked = tb.watchdogEnabled,
                enabled = !busy,
                detail = stringResource(
                    when {
                        !tb.watchdogEnabled -> R.string.thermal_bypass_watchdog_detail
                        tb.supportsHeatWarnings && tb.watchdogSocMaxC == 0 && tb.watchdogBatMaxC == 0 ->
                            R.string.thermal_watchdog_alerts_only
                        else -> R.string.thermal_bypass_watchdog_detail_alive
                    },
                ),
                modifier = Modifier.testTag("thermal-bypass-watchdog-switch"),
                onChange = { v -> onUpdateConfig { it.copy(watchdogEnabled = v) } },
            )

            if (tb.watchdogEnabled) {
                if (tb.watchdogBatMaxC == 0 || tb.watchdogSocMaxC == 0) {
                    Text(stringResource(if (tb.supportsHeatWarnings) R.string.thermal_off_detail else R.string.thermal_old_module),
                        style = MaterialTheme.typography.bodySmall)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.thermal_bypass_bat_limit_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ThermalBypassController.BATTERY_LIMIT_OPTIONS_C.forEach { limitC ->
                            val label = if (limitC == 0) {
                                stringResource(R.string.thermal_bypass_limit_off)
                            } else {
                                stringResource(R.string.temp_celsius_int, limitC)
                            }
                            FilterChip(
                                selected = tb.watchdogBatMaxC == limitC,
                                enabled = limitsEnabled,
                                modifier = Modifier.testTag("battery-limit-$limitC"),
                                onClick = { onUpdateConfig { it.copy(watchdogBatMaxC = limitC) } },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.thermal_bypass_soc_limit_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ThermalBypassController.SOC_LIMIT_OPTIONS_C.forEach { limitC ->
                            val label = if (limitC == 0) {
                                stringResource(R.string.thermal_bypass_limit_off)
                            } else {
                                stringResource(R.string.temp_celsius_int, limitC)
                            }
                            FilterChip(
                                selected = tb.watchdogSocMaxC == limitC,
                                enabled = limitsEnabled,
                                modifier = Modifier.testTag("soc-limit-$limitC"),
                                onClick = { onUpdateConfig { it.copy(watchdogSocMaxC = limitC) } },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                if (tb.hasChargingGuard) PerfSwitch(
                    label = stringResource(R.string.thermal_bypass_charging_guard_title),
                    checked = tb.chargingLrpGuard,
                    enabled = !busy && tb.watchdogEnabled,
                    detail = if (tb.chargingLrpGuard) {
                        stringResource(R.string.thermal_bypass_charging_guard_active, tb.chargingGuardBatMaxC)
                    } else stringResource(R.string.thermal_bypass_charging_guard_detail),
                    modifier = Modifier.testTag("thermal-bypass-charging-guard-switch"),
                    onChange = { v -> onUpdateConfig { it.copy(chargingLrpGuard = v) } },
                )
                if (tb.hasChargingGuard && tb.chargingLrpGuard) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            stringResource(R.string.thermal_bypass_charge_bat_limit_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            ThermalBypassController.CHARGE_BAT_MAX_OPTIONS_C.forEach { limitC ->
                                FilterChip(
                                    selected = tb.chargingGuardBatMaxC == limitC,
                                    enabled = limitsEnabled,
                                    modifier = Modifier.testTag("charging-limit-$limitC"),
                                    onClick = { onUpdateConfig { it.copy(chargingGuardBatMaxC = limitC) } },
                                    label = { Text(stringResource(R.string.temp_celsius_int, limitC)) },
                                )
                            }
                        }
                    }
                }
            }

            if (tb.pauseToken != null || tb.active || tb.disabledZoneNames.isNotEmpty() || tb.staleStateDetected || tb.lrpTestValue != 0) {
                OutlinedButton(
                    onClick = onRestore,
                    enabled = !busy || editingLimits,
                    modifier = Modifier.fillMaxWidth().testTag("thermal-bypass-restore-button"),
                ) {
                    Text(stringResource(if (tb.pauseToken != null) R.string.thermal_stop_action else R.string.thermal_bypass_restore_action))
                }
            }

            InlineFeedback(ui.feedback["thermal-bypass"], null, onDismissFeedback)
        }
    }
}

@Composable
private fun PowerDiagnosticsBlock(power: PowerTelemetrySnapshot) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(R.string.diagnostics_power_probe, power.mode, power.elapsedUs / 1000.0),
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        val rails = power.rails
        if (rails != null && rails.hasAnyRail) {
            val res = LocalContext.current.resources
            val items = buildList {
                rails.littleUw?.let { add(res.getString(R.string.diagnostics_pmic_little, formatCompactWatts(it))) }
                rails.midPrimeUw?.let { add(res.getString(R.string.diagnostics_pmic_mid_prime, formatCompactWatts(it))) }
                rails.gpuUw?.let { add(res.getString(R.string.diagnostics_pmic_gpu, formatCompactWatts(it))) }
                rails.memUw?.let { add(res.getString(R.string.diagnostics_pmic_mem, formatCompactWatts(it))) }
                rails.mifSramUw?.let { add(res.getString(R.string.diagnostics_pmic_mif, formatCompactWatts(it))) }
                rails.socUw?.let { add(res.getString(R.string.diagnostics_pmic_soc, formatCompactWatts(it))) }
            }
            if (items.isNotEmpty()) {
                Text(
                    stringResource(R.string.diagnostics_pmic_rails, items.joinToString(" · ")),
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                )
            }
        }
    }
}

@Composable
private fun ChargingTelemetryStrip(chg: BatteryChargingTelemetry) {
    val colors = LocalExynosColors.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().testTag("charging-telemetry-strip"),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.charging_telemetry_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val statusChip = if (chg.online) {
                    chg.chargeType ?: stringResource(R.string.charging_status_charging)
                } else {
                    stringResource(R.string.charging_status_unplugged)
                }
                Text(
                    statusChip,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (chg.online) colors.success else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val res = LocalContext.current.resources
            val metrics = buildList {
                chg.currentNowMa?.let { add(res.getString(R.string.charging_metric_battery_ma, it)) }
                chg.iclMa?.let {
                    add(
                        chg.inputLimitOwner?.let { owner ->
                            res.getString(R.string.charging_metric_input_limit_ma_owner, it, owner)
                        } ?: res.getString(R.string.charging_metric_input_limit_ma, it),
                    )
                }
                chg.fccMa?.let {
                    add(
                        chg.chargeLimitOwner?.let { owner ->
                            res.getString(R.string.charging_metric_charge_limit_ma_owner, it, owner)
                        } ?: res.getString(R.string.charging_metric_charge_limit_ma, it),
                    )
                }
                chg.siopLevel?.let { add(res.getString(R.string.charging_metric_siop, it)) }
                chg.batteryTempC?.let { add(res.getString(R.string.charging_metric_bat_temp, it)) }
                chg.lrpTempC?.let { add(res.getString(R.string.charging_metric_lrp_temp, it)) }
                if (chg.lrpTest != 0) add(res.getString(R.string.charging_metric_lrp_test, chg.lrpTest))
            }
            if (metrics.isNotEmpty()) {
                Text(
                    metrics.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (chg.activeVoters.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    chg.activeVoters.forEach { voter ->
                        val isLrp = voter == "VOTER_LRP_TEMP"
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (isLrp) colors.warningContainer else MaterialTheme.colorScheme.surfaceContainer,
                        ) {
                            Text(
                                voter,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isLrp) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HyperCleanerTopButton(
    staleCount: Int,
    scanning: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalExynosColors.current
    val hasStale = staleCount > 0
    val pulseTransition = rememberInfiniteTransition(label = "hyper-dot-pulse")
    val dotAlpha by pulseTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "hyper-dot-alpha",
    )
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(40.dp).testTag("hyper-cleaner-button"),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (hasStale) {
                Box(
                    Modifier
                        .size(34.dp)
                        .background(colors.warningContainer, CircleShape),
                )
            }
            Icon(
                Icons.Outlined.CleaningServices,
                contentDescription = if (hasStale) {
                    stringResource(R.string.cd_hyper_stale_locks, staleCount)
                } else {
                    stringResource(R.string.cd_hyper_scan)
                },
                tint = when {
                    hasStale -> colors.warning
                    scanning -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(20.dp),
            )
            if (hasStale) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 2.dp, y = (-2).dp)
                        .size(8.dp)
                        .alpha(dotAlpha)
                        .background(colors.warning, CircleShape)
                        .testTag("hyper-stale-dot"),
                )
            }
        }
    }
}

@Composable
private fun HyperOrphanPopup(
    samsung: SamsungControlsState,
    onScan: () -> Unit,
    onRelease: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalExynosColors.current
    val orphans = samsung.hyperOrphans
    val busy = samsung.hyperScanning || samsung.hyperReleasing
    val hyperPaneTitle = stringResource(R.string.hyper_popup_pane_title)
    var panelBounds by remember { mutableStateOf<Rect?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(onDismiss, panelBounds) {
                    detectTapGestures { if (panelBounds?.contains(it) == false) onDismiss() }
                }
                .padding(horizontal = 16.dp, vertical = 28.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 8.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .onGloballyPositioned { panelBounds = it.boundsInParent() }
                    .semantics { paneTitle = hyperPaneTitle }
                    .testTag("hyper-orphan-popup"),
            ) {
                Column(
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Outlined.CleaningServices,
                            contentDescription = null,
                            tint = if (orphans.isNotEmpty()) colors.warning else colors.success,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            stringResource(R.string.hyper_popup_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        val statusLabel = when {
                            samsung.hyperReleasing -> stringResource(R.string.hyper_status_cleaning)
                            samsung.hyperScanning -> stringResource(R.string.hyper_status_scanning)
                            orphans.isNotEmpty() -> stringResource(R.string.hyper_status_stale_count, orphans.size)
                            else -> stringResource(R.string.hyper_status_clean)
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (orphans.isNotEmpty()) colors.warningContainer else colors.success.copy(alpha = 0.14f),
                        ) {
                            Text(
                                statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (orphans.isNotEmpty()) colors.warning else colors.success,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        IconButton(
                            onClick = onScan,
                            enabled = !busy,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.cd_hyper_rescan), modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_close), modifier = Modifier.size(18.dp))
                        }
                    }

                    if (busy) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(3.dp),
                        )
                    }

                    if (orphans.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            orphans.forEach { req ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = colors.warningContainer,
                                        ) {
                                            Text(
                                                stringResource(R.string.hyper_pid_label, req.pid),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium,
                                                color = colors.warning,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                        Text(
                                            req.summaryLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (req.isSoftHint) {
                                            Text(
                                                stringResource(R.string.hyper_hint_tag),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                stringResource(R.string.hyper_summary_counts, samsung.hyperTotalActive, orphans.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(
                                onClick = onRelease,
                                enabled = !busy,
                                modifier = Modifier.testTag("hyper-release-button"),
                            ) {
                                Text(
                                    if (samsung.hyperReleasing) {
                                        stringResource(R.string.hyper_releasing)
                                    } else {
                                        stringResource(R.string.hyper_release_action, orphans.size)
                                    },
                                )
                            }
                        }
                    } else if (!samsung.hyperScanning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 4.dp),
                        ) {
                            Icon(
                                Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = colors.success,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                samsung.hyperLastSummary ?: stringResource(R.string.hyper_clean_fallback, samsung.hyperTotalActive),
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
internal fun DisplayRefreshSection(
    ui: ExynosPerfUiState,
    onSelectMode: (Int?) -> Unit,
    onSelectPower: (String) -> Unit,
    onRefreshModes: () -> Unit,
    onDismissFeedback: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val disp = ui.display
    val nativeDisplay = ui.sample?.power?.display
    val panel = if (nativeDisplay?.panelActive == false) null else (ui.sample?.panelRateHz ?: disp.panelRateHz)
    val framework = disp.activeRateHz?.roundToInt()
    val activeSummary = when {
        panel != null && framework != null && panel != framework ->
            stringResource(R.string.display_panel_and_framework, panel, framework)
        panel != null -> stringResource(R.string.display_panel_rate, panel)
        framework != null -> stringResource(R.string.display_framework_rate, framework)
        else -> stringResource(R.string.display_reading)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().testTag("display-refresh-card"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val title = stringResource(R.string.display_title)
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    GuideInfoButton(GuideTopics.DISPLAY, title)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if ("display" in ui.busyControls || "display-power" in ui.busyControls) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    }
                    Text(activeSummary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = disp.capHash != null && disp.selected == "system",
                    onClick = { onSelectMode(null) },
                    label = { Text(stringResource(R.string.display_system)) },
                )
                disp.availableModes.forEach { mode ->
                    FilterChip(
                        selected = disp.selected == mode.id.toString(),
                        onClick = { onSelectMode(mode.id) },
                        label = { Text(stringResource(R.string.display_hz_value, mode.rateHz.roundToInt())) },
                    )
                }
            }
            if (!ui.module.active) {
                Text(stringResource(R.string.display_needs_module), style = MaterialTheme.typography.bodySmall)
            } else if (ui.readingDisplay && disp.capHash == null) {
                Text(stringResource(R.string.display_checking), style = MaterialTheme.typography.bodySmall)
            } else if (disp.availableModes.isEmpty() || disp.capHash == null) {
                TextButton(onClick = onRefreshModes) { Text(stringResource(R.string.display_retry_modes)) }
            }
            if (disp.powerSupported || (ui.module.active && ui.readingDisplay && disp.savedPowerChoice)) {
                Text(
                    stringResource(R.string.display_power_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        "system" to stringResource(R.string.display_system),
                        "allow" to stringResource(R.string.display_power_allow_120),
                        "limit" to stringResource(R.string.display_power_limit_60),
                    ).forEach { (id, label) ->
                        FilterChip(
                            selected = disp.powerSelected == id,
                            onClick = { onSelectPower(id) },
                            label = { Text(label) },
                        )
                    }
                }
            }
            InlineFeedback(ui.feedback["display"] ?: ui.feedback["display-power"], onOpenSettings, onDismissFeedback)
        }
    }
}

@Composable
private fun DiagnosticsSection(ui: ExynosPerfUiState) {
    val sample = ui.sample
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val cores = remember(ui.clusters) {
            ui.clusters.flatMap { cluster ->
                cluster.cores.split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }.map { it to cluster }
            }.sortedBy { it.first }
        }
        if (cores.isNotEmpty()) {
            PerfGrid(cores, maxColumns = 4) { (core, cluster) ->
                val offline = sample?.coreOnline?.get(core) == false
                val load = if (offline) null else sample?.coreUsage?.get(core)
                val curKhz = sample?.clusterCurrentKhz?.get(cluster.id) ?: cluster.currentKhz
                Surface(
                    modifier = Modifier.fillMaxHeight(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Outlined.Memory, null, Modifier.size(13.dp))
                            Text(stringResource(R.string.diagnostics_core_label, core), style = MaterialTheme.typography.labelSmall)
                        }
                        Text(
                            if (offline) {
                                stringResource(R.string.diagnostics_core_offline)
                            } else {
                                stringResource(R.string.freq_mhz_value, perfMhz(curKhz))
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        UsageBar(load)
                        Text(if (offline) "—" else percent(load), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.diagnostics_env_title), style = MaterialTheme.typography.titleSmall)
                val moduleLabel = when {
                    ui.module.active && ui.module.pendingReboot -> stringResource(R.string.settings_module_badge_update)
                    ui.module.active -> ui.module.version ?: stringResource(R.string.diagnostics_module_active)
                    ui.module.pendingReboot -> stringResource(R.string.diagnostics_module_staged)
                    else -> stringResource(R.string.diagnostics_module_absent)
                }
                Text(
                    stringResource(R.string.diagnostics_env_line, ui.deviceLabel, ui.socLabel, moduleLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (ui.samsung.hyperBinderCode != null) {
                    Text(
                        stringResource(R.string.diagnostics_hyper_tx, ui.samsung.hyperBinderCode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (ui.samsung.isSamsung) {
                    val s = ui.sdhms
                    val pidPart = s.hookPid?.let { stringResource(R.string.diagnostics_sdhms_pid, it) }
                        ?: s.liveProcessPid?.let { stringResource(R.string.diagnostics_sdhms_live_pid, it) }
                        ?: ""
                    val hookText = "${s.hookState}${s.profileLabel?.let { " ($it$pidPart)" } ?: pidPart}"
                    val deltaPart = s.liveDeltaC?.let { if (it > 0) "+${it}°C" else "${it}°C" }
                        ?: stringResource(R.string.diagnostics_sdhms_unavailable)
                    val savedPart = if (s.savedDeltaC > 0) "+${s.savedDeltaC}°C" else "${s.savedDeltaC}°C"
                    val cpPart = s.cpStateSummary?.let { " · $it" }.orEmpty()
                    Text(
                        stringResource(R.string.diagnostics_sdhms_line, hookText, s.modemState, deltaPart, savedPart, cpPart),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ShareAppLogButton()
                val tb = ui.thermalBypass
                if (tb.disabledZoneNames.isNotEmpty()) {
                    Text(
                        stringResource(R.string.thermal_bypass_disabled_zones, tb.disabledZoneNames.joinToString(", ")),
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalExynosColors.current.warning,
                    )
                }

                ui.thermal?.let { observed ->
                    val levels = stringArrayResource(R.array.android_thermal_levels)
                    val labels = listOfNotNull(
                        observed.halSkinSeverity?.let { levels.getOrNull(it) }?.let { stringResource(R.string.android_skin_severity, it) },
                        observed.samsungInstallDelayMs?.let { ms -> stringResource(R.string.samsung_install_standby, ms) },
                    )
                    if (labels.isNotEmpty()) Text(labels.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
                ui.sdhms.featureLimits?.let { limits ->
                    Text(
                        stringResource(R.string.sdhms_feature_limits, limits.joinToString(", ").ifEmpty { stringResource(R.string.sdhms_no_feature_limits) }),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                ui.sample?.power?.let { pwr ->
                    PowerDiagnosticsBlock(pwr)
                }
                ui.sample?.chargingTelemetry?.let { chg ->
                    ChargingTelemetryStrip(chg = chg)
                }

                ui.recentLog.reversed().forEach { entry ->
                    Text(entry, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun ShareAppLogButton() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    TextButton(onClick = {
        scope.launch {
            val log = AppLog.read(context)
            if (log.isEmpty()) {
                android.widget.Toast.makeText(context, R.string.app_log_empty, android.widget.Toast.LENGTH_SHORT).show()
            } else {
                val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, log)
                context.startActivity(Intent.createChooser(share, context.getString(R.string.app_log_share)))
            }
        }
    }) { Text(stringResource(R.string.app_log_share)) }
}

@Composable
private fun InlineFeedback(
    feedback: ControlFeedback?,
    onOpenSettings: (() -> Unit)?,
    onDismiss: (() -> Unit)? = null,
) {
    if (feedback == null) return
    val colors = LocalExynosColors.current
    val tint = when {
        feedback.requiresModule -> colors.warning
        feedback.isError -> colors.danger
        else -> colors.success
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                feedback.message,
                style = MaterialTheme.typography.bodySmall,
                color = tint,
                modifier = Modifier.weight(1f),
            )
            if (onDismiss != null && !feedback.requiresModule) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(22.dp),
                ) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.cd_dismiss_message),
                        tint = tint.copy(alpha = 0.75f),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        if (feedback.requiresModule && onOpenSettings != null) {
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.action_open_settings_module)) }
        }
    }
}

@Composable
private fun LoadPanel(title: String, usage: Double?, clock: String, temperature: String, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(percent(usage), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            UsageBar(usage)
            Text(
                stringResource(R.string.overview_clock_temperature, clock, temperature),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun UsageBar(usage: Double?) {
    val fraction = usage?.takeIf { it.isFinite() && it in 0.0..100.0 }?.div(100.0)?.toFloat()
    if (fraction == null) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(4.dp)))
    } else {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth().height(4.dp),
            color = lerp(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.error, fraction * fraction),
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            drawStopIndicator = {},
        )
    }
}

@Composable
internal fun PerfSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    detail: String? = null,
    loading: Boolean = false,
    /** Guide article opened by the info icon after the label. */
    guideArticle: String? = null,
    onChange: (Boolean) -> Unit,
) {
    val view = LocalView.current
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = MaterialTheme.typography.titleSmall
    val trailingReserve = (if (loading) 88.dp else 64.dp) + (if (GUIDE_INCLUDED && guideArticle != null) 32.dp else 0.dp)
    val labelContent: @Composable () -> Unit = {
        if (!GUIDE_INCLUDED || guideArticle == null) {
            Text(label, style = labelStyle)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = labelStyle, modifier = Modifier.weight(1f, fill = false))
                GuideInfoButton(guideArticle, label)
            }
        }
    }
    BoxWithConstraints(
        modifier.fillMaxWidth().heightIn(min = 44.dp).toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { view.playSoundEffect(android.view.SoundEffectConstants.CLICK); onChange(it) },
        ),
    ) {
        val labelWidth = with(density) { (maxWidth - trailingReserve).coerceAtLeast(1.dp).roundToPx() }
        val measured = textMeasurer.measure(label, style = labelStyle, constraints = Constraints(maxWidth = labelWidth))
        if (measured.lineCount > 2 || measured.hasVisualOverflow) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                labelContent()
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(detail.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp).testTag("switch-loading"),
                            strokeWidth = 2.dp,
                        )
                    }
                    Switch(checked, onCheckedChange = null, enabled = enabled)
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    labelContent()
                    detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp).testTag("switch-loading"),
                        strokeWidth = 2.dp,
                    )
                }
                Switch(checked, onCheckedChange = null, enabled = enabled)
            }
        }
    }
}

@Composable
private fun <T> PerfGrid(items: List<T>, maxColumns: Int, item: @Composable (T) -> Unit) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val minWidth: Dp = with(density) { measurer.measure("9999 MHz", MaterialTheme.typography.bodySmall).size.width.toDp() } + 20.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = floor((maxWidth.value + 8) / (maxOf(84.dp, minWidth).value + 8)).toInt().coerceIn(1, maxColumns)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { value -> Box(Modifier.weight(1f).fillMaxHeight()) { item(value) } }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

private fun percent(value: Double?): String = value?.let { String.format(Locale.ROOT, "%.0f%%", it) } ?: "—"

@Composable
internal fun ThermalLossDialog(
    loss: ThermalLoss,
    error: String?,
    onRecover: (withoutWatchdog: Boolean) -> Unit,
    onKeepOff: () -> Unit,
    onDefer: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDefer,
        title = { Text(stringResource(if (loss.watchdogTrip) R.string.thermal_loss_watchdog else R.string.monitor_loss_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(loss.explanation ?: stringResource(R.string.monitor_loss_body))
                Text(stringResource(R.string.thermal_loss_question))
                if (loss.watchdogTrip) Text(stringResource(R.string.thermal_loss_override_detail))
                error?.let { Text(it) }
            }
        },
        // One slot for all actions. When Material 3 wraps the confirm and dismiss slots onto separate
        // lines, a tall confirm slot is drawn underneath the dismiss slot.
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = { onRecover(false) }) { Text(stringResource(R.string.thermal_loss_recover)) }
                if (loss.watchdogTrip) TextButton(onClick = { onRecover(true) }) { Text(stringResource(R.string.thermal_loss_override)) }
                TextButton(onClick = onKeepOff) { Text(stringResource(R.string.thermal_loss_keep_off)) }
            }
        },
    )
}
