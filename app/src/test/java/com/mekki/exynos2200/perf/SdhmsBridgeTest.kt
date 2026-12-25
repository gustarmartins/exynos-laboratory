package com.mekki.exynos2200.perf

import android.provider.Settings
import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.xposed.SdhmsHookContract
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SdhmsBridgeTest {
    private object NoOpRunner : RootCommandRunner {
        override suspend fun hasRoot(): Boolean = true
        override suspend fun run(command: String): CommandResult = CommandResult(0, "", "")
    }

    private class FakeBinderTransport(
        var liveDelta: Int = 0,
        var acceptWrites: Boolean = true,
    ) : SdhmsBinderTransport {
        val writtenDeltas = mutableListOf<Int>()
        override fun getThermalDelta(): Int = liveDelta
        override fun getSupportedThermalDelta(): Int = 2
        override fun setThermalDelta(delta: Int): Boolean {
            if (!acceptWrites) return false
            writtenDeltas += delta
            liveDelta = delta
            return true
        }
    }

    @Test
    fun gatedCpRepairIsLabelledInsteadOfShowingAStaleCpMask() {
        val app = RuntimeEnvironment.getApplication()
        val resolver = app.contentResolver
        Settings.Global.putInt(resolver, SdhmsHookContract.KEY_ENABLED, 1)
        Settings.Global.putInt(resolver, SdhmsHookContract.KEY_RELEASE_MODEM, 1)
        Settings.Global.putString(resolver, SdhmsHookContract.KEY_HOOK_STATUS, "boot-1|28639|One UI 8.5|0|observing|ready|123456")
        // Written before the gate by the same SDHMS process.
        Settings.Global.putString(resolver, SdhmsHookContract.KEY_CP_STATE, "boot-1:28639:123456:4:196:196:1:1:1")

        val state = SdhmsBridge(app, NoOpRunner, FakeBinderTransport()).readState("boot-1", SdhmsProcessIdentity(28639, 123456L))

        assertTrue(state.hookActive)
        assertTrue(state.modemReady)
        assertFalse(state.cpCooldownQualified)
        assertEquals(app.getString(com.mekki.exynos2200.R.string.sdhms_cp_gated), state.cpStateSummary)
    }

    @Test
    fun partialReadinessReceiptActivatesCoreAndKeepsModemUnavailable() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val resolver = app.contentResolver
        Settings.Global.putInt(resolver, SdhmsHookContract.KEY_ENABLED, 1)
        Settings.Global.putInt(resolver, SdhmsHookContract.KEY_LAST_DELTA, 6)
        Settings.Global.putInt(resolver, SdhmsHookContract.KEY_RELEASE_MODEM, 1)
        Settings.Global.putString(
            resolver,
            SdhmsHookContract.KEY_HOOK_STATUS,
            "boot-1|28639|One UI 8.5|1|observing|unavailable:cp-telephony|123456",
        )

        val binder = FakeBinderTransport(liveDelta = 6)
        val bridge = SdhmsBridge(app, NoOpRunner, binder)
        val state = bridge.readState("boot-1", SdhmsProcessIdentity(28639, 123456L))

        assertTrue(state.hookActive)
        assertEquals("observing", state.hookState)
        assertFalse(state.modemReady)
        assertEquals("unavailable:cp-telephony", state.modemState)
        assertEquals(6, state.liveDeltaC)
        assertEquals(6, state.savedDeltaC)
        assertTrue(state.releaseModem)

        // The skin delta works while the modem is unavailable.
        val res = bridge.setThermalDelta(4, enabled = state.enabled, hookActive = state.hookActive)
        assertTrue(res.ok)
        assertEquals(listOf(4), binder.writtenDeltas)
        assertEquals(4, bridge.readState("boot-1", SdhmsProcessIdentity(28639, 123456L)).liveDeltaC)

        // The modem switch reports waiting for telephony instead of claiming success.
        val modemRes = bridge.setModemRelease(enabled = true, hookActive = state.hookActive, modemReady = state.modemReady)
        assertTrue(modemRes.ok)
        assertTrue(modemRes.showNotice)
        assertTrue(modemRes.message.contains("waiting for telephony", ignoreCase = true))
    }

    @Test
    fun sameBootRestartWithStalePidReceiptCannotSatisfyNewProcess() {
        val app = RuntimeEnvironment.getApplication()
        val resolver = app.contentResolver
        Settings.Global.putInt(resolver, SdhmsHookContract.KEY_ENABLED, 1)
        Settings.Global.putInt(resolver, SdhmsHookContract.KEY_LAST_DELTA, 6)
        // Receipt from old PID 22412 on the same boot.
        Settings.Global.putString(
            resolver,
            SdhmsHookContract.KEY_HOOK_STATUS,
            "boot-1|22412|One UI 8.5|1|observing|ready|10000",
        )
        Settings.Global.putString(
            resolver,
            SdhmsHookContract.KEY_CP_STATE,
            "boot-1:22412:10000:0:0:0:1:0:1",
        )

        val binder = FakeBinderTransport(liveDelta = SdhmsHookContract.VALUE_UNAVAILABLE)
        val bridge = SdhmsBridge(app, NoOpRunner, binder)

        // New PID 28639: the old receipt must be rejected.
        val stale = bridge.readState("boot-1", SdhmsProcessIdentity(28639, 99999L))
        assertFalse(stale.hookActive)
        assertFalse(stale.modemReady)
        assertEquals("stale:pid-mismatch", stale.hookState)
        assertNull(stale.cpStateSummary)
        assertNull(stale.liveDeltaC)
        assertEquals(6, stale.savedDeltaC)

        // The new PID publishes its own partial receipt.
        Settings.Global.putString(
            resolver,
            SdhmsHookContract.KEY_HOOK_STATUS,
            "boot-1|28639|One UI 8.5|1|observing|pending:cp-telephony|99999",
        )
        binder.liveDelta = 6
        val fresh = bridge.readState("boot-1", SdhmsProcessIdentity(28639, 99999L))
        assertTrue(fresh.hookActive)
        assertFalse(fresh.modemReady)
        assertEquals("pending:cp-telephony", fresh.modemState)
        assertEquals(28639, fresh.hookPid)
        assertEquals(6, fresh.liveDeltaC)
    }

    @Test
    fun legacyAndMalformedReceiptsAreHandledConservatively() {
        val app = RuntimeEnvironment.getApplication()
        val resolver = app.contentResolver
        Settings.Global.putInt(resolver, SdhmsHookContract.KEY_ENABLED, 1)
        val bridge = SdhmsBridge(app, NoOpRunner, FakeBinderTransport(liveDelta = SdhmsHookContract.VALUE_UNAVAILABLE))

        // Legacy receipt with cp-telephony unavailable: not active.
        Settings.Global.putString(
            resolver,
            SdhmsHookContract.KEY_HOOK_STATUS,
            "boot-1|28639|One UI 8.5|1|unavailable:cp-telephony",
        )
        val legacyFailed = bridge.readState("boot-1")
        assertFalse(legacyFailed.hookActive)
        assertFalse(legacyFailed.modemReady)
        assertEquals("unavailable:cp-telephony", legacyFailed.hookState)

        // Legacy receipt with observing: core and modem active.
        Settings.Global.putString(
            resolver,
            SdhmsHookContract.KEY_HOOK_STATUS,
            "boot-1|28639|One UI 8.5|1|observing",
        )
        val legacyOk = bridge.readState("boot-1")
        assertTrue(legacyOk.hookActive)
        assertTrue(legacyOk.modemReady)
        assertNotNull(legacyOk.profileLabel)

        Settings.Global.putString(resolver, SdhmsHookContract.KEY_HOOK_STATUS, "corrupted|abc")
        val malformed = bridge.readState("boot-1")
        assertFalse(malformed.hookActive)
        assertFalse(malformed.modemReady)
        assertEquals("inactive", malformed.hookState)
    }
}
