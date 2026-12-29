package com.mekki.exynos2200.perf

import android.content.Context
import android.os.SystemClock
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.ShellLane
import com.mekki.exynos2200.root.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Persistent native root power sampler.
 *
 * Launches `libexynos2200_power_probe.so --stream` (from APK nativeLibraryDir, falling back
 * to the KSU module binary) once while live monitoring is active so every poll tick executes
 * retained-FD `pread(..., 0)` reads directly in C with zero fork/exec or shell overhead.
 *
 * On timeout or stream exit, tears down the child cleanly without wedging the IO worker,
 * applies a short bounded backoff (1, 2, 4, 8, 10s), and falls back to a bounded `--once`
 * read over [RootCommandRunner] so mocked tests and non-standard `su` setups remain seamless.
 */
class NativePowerStream(
    private val binaryPathProvider: () -> String?,
    private val runner: RootCommandRunner,
    private val suExecutable: String = "su",
    private val readBudgetMs: Long = 900L,
    private val coldStartBudgetMs: Long = 1_500L,
    private val fallbackTimeoutMs: Long = 1_500L,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
    private val onEvent: ((StreamEvent) -> Unit)? = null,
) {
    sealed class StreamEvent {
        data class Timeout(val budgetMs: Long, val coldStart: Boolean) : StreamEvent()
        data class Restart(val reason: String) : StreamEvent()
        data class FallbackOnce(val success: Boolean) : StreamEvent()
    }

    constructor(
        context: Context,
        runner: RootCommandRunner,
        onEvent: ((StreamEvent) -> Unit)? = null,
    ) : this(
        binaryPathProvider = { resolveInstalledBinaryPath(context) },
        runner = runner,
        onEvent = onEvent,
    )

    companion object {
        const val PACKAGED_BINARY = "libexynos2200_power_probe.so"
        const val MODULE_BINARY = "/data/adb/modules/exynos2200_perf/system/bin/exynos2200-power-probe"
        private const val MAX_FRAME_LINES = 128
        private const val MAX_FRAME_BYTES = 32_768
        private const val MAX_BACKOFF_SECONDS = 10

        fun resolveInstalledBinaryPath(context: Context): String? {
            val nativeDir = context.applicationInfo?.nativeLibraryDir
            if (!nativeDir.isNullOrBlank()) {
                val packaged = File(nativeDir, PACKAGED_BINARY)
                if (packaged.isFile && packaged.canExecute()) return packaged.absolutePath
            }
            val moduleBin = File(MODULE_BINARY)
            if (moduleBin.isFile && moduleBin.canExecute()) return moduleBin.absolutePath
            return null
        }
    }

    private val mutex = Mutex()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "exynos-power-probe-io").apply { isDaemon = true }
    }

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var activePath: String? = null
    private var consecutiveFailures = 0
    private var retryAfterMs = 0L

    suspend fun sample(
        sections: Set<PowerProbeSection> = PowerProbeSection.POWER_ONLY,
        allowFallbackOnce: Boolean = true,
    ): PowerTelemetrySnapshot? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val path = binaryPathProvider()
            if (path != null) {
                val now = clockMs()
                if (process != null || now >= retryAfterMs) {
                    val streamed = readFromStreamLocked(path, sections)
                    if (streamed != null) {
                        consecutiveFailures = 0
                        retryAfterMs = 0L
                        return@withLock streamed
                    }
                }
            }
            if (!allowFallbackOnce) return@withLock null
            readOnceFallback(path, sections)
        }
    }

    private fun readFromStreamLocked(
        path: String,
        sections: Set<PowerProbeSection>,
    ): PowerTelemetrySnapshot? {
        if (activePath != path) stopLocked(forceImmediate = false)
        var coldStart = false
        if (process == null) {
            coldStart = true
            if (!startLocked(path)) {
                onEvent?.invoke(StreamEvent.Restart("start_failed"))
                recordFailureLocked()
                return null
            }
        }
        val w = writer ?: run { stopLocked(forceImmediate = true); recordFailureLocked(); return null }
        val r = reader ?: run { stopLocked(forceImmediate = true); recordFailureLocked(); return null }
        val request = if (sections == PowerProbeSection.POWER_ONLY) {
            "SAMPLE\n"
        } else {
            "SAMPLE ${PowerProbeSection.toMask(sections).toString(16)}\n"
        }
        val budgetMs = if (coldStart) maxOf(readBudgetMs, coldStartBudgetMs) else readBudgetMs
        val future = ioExecutor.submit(Callable {
            w.write(request)
            w.flush()
            val sb = StringBuilder(1024)
            var lines = 0
            while (lines++ < MAX_FRAME_LINES) {
                val line = r.readLine() ?: return@Callable null
                if (sb.length + line.length + 1 > MAX_FRAME_BYTES) return@Callable null
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
                if (line == "EXYNOS_POWER_END") break
            }
            PowerProbeParser.parse(sb.toString())
        })
        return try {
            val snap = future.get(budgetMs, TimeUnit.MILLISECONDS)
            if (snap == null) {
                onEvent?.invoke(StreamEvent.Restart("eof_or_parse"))
                stopLocked(forceImmediate = true)
                recordFailureLocked()
            }
            snap
        } catch (_: TimeoutException) {
            future.cancel(true)
            onEvent?.invoke(StreamEvent.Timeout(budgetMs, coldStart))
            stopLocked(forceImmediate = true)
            recordFailureLocked()
            null
        } catch (t: Throwable) {
            future.cancel(true)
            onEvent?.invoke(StreamEvent.Restart(t.javaClass.simpleName))
            stopLocked(forceImmediate = true)
            recordFailureLocked()
            null
        }
    }

    private fun startLocked(path: String): Boolean {
        return try {
            val proc = ProcessBuilder(suExecutable, "-c", "exec ${shellQuote(path)} --stream")
                .redirectError(File("/dev/null"))
                .start()
            process = proc
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8))
            reader = BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8))
            activePath = path
            true
        } catch (_: Throwable) {
            stopLocked(forceImmediate = true)
            false
        }
    }

    private fun recordFailureLocked() {
        if (consecutiveFailures < 5) consecutiveFailures++
        val seconds = (1 shl (consecutiveFailures - 1)).coerceAtMost(MAX_BACKOFF_SECONDS)
        retryAfterMs = clockMs() + seconds * 1_000L
    }

    private suspend fun readOnceFallback(
        knownPath: String?,
        sections: Set<PowerProbeSection>,
    ): PowerTelemetrySnapshot? {
        val sectionArg = if (sections == PowerProbeSection.POWER_ONLY) {
            ""
        } else {
            " --sections ${PowerProbeSection.toMask(sections).toString(16)}"
        }
        val cmd = if (!knownPath.isNullOrBlank()) {
            "${shellQuote(knownPath)} --once$sectionArg 2>/dev/null"
        } else {
            "[ -x ${shellQuote(MODULE_BINARY)} ] && ${shellQuote(MODULE_BINARY)} --once$sectionArg 2>/dev/null"
        }
        val res = withTimeoutOrNull(fallbackTimeoutMs) {
            runner.run(ShellLane.TELEMETRY, cmd)
        }
        val parsed = if (res != null && res.isSuccess && res.stdout.isNotBlank()) {
            PowerProbeParser.parse(res.stdout)
        } else {
            null
        }
        onEvent?.invoke(StreamEvent.FallbackOnce(parsed != null))
        return parsed
    }

    private fun stopLocked(forceImmediate: Boolean) {
        val w = writer
        val r = reader
        val p = process
        writer = null
        reader = null
        process = null
        activePath = null
        if (forceImmediate) {
            // Kill the child and close stdout FIRST so any blocked readLine() on ioExecutor
            // unblocks immediately instead of wedging subsequent ticks.
            runCatching { p?.destroyForcibly() }
            runCatching { r?.close() }
            runCatching { w?.close() }
            runCatching { p?.waitFor(80, TimeUnit.MILLISECONDS) }
        } else {
            runCatching { w?.write("QUIT\n"); w?.flush() }
            runCatching { w?.close() }
            runCatching { r?.close() }
            runCatching { p?.destroy() }
            runCatching {
                if (p != null && !p.waitFor(120, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly()
                }
            }
        }
    }

    suspend fun closeStream() = withContext(Dispatchers.IO) {
        mutex.withLock { stopLocked(forceImmediate = false) }
    }

    fun shutdown() {
        runCatching {
            if (mutex.tryLock()) {
                try {
                    stopLocked(forceImmediate = true)
                } finally {
                    mutex.unlock()
                }
            } else {
                val p = process
                process = null
                runCatching { p?.destroyForcibly() }
            }
        }
        ioExecutor.shutdownNow()
    }
}
