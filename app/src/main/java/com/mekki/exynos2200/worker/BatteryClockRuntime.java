package com.mekki.exynos2200.worker;

import android.os.Process;
import android.os.SystemClock;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.mekki.exynos2200.worker.BatteryClockLease.*;

final class BatteryClockRuntime implements Port {
    private final Path root, controller;
    private final String boot;
    private BatteryClockDocuments.Configuration configuration;
    private FrequencyArtifactStamp stateStamp;
    private State cachedState;
    private static final Path CPU = Paths.get("/sys/devices/system/cpu/cpufreq");
    private static final Path CPU_REQUEST = Paths.get("/sys/devices/platform/exynos-acme/freq_qos_max");
    private static final Path CPU_REQUEST_NOTE = Paths.get("/sys/module/exynos_acme/notes/.note.gnu.build-id");
    private static final Path GPU_MODULE = Paths.get("/sys/module/sgpu");
    private static final Path GPU_REQUEST_ROOT = Paths.get("/sys/kernel/gpu");
    private static final Path SYS_MODULE_ROOT = Paths.get("/sys/module");

    /**
     * On Qualcomm kernels with cpufreq_limit and sched_walt, a non-WALT governor that sets
     * governor_data panics in cpufreq_walt_get_adaptive_freq.
     */
    static boolean isCflmWaltUnsafeGovernor(Path sysModuleRoot, Path policyFolder, String governor) {
        if (sysModuleRoot == null || policyFolder == null || governor == null) return false;
        if (!Files.isDirectory(sysModuleRoot.resolve("cpufreq_limit"))) return false;
        boolean hasWalt = Files.isDirectory(sysModuleRoot.resolve("sched_walt"))
                || Files.isDirectory(policyFolder.resolve("walt"));
        if (!hasWalt) {
            try {
                String available = kernel(policyFolder.resolve("scaling_available_governors"));
                hasWalt = java.util.Arrays.asList(available.split("\\s+")).contains("walt");
            } catch (Exception ignored) { }
        }
        if (!hasWalt) return false;
        return !("walt".equals(governor) || "performance".equals(governor) || "powersave".equals(governor));
    }

    BatteryClockRuntime(Path root, Path controller, String boot) throws Exception {
        require(Process.myUid() == 0 && root.isAbsolute() && root.toRealPath().equals(root), "Module root identity");
        this.root = root; this.controller = controller; this.boot = boot;
        require(boot.equals(read(Paths.get("/proc/sys/kernel/random/boot_id")).trim()), "Current boot required");
    }
    private static void require(boolean valid, String detail) {
        if (!valid) throw new IllegalStateException(detail);
    }
    static String read(Path path) throws Exception {
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS), "Regular module document required");
        try (InputStream input = Files.newInputStream(path); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = input.read(buffer)) >= 0) {
                require(output.size() + count <= 65536, "Module document bound"); output.write(buffer, 0, count);
            }
            byte[] bytes = output.toByteArray(); String text = new String(bytes, StandardCharsets.UTF_8);
            require(java.util.Arrays.equals(bytes, text.getBytes(StandardCharsets.UTF_8)), "Document UTF-8");
            return text;
        }
    }
    static void atomic(Path path, String text) throws Exception {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        require(bytes.length <= 65536 && !Files.isSymbolicLink(path), "Atomic document bound");
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && read(path).equals(text)) return;
        Path temp = Files.createTempFile(path.getParent(), ".battery-write-", ".tmp");
        try {
            try (FileOutputStream output = new FileOutputStream(temp.toFile())) {
                output.write(bytes); output.getFD().sync();
            }
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            try (FileChannel directory = FileChannel.open(path.getParent(), StandardOpenOption.READ)) { directory.force(true); }
        } finally { Files.deleteIfExists(temp); }
    }
    static BatteryClockDocuments.Configuration disabled() {
        return new BatteryClockDocuments.Configuration(new BatteryClockRule("none", "", false, 15, true,
                BatteryClockRule.Mode.DEFAULTS, Collections.emptyMap()), Collections.emptyMap());
    }
    BatteryClockDocuments.Configuration configuration() throws Exception {
        Path path = root.resolve("battery-rule.v1");
        return Files.notExists(path, LinkOption.NOFOLLOW_LINKS) ? disabled() : BatteryClockDocuments.configuration(read(path));
    }
    boolean enabled() throws Exception { return configuration().rule.enabled; }

    State update(BatteryClockRule.Sample sample) throws Exception {
        try (PerformanceControllerLock lock = PerformanceControllerLock.acquire(root, controller.getParent().resolve("exynos2200-perf-fsync"),
                Integer.toString(Process.myPid()))) {
            if (lock == null) return null;
            require(boot().equals(boot), "Boot changed");
            configuration = configuration();
            return new BatteryClockLease(this).update(configuration.rule, sample);
        }
    }
    @Override public String boot() throws Exception { return read(Paths.get("/proc/sys/kernel/random/boot_id")).trim(); }
    @Override public String newId() { return "battery-" + UUID.randomUUID(); }
    @Override public synchronized State load() throws Exception {
        Path path = root.resolve("battery-lease.v1");
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) { stateStamp = null; cachedState = null; return null; }
        require(!Files.isSymbolicLink(path), "Regular lease document required");
        FrequencyArtifactStamp before = FrequencyArtifactStamp.capture(path);
        if (before.canReuseDigest() && before.same(stateStamp)) return cachedState;
        State state = BatteryClockDocuments.state(read(path));
        FrequencyArtifactStamp after = FrequencyArtifactStamp.capture(path);
        require(before.same(after), "Lease publication changed during read");
        stateStamp = after; cachedState = state;
        return state;
    }
    @Override public Map<String, String> priorityBindings() throws Exception {
        String document = read(root.resolve("managed.v1"));
        return priorityBindings(document, BatteryClockDocuments.parse(document));
    }

    private Map<String, String> priorityBindings(String document, Map<String, String> values) {
        Map<String, String> bindings = new LinkedHashMap<>();
        for (HyPerClockResource resource : HyPerClockResource.values()) {
            if (!boot.equals(values.get(resource.intentPrefix + "BOOT"))) continue;
            ManagedFrequencyPriorityIntent intent = ManagedFrequencyPriorityIntent.parse(document, resource);
            if (intent.enabled) bindings.put(ManagedFrequencyPriorityRecovery.resourceKey(resource), BatteryClockRecovery.binding(intent));
        }
        return bindings;
    }
    OwnedFrequencyPriorityLease.Desired effective(ManagedFrequencyPriorityIntent intent,
            OwnedFrequencyPriorityLease.Desired selected) throws Exception {
        State state = load();
        if (state == null || !state.boot.equals(boot)) return selected;
        boolean active = state.phase == Phase.PREPARING || state.phase == Phase.ACTIVE || state.phase == Phase.ENDING;
        boolean suspended = active && BatteryClockRecovery.binding(intent).equals(
                state.priorities.get(ManagedFrequencyPriorityRecovery.resourceKey(intent.resource)));
        long epoch = Math.addExact(Math.multiplyExact(state.generation, 2), active ? 0 : 1);
        return selected.withPolicy(epoch, suspended);
    }
    static PriorityHandoff withdrawalStatus(Map<String, String> proof, String binding, String worker,
            String resource, long generation) {
        String[] identity = binding.split("\\|", -1);
        if (worker == null || worker.isEmpty() || !worker.equals(proof.get("worker_session")) ||
                !resource.equals(proof.get("resource")) || identity.length != 4 ||
                !identity[0].equals(proof.get("boot")) || !identity[1].equals(proof.get("session")) ||
                !identity[2].equals(proof.get("revision")) || !identity[3].equals(proof.get("operation")))
            return PriorityHandoff.PENDING;
        if (Long.toString(Math.multiplyExact(generation, 2)).equals(proof.get("policy_generation")) &&
                "1".equals(proof.get("policy_suspended")) && "OFF".equals(proof.get("status")) &&
                "0".equals(proof.get("own_present"))) return PriorityHandoff.READY;
        if ("STOPPED".equals(proof.get("phase"))) {
            switch (proof.getOrDefault("status", "")) {
                case "UNCERTAIN": case "CONFLICT": case "REJECTED": case "SESSION_CHANGED":
                    return PriorityHandoff.STOPPED;
                default: break;
            }
        }
        return PriorityHandoff.PENDING;
    }

    @Override public PriorityHandoff priorityHandoff(State state) throws Exception {
        String document = read(root.resolve("managed.v1"));
        Map<String, String> values = BatteryClockDocuments.parse(document);
        Map<String, String> current = priorityBindings(document, values);
        PriorityHandoff result = PriorityHandoff.READY;
        for (HyPerClockResource resource : HyPerClockResource.values()) {
            String key = ManagedFrequencyPriorityRecovery.resourceKey(resource), binding = state.priorities.get(key);
            if (binding == null || !binding.equals(current.get(key))) continue;
            String[] identity = binding.split("\\|", -1);
            Path status = root.resolve(resource.sessionDirectory).resolve(identity[1]).resolve("status.v1");
            PriorityHandoff lane = Files.isRegularFile(status, LinkOption.NOFOLLOW_LINKS)
                    ? withdrawalStatus(BatteryClockDocuments.parse(read(status)), binding,
                            values.get("FREQUENCY_WORKER_SESSION"), key, state.generation)
                    : PriorityHandoff.PENDING;
            if (lane == PriorityHandoff.STOPPED) return lane;
            if (lane == PriorityHandoff.PENDING) result = lane;
        }
        return result;
    }
    private void archivePrevious(State next) throws Exception {
        State previous = load();
        if (previous == null || previous.id.equals(next.id) || previous.fields.isEmpty() && previous.priorities.isEmpty()) return;
        require(previous.id.matches("battery-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"), "Lease record identity");
        Path history = root.resolve("battery-history");
        if (Files.notExists(history, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(history);
        require(Files.isDirectory(history, LinkOption.NOFOLLOW_LINKS) && history.toRealPath().equals(history), "History directory identity");
        atomic(history.resolve(previous.id + ".v1"), BatteryClockDocuments.encode(previous));
        List<Path> records = new ArrayList<>();
        try (java.nio.file.DirectoryStream<Path> paths = Files.newDirectoryStream(history)) {
            for (Path path : paths) if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
                    path.getFileName().toString().matches("battery-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.v1")) records.add(path);
        }
        records.sort((left, right) -> {
            try { return Files.getLastModifiedTime(left).compareTo(Files.getLastModifiedTime(right)); }
            catch (Exception unavailable) { throw new IllegalStateException("History metadata unavailable", unavailable); }
        });
        for (int i = 0; i < records.size() - 32; i++) Files.delete(records.get(i));
    }
    @Override public void store(State state) throws Exception {
        archivePrevious(state);
        atomic(root.resolve("battery-lease.v1"), BatteryClockDocuments.encode(state));
        JSONObject publicState = new JSONObject().put("schema", 1).put("boot", state.boot).put("id", state.id)
                .put("rule", state.rule).put("generation", state.generation).put("phase", state.phase.name());
        JSONArray fields = new JSONArray();
        for (Field field : state.fields.values()) fields.put(new JSONObject().put("key", field.plan.key)
                .put("phase", field.phase.name()).put("exact", field.plan.exact).put("detail", field.detail));
        publicState.put("fields", fields).put("priorities", new JSONObject(state.priorities));
        atomic(root.resolve("battery-status.json"), publicState.toString() + "\n");
    }
    private Map<String, String> managed() throws Exception { return BatteryClockDocuments.parse(read(root.resolve("managed.v1"))); }
    private String manualVersion(String key) throws Exception {
        Path path = root.resolve("battery-manual.v1");
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return "none";
        String version = BatteryClockDocuments.parse(read(path)).get(key);
        return version == null ? "none" : version;
    }
    private static String kernel(Path path) throws Exception {
        String value = read(path.toRealPath()).trim();
        require(value.length() <= 1024 && value.indexOf('\n') < 0, "Kernel value bound"); return value;
    }
    private static String digest(String text) throws Exception {
        return digest(text.getBytes(StandardCharsets.UTF_8));
    }
    private static String digest(byte[] input) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(input);
        StringBuilder result = new StringBuilder();
        for (byte value : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
    private static String cores(String text) {
        String[] values = text.trim().split("\\s+"); java.util.Arrays.sort(values);
        return String.join(",", values);
    }
    private static String fileIdentity(Path path) throws Exception {
        Path canonical = path.toRealPath();
        Object inode = Files.readAttributes(canonical, java.nio.file.attribute.BasicFileAttributes.class).fileKey();
        require(inode != null, "Clock interface identity unavailable");
        return canonical + "|" + inode;
    }
    static final class Target {
        final Path write, read;
        final String binding, topology, requestPolicy;
        final boolean exact;
        Target(Path write, Path read, String binding, String topology, boolean exact) {
            this(write, read, binding, topology, exact, null);
        }
        Target(Path write, Path read, String binding, String topology, boolean exact, String requestPolicy) {
            this.write = write; this.read = read; this.binding = binding; this.topology = topology;
            this.exact = exact; this.requestPolicy = requestPolicy;
        }

        String readValue() throws Exception {
            if (requestPolicy != null) {
                String value = BatteryCpuRequest.parse(BatteryClockRuntime.read(read.toRealPath())).get(requestPolicy);
                require(value != null, "CPU request policy unavailable");
                return value;
            }
            String value = kernel(read);
            return BatteryGpuRequest.ownsBinding(binding) ? BatteryGpuRequest.requestValue(value) : value;
        }
    }
    private Target separateCpuTarget(String key) throws Exception {
        if (!key.matches("policy[0-9]+\\.max") || !Files.isReadable(CPU_REQUEST_NOTE) ||
                !Files.isReadable(CPU_REQUEST) || !Files.isWritable(CPU_REQUEST)) return null;
        String policy = key.substring(0, key.indexOf('.')); Path folder = CPU.resolve(policy);
        String noteHash = moduleNoteHash(CPU_REQUEST_NOTE);
        if (noteHash == null || !BatteryCpuRequest.supported(noteHash, kernel(folder.resolve("scaling_driver")))) return null;
        String members = cores(kernel(folder.resolve("related_cpus")));
        int first = Integer.MAX_VALUE;
        for (String member : members.split(",")) first = Math.min(first, Integer.parseInt(member));
        require(policy.equals("policy" + first), "CPU request membership changed");
        String binding = BatteryCpuRequest.BINDING_PREFIX + digest(fileIdentity(CPU_REQUEST) + "|" +
                fileIdentity(folder.resolve("related_cpus")) + "|" + members + "|" + noteHash);
        return new Target(CPU_REQUEST, CPU_REQUEST, binding, members, true, policy);
    }
    private static String moduleNoteHash(Path path) throws Exception {
        if (!Files.isReadable(path)) return null;
        byte[] note;
        try (InputStream input = Files.newInputStream(path)) {
            note = new byte[36]; int count = 0, read;
            while (count < note.length && (read = input.read(note, count, note.length - count)) > 0) count += read;
            if (count != note.length || input.read() != -1) return null;
        }
        return digest(note);
    }
    private Target separateGpuTarget(String key) throws Exception {
        if (!"gpu.min".equals(key) && !"gpu.max".equals(key)) return null;
        Target generic = target(key);
        String noteHash = moduleNoteHash(GPU_MODULE.resolve("notes/.note.gnu.build-id"));
        Path request = BatteryGpuRequest.discover(key, noteHash, generic.topology,
                generic.write.getParent(), GPU_MODULE, GPU_REQUEST_ROOT);
        if (request == null) return null;
        Path module = generic.write.getParent().resolve("device/driver/module");
        String binding = BatteryGpuRequest.BINDING_PREFIX + digest(fileIdentity(request) + "|" +
                fileIdentity(generic.write) + "|" + fileIdentity(module) + "|" + generic.topology + "|" + noteHash);
        return new Target(request, request, binding, generic.topology, true);
    }
    private Target target(Plan plan) throws Exception {
        if (BatteryGpuRequest.ownsBinding(plan.before.binding)) {
            require(plan.exact, "Exact GPU request lease required");
            Target target = separateGpuTarget(plan.key);
            require(target != null, "GPU request interface changed");
            return target;
        }
        if (!BatteryCpuRequest.ownsBinding(plan.before.binding)) return target(plan.key);
        require(plan.exact, "Exact CPU request lease required");
        Target target = separateCpuTarget(plan.key);
        require(target != null, "CPU request interface changed");
        return target;
    }
    @Override public boolean separateRequest(Plan plan) {
        return plan.exact && (BatteryCpuRequest.ownsBinding(plan.before.binding) ||
                BatteryGpuRequest.ownsBinding(plan.before.binding));
    }
    private Target target(String key) throws Exception {
        if (key.matches("policy[0-9]+\\.(governor|max)")) {
            String policy = key.substring(0, key.indexOf('.')); Path folder = CPU.resolve(policy);
            String members = cores(kernel(folder.resolve("related_cpus")));
            boolean governor = key.endsWith(".governor");
            Path write = folder.resolve(governor ? "scaling_governor" : "scaling_max_freq");
            Path requested = folder.resolve("scaling_requested_max_freq");
            Path reader = !governor && Files.isReadable(requested) ? requested : write;
            return new Target(write, reader, digest(fileIdentity(write) + "|" + fileIdentity(reader) + "|" + members + "|" +
                    kernel(folder.resolve("scaling_available_governors"))), members, governor || reader.equals(requested));
        }
        require(key.matches("gpu\\.(governor|min|max)"), "Qualified clock key required");
        Path gpu = null; String kind = "", multiplier = "";
        Path kgsl = Paths.get("/sys/class/kgsl/kgsl-3d0/devfreq");
        if (Files.isReadable(kgsl.resolve("available_frequencies")) && Files.isReadable(kgsl.resolve("governor"))) {
            gpu = kgsl; kind = "kgsl"; multiplier = "1";
        } else try (java.nio.file.DirectoryStream<Path> paths = Files.newDirectoryStream(Paths.get("/sys/class/devfreq"))) {
            for (Path path : paths) if (path.getFileName().toString().endsWith(".sgpu") &&
                    java.util.Arrays.asList(kernel(path.resolve("available_governors")).split("\\s+")).contains("sgpu_governor")) {
                require(gpu == null, "Ambiguous GPU interface"); gpu = path; kind = "sgpu"; multiplier = "1000";
            }
        }
        require(gpu != null, "GPU interface unavailable");
        String field = key.substring(4); Path write = gpu.resolve(field.equals("governor") ? field : field + "_freq");
        String topology = kind + ":" + multiplier;
        return new Target(write, write, digest(fileIdentity(write) + "|" + topology + "|" +
                kernel(gpu.resolve("available_governors"))), topology, field.equals("governor"));
    }
    @Override public Observation observe(Plan plan) throws Exception {
        require(boot().equals(boot), "Boot changed");
        Target target = target(plan); String value = target.readValue();
        require(plan.key.endsWith(".governor") ? value.matches("[A-Za-z0-9_-]+") : value.matches("[0-9]{1,15}"), "Clock readback");
        return new Observation(value, target.binding, manualVersion(plan.key));
    }
    @Override public Observation write(Plan plan, String value) throws Exception {
        Target target = target(plan);
        require(target.binding.equals(plan.before.binding) && manualVersion(plan.key).equals(plan.before.manualVersion), "Clock owner changed");
        require(plan.key.endsWith(".governor") ? value.matches("[A-Za-z0-9_-]{1,64}") : value.matches("[0-9]{1,15}"), "Clock encoding");
        if (plan.key.endsWith(".governor") && !plan.key.startsWith("gpu.")) {
            require(!isCflmWaltUnsafeGovernor(SYS_MODULE_ROOT, target.write.getParent(), value),
                    "Governor blocked on Samsung cpufreq_limit + sched_walt kernel");
        }
        if (separateRequest(plan)) {
            State durable = load(); Field field = durable == null ? null : durable.fields.get(plan.key);
            validateRequestWrite(plan, value, field, observe(plan));
        }
        String command = target.requestPolicy != null ? BatteryCpuRequest.command(target.requestPolicy, value) :
                BatteryGpuRequest.ownsBinding(target.binding) ? BatteryGpuRequest.requestValue(value) : value;
        try (FileOutputStream output = new FileOutputStream(target.write.toFile())) { output.write(command.getBytes(StandardCharsets.UTF_8)); }
        Observation immediate = observe(plan);
        SystemClock.sleep(200);
        Observation delayed = observe(plan);
        require(!plan.exact || immediate.value.equals(value) && delayed.value.equals(value), "Clock readback changed");
        return delayed;
    }
    private JSONObject hardware() throws Exception {
        Path output = Files.createTempFile(root, ".battery-plan-", ".tmp");
        java.lang.Process child = null;
        try {
            child = new ProcessBuilder("sh", controller.toString(), "managed", "battery-plan",
                    Integer.toString(Process.myPid()), boot).redirectErrorStream(true).redirectOutput(output.toFile()).start();
            require(child.waitFor(6, TimeUnit.SECONDS), "Clock plan timed out");
            require(child.exitValue() == 0, "Clock plan unavailable");
            return new JSONObject(read(output)).getJSONObject("hardware");
        } finally { if (child != null && child.isAlive()) child.destroyForcibly(); Files.deleteIfExists(output); }
    }
    @Override public List<Plan> plan(BatteryClockRule rule) throws Exception {
        Map<String, String> desired = new LinkedHashMap<>(rule.values);
        if (rule.mode == BatteryClockRule.Mode.DEFAULTS) {
            JSONObject hardware = hardware();
            JSONArray policies = hardware.getJSONArray("policies");
            for (int i = 0; i < policies.length(); i++) {
                JSONObject policy = policies.getJSONObject(i), defaults = policy.optJSONObject("defaults");
                if (defaults == null) continue;
                String id = policy.getString("id"); desired.put(id + ".governor", defaults.getString("governor"));
                if (!defaults.getString("max").equals("keep")) desired.put(id + ".max", defaults.getString("max"));
            }
            JSONObject gpu = hardware.optJSONObject("gpu_defaults");
            if (gpu != null) {
                desired.put("gpu.governor", gpu.getString("governor")); desired.put("gpu.min", "0"); desired.put("gpu.max", "0");
            }
        }
        Map<String, String> saved = managed(); List<Plan> plans = new ArrayList<>();
        for (Map.Entry<String, String> field : desired.entrySet()) {
            String key = field.getKey(), prefix = key.substring(0, key.indexOf('.'));
            Target separate = null;
            if (rule.mode == BatteryClockRule.Mode.PRESET) {
                separate = separateGpuTarget(key);
                if (separate == null && !Files.isReadable(CPU.resolve(prefix).resolve("scaling_requested_max_freq")))
                    separate = separateCpuTarget(key);
            }
            Target target = separate == null ? target(key) : separate;
            String current = target.readValue(), baseline, requested = field.getValue();
            if (BatteryGpuRequest.ownsBinding(target.binding)) requested = BatteryGpuRequest.target(key, requested);
            if (rule.mode == BatteryClockRule.Mode.PRESET)
                require(target.topology.equals(configuration.bindings.get(prefix)), "Clock topology changed");
            if (key.endsWith(".governor")) {
                Path folder = target.write.getParent();
                String options = kernel(folder.resolve(prefix.equals("gpu") ? "available_governors" : "scaling_available_governors"));
                require(java.util.Arrays.asList(options.split("\\s+")).contains(field.getValue()), "Governor unavailable");
                if (!prefix.equals("gpu")) {
                    require(!isCflmWaltUnsafeGovernor(SYS_MODULE_ROOT, folder, field.getValue()),
                            "Governor blocked on Samsung cpufreq_limit + sched_walt kernel");
                }
                baseline = current;
            } else if (target.exact) baseline = current;
            else if (prefix.equals("gpu")) {
                require(boot.equals(saved.get("BASE_GPU_BOOT")) && target.topology.equals(saved.get("GPU_KIND") + ":" + saved.get("GPU_HZ")) &&
                        target.write.getParent().toRealPath().toString().equals(Paths.get(saved.getOrDefault("GPU_PATH", "/")).toRealPath().toString()), "GPU baseline unavailable");
                baseline = "1".equals(saved.get("GPU_DEFAULTS")) ? "0" : saved.get(key.endsWith(".min") ? "GPU_MIN" : "GPU_MAX");
            } else {
                require(boot.equals(saved.get("BASE_" + prefix + "_BOOT")) &&
                        target.topology.equals(cores(saved.getOrDefault("CPU_" + prefix + "_CORES", ""))), "CPU baseline unavailable");
                baseline = saved.get("CPU_" + prefix + "_MAX");
            }
            require(baseline != null && (key.endsWith(".governor") || baseline.matches("[0-9]{1,15}")), "Restorable request unavailable");
            if (target.requestPolicy != null) {
                BatteryCpuRequest.command(target.requestPolicy, baseline);
                BatteryCpuRequest.command(target.requestPolicy, field.getValue());
            }
            plans.add(new Plan(key, baseline, requested, new Observation(current, target.binding, manualVersion(key)), target.exact));
        }
        return plans;
    }
}
