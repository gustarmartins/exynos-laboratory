package com.mekki.exynos2200.overlay

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object OverlayPreferences {
    private const val FILE = "exynos2200_overlay_prefs"

    private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
    private const val KEY_NOTIFICATION_STYLE = "notification_style"
    private const val KEY_LAYOUT_STYLE = "layout_style"
    private const val KEY_LABEL_STYLE = "overlay_label_style"
    private const val KEY_OVERLAY_METRICS = "enabled_overlay_metrics"
    private const val KEY_NOTIFICATION_METRICS = "enabled_notification_metrics"
    private const val KEY_CHIP_METRICS = "enabled_chip_metrics"
    private const val KEY_LIVE_CHIP_SIZE = "live_chip_size"
    private const val KEY_POLL_INTERVAL_MS = "poll_interval_ms"
    private const val KEY_NOTIFICATION_MIN_INTERVAL_MS = "notification_min_interval_ms"
    private const val KEY_SURFACE_THEME = "surface_theme"
    private const val KEY_TEXT_COLOR_MODE = "text_color_mode"
    private const val KEY_BACKGROUND_ALPHA = "background_alpha"
    private const val KEY_TEXT_SCALE = "text_scale"
    private const val KEY_TEXT_SHADOW = "text_shadow"
    private const val KEY_ENABLE_BLUR = "enable_blur"
    private const val KEY_TOUCH_INTERACTIVE = "touch_interactive"
    private const val KEY_LOCK_POSITION = "lock_position"
    private const val KEY_PAUSE_WHEN_SCREEN_OFF = "pause_when_screen_off"
    private const val KEY_OLED_PIXEL_SHIFT = "oled_pixel_shift"
    private const val KEY_PORTRAIT_X = "portrait_x"
    private const val KEY_PORTRAIT_Y = "portrait_y"
    private const val KEY_LANDSCAPE_X = "landscape_x"
    private const val KEY_LANDSCAPE_Y = "landscape_y"
    private const val KEY_HORIZONTAL_ALIGNMENT = "horizontal_alignment"
    private const val KEY_VERTICAL_ANCHOR = "vertical_anchor"

    private val lock = Any()
    private var stateFlow: MutableStateFlow<OverlayConfig>? = null
    private var lastPositionPersistMs: Long = 0L

    fun observe(context: Context): StateFlow<OverlayConfig> = ensureState(context).asStateFlow()

    fun current(context: Context): OverlayConfig = ensureState(context).value

    fun update(context: Context, transform: (OverlayConfig) -> OverlayConfig): OverlayConfig {
        val app = context.applicationContext ?: context
        synchronized(lock) {
            val flow = ensureStateLocked(app)
            val prev = flow.value
            val next = transform(prev).sanitized()
            if (next != prev) {
                writePrefs(prefs(app), next)
                flow.value = next
            }
            return next
        }
    }

    fun resetPosition(context: Context): OverlayConfig {
        val defaults = OverlayConfig()
        return update(context) { config ->
            config.copy(
                portraitX = defaults.portraitX,
                portraitY = defaults.portraitY,
                landscapeX = defaults.landscapeX,
                landscapeY = defaults.landscapeY,
                horizontalAlignment = defaults.horizontalAlignment,
                verticalAnchor = defaults.verticalAnchor,
            )
        }
    }

    /**
     * Cryo dirty-check position persistence: updates the in-memory [StateFlow] immediately
     * when coordinates change, and avoids redundant SharedPreferences writes when values
     * have not actually changed (or within the dirty window unless [force] is true).
     */
    internal fun updatePositionIfDirty(
        context: Context,
        isLandscape: Boolean,
        x: Int,
        y: Int,
        force: Boolean = true,
        nowMs: Long = System.nanoTime() / 1_000_000L,
    ): OverlayConfig {
        val app = context.applicationContext ?: context
        synchronized(lock) {
            val flow = ensureStateLocked(app)
            val prev = flow.value
            val same = if (isLandscape) {
                prev.landscapeX == x && prev.landscapeY == y
            } else {
                prev.portraitX == x && prev.portraitY == y
            }
            if (same) return prev

            val next = if (isLandscape) {
                prev.copy(landscapeX = x, landscapeY = y)
            } else {
                prev.copy(portraitX = x, portraitY = y)
            }
            flow.value = next
            if (force || (nowMs - lastPositionPersistMs) >= 60_000L) {
                prefs(app).edit {
                    if (isLandscape) {
                        putInt(KEY_LANDSCAPE_X, x)
                        putInt(KEY_LANDSCAPE_Y, y)
                    } else {
                        putInt(KEY_PORTRAIT_X, x)
                        putInt(KEY_PORTRAIT_Y, y)
                    }
                }
                lastPositionPersistMs = nowMs
            }
            return next
        }
    }

    internal fun resetForTests() {
        synchronized(lock) {
            stateFlow = null
            lastPositionPersistMs = 0L
        }
    }

    private fun ensureState(context: Context): MutableStateFlow<OverlayConfig> {
        val app = context.applicationContext ?: context
        synchronized(lock) {
            return ensureStateLocked(app)
        }
    }

    private fun ensureStateLocked(app: Context): MutableStateFlow<OverlayConfig> {
        stateFlow?.let { return it }
        val loaded = readPrefs(prefs(app))
        val created = MutableStateFlow(loaded)
        stateFlow = created
        return created
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun readPrefs(prefs: SharedPreferences): OverlayConfig {
        val d = OverlayConfig()
        return OverlayConfig(
            overlayEnabled = prefs.getBoolean(KEY_OVERLAY_ENABLED, d.overlayEnabled),
            notificationStyle = parseEnum(prefs.getString(KEY_NOTIFICATION_STYLE, null), d.notificationStyle),
            layoutStyle = parseEnum(prefs.getString(KEY_LAYOUT_STYLE, null), d.layoutStyle),
            labelStyle = parseEnum(prefs.getString(KEY_LABEL_STYLE, null), d.labelStyle),
            enabledOverlayMetrics = readMetricSet(prefs, KEY_OVERLAY_METRICS, d.enabledOverlayMetrics),
            enabledNotificationMetrics = readMetricSet(prefs, KEY_NOTIFICATION_METRICS, d.enabledNotificationMetrics),
            enabledChipMetrics = readMetricSet(prefs, KEY_CHIP_METRICS, d.enabledChipMetrics),
            liveChipSize = parseEnum(prefs.getString(KEY_LIVE_CHIP_SIZE, null), d.liveChipSize),
            pollIntervalMs = prefs.getInt(KEY_POLL_INTERVAL_MS, d.pollIntervalMs),
            notificationMinIntervalMs = prefs.getInt(
                KEY_NOTIFICATION_MIN_INTERVAL_MS,
                d.notificationMinIntervalMs,
            ),
            surfaceTheme = parseEnum(prefs.getString(KEY_SURFACE_THEME, null), d.surfaceTheme),
            textColorMode = parseEnum(prefs.getString(KEY_TEXT_COLOR_MODE, null), d.textColorMode),
            backgroundAlpha = prefs.getFloat(KEY_BACKGROUND_ALPHA, d.backgroundAlpha),
            textScale = prefs.getFloat(KEY_TEXT_SCALE, d.textScale),
            textShadow = prefs.getBoolean(KEY_TEXT_SHADOW, d.textShadow),
            enableBlur = prefs.getBoolean(KEY_ENABLE_BLUR, d.enableBlur),
            touchInteractive = prefs.getBoolean(KEY_TOUCH_INTERACTIVE, d.touchInteractive),
            lockPosition = prefs.getBoolean(KEY_LOCK_POSITION, d.lockPosition),
            pauseWhenScreenOff = prefs.getBoolean(KEY_PAUSE_WHEN_SCREEN_OFF, d.pauseWhenScreenOff),
            oledPixelShift = prefs.getBoolean(KEY_OLED_PIXEL_SHIFT, d.oledPixelShift),
            portraitX = prefs.getInt(KEY_PORTRAIT_X, d.portraitX),
            portraitY = prefs.getInt(KEY_PORTRAIT_Y, d.portraitY),
            landscapeX = prefs.getInt(KEY_LANDSCAPE_X, d.landscapeX),
            landscapeY = prefs.getInt(KEY_LANDSCAPE_Y, d.landscapeY),
            horizontalAlignment = parseEnum(prefs.getString(KEY_HORIZONTAL_ALIGNMENT, null), d.horizontalAlignment),
            verticalAnchor = parseEnum(prefs.getString(KEY_VERTICAL_ANCHOR, null), d.verticalAnchor),
        ).sanitized()
    }

    private fun writePrefs(prefs: SharedPreferences, config: OverlayConfig) {
        prefs.edit {
            putBoolean(KEY_OVERLAY_ENABLED, config.overlayEnabled)
            putString(KEY_NOTIFICATION_STYLE, config.notificationStyle.name)
            putString(KEY_LAYOUT_STYLE, config.layoutStyle.name)
            putString(KEY_LABEL_STYLE, config.labelStyle.name)
            putString(KEY_OVERLAY_METRICS, encodeMetricSet(config.enabledOverlayMetrics))
            putString(KEY_NOTIFICATION_METRICS, encodeMetricSet(config.enabledNotificationMetrics))
            putString(KEY_CHIP_METRICS, encodeMetricSet(config.enabledChipMetrics))
            putString(KEY_LIVE_CHIP_SIZE, config.liveChipSize.name)
            putInt(KEY_POLL_INTERVAL_MS, config.pollIntervalMs)
            putInt(KEY_NOTIFICATION_MIN_INTERVAL_MS, config.notificationMinIntervalMs)
            putString(KEY_SURFACE_THEME, config.surfaceTheme.name)
            putString(KEY_TEXT_COLOR_MODE, config.textColorMode.name)
            putFloat(KEY_BACKGROUND_ALPHA, config.backgroundAlpha)
            putFloat(KEY_TEXT_SCALE, config.textScale)
            putBoolean(KEY_TEXT_SHADOW, config.textShadow)
            putBoolean(KEY_ENABLE_BLUR, config.enableBlur)
            putBoolean(KEY_TOUCH_INTERACTIVE, config.touchInteractive)
            putBoolean(KEY_LOCK_POSITION, config.lockPosition)
            putBoolean(KEY_PAUSE_WHEN_SCREEN_OFF, config.pauseWhenScreenOff)
            putBoolean(KEY_OLED_PIXEL_SHIFT, config.oledPixelShift)
            putInt(KEY_PORTRAIT_X, config.portraitX)
            putInt(KEY_PORTRAIT_Y, config.portraitY)
            putInt(KEY_LANDSCAPE_X, config.landscapeX)
            putInt(KEY_LANDSCAPE_Y, config.landscapeY)
            putString(KEY_HORIZONTAL_ALIGNMENT, config.horizontalAlignment.name)
            putString(KEY_VERTICAL_ANCHOR, config.verticalAnchor.name)
        }
    }

    private fun encodeMetricSet(metrics: Set<OverlayMetric>): String =
        OverlayMetric.entries.filter { it in metrics }.joinToString(",") { it.name }

    private fun readMetricSet(
        prefs: SharedPreferences,
        key: String,
        default: Set<OverlayMetric>,
    ): Set<OverlayMetric> {
        if (!prefs.contains(key)) return default
        val raw = prefs.getString(key, null) ?: return default
        if (raw.isBlank()) return emptySet()
        val parsed = LinkedHashSet<OverlayMetric>()
        for (token in raw.split(',')) {
            val trimmed = token.trim()
            if (trimmed.isEmpty()) continue
            runCatching { OverlayMetric.valueOf(trimmed) }.getOrNull()?.let(parsed::add)
        }
        return parsed
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
    }
}
