package com.mekki.exynos2200.root

import com.mekki.exynos2200.perf.PerfBackend
import com.mekki.exynos2200.perf.ThermalBypassController
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RootShellTest {
    // Uses the real libsu Job without asking for root.
    private fun localShell() = Shell.Builder.create()
        .setFlags(Shell.FLAG_NON_ROOT_SHELL).setTimeout(5).build("sh")

    @Test fun dedicatedShellKeepsOutputErrorsAndExitCodeSeparate() {
        localShell().use { shell ->
            val result = shell.newJob().add("printf 'one\\ntwo\\n'; echo diagnostic >&2; (exit 7)").execCaptured()
            assertEquals(CommandResult(7, "one\ntwo", "diagnostic"), result)
            assertEquals(CommandResult(0, "next", ""), shell.newJob().add("echo next").execCaptured())
        }
    }

    @Test fun dedicatedShellDeliversThermalAndDisplayRepliesWithoutRetry() = runBlocking {
        localShell().use { shell ->
            val lanes = mutableListOf<ShellLane>()
            val runner = object : RootCommandRunner {
                override suspend fun hasRoot() = false
                override suspend fun run(command: String): CommandResult = error("Unexpected main shell")
                override suspend fun run(lane: ShellLane, command: String): CommandResult {
                    lanes += lane
                    val response = when {
                        "thermal-bypass status" in command ->
                            """{"schema":2,"boot":"test","disabled_zones":["BIG"],"active":true,"watchdog":false}"""
                        "managed display-state" in command ->
                            """{"boot":"test","active":{"id":1,"rate_hz":120},"power":{"available":true,"selected":"limit"}}"""
                        else -> error(command)
                    }
                    return shell.newJob().add("echo diagnostic >&2; echo ${shellQuote(response)}").execCaptured()
                }
            }
            val thermal = ThermalBypassController(RuntimeEnvironment.getApplication(), runner)
            assertEquals(true, thermal.readStatus(true, "/ctl")?.active)
            val display = requireNotNull(PerfBackend(runner).fetchModuleDisplay("/ctl", "test"))
            assertEquals(120f, display.activeRateHz)
            assertEquals("limit", display.powerSelected)
            assertEquals(listOf(ShellLane.THERMAL, ShellLane.DISPLAY_READ), lanes)
        }
    }
}
