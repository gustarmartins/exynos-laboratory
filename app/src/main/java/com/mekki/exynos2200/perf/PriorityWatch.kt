package com.mekki.exynos2200.perf

import android.os.SystemClock
import kotlinx.coroutines.delay

/**
 * Second line of recovery, for a killed worker or lanes never restored after a reboot.
 * The monitor calls it once a minute.
 */
internal class PriorityWatch(
    private val probe: suspend () -> PerfBackend.PriorityProbe?,
    private val recover: suspend () -> ActionResult,
    private val restore: suspend () -> ActionResult,
    private val canRestore: Boolean,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val confirmMs: Long = CONFIRM_MS,
) {
    /** [first] is false on retries for the same worker, so one problem alerts once. */
    class Outcome(val result: ActionResult, val first: Boolean)

    private var problem: PerfBackend.PriorityProbe? = null
    private var attempts = 0
    private var nextTry = 0L

    /** Null when nothing needs doing or the next try is not due. */
    suspend fun check(): Outcome? {
        val seen = read() ?: return null
        if (seen != problem) {
            problem = seen
            attempts = 0
            nextTry = 0L
        }
        if (now() < nextTry) return null
        // The module replaces a worker within seconds. Act only if nobody else did.
        delay(confirmMs)
        if (read() != seen) return null
        val result = if (seen.dead) recover() else restore()
        attempts++
        nextTry = now() + (attempts * RETRY_STEP_MS).coerceAtMost(MAX_RETRY_MS)
        return Outcome(result, first = attempts == 1)
    }

    private suspend fun read() = probe()?.let { if (canRestore) it else it.copy(unrestored = false) }
        ?.takeIf { it.dead || it.unrestored }

    internal companion object {
        const val CONFIRM_MS = 10_000L
        const val RETRY_STEP_MS = 5 * 60_000L
        const val MAX_RETRY_MS = 30 * 60_000L
    }
}
