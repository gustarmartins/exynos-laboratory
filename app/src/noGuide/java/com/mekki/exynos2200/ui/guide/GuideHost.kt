package com.mekki.exynos2200.ui.guide

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.mekki.exynos2200.perf.UfcMaxRow

/** Empty stand-ins for builds without the guide. */
internal const val GUIDE_INCLUDED = false

internal val LocalOpenGuide = staticCompositionLocalOf<(String?) -> Unit> { {} }

@Composable
internal fun guideSettingsTitle(): String? = null

@Composable
internal fun guideMoreLabel(): String? = null

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun GuideInfoButton(articleId: String, topic: String, modifier: Modifier = Modifier) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun PerfGuideDialog(startId: String?, ufcTable: List<UfcMaxRow>, onDismiss: () -> Unit) = Unit
