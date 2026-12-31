package com.mekki.exynos2200.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mekki.exynos2200.R
import com.mekki.exynos2200.perf.ClusterEnergyCurve
import com.mekki.exynos2200.perf.CompareWinner
import com.mekki.exynos2200.perf.CrossClusterCrossover
import com.mekki.exynos2200.perf.DsuEnergySummary
import com.mekki.exynos2200.perf.EnergyCurveAnalyzer
import com.mekki.exynos2200.perf.EnergyMapAnalysis
import com.mekki.exynos2200.perf.EnergyModelSource
import com.mekki.exynos2200.perf.EnergyZone
import com.mekki.exynos2200.perf.ExynosPerfUiState
import com.mekki.exynos2200.perf.LeakageHeatNote
import com.mekki.exynos2200.perf.SharedRailNote
import com.mekki.exynos2200.perf.SetupComparison
import com.mekki.exynos2200.ui.theme.LocalExynosColors
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnergyMapScreen(
    ui: ExynosPerfUiState,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val analysis = remember(ui.clusters, ui.energyModel) {
        EnergyCurveAnalyzer.analyze(ui.clusters, ui.energyModel)
    }

    val sourceLabel = when (analysis.source) {
        EnergyModelSource.EMS -> stringResource(R.string.energy_source_ems)
        EnergyModelSource.DEBUGFS -> stringResource(R.string.energy_source_debugfs)
        EnergyModelSource.DEVICETREE_ONLY -> stringResource(R.string.energy_source_dt)
        EnergyModelSource.NONE -> stringResource(R.string.energy_source_none)
    }
    val subtitle = remember(ui.socLabel, sourceLabel) {
        if (ui.socLabel.isNotBlank()) "${ui.socLabel} · $sourceLabel" else sourceLabel
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("energy-map-back")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                    }
                },
                title = {
                    Column {
                        Text(
                            stringResource(R.string.energy_map_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("energy-map-content"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!analysis.hasAnyData) {
                EnergyEmptyCard()
            } else {
                if (analysis.hasExactPower) {
                    EnergyPowerCurveCard(analysis = analysis)
                    EnergyTakeawaysCard(analysis = analysis)
                    EnergyCompareCard(analysis = analysis)
                } else {
                    EnergyDevicetreeOverviewCard(analysis = analysis)
                }
                EnergyClusterTableCard(analysis = analysis)
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun EnergyEmptyCard() {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.energy_empty_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.energy_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EnergyDevicetreeOverviewCard(analysis: EnergyMapAnalysis) {
    val colors = LocalExynosColors.current
    val baseDpc = analysis.clusters.mapNotNull { it.dynamicPowerCoeff }.minOrNull()?.coerceAtLeast(1)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.warningContainer,
                border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(R.string.energy_dt_notice_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.warning,
                    )
                    Text(
                        stringResource(R.string.energy_dt_notice_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.energy_dt_coeff_card_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    stringResource(R.string.energy_dt_coeff_card_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val maxDpc = analysis.clusters.mapNotNull { it.dynamicPowerCoeff }.maxOrNull()?.coerceAtLeast(1) ?: 1
            analysis.clusters.forEachIndexed { idx, c ->
                val accent = clusterAccentColor(idx)
                val line = if (c.dynamicPowerCoeff != null && baseDpc != null) {
                    stringResource(
                        R.string.energy_dt_ratio_line,
                        c.label,
                        c.coreCount,
                        c.maxCapacity,
                        c.dynamicPowerCoeff,
                        c.dynamicPowerCoeff.toDouble() / baseDpc,
                    )
                } else {
                    stringResource(
                        R.string.energy_dt_cap_only_line,
                        c.label,
                        c.coreCount,
                        c.maxCapacity,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        line,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    val frac = if (c.dynamicPowerCoeff != null) {
                        (c.dynamicPowerCoeff.toFloat() / maxDpc).coerceIn(0.08f, 1f)
                    } else {
                        (c.maxCapacity.toFloat() / 1024f).coerceIn(0.08f, 1f)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(frac)
                                .height(7.dp)
                                .background(accent, CircleShape),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EnergyPowerCurveCard(analysis: EnergyMapAnalysis) {
    val exactClusters = remember(analysis) { analysis.clusters.filter { it.hasExactPower } }
    if (exactClusters.isEmpty()) return

    var byCapacity by rememberSaveable { mutableStateOf(true) }
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val surfaceBg = MaterialTheme.colorScheme.surfaceContainerLowest
    val accents = exactClusters.indices.map { clusterAccentColor(it) }

    val maxPowerMw = remember(exactClusters) {
        val raw = exactClusters.maxOfOrNull { c -> c.points.maxOfOrNull { it.powerMwPerCore ?: 0 } ?: 0 } ?: 1000
        (((raw + 249) / 250) * 250).coerceAtLeast(500)
    }
    val maxX = remember(exactClusters, byCapacity) {
        if (byCapacity) {
            exactClusters.maxOfOrNull { c -> c.points.maxOfOrNull { it.capacity } ?: 0 }?.coerceAtLeast(200) ?: 1024
        } else {
            exactClusters.maxOfOrNull { c -> c.points.maxOfOrNull { (it.freqKhz / 1000L).toInt() } ?: 0 }
                ?.coerceAtLeast(1000) ?: 3000
        }
    }
    val minX = remember(exactClusters, byCapacity) {
        if (byCapacity) 0
        else (exactClusters.minOfOrNull { c -> c.points.minOfOrNull { (it.freqKhz / 1000L).toInt() } ?: 0 } ?: 0)
            .let { (it / 200) * 200 }
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("energy-power-curve-card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Outlined.Insights,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    stringResource(R.string.energy_chart_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                stringResource(R.string.energy_chart_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = byCapacity,
                    onClick = { byCapacity = true },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) {
                    Text(
                        stringResource(R.string.energy_chart_axis_cap),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
                SegmentedButton(
                    selected = !byCapacity,
                    onClick = { byCapacity = false },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) {
                    Text(
                        stringResource(R.string.energy_chart_axis_mhz),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }

            // Chart box with Y-axis labels on left and Canvas on right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(surfaceBg, RoundedCornerShape(14.dp))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.height(176.dp).width(44.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    val steps = 4
                    for (s in steps downTo 0) {
                        val mw = (maxPowerMw * s) / steps
                        Text(
                            text = if (mw >= 1000) String.format(Locale.US, "%.1fW", mw / 1000.0) else "${mw}mW",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(176.dp),
                    ) {
                        val w = size.width
                        val h = size.height
                        val padY = 8.dp.toPx()
                        val padX = 6.dp.toPx()
                        val plotW = (w - padX * 2).coerceAtLeast(1f)
                        val plotH = (h - padY * 2).coerceAtLeast(1f)

                        // Grid lines
                        for (g in 0..4) {
                            val y = padY + plotH * (g / 4f)
                            drawLine(
                                color = gridColor,
                                start = Offset(padX, y),
                                end = Offset(w - padX, y),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }

                        fun xOf(raw: Int): Float {
                            val denom = (maxX - minX).coerceAtLeast(1).toFloat()
                            return padX + ((raw - minX) / denom).coerceIn(0f, 1f) * plotW
                        }
                        fun yOf(mw: Int): Float {
                            return padY + (1f - (mw.toFloat() / maxPowerMw).coerceIn(0f, 1f)) * plotH
                        }

                        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)

                        exactClusters.forEachIndexed { idx, cluster ->
                            val color = accents[idx]
                            val pts = cluster.points.filter { it.powerMwPerCore != null }
                            if (pts.size < 2) return@forEachIndexed

                            val solidPath = Path()
                            val cliffPath = Path()
                            var hasSolid = false
                            var hasCliff = false

                            pts.forEachIndexed { i, p ->
                                val x = xOf(if (byCapacity) p.capacity else (p.freqKhz / 1000L).toInt())
                                val y = yOf(p.powerMwPerCore!!)
                                if (p.zone != EnergyZone.CLIFF) {
                                    if (!hasSolid) {
                                        solidPath.moveTo(x, y)
                                        hasSolid = true
                                    } else {
                                        solidPath.lineTo(x, y)
                                    }
                                } else {
                                    if (!hasCliff) {
                                        // Connect seamlessly from the previous point
                                        val prev = pts.getOrNull(i - 1)
                                        if (prev != null) {
                                            val px = xOf(if (byCapacity) prev.capacity else (prev.freqKhz / 1000L).toInt())
                                            val py = yOf(prev.powerMwPerCore!!)
                                            cliffPath.moveTo(px, py)
                                            cliffPath.lineTo(x, y)
                                        } else {
                                            cliffPath.moveTo(x, y)
                                        }
                                        hasCliff = true
                                    } else {
                                        cliffPath.lineTo(x, y)
                                    }
                                }
                            }

                            if (hasSolid) {
                                drawPath(
                                    path = solidPath,
                                    color = color,
                                    style = Stroke(
                                        width = 2.6.dp.toPx(),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round,
                                    ),
                                )
                            }
                            if (hasCliff) {
                                drawPath(
                                    path = cliffPath,
                                    color = color.copy(alpha = 0.72f),
                                    style = Stroke(
                                        width = 2.4.dp.toPx(),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round,
                                        pathEffect = dashEffect,
                                    ),
                                )
                            }

                            // Active max marker
                            val activePt = cluster.pointNearest(cluster.activeMaxKhz)
                            if (activePt?.powerMwPerCore != null) {
                                val ax = xOf(if (byCapacity) activePt.capacity else (activePt.freqKhz / 1000L).toInt())
                                val ay = yOf(activePt.powerMwPerCore)
                                drawCircle(color = surfaceBg, radius = 6.5.dp.toPx(), center = Offset(ax, ay))
                                drawCircle(color = color, radius = 4.8.dp.toPx(), center = Offset(ax, ay))
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp, end = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val midX = (minX + maxX) / 2
                        val fmt: (Int) -> String = { v ->
                            if (byCapacity) "$v" else String.format(Locale.US, "%.1fG", v / 1000.0)
                        }
                        Text(fmt(minX), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmt(midX), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmt(maxX), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // Legend chips
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                exactClusters.forEachIndexed { idx, cluster ->
                    val accent = accents[idx]
                    val activePt = cluster.pointNearest(cluster.activeMaxKhz)
                    val zoneColors = zonePalette(activePt?.zone ?: EnergyZone.EFFICIENT)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.size(10.dp).background(accent, CircleShape))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "${cluster.label} (${cluster.coreCount}×)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val detail = when {
                                cluster.sweetSpotKhz != null && cluster.cliffStartKhz != null ->
                                    stringResource(
                                        R.string.energy_chart_legend_sweet_cliff,
                                        formatGhzShort(cluster.sweetSpotKhz),
                                        formatGhzShort(cluster.cliffStartKhz),
                                    )
                                cluster.sweetSpotKhz != null ->
                                    stringResource(R.string.energy_chart_legend_sweet_only, formatGhzShort(cluster.sweetSpotKhz))
                                else -> ""
                            }
                            if (detail.isNotEmpty()) {
                                Text(
                                    detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = zoneColors.first,
                        ) {
                            Text(
                                text = stringResource(R.string.energy_chart_legend_your_max, formatGhzShort(cluster.activeMaxKhz)),
                                style = MaterialTheme.typography.labelSmall,
                                color = zoneColors.second,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EnergyTakeawaysCard(analysis: EnergyMapAnalysis) {
    val colors = LocalExynosColors.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("energy-takeaways-card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Outlined.Bolt,
                    contentDescription = null,
                    tint = colors.warning,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    stringResource(R.string.energy_takeaways_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                stringResource(R.string.energy_takeaways_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Current cap status strip
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                analysis.clusters.filter { it.hasExactPower }.forEach { c ->
                    val pt = c.pointNearest(c.activeMaxKhz)
                    val zone = pt?.zone ?: EnergyZone.EFFICIENT
                    val (bg, fg) = zonePalette(zone)
                    val statusText = when (zone) {
                        EnergyZone.CLIFF -> stringResource(R.string.energy_status_in_cliff)
                        EnergyZone.STEEP -> stringResource(R.string.energy_status_steep)
                        else -> stringResource(R.string.energy_status_below_cliff)
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = bg,
                    ) {
                        Text(
                            "${c.label} ${formatGhzShort(c.activeMaxKhz)} · $statusText",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = fg,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            analysis.crossovers.forEach { x ->
                TakeawayItem(
                    icon = Icons.AutoMirrored.Outlined.TrendingUp,
                    tint = colors.success,
                    title = stringResource(R.string.energy_crossover_title, x.biggerClusterLabel, x.smallerClusterLabel),
                    body = stringResource(
                        R.string.energy_crossover_body,
                        x.biggerClusterLabel,
                        x.smallerClusterLabel,
                        formatGhzShort(x.biggerMinKhz),
                        formatGhzShort(x.biggerMaxKhz),
                        x.biggerMinEff,
                        x.biggerMaxEff,
                        formatGhzShort(x.smallerMinKhz),
                        formatGhzShort(x.smallerMaxKhz),
                        x.smallerMinEff,
                        x.smallerMaxEff,
                    ),
                )
            }

            analysis.sharedRailNotes.forEach { note ->
                TakeawayItem(
                    icon = Icons.Outlined.Memory,
                    tint = colors.warning,
                    title = stringResource(R.string.energy_shared_rail_title, note.clusterLabel, note.coreCount),
                    body = stringResource(
                        R.string.energy_shared_rail_body,
                        note.clusterLabel,
                        note.coreCount,
                        formatGhzShort(note.sweetKhz),
                        formatGhzShort(note.cliffKhz),
                        note.speedGainPct,
                        note.powerJumpPct,
                        note.perCoreDeltaMw,
                        note.allCoresDeltaMw,
                    ),
                )
            }

            analysis.leakageNote?.let { leak ->
                LeakageTakeawayItem(leak)
            }

            analysis.dsu?.let { dsu ->
                TakeawayItem(
                    icon = Icons.Outlined.Bolt,
                    tint = MaterialTheme.colorScheme.primary,
                    title = stringResource(R.string.energy_dsu_title),
                    body = stringResource(
                        R.string.energy_dsu_body,
                        dsu.minMw,
                        formatMhzShort(dsu.minKhz),
                        dsu.maxMw,
                        formatGhzShort(dsu.maxKhz),
                    ),
                )
            }
        }
    }
}

@Composable
private fun TakeawayItem(
    icon: ImageVector,
    tint: Color,
    title: String,
    body: String,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.padding(top = 2.dp).size(18.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun LeakageTakeawayItem(leak: LeakageHeatNote) {
    val colors = LocalExynosColors.current
    val maxMw = leak.samples.maxOfOrNull { it.second }?.coerceAtLeast(1) ?: 1
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Outlined.LocalFireDepartment,
                    contentDescription = null,
                    tint = colors.danger,
                    modifier = Modifier.padding(top = 2.dp).size(18.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        stringResource(R.string.energy_leakage_title, leak.ratio),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        stringResource(
                            R.string.energy_leakage_body,
                            leak.clusterLabel,
                            leak.voltageMv,
                            leak.coolMwPerCore,
                            leak.coolTempC,
                            leak.hotMwPerCore,
                            leak.hotTempC,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                leak.samples.forEach { (tempC, mw) ->
                    val frac = (mw.toFloat() / maxMw).coerceIn(0.12f, 1f)
                    val barColor = when {
                        tempC >= 75 -> colors.danger
                        tempC >= 60 -> colors.warning
                        else -> colors.success
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            "${mw}mW",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(26.dp)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(6.dp)),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height((26f * frac).dp)
                                    .background(barColor.copy(alpha = 0.8f), RoundedCornerShape(6.dp)),
                            )
                        }
                        Text(
                            "${tempC}°C",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EnergyCompareCard(analysis: EnergyMapAnalysis) {
    val exactClusters = remember(analysis) { analysis.clusters.filter { it.hasExactPower } }
    if (exactClusters.isEmpty()) return

    val currentMap = remember(exactClusters) { exactClusters.associate { it.policyId to it.activeMaxKhz } }
    val sweetMap = remember(exactClusters) {
        exactClusters.associate { it.policyId to (it.sweetSpotKhz ?: it.activeMaxKhz) }
    }
    val stockMap = remember(exactClusters) {
        exactClusters.associate { it.policyId to (it.points.lastOrNull()?.freqKhz ?: it.activeMaxKhz) }
    }

    var setupA by remember(exactClusters) { mutableStateOf(currentMap) }
    var setupB by remember(exactClusters) {
        val defaultB = if (currentMap == sweetMap) stockMap else sweetMap
        mutableStateOf(defaultB)
    }

    val comparison = remember(analysis, setupA, setupB) {
        EnergyCurveAnalyzer.compareSetups(analysis, setupA, setupB)
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("energy-compare-card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.CompareArrows,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    stringResource(R.string.energy_compare_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                stringResource(R.string.energy_compare_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Side-by-side setup pickers
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SetupColumnPicker(
                    title = stringResource(R.string.energy_compare_setup_a),
                    clusters = exactClusters,
                    selected = setupA,
                    onPick = { policy, freq -> setupA = setupA + (policy to freq) },
                    onFillCurrent = { setupA = currentMap },
                    onFillSweet = { setupA = sweetMap },
                    onFillStock = { setupA = stockMap },
                    modifier = Modifier.weight(1f),
                )
                SetupColumnPicker(
                    title = stringResource(R.string.energy_compare_setup_b),
                    clusters = exactClusters,
                    selected = setupB,
                    onPick = { policy, freq -> setupB = setupB + (policy to freq) },
                    onFillCurrent = { setupB = currentMap },
                    onFillSweet = { setupB = sweetMap },
                    onFillStock = { setupB = stockMap },
                    modifier = Modifier.weight(1f),
                )
            }

            if (comparison != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ComparisonResultsBlock(comparison)
            }
        }
    }
}

@Composable
private fun SetupColumnPicker(
    title: String,
    clusters: List<ClusterEnergyCurve>,
    selected: Map<String, Long>,
    onPick: (String, Long) -> Unit,
    onFillCurrent: () -> Unit,
    onFillSweet: () -> Unit,
    onFillStock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MiniQuickPill(stringResource(R.string.energy_compare_fill_current), onFillCurrent)
                MiniQuickPill(stringResource(R.string.energy_compare_fill_sweet), onFillSweet)
                MiniQuickPill(stringResource(R.string.energy_compare_fill_stock), onFillStock)
            }
            clusters.forEach { cluster ->
                val curFreq = selected[cluster.policyId] ?: cluster.activeMaxKhz
                var expanded by remember { mutableStateOf(false) }
                Box {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expanded = true },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    cluster.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                                Text(
                                    formatGhzShort(curFreq),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                            Icon(
                                Icons.Outlined.ArrowDropDown,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                    ) {
                        cluster.points.asReversed().forEach { pt ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "${formatGhzShort(pt.freqKhz)} · ${pt.powerMwPerCore ?: 0} mW (${zoneLabel(pt.zone)})",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                },
                                onClick = {
                                    expanded = false
                                    onPick(cluster.policyId, pt.freqKhz)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniQuickPill(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun ComparisonResultsBlock(comp: SetupComparison) {
    val colors = LocalExynosColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Per-cluster comparison rows
        comp.rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "${row.label} (${row.coreCount}×)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(0.9f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    String.format(Locale.US, "%.2fW (%.2f)", row.aAllCoresMw / 1000.0, row.aEff),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                Text(
                    "vs",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                Text(
                    String.format(Locale.US, "%.2fW (%.2f)", row.bAllCoresMw / 1000.0, row.bEff),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
            }
        }

        // Totals strip
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.energy_compare_all_core_peak),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        String.format(Locale.US, "%.2f W  vs  %.2f W", comp.aAllCoreMw / 1000.0, comp.bAllCoreMw / 1000.0),
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        stringResource(R.string.energy_compare_single_peak),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "${comp.aPeakSingleCap}  vs  ${comp.bPeakSingleCap} cap",
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // Daily verdict
        val dailyBadge = winnerLabel(comp.dailyWinner)
        val workhorseSaved = abs(comp.dailyWorkhorseDeltaMw)
        val dailyReason = when (comp.dailyWinner) {
            CompareWinner.A -> stringResource(
                R.string.energy_compare_daily_reason_a,
                workhorseSaved,
                if (comp.aPeakSingleCap >= comp.bPeakSingleCap) stringResource(R.string.energy_compare_more_1t)
                else stringResource(R.string.energy_compare_less_1t),
            )
            CompareWinner.B -> stringResource(
                R.string.energy_compare_daily_reason_b,
                workhorseSaved,
                if (comp.bPeakSingleCap >= comp.aPeakSingleCap) stringResource(R.string.energy_compare_more_1t)
                else stringResource(R.string.energy_compare_less_1t),
            )
            CompareWinner.TIE -> stringResource(R.string.energy_compare_daily_reason_tie)
        }
        VerdictPillCard(
            title = stringResource(R.string.energy_compare_daily_title),
            winner = dailyBadge,
            accent = if (comp.dailyWinner == CompareWinner.TIE) MaterialTheme.colorScheme.secondary else colors.success,
            reason = dailyReason,
        )

        // Sustained verdict
        val sustainedBadge = winnerLabel(comp.sustainedWinner)
        val peakRow = comp.rows.last()
        val sustainedReason = when (comp.sustainedWinner) {
            CompareWinner.A -> stringResource(
                R.string.energy_compare_sustained_reason_a,
                peakRow.label,
                peakRow.aPerCoreMw,
                peakRow.bPerCoreMw,
                comp.aAllCoreMw / 1000.0,
                comp.bAllCoreMw / 1000.0,
            )
            CompareWinner.B -> stringResource(
                R.string.energy_compare_sustained_reason_b,
                peakRow.label,
                peakRow.bPerCoreMw,
                peakRow.aPerCoreMw,
                comp.bAllCoreMw / 1000.0,
                comp.aAllCoreMw / 1000.0,
            )
            CompareWinner.TIE -> stringResource(
                R.string.energy_compare_sustained_reason_tie,
                comp.aAllCoreMw / 1000.0,
                comp.bAllCoreMw / 1000.0,
            )
        }
        VerdictPillCard(
            title = stringResource(R.string.energy_compare_sustained_title),
            winner = sustainedBadge,
            accent = if (comp.sustainedWinner == CompareWinner.TIE) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
            reason = sustainedReason,
        )
    }
}

@Composable
private fun VerdictPillCard(
    title: String,
    winner: String,
    accent: Color,
    reason: String,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    winner,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
            }
            Text(
                reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EnergyClusterTableCard(analysis: EnergyMapAnalysis) {
    val hasDsu = analysis.dsu != null
    val tabCount = analysis.clusters.size + if (hasDsu) 1 else 0
    if (tabCount == 0) return

    // Default to MID cluster (index 1) when 3+ clusters exist — it's usually the most eye-opening curve!
    var selectedTab by rememberSaveable(tabCount) {
        mutableIntStateOf(if (analysis.clusters.size >= 2) 1 else 0)
    }
    LaunchedEffect(tabCount) {
        if (selectedTab >= tabCount) selectedTab = 0
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("energy-opp-table-card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                stringResource(R.string.energy_table_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.energy_table_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                analysis.clusters.forEachIndexed { idx, c ->
                    FilterChip(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        label = { Text(c.label, maxLines = 1) },
                    )
                }
                if (hasDsu) {
                    FilterChip(
                        selected = selectedTab == analysis.clusters.size,
                        onClick = { selectedTab = analysis.clusters.size },
                        label = { Text(stringResource(R.string.energy_table_dsu_tab), maxLines = 1) },
                    )
                }
            }

            val dsu = analysis.dsu
            if (dsu != null && selectedTab == analysis.clusters.size) {
                DsuOppTable(dsu)
            } else {
                val cluster = analysis.clusters.getOrNull(selectedTab) ?: return@Column
                ClusterOppTable(cluster)
            }
        }
    }
}

@Composable
private fun ClusterOppTable(cluster: ClusterEnergyCurve) {
    val activePointFreq = cluster.pointNearest(cluster.activeMaxKhz)?.freqKhz
    val metaLine = if (cluster.coreCount > 1) {
        stringResource(R.string.energy_table_meta_multi, cluster.coreCount, formatGhzShort(cluster.activeMaxKhz))
    } else {
        stringResource(R.string.energy_table_meta_single, formatGhzShort(cluster.activeMaxKhz))
    }

    Text(
        metaLine,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    // Table header
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.energy_table_col_clock),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1.25f),
        )
        Text(
            stringResource(R.string.energy_table_col_cap),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.65f),
        )
        if (cluster.hasExactPower) {
            Text(
                stringResource(R.string.energy_table_col_power),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1.1f),
            )
            Text(
                stringResource(R.string.energy_table_col_eff),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1.05f),
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        cluster.points.forEach { pt ->
            val isActiveMax = pt.freqKhz == activePointFreq
            val (zoneBg, zoneFg) = zonePalette(pt.zone)
            val rowBg = if (isActiveMax) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            } else {
                Color.Transparent
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = rowBg,
                border = if (isActiveMax) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)) else null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1.25f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                formatMhzShort(pt.freqKhz),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = if (isActiveMax) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                            )
                            if (isActiveMax) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                ) {
                                    Text(
                                        stringResource(R.string.energy_table_active_tag),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        Text(
                            "${pt.capacity}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(0.65f),
                            maxLines = 1,
                        )

                        if (cluster.hasExactPower && pt.powerMwPerCore != null) {
                            Column(
                                modifier = Modifier.weight(1.1f),
                                horizontalAlignment = Alignment.End,
                            ) {
                                Text(
                                    "${pt.powerMwPerCore} mW",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                                if (cluster.coreCount > 1 && pt.allCoresPowerMw != null) {
                                    Text(
                                        stringResource(
                                            R.string.energy_table_all_cores_hint,
                                            pt.allCoresPowerMw / 1000.0,
                                            cluster.coreCount,
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier.weight(1.05f),
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    String.format(Locale.US, "%.2f", pt.efficiencyMwPerCap ?: 0.0),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = zoneBg,
                                ) {
                                    Text(
                                        zoneLabel(pt.zone),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = zoneFg,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    if (cluster.hasExactPower &&
                        (pt.zone == EnergyZone.STEEP || pt.zone == EnergyZone.CLIFF) &&
                        pt.speedGainPct != null && pt.powerJumpPct != null
                    ) {
                        Text(
                            stringResource(R.string.energy_table_step_delta, pt.speedGainPct, pt.powerJumpPct),
                            style = MaterialTheme.typography.labelSmall,
                            color = zoneFg.copy(alpha = 0.85f),
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DsuOppTable(dsu: DsuEnergySummary) {
    val maxMw = dsu.maxMw.coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            stringResource(R.string.energy_table_dsu_explainer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        dsu.points.forEach { (freqKhz, mw) ->
            val frac = (mw.toFloat() / maxMw).coerceIn(0.06f, 1f)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    formatMhzShort(freqKhz),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.width(74.dp),
                    maxLines = 1,
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(8.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .height(8.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                    )
                }
                Text(
                    "$mw mW",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(58.dp),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun clusterAccentColor(index: Int): Color {
    val colors = LocalExynosColors.current
    return when (index % 4) {
        0 -> colors.success
        1 -> MaterialTheme.colorScheme.primary
        2 -> colors.warning
        else -> MaterialTheme.colorScheme.tertiary
    }
}

@Composable
private fun zonePalette(zone: EnergyZone): Pair<Color, Color> {
    val colors = LocalExynosColors.current
    return when (zone) {
        EnergyZone.EFFICIENT -> colors.success.copy(alpha = 0.16f) to colors.success
        EnergyZone.SWEET_SPOT -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        EnergyZone.STEEP -> colors.warningContainer to colors.warning
        EnergyZone.CLIFF -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }
}

@Composable
private fun zoneLabel(zone: EnergyZone): String = when (zone) {
    EnergyZone.EFFICIENT -> stringResource(R.string.energy_zone_efficient)
    EnergyZone.SWEET_SPOT -> stringResource(R.string.energy_zone_sweet)
    EnergyZone.STEEP -> stringResource(R.string.energy_zone_steep)
    EnergyZone.CLIFF -> stringResource(R.string.energy_zone_cliff)
}

@Composable
private fun winnerLabel(winner: CompareWinner): String = when (winner) {
    CompareWinner.A -> stringResource(R.string.energy_compare_winner_a)
    CompareWinner.B -> stringResource(R.string.energy_compare_winner_b)
    CompareWinner.TIE -> stringResource(R.string.energy_compare_winner_tie)
}

private fun formatGhzShort(khz: Long): String =
    if (khz >= 1_000_000L) String.format(Locale.US, "%.2f GHz", khz / 1_000_000.0)
    else "${khz / 1000L} MHz"

private fun formatMhzShort(khz: Long): String = "${khz / 1000L} MHz"
