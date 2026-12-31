package com.mekki.exynos2200.gos

import androidx.annotation.StringRes
import com.mekki.exynos2200.R

enum class GosSiopMode(
    val wireValue: Int,
    @StringRes val labelRes: Int,
    @StringRes val shortLabelRes: Int,
    @StringRes val summaryRes: Int,
) {
    BATTERY_SAVER(-1, R.string.gos_mode_battery, R.string.gos_mode_battery_short, R.string.gos_mode_battery_summary),
    BALANCED(0, R.string.gos_mode_balanced, R.string.gos_mode_balanced_short, R.string.gos_mode_balanced_summary),
    PERFORMANCE(1, R.string.gos_mode_performance, R.string.gos_mode_performance_short, R.string.gos_mode_performance_summary),
    ;

    companion object {
        fun fromWire(value: Int?): GosSiopMode = when (value) {
            -1 -> BATTERY_SAVER
            0 -> BALANCED
            else -> PERFORMANCE
        }
    }
}

enum class GosAutoTempMode(
    val wireValue: Int,
    @StringRes val labelRes: Int,
) {
    OFF(0, R.string.gos_auto_temp_off),
    BRIGHTNESS(1, R.string.gos_auto_temp_brightness),
    VOLUME(2, R.string.gos_auto_temp_volume),
    BOTH(3, R.string.gos_auto_temp_both),
    ;

    companion object {
        fun fromWire(value: Int?): GosAutoTempMode = entries.firstOrNull { it.wireValue == value } ?: OFF
    }
}

data class GosFeatureFlag(
    val name: String,
    val available: Boolean,
    val forced: Boolean,
    val inherited: Boolean,
    val enabledByServer: Boolean,
    val enabledByUser: Boolean,
) {
    val effectiveEnabled: Boolean
        get() = when {
            !available -> false
            forced -> enabledByServer
            inherited -> enabledByUser
            else -> enabledByUser
        }
}

data class GosGlobalState(
    val siopMode: GosSiopMode = GosSiopMode.PERFORMANCE,
    val performanceMode: Int = 1,
    val allowMoreHeatValue: Int = 0,
    val secureAllowMoreHeatValue: Int? = null,
    val allowMoreHeatAvailable: Boolean = false,
    val customResolutionMode: Int = 1,
    val customDss: Float = 100f,
    val eachModeDss: List<Float> = emptyList(),
    val customDfsMode: Int = 1,
    val customDfs: Float = 120f,
    val eachModeDfs: List<Float> = emptyList(),
    val ipmEnabled: Boolean = false,
    val ipmForced: Boolean = false,
    val ipmTargetTempDeciC: Int? = null,
    val autoTempControl: GosAutoTempMode = GosAutoTempMode.OFF,
    val deviceName: String = "",
    val featureFlags: Map<String, GosFeatureFlag> = emptyMap(),
) {
    /** Effective +°C*10 headroom across Global DB and Settings.Secure (Game Booster writes the latter). */
    val effectiveAllowMoreHeatValue: Int
        get() = maxOf(allowMoreHeatValue, secureAllowMoreHeatValue ?: 0)
    val allowMoreHeatEnabled: Boolean get() = effectiveAllowMoreHeatValue > 0
}

data class GosGamePolicy(
    val packageName: String,
    val appLabel: String = packageName,
    val defaultDss: Float = 100f,
    val customDss: Float = 100f,
    val liveGameManagerDss: Float? = null,
    val resolutionMode: Int = 1,
    val resolutionUsingPkgValue: Boolean = false,
    val defaultDfs: Float = 120f,
    val customDfs: Float = 120f,
    val dfsMode: Int = 1,
    val dfsUsingPkgValue: Boolean = false,
    val customSiopMode: GosSiopMode = GosSiopMode.PERFORMANCE,
    val siopUsingPkgValue: Boolean = false,
    val packagePerformanceMode: Int = 1,
    val gfiUsingPkgValue: Boolean = false,
    val gfiEnabled: Boolean = false,
    val allowMoreHeatValue: Int = 0,
    val cpuMaxLevel: Int = 4,
    val gpuMaxLevel: Int = 4,
    val eachModeTargetShortSide: String = "",
) {
    /**
     * Effective render resolution percentage (1..100). Prefers live GameManagerService DSS when
     * active (ground truth applied to the window surface), otherwise falls back to GOS policy.
     */
    val effectiveDssPercent: Float
        get() = when {
            liveGameManagerDss != null && liveGameManagerDss in 1f..100f -> liveGameManagerDss
            resolutionUsingPkgValue && resolutionMode == 4 && customDss in 1f..100f -> customDss
            defaultDss in 1f..100f -> defaultDss
            else -> 100f
        }

    /** True when Samsung's downward DFS FPS limiter is turned ON for this game. */
    val isDfsLimiterActive: Boolean get() = dfsUsingPkgValue && dfsMode == 4

    /**
     * Samsung's DFS limiter maxes out at 60 FPS in Game Booster; setting customDfsMode=4 with >60
     * causes Game Booster to tick the FPS cap box and clamp the game down to 60 FPS.
     */
    val isMisconfiguredDfs120: Boolean get() = isDfsLimiterActive && customDfs > 60.5f

    val effectiveFpsCap: Float
        get() = when {
            isMisconfiguredDfs120 -> 60f
            isDfsLimiterActive && customDfs in 1f..120f -> customDfs
            defaultDfs in 1f..120f -> defaultDfs
            else -> 120f
        }

    val isDownscaled: Boolean get() = effectiveDssPercent < 99.5f
    /** True when Samsung GOS's default server policy silently downscales the game (not user-chosen). */
    val isGosForcedDownscale: Boolean get() = isDownscaled && !resolutionUsingPkgValue
    /** True when the user explicitly configured a custom resolution below 100%. */
    val isUserCustomDownscale: Boolean get() = isDownscaled && resolutionUsingPkgValue
    val isFpsCapped: Boolean get() = isDfsLimiterActive || effectiveFpsCap < 119.5f
}

data class GosUiState(
    val supported: Boolean = false,
    val installed: Boolean = false,
    val enabled: Boolean = false,
    val versionName: String? = null,
    val loading: Boolean = false,
    val loadedOnce: Boolean = false,
    val global: GosGlobalState? = null,
    val games: List<GosGamePolicy> = emptyList(),
    val error: String? = null,
    val savedPrefs: GosSavedPrefs = GosSavedPrefs(),
) {
    val downscaledCount: Int get() = games.count { it.isGosForcedDownscale }
    val fpsCappedCount: Int get() = games.count { it.isFpsCapped }
}

internal fun mergeGosRead(previous: GosUiState, next: GosUiState): GosUiState {
    val preservePrior = next.error != null && next.global == null && previous.global != null
    return next.copy(
        loading = false,
        global = if (preservePrior) previous.global else next.global,
        games = if (preservePrior) previous.games else next.games,
        savedPrefs = previous.savedPrefs,
    )
}
