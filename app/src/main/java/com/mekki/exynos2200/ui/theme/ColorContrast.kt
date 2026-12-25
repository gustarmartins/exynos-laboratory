package com.mekki.exynos2200.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

const val ContrastBody = 4.5f
const val ContrastLarge = 3.0f

fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    val lighter = maxOf(la, lb)
    val darker = minOf(la, lb)
    return (lighter + 0.05f) / (darker + 0.05f)
}

fun Color.ensureContrast(background: Color, minRatio: Float = ContrastBody): Color {
    val flat = if (alpha < 1f) compositeOver(background) else this
    if (contrastRatio(flat, background) >= minRatio) return flat

    val target = if (background.luminance() < 0.5f) Color.White else Color.Black
    if (contrastRatio(target, background) < minRatio) return target

    var lo = 0f
    var hi = 1f
    var result = target
    repeat(12) {
        val mid = (lo + hi) / 2f
        val candidate = lerp(flat, target, mid)
        if (contrastRatio(candidate, background) >= minRatio) {
            result = candidate
            hi = mid
        } else {
            lo = mid
        }
    }
    return result
}

@Composable
fun readableAccent(
    accent: Color,
    on: Color = MaterialTheme.colorScheme.surface,
    minRatio: Float = ContrastBody,
): Color = accent.ensureContrast(on, minRatio)
