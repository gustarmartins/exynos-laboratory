package com.mekki.exynos2200.ui.theme

import com.mekki.exynos2200.R
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

enum class ThemeMode { AUTO, LIGHT, DARK }

enum class PollingInterval(val millis: Long, @androidx.annotation.StringRes val labelRes: Int) {
    FAST(250L, R.string.poll_250ms),
    SMOOTH(500L, R.string.poll_500ms),
    BALANCED(1000L, R.string.poll_1s),
    ECO(2000L, R.string.poll_2s),
    ;

    companion object {
        fun fromMillis(ms: Long): PollingInterval =
            entries.firstOrNull { it.millis == ms } ?: BALANCED
    }
}

object ThemeController {
    private const val FILE = "exynos2200_prefs"
    private const val KEY_MODE = "theme_mode"
    private const val KEY_DYNAMIC = "theme_dynamic_color"
    private const val KEY_POLLING_MS = "polling_interval_ms"

    var mode by mutableStateOf(ThemeMode.AUTO)
        private set
    var dynamicColor by mutableStateOf(true)
        private set
    var pollingInterval by mutableStateOf(PollingInterval.BALANCED)
        private set

    private var loaded = false

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        mode = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_MODE, ThemeMode.AUTO.name)!!)
        }.getOrDefault(ThemeMode.AUTO)
        dynamicColor = prefs.getBoolean(KEY_DYNAMIC, true)
        pollingInterval = PollingInterval.fromMillis(
            prefs.getLong(KEY_POLLING_MS, PollingInterval.BALANCED.millis),
        )
        loaded = true
    }

    @Synchronized
    fun setMode(context: Context, value: ThemeMode) {
        mode = value
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit { putString(KEY_MODE, value.name) }
    }

    @Synchronized
    fun setDynamicColor(context: Context, value: Boolean) {
        dynamicColor = value
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_DYNAMIC, value) }
    }

    @Synchronized
    fun setPollingInterval(context: Context, value: PollingInterval) {
        pollingInterval = value
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit { putLong(KEY_POLLING_MS, value.millis) }
    }
}
