package com.mekki.exynos2200.perf

import android.content.Context

/**
 * Limits written without the module. The kernel does not say who set a limit, so this note tells a
 * limit from Tweaks apart from stock. It counts only for the boot it was written in.
 */
class DirectClocks(context: Context) {
    private val prefs = context.getSharedPreferences("direct_clocks", Context.MODE_PRIVATE)

    fun limits(boot: String): Map<String, Long> =
        if (boot.isBlank() || prefs.getString(BOOT, null) != boot) emptyMap()
        else prefs.all.mapNotNull { (key, value) -> (value as? Long)?.let { key to it } }.toMap()

    /** A null value means the limit was removed. */
    fun record(boot: String, changes: Map<String, Long?>) {
        if (boot.isBlank() || changes.isEmpty()) return
        val next = limits(boot) + changes
        prefs.edit().clear().putString(BOOT, boot).apply {
            next.forEach { (key, value) -> if (value != null) putLong(key, value) }
        }.apply()
    }

    companion object {
        private const val BOOT = "boot"
        const val GPU_MIN = "gpu.min"
        const val GPU_MAX = "gpu.max"
    }
}
