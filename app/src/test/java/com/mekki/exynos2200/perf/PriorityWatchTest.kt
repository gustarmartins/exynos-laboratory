package com.mekki.exynos2200.perf

import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PriorityWatchTest {
    private val dead = PerfBackend.PriorityProbe(dead = true, unrestored = false, worker = "w1")
    private val fine = PerfBackend.PriorityProbe(dead = false, unrestored = false, worker = "w1")
    private var clock = 1_000L
    private val calls = mutableListOf<String>()

    private fun watch(vararg reads: PerfBackend.PriorityProbe?, ok: Boolean = true, canRestore: Boolean = true): PriorityWatch {
        val queue = ArrayDeque(reads.toList())
        val result = { name: String -> calls += name; if (ok) ActionResult.success(name) else ActionResult.error(name) }
        return PriorityWatch(
            probe = { if (queue.size > 1) queue.removeFirst() else queue.first() },
            recover = { result("recover") }, restore = { result("restore") },
            canRestore = canRestore, now = { clock }, confirmMs = 0L,
        )
    }

    @Test
    fun healthyOffAndUnreadablePriorityIsLeftAlone() = runBlocking {
        assertNull(watch(fine).check())
        assertNull(watch(null).check())
        assertNull(watch(fine.copy(unrestored = true), canRestore = false).check())
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aWorkerTheModuleIsReplacingIsNotTouched() = runBlocking {
        assertNull(watch(dead, dead.copy(worker = "w2")).check())
        assertNull(watch(dead, fine).check())
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aDeadWorkerIsRecoveredAndFailuresBackOffWithOneAlert() = runBlocking {
        val watch = watch(dead, ok = false)
        assertTrue(assertNotNull(watch.check()).first)
        assertNull(watch.check())
        clock += PriorityWatch.RETRY_STEP_MS
        assertEquals(false, assertNotNull(watch.check()).first)
        clock += PriorityWatch.RETRY_STEP_MS
        assertNull(watch.check())
        assertEquals(listOf("recover", "recover"), calls)
    }

    @Test
    fun lanesFromBeforeARebootAreRestored() = runBlocking {
        assertNotNull(watch(fine.copy(unrestored = true)).check())
        assertEquals(listOf("restore"), calls)
    }

    /** Runs the real probe script against a copy of the module's state layout. */
    @Test
    fun theProbeScriptReadsLanesMarksAndTheWorkerProcess() {
        val root = Files.createTempDirectory("priority-probe").toFile()
        try {
            val state = File(root, "exynos2200_perf").apply { mkdirs() }
            File(root, "modules/exynos2200_perf/system/bin").mkdirs()
            File(root, "modules/exynos2200_perf/system/bin/exynos2200-perfctl").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
            val boot = File("/proc/sys/kernel/random/boot_id").readText().trim()
            val worker = "af557668-d684-417d-a5e5-94918e54766d"
            val runner = object : RootCommandRunner {
                override suspend fun hasRoot() = true
                override suspend fun run(command: String): CommandResult {
                    val process = ProcessBuilder("sh", "-c", command.replace("/data/adb", root.path)).redirectErrorStream(true).start()
                    val out = process.inputStream.bufferedReader().readText()
                    return CommandResult(process.waitFor(), out, "")
                }
            }
            fun probe(managed: String, pid: Long, birth: String): PerfBackend.PriorityProbe? {
                File(state, "managed.v1").writeText(managed)
                File(state, "frequency-sessions/$worker").mkdirs()
                File(state, "frequency-sessions/$worker/owner.v1").writeText("schema=2\nboot=$boot\npid=$pid\nbirth=$birth\nphase=RUNNING\n")
                return runBlocking { PerfBackend(runner).probePriority() }
            }
            val pid = ProcessHandle.current().pid()
            val birth = File("/proc/$pid/stat").readText().substringAfterLast(") ").split(" ")[19]
            fun lanes(enabled: Int, laneBoot: String = boot) =
                "CPU_PRIORITY_BOOT=$laneBoot\nCPU_PRIORITY_ENABLED=$enabled\nRESTORE_BOOT_CPU=\n" +
                    "FREQUENCY_WORKER_BOOT=$laneBoot\nFREQUENCY_WORKER_SESSION=$worker\nREVISION=9\n"

            assertEquals(PerfBackend.PriorityProbe(false, false, worker), probe(lanes(1), pid, birth))
            assertEquals(PerfBackend.PriorityProbe(true, false, worker), probe(lanes(1), pid, "1"))
            assertEquals(PerfBackend.PriorityProbe(false, false, worker), probe(lanes(0), pid, "1"))
            val old = "616031c5-1279-4427-9fec-ffe812657744"
            assertEquals(PerfBackend.PriorityProbe(false, false, "none"), probe(lanes(0, old), pid, "1"))
            assertEquals(PerfBackend.PriorityProbe(false, true, "none"), probe(lanes(1, old), pid, "1"))
            assertEquals(
                PerfBackend.PriorityProbe(false, true, "none"),
                probe(lanes(0, old) + "RESTORE_BOOT_CPU=$boot\n", pid, "1"),
            )
            File(root, "modules/exynos2200_perf/disable").writeText("")
            assertNull(probe(lanes(1), pid, "1"))
        } finally {
            root.deleteRecursively()
        }
    }
}
