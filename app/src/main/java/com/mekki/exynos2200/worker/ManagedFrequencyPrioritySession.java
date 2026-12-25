package com.mekki.exynos2200.worker;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

public final class ManagedFrequencyPrioritySession {
    public interface Port {
        String managed() throws Exception;
        String activation(HyPerClockResource resource) throws Exception;
        Opened open(HyPerClockResource resource,
                    HyPerFrequencyPriorityBackend.DesiredSource desired) throws Exception;
        default OwnedFrequencyPriorityLease.Desired effective(ManagedFrequencyPriorityIntent intent,
                OwnedFrequencyPriorityLease.Desired selected) throws Exception { return selected; }
    }

    public static final class Opened {
        public final OwnedFrequencyPriorityLease.Backend backend;
        private final AutoCloseable transport;
        public Opened(OwnedFrequencyPriorityLease.Backend backend, AutoCloseable transport) {
            this.backend = Objects.requireNonNull(backend);
            this.transport = Objects.requireNonNull(transport);
        }
        void close() throws Exception { transport.close(); }
    }

    public static final class Report {
        public final HyPerClockResource resource;
        public final ManagedFrequencyPriorityActivation activation;
        public final ManagedFrequencyPriorityIntent intent;
        public final OwnedFrequencyPriorityLease.Result result, cleanup;
        public final String issue;
        final boolean activeRenewal;
        Report(HyPerClockResource resource, ManagedFrequencyPriorityActivation activation,
               ManagedFrequencyPriorityIntent intent, OwnedFrequencyPriorityLease.Result result,
               OwnedFrequencyPriorityLease.Result cleanup, String issue, boolean activeRenewal) {
            this.resource = resource;
            this.activation = activation;
            this.intent = intent;
            this.result = result;
            this.cleanup = cleanup;
            this.issue = issue;
            this.activeRenewal = activeRenewal;
        }

        boolean confirmsBatterySuspension() {
            return absent(result) && result.temporarilySuspended;
        }

        boolean settlesBatteryHandoff() {
            return confirmsBatterySuspension() || result != null && !ongoing(result.status);
        }
    }

    private static final int MAX_OPEN_RETRIES = 5;

    private static final class Lane {
        final ManagedFrequencyPriorityActivation activation;
        final String activationText;
        final Map<Long, ManagedFrequencyPriorityIntent> seen = new LinkedHashMap<>();
        ManagedFrequencyPriorityIntent latest;
        Opened opened;
        OwnedFrequencyPriorityLease lease;
        OwnedFrequencyPriorityLease.Result last, cleanup;
        long highestRevision = -1;
        int openRetries;
        boolean failed, transportClosed;
        Lane(ManagedFrequencyPriorityActivation activation, String text) {
            this.activation = activation;
            this.activationText = text;
        }
    }

    private final String boot, worker;
    private final Port port;
    private final Map<HyPerClockResource, Lane> lanes = new EnumMap<>(HyPerClockResource.class);
    private final Map<HyPerClockResource, String> refused = new EnumMap<>(HyPerClockResource.class);
    private final Map<HyPerClockResource, Set<String>> usedSessions = new EnumMap<>(HyPerClockResource.class);
    private final Map<HyPerClockResource, ManagedFrequencyPriorityIntent> parsedIntents =
            new EnumMap<>(HyPerClockResource.class);
    private String parsedDocument;
    private OwnedFrequencyPriorityLease.Identity workerBinding;
    private boolean closed;

    public ManagedFrequencyPrioritySession(String boot, String worker, Port port) {
        String uuid = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
        require(boot != null && worker != null && boot.matches(uuid) && worker.matches(uuid),
                "frequency worker generation");
        this.boot = boot;
        this.worker = worker;
        this.port = Objects.requireNonNull(port);
    }

    private ManagedFrequencyPriorityIntent readIntent(HyPerClockResource resource) throws Exception {
        String document = port.managed();
        if (!Objects.equals(document, parsedDocument)) parsedIntents.clear();
        ManagedFrequencyPriorityIntent intent = parsedIntents.get(resource);
        if (intent == null) {
            intent = ManagedFrequencyPriorityIntent.parse(document, resource);
            parsedIntents.put(resource, intent);
            parsedDocument = document;
        }
        return intent;
    }

    private OwnedFrequencyPriorityLease.Desired desired(Lane lane) throws Exception {
        HyPerClockResource resource = lane.activation.resource;
        require(lane.activationText.equals(port.activation(resource)), "dispatch binding changed");
        ManagedFrequencyPriorityIntent intent = readIntent(resource);
        lane.activation.requireMatches(resource, boot, worker, intent);
        OwnedFrequencyPriorityLease.Desired value = intent.desiredFor(boot, lane.activation.session);
        require(intent.revision >= lane.highestRevision, "operation revision regressed");
        ManagedFrequencyPriorityIntent prior = lane.seen.get(intent.revision);
        require(prior == null || prior.operation.equals(intent.operation) &&
                prior.desiredFor(boot, lane.activation.session).same(value), "operation revision collision");
        lane.seen.put(intent.revision, intent);
        while (lane.seen.size() > 32) lane.seen.remove(lane.seen.keySet().iterator().next());
        lane.latest = intent;
        lane.highestRevision = intent.revision;
        OwnedFrequencyPriorityLease.Desired effective = port.effective(intent, value);
        require(effective.revision == value.revision && effective.explicitEnabled == value.enabled &&
                effective.ceilingKhz == value.ceilingKhz, "temporary owner changed explicit priority selection");
        return effective;
    }

    private static boolean absent(OwnedFrequencyPriorityLease.Result result) {
        return result != null && result.status == OwnedFrequencyPriorityLease.Status.OFF &&
                result.observation != null && result.observation.complete && result.observation.own == null;
    }

    private static boolean ongoing(OwnedFrequencyPriorityLease.Status status) {
        return status == OwnedFrequencyPriorityLease.Status.ACTIVE ||
                status == OwnedFrequencyPriorityLease.Status.ACTIVE_CACHED ||
                status == OwnedFrequencyPriorityLease.Status.OBSERVATION_PENDING ||
                status == OwnedFrequencyPriorityLease.Status.OFF ||
                status == OwnedFrequencyPriorityLease.Status.SUPERSEDED;
    }

    private String closeTransport(Lane lane) {
        if (lane.opened == null || lane.transportClosed) return "";
        lane.transportClosed = true;
        try { lane.opened.close(); return ""; }
        catch (Exception error) { return "transport-close-unconfirmed"; }
    }

    private Report stop(HyPerClockResource resource, Lane lane, String issue) {
        if (!lane.failed) {
            lane.failed = true;
            if (lane.lease != null) lane.cleanup = lane.lease.close();
        }
        String closeIssue = closeTransport(lane);
        if (!closeIssue.isEmpty()) issue = issue.isEmpty() ? closeIssue : issue + ";" + closeIssue;
        return report(resource, lane, issue, null);
    }

    private Report report(HyPerClockResource resource, Lane lane, String issue,
                          OwnedFrequencyPriorityLease.Result previous) {
        ManagedFrequencyPriorityIntent intent = lane.last == null ? lane.latest : lane.seen.get(lane.last.revision);
        boolean renewal = previous != null && lane.last.status == OwnedFrequencyPriorityLease.Status.ACTIVE &&
                (previous.status == OwnedFrequencyPriorityLease.Status.ACTIVE ||
                 previous.status == OwnedFrequencyPriorityLease.Status.ACTIVE_CACHED) &&
                previous.revision == lane.last.revision && previous.policyGeneration == lane.last.policyGeneration;
        return new Report(resource, lane.activation, intent, lane.last, lane.cleanup, issue, renewal);
    }

    private static boolean isTransientOpenError(Exception error) {
        if (HyPerFrequencyPriorityBackend.retryableObservationFailure(error)) return true;
        Throwable current = error;
        for (int i = 0; i < 4 && current != null; i++, current = current.getCause()) {
            String message = current.getMessage();
            if (message == null) continue;
            if (message.contains("CFM service") ||
                    message.contains("HyPer service unavailable") ||
                    message.contains("HyPer dump service") ||
                    message.contains("HyPer process changed") ||
                    message.contains("Framework lifecycle unavailable")) {
                return true;
            }
        }
        return false;
    }

    private OwnedFrequencyPriorityLease.Result openingFailure(Lane lane, Exception error) {
        String type = error.getClass().getSimpleName();
        Throwable detail = error;
        for (int i = 0; i < 3 && detail.getCause() != null; i++) {
            detail = detail.getCause();
            type += "->" + detail.getClass().getSimpleName();
        }
        boolean retryable = lane.opened == null &&
                lane.openRetries < MAX_OPEN_RETRIES &&
                isTransientOpenError(error);
        return new OwnedFrequencyPriorityLease.Result(
                retryable
                        ? OwnedFrequencyPriorityLease.Status.OBSERVATION_PENDING
                        : OwnedFrequencyPriorityLease.Status.UNCERTAIN,
                lane.latest.desiredFor(boot, lane.activation.session), -1, -1, null, "backend-open",
                OwnedFrequencyPriorityLease.boundedDiagnostic(type),
                OwnedFrequencyPriorityLease.boundedDiagnostic(detail.getMessage()));
    }

    private void requireWorkerIdentity(HyPerClockResource resource,
                                       OwnedFrequencyPriorityLease.Identity identity) {
        require(identity.boot.equals(boot) && identity.token == resource.token, "wrong backend binding");
        if (workerBinding != null) require(identity.pid == workerBinding.pid &&
                identity.birth == workerBinding.birth && identity.servicePid == workerBinding.servicePid &&
                identity.serviceBirth == workerBinding.serviceBirth &&
                identity.artifactBinding.equals(workerBinding.artifactBinding), "worker incarnation changed");
        else workerBinding = identity;
    }

    private Report verifyFailedOff(HyPerClockResource resource, Lane lane) {
        long previous = lane.highestRevision;
        OwnedFrequencyPriorityLease.Desired off;
        try {
            off = desired(lane);
            if (off.enabled || off.revision <= previous) return null;
        } catch (Exception error) { return null; }
        Opened check = null;
        OwnedFrequencyPriorityLease.Observation observation = null;
        long observedAt = -1;
        OwnedFrequencyPriorityLease.Status status = OwnedFrequencyPriorityLease.Status.UNCERTAIN;
        String issue = "off-verification-unavailable";
        boolean settled = lane.lease == null || lane.lease.canVerifyClosedAbsence() ||
                lane.cleanup != null && lane.cleanup.status == OwnedFrequencyPriorityLease.Status.OFF;
        try {
            check = port.open(resource, () -> desired(lane));
            OwnedFrequencyPriorityLease.Identity identity = check.backend.identity();
            requireWorkerIdentity(resource, identity);
            observation = check.backend.observe();
            require(observation != null && observation.complete && observation.own == null,
                    "failed resource absence not proven");
            observedAt = check.backend.elapsedMs();
            require(observedAt >= 0 && identity.same(check.backend.identity()), "off observation changed");
            if (!off.same(desired(lane))) {
                status = OwnedFrequencyPriorityLease.Status.SUPERSEDED;
                issue = "off-superseded";
            } else if (settled) {
                status = OwnedFrequencyPriorityLease.Status.OFF;
                issue = "";
            } else {
                issue = "prior-acquisition-unconfirmed";
            }
        } catch (Exception error) {
        } finally {
            if (check != null) try { check.close(); }
            catch (Exception error) {
                issue = issue.isEmpty() ? "transport-close-unconfirmed" : issue + ";transport-close-unconfirmed";
            }
        }
        long horizon = lane.cleanup == null ? -1 : lane.cleanup.leaseMayRemainUntilMs;
        lane.last = new OwnedFrequencyPriorityLease.Result(status, off, observedAt,
                status == OwnedFrequencyPriorityLease.Status.OFF ? -1 : horizon, observation);
        if (status == OwnedFrequencyPriorityLease.Status.OFF) lane.cleanup = lane.last;
        return report(resource, lane, issue, null);
    }

    public synchronized List<Report> step() {
        require(!closed, "frequency worker closed");
        List<Report> reports = new ArrayList<>();
        for (HyPerClockResource resource : HyPerClockResource.values()) {
            Lane lane = lanes.get(resource);
            String text;
            try { text = port.activation(resource); }
            catch (Exception error) {
                if (lane != null && !lane.failed) reports.add(stop(resource, lane, "dispatch-read-unavailable"));
                else if (!"read-unavailable".equals(refused.get(resource))) {
                    refused.put(resource, "read-unavailable");
                    reports.add(new Report(resource, null, null, null, null, "dispatch-read-unavailable", false));
                }
                continue;
            }
            if (lane != null && !lane.activationText.equals(text)) {
                if (!lane.failed) {
                    reports.add(stop(resource, lane, "dispatch-replaced"));
                    continue;
                }
                if (!absent(lane.cleanup) && lane.lease != null) continue;
                try {
                    require(text != null, "dispatch removed");
                    ManagedFrequencyPriorityActivation next = ManagedFrequencyPriorityActivation.parse(text);
                    require(!next.session.equals(lane.activation.session), "new session required after failure");
                } catch (Exception error) { continue; }
                lanes.remove(resource);
                lane = null;
            }
            if (lane != null && lane.failed) {
                Report off = verifyFailedOff(resource, lane);
                if (off != null) reports.add(off);
                continue;
            }
            if (lane == null) {
                if (text == null || text.equals(refused.get(resource))) continue;
                try {
                    ManagedFrequencyPriorityActivation activation = ManagedFrequencyPriorityActivation.parse(text);
                    require(activation.resource == resource, "wrong resource dispatch");
                    lane = new Lane(activation, text);
                    desired(lane); // Reject old worker/boot/saved intent before opening a backend.
                    Set<String> used = usedSessions.computeIfAbsent(resource, ignored -> new HashSet<>());
                    require(used.add(activation.session), "resource session already consumed");
                    lanes.put(resource, lane);
                    refused.remove(resource);
                } catch (Exception error) {
                    refused.put(resource, text);
                    if (lane != null && lanes.get(resource) == lane) {
                        lane.last = openingFailure(lane, error);
                        reports.add(stop(resource, lane, "backend-open-unavailable"));
                    } else reports.add(new Report(resource, null, null, null, null, "dispatch-unqualified", false));
                    continue;
                }
            }
            if (lane.lease == null) {
                try {
                    desired(lane); // Revalidate dispatch and any newer Off before opening.
                    Lane accepted = lane;
                    lane.opened = port.open(resource, () -> desired(accepted));
                    OwnedFrequencyPriorityLease.Identity identity = lane.opened.backend.identity();
                    requireWorkerIdentity(resource, identity);
                    lane.lease = new OwnedFrequencyPriorityLease(lane.opened.backend);
                    lane.openRetries = 0;
                } catch (Exception error) {
                    lane.last = openingFailure(lane, error);
                    if (lane.opened == null && lane.last.status == OwnedFrequencyPriorityLease.Status.OBSERVATION_PENDING) {
                        lane.openRetries++;
                        reports.add(report(resource, lane, "", null));
                    } else {
                        reports.add(stop(resource, lane, "backend-open-unavailable"));
                    }
                    continue;
                }
            }
            OwnedFrequencyPriorityLease.Result previous = lane.last;
            lane.last = lane.lease.step();
            if (!ongoing(lane.last.status)) reports.add(stop(resource, lane, ""));
            else if (lane.last != previous && lane.last.status != OwnedFrequencyPriorityLease.Status.ACTIVE_CACHED)
                reports.add(report(resource, lane, "", previous));
        }
        return reports;
    }

    public synchronized long nextStepDelayMs() {
        long delay = OwnedFrequencyPriorityLease.RENEW_AFTER_MS;
        for (Lane lane : lanes.values()) {
            if (lane.failed) continue;
            if (lane.lease != null) {
                delay = Math.min(delay, lane.lease.nextStepDelayMs());
            } else if (lane.last != null &&
                    lane.last.status == OwnedFrequencyPriorityLease.Status.OBSERVATION_PENDING) {
                long backoff = Math.min(4000L, 500L << Math.max(0, lane.openRetries - 1));
                delay = Math.min(delay, backoff);
            }
        }
        return delay;
    }

    public synchronized boolean allRequestsAbsent() {
        for (Lane lane : lanes.values()) {
            if (lane.failed) {
                if (lane.lease != null && !absent(lane.cleanup)) return false;
            } else if (!absent(lane.last)) return false;
        }
        return true;
    }

    public synchronized boolean hasContinuingRequest() {
        for (Lane lane : lanes.values()) if (!lane.failed && !absent(lane.last)) return true;
        return false;
    }

    public synchronized List<Report> shutdown() {
        List<Report> reports = new ArrayList<>();
        if (closed) return reports;
        closed = true;
        for (Map.Entry<HyPerClockResource, Lane> entry : lanes.entrySet())
            reports.add(stop(entry.getKey(), entry.getValue(), "worker-exit"));
        return reports;
    }
}
