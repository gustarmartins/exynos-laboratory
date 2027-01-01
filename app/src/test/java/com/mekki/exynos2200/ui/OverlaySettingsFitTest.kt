package com.mekki.exynos2200.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.mekki.exynos2200.overlay.OverlayConfig
import com.mekki.exynos2200.overlay.OverlayLabelStyle
import com.mekki.exynos2200.overlay.OverlayLayoutStyle
import com.mekki.exynos2200.overlay.OverlayMetric
import com.mekki.exynos2200.overlay.OverlayMetricsFormatter
import com.mekki.exynos2200.overlay.OverlayNotificationStyle
import com.mekki.exynos2200.ui.screens.OverlayPermissionState
import com.mekki.exynos2200.ui.screens.OverlaySettingsContent
import com.mekki.exynos2200.ui.theme.ExynosTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Overlay settings preview, banners, toggles, metric groups, and collapsible cards must fit without clipping. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class OverlaySettingsFitTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }

    private fun check() {
        var font by mutableFloatStateOf(1f)
        var config by mutableStateOf(
            OverlayConfig(
                overlayEnabled = true,
                notificationStyle = OverlayNotificationStyle.LIVE_CHIP_PROMOTED,
                layoutStyle = OverlayLayoutStyle.MULTI_ROW_HUD,
                enabledOverlayMetrics = setOf(
                    OverlayMetric.BATTERY_POWER,
                    OverlayMetric.SOC_TOTAL_POWER,
                    OverlayMetric.CLUSTER_MID_POWER,
                    OverlayMetric.TEMPS_CPU_GPU,
                ),
                touchInteractive = true,
            ),
        )
        val previewSnapshot = OverlayMetricsFormatter.samplePreviewSnapshot()
        val missingPermissions = OverlayPermissionState(
            canDrawOverlays = false,
            hasNotificationPermission = false,
            canPostPromotedNotifications = false,
        )

        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                ExynosTheme {
                    OverlaySettingsContent(
                        config = config,
                        liveSnapshot = previewSnapshot,
                        permissions = missingPermissions,
                        onBack = {},
                        onToggleOverlay = { enabled -> config = config.copy(overlayEnabled = enabled) },
                        onSelectNotificationStyle = { style -> config = config.copy(notificationStyle = style) },
                        onUpdateConfig = { transform -> config = transform(config) },
                        onRequestOverlayPermission = {},
                        onRequestNotificationPermission = {},
                        onRequestPromotedPermission = {},
                        onNudgePosition = { dx, dy ->
                            config = config.copy(portraitX = config.portraitX + dx, portraitY = config.portraitY + dy)
                        },
                        onResetPosition = {},
                        initialExpandedGroups = setOf("live-chip", "notification", "appearance", "placement", "efficiency"),
                    )
                }
            }
        }

        val checkedTags = listOf(
            "overlay-preview-card",
            "overlay-permissions-banner",
            "overlay-master-card",
            "overlay-style-metrics-card",
            "overlay-group-live-chip",
            "overlay-group-notification",
            "overlay-group-appearance",
            "overlay-group-placement",
            "overlay-group-efficiency",
        )

        for (scale in listOf(1f, 1.3f, 2f)) {
            font = scale
            compose.waitForIdle()
            var texts = 0
            for (tag in checkedTags) {
                val cardNode = compose.onNode(hasTestTag(tag), useUnmergedTree = true)
                cardNode.performScrollTo()
                compose.waitForIdle()
                val card = cardNode.fetchSemanticsNode()
                for (node in card.all()) {
                    val results = mutableListOf<TextLayoutResult>()
                    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                    val layout = results.singleOrNull() ?: continue
                    val text = layout.layoutInput.text.text
                    texts++
                    val last = layout.lineCount - 1
                    assertTrue(
                        (0..last).none(layout::isLineEllipsized) && layout.getLineEnd(last) == text.length,
                        "font $scale: \"$text\" is cut off in $tag",
                    )
                    assertTrue(
                        node.boundsInRoot.left >= card.boundsInRoot.left - 1f &&
                            node.boundsInRoot.right <= card.boundsInRoot.right + 1f,
                        "font $scale: \"$text\" leaves $tag",
                    )
                    assertEquals(
                        node.size.width.toFloat(),
                        node.boundsInRoot.width,
                        1f,
                        "font $scale: \"$text\" is clipped in $tag",
                    )
                }
            }
            assertTrue(texts >= 35, "only $texts texts checked at font $scale")
        }

        // Verify all 4 overlay layout preview styles & all label styles render cleanly at 2x font scale.
        font = 2f
        for (labelStyle in OverlayLabelStyle.entries) {
            for (style in OverlayLayoutStyle.entries) {
                config = config.copy(layoutStyle = style, labelStyle = labelStyle)
                compose.waitForIdle()
                val previewNode = compose.onNode(hasTestTag("overlay-preview-card"), useUnmergedTree = true)
                previewNode.performScrollTo()
                compose.waitForIdle()
                val card = previewNode.fetchSemanticsNode()
                for (node in card.all()) {
                    val results = mutableListOf<TextLayoutResult>()
                    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                    val layout = results.singleOrNull() ?: continue
                    val text = layout.layoutInput.text.text
                    val last = layout.lineCount - 1
                    assertTrue(
                        (0..last).none(layout::isLineEllipsized) && layout.getLineEnd(last) == text.length,
                        "style $style/$labelStyle: \"$text\" is cut off in overlay-preview-card",
                    )
                    assertTrue(
                        node.boundsInRoot.left >= card.boundsInRoot.left - 1f &&
                            node.boundsInRoot.right <= card.boundsInRoot.right + 1f,
                        "style $style/$labelStyle: \"$text\" leaves overlay-preview-card",
                    )
                    assertEquals(
                        node.size.width.toFloat(),
                        node.boundsInRoot.width,
                        1f,
                        "style $style/$labelStyle: \"$text\" is clipped in overlay-preview-card",
                    )
                }
            }
        }
    }

    @Test @Config(qualifiers = "w320dp-h2400dp-xhdpi") fun smallPhone() = check()
    @Test @Config(qualifiers = "w360dp-h2400dp-420dpi") fun commonPhone() = check()
    @Test @Config(qualifiers = "w480dp-h2400dp-420dpi") fun denseDisplay() = check()
}
