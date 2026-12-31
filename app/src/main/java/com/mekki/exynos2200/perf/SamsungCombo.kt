package com.mekki.exynos2200.perf

/** One-line hint under the Samsung performance chips. */
internal object SamsungCombo {
    /** [works]: SDHMS acts on Processing speed. [exynosModes]: the kernel has Samsung's emstune modes. */
    fun hint(light: Boolean?, level: SamsungProcessingLevel?, works: Boolean, exynosModes: Boolean): String? {
        if (light == null || level == null) return null
        val profile = if (light) "Light applies." else "Standard profile."
        val speed = when {
            level == SamsungProcessingLevel.OPTIMIZED -> "Speed stays at Samsung's default."
            !works && level == SamsungProcessingLevel.HIGH -> "High is saved, but this firmware ignores it."
            !works -> "Maximum is saved, but this firmware ignores it."
            level == SamsungProcessingLevel.HIGH && exynosModes ->
                "High mode stays active even as the phone warms, pausing only during camera or video playback."
            level == SamsungProcessingLevel.HIGH -> "High changes nothing on this chip. Only Maximum does."
            exynosModes -> "Stronger Performance mode while cool, dropping back to Normal once Samsung's skin-heat limit trips (raising Samsung heat limits delays this cutoff)."
            else -> "Maximum boosts the app on screen more while cool, stepping down once Samsung's skin-heat limit trips (raising Samsung heat limits delays this cutoff)."
        }
        return "$profile $speed"
    }

    fun modeLabel(mode: String): String = when (mode) {
        "high" -> "High"
        "performance" -> "Performance (Maximum)"
        "balance" -> "Balance (video or social app)"
        "camera" -> "Camera"
        "game" -> "Game"
        "normal" -> "Normal"
        "power-scenario" -> "Screen off"
        else -> mode
    }
}
