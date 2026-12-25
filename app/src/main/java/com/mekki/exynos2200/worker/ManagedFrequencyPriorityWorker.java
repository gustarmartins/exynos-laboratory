package com.mekki.exynos2200.worker;

import android.os.FileObserver;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

public final class ManagedFrequencyPriorityWorker implements ManagedFrequencyPrioritySession.Port {
    private static final Path CANONICAL_CTL = Paths.get("/data/adb/modules/exynos2200_perf/system/bin/exynos2200-perfctl");
    private static Path resolveController() {
        return CANONICAL_CTL;
    }

    private static final ThreadLocal<byte[]> DOCUMENT_READ_BUFFER =
            ThreadLocal.withInitial(() -> new byte[4096]);
    private final Path root, workerRoot, activations;
    private final String boot, worker;
    private BatteryClockController battery;
    private java.lang.Process frameworkRecovery;
    private OwnedFrequencyPriorityLease.Identity endedHyPer;
    private String laneRecoveryCause;
    private final int pid;
    private final long birth;
    private final Semaphore changed = new Semaphore(0);
    private final List<FileObserver> observers = new ArrayList<>();
    private final Map<HyPerClockResource, OwnedFrequencyPriorityLease.Identity> bindings =
            new EnumMap<>(HyPerClockResource.class);

    private boolean retirementAdmitted(Path marker) {
        try {
            ManagedFrequencyPriorityRetirement retirement =
                    ManagedFrequencyPriorityRetirement.parse(read(marker));
            Path journal = root.resolve("requests").resolve(retirement.operation);
            directory(journal);
            if (Files.exists(journal.resolve("receipt.json"), LinkOption.NOFOLLOW_LINKS)) return false;
            if (!ManagedFrequencyPriorityRetirement.withinDeadline(
                    read(journal.resolve("recovery-deadline")).trim(), SystemClock.elapsedRealtime())) return false;
            return retirement.admits(boot, worker, pid, birth, managed(),
                    read(journal.resolve("request")), read(journal.resolve("revision")));
        } catch (Exception invalid) { return false; }
    }

    private ManagedFrequencyPriorityWorker(Path root, String boot, String worker) throws Exception {
        require(Process.myUid() == 0, "root worker required");
        String uuid = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
        require(boot.matches(uuid) && worker.matches(uuid), "worker arguments");
        require(root.isAbsolute() && root.normalize().equals(root), "module state directory");
        directory(root);
        this.root = root; this.boot = boot; this.worker = worker;
        this.pid = Process.myPid();
        String stat = read(Paths.get("/proc/" + pid + "/stat")).trim();
        require(stat.startsWith(pid + " (") && stat.contains(") "), "worker stat");
        birth = Long.parseLong(stat.substring(stat.lastIndexOf(") ") + 2).split("\\s+")[19]);
        workerRoot = root.resolve("frequency-sessions").resolve(worker);
        activations = workerRoot.resolve("activations");
        directory(workerRoot); directory(activations);
        currentBoot();
    }

    private static void directory(Path path) throws Exception {
        require(Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().equals(path),
                "prepared canonical directory required");
    }

    private static String name(HyPerClockResource resource) {
        return ManagedFrequencyPriorityRecovery.resourceKey(resource);
    }

    private void currentBoot() throws Exception {
        require(read(Paths.get("/proc/sys/kernel/random/boot_id")).trim().equals(boot), "boot changed");
        directory(root); directory(workerRoot); directory(activations);
    }

    static String read(Path path) throws Exception {
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS), "regular document required");
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buffer = DOCUMENT_READ_BUFFER.get();
            int length = 0;
            while (length < buffer.length) {
                int count = in.read(buffer, length, buffer.length - length);
                if (count == -1) return new String(buffer, 0, length, StandardCharsets.UTF_8);
                length += count;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(length);
            out.write(buffer, 0, length);
            int count;
            while ((count = in.read(buffer)) != -1) {
                require(out.size() + count <= 65536, "module document bound");
                out.write(buffer, 0, count);
            }
            return out.toString("UTF-8");
        }
    }

    @Override public String managed() throws Exception {
        currentBoot(); return read(root.resolve("managed.v1"));
    }

    @Override public OwnedFrequencyPriorityLease.Desired effective(ManagedFrequencyPriorityIntent intent,
            OwnedFrequencyPriorityLease.Desired selected) throws Exception {
        return battery == null ? selected : battery.effective(intent, selected);
    }

    @Override public String activation(HyPerClockResource resource) throws Exception {
        currentBoot();
        Path path = activations.resolve(name(resource) + ".v1");
        return Files.notExists(path, LinkOption.NOFOLLOW_LINKS) ? null : read(path);
    }

    private Path resourceRoot(ManagedFrequencyPriorityActivation activation) throws Exception {
        Path path = root.resolve(activation.resource.sessionDirectory)
                .resolve(activation.session);
        directory(path); directory(path.resolve("results"));
        return path;
    }

    @Override public ManagedFrequencyPrioritySession.Opened open(HyPerClockResource resource,
            HyPerFrequencyPriorityBackend.DesiredSource desired) throws Exception {
        resourceRoot(ManagedFrequencyPriorityActivation.parse(activation(resource)));
        HyPerFrequencyPriorityBackend backend = openBackend(resource, desired);
        try {
            OwnedFrequencyPriorityLease.Identity identity = backend.identity();
            require(identity.pid == pid && identity.birth == birth, "different worker process");
            bindings.put(resource, identity);
            return new ManagedFrequencyPrioritySession.Opened(backend, backend);
        } catch (Exception error) { backend.close(); throw error; }
    }

    private static boolean sameContent(Path path, byte[] expected) throws Exception {
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS), "regular document required");
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = DOCUMENT_READ_BUFFER.get();
            int offset = 0, count;
            while ((count = input.read(buffer)) != -1) {
                if (count > expected.length - offset) return false;
                for (int i = 0; i < count; i++) if (buffer[i] != expected[offset + i]) return false;
                offset += count;
            }
            return offset == expected.length;
        }
    }

    private static void atomic(Path destination, String text) throws Exception {
        atomic(destination, text, true);
    }

    private static void atomic(Path destination, String text, boolean sync) throws Exception {
        directory(destination.getParent());
        require(!Files.isSymbolicLink(destination), "symbolic result path");
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS) && sameContent(destination, bytes)) return;
        Path temporary = Files.createTempFile(destination.getParent(), ".frequency-write-", ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temporary.toFile())) {
                out.write(bytes);
                if (sync) out.getFD().sync();
            }
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }

    private String identity(String phase) {
        return "schema=2\nboot=" + boot + "\nworker_session=" + worker + "\npid=" + pid +
                "\nbirth=" + birth + "\nphase=" + phase + "\nretirement_schema=1\nbattery_schema=1\nframework_recovery_schema=1\n";
    }

    private void owner(String phase) throws Exception { atomic(workerRoot.resolve("owner.v1"), identity(phase)); }

    private final Map<HyPerClockResource, OwnedFrequencyPriorityLease.Result> batteryAcknowledgements =
            new java.util.EnumMap<>(HyPerClockResource.class);

    /**
     * failure.v1 is first-write-wins, so a recovered transient event must not occupy it. Those stay
     * in status.v1.
     */
    static boolean writesFailureReceipt(OwnedFrequencyPriorityLease.Result result) {
        return result != null && !result.failureStage.isEmpty() &&
                result.status != OwnedFrequencyPriorityLease.Status.OBSERVATION_PENDING;
    }

    private void publish(ManagedFrequencyPrioritySession.Report report) throws Exception {
        String phase = report.cleanup != null || !report.issue.isEmpty() ? "STOPPED" : "RUNNING";
        String body = identity(phase) + "resource=" + name(report.resource) + "\nissue=" + report.issue + "\n";
        if (report.activation == null) {
            atomic(workerRoot.resolve(name(report.resource) + "-refusal.v1"), body); return;
        }
        body += "session=" + report.activation.session + "\n";
        OwnedFrequencyPriorityLease.Identity binding = bindings.get(report.resource);
        if (binding != null) body += "service_pid=" + binding.servicePid + "\nservice_birth=" + binding.serviceBirth +
                "\nartifact_binding=" + binding.artifactBinding + "\ntoken=" + binding.token + "\n";
        String ownerBody = body;
        OwnedFrequencyPriorityLease.Result result = report.result;
        body += "status=" + (result == null ? "UNCERTAIN" : result.status) + "\n";
        if (result != null) {
            body += "failure_stage=" + result.failureStage + "\n" +
                    "failure_type=" + result.failureType + "\n" +
                    "failure_message=" + result.failureMessage + "\n";
            body += "policy_suspended=" + (result.temporarilySuspended ? 1 : 0) + "\n";
            body += "policy_generation=" + result.policyGeneration + "\n";
            body += "revision=" + result.revision + "\nobserved_ms=" + result.observedAtMs +
                    "\npossible_until_ms=" + result.leaseMayRemainUntilMs + "\n";
            if (result.observation != null) {
                OwnedFrequencyPriorityLease.Row own = result.observation.own;
                body += "effective_kind=" + report.resource.effectiveKind +
                        "\neffective_max_khz=" + result.observation.effectiveMaxKhz +
                        "\nother_priority_present=" + (result.observation.otherPriorityResource ? 1 : 0) +
                        "\nother_priority_details=" + OwnedFrequencyPriorityLease.boundedDiagnostic(
                                result.observation.otherPriorityDetails) +
                        "\nown_present=" + (own == null ? 0 : 1) + "\n";
                if (own != null) body += "acquisition=" + own.acquisition + "\nlease_ms=" + own.leaseMs + "\n";
            }
        }
        if (report.intent != null) body += "operation=" + report.intent.operation + "\nenabled=" +
                (report.intent.enabled ? 1 : 0) + "\nmax_khz=" + report.intent.ceilingKhz + "\n";
        body += "cleanup=" + (report.cleanup == null ? "not_requested" : report.cleanup.status) + "\n";
        Path session = resourceRoot(report.activation);
        Path receipt = report.intent != null && result != null && result.canAcknowledge()
                ? session.resolve("results").resolve(report.intent.revision + "." + report.intent.operation) : null;
        if (writesFailureReceipt(result) &&
                !Files.exists(session.resolve("failure.v1"), LinkOption.NOFOLLOW_LINKS))
            atomic(session.resolve("failure.v1"), body);
        boolean acknowledgedRenewal = report.activeRenewal && receipt != null &&
                Files.isRegularFile(receipt, LinkOption.NOFOLLOW_LINKS);
        atomic(session.resolve("status.v1"), body, !acknowledgedRenewal);
        atomic(session.resolve("owner.v1"), ownerBody);
        if (battery != null && report.settlesBatteryHandoff() &&
                batteryAcknowledgements.put(report.resource, result) != result) battery.signal(true);
        if (receipt != null && !Files.exists(receipt, LinkOption.NOFOLLOW_LINKS)) atomic(receipt, body);
        if (report.cleanup != null) atomic(session.resolve("cleanup.v1"), ownerBody +
                "status=" + report.cleanup.status + "\nobserved_ms=" + report.cleanup.observedAtMs +
                "\nown_present=" + (report.cleanup.observation == null ? -1 : report.cleanup.observation.own == null ? 0 : 1) + "\n");
    }

    private void publishAll(List<ManagedFrequencyPrioritySession.Report> reports) throws Exception {
        Exception failure = null;
        for (ManagedFrequencyPrioritySession.Report report : reports) {
            try { publish(report); } catch (Exception error) { if (failure == null) failure = error; }
        }
        if (failure != null) throw failure;
    }

    private void stepSession(ManagedFrequencyPrioritySession session, FrequencyFrameworkLifecycle framework)
            throws Exception {
        List<ManagedFrequencyPrioritySession.Report> reports = session.step();
        publishAll(reports);
        for (ManagedFrequencyPrioritySession.Report report : reports) {
            OwnedFrequencyPriorityLease.Identity binding = bindings.get(report.resource);
            OwnedFrequencyPriorityLease.Result result = report.result;
            if (result == null) continue;
            if (binding != null &&
                    (result.status == OwnedFrequencyPriorityLease.Status.UNCERTAIN ||
                     result.status == OwnedFrequencyPriorityLease.Status.SESSION_CHANGED) &&
                    FrequencyFrameworkLifecycle.missingHyPer(binding.servicePid, result.failureStage,
                            result.failureType, result.failureMessage)) {
                endedHyPer = binding;
                framework.serviceEnded();
                break;
            }
            if (FrequencyFrameworkLifecycle.recoverableLaneFailure(result)) {
                laneRecoveryCause = result.status + ":" + result.failureStage + ":" + result.failureType;
                framework.serviceEnded();
                break;
            }
        }
    }

    static boolean watchedDocument(int event, String name, String document) {
        if ((event & FileObserver.MOVED_FROM) != 0) return ".lock".equals(name) && ".lock".equals(document);
        if (".lock".equals(name) && (event & FileObserver.DELETE) == 0) return false;
        return name == null || (document == null ? name.endsWith(".v1") : name.equals(document));
    }

    @SuppressWarnings("deprecation")
    static FileObserver observeDocuments(Path path, java.util.function.Consumer<String> changed, String... documents) {
        int events = FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE | FileObserver.DELETE |
                FileObserver.DELETE_SELF | FileObserver.MOVE_SELF;
        if (Arrays.asList(documents).contains(".lock")) events |= FileObserver.MOVED_FROM;
        return new FileObserver(path.toString(), events) {
            @Override public void onEvent(int event, String name) {
                boolean matched = documents.length == 0 && watchedDocument(event, name, null);
                for (String document : documents) if (watchedDocument(event, name, document)) matched = true;
                if (matched) changed.accept(name);
            }
        };
    }

    private void watch(Path path, String... documents) {
        FileObserver observer = observeDocuments(path, name -> {
            if (".lock".equals(name)) {
                if (battery != null) battery.controllerReleased();
                return;
            }
            if (battery != null && (name == null || "battery-rule.v1".equals(name) || "battery-manual.v1".equals(name) ||
                    "managed.v1".equals(name) && battery.keepingAlive())) battery.signal(true);
            wake();
        }, documents);
        observers.add(observer); observer.startWatching();
    }

    private void wake() { if (changed.availablePermits() == 0) changed.release(); }

    private FrequencyFrameworkLifecycle frameworkLifecycle() throws Exception {
        return new FrequencyFrameworkLifecycle(new FrequencyFrameworkLifecycle.Port() {
            @Override public AutoCloseable subscribe(Runnable died) throws Exception {
                try (BoundedFrequencyCalls setup = new BoundedFrequencyCalls()) {
                    return setup.call("Framework lifecycle subscription", 6000, () -> {
                        Method getService = Class.forName("android.os.ServiceManager")
                                .getMethod("getService", String.class);
                        IBinder service = null;
                        long deadline = SystemClock.elapsedRealtime() + 5000L;
                        while (service == null) {
                            service = (IBinder) getService.invoke(null, "activity");
                            if (service != null || SystemClock.elapsedRealtime() >= deadline) break;
                            Thread.sleep(250);
                        }
                        require(service != null, "Framework lifecycle unavailable");
                        IBinder boundService = service;
                        IBinder.DeathRecipient recipient = died::run;
                        try { boundService.linkToDeath(recipient, 0); }
                        catch (RemoteException endedBeforeSubscription) {
                            died.run();
                            return () -> { };
                        }
                        return () -> boundService.unlinkToDeath(recipient, 0);
                    });
                }
            }

            @Override public void requestRecovery() throws Exception {
                currentBoot();
                String reason = endedHyPer != null
                        ? "reason=hyper-process-ended\nservice_pid=" + endedHyPer.servicePid +
                                "\nservice_birth=" + endedHyPer.serviceBirth
                        : laneRecoveryCause != null
                                ? "reason=lane-uncertain-recovery\ncause=" +
                                        OwnedFrequencyPriorityLease.boundedDiagnostic(laneRecoveryCause)
                                : "reason=activity-binder-ended";
                atomic(workerRoot.resolve("framework-ended.v1"), identity("RUNNING") +
                        reason + "\nobserved_ms=" + SystemClock.elapsedRealtime() + "\n");
                frameworkRecovery = new ProcessBuilder("timeout", "210", "sh",
                        resolveController().toString(),
                        "frequency-service-recovery-wait", boot, worker, Integer.toString(pid), Long.toString(birth))
                        .redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(Paths.get("/dev/null").toFile()))
                        .redirectOutput(workerRoot.resolve("framework-recovery.log").toFile()).start();
            }

            @Override public boolean recoveryRunning() {
                return frameworkRecovery != null && frameworkRecovery.isAlive();
            }
        }, this::wake);
    }

    private boolean finishIdle(ManagedFrequencyPrioritySession session, FrequencyFrameworkLifecycle framework,
                               FileLock lock, FileLock legacyLock) throws Exception {
        try (PerformanceControllerLock controllerLock = PerformanceControllerLock.acquire(root)) {
            if (controllerLock == null) return false;
            stepSession(session, framework);
            if (session.hasContinuingRequest() || battery != null && battery.keepingAliveUnderControllerLock()) return false;
            if (!framework.tryBeginIdleExit()) return false;
            publishAll(session.shutdown());
            owner("STOPPED");
            legacyLock.release(); lock.release(); return true;
        }
    }

    private boolean finishRetirement(ManagedFrequencyPrioritySession session,
                                     FileLock lock, FileLock legacyLock) throws Exception {
        Path marker = workerRoot.resolve("retire.v1");
        if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!retirementAdmitted(marker)) return false;
        try (PerformanceControllerLock controllerLock = PerformanceControllerLock.acquire(root)) {
            if (controllerLock == null) return false;
            currentBoot();
            if (!retirementAdmitted(marker)) return false;
            publishAll(session.shutdown());
            owner("STOPPED");
            legacyLock.release(); lock.release();
            return true;
        }
    }

    private static FileLock[] acquireLocksWithRetry(
            FileChannel shared,
            FileChannel legacy,
            long timeoutMs,
            String errorMessage
    ) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (true) {
            FileLock first = null;
            FileLock second = null;
            try {
                first = shared.tryLock();
                if (first != null) {
                    second = legacy.tryLock();
                    if (second != null) return new FileLock[]{first, second};
                    first.release();
                    first = null;
                }
            } catch (Exception error) {
                if (second != null) try { second.release(); } catch (Exception ignored) { }
                if (first != null) try { first.release(); } catch (Exception ignored) { }
                throw error;
            }
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw new IllegalStateException(errorMessage);
            }
            Thread.sleep(100);
        }
    }

    private void run() throws Exception {
        Path ownLock = root.resolve("frequency-session.lock"), legacyLock = root.resolve("gpu-session.lock");
        require(!Files.isSymbolicLink(ownLock) && !Files.isSymbolicLink(legacyLock), "symbolic worker lock");
        try (FileChannel shared = FileChannel.open(ownLock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileChannel legacy = FileChannel.open(legacyLock, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            FileLock[] acquired = acquireLocksWithRetry(shared, legacy, 3000L, "another priority worker owns the module");
            FileLock lock = acquired[0], oldLock = acquired[1];
            try {
                battery = new BatteryClockController(root, resolveController(),
                        workerRoot, boot, this::wake);
                owner("STARTING"); watch(root, "managed.v1", "battery-rule.v1", "battery-manual.v1", "battery-lease.v1", ".lock");
                watch(activations); watch(workerRoot, "retire.v1");
                ManagedFrequencyPrioritySession session = new ManagedFrequencyPrioritySession(boot, worker, this);
                try (FrequencyFrameworkLifecycle framework = frameworkLifecycle()) {
                    owner("RUNNING");
                    while (true) {
                        if (finishRetirement(session, lock, oldLock)) return;
                        try { framework.step(); }
                        catch (Exception failure) {
                            atomic(workerRoot.resolve("framework-recovery-error.v1"), "schema=1\nissue=" +
                                    OwnedFrequencyPriorityLease.boundedDiagnostic(failure.getMessage()) + "\n");
                        }
                        battery.step();
                        stepSession(session, framework);
                        boolean recovering = framework.keepingAlive();
                        if (!recovering && !session.hasContinuingRequest() && !battery.keepingAlive() &&
                                finishIdle(session, framework, lock, oldLock)) return;
                        long delay = Math.min(session.hasContinuingRequest() ? session.nextStepDelayMs() : Long.MAX_VALUE,
                                battery.nextDelayMs());
                        if (recovering) delay = Math.min(delay, 1000);
                        if (delay == Long.MAX_VALUE && !battery.keepingAlive()) delay = 1000;
                        changed.tryAcquire(delay, TimeUnit.MILLISECONDS); changed.drainPermits();
                    }
                } finally {
                    try { battery.close(); publishAll(session.shutdown()); }
                    finally { for (FileObserver observer : observers) observer.stopWatching(); owner("STOPPED"); }
                }
            } finally {
                try { if (oldLock.isValid()) oldLock.release(); } catch (Exception ignored) { }
                try { if (lock.isValid()) lock.release(); } catch (Exception ignored) { }
            }
        }
    }

    private static HyPerFrequencyPriorityBackend openBackend(HyPerClockResource resource,
            HyPerFrequencyPriorityBackend.DesiredSource desired) throws Exception {
        switch(resource) {
            case GPU: return HyPerGpuPriorityBackend.open(desired);
            case CPU_UFC: return HyPerCpuPriorityBackend.open(desired);
            case LITTLE_HEADROOM: return HyPerLittleHeadroomBackend.open(desired);
            default: throw new IllegalArgumentException("unknown frequency resource");
        }
    }

    private void verifyRecoveryUnlocked(HyPerClockResource resource, String session) throws Exception {
        String dispatchText = activation(resource);
        ManagedFrequencyPriorityActivation dispatch = ManagedFrequencyPriorityActivation.parse(dispatchText);
        ManagedFrequencyPriorityIntent intent = ManagedFrequencyPriorityIntent.parse(managed(), resource);
        Path sessionRoot = resourceRoot(dispatch);
        Path owner = sessionRoot.resolve("owner.v1");
        if (Files.notExists(owner, LinkOption.NOFOLLOW_LINKS)) owner = sessionRoot.resolve("launch.v1");
        Path ownerPath = owner;
        String ownerText = read(ownerPath);
        ManagedFrequencyPriorityRecovery prior = ManagedFrequencyPriorityRecovery.parse(ownerText, dispatch,
                intent, resource, boot, worker, session);
        HyPerFrequencyPriorityBackend.DesiredSource desired = () -> {
            require(ownerText.equals(read(ownerPath)) &&
                    dispatchText.equals(activation(resource)), "recovery identity changed");
            ManagedFrequencyPriorityIntent current = ManagedFrequencyPriorityIntent.parse(managed(), resource);
            dispatch.requireMatches(resource, boot, worker, current);
            require(current.operation.equals(intent.operation), "recovery operation changed");
            return current.desiredFor(boot, session);
        };
        OwnedFrequencyPriorityLease.Desired before = desired.read();
        try (HyPerFrequencyPriorityBackend backend = openBackend(resource, desired)) {
            long observed = backend.verifyExitedSessionAbsent(prior.pid, prior.birth);
            require(before.same(desired.read()), "intent changed during recovery proof");
            OwnedFrequencyPriorityLease.Identity service = backend.identity();
            System.out.println("schema=2\nresource=" + name(resource) + "\nboot=" + boot +
                    "\nworker_session=" + worker + "\nsession=" + session + "\npid=" + prior.pid +
                    "\nbirth=" + prior.birth + "\nstatus=OFF\nown_present=0\nobserved_ms=" + observed +
                    "\nservice_pid=" + service.servicePid + "\nservice_birth=" + service.serviceBirth +
                    "\nartifact_binding=" + service.artifactBinding + "\ntoken=" + service.token);
        }
    }

    private void verifyRecovery(HyPerClockResource resource, String session) throws Exception {
        Path ownLock = root.resolve("frequency-session.lock"), legacyLock = root.resolve("gpu-session.lock");
        require(!Files.isSymbolicLink(ownLock) && !Files.isSymbolicLink(legacyLock), "symbolic worker lock");
        try (FileChannel shared = FileChannel.open(ownLock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileChannel legacy = FileChannel.open(legacyLock, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            FileLock[] acquired = acquireLocksWithRetry(shared, legacy, 3000L, "a priority worker still owns the module");
            try {
                verifyRecoveryUnlocked(resource, session);
            } finally {
                try { if (acquired[1].isValid()) acquired[1].release(); } catch (Exception ignored) { }
                try { if (acquired[0].isValid()) acquired[0].release(); } catch (Exception ignored) { }
            }
        }
    }

    private void verifyRecoveryAll(String[] specs) throws Exception {
        Path ownLock = root.resolve("frequency-session.lock"), legacyLock = root.resolve("gpu-session.lock");
        require(!Files.isSymbolicLink(ownLock) && !Files.isSymbolicLink(legacyLock), "symbolic worker lock");
        try (FileChannel shared = FileChannel.open(ownLock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileChannel legacy = FileChannel.open(legacyLock, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            FileLock[] acquired = acquireLocksWithRetry(shared, legacy, 3000L, "a priority worker still owns the module");
            try {
                for (String spec : specs) {
                    int sep = spec.indexOf(':');
                    require(sep > 0 && sep < spec.length() - 1, "invalid recovery spec");
                    HyPerClockResource resource = ManagedFrequencyPriorityRecovery.resource(spec.substring(0, sep));
                    String session = spec.substring(sep + 1);
                    System.out.println("===RECOVERY:" + name(resource) + "===");
                    verifyRecoveryUnlocked(resource, session);
                }
            } finally {
                try { if (acquired[1].isValid()) acquired[1].release(); } catch (Exception ignored) { }
                try { if (acquired[0].isValid()) acquired[0].release(); } catch (Exception ignored) { }
            }
        }
    }

    static String failureDiagnostic(String[] args, Exception error) {
        String action = args.length > 0 && (args[0].equals("check") ||
                args[0].equals("capabilities") || args[0].equals("recover") ||
                args[0].equals("recover-all")) ? args[0] : "worker";
        Throwable detail = error;
        for (int i = 0; i < 3 && detail.getCause() != null; i++) detail = detail.getCause();
        return "Frequency " + action + " failed: " + error.getClass().getSimpleName() +
                ": " + OwnedFrequencyPriorityLease.boundedDiagnostic(detail.getMessage());
    }

    public static void main(String[] args) {
        try {
            require(Process.myUid() == 0, "root entrypoint required");
            if (args.length == 1 && args[0].equals("capabilities-all")) {
                String boot = read(Paths.get("/proc/sys/kernel/random/boot_id")).trim();
                StringBuilder output = new StringBuilder("{\"schema\":1,\"boot\":\"").append(boot)
                        .append("\",\"resources\":{");
                boolean first = true;
                for (HyPerClockResource resource : HyPerClockResource.values()) {
                    if (!first) output.append(','); first = false;
                    output.append('"').append(name(resource)).append("\":");
                    String row;
                    try (HyPerFrequencyPriorityBackend backend = openBackend(resource,
                            () -> new OwnedFrequencyPriorityLease.Desired(0, false, 0))) {
                        require(boot.equals(backend.identity().boot), "Capability boot changed");
                        int[] ceilings = backend.supportedCeilingsKhz();
                        row = "{\"schema\":1,\"available\":true,\"resource\":\"" + name(resource) +
                                "\",\"effective_kind\":\"" + resource.effectiveKind + "\",\"boot\":\"" + boot +
                                "\",\"ceilings_khz\":" + java.util.Arrays.toString(ceilings) + "}";
                    } catch (Exception unavailable) {
                        row = "{\"schema\":1,\"available\":false,\"resource\":\"" + name(resource) + "\"}";
                        System.err.println("Frequency capabilities unavailable for " + name(resource) + ": " +
                                failureDiagnostic(args, unavailable));
                    }
                    output.append(row);
                }
                require(boot.equals(read(Paths.get("/proc/sys/kernel/random/boot_id")).trim()), "Capability boot changed");
                System.out.println(output.append("}}"));
                System.exit(0);
            }
            if ((args.length == 2 && args[0].equals("capabilities")) ||
                    (args.length == 3 && args[0].equals("check"))) {
                HyPerClockResource resource = ManagedFrequencyPriorityRecovery.resource(args[1]);
                try (HyPerFrequencyPriorityBackend backend = openBackend(resource,
                        () -> new OwnedFrequencyPriorityLease.Desired(0, false, 0))) {
                    if (args[0].equals("check")) {
                        require(backend.supportsExactCeiling(Integer.parseInt(args[2])), "unsupported exact ceiling");
                        System.out.println("qualified");
                    } else {
                        System.out.println("{\"schema\":1,\"available\":true,\"resource\":\"" + name(resource) +
                                "\",\"effective_kind\":\"" + resource.effectiveKind +
                                "\",\"boot\":\"" + backend.identity().boot + "\",\"ceilings_khz\":" +
                                java.util.Arrays.toString(backend.supportedCeilingsKhz()) + "}");
                    }
                }
                System.exit(0);
            }
            if (args.length == 6 && args[0].equals("recover")) {
                HyPerClockResource resource = ManagedFrequencyPriorityRecovery.resource(args[1]);
                new ManagedFrequencyPriorityWorker(Paths.get(args[2]), args[3], args[4])
                        .verifyRecovery(resource, args[5]);
                System.exit(0);
            }
            if (args.length >= 5 && args[0].equals("recover-all")) {
                String[] specs = Arrays.copyOfRange(args, 4, args.length);
                new ManagedFrequencyPriorityWorker(Paths.get(args[1]), args[2], args[3])
                        .verifyRecoveryAll(specs);
                System.exit(0);
            }
            require(args.length == 3, "state directory, boot and worker session required");
            ManagedFrequencyPriorityWorker worker =
                    new ManagedFrequencyPriorityWorker(Paths.get(args[0]), args[1], args[2]);
            FrequencyWorkerCgroup.Outcome group = FrequencyWorkerCgroup.detach(
                    new FrequencyWorkerCgroup.Access() {
                        @Override public String membership() throws Exception {
                            return read(Paths.get("/proc/self/cgroup"));
                        }
                        @Override public void moveCurrentProcessToRoot() throws Exception {
                            Path target = Paths.get("/sys/fs/cgroup/cgroup.procs");
                            require(!Files.isSymbolicLink(target), "symbolic cgroup root");
                            Files.write(target, "0\n".getBytes(StandardCharsets.UTF_8),
                                    StandardOpenOption.WRITE);
                        }
                    });
            System.out.println("Frequency worker cgroup: " + group);
            worker.run();
            System.exit(0);
        } catch (Exception error) {
            System.err.println(failureDiagnostic(args, error));
            boolean checkingRecovery = args.length > 0 && ("recover".equals(args[0]) || "recover-all".equals(args[0]));
            System.exit(checkingRecovery && error instanceof BoundedHyPerDump.DeadlineExceededException ? 75 : 2);
        }
    }
}
