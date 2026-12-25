package com.mekki.exynos2200.worker;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class PriorityWorkerResilienceTest {

    @Test
    public void delayedWakeVerifiesRenewalWithoutResubmitting() throws Exception {
        class Backend implements OwnedFrequencyPriorityLease.Backend {
            long clock;
            int writes;
            final OwnedFrequencyPriorityLease.Identity owner = new OwnedFrequencyPriorityLease.Identity(
                    "00000000-0000-0000-0000-000000000001", 123, 100, 75, 456, 200,
                    "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
            OwnedFrequencyPriorityLease.Row visible, pending;
            public OwnedFrequencyPriorityLease.Identity identity() { return owner; }
            public long elapsedMs() { return clock; }
            public OwnedFrequencyPriorityLease.Desired desired() {
                return new OwnedFrequencyPriorityLease.Desired(1, true, 2707000);
            }
            public boolean supportsExactCeiling(int khz) { return khz == 2707000; }
            public OwnedFrequencyPriorityLease.Observation observe() {
                return new OwnedFrequencyPriorityLease.Observation(true, false, visible, 2707000);
            }
            public void acquireOwned(int khz, int duration) {
                pending = new OwnedFrequencyPriorityLease.Row(owner.pid, owner.token, khz, duration,
                        Integer.toString(++writes), true);
                if (writes == 1) visible = pending;
            }
            public void awaitReadbackRetry() {
                clock += 5091;
                visible = pending;
            }
            public boolean releaseOwnedIfSame(OwnedFrequencyPriorityLease.Row row) { return false; }
        }
        Backend backend = new Backend();
        OwnedFrequencyPriorityLease lease = new OwnedFrequencyPriorityLease(backend);
        assertEquals(OwnedFrequencyPriorityLease.Status.ACTIVE, lease.step().status);
        backend.clock += OwnedFrequencyPriorityLease.RENEW_AFTER_MS;
        assertEquals(OwnedFrequencyPriorityLease.Status.ACTIVE, lease.step().status);
        assertEquals(7999, backend.visible.leaseMs);
        assertEquals(2, backend.writes);
    }

    /** HyPer fake whose acquisitions show up only when the test lets them land. */
    private static final class LaggingHyPer implements OwnedFrequencyPriorityLease.Backend {
        long clock;
        int writes;
        /** Acquisitions numbered >= landFrom show up after landAfterMs of readback waits. */
        int landFrom = 1;
        long landAfterMs;
        int ceilingKhz = 2707000;
        long revision = 1;
        final OwnedFrequencyPriorityLease.Identity owner = new OwnedFrequencyPriorityLease.Identity(
                "00000000-0000-0000-0000-000000000001", 123, 100, 75, 456, 200,
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        OwnedFrequencyPriorityLease.Row visible, pending;
        long pendingSince;
        public OwnedFrequencyPriorityLease.Identity identity() { return owner; }
        public long elapsedMs() { return clock; }
        public OwnedFrequencyPriorityLease.Desired desired() {
            return new OwnedFrequencyPriorityLease.Desired(revision, true, ceilingKhz);
        }
        public boolean supportsExactCeiling(int khz) { return khz == 2707000 || khz == 2400000; }
        public OwnedFrequencyPriorityLease.Observation observe() {
            if (pending != null && writes >= landFrom && clock - pendingSince >= landAfterMs) visible = pending;
            return new OwnedFrequencyPriorityLease.Observation(true, false, visible, ceilingKhz);
        }
        public void acquireOwned(int khz, int duration) {
            pending = new OwnedFrequencyPriorityLease.Row(owner.pid, owner.token, khz, duration,
                    Integer.toString(++writes), true);
            pendingSince = clock;
        }
        public void awaitReadbackRetry() { clock += OwnedFrequencyPriorityLease.READBACK_RETRY_MS; }
        public boolean releaseOwnedIfSame(OwnedFrequencyPriorityLease.Row row) { return false; }
        void land() { visible = pending; }
    }

    private static LaggingHyPer activeAfterInitialAcquire(OwnedFrequencyPriorityLease[] out) throws Exception {
        LaggingHyPer backend = new LaggingHyPer();
        OwnedFrequencyPriorityLease lease = new OwnedFrequencyPriorityLease(backend);
        assertEquals(OwnedFrequencyPriorityLease.Status.ACTIVE, lease.step().status);
        assertEquals(OwnedFrequencyPriorityLease.LEASE_MS, backend.visible.leaseMs);
        out[0] = lease;
        return backend;
    }

    @Test
    public void renewalLandingWithinFifteenHundredMsConfirmsInOneStep() throws Exception {
        OwnedFrequencyPriorityLease[] lease = new OwnedFrequencyPriorityLease[1];
        LaggingHyPer backend = activeAfterInitialAcquire(lease);
        backend.landAfterMs = 1250; // Observed live: CPU_UFC readback took 1263 ms.
        backend.clock += OwnedFrequencyPriorityLease.RENEW_AFTER_MS;
        OwnedFrequencyPriorityLease.Result renewed = lease[0].step();
        assertEquals(renewed.failureType + " " + renewed.failureMessage,
                OwnedFrequencyPriorityLease.Status.ACTIVE, renewed.status);
        assertEquals(OwnedFrequencyPriorityLease.RENEWAL_LEASE_MS, backend.visible.leaseMs);
    }

    @Test
    public void renewalReadbackLagStaysPendingThenConfirmsOnRetry() throws Exception {
        OwnedFrequencyPriorityLease[] lease = new OwnedFrequencyPriorityLease[1];
        LaggingHyPer backend = activeAfterInitialAcquire(lease);
        backend.landFrom = 3; // The first renewal write is coalesced; the retried write lands.
        backend.clock += OwnedFrequencyPriorityLease.RENEW_AFTER_MS;
        OwnedFrequencyPriorityLease.Result lagging = lease[0].step();
        assertEquals(OwnedFrequencyPriorityLease.Status.OBSERVATION_PENDING, lagging.status);
        assertEquals("validate-adoption", lagging.failureStage);
        assertEquals("renewal-readback-unchanged", lagging.failureType);
        assertTrue(lagging.failureMessage, lagging.failureMessage.startsWith("attempt 1;"));
        assertFalse(lagging.canAcknowledge());
        assertTrue(lease[0].nextStepDelayMs() <= 500);
        backend.clock += lease[0].nextStepDelayMs();
        OwnedFrequencyPriorityLease.Result confirmed = lease[0].step();
        assertEquals(confirmed.failureType + " " + confirmed.failureMessage,
                OwnedFrequencyPriorityLease.Status.ACTIVE, confirmed.status);
        assertEquals(OwnedFrequencyPriorityLease.RENEWAL_LEASE_MS, backend.visible.leaseMs);
        assertEquals(3, backend.writes);
    }

    @Test
    public void renewalThatLandsBetweenStepsIsAdoptedNotTreatedAsForeign() throws Exception {
        OwnedFrequencyPriorityLease[] lease = new OwnedFrequencyPriorityLease[1];
        LaggingHyPer backend = activeAfterInitialAcquire(lease);
        backend.landFrom = Integer.MAX_VALUE; // Nothing lands during the readback window.
        backend.clock += OwnedFrequencyPriorityLease.RENEW_AFTER_MS;
        assertEquals(OwnedFrequencyPriorityLease.Status.OBSERVATION_PENDING, lease[0].step().status);
        backend.land(); // The delayed 7999 ms renewal becomes visible before the retry.
        backend.clock += lease[0].nextStepDelayMs();
        OwnedFrequencyPriorityLease.Result confirmed = lease[0].step();
        assertEquals(confirmed.failureType + " " + confirmed.failureMessage,
                OwnedFrequencyPriorityLease.Status.ACTIVE, confirmed.status);
        assertEquals(OwnedFrequencyPriorityLease.RENEWAL_LEASE_MS, backend.visible.leaseMs);
    }

    @Test
    public void ceilingChangeReadbackLagStaysPendingWhileOwnRowIsUnchanged() throws Exception {
        OwnedFrequencyPriorityLease[] lease = new OwnedFrequencyPriorityLease[1];
        LaggingHyPer backend = activeAfterInitialAcquire(lease);
        backend.landFrom = 3;
        backend.revision = 2;
        backend.ceilingKhz = 2400000;
        OwnedFrequencyPriorityLease.Result lagging = lease[0].step();
        assertEquals(OwnedFrequencyPriorityLease.Status.OBSERVATION_PENDING, lagging.status);
        backend.clock += lease[0].nextStepDelayMs();
        OwnedFrequencyPriorityLease.Result confirmed = lease[0].step();
        assertEquals(OwnedFrequencyPriorityLease.Status.ACTIVE, confirmed.status);
        assertEquals(2400000, backend.visible.ceilingKhz);
    }

    @Test
    public void renewalReadbackUnchangedFailsClosedAfterRetryBudget() throws Exception {
        OwnedFrequencyPriorityLease[] lease = new OwnedFrequencyPriorityLease[1];
        LaggingHyPer backend = activeAfterInitialAcquire(lease);
        backend.landFrom = Integer.MAX_VALUE;
        backend.clock += OwnedFrequencyPriorityLease.RENEW_AFTER_MS;
        for (int attempt = 1; attempt <= OwnedFrequencyPriorityLease.MAX_UNCONFIRMED_RENEWAL_RETRIES; attempt++) {
            OwnedFrequencyPriorityLease.Result lagging = lease[0].step();
            assertEquals(OwnedFrequencyPriorityLease.Status.OBSERVATION_PENDING, lagging.status);
            backend.clock += lease[0].nextStepDelayMs();
        }
        OwnedFrequencyPriorityLease.Result failed = lease[0].step();
        assertEquals(OwnedFrequencyPriorityLease.Status.UNCERTAIN, failed.status);
        assertEquals("adoption-unverified", failed.failureType);
        assertTrue(FrequencyFrameworkLifecycle.recoverableLaneFailure(failed));
        assertEquals(failed, lease[0].step());
    }

    @Test
    public void initialAdoptionWithoutVisibleRowStillFailsClosedImmediately() throws Exception {
        LaggingHyPer backend = new LaggingHyPer();
        backend.landFrom = Integer.MAX_VALUE;
        OwnedFrequencyPriorityLease lease = new OwnedFrequencyPriorityLease(backend);
        OwnedFrequencyPriorityLease.Result failed = lease.step();
        assertEquals(OwnedFrequencyPriorityLease.Status.UNCERTAIN, failed.status);
        assertEquals("adoption-unverified", failed.failureType);
    }

    @Test
    public void onlyTerminalResultsWriteTheFirstFailureReceipt() throws Exception {
        OwnedFrequencyPriorityLease[] lease = new OwnedFrequencyPriorityLease[1];
        LaggingHyPer backend = activeAfterInitialAcquire(lease);
        backend.landFrom = Integer.MAX_VALUE;
        backend.clock += OwnedFrequencyPriorityLease.RENEW_AFTER_MS;
        OwnedFrequencyPriorityLease.Result lagging = lease[0].step();
        assertFalse(ManagedFrequencyPriorityWorker.writesFailureReceipt(lagging));
        OwnedFrequencyPriorityLease.Result failed = null;
        for (int i = 0; i < 4 && (failed == null || failed.status != OwnedFrequencyPriorityLease.Status.UNCERTAIN); i++) {
            backend.clock += lease[0].nextStepDelayMs();
            failed = lease[0].step();
        }
        assertTrue(ManagedFrequencyPriorityWorker.writesFailureReceipt(failed));
    }

    @Test
    public void cfmDisconnectIsNotClassifiedAsMissingHyPer() {
        assertFalse(FrequencyFrameworkLifecycle.missingHyPer(
                1234, "identity", "IllegalStateException", "CFM service connection ended"));
        assertTrue(FrequencyFrameworkLifecycle.missingHyPer(
                1234, "identity", "IllegalStateException", "HyPer process changed"));
        assertTrue(FrequencyFrameworkLifecycle.missingHyPer(
                1234, "snapshot", "IllegalStateException", "HyPer dump service died"));
    }

    @Test
    public void cgroupDetachRecognizesUidPidHierarchy() throws Exception {
        final boolean[] moved = {false};
        FrequencyWorkerCgroup.Outcome outcome = FrequencyWorkerCgroup.detach(new FrequencyWorkerCgroup.Access() {
            @Override
            public String membership() {
                return moved[0] ? "0::/\n" : "0::/uid_0/pid_4567\n";
            }

            @Override
            public void moveCurrentProcessToRoot() {
                moved[0] = true;
            }
        });
        assertEquals(FrequencyWorkerCgroup.Outcome.DETACHED, outcome);
        assertTrue(moved[0]);
    }
}
