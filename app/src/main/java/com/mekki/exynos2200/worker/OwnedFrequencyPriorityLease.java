package com.mekki.exynos2200.worker;

import java.util.Objects;

public class OwnedFrequencyPriorityLease {
    public static final int LEASE_MS = 8000;
    public static final int RENEWAL_LEASE_MS = 7999;
    public static final int RENEW_AFTER_MS = 4000;
    // HyPer applies queued updates late; readbacks took up to 1263 ms under load. Reread within this
    // budget and always finish a read that has started.
    static final int READBACK_RETRY_MS = 50;
    static final int READBACK_RETRY_BUDGET_MS = 1500;
    // If HyPer still lists our exact previous row, that row is live and our request is outstanding.
    // Resubmit this many times before failing closed.
    static final int MAX_UNCONFIRMED_RENEWAL_RETRIES = 2;
    static final long RENEWAL_RETRY_DELAY_MS = 250;

    static boolean supportedLease(int value) {
        return value == LEASE_MS || value == RENEWAL_LEASE_MS;
    }

    public enum Status {
        ACTIVE, ACTIVE_CACHED, OBSERVATION_PENDING, OFF, SUPERSEDED, REJECTED, CONFLICT, UNCERTAIN, SESSION_CHANGED
    }

    public static final class Identity {
        public final String boot, artifactBinding;
        public final int pid, token, servicePid;
        public final long birth, serviceBirth;
        public Identity(String boot, int pid, long birth, int token, int servicePid,
                        long serviceBirth, String artifactBinding) {
            if (boot == null || !boot.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}") ||
                    artifactBinding == null || !artifactBinding.matches("[0-9a-f]{64}") ||
                    pid <= 0 || birth <= 0 || token <= 0 || servicePid <= 0 || serviceBirth <= 0 ||
                    (long) pid + token > 46340) throw new IllegalArgumentException("session identity");
            this.boot = boot;
            this.artifactBinding = artifactBinding;
            this.pid = pid;
            this.token = token;
            this.birth = birth;
            this.servicePid = servicePid;
            this.serviceBirth = serviceBirth;
        }
        public boolean same(Identity other) {
            return other != null && boot.equals(other.boot) && artifactBinding.equals(other.artifactBinding) &&
                    pid == other.pid && birth == other.birth && token == other.token &&
                    servicePid == other.servicePid && serviceBirth == other.serviceBirth;
        }
    }

    public static final class Desired {
        public final long revision, policyGeneration;
        public final boolean enabled, explicitEnabled, temporarilySuspended;
        public final int ceilingKhz;
        public Desired(long revision, boolean enabled, int ceilingKhz) {
            this(revision, enabled, ceilingKhz, 0, false);
        }
        private Desired(long revision, boolean explicitEnabled, int ceilingKhz, long policyGeneration, boolean suspended) {
            if (revision < 0 || policyGeneration < 0 || (explicitEnabled && ceilingKhz <= 0))
                throw new IllegalArgumentException("explicit desired value");
            this.revision = revision;
            this.explicitEnabled = explicitEnabled;
            this.temporarilySuspended = explicitEnabled && suspended;
            this.enabled = explicitEnabled && !suspended;
            this.ceilingKhz = ceilingKhz;
            this.policyGeneration = policyGeneration;
        }
        public Desired withPolicy(long generation, boolean suspended) {
            return new Desired(revision, explicitEnabled, ceilingKhz, generation, suspended);
        }
        public boolean same(Desired other) {
            return other != null && revision == other.revision && enabled == other.enabled &&
                    ceilingKhz == other.ceilingKhz && explicitEnabled == other.explicitEnabled &&
                    policyGeneration == other.policyGeneration && temporarilySuspended == other.temporarilySuspended;
        }
    }

    public static final class Row {
        public final int pid, token, ceilingKhz, leaseMs;
        public final String acquisition;
        public final boolean singleQualifiedResource;
        public Row(int pid, int token, int ceilingKhz, int leaseMs, String acquisition,
                   boolean singleQualifiedResource) {
            if (acquisition == null || acquisition.isEmpty())
                throw new IllegalArgumentException("acquisition identity");
            this.pid = pid;
            this.token = token;
            this.ceilingKhz = ceilingKhz;
            this.leaseMs = leaseMs;
            this.acquisition = acquisition;
            this.singleQualifiedResource = singleQualifiedResource;
        }
        public boolean same(Row other) {
            return other != null && pid == other.pid && token == other.token &&
                    ceilingKhz == other.ceilingKhz && leaseMs == other.leaseMs &&
                    singleQualifiedResource == other.singleQualifiedResource &&
                    acquisition.equals(other.acquisition);
        }
        boolean belongsTo(Identity identity) {
            return pid == identity.pid && token == identity.token;
        }
    }

    public static final class Observation {
        public final boolean complete, otherPriorityResource;
        public final Row own;
        public final int effectiveMaxKhz;
        public final String otherPriorityDetails;
        public Observation(boolean complete, boolean otherPriorityResource, Row own, int effectiveMaxKhz) {
            this(complete, otherPriorityResource, own, effectiveMaxKhz, "");
        }
        public Observation(boolean complete, boolean otherPriorityResource, Row own, int effectiveMaxKhz,
                           String otherPriorityDetails) {
            this.complete = complete;
            this.otherPriorityResource = otherPriorityResource;
            this.own = own;
            this.effectiveMaxKhz = effectiveMaxKhz;
            this.otherPriorityDetails = Objects.requireNonNull(otherPriorityDetails);
        }
    }

    @FunctionalInterface
    public interface AcquireGuard {
        boolean begin() throws Exception;
    }

    public interface Backend {
        /** Bound to boot, own PID and birth, HyPer incarnation and artifact identity. */
        Identity identity() throws Exception;
        long elapsedMs() throws Exception;
        Desired desired() throws Exception;
        boolean supportsExactCeiling(int ceilingKhz) throws Exception;
        default boolean supportsPriorityCoexistence() throws Exception { return false; }
        Observation observe() throws Exception;
        default boolean transientObservationFailure(Exception failure) { return false; }
        default void awaitReadbackRetry() throws Exception { Thread.sleep(READBACK_RETRY_MS); }
        void acquireOwned(int ceilingKhz, int durationMs) throws Exception;
        default boolean acquireIfCurrent(int ceilingKhz, int durationMs, AcquireGuard guard) throws Exception {
            if (!guard.begin()) return false;
            acquireOwned(ceilingKhz, durationMs);
            return true;
        }
        boolean releaseOwnedIfSame(Row expected) throws Exception;
    }

    public static final class Result {
        public final Status status;
        public final long revision, observedAtMs, leaseMayRemainUntilMs, policyGeneration;
        public final boolean temporarilySuspended;
        public final Observation observation;
        public final String failureStage, failureType, failureMessage;
        public boolean canAcknowledge() {
            return status != Status.ACTIVE_CACHED && status != Status.OBSERVATION_PENDING;
        }
        Result(Status status, Desired desired, long observedAtMs, long leaseMayRemainUntilMs,
               Observation observation) {
            this(status, desired, observedAtMs, leaseMayRemainUntilMs, observation, "", "", "");
        }
        Result(Status status, Desired desired, long observedAtMs, long leaseMayRemainUntilMs,
               Observation observation, String failureStage, String failureType, String failureMessage) {
            this.failureStage = failureStage;
            this.failureType = failureType;
            this.failureMessage = failureMessage;
            this.status = status;
            this.revision = desired == null ? -1 : desired.revision;
            this.temporarilySuspended = desired != null && desired.temporarilySuspended;
            this.policyGeneration = desired == null ? -1 : desired.policyGeneration;
            this.observedAtMs = observedAtMs;
            this.leaseMayRemainUntilMs = leaseMayRemainUntilMs;
            this.observation = observation;
        }
    }

    private final Backend backend;
    private final Identity identity;
    private Row owned;
    private Desired adopted, lastDesired;
    private Observation observed;
    private long observedAt = -1, acquiredBefore = -1, mayRemainUntil = -1, lastTime = -1;
    private int effectReadbacks, effectWaits;
    private long effectReadbackElapsed, effectFirstReadElapsed, effectWaitElapsed;
    private boolean stopped, unconfirmedAcquisition;
    private PendingAcquisition pendingAcquisition;
    private int observationFailures;
    private Result terminalResult, lastResult;
    private String diagnosticStage = "", diagnosticType = "", diagnosticMessage = "";

    private static final class PendingAcquisition {
        final Desired desired;
        final Row prior;
        final int duration;
        /** Readbacks that still showed our previous row; each one triggers a resubmission. */
        int unchangedReadbacks;
        PendingAcquisition(Desired desired, Row prior, int duration) {
            this.desired = desired; this.prior = prior; this.duration = duration;
        }
        boolean awaitingResubmission() { return unchangedReadbacks > 0; }
    }

    private static final class IntentConflict extends Exception {
        private static final long serialVersionUID = 1L;
    }

    public OwnedFrequencyPriorityLease(Backend backend) throws Exception {
        this.backend = Objects.requireNonNull(backend);
        this.identity = Objects.requireNonNull(backend.identity());
    }

    private boolean sameSession() throws Exception {
        return identity.same(backend.identity());
    }

    private long now() throws Exception {
        long value = backend.elapsedMs();
        if (value < 0 || value < lastTime) throw new IllegalStateException("monotonic clock changed");
        lastTime = value;
        return value;
    }

    private Observation observe() throws Exception {
        Observation value = Objects.requireNonNull(backend.observe());
        if (!value.complete || (value.own != null && !value.own.belongsTo(identity)))
            throw new IllegalStateException("incomplete or foreign observation");
        observed = value;
        observedAt = now();
        return value;
    }

    private Observation observeEffect(Row prior, boolean released) throws Exception {
        long started = now();
        effectReadbacks = 0; effectWaits = 0;
        effectReadbackElapsed = 0; effectFirstReadElapsed = 0; effectWaitElapsed = 0;
        Observation value = observe();
        effectReadbacks++; effectReadbackElapsed = now() - started;
        effectFirstReadElapsed = effectReadbackElapsed;
        long retryStarted = now();
        for (int retry = 0; retry < READBACK_RETRY_BUDGET_MS / READBACK_RETRY_MS; retry++) {
            boolean pending = released ? prior != null && prior.same(value.own)
                    : value.own == null || prior != null &&
                    prior.ceilingKhz == value.own.ceilingKhz && prior.leaseMs == value.own.leaseMs &&
                    prior.singleQualifiedResource == value.own.singleQualifiedResource;
            long time = now();
            if (!pending || time - started >= RENEW_AFTER_MS ||
                    effectReadbacks > 1 && time - retryStarted >= READBACK_RETRY_BUDGET_MS) break;
            long waitStarted = time;
            effectWaits++;
            backend.awaitReadbackRetry();
            time = now();
            effectWaitElapsed += time - waitStarted;
            value = observe();
            effectReadbacks++; effectReadbackElapsed = now() - started;
        }
        effectReadbackElapsed = now() - started;
        return value;
    }

    private Desired desired() throws Exception {
        Desired value = Objects.requireNonNull(backend.desired());
        if (lastDesired != null && (value.revision < lastDesired.revision ||
                (value.revision == lastDesired.revision &&
                (value.explicitEnabled != lastDesired.explicitEnabled || value.ceilingKhz != lastDesired.ceilingKhz ||
                 value.policyGeneration < lastDesired.policyGeneration ||
                 value.policyGeneration == lastDesired.policyGeneration && !value.same(lastDesired)))))
            throw new IntentConflict();
        lastDesired = value;
        return value;
    }

    private Result result(Status status, Desired desired, boolean terminal) {
        stopped |= terminal;
        boolean failed = terminal && status != Status.OFF || status == Status.OBSERVATION_PENDING;
        if (status == Status.OBSERVATION_PENDING) observationFailures = Math.min(3, observationFailures + 1);
        else observationFailures = 0;
        Result value = new Result(status, desired, observedAt, mayRemainUntil, observed,
                failed ? diagnosticStage : "", failed ? diagnosticType : "", failed ? diagnosticMessage : "");
        if (terminal) terminalResult = value;
        lastResult = value;
        return value;
    }

    private boolean removeObserved() throws Exception {
        if (unconfirmedAcquisition) return false;
        if (owned == null) return true;
        if (!sameSession()) return false;
        Observation current = observe();
        if (current.own == null) {
            owned = null;
            mayRemainUntil = -1;
            return true;
        }
        if (!owned.same(current.own) || !sameSession() ||
                !backend.releaseOwnedIfSame(owned)) return false;
        current = observeEffect(owned, true);
        if (current.own != null) return false;
        owned = null;
        mayRemainUntil = -1;
        return true;
    }

    public synchronized Result step() {
        Desired desired = null;
        if (stopped) return terminalResult;
        diagnosticStage = "identity"; diagnosticType = ""; diagnosticMessage = "";
        try {
            if (!sameSession()) return result(Status.SESSION_CHANGED, null, true);
            long time = now();
            diagnosticStage = "desired";
            desired = desired();
            if (pendingAcquisition != null) {
                PendingAcquisition pending = pendingAcquisition;
                desired = pending.desired;
                if (pending.awaitingResubmission()) {
                    // With the same pid, token and duration CFM replaces our own row, so a late landing of the earlier
                    // write looks the same. acquiredBefore keeps the first submission time.
                    diagnosticStage = "prepare-acquire";
                    Desired selected = desired;
                    backend.acquireIfCurrent(selected.ceilingKhz, pending.duration, () -> {
                        if (!selected.same(desired())) return false;
                        diagnosticStage = "acquire";
                        return true;
                    });
                }
                return confirmAcquisition();
            }
            // A verified withdrawal is final for this intent. Do not dump HyPer and fsync Off every second.
            if (!desired.enabled && desired.same(adopted) && owned == null &&
                    !unconfirmedAcquisition && lastResult != null && lastResult.status == Status.OFF)
                return lastResult;
            diagnosticStage = "supported-ceiling";
            if (desired.enabled && !backend.supportsExactCeiling(desired.ceilingKhz))
                return result(Status.REJECTED, desired, true);
            if (owned != null && desired.enabled && desired.same(adopted) &&
                    time - acquiredBefore < RENEW_AFTER_MS)
                return result(Status.ACTIVE_CACHED, desired, false);
            diagnosticStage = "observe-before-acquire";
            Observation before = observe();
            diagnosticStage = "validate-prior-acquisition";
            if (before.own != null && (owned == null || !owned.same(before.own))) {
                diagnosticType = "prior-request-changed";
                return result(Status.CONFLICT, desired, true);
            }
            if (!desired.enabled) {
                if (!removeObserved()) {
                    diagnosticType = "off-cleanup-unconfirmed";
                    return result(Status.CONFLICT, desired, true);
                }
                if (!desired.same(desired())) return result(Status.SUPERSEDED, desired, false);
                adopted = desired;
                return result(Status.OFF, desired, false);
            }
            if (before.otherPriorityResource && !backend.supportsPriorityCoexistence()) {
                diagnosticType = "competing-priority-request";
                diagnosticMessage = boundedDiagnostic(before.otherPriorityDetails);
                return result(Status.CONFLICT, desired, true);
            }
            if (owned != null && before.own == null && observedAt < acquiredBefore + owned.leaseMs) {
                // The lease ended before its local expiry (Doze timer drift or HyPer housekeeping). Acquire again
                // instead of stopping the worker with a CONFLICT.
                owned = null;
                mayRemainUntil = -1;
            }
            if (!sameSession()) return result(Status.SESSION_CHANGED, desired, true);
            // HyPer keeps the timestamp when a renewal has equal values. Alternate the duration so each
            // accepted renewal can be told apart.
            int duration = before.own != null && before.own.leaseMs == LEASE_MS
                    ? RENEWAL_LEASE_MS : LEASE_MS;
            diagnosticStage = "prepare-acquire";
            Desired selected = desired;
            boolean submitted = backend.acquireIfCurrent(desired.ceilingKhz, duration, () -> {
                if (!selected.same(desired())) return false;
                acquiredBefore = now();
                mayRemainUntil = -1;
                unconfirmedAcquisition = true;
                diagnosticStage = "acquire";
                return true;
            });
            if (!submitted) return result(Status.SUPERSEDED, desired, false);
            pendingAcquisition = new PendingAcquisition(desired, before.own, duration);
            return confirmAcquisition();
        } catch (IntentConflict error) {
            diagnosticType = "IntentConflict";
            return result(Status.CONFLICT, desired, true);
        } catch (Exception error) {
            captureFailure(error);
            if (backend.transientObservationFailure(error) &&
                    (("observe-before-acquire".equals(diagnosticStage) || "prepare-acquire".equals(diagnosticStage))
                            && !unconfirmedAcquisition ||
                     "observe-after-acquire".equals(diagnosticStage) && pendingAcquisition != null))
                return result(Status.OBSERVATION_PENDING,
                        pendingAcquisition == null ? desired : pendingAcquisition.desired, false);
            return result(Status.UNCERTAIN, desired, true);
        }
    }

    private Result confirmAcquisition() throws Exception {
        PendingAcquisition pending = Objects.requireNonNull(pendingAcquisition);
        Desired desired = pending.desired;
        Row prior = pending.prior;
        int duration = pending.duration;
        diagnosticStage = "observe-after-acquire";
        Observation after = observeEffect(prior, false);
        diagnosticStage = "validate-adoption";
        Row row = after.own;
        if (prior != null && row != null && row.same(prior) && row.singleQualifiedResource &&
                pending.unchangedReadbacks < MAX_UNCONFIRMED_RENEWAL_RETRIES) {
            // HyPer has not applied our write yet, but the confirmed row is still live. Keep it and resubmit.
            pending.unchangedReadbacks++;
            diagnosticType = "renewal-readback-unchanged";
            diagnosticMessage = boundedDiagnostic("attempt " + pending.unchangedReadbacks +
                    ";expected-lease " + duration + ";observed-lease " + row.leaseMs +
                    ";reads " + effectReadbacks + ";read-ms " + effectReadbackElapsed);
            return result(Status.OBSERVATION_PENDING, desired, false);
        }
        if (row == null || !row.singleQualifiedResource || row.leaseMs != duration ||
                row.ceilingKhz != desired.ceilingKhz ||
                (prior != null && row.same(prior))) {
            diagnosticType = "adoption-unverified";
            diagnosticMessage = boundedDiagnostic("expected-lease=" + duration + ";observed-lease=" +
                    (row == null ? "absent" : Integer.toString(row.leaseMs)) +
                    ";prior-same=" + (prior != null && prior.same(row)) +
                    ";reads=" + effectReadbacks + ";read-ms=" + effectReadbackElapsed +
                    ";first-ms=" + effectFirstReadElapsed + ";waits=" + effectWaits +
                    ";wait-ms=" + effectWaitElapsed);
            if (row != null && (prior == null || !row.same(prior))) {
                owned = row;
                unconfirmedAcquisition = false;
                removeObserved();
            }
            return result(Status.UNCERTAIN, desired, true);
        }
        owned = row;
        pendingAcquisition = null;
        unconfirmedAcquisition = false;
        mayRemainUntil = Math.addExact(observedAt, duration);
        adopted = desired;
        if (!sameSession()) return result(Status.SESSION_CHANGED, desired, true);
        if (!desired.same(desired())) {
            if (!removeObserved()) return result(Status.UNCERTAIN, desired, true);
            return result(Status.SUPERSEDED, desired, false);
        }
        return result(Status.ACTIVE, desired, false);
    }

    public synchronized long nextStepDelayMs() {
        if (lastResult != null && lastResult.status == Status.OBSERVATION_PENDING)
            return pendingAcquisition != null && pendingAcquisition.awaitingResubmission()
                    ? RENEWAL_RETRY_DELAY_MS : 1000L << Math.max(0, observationFailures - 1);
        if (stopped || owned == null) return RENEW_AFTER_MS;
        try {
            return Math.max(1, Math.min(RENEW_AFTER_MS, acquiredBefore + RENEW_AFTER_MS - now()));
        } catch (Exception unavailable) { return 1; }
    }

    private void captureFailure(Throwable error) {
        diagnosticType = error.getClass().getSimpleName();
        Throwable detail = error;
        for (int i = 0; i < 3 && detail.getCause() != null; i++) {
            detail = detail.getCause();
            diagnosticType += "->" + detail.getClass().getSimpleName();
        }
        diagnosticMessage = boundedDiagnostic(detail.getMessage());
    }

    static String boundedDiagnostic(String text) {
        if (text == null) return "";
        String clean = text.replaceAll("[\\p{Cntrl}=]", " ");
        return clean.substring(0, Math.min(clean.length(), 160));
    }

    synchronized boolean canVerifyClosedAbsence() {
        return stopped && !unconfirmedAcquisition && pendingAcquisition == null;
    }

    public synchronized Result close() {
        Desired desired = lastDesired != null ? lastDesired : adopted;
        stopped = true;
        diagnosticStage = "cleanup"; diagnosticType = ""; diagnosticMessage = "";
        try {
            if (!sameSession()) return result(Status.SESSION_CHANGED, desired, true);
            if (unconfirmedAcquisition) {
                diagnosticType = "prior-acquisition-unconfirmed";
                return result(Status.UNCERTAIN, desired, true);
            }
            return result(removeObserved() ? Status.OFF : Status.CONFLICT, desired, true);
        } catch (Exception error) {
            captureFailure(error);
            return result(Status.UNCERTAIN, desired, true);
        }
    }
}
