package com.mekki.exynos2200.overlay

import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Cryo-inspired off-UI-thread coalescing command queue for overlay control actions.
 *
 * Ensures rapid Settings toggles, slider commits, and D-pad position nudges never block
 * the Main Looper with synchronous `startForegroundService()` Binder calls.
 * - Repeated `Sync` commands collapse to at most 1 active + 1 pending dispatch.
 * - Repeated `MoveBy(dx, dy)` nudges accumulate into exact total displacement.
 */
internal class OverlayCommandQueue(
    private val executor: Executor = defaultExecutor(),
) {
    private val lock = Any()
    private var running = false
    private var pendingSync: (() -> Unit)? = null
    private var pendingMoveDx = 0
    private var pendingMoveDy = 0
    private var pendingMoveHandler: ((dx: Int, dy: Int) -> Unit)? = null

    fun enqueueSync(action: () -> Unit) {
        synchronized(lock) {
            pendingSync = action
            scheduleDrainLocked()
        }
    }

    fun enqueueMoveBy(dxPx: Int, dyPx: Int, handler: (dx: Int, dy: Int) -> Unit) {
        if (dxPx == 0 && dyPx == 0) return
        synchronized(lock) {
            pendingMoveDx += dxPx
            pendingMoveDy += dyPx
            pendingMoveHandler = handler
            scheduleDrainLocked()
        }
    }

    private fun scheduleDrainLocked() {
        if (running) return
        running = true
        executor.execute { drainLoop() }
    }

    private fun drainLoop() {
        while (true) {
            var moveDx = 0
            var moveDy = 0
            var moveFn: ((Int, Int) -> Unit)? = null
            var syncFn: (() -> Unit)? = null

            synchronized(lock) {
                if (pendingMoveHandler != null && (pendingMoveDx != 0 || pendingMoveDy != 0)) {
                    moveDx = pendingMoveDx
                    moveDy = pendingMoveDy
                    moveFn = pendingMoveHandler
                    pendingMoveDx = 0
                    pendingMoveDy = 0
                    pendingMoveHandler = null
                } else if (pendingSync != null) {
                    syncFn = pendingSync
                    pendingSync = null
                } else {
                    running = false
                    return
                }
            }

            if (moveFn != null) {
                runCatching { moveFn.invoke(moveDx, moveDy) }
            } else if (syncFn != null) {
                runCatching { syncFn.invoke() }
            }
        }
    }

    companion object {
        private fun defaultExecutor(): Executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "exynos-overlay-cmd").apply { isDaemon = true }
        }
    }
}
