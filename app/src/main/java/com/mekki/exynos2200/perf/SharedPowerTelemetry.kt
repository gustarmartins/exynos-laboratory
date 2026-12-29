package com.mekki.exynos2200.perf

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-wide hub for sharing native power/telemetry snapshots between the foreground
 * [ExynosPerfViewModel] and background overlay/notification service so at most one root
 * `exynos2200-power-probe --stream` child process runs at a time.
 */
object SharedPowerTelemetry {
    private data class TimedSnapshot(
        val snapshot: PowerTelemetrySnapshot,
        val capturedAtMs: Long,
        val fromService: Boolean,
    )

    private val defaultClock: () -> Long = { System.nanoTime() / 1_000_000L }

    @Volatile
    private var clockMs: () -> Long = defaultClock

    private val timed = AtomicReference<TimedSnapshot?>(null)
    private val _latest = MutableStateFlow<PowerTelemetrySnapshot?>(null)
    val latest: StateFlow<PowerTelemetrySnapshot?> = _latest.asStateFlow()

    private val _isServiceActive = MutableStateFlow(false)
    val isServiceActive: StateFlow<Boolean> = _isServiceActive.asStateFlow()

    fun publish(snapshot: PowerTelemetrySnapshot, fromService: Boolean) {
        timed.set(TimedSnapshot(snapshot, clockMs(), fromService))
        _latest.value = snapshot
    }

    fun setServiceActive(active: Boolean) {
        _isServiceActive.value = active
    }

    fun latestFresh(maxAgeMs: Long = 2_500L): PowerTelemetrySnapshot? {
        if (maxAgeMs < 0L) return null
        val current = timed.get() ?: return null
        val ageMs = clockMs() - current.capturedAtMs
        return if (ageMs in 0L..maxAgeMs) current.snapshot else null
    }

    fun resetForTests() {
        timed.set(null)
        _latest.value = null
        _isServiceActive.value = false
        clockMs = defaultClock
    }

    internal fun setClockForTests(provider: () -> Long) {
        clockMs = provider
    }
}
