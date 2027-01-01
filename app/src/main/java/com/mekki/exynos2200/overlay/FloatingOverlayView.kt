package com.mekki.exynos2200.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.text.Layout
import android.text.TextPaint
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.mekki.exynos2200.perf.BatteryPowerTone
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Ultra-lightweight native Android View HUD for Exynos 2200 telemetry.
 *
 * Inherits CryoOverlay's low-overhead rendering guarantees:
 * - Uses `View.LAYER_TYPE_SOFTWARE` by default so Android never spins up a permanent
 *   hardware `RenderThread` at 120 Hz for a low-FPS telemetry pill.
 * - Opt-in blur uses reflective `ViewRootImpl.createBackgroundBlurDrawable()` clipped to
 *   the pill corner radius (post-attach, API 31+), NEVER `FLAG_BLUR_BEHIND`.
 * - Default touch pass-through caps `LayoutParams.alpha` to
 *   `InputManager.maximumObscuringOpacityForTouch` for Android 12+ anti-tapjacking compliance.
 * - Tabular numerals (`fontFeatureSettings = "tnum"`), `includeFontPadding = false`, and
 *   dirty-checked in-place `TextView` mutations skip `setText`/`invalidate` when unchanged.
 * - WCAG 4.5:1 contrast clamping for auto text tones.
 */
internal class FloatingOverlayView(
    context: Context,
    private val onDragMove: (x: Int, y: Int) -> Unit,
    private val onDragEnd: (x: Int, y: Int) -> Unit,
    private val onTap: () -> Unit,
) : LinearLayout(context) {

    private data class StructuralKey(
        val layoutStyle: OverlayLayoutStyle,
        val labelStyle: OverlayLabelStyle,
        val surfaceTheme: OverlaySurfaceTheme,
        val textColorMode: OverlayTextColorMode,
        val backgroundAlphaBucket: Int,
        val textScaleBucket: Int,
        val textShadow: Boolean,
        val enableBlur: Boolean,
        val verticalAnchor: OverlayVerticalAnchor,
        val isNightMode: Boolean,
        val metrics: List<OverlayMetric>,
    )

    private data class SizeKey(
        val layoutStyle: OverlayLayoutStyle,
        val labelStyle: OverlayLabelStyle,
        val textScaleBucket: Int,
        val surfaceTheme: OverlaySurfaceTheme,
        val verticalAnchor: OverlayVerticalAnchor,
        val metrics: List<OverlayMetric>,
    )

    private enum class HorizontalFitMode { NORMAL, COMPACT }

    private data class HorizontalFit(
        val mode: HorizontalFitMode,
        val scaleFactor: Float,
        val padHPx: Int,
        val gapPx: Int,
        val labelGapPx: Int,
        val estimatedWidthPx: Int,
    )

    private class ChipSlot(
        val metric: OverlayMetric,
        val labelView: TextView,
        val valueView: TextView,
        var lastLabel: String? = null,
        var lastValue: String? = null,
        var lastValueColor: Int = 0,
    )

    private val slots = ArrayList<ChipSlot>()
    private val dividerViews = ArrayList<View>()
    private val spacerViews = ArrayList<View>()
    private var currentKey: StructuralKey? = null
    private var currentSizeKey: SizeKey? = null
    private var currentConfig: OverlayConfig = OverlayConfig()
    private var baseBackground: GradientDrawable? = null
    private var blurApplied = false
    private var highWaterWidthPx = 0
    private var lastReportedWindowWidth = WindowManager.LayoutParams.WRAP_CONTENT
    private var appliedFitMode = HorizontalFitMode.NORMAL
    private var appliedFitScale = 1f
    private var basePadHPx = 0
    private var baseGapPx = 0
    private var baseLabelGapPx = 0
    private var baseDividerWidthPx = 1
    private var labelBaseSp = 9.5f
    private var valueBaseSp = 11.5f

    // Drag tracking state (only active when config.touchInteractive == true)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var startWindowX = 0
    private var startWindowY = 0
    private var lastReportedX = 0
    private var lastReportedY = 0
    private var dragging = false
    private var currentWindowXProvider: () -> Int = { 0 }
    private var currentWindowYProvider: () -> Int = { 0 }
    private var maxBoundsProvider: () -> Pair<Int, Int> = { 0 to 0 }
    private var maxWidthProvider: () -> Int = { resources.displayMetrics.widthPixels.coerceAtLeast(1) }
    private var onPreferredWidthChanged: (widthPx: Int) -> Unit = {}

    // Instrumentation counters for zero-alloc / dirty-check unit tests
    internal var rebuildCount: Int = 0
        private set
    internal var textMutationCount: Int = 0
        private set
    internal val preferredWindowWidth: Int
        get() = lastReportedWindowWidth

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        clipToPadding = false
        clipChildren = false
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        // Never add/remove windows synchronously inside OnApplyWindowInsetsListener.
        setOnApplyWindowInsetsListener { v, insets ->
            v.post { v.requestLayout() }
            insets
        }
    }

    fun bindWindowAccessors(
        windowX: () -> Int,
        windowY: () -> Int,
        maxBounds: () -> Pair<Int, Int>,
        maxWidth: () -> Int = { resources.displayMetrics.widthPixels.coerceAtLeast(1) },
        onPreferredWidthChanged: (widthPx: Int) -> Unit = {},
    ) {
        currentWindowXProvider = windowX
        currentWindowYProvider = windowY
        maxBoundsProvider = maxBounds
        maxWidthProvider = maxWidth
        this.onPreferredWidthChanged = onPreferredWidthChanged
    }

    fun resetWidthHighWater() {
        highWaterWidthPx = 0
        lastReportedWindowWidth = Int.MIN_VALUE
        appliedFitMode = HorizontalFitMode.NORMAL
        appliedFitScale = 1f
    }

    private fun isHorizontalLayout(style: OverlayLayoutStyle = currentConfig.layoutStyle): Boolean =
        style == OverlayLayoutStyle.COMPACT_PILL || style == OverlayLayoutStyle.SINGLE_LINE_BAR

    /**
     * Cryo-inspired non-mutating adaptive fit for single-line horizontal bars/pills:
     * tries NORMAL -> COMPACT -> binary-search text scale down to 0.72x using TextPaint
     * copies so attached views are never mutated mid-probe (zero extra layout passes).
     */
    private fun selectAndApplyHorizontalFit(maxW: Int) {
        if (!isHorizontalLayout() || slots.isEmpty() || maxW == Int.MAX_VALUE) return
        val divider = currentConfig.layoutStyle == OverlayLayoutStyle.SINGLE_LINE_BAR
        val density = resources.displayMetrics.density
        val scaledDensity = resources.displayMetrics.scaledDensity
        val configScale = currentConfig.textScale.coerceIn(OverlayConfig.MIN_TEXT_SCALE, OverlayConfig.MAX_TEXT_SCALE)

        fun probe(mode: HorizontalFitMode, factor: Float): HorizontalFit {
            val compact = mode == HorizontalFitMode.COMPACT
            val padH = if (compact) minOf(basePadHPx, (5f * density).roundToInt()) else basePadHPx
            val gap = if (compact) minOf(baseGapPx, (3f * density).roundToInt()) else baseGapPx
            val labelGap = if (compact) minOf(baseLabelGapPx, (2f * density).roundToInt()) else baseLabelGapPx
            val effectiveTextScale = configScale * factor
            val labelPaint = TextPaint(slots[0].labelView.paint).apply {
                textSize = labelBaseSp * effectiveTextScale * scaledDensity
            }
            val valuePaint = TextPaint(slots[0].valueView.paint).apply {
                textSize = valueBaseSp * effectiveTextScale * scaledDensity
            }
            var contentW = padH * 2
            for (i in slots.indices) {
                if (i > 0) {
                    contentW += if (divider) baseDividerWidthPx + gap * 2 else gap
                }
                val s = slots[i]
                val labelText = s.labelView.text
                if (s.labelView.visibility != View.GONE && !labelText.isNullOrEmpty()) {
                    contentW += kotlin.math.ceil(Layout.getDesiredWidth(labelText, labelPaint).toDouble()).toInt()
                    contentW += labelGap
                }
                contentW += kotlin.math.ceil(Layout.getDesiredWidth(s.valueView.text ?: "", valuePaint).toDouble()).toInt()
            }
            return HorizontalFit(mode, factor, padH, gap, labelGap, contentW)
        }

        // Keep fit monotonic per SizeKey so font size never pulses back and forth on idle ticks.
        val currentFactor = appliedFitScale.coerceIn(MIN_AUTO_FIT_SCALE, 1f)
        var fit = if (appliedFitMode == HorizontalFitMode.NORMAL && currentFactor >= 0.999f) {
            probe(HorizontalFitMode.NORMAL, 1f)
        } else {
            probe(HorizontalFitMode.COMPACT, currentFactor)
        }
        if (fit.estimatedWidthPx > maxW && fit.mode == HorizontalFitMode.NORMAL) {
            fit = probe(HorizontalFitMode.COMPACT, 1f)
        }
        if (fit.estimatedWidthPx > maxW) {
            val minFit = probe(HorizontalFitMode.COMPACT, MIN_AUTO_FIT_SCALE)
            if (minFit.estimatedWidthPx >= maxW) {
                fit = minFit
            } else {
                var lo = MIN_AUTO_FIT_SCALE
                var hi = currentFactor
                fit = minFit
                repeat(8) {
                    val mid = (lo + hi) * 0.5f
                    val candidate = probe(HorizontalFitMode.COMPACT, mid)
                    if (candidate.estimatedWidthPx <= maxW) {
                        fit = candidate
                        lo = mid
                    } else {
                        hi = mid
                    }
                }
            }
        }
        applyHorizontalFit(fit, configScale)
    }

    private fun applyHorizontalFit(fit: HorizontalFit, configScale: Float) {
        appliedFitMode = fit.mode
        appliedFitScale = fit.scaleFactor
        if (paddingLeft != fit.padHPx || paddingRight != fit.padHPx) {
            setPadding(fit.padHPx, paddingTop, fit.padHPx, paddingBottom)
        }
        dividerViews.forEach { line ->
            val lp = line.layoutParams as? LayoutParams ?: return@forEach
            if (lp.marginStart != fit.gapPx || lp.marginEnd != fit.gapPx) {
                lp.marginStart = fit.gapPx
                lp.marginEnd = fit.gapPx
                line.layoutParams = lp
            }
        }
        spacerViews.forEach { sp ->
            val lp = sp.layoutParams ?: return@forEach
            if (lp.width != fit.gapPx) {
                lp.width = fit.gapPx
                sp.layoutParams = lp
            }
        }
        val effectiveScale = configScale * fit.scaleFactor
        val targetLabelSp = labelBaseSp * effectiveScale
        val targetValueSp = valueBaseSp * effectiveScale
        val targetLabelPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, targetLabelSp, resources.displayMetrics)
        val targetValuePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, targetValueSp, resources.displayMetrics)
        slots.forEach { slot ->
            val labelLp = slot.labelView.layoutParams as? LayoutParams
            if (labelLp != null && labelLp.marginEnd != fit.labelGapPx) {
                labelLp.marginEnd = fit.labelGapPx
                slot.labelView.layoutParams = labelLp
            }
            if (kotlin.math.abs(slot.labelView.textSize - targetLabelPx) > 0.25f) {
                slot.labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetLabelSp)
            }
            if (kotlin.math.abs(slot.valueView.textSize - targetValuePx) > 0.25f) {
                slot.valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetValueSp)
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!isHorizontalLayout()) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val maxW = maxWidthProvider().takeIf { it > 0 } ?: Int.MAX_VALUE
        selectAndApplyHorizontalFit(maxW)
        // Always measure single-line horizontal HUD content unconstrained first so a stale
        // shrunk WindowManager frame cannot clamp LinearLayout and clip the trailing chip (e.g. LOAD).
        val unspecifiedWidth = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        super.onMeasure(unspecifiedWidth, heightMeasureSpec)
        val naturalWidth = measuredWidth
        if (naturalWidth > maxW) {
            highWaterWidthPx = maxW
            super.onMeasure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.EXACTLY), heightMeasureSpec)
            return
        }
        if (naturalWidth > highWaterWidthPx) {
            highWaterWidthPx = naturalWidth
        }
        val targetWidth = highWaterWidthPx.coerceAtMost(maxW)
        if (targetWidth != naturalWidth) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(targetWidth, MeasureSpec.EXACTLY), heightMeasureSpec)
        }
    }

    private fun syncPreferredWindowWidth(forceNotify: Boolean) {
        if (!isHorizontalLayout()) {
            if (forceNotify || lastReportedWindowWidth != WindowManager.LayoutParams.WRAP_CONTENT) {
                lastReportedWindowWidth = WindowManager.LayoutParams.WRAP_CONTENT
                onPreferredWidthChanged(WindowManager.LayoutParams.WRAP_CONTENT)
            }
            return
        }
        val maxW = maxWidthProvider().takeIf { it > 0 } ?: Int.MAX_VALUE
        selectAndApplyHorizontalFit(maxW)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        super.onMeasure(unspecified, unspecified)
        val naturalWidth = measuredWidth
        val clampedNatural = naturalWidth.coerceAtMost(maxW)
        if (clampedNatural > highWaterWidthPx) {
            highWaterWidthPx = clampedNatural
        }
        val targetWidth = highWaterWidthPx.coerceAtMost(maxW).coerceAtLeast(1)
        if (forceNotify || targetWidth != lastReportedWindowWidth) {
            lastReportedWindowWidth = targetWidth
            onPreferredWidthChanged(targetWidth)
            requestLayout()
        }
    }

    fun render(chips: List<OverlayMetricsFormatter.MetricChip>, config: OverlayConfig) {
        currentConfig = config
        val displayChips = chips.ifEmpty {
            listOf(
                OverlayMetricsFormatter.MetricChip(
                    metric = OverlayMetric.BATTERY_POWER,
                    label = "EXYNOS",
                    value = "--",
                    tone = BatteryPowerTone.NORMAL,
                ),
            )
        }
        val nightMode = isSystemNightMode(context)
        val metricOrder = displayChips.map { it.metric }
        val textScaleBucket = (config.textScale * 100f).roundToInt()
        val nextKey = StructuralKey(
            layoutStyle = config.layoutStyle,
            labelStyle = config.labelStyle,
            surfaceTheme = config.surfaceTheme,
            textColorMode = config.textColorMode,
            backgroundAlphaBucket = (config.backgroundAlpha * 100f).roundToInt(),
            textScaleBucket = textScaleBucket,
            textShadow = config.textShadow,
            enableBlur = config.enableBlur,
            verticalAnchor = config.verticalAnchor,
            isNightMode = nightMode,
            metrics = metricOrder,
        )
        val nextSizeKey = SizeKey(
            layoutStyle = config.layoutStyle,
            labelStyle = config.labelStyle,
            textScaleBucket = textScaleBucket,
            surfaceTheme = config.surfaceTheme,
            verticalAnchor = config.verticalAnchor,
            metrics = metricOrder,
        )
        val sizeKeyChanged = nextSizeKey != currentSizeKey
        if (sizeKeyChanged) {
            currentSizeKey = nextSizeKey
            highWaterWidthPx = 0
            lastReportedWindowWidth = Int.MIN_VALUE
            appliedFitMode = HorizontalFitMode.NORMAL
            appliedFitScale = 1f
        }

        val rebuilt = nextKey != currentKey
        if (rebuilt) {
            rebuildHierarchy(displayChips, config, nightMode)
            currentKey = nextKey
        }

        val palette = resolvePalette(config, nightMode)
        val count = minOf(slots.size, displayChips.size)
        val anyLabelVisible = displayChips.any { it.label.isNotEmpty() }
        var textChanged = false
        for (i in 0 until count) {
            val slot = slots[i]
            val chip = displayChips[i]
            if (slot.lastLabel != chip.label) {
                slot.labelView.text = chip.label
                slot.labelView.visibility = when {
                    chip.label.isNotEmpty() -> View.VISIBLE
                    config.layoutStyle == OverlayLayoutStyle.MULTI_ROW_HUD && anyLabelVisible -> View.INVISIBLE
                    else -> View.GONE
                }
                slot.lastLabel = chip.label
                textMutationCount++
                textChanged = true
            }
            if (slot.lastValue != chip.value) {
                slot.valueView.text = chip.value
                slot.lastValue = chip.value
                textMutationCount++
                textChanged = true
            }
            val valueColor = palette.colorForTone(chip.tone)
            if (slot.lastValueColor != valueColor) {
                slot.valueView.setTextColor(valueColor)
                slot.lastValueColor = valueColor
                textMutationCount++
            }
        }
        if (sizeKeyChanged || rebuilt || textChanged) {
            syncPreferredWindowWidth(forceNotify = sizeKeyChanged)
        }
    }

    /**
     * Applies opt-in `BackgroundBlurDrawable` post-attach on API 31+ if cross-window blur
     * is enabled by the platform; otherwise keeps `LAYER_TYPE_SOFTWARE` for zero GPU cost.
     */
    fun applyBlurPostAttach(windowManager: WindowManager?) {
        val config = currentConfig
        if (!config.enableBlur || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            if (layerType != LAYER_TYPE_SOFTWARE) {
                setLayerType(LAYER_TYPE_SOFTWARE, null)
            }
            blurApplied = false
            return
        }
        val base = baseBackground ?: return
        val supported = runCatching { windowManager?.isCrossWindowBlurEnabled == true }.getOrDefault(false)
        if (!supported) {
            if (layerType != LAYER_TYPE_SOFTWARE) {
                setLayerType(LAYER_TYPE_SOFTWARE, null)
            }
            blurApplied = false
            return
        }
        if (blurApplied) return

        val blurDrawable = createBackgroundBlurDrawable(
            view = this,
            blurRadiusPx = dpToPx(BLUR_RADIUS_DP).roundToInt(),
            cornerRadiusPx = base.cornerRadius,
        )
        if (blurDrawable != null) {
            if (layerType != LAYER_TYPE_HARDWARE) {
                setLayerType(LAYER_TYPE_HARDWARE, null)
            }
            background = LayerDrawable(arrayOf(blurDrawable, base))
            blurApplied = true
        } else {
            if (layerType != LAYER_TYPE_SOFTWARE) {
                setLayerType(LAYER_TYPE_SOFTWARE, null)
            }
            blurApplied = false
        }
    }

    private fun rebuildHierarchy(
        chips: List<OverlayMetricsFormatter.MetricChip>,
        config: OverlayConfig,
        nightMode: Boolean,
    ) {
        rebuildCount++
        blurApplied = false
        removeAllViews()
        slots.clear()
        dividerViews.clear()
        spacerViews.clear()
        appliedFitMode = HorizontalFitMode.NORMAL
        appliedFitScale = 1f

        if (!config.enableBlur && layerType != LAYER_TYPE_SOFTWARE) {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        val palette = resolvePalette(config, nightMode)
        val baseDrawable = createSurfaceDrawable(config, palette)
        baseBackground = baseDrawable
        background = baseDrawable

        val scale = config.textScale.coerceIn(OverlayConfig.MIN_TEXT_SCALE, OverlayConfig.MAX_TEXT_SCALE)
        val isTopEdgeHorizontal = config.verticalAnchor == OverlayVerticalAnchor.TOP_EDGE &&
            isHorizontalLayout(config.layoutStyle)
        val isTransparentSurface = config.surfaceTheme == OverlaySurfaceTheme.TRANSPARENT
        val padH = dpToPx(
            when {
                isTopEdgeHorizontal && isTransparentSurface -> 4f * scale
                isTopEdgeHorizontal -> 6f * scale
                isTransparentSurface && isHorizontalLayout(config.layoutStyle) -> 5f * scale
                else -> 10f * scale
            },
        ).roundToInt()
        val padV = dpToPx(
            when {
                isTopEdgeHorizontal && isTransparentSurface -> 0f
                isTopEdgeHorizontal -> 1.5f
                isTransparentSurface && isHorizontalLayout(config.layoutStyle) -> 1.5f * scale
                config.layoutStyle == OverlayLayoutStyle.COMPACT_PILL -> 5f * scale
                config.layoutStyle == OverlayLayoutStyle.SINGLE_LINE_BAR -> 6f * scale
                else -> 7f * scale
            },
        ).roundToInt()
        setPadding(padH, padV, padH, padV)
        basePadHPx = padH

        when (config.layoutStyle) {
            OverlayLayoutStyle.COMPACT_PILL -> buildHorizontalChips(chips, config, palette, divider = false)
            OverlayLayoutStyle.SINGLE_LINE_BAR -> buildHorizontalChips(chips, config, palette, divider = true)
            OverlayLayoutStyle.MULTI_ROW_HUD -> buildVerticalHud(chips, config, palette)
            OverlayLayoutStyle.METRIC_GRID -> buildMetricGrid(chips, config, palette)
        }
    }

    private fun buildHorizontalChips(
        chips: List<OverlayMetricsFormatter.MetricChip>,
        config: OverlayConfig,
        palette: OverlayPalette,
        divider: Boolean,
    ) {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        val gapPx = dpToPx(
            when (config.labelStyle) {
                OverlayLabelStyle.MINIMAL -> if (divider) 4f else 5f
                OverlayLabelStyle.SHORT -> if (divider) 5.5f else 6.5f
                OverlayLabelStyle.FULL -> if (divider) 7f else 8f
            },
        ).roundToInt()
        val labelGapPx = dpToPx(
            when (config.labelStyle) {
                OverlayLabelStyle.MINIMAL -> 0.5f
                OverlayLabelStyle.SHORT -> 2f
                OverlayLabelStyle.FULL -> 3f
            },
        ).roundToInt()
        val dividerWPx = dpToPx(1f).roundToInt().coerceAtLeast(1)
        baseGapPx = gapPx
        baseLabelGapPx = labelGapPx
        baseDividerWidthPx = dividerWPx
        labelBaseSp = 9.5f
        valueBaseSp = 11.5f

        chips.forEachIndexed { index, chip ->
            if (index > 0) {
                if (divider) {
                    val line = View(context).apply {
                        setBackgroundColor(palette.dividerColor)
                    }
                    dividerViews.add(line)
                    val dividerScale = config.textScale.coerceIn(OverlayConfig.MIN_TEXT_SCALE, OverlayConfig.MAX_TEXT_SCALE)
                    addView(
                        line,
                        LayoutParams(dividerWPx, dpToPx((12f * dividerScale).coerceAtLeast(6f)).roundToInt()).apply {
                            marginStart = gapPx
                            marginEnd = gapPx
                        },
                    )
                } else {
                    val spacer = View(context)
                    spacerViews.add(spacer)
                    addView(spacer, LayoutParams(gapPx, 1))
                }
            }

            val labelView = createLabelView(config, palette, baseSp = 9.5f)
            val valueView = createValueView(config, palette, baseSp = 11.5f)
            addView(
                labelView,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = labelGapPx
                },
            )
            addView(valueView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            slots.add(ChipSlot(chip.metric, labelView, valueView))
        }
    }

    private fun buildVerticalHud(
        chips: List<OverlayMetricsFormatter.MetricChip>,
        config: OverlayConfig,
        palette: OverlayPalette,
    ) {
        orientation = VERTICAL
        gravity = Gravity.START
        val rowGapPx = dpToPx(3f).roundToInt()
        val colGapPx = dpToPx(10f).roundToInt()

        chips.forEachIndexed { index, chip ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val labelView = createLabelView(config, palette, baseSp = 9.5f)
            val valueView = createValueView(config, palette, baseSp = 11.5f).apply {
                gravity = Gravity.END
            }
            row.addView(
                labelView,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = colGapPx
                },
            )
            row.addView(valueView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (index > 0) topMargin = rowGapPx
                },
            )
            slots.add(ChipSlot(chip.metric, labelView, valueView))
        }
    }

    private fun buildMetricGrid(
        chips: List<OverlayMetricsFormatter.MetricChip>,
        config: OverlayConfig,
        palette: OverlayPalette,
    ) {
        orientation = VERTICAL
        gravity = Gravity.START
        val columns = if (chips.size <= 1) 1 else 2
        val rowGapPx = dpToPx(5f).roundToInt()
        val colGapPx = dpToPx(10f).roundToInt()

        val rows = chips.chunked(columns)
        rows.forEachIndexed { rowIdx, rowChips ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            rowChips.forEachIndexed { colIdx, chip ->
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.START
                }
                val labelView = createLabelView(config, palette, baseSp = 8.5f)
                val valueView = createValueView(config, palette, baseSp = 11.5f)
                cell.addView(labelView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                cell.addView(valueView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                row.addView(
                    cell,
                    LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx > 0) marginStart = colGapPx
                    },
                )
                slots.add(ChipSlot(chip.metric, labelView, valueView))
            }
            if (rowChips.size < columns) {
                row.addView(View(context), LayoutParams(0, 1, (columns - rowChips.size).toFloat()))
            }
            addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (rowIdx > 0) topMargin = rowGapPx
                },
            )
        }
    }

    private fun createLabelView(
        config: OverlayConfig,
        palette: OverlayPalette,
        baseSp: Float,
    ): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp * config.textScale)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        isSingleLine = true
        fontFeatureSettings = "tnum"
        setTextColor(palette.labelColor)
        applyShadow(this, config, palette.shadowColor)
    }

    private fun createValueView(
        config: OverlayConfig,
        palette: OverlayPalette,
        baseSp: Float,
    ): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp * config.textScale)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        isSingleLine = true
        fontFeatureSettings = "tnum"
        applyShadow(this, config, palette.shadowColor)
    }

    private fun applyShadow(view: TextView, config: OverlayConfig, shadowColor: Int) {
        if (config.textShadow) {
            view.setShadowLayer(dpToPx(1.5f), 0f, dpToPx(0.75f), shadowColor)
        } else {
            view.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        }
    }

    private fun createSurfaceDrawable(config: OverlayConfig, palette: OverlayPalette): GradientDrawable {
        val radiusPx = when (config.layoutStyle) {
            OverlayLayoutStyle.COMPACT_PILL -> dpToPx(999f)
            OverlayLayoutStyle.SINGLE_LINE_BAR -> dpToPx(10f)
            OverlayLayoutStyle.MULTI_ROW_HUD -> dpToPx(12f)
            OverlayLayoutStyle.METRIC_GRID -> dpToPx(12f)
        }
        val fillAlpha = if (config.surfaceTheme == OverlaySurfaceTheme.TRANSPARENT) {
            0
        } else {
            (config.backgroundAlpha.coerceIn(0f, 1f) * 255f).roundToInt()
        }
        val fillColor = Color.argb(
            fillAlpha,
            Color.red(palette.surfaceRgb),
            Color.green(palette.surfaceRgb),
            Color.blue(palette.surfaceRgb),
        )
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (fillAlpha > 20) {
                setStroke(dpToPx(0.75f).roundToInt().coerceAtLeast(1), palette.borderColor)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!currentConfig.touchInteractive) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startWindowX = currentWindowXProvider()
                startWindowY = currentWindowYProvider()
                lastReportedX = startWindowX
                lastReportedY = startWindowY
                dragging = false
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - downRawX).roundToInt()
                val dy = (event.rawY - downRawY).roundToInt()
                if (!dragging && (abs(dx) >= touchSlop || abs(dy) >= touchSlop)) {
                    dragging = true
                }
                if (dragging && !currentConfig.lockPosition) {
                    val (maxX, maxY) = maxBoundsProvider()
                    val clampedX = (startWindowX + dx).coerceIn(0, maxX.coerceAtLeast(0))
                    val clampedY = (startWindowY + dy).coerceIn(0, maxY.coerceAtLeast(0))
                    if (clampedX != lastReportedX || clampedY != lastReportedY) {
                        lastReportedX = clampedX
                        lastReportedY = clampedY
                        onDragMove(clampedX, clampedY)
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    if (!currentConfig.lockPosition) {
                        onDragEnd(lastReportedX, lastReportedY)
                    }
                } else {
                    onTap()
                }
                dragging = false
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (dragging && !currentConfig.lockPosition) {
                    onDragEnd(lastReportedX, lastReportedY)
                }
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dpToPx(dp: Float): Float = dp * resources.displayMetrics.density

    internal data class OverlayPalette(
        val surfaceRgb: Int,
        val isDarkSurface: Boolean,
        val labelColor: Int,
        val borderColor: Int,
        val dividerColor: Int,
        val shadowColor: Int,
        val normalColor: Int,
        val accentColor: Int,
        val successColor: Int,
        val warningColor: Int,
        val dangerColor: Int,
    ) {
        fun colorForTone(tone: BatteryPowerTone): Int = when (tone) {
            BatteryPowerTone.NORMAL -> normalColor
            BatteryPowerTone.ACCENT -> accentColor
            BatteryPowerTone.SUCCESS -> successColor
            BatteryPowerTone.WARNING -> warningColor
            BatteryPowerTone.DANGER -> dangerColor
        }
    }

    companion object {
        private const val TAG = "FloatingOverlayView"
        private const val BLUR_RADIUS_DP = 14f
        internal const val MIN_AUTO_FIT_SCALE = 0.72f
        private const val DEFAULT_SAFE_PASS_THROUGH_ALPHA = 0.8f
        internal const val WCAG_MIN_CONTRAST = 4.5f

        private const val DARK_SURFACE_RGB = 0xFF0D1117.toInt()
        private const val LIGHT_SURFACE_RGB = 0xFFF5F7FA.toInt()
        private const val ACCENT_DARK_RGB = 0xFF29B6F6.toInt()
        private const val ACCENT_LIGHT_RGB = 0xFF0288D1.toInt()

        internal fun resolveSafePassThroughAlpha(context: Context): Float {
            val raw = runCatching {
                val inputManager = context.getSystemService(InputManager::class.java)
                inputManager?.maximumObscuringOpacityForTouch ?: DEFAULT_SAFE_PASS_THROUGH_ALPHA
            }.getOrDefault(DEFAULT_SAFE_PASS_THROUGH_ALPHA)
            return if (raw.isFinite() && raw > 0.01f) {
                raw.coerceIn(0.01f, 1f)
            } else {
                DEFAULT_SAFE_PASS_THROUGH_ALPHA
            }
        }

        internal fun buildLayoutParams(
            context: Context,
            config: OverlayConfig,
            x: Int,
            y: Int,
        ): WindowManager.LayoutParams {
            val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

            val flags = if (config.touchInteractive) {
                baseFlags
            } else {
                baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }

            return WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                this.x = x
                this.y = y
                alpha = if (config.touchInteractive) 1f else resolveSafePassThroughAlpha(context)
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        internal fun isSystemNightMode(context: Context): Boolean {
            val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return uiMode == Configuration.UI_MODE_NIGHT_YES
        }

        internal fun resolvePalette(config: OverlayConfig, systemNightMode: Boolean): OverlayPalette {
            val isDarkSurface = when (config.surfaceTheme) {
                OverlaySurfaceTheme.DARK -> true
                OverlaySurfaceTheme.LIGHT -> false
                OverlaySurfaceTheme.AUTO -> systemNightMode
                OverlaySurfaceTheme.TRANSPARENT -> true
            }
            val surfaceRgb = if (isDarkSurface) DARK_SURFACE_RGB else LIGHT_SURFACE_RGB
            val borderColor = if (isDarkSurface) Color.argb(68, 255, 255, 255) else Color.argb(45, 0, 0, 0)
            val dividerColor = if (isDarkSurface) Color.argb(56, 255, 255, 255) else Color.argb(44, 0, 0, 0)
            val shadowColor = if (isDarkSurface) Color.argb(180, 0, 0, 0) else Color.argb(90, 0, 0, 0)

            val rawLabel = when (config.textColorMode) {
                OverlayTextColorMode.WHITE -> Color.argb(210, 255, 255, 255)
                OverlayTextColorMode.BLACK -> Color.argb(200, 18, 18, 18)
                OverlayTextColorMode.ACCENT -> if (isDarkSurface) 0xFF9ADCF8.toInt() else 0xFF016CA3.toInt()
                OverlayTextColorMode.AUTO -> if (isDarkSurface) 0xFF9AA4B2.toInt() else 0xFF525A65.toInt()
            }
            val labelColor = if (config.textColorMode == OverlayTextColorMode.AUTO) {
                ensureContrastInt(rawLabel, surfaceRgb, WCAG_MIN_CONTRAST)
            } else {
                rawLabel
            }

            return when (config.textColorMode) {
                OverlayTextColorMode.WHITE -> OverlayPalette(
                    surfaceRgb = surfaceRgb,
                    isDarkSurface = isDarkSurface,
                    labelColor = labelColor,
                    borderColor = borderColor,
                    dividerColor = dividerColor,
                    shadowColor = Color.argb(200, 0, 0, 0),
                    normalColor = Color.WHITE,
                    accentColor = Color.WHITE,
                    successColor = Color.WHITE,
                    warningColor = Color.WHITE,
                    dangerColor = Color.WHITE,
                )

                OverlayTextColorMode.BLACK -> OverlayPalette(
                    surfaceRgb = surfaceRgb,
                    isDarkSurface = isDarkSurface,
                    labelColor = labelColor,
                    borderColor = borderColor,
                    dividerColor = dividerColor,
                    shadowColor = Color.argb(100, 255, 255, 255),
                    normalColor = 0xFF111111.toInt(),
                    accentColor = 0xFF111111.toInt(),
                    successColor = 0xFF111111.toInt(),
                    warningColor = 0xFF111111.toInt(),
                    dangerColor = 0xFF111111.toInt(),
                )

                OverlayTextColorMode.ACCENT -> {
                    val accent = ensureContrastInt(
                        if (isDarkSurface) ACCENT_DARK_RGB else ACCENT_LIGHT_RGB,
                        surfaceRgb,
                        WCAG_MIN_CONTRAST,
                    )
                    OverlayPalette(
                        surfaceRgb = surfaceRgb,
                        isDarkSurface = isDarkSurface,
                        labelColor = ensureContrastInt(labelColor, surfaceRgb, WCAG_MIN_CONTRAST),
                        borderColor = borderColor,
                        dividerColor = dividerColor,
                        shadowColor = shadowColor,
                        normalColor = accent,
                        accentColor = accent,
                        successColor = accent,
                        warningColor = accent,
                        dangerColor = accent,
                    )
                }

                OverlayTextColorMode.AUTO -> {
                    val rawNormal = if (isDarkSurface) 0xFFF0F4F8.toInt() else 0xFF11161C.toInt()
                    val rawAccent = if (isDarkSurface) ACCENT_DARK_RGB else ACCENT_LIGHT_RGB
                    val rawSuccess = if (isDarkSurface) 0xFF81C784.toInt() else 0xFF2E7D32.toInt()
                    val rawWarning = if (isDarkSurface) 0xFFFFB74D.toInt() else 0xFFEF6C00.toInt()
                    val rawDanger = if (isDarkSurface) 0xFFE57373.toInt() else 0xFFD32F2F.toInt()
                    OverlayPalette(
                        surfaceRgb = surfaceRgb,
                        isDarkSurface = isDarkSurface,
                        labelColor = labelColor,
                        borderColor = borderColor,
                        dividerColor = dividerColor,
                        shadowColor = shadowColor,
                        normalColor = ensureContrastInt(rawNormal, surfaceRgb, WCAG_MIN_CONTRAST),
                        accentColor = ensureContrastInt(rawAccent, surfaceRgb, WCAG_MIN_CONTRAST),
                        successColor = ensureContrastInt(rawSuccess, surfaceRgb, WCAG_MIN_CONTRAST),
                        warningColor = ensureContrastInt(rawWarning, surfaceRgb, WCAG_MIN_CONTRAST),
                        dangerColor = ensureContrastInt(rawDanger, surfaceRgb, WCAG_MIN_CONTRAST),
                    )
                }
            }
        }

        internal fun contrastRatioInt(fg: Int, bg: Int): Float {
            val l1 = relativeLuminance(fg)
            val l2 = relativeLuminance(bg)
            val lighter = maxOf(l1, l2)
            val darker = minOf(l1, l2)
            return ((lighter + 0.05) / (darker + 0.05)).toFloat()
        }

        internal fun ensureContrastInt(fg: Int, bg: Int, minRatio: Float = WCAG_MIN_CONTRAST): Int {
            val opaqueFg = Color.rgb(Color.red(fg), Color.green(fg), Color.blue(fg))
            val opaqueBg = Color.rgb(Color.red(bg), Color.green(bg), Color.blue(bg))
            if (contrastRatioInt(opaqueFg, opaqueBg) >= minRatio) return opaqueFg

            val target = if (relativeLuminance(opaqueBg) < 0.5) Color.WHITE else Color.BLACK
            if (contrastRatioInt(target, opaqueBg) < minRatio) return target

            var lo = 0f
            var hi = 1f
            var best = target
            repeat(12) {
                val mid = (lo + hi) * 0.5f
                val candidate = lerpRgb(opaqueFg, target, mid)
                if (contrastRatioInt(candidate, opaqueBg) >= minRatio) {
                    best = candidate
                    hi = mid
                } else {
                    lo = mid
                }
            }
            return best
        }

        private fun relativeLuminance(color: Int): Double {
            val r = linearizeChannel(Color.red(color) / 255.0)
            val g = linearizeChannel(Color.green(color) / 255.0)
            val b = linearizeChannel(Color.blue(color) / 255.0)
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }

        private fun linearizeChannel(v: Double): Double =
            if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)

        private fun lerpRgb(a: Int, b: Int, t: Float): Int {
            val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * t).roundToInt().coerceIn(0, 255)
            val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * t).roundToInt().coerceIn(0, 255)
            val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).roundToInt().coerceIn(0, 255)
            return Color.rgb(r, g, bl)
        }

        private fun createBackgroundBlurDrawable(
            view: View,
            blurRadiusPx: Int,
            cornerRadiusPx: Float,
        ): Drawable? = try {
            val viewRoot = View::class.java
                .getMethod("getViewRootImpl")
                .invoke(view) ?: return null
            val drawable = viewRoot.javaClass
                .getMethod("createBackgroundBlurDrawable")
                .invoke(viewRoot) as? Drawable ?: return null
            drawable.javaClass
                .getMethod("setBlurRadius", Int::class.javaPrimitiveType)
                .invoke(drawable, blurRadiusPx)
            drawable.javaClass
                .getMethod("setCornerRadius", Float::class.javaPrimitiveType)
                .invoke(drawable, cornerRadiusPx)
            drawable.javaClass
                .getMethod("setColor", Int::class.javaPrimitiveType)
                .invoke(drawable, Color.TRANSPARENT)
            drawable
        } catch (t: Throwable) {
            Log.w(TAG, "Cross-window background blur unavailable: ${t.message}")
            null
        }
    }
}
