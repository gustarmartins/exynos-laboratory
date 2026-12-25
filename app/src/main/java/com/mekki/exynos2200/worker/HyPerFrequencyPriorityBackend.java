package com.mekki.exynos2200.worker;

import java.util.HashSet;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

public class HyPerFrequencyPriorityBackend implements OwnedFrequencyPriorityLease.Backend, AutoCloseable {
    static final int GPU_MAX = 0x20001002;
    static final int GPU_MIN = 0x20001001;
    static final int CPU_MIN = 0x12001001;
    static final int TIMEOUT = -16777216;
    static final int HINT = 1100;
    static final int REJECTED_MINIMUM = -999;

    public interface DesiredSource {
        OwnedFrequencyPriorityLease.Desired read() throws Exception;
    }

    interface Access extends AutoCloseable {
        OwnedFrequencyPriorityLease.Identity identity() throws Exception;
        void verifyArtifacts() throws Exception;
        default void verifyLittleHeadroomBinding() throws Exception {
            throw new IllegalStateException("LITTLE hold binding unavailable");
        }
        /** LITTLE cluster range. Defaults to Exynos 2200. */
        default int[] littlePolicyRangeKhz() throws Exception { return new int[]{400000,1824000}; }
        long elapsedMs() throws Exception;
        int[] frequencies(int resource) throws Exception;
        String dump() throws Exception;
        default void awaitBusyReadRetry() throws Exception { Thread.sleep(75); }
        int effectiveMaximumKhz() throws Exception;
        default boolean supportsPriorityCoexistence() throws Exception { return false; }
        boolean processExited(int pid, long birth) throws Exception;
        void acquireSelf(int hint, int[] resources) throws Exception;
        void releaseSelf() throws Exception;
        @Override void close();
    }

    private final Access access;
    private final DesiredSource desired;
    private final OwnedFrequencyPriorityLease.Identity binding;
    private final Set<Integer> ceilings;
    private final Set<Integer> driverTable;
    private final int neutralMinimum,headroomMaximum;
    private boolean closed;

    private final HyPerClockResource resource;

    HyPerFrequencyPriorityBackend(Access access, DesiredSource desired, HyPerClockResource resource) throws Exception {
        this.access = Objects.requireNonNull(access);
        this.desired = Objects.requireNonNull(desired);
        this.resource = Objects.requireNonNull(resource);
        access.verifyArtifacts();
        binding = Objects.requireNonNull(access.identity());
        require(binding.token==resource.token,"wrong resource token");
        driverTable = positiveTable(access.frequencies(resource.resourceId));
        neutralMinimum=Collections.min(driverTable);
        headroomMaximum=Collections.max(driverTable);
        ceilings = resource.priority ? driverTable : Collections.singleton(headroomMaximum);
        if (resource.priority) verifyRejectingMinimums();
        else verifyHeadroom();
        require(snapshot().own(binding) == null, "own token already exists; do not adopt it");
    }

    private static Set<Integer> positiveTable(int[] values) {
        require(values != null && values.length > 0 && values.length <= 256, "frequency table unavailable");
        Set<Integer> result = new HashSet<>();
        for (int value:values)
            require(value > 0 && result.add(value), "invalid or duplicate frequency");
        return result;
    }

    private void verifyRejectingMinimums() throws Exception {
        for (int resource:new int[]{CPU_MIN,GPU_MIN}) {
            int[] values = access.frequencies(resource);
            require(values != null && values.length > 0 && values.length <= 256, "minimum table unavailable");
            for (int value:values) require(value > REJECTED_MINIMUM, "minimum suppression no longer qualified");
        }
    }

    private void verifyHeadroom() throws Exception {
        int[] range=access.littlePolicyRangeKhz();
        require(resource==HyPerClockResource.LITTLE_HEADROOM && range.length==2 && neutralMinimum==range[0] &&
                headroomMaximum==range[1] && range[0]<range[1],"unqualified LITTLE range");
        access.verifyLittleHeadroomBinding();
    }

    private OwnedFrequencyPriorityLease.Row ownedRow(HyperGpuRequestSnapshot.Entry entry) {
        if (entry==null) return null;
        if (resource.priority) return entry.ownedRow(binding,resource);
        require(entry.pid==binding.pid && entry.requestId==HyperGpuRequestSnapshot.requestId(binding.pid,binding.token),
                "foreign headroom request");
        return new OwnedFrequencyPriorityLease.Row(binding.pid,binding.token,headroomMaximum,
                entry.leaseMs,entry.acquisition,entry.singleNeutralLittle && entry.littleMinKhz==neutralMinimum);
    }

    private void requireBinding() throws Exception {
        require(!closed && binding.same(access.identity()), "frequency backend generation changed");
    }

    final synchronized HyperGpuRequestSnapshot snapshot() throws Exception {
        for (int attempt = 0; ; attempt++) {
            requireBinding();
            String raw = access.dump();
            requireBinding();
            try {
                return HyperGpuRequestSnapshot.parse(raw);
            } catch (HyperGpuRequestSnapshot.BusySnapshotException busy) {
                if (attempt == 4) throw busy;
                access.awaitBusyReadRetry();
            }
        }
    }

    @Override public OwnedFrequencyPriorityLease.Identity identity() throws Exception {
        require(!closed,"frequency backend closed");
        return access.identity();
    }

    @Override public boolean transientObservationFailure(Exception failure) {
        return retryableObservationFailure(failure);
    }

    static boolean retryableObservationFailure(Exception failure) {
        return failure instanceof HyperGpuRequestSnapshot.BusySnapshotException ||
                failure instanceof BoundedHyPerDump.DeadlineExceededException;
    }

    @Override public long elapsedMs() throws Exception { return access.elapsedMs(); }
    @Override public OwnedFrequencyPriorityLease.Desired desired() throws Exception { return desired.read(); }
    @Override public boolean supportsExactCeiling(int value) { return ceilings.contains(value); }

    @Override public boolean supportsPriorityCoexistence() throws Exception {
        requireBinding();
        return access.supportsPriorityCoexistence();
    }

    public int[] supportedCeilingsKhz() {
        return ceilings.stream().mapToInt(Integer::intValue).sorted().toArray();
    }

    public long verifyExitedSessionAbsent(int priorPid, long priorBirth) throws Exception {
        require(priorBirth > 0,"previous worker birth required");
        HyperGpuRequestSnapshot.requestId(priorPid,binding.token);
        access.verifyArtifacts();
        requireBinding();
        require(access.processExited(priorPid,priorBirth),"previous frequency worker still alive");
        require(snapshot().request(priorPid,binding.token)==null,"previous frequency request remains");
        require(access.processExited(priorPid,priorBirth),"previous worker exit not stable");
        requireBinding();
        return access.elapsedMs();
    }

    @Override public synchronized OwnedFrequencyPriorityLease.Observation observe() throws Exception {
        HyperGpuRequestSnapshot snapshot = snapshot();
        HyperGpuRequestSnapshot.Entry entry = snapshot.own(binding);
        int effective = access.effectiveMaximumKhz();
        require(resource.validEffective(effective),"effective maximum unavailable");
        requireBinding();
        return new OwnedFrequencyPriorityLease.Observation(true,snapshot.otherPriority(binding,resource),
                ownedRow(entry),effective,
                snapshot.otherPriorityDetails(binding, resource));
    }

    @Override public synchronized void acquireOwned(int ceilingKhz, int durationMs) throws Exception {
        acquireIfCurrent(ceilingKhz, durationMs, () -> true);
    }

    @Override public synchronized boolean acquireIfCurrent(int ceilingKhz, int durationMs,
            OwnedFrequencyPriorityLease.AcquireGuard guard) throws Exception {
        requireBinding();
        require(OwnedFrequencyPriorityLease.supportedLease(durationMs) && ceilings.contains(ceilingKhz),
                "unsupported exact frequency request");
        access.verifyArtifacts();
        if (!resource.priority) verifyHeadroom();
        requireBinding();
        if (!guard.begin()) return false;
        if (resource.priority)
            access.acquireSelf(HINT,new int[]{CPU_MIN,REJECTED_MINIMUM,GPU_MIN,REJECTED_MINIMUM,
                    resource.resourceId,ceilingKhz,TIMEOUT,durationMs});
        else access.acquireSelf(-999,new int[]{resource.resourceId,neutralMinimum,TIMEOUT,durationMs});
        return true;
    }

    @Override public synchronized boolean releaseOwnedIfSame(OwnedFrequencyPriorityLease.Row expected) throws Exception {
        requireBinding();
        require(expected != null && expected.pid == binding.pid && expected.token == binding.token,
                "foreign release identity");
        access.verifyArtifacts();
        HyperGpuRequestSnapshot.Entry current = snapshot().own(binding);
        if (current == null) return true;
        if (!expected.same(ownedRow(current))) return false;
        requireBinding();
        access.releaseSelf();
        return true; // The lifecycle core still requires observed absence.
    }

    @Override public synchronized void close() {
        if (!closed) {
            closed = true;
            access.close();
        }
    }
}
