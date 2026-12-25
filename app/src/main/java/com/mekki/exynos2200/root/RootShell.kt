package com.mekki.exynos2200.root

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.EnumMap

enum class ShellLane {
    CONTROL,
    TELEMETRY,
    BACKGROUND,
    DISPLAY_READ,
    THERMAL,
}

data class CommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
) {
    val isSuccess: Boolean get() = exitCode == 0
}

interface RootCommandRunner {
    suspend fun hasRoot(): Boolean
    suspend fun run(command: String): CommandResult
    suspend fun run(lane: ShellLane, command: String): CommandResult = run(command)
    suspend fun resetShell() {}
}

internal fun Shell.Job.execCaptured(): CommandResult {
    // newJob() discards both streams by default. Keep diagnostics out of the controller's JSON.
    val result = to(ArrayList<String>(), ArrayList<String>()).exec()
    return CommandResult(result.code, result.out.joinToString("\n"), result.err.joinToString("\n"))
}

object LibsuRootRunner : RootCommandRunner {
    private val laneLock = Any()
    private val laneShells = EnumMap<ShellLane, Shell>(ShellLane::class.java)
    private val laneMutexes = ShellLane.entries.filter { it != ShellLane.CONTROL }.associateWith { Mutex() }

    private fun obtainShell(lane: ShellLane): Shell? {
        synchronized(laneLock) {
            val existing = laneShells[lane]
            if (existing != null && existing.isAlive && existing.isRoot) return existing
            if (existing != null) {
                runCatching { existing.close() }
                laneShells.remove(lane)
            }
        }
        val created = runCatching {
            Shell.Builder.create()
                .setFlags(Shell.FLAG_MOUNT_MASTER)
                .setTimeout(15)
                .build()
        }.getOrNull()
        if (created != null && created.isRoot) {
            synchronized(laneLock) {
                val raced = laneShells[lane]
                if (raced != null && raced.isAlive && raced.isRoot) {
                    runCatching { created.close() }
                    return raced
                }
                laneShells[lane] = created
            }
            return created
        }
        if (created != null) runCatching { created.close() }
        return runCatching { Shell.getShell() }.getOrNull()
    }

    override suspend fun resetShell() {
        withContext(Dispatchers.IO) {
            val cached = Shell.getCachedShell()
            if (cached != null) runCatching { cached.close() }
            for ((lane, mutex) in laneMutexes) {
                val locked = withTimeoutOrNull(1_500L) {
                    mutex.withLock {
                        val shell = synchronized(laneLock) { laneShells.remove(lane) }
                        if (shell != null) runCatching { shell.close() }
                    }
                    true
                }
                if (locked != true) {
                    val shell = synchronized(laneLock) { laneShells.remove(lane) }
                    if (shell != null) runCatching { shell.close() }
                }
            }
        }
    }

    override suspend fun hasRoot(): Boolean = withContext(Dispatchers.IO) {
        val cached = Shell.getCachedShell()
        if (cached != null && !cached.isRoot) {
            runCatching { cached.close() }
        }
        val shell = runCatching { Shell.getShell() }.getOrNull() ?: return@withContext false
        if (shell.isRoot) return@withContext true
        val check = shell.newJob().add("id -u").execCaptured()
        val ok = check.isSuccess && check.stdout.trim() == "0"
        if (!ok) runCatching { shell.close() }
        ok
    }

    override suspend fun run(command: String): CommandResult = run(ShellLane.CONTROL, command)

    override suspend fun run(lane: ShellLane, command: String): CommandResult = withContext(Dispatchers.IO) {
        val mutex = laneMutexes[lane]
        if (mutex != null) {
            mutex.withLock { execOnLane(lane, command) }
        } else {
            execOnLane(lane, command)
        }
    }

    private fun execOnLane(lane: ShellLane, command: String): CommandResult {
        try {
            val shell = if (lane == ShellLane.CONTROL) null else obtainShell(lane)
            return (shell?.newJob()?.add(command) ?: Shell.cmd(command)).execCaptured()
        } catch (t: Throwable) {
            if (lane != ShellLane.CONTROL) {
                synchronized(laneLock) {
                    laneShells.remove(lane)?.let { runCatching { it.close() } }
                }
                // A thermal command or recovery may already have reached the controller.
                if (lane == ShellLane.TELEMETRY || lane == ShellLane.DISPLAY_READ) {
                    runCatching { Shell.cmd(command).execCaptured() }.getOrNull()?.let { return it }
                }
            }
            return CommandResult(
                exitCode = -1,
                stdout = "",
                stderr = t.message ?: appString(R.string.root_command_failed),
            )
        }
    }
}

internal fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
