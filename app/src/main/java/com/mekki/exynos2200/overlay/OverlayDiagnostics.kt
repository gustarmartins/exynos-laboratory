package com.mekki.exynos2200.overlay

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Zero-overhead runtime freeze & stall diagnostics for [TelemetryOverlayService].
 *
 * Design guarantees:
 * - Healthy ticks only update primitive atomic counters (zero String allocations, zero logcat I/O).
 * - Only real anomalies or state transitions (stall gaps, stream timeouts/restarts, fallback
 *   switches, CPU backoff changes, screen/keyguard wake transitions) append to the 24-slot ring
 *   buffer and emit a single concise `TelemetryOverlayDiag` log line.
 */
data class OverlayDiagSnapshot(
    val totalTicks: Long = 0L,
    val stallEvents: Long = 0L,
    val streamTimeouts: Long = 0L,
    val streamRestarts: Long = 0L,
    val fallbackOnceCount: Long = 0L,
    val backoffActivations: Long = 0L,
    val displayPauseCount: Long = 0L,
    val lastProbeMs: Long = 0L,
    val maxProbeMs: Long = 0L,
    val currentBackoffMultiplier: Int = 1,
    val recentEvents: List<String> = emptyList(),
)

object OverlayDiagnostics {
    private const val TAG = "TelemetryOverlayDiag"
    private const val MAX_EVENTS = 24

    private val totalTicks = AtomicLong(0L)
    private val stallEvents = AtomicLong(0L)
    private val streamTimeouts = AtomicLong(0L)
    private val streamRestarts = AtomicLong(0L)
    private val fallbackOnceCount = AtomicLong(0L)
    private val backoffActivations = AtomicLong(0L)
    private val displayPauseCount = AtomicLong(0L)
    private val lastProbeMs = AtomicLong(0L)
    private val maxProbeMs = AtomicLong(0L)
    private val currentBackoffMultiplier = AtomicInteger(1)

    private val ringLock = Any()
    private val ring = ArrayDeque<String>(MAX_EVENTS)

    private val _state = MutableStateFlow(OverlayDiagSnapshot())
    val state: StateFlow<OverlayDiagSnapshot> = _state.asStateFlow()

    /** Hot-path healthy tick counter update — zero allocations unless UI is observing. */
    fun recordTick(probeMs: Long, backoffMultiplier: Int) {
        val ticks = totalTicks.incrementAndGet()
        val clampedMs = probeMs.coerceAtLeast(0L)
        lastProbeMs.set(clampedMs)
        var prevMax = maxProbeMs.get()
        while (clampedMs > prevMax && !maxProbeMs.compareAndSet(prevMax, clampedMs)) {
            prevMax = maxProbeMs.get()
        }
        currentBackoffMultiplier.set(backoffMultiplier.coerceAtLeast(1))
        // Publish to StateFlow only when an observer (OverlaySettingsScreen) is attached
        // or on the very first tick, keeping background polling allocation-free.
        if (ticks == 1L || _state.subscriptionCount.value > 0) {
            publishLockedSnapshot()
        }
    }

    fun recordStall(gapMs: Long, expectedMs: Long, backoffMultiplier: Int, probeMs: Long) {
        stallEvents.incrementAndGet()
        appendEvent("STALL gap=${gapMs}ms expected=${expectedMs}ms probe=${probeMs}ms backoff=${backoffMultiplier}x")
    }

    fun recordStreamTimeout(budgetMs: Long, coldStart: Boolean) {
        streamTimeouts.incrementAndGet()
        appendEvent("STREAM_TIMEOUT budget=${budgetMs}ms cold=$coldStart")
    }

    fun recordStreamRestart(reason: String) {
        streamRestarts.incrementAndGet()
        appendEvent("STREAM_RESTART $reason")
    }

    fun recordFallbackOnce(success: Boolean) {
        fallbackOnceCount.incrementAndGet()
        appendEvent("FALLBACK_ONCE ok=$success")
    }

    fun recordBackoffChange(oldMultiplier: Int, newMultiplier: Int, cpuPct: Int, failures: Int) {
        if (newMultiplier > oldMultiplier) {
            backoffActivations.incrementAndGet()
        }
        currentBackoffMultiplier.set(newMultiplier)
        appendEvent("BACKOFF ${oldMultiplier}x->${newMultiplier}x cpu=${cpuPct}% fail=$failures")
    }

    fun recordDisplayState(usable: Boolean, interactive: Boolean, locked: Boolean, trigger: String) {
        if (!usable) {
            displayPauseCount.incrementAndGet()
        }
        appendEvent("DISPLAY usable=$usable interactive=$interactive locked=$locked ($trigger)")
    }

    fun snapshot(): OverlayDiagSnapshot = buildSnapshot()

    fun resetForTests() {
        totalTicks.set(0L)
        stallEvents.set(0L)
        streamTimeouts.set(0L)
        streamRestarts.set(0L)
        fallbackOnceCount.set(0L)
        backoffActivations.set(0L)
        displayPauseCount.set(0L)
        lastProbeMs.set(0L)
        maxProbeMs.set(0L)
        currentBackoffMultiplier.set(1)
        synchronized(ringLock) {
            ring.clear()
        }
        _state.value = OverlayDiagSnapshot()
    }

    private fun appendEvent(message: String) {
        val stamped = "+${System.nanoTime() / 1_000_000L % 100_000L}ms $message"
        synchronized(ringLock) {
            if (ring.size >= MAX_EVENTS) {
                ring.removeFirst()
            }
            ring.addLast(stamped)
        }
        runCatching { Log.w(TAG, message) }
        publishLockedSnapshot()
    }

    private fun publishLockedSnapshot() {
        _state.value = buildSnapshot()
    }

    private fun buildSnapshot(): OverlayDiagSnapshot {
        val events = synchronized(ringLock) { ring.toList() }
        return OverlayDiagSnapshot(
            totalTicks = totalTicks.get(),
            stallEvents = stallEvents.get(),
            streamTimeouts = streamTimeouts.get(),
            streamRestarts = streamRestarts.get(),
            fallbackOnceCount = fallbackOnceCount.get(),
            backoffActivations = backoffActivations.get(),
            displayPauseCount = displayPauseCount.get(),
            lastProbeMs = lastProbeMs.get(),
            maxProbeMs = maxProbeMs.get(),
            currentBackoffMultiplier = currentBackoffMultiplier.get(),
            recentEvents = events,
        )
    }
}
