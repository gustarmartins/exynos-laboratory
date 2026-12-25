package com.mekki.exynos2200.xposed;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class SdhmsCompatibilityTest {
    @Test
    public void serviceProfileRequiresThermalBinderContract() {
        SdhmsCompatibility.Profile profile = new SdhmsCompatibility.Profile(
                "test", ThermalService.class.getName(), "test.Controller", "F", "t", "D", "E",
                "test.Limiter", "o");

        assertTrue(SdhmsCompatibility.matchesServiceContract(ThermalService.class, profile));
        assertFalse(SdhmsCompatibility.matchesServiceContract(RunnableService.class, profile));
    }

    @Test
    public void cpCooldownPermitsOnlyStrictRemovalOfSentBits() {
        assertTrue(SdhmsCompatibility.permitsCpCooldown(true, 0x0, 0x3, false, true));
        assertTrue(SdhmsCompatibility.permitsCpCooldown(true, 0x1, 0x3, true, true));
        assertFalse(SdhmsCompatibility.permitsCpCooldown(true, 0x3, 0x3, true, true));
        assertFalse(SdhmsCompatibility.permitsCpCooldown(true, 0x5, 0x3, true, true));
        assertFalse(SdhmsCompatibility.permitsCpCooldown(false, 0x0, 0x3, false, true));
    }

    @Test
    public void cpSendWitnessValidatesGenerationBinderAndSubscribers() {
        SdhmsCompatibility.CpSendWitness witness = new SdhmsCompatibility.CpSendWitness();
        Object owner = new Object();
        Object binder = new Object();
        Set<Integer> subs = new HashSet<>(Arrays.asList(1, 2));

        SdhmsCompatibility.CpSendWitness.Attempt attempt = witness.begin(
                "boot-1:100:500", owner, binder, true, subs, true, false, true, 0, 0, false, false);
        assertNotNull(attempt);
        assertTrue(witness.acknowledge(
                attempt, "boot-1:100:500", owner, binder, true, subs, true, true, false, 0, 0, false, false));
        assertTrue(witness.generationReady(
                "boot-1:100:500", owner, binder, true, subs, true, false, 0, false));
        assertFalse(witness.generationReady(
                "boot-1:100:500", owner, binder, false, subs, true, false, 0, false));
        assertFalse(witness.matches(
                "boot-1:100:500", owner, binder, Collections.singleton(1), 0, false));

        witness.invalidate();
        assertFalse(witness.matches("boot-1:100:500", owner, binder, subs, 0, false));
        assertNull(witness.begin(
                "boot-1:100:500", owner, binder, true, Collections.emptySet(), true, false, true, 0, 0, false, false));
    }

    @Test
    public void hookConfigDiffsHiddenFlagsAndClampsDelta() {
        SdhmsHookConfig.Snapshot initial = new SdhmsHookConfig.Snapshot(true, true, false, false, 12);
        assertEquals(6, initial.savedDelta);
        assertTrue(initial.brightnessChangedSince(null, true));
        assertFalse(initial.modemChangedSince(null, true));

        SdhmsHookConfig.Snapshot next = new SdhmsHookConfig.Snapshot(true, true, true, true, -99);
        assertEquals(-5, next.savedDelta);
        assertFalse(next.brightnessChangedSince(initial, false));
        assertTrue(next.modemChangedSince(initial, false));

        SdhmsHookConfig.Snapshot off = next.disabled();
        assertFalse(off.thermalEnabled);
        assertTrue(off.brightnessChangedSince(next, false));
        assertTrue(off.modemChangedSince(next, false));

        SdhmsHookConfig.Snapshot withCaps = new SdhmsHookConfig.Snapshot(true, false, false, false, true, true, 4);
        assertTrue(withCaps.cpuCapRelease);
        assertTrue(withCaps.gpuCapRelease);
        assertTrue(withCaps.cpuCapActivatedSince(initial, false));
        assertTrue(withCaps.gpuCapActivatedSince(initial, false));
        assertFalse(withCaps.cpuCapActivatedSince(withCaps, false));
        assertFalse(withCaps.disabled().cpuCapActivatedSince(withCaps, false));
    }

    @Test
    public void siopCapContractChecksMethodAndDvfsField() {
        assertTrue(SdhmsCompatibility.matchesSiopCapContract(ValidSiopCapController.class));
        assertFalse(SdhmsCompatibility.matchesSiopCapContract(RunnableService.class));
        assertTrue(SdhmsCompatibility.matchesChargingSiopContract(ValidChargingSiopController.class));
        assertFalse(SdhmsCompatibility.matchesChargingSiopContract(RunnableService.class));
    }

    @Test
    public void limiterRegistryResolvesFromScenarioFieldByShape() {
        SdhmsCompatibility.LimiterRegistry registry =
                SdhmsCompatibility.resolveLimiterRegistry(BrightnessScenario.class);

        assertNotNull(registry);
        assertEquals(LimiterRegistryFixture.class, registry.registryClass);
        assertEquals(LimiterBase.class, registry.baseClass);
        assertEquals("b0", registry.lookup.getName());
        assertEquals("g0", registry.register.getName());
        assertNull(SdhmsCompatibility.resolveLimiterRegistry(AmbiguousScenario.class));
        assertNull(SdhmsCompatibility.resolveLimiterRegistry(RunnableService.class));
        assertNull(SdhmsCompatibility.resolveLimiterRegistry((Class<?>) null));
    }

    @Test
    public void limiterRegistryInstanceComesFromServiceScenario() throws Exception {
        SdhmsCompatibility.LimiterRegistry registry =
                SdhmsCompatibility.resolveLimiterRegistry(BrightnessScenario.class);
        LimiterRegistryFixture helper = new LimiterRegistryFixture();
        BrightnessScenario scenario = new BrightnessScenario();
        scenario.mLimiterHelper = helper;

        ServiceFixture service = new ServiceFixture();
        service.scenario = scenario;

        assertEquals(helper, SdhmsCompatibility.limiterRegistryInstance(
                service, registry, BrightnessScenario.class.getName()));
        assertNull(SdhmsCompatibility.limiterRegistryInstance(service, registry));
        assertNull(SdhmsCompatibility.limiterRegistryInstance(new Object(), registry));
        assertNull(SdhmsCompatibility.limiterRegistryInstance(scenario, null));
    }

    @Test
    public void hiddenManagerContractNeedsSwitchesListAndLimiterField() {
        assertTrue(SdhmsCompatibility.matchesHiddenManagerContract(HiddenManagerFixture.class, LimiterBase.class));
        assertTrue(SdhmsCompatibility.matchesHiddenManagerContract(HiddenManagerFixture.class, null));
        assertFalse(SdhmsCompatibility.matchesHiddenManagerContract(HiddenManagerFixture.class, ValidSiopCapController.class));
        assertFalse(SdhmsCompatibility.matchesHiddenManagerContract(RunnableService.class, LimiterBase.class));
        assertFalse(SdhmsCompatibility.matchesHiddenManagerContract(null, LimiterBase.class));
    }

    @Test
    public void hiddenManagerResolvesFromVerifiedHint() {
        SdhmsCompatibility.Profile profile = new SdhmsCompatibility.Profile(
                "test", ThermalService.class.getName(), "test.Controller", "F", "t", "D", "E",
                HiddenManagerFixture.class.getName(), "o");
        SdhmsCompatibility.LimiterRegistry registry =
                SdhmsCompatibility.resolveLimiterRegistry(BrightnessScenario.class);
        ClassLoader loader = SdhmsCompatibilityTest.class.getClassLoader();

        assertEquals(HiddenManagerFixture.class, SdhmsCompatibility.resolveHiddenManager(loader, profile, registry));
        SdhmsCompatibility.Profile wrongHint = new SdhmsCompatibility.Profile(
                "test", ThermalService.class.getName(), "test.Controller", "F", "t", "D", "E",
                RunnableService.class.getName(), "o");
        assertNull(SdhmsCompatibility.resolveHiddenManager(loader, wrongHint, null));
    }

    @Test
    public void configSnapshotTracksChargingReleaseAndChanges() {
        SdhmsHookConfig.Snapshot initial = SdhmsHookConfig.Snapshot.defaults();
        SdhmsHookConfig.Snapshot enabled = new SdhmsHookConfig.Snapshot(
                true, false, false, false, false, false, true, 0);
        assertTrue(enabled.chargingChangedSince(initial, false));
        assertFalse(enabled.chargingChangedSince(enabled, false));
        assertTrue(enabled.disabled().chargingChangedSince(enabled, false));
    }

    @Test
    public void contractAllowsOnlyReleaseAndDebugPackages() {
        assertTrue(SdhmsHookContract.isAllowedCallerPackage("com.mekki.exynos2200"));
        assertTrue(SdhmsHookContract.isAllowedCallerPackage("com.mekki.exynos2200.debug"));
        assertFalse(SdhmsHookContract.isAllowedCallerPackage("com.example.other"));
        assertFalse(SdhmsHookContract.isAllowedCallerPackage(null));
    }

    @Test
    public void coreReadyWithoutModemAllowsIndependentControlsAndBlocksModemDispatches() {
        OwnerReconcileFixture fixture = new OwnerReconcileFixture();
        fixture.controllerReady = true;
        fixture.cpQualified = true;
        fixture.cpOutcome = SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
        fixture.desired = new SdhmsHookConfig.Snapshot(true, true, true, true, true, true, true, 6);

        SdhmsReconciler reconciler = new SdhmsReconciler(fixture);
        reconciler.reconcile();

        assertTrue(fixture.coreReady);
        assertFalse(fixture.modemReady);
        assertEquals("observing", fixture.lastCoreState);
        assertEquals("pending:cp-telephony", fixture.lastModemState);
        assertEquals(1, fixture.brightnessWrites);
        assertTrue(fixture.brightnessValue);
        assertEquals(1, fixture.deltaWrites);
        assertEquals(6, fixture.liveDelta);
        assertEquals(1, fixture.cpuCapReleases);
        assertEquals(1, fixture.gpuCapReleases);
        assertEquals(1, fixture.chargingObserverUpdates);
        assertEquals(0, fixture.modemWrites);
        assertFalse(fixture.modemValue);
        assertEquals(1, fixture.scheduledRetries);

        // Retries used up: independent controls stay usable and nothing is written twice.
        for (int i = 0; i < SdhmsReconciler.MAX_READINESS_RETRIES; i++) {
            reconciler.reconcile();
        }
        assertTrue(fixture.coreReady);
        assertFalse(fixture.modemReady);
        assertEquals("observing", fixture.lastCoreState);
        assertEquals("unavailable:cp-telephony", fixture.lastModemState);
        assertEquals(1, fixture.brightnessWrites);
        assertEquals(1, fixture.deltaWrites);
        assertEquals(1, fixture.cpuCapReleases);
        assertEquals(1, fixture.gpuCapReleases);
        assertEquals(1, fixture.chargingObserverUpdates);
        assertEquals(0, fixture.modemWrites);
        assertEquals(SdhmsReconciler.MAX_READINESS_RETRIES, fixture.scheduledRetries);

        // Only the modem is masked.
        SdhmsHookConfig.setCoreReady(true);
        SdhmsHookConfig.setModemReady(false);
        SdhmsHookConfig.Snapshot eff = SdhmsHookConfig.effective(fixture.desired);
        assertTrue(eff.thermalEnabled);
        assertTrue(eff.brightnessLimitDisabled);
        assertTrue(eff.ssrmMultiWindowLimitDisabled);
        assertTrue(eff.cpuCapRelease);
        assertTrue(eff.gpuCapRelease);
        assertTrue(eff.chargingLimitDisabled);
        assertFalse(eff.cpThermalMitigationDisabled);
        assertEquals(6, eff.savedDelta);
    }

    @Test
    public void modemArrivesLateDisappearsAndReturnsWithoutDuplicateIndependentWrites() {
        OwnerReconcileFixture fixture = new OwnerReconcileFixture();
        fixture.controllerReady = true;
        fixture.cpQualified = true;
        fixture.cpOutcome = SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
        fixture.desired = new SdhmsHookConfig.Snapshot(true, true, true, false, true, false, true, 5);

        SdhmsReconciler reconciler = new SdhmsReconciler(fixture);
        reconciler.reconcile();
        assertTrue(fixture.coreReady);
        assertFalse(fixture.modemReady);
        assertEquals(1, fixture.brightnessWrites);
        assertEquals(1, fixture.deltaWrites);
        assertEquals(0, fixture.modemWrites);

        fixture.cpOutcome = SdhmsReconciler.CpSyncOutcome.READY;
        reconciler.reconcile();
        assertTrue(fixture.coreReady);
        assertTrue(fixture.modemReady);
        assertEquals("observing", fixture.lastCoreState);
        assertEquals("ready", fixture.lastModemState);
        assertEquals(1, fixture.modemWrites);
        assertTrue(fixture.modemValue);
        assertEquals(1, fixture.brightnessWrites);
        assertEquals(1, fixture.deltaWrites);
        assertEquals(1, fixture.cpuCapReleases);
        assertEquals(1, fixture.chargingObserverUpdates);

        // Subscription change or binder death.
        fixture.cpOutcome = SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
        reconciler.invalidateModem();
        assertTrue(fixture.coreReady);
        assertFalse(fixture.modemReady);
        reconciler.reconcile();
        assertTrue(fixture.coreReady);
        assertFalse(fixture.modemReady);
        assertEquals("observing", fixture.lastCoreState);
        assertEquals("pending:cp-telephony", fixture.lastModemState);
        assertEquals(1, fixture.brightnessWrites);
        assertEquals(1, fixture.deltaWrites);
        assertEquals(1, fixture.modemWrites);

        // The modem is applied again once, nothing else.
        fixture.cpOutcome = SdhmsReconciler.CpSyncOutcome.READY;
        reconciler.reconcile();
        assertTrue(fixture.coreReady);
        assertTrue(fixture.modemReady);
        assertEquals("observing", fixture.lastCoreState);
        assertEquals("ready", fixture.lastModemState);
        assertEquals(2, fixture.modemWrites);
        assertEquals(1, fixture.brightnessWrites);
        assertEquals(1, fixture.deltaWrites);
    }

    @Test
    public void ownerEditsIndependentSettingDuringModemRecoveryAndModemRecoveryPreservesIt() {
        OwnerReconcileFixture fixture = new OwnerReconcileFixture();
        fixture.controllerReady = true;
        fixture.cpQualified = true;
        fixture.cpOutcome = SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
        fixture.desired = new SdhmsHookConfig.Snapshot(true, false, true, false, false, false, false, 6);

        SdhmsReconciler reconciler = new SdhmsReconciler(fixture);
        reconciler.reconcile();
        assertEquals(6, fixture.liveDelta);
        assertEquals(0, fixture.brightnessWrites);

        // Brightness and delta change during modem recovery.
        fixture.liveDelta = 3;
        fixture.desired = new SdhmsHookConfig.Snapshot(true, true, true, false, false, false, false, 3);
        reconciler.reconcile();
        assertEquals(1, fixture.brightnessWrites);
        assertTrue(fixture.brightnessValue);
        assertEquals(3, fixture.liveDelta);
        assertEquals(1, fixture.deltaWrites);

        // They survive it.
        fixture.cpOutcome = SdhmsReconciler.CpSyncOutcome.READY;
        reconciler.reconcile();
        assertTrue(fixture.modemReady);
        assertEquals(1, fixture.modemWrites);
        assertEquals(1, fixture.brightnessWrites);
        assertTrue(fixture.brightnessValue);
        assertEquals(3, fixture.liveDelta);
        assertEquals(1, fixture.deltaWrites);
    }

    @Test
    public void coreUnsupportedSettingsUnreadableOrGlobalDisabledPreserveStockAndSavedChoices() {
        OwnerReconcileFixture fixture = new OwnerReconcileFixture();
        fixture.controllerReady = false;
        fixture.cpQualified = true;
        fixture.desired = new SdhmsHookConfig.Snapshot(true, true, true, true, true, true, true, 6);

        SdhmsReconciler reconciler = new SdhmsReconciler(fixture);
        for (int i = 0; i <= SdhmsReconciler.MAX_READINESS_RETRIES; i++) {
            reconciler.reconcile();
        }
        assertFalse(fixture.coreReady);
        assertFalse(fixture.modemReady);
        assertEquals("unavailable:controller-init", fixture.lastCoreState);
        assertEquals("unavailable:core", fixture.lastModemState);
        assertEquals(0, fixture.brightnessWrites);
        assertEquals(0, fixture.deltaWrites);
        assertEquals(0, fixture.modemWrites);

        // Controller ready, settings unreadable.
        fixture.controllerReady = true;
        fixture.desired = null;
        reconciler.reconcile();
        assertFalse(fixture.coreReady);
        assertEquals("pending:settings", fixture.lastCoreState);

        // Feature off: stock delta 0, no enable writes.
        fixture.desired = new SdhmsHookConfig.Snapshot(false, true, true, true, true, true, true, 6);
        fixture.cpOutcome = SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
        reconciler.reconcile();
        assertTrue(fixture.coreReady);
        assertFalse(fixture.modemReady);
        assertEquals(0, fixture.liveDelta);
        assertEquals(0, fixture.brightnessWrites);
        assertEquals(0, fixture.modemWrites);
    }

    @Test
    public void cpZeroClearReleaseIsEnabledAndBuildsExactZeroClearPayload() {
        assertTrue(SdhmsHookContract.ENABLE_CP_FORCE_SEND_REPAIR);
        // k5.r1.p(int) framing: 0x11 0x98 0x0007 enabled=0x00 mask=0x0000.
        assertArrayEquals(
                new byte[]{0x11, (byte) 0x98, 0x00, 0x07, 0x00, 0x00, 0x00},
                SdhmsCompatibility.buildCpZeroClearPayload()
        );
    }

    @Test
    public void cpZeroClearOverridesHotSamsungMasksAndDeduplicatesOnceConfirmed() {
        // Released mode targets mask 0 even under severe heat (NrCCDrop 0x40, SADisable 0x80,
        // LteCCDrop 0x100, LowTput 0x04). Stock mode keeps the raw mask.
        assertEquals(0x0000, SdhmsCompatibility.effectiveCpDesiredMask(true, 0x00C0));
        assertEquals(0x0000, SdhmsCompatibility.effectiveCpDesiredMask(true, 0x01C4));
        assertEquals(0x00C0, SdhmsCompatibility.effectiveCpDesiredMask(false, 0x00C0));
        assertEquals(0x01C4, SdhmsCompatibility.effectiveCpDesiredMask(false, 0x01C4));

        // New generation: send the clear even if sentMask is already 0.
        assertTrue(SdhmsCompatibility.shouldSendCpZeroClear(true, false, 0, false, false));
        // Switched on while 0x00C0 is in effect.
        assertTrue(SdhmsCompatibility.shouldSendCpZeroClear(true, true, 0x00C0, true, false));
        // Resend armed after a modem reset.
        assertTrue(SdhmsCompatibility.shouldSendCpZeroClear(true, true, 0, false, true));
        // Already confirmed for this generation: no repeats from the 10 s q1 tick.
        assertFalse(SdhmsCompatibility.shouldSendCpZeroClear(true, true, 0, false, false));
        // Stock mode never sends it.
        assertFalse(SdhmsCompatibility.shouldSendCpZeroClear(false, false, 0x00C0, true, true));
    }

    @Test
    public void cpSendWitnessZeroClearTracksGenerationAndInvalidatesOnChurn() {
        SdhmsCompatibility.CpSendWitness witness = new SdhmsCompatibility.CpSendWitness();
        Object owner = new Object();
        Object binder = new Object();
        Object newBinder = new Object();
        Set<Integer> subs = new HashSet<>(Arrays.asList(1, 2));
        Set<Integer> changedSubs = new HashSet<>(Collections.singletonList(1));

        assertNull(witness.beginZeroClear("boot-1:100:500", owner, binder, false, subs, true));
        assertNull(witness.beginZeroClear("boot-1:100:500", owner, binder, true, subs, false));
        assertNull(witness.beginZeroClear("boot-1:100:500", owner, binder, true, Collections.emptySet(), true));

        SdhmsCompatibility.CpSendWitness.Attempt attempt = witness.beginZeroClear(
                "boot-1:100:500", owner, binder, true, subs, true);
        assertNotNull(attempt);
        assertTrue(witness.acknowledgeZeroClear(
                attempt, "boot-1:100:500", owner, binder, true, subs, true, true, false, 0, false));
        assertTrue(witness.generationReady(
                "boot-1:100:500", owner, binder, true, subs, true, false, 0, false));

        // Subscription change or binder death invalidates readiness.
        assertFalse(witness.generationReady(
                "boot-1:100:500", owner, binder, true, changedSubs, true, false, 0, false));
        assertFalse(witness.generationReady(
                "boot-1:100:500", owner, newBinder, true, subs, true, false, 0, false));
        witness.invalidate();
        assertFalse(witness.generationReady(
                "boot-1:100:500", owner, binder, true, subs, true, false, 0, false));

        // An invalidation during the call makes acknowledgeZeroClear refuse.
        SdhmsCompatibility.CpSendWitness.Attempt interrupted = witness.beginZeroClear(
                "boot-1:100:500", owner, binder, true, subs, true);
        assertNotNull(interrupted);
        witness.invalidate();
        assertFalse(witness.acknowledgeZeroClear(
                interrupted, "boot-1:100:500", owner, binder, true, subs, true, true, false, 0, false));
    }

    @Test
    public void forceSendNeverInjectsThrottleBitsWhileMitigationIsReleased() {
        assertFalse(SdhmsCompatibility.permitsCpForceSend(true, 0x00C4));
        assertFalse(SdhmsCompatibility.permitsCpForceSend(true, 0x0004));
        assertTrue(SdhmsCompatibility.permitsCpForceSend(true, 0x0000));
        // Release off: Samsung may resynchronize whatever it wants.
        assertTrue(SdhmsCompatibility.permitsCpForceSend(false, 0x00C4));
        assertFalse(SdhmsCompatibility.permitsCpForceSend(false, -1));
        assertFalse(SdhmsCompatibility.permitsCpForceSend(false, 0x10000));
    }

    @Test
    public void unqualifiedCpPathNeverForceSendsAndStillAppliesTheModemSwitch() {
        OwnerReconcileFixture fixture = new OwnerReconcileFixture();
        fixture.controllerReady = true;
        fixture.cpQualified = false;
        fixture.cpOutcome = SdhmsReconciler.CpSyncOutcome.READY;
        fixture.desired = new SdhmsHookConfig.Snapshot(true, true, true, false, true, false, true, 3);

        SdhmsReconciler reconciler = new SdhmsReconciler(fixture);
        reconciler.reconcile();
        assertEquals(0, fixture.cpSyncCalls);
        assertTrue(fixture.coreReady);
        assertTrue(fixture.modemReady);
        assertEquals(1, fixture.modemWrites);
        assertTrue(fixture.modemValue);
        assertEquals("observing", fixture.lastCoreState);
        assertEquals("ready", fixture.lastModemState);
        assertEquals(1, fixture.brightnessWrites);
        assertEquals(3, fixture.liveDelta);

        // After telephony restarts, the modem switch is applied again, never a CP send.
        reconciler.invalidateModem();
        reconciler.reconcile();
        assertEquals(0, fixture.cpSyncCalls);
        assertTrue(fixture.modemReady);
        assertEquals(2, fixture.modemWrites);
        assertEquals("ready", fixture.lastModemState);
        assertEquals(1, fixture.brightnessWrites);
    }

    private static final class OwnerReconcileFixture implements SdhmsReconciler.Host {
        boolean controllerReady;
        boolean cpQualified;
        SdhmsHookConfig.Snapshot desired;
        SdhmsReconciler.CpSyncOutcome cpOutcome = SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;

        boolean coreReady;
        boolean modemReady;
        boolean brightnessValue;
        boolean modemValue;
        int liveDelta;
        int brightnessWrites;
        int modemWrites;
        int deltaWrites;
        int deltaResets;
        int cpuCapReleases;
        int gpuCapReleases;
        int chargingObserverUpdates;
        int scheduledRetries;
        String lastCoreState;
        String lastModemState;

        @Override public boolean isControllerReady() { return controllerReady; }
        @Override public SdhmsHookConfig.Snapshot readDesired() { return desired; }
        @Override public boolean isCpCooldownQualified() { return cpQualified; }
        @Override public void setCoreReady(boolean ready) { coreReady = ready; }
        @Override public void setModemReady(boolean ready) { modemReady = ready; }
        @Override public boolean syncBrightness(boolean enabled) {
            brightnessWrites++;
            brightnessValue = enabled;
            return true;
        }
        @Override public boolean syncModemControl(boolean enabled) {
            modemWrites++;
            modemValue = enabled;
            return true;
        }
        @Override public int readLiveDelta() { return liveDelta; }
        @Override public boolean applyStartupDelta(int delta) {
            deltaWrites++;
            liveDelta = delta;
            return true;
        }
        @Override public void resetDeltaToZero() {
            deltaResets++;
            liveDelta = 0;
        }
        @Override public void releaseCpuSiopCaps() { cpuCapReleases++; }
        @Override public void releaseGpuSiopCaps() { gpuCapReleases++; }
        @Override public void updateChargingObserver(boolean enabled) { chargingObserverUpdates++; }
        int cpSyncCalls;
        @Override public SdhmsReconciler.CpSyncOutcome synchronizeCpGeneration() {
            cpSyncCalls++;
            return cpOutcome;
        }
        @Override public void publishStatus(String coreState, String modemState) {
            lastCoreState = coreState;
            lastModemState = modemState;
        }
        @Override public void scheduleRetry(long delayMs) { scheduledRetries++; }
        @Override public void cancelRetry() {}
        @Override public void onCoreError(Throwable error) {}
    }

    private static final class ThermalService {
        public boolean D() { return true; }
        public boolean G(int flags) { return flags != 0; }
        public boolean H(int delta) { return delta == 0; }
        public boolean I(String packageName, int delta) { return packageName != null && delta == 0; }
    }

    private static final class SemDvfsManager {}

    private static final class ValidSiopCapController {
        @SuppressWarnings("unused")
        private SemDvfsManager dvfs;
        public synchronized void k(int freq, boolean override) {}
    }

    private static final class ValidChargingSiopController {
        public synchronized void k(int level, boolean override) {}
    }

    abstract static class LimiterBase {
        abstract void j(int level);

        public void k(int level, boolean override) {
            j(level);
        }
    }

    static final class LimiterRegistryFixture {
        @SuppressWarnings("unused")
        private final java.util.HashMap<String, LimiterBase> limiters = new java.util.HashMap<>();

        static LimiterRegistryFixture Z(android.content.Context context, android.os.Handler handler) {
            return null;
        }

        public LimiterBase b0(String name) {
            return limiters.get(name);
        }

        private void g0(String name, LimiterBase limiter) {
            limiters.put(name, limiter);
        }
    }

    static final class BrightnessScenario {
        LimiterRegistryFixture mLimiterHelper;
    }

    static final class ServiceFixture {
        @SuppressWarnings("unused")
        private BrightnessScenario scenario;
    }

    static final class AmbiguousRegistry {
        public LimiterBase b0(String name) {
            return null;
        }

        public LimiterBase c0(String name) {
            return null;
        }

        void g0(String name, LimiterBase limiter) {
        }
    }

    static final class AmbiguousScenario {
        AmbiguousRegistry mLimiterHelper;
    }

    static final class HiddenManagerFixture {
        @SuppressWarnings("unused")
        private static HiddenManagerFixture instance;
        @SuppressWarnings("unused")
        private LimiterBase brightness;
        @SuppressWarnings("unused")
        private java.util.List<LimiterBase> modem;

        static HiddenManagerFixture g(android.content.Context context) {
            return instance;
        }

        boolean h() {
            return false;
        }

        boolean i() {
            return false;
        }

        void k(boolean enabled) {
        }

        void l(boolean enabled) {
        }
    }

    private static final class RunnableService implements Runnable {
        @Override
        public void run() {
        }
    }
}
