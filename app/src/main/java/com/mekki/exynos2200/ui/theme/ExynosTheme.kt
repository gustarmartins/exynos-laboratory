package com.mekki.exynos2200.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

data class ExynosColors(
    val accent: Color,
    val onAccent: Color,
    val accentContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val success: Color,
    val pending: Color,
    val muted: Color,
    val mutedAlt: Color,
    val ice: Color,
    val cardBg: Color,
    val danger: Color,
)

val ExynosColorsDark = ExynosColors(
    accent = Color(0xFF29B6F6),
    onAccent = Color.Black,
    accentContainer = Color(0xFF29B6F6).copy(alpha = 0.12f),
    warning = Color(0xFFFFB74D),
    onWarning = Color.Black,
    warningContainer = Color(0xFFFFB74D).copy(alpha = 0.15f),
    success = Color(0xFF81C784),
    pending = Color(0xFFFFF176),
    muted = Color(0xFF8B949E),
    mutedAlt = Color(0xFF6E7681),
    ice = Color(0xFFB3E5FC),
    cardBg = Color(0xFF161B22),
    danger = Color(0xFFE57373),
)

val ExynosColorsLight = ExynosColors(
    accent = Color(0xFF0288D1),
    onAccent = Color.White,
    accentContainer = Color(0xFF0288D1).copy(alpha = 0.12f),
    warning = Color(0xFFEF6C00),
    onWarning = Color.White,
    warningContainer = Color(0xFFEF6C00).copy(alpha = 0.12f),
    success = Color(0xFF2E7D32),
    pending = Color(0xFFF9A825),
    muted = Color(0xFF5F6368),
    mutedAlt = Color(0xFF80868B),
    ice = Color(0xFF0277BD),
    cardBg = Color(0xFFF1F3F4),
    danger = Color(0xFFD32F2F),
)

val LocalExynosColors = staticCompositionLocalOf { ExynosColorsDark }
val LocalExynosFills = staticCompositionLocalOf { ExynosColorsDark }

private fun ExynosColors.contrastClampedFor(surface: Color): ExynosColors = copy(
    accent = accent.ensureContrast(surface, ContrastBody),
    warning = warning.ensureContrast(surface, ContrastBody),
    success = success.ensureContrast(surface, ContrastBody),
    pending = pending.ensureContrast(surface, ContrastBody),
    ice = ice.ensureContrast(surface, ContrastBody),
    danger = danger.ensureContrast(surface, ContrastBody),
    muted = muted.ensureContrast(surface, ContrastLarge),
    mutedAlt = mutedAlt.ensureContrast(surface, ContrastLarge),
)

val ExynosDarkScheme = darkColorScheme(
    primary = Color(0xFF29B6F6),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF29B6F6).copy(alpha = 0.15f),
    onPrimaryContainer = Color(0xFFB3E5FC),
    secondary = Color(0xFFB3E5FC),
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFFB3E5FC).copy(alpha = 0.12f),
    onSecondaryContainer = Color(0xFFE0E0E0),
    tertiary = Color(0xFFFFB74D),
    onTertiary = Color.Black,
    tertiaryContainer = Color(0xFFFFB74D).copy(alpha = 0.15f),
    onTertiaryContainer = Color(0xFFFFE0B2),
    background = Color(0xFF000000),
    surface = Color(0xFF0D1117),
    surfaceVariant = Color(0xFF161B22),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF161B22),
    surfaceContainer = Color(0xFF1C2128),
    surfaceContainerHigh = Color(0xFF21262D),
    surfaceContainerHighest = Color(0xFF2D333B),
    onBackground = Color(0xFFF5F5F5),
    onSurface = Color(0xFFE0E0E0),
    onSurfaceVariant = Color(0xFFBDBDBD),
    error = Color(0xFFE57373),
    onError = Color.Black,
    errorContainer = Color(0xFFE57373).copy(alpha = 0.15f),
    onErrorContainer = Color(0xFFFFCDD2),
    outline = Color(0xFF8B949E).copy(alpha = 0.4f),
    outlineVariant = Color(0xFF6E7681).copy(alpha = 0.3f),
    inverseSurface = Color(0xFFE0E0E0),
    inverseOnSurface = Color(0xFF0D1117),
    inversePrimary = Color(0xFF0277BD),
)

val ExynosLightScheme = lightColorScheme(
    primary = Color(0xFF0277BD),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB3E5FC),
    onPrimaryContainer = Color(0xFF01579B),
    secondary = Color(0xFF0288D1),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCDE9FB),
    onSecondaryContainer = Color(0xFF01579B),
    tertiary = Color(0xFFEF6C00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE0B2),
    onTertiaryContainer = Color(0xFFE65100),
    background = Color(0xFFFCFCFF),
    surface = Color(0xFFFCFCFF),
    surfaceVariant = Color(0xFFDFE3EB),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F4F9),
    surfaceContainer = Color(0xFFEDEEF3),
    surfaceContainerHigh = Color(0xFFE7E8ED),
    surfaceContainerHighest = Color(0xFFE1E2E8),
    onBackground = Color(0xFF1A1C1E),
    onSurface = Color(0xFF1A1C1E),
    onSurfaceVariant = Color(0xFF43474E),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF73777F),
    outlineVariant = Color(0xFFC3C7CF),
    inverseSurface = Color(0xFF2F3033),
    inverseOnSurface = Color(0xFFF1F0F4),
    inversePrimary = Color(0xFF7FD0FF),
)

@Composable
fun resolveDarkTheme(mode: ThemeMode = ThemeController.mode): Boolean = when (mode) {
    ThemeMode.AUTO -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
fun ExynosTheme(
    themeMode: ThemeMode = ThemeController.mode,
    dynamicColor: Boolean = ThemeController.dynamicColor,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val dark = resolveDarkTheme(themeMode)
    val useDynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val scheme = when {
        useDynamic && dark -> dynamicDarkColorScheme(context)
        useDynamic && !dark -> dynamicLightColorScheme(context)
        dark -> ExynosDarkScheme
        else -> ExynosLightScheme
    }
    val rawColors = if (dark) ExynosColorsDark else ExynosColorsLight
    val clamped = remember(rawColors, scheme.surface) { rawColors.contrastClampedFor(scheme.surface) }

    CompositionLocalProvider(
        LocalExynosColors provides clamped,
        LocalExynosFills provides rawColors,
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
