package com.mekki.exynos2200.worker;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

/**
 * Root adapter for Samsung CFM/HyPer frequency leases. Probes capabilities instead of pinning a
 * firmware, binds the runtime artifact digests and fails closed on unsupported lanes.
 */
class AndroidHyperFrequencyAccess implements HyPerFrequencyPriorityBackend.Access {
    private final HyPerClockResource resource;
    private static final String HYPER = "vendor.samsung.hardware.hyper-service";
    private static final List<String> MONITORED_ARTIFACTS = Arrays.asList(
            "/vendor/lib64/libhyper.so",
            "/system/lib64/libhyperintf.so",
            "/vendor/etc/hyper/config_vendor.json",
            "/vendor/etc/hyper/config_chipset.json",
            "/vendor/etc/hyper/config_hyper_permission.json"
    );
    private static final Map<HyPerClockResource, FrequencyStatusReadSlot> READ_SLOTS =
            new EnumMap<>(HyPerClockResource.class);
    static {
        for (HyPerClockResource resource : HyPerClockResource.values())
            READ_SLOTS.put(resource, new FrequencyStatusReadSlot());
    }
    private static final long CFM_CALL_TIMEOUT_MS = 1500;
    private static final Object SHARED_CACHE_LOCK = new Object();
    private static String cachedBoot;
    private static String cachedFingerprint;
    private static String cachedKernel;
    private static String cachedArtifactBinding;
    private static final Map<String, FrequencyArtifactStamp> cachedStamps = new LinkedHashMap<>();
    private static final Map<String, String> cachedDigests = new LinkedHashMap<>();
    private static int cachedHyperPid;
    private static long cachedHyperBorn;
    private static Object cachedCfmBinder;
    private static Object cachedCfms;

    private final BoundedFrequencyCalls calls = new BoundedFrequencyCalls();
    private final FrequencyStatusReadSlot readSlot;
    private final Method uid, currentPid, elapsed, property, acquire, release, supported, binderAlive;
    private final Object cfms, cfmBinder;
    private final AndroidHyPerDump dumps;
    private final int pid, hyperPid;
    private final long born, hyperBorn;
    private final String boot, fingerprint, kernel, artifactBinding;
    private final String resolvedEffectivePath;
    private final int littleMinKhz;
    private final Map<String, FrequencyArtifactStamp> stamps = new LinkedHashMap<>();
    private final Map<String, String> observedDigests = new LinkedHashMap<>();
    private volatile boolean closed;

    AndroidHyperFrequencyAccess(HyPerClockResource resource) throws Exception {
        this.resource = java.util.Objects.requireNonNull(resource);
        try {
            readSlot = READ_SLOTS.get(resource);
            readSlot.requireAvailable("HyPer service lookup");
            Class<?> process = Class.forName("android.os.Process");
            uid = process.getMethod("myUid");
            currentPid = process.getMethod("myPid");
            elapsed = Class.forName("android.os.SystemClock").getMethod("elapsedRealtime");
            property = Class.forName("android.os.SystemProperties").getMethod("get", String.class);
            require((Integer) uid.invoke(null) == 0, "root process required");
            pid = (Integer) currentPid.invoke(null);
            HyperGpuRequestSnapshot.requestId(pid, resource.token);
            boot = scalar("/proc/sys/kernel/random/boot_id");
            fingerprint = String.valueOf(property.invoke(null, "ro.build.fingerprint"));
            kernel = scalar("/proc/sys/kernel/osrelease");
            require(!fingerprint.isEmpty() && !kernel.isEmpty(), "device build identity unavailable");
            born = birth(pid);
            resolvedEffectivePath = resolveEffectivePath(resource);
            littleMinKhz = resolveLittleMinKhz();
            binderAlive = Class.forName("android.os.IBinder").getMethod("isBinderAlive");
            Class<?> api = Class.forName("android.os.ICustomFrequencyManager");
            acquire = api.getMethod("acquire", int.class, int.class, String.class, int.class, int[].class);
            release = api.getMethod("release", int.class, int.class);
            supported = api.getMethod("getSupportedFrequency", int.class, int.class);

            int resolvedHyperPid = -1;
            long resolvedHyperBorn = -1;
            String resolvedArtifactBinding = null;
            Object resolvedCfmBinder = null;
            Object resolvedCfms = null;

            synchronized (SHARED_CACHE_LOCK) {
                if (boot.equals(cachedBoot) &&
                        fingerprint.equals(cachedFingerprint) &&
                        kernel.equals(cachedKernel) &&
                        cachedArtifactBinding != null &&
                        cachedHyperPid > 0 &&
                        cachedHyperBorn > 0 &&
                        cachedCfmBinder != null &&
                        cachedCfms != null &&
                        !cachedStamps.isEmpty()) {
                    try {
                        if (Boolean.TRUE.equals(binderAlive.invoke(cachedCfmBinder)) &&
                                birth(cachedHyperPid) == cachedHyperBorn) {
                            boolean stampsValid = true;
                            for (Map.Entry<String, FrequencyArtifactStamp> entry : cachedStamps.entrySet()) {
                                if (!entry.getValue().same(stamp(entry.getKey()))) {
                                    stampsValid = false;
                                    break;
                                }
                            }
                            if (stampsValid) {
                                resolvedHyperPid = cachedHyperPid;
                                resolvedHyperBorn = cachedHyperBorn;
                                resolvedArtifactBinding = cachedArtifactBinding;
                                resolvedCfmBinder = cachedCfmBinder;
                                resolvedCfms = cachedCfms;
                                stamps.putAll(cachedStamps);
                                observedDigests.putAll(cachedDigests);
                            }
                        }
                    } catch (Exception ignored) {
                        // Stale cache; probe again.
                    }
                }
            }

            if (resolvedArtifactBinding != null) {
                hyperPid = resolvedHyperPid;
                hyperBorn = resolvedHyperBorn;
                artifactBinding = resolvedArtifactBinding;
                cfmBinder = resolvedCfmBinder;
                cfms = resolvedCfms;
            } else {
                String found = command(256, 1500, "/system/bin/pidof", HYPER).trim();
                require(found.matches("[1-9][0-9]*"), "HyPer service unavailable");
                hyperPid = Integer.parseInt(found);
                hyperBorn = birth(hyperPid);
                captureAndVerifyArtifacts();
                StringBuilder binding = new StringBuilder(fingerprint).append('\n').append(kernel);
                for (Map.Entry<String, String> file : observedDigests.entrySet()) {
                    binding.append('\n').append(file.getKey()).append('=').append(file.getValue());
                }
                artifactBinding = HyperGpuRequestSnapshot.digest(binding.toString());
                cfmBinder = readSlot.call(calls, "CFM lookup", CFM_CALL_TIMEOUT_MS,
                        () -> Class.forName("android.os.ServiceManager")
                                .getMethod("getService", String.class).invoke(null, "CustomFrequencyManagerService"));
                require(cfmBinder != null, "CFM service unavailable");
                cfms = Class.forName("android.os.ICustomFrequencyManager$Stub")
                        .getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, cfmBinder);
                synchronized (SHARED_CACHE_LOCK) {
                    cachedBoot = boot;
                    cachedFingerprint = fingerprint;
                    cachedKernel = kernel;
                    cachedArtifactBinding = artifactBinding;
                    cachedStamps.clear();
                    cachedStamps.putAll(stamps);
                    cachedDigests.clear();
                    cachedDigests.putAll(observedDigests);
                    cachedHyperPid = hyperPid;
                    cachedHyperBorn = hyperBorn;
                    cachedCfmBinder = cfmBinder;
                    cachedCfms = cfms;
                }
            }
            dumps = new AndroidHyPerDump(calls, readSlot);
            identity();
            int[] table = frequencies(resource.resourceId);
            require(table != null && table.length > 0, "unsupported HyPer lane on this firmware: " + resource.dumpName);
        } catch (Exception error) {
            calls.close();
            throw error;
        }
    }

    private static String resolveEffectivePath(HyPerClockResource resource) throws Exception {
        if (Files.isReadable(Paths.get(resource.effectivePath))) return resource.effectivePath;
        if (resource == HyPerClockResource.GPU) {
            String fallback = "/sys/kernel/gpu/gpu_max_clock";
            if (Files.isReadable(Paths.get(fallback))) return fallback;
        }
        // HyPer's configuration names the node behind each resource. The chipset file overrides the vendor file.
        for (String config : new String[]{"/vendor/etc/hyper/config_chipset.json",
                "/vendor/etc/hyper/config_vendor.json"}) {
            Path file = Paths.get(config);
            if (!Files.isReadable(file) || Files.size(file) > 1 << 20) continue;
            String node = boostPath(new String(Files.readAllBytes(file), StandardCharsets.UTF_8), resource.dumpName);
            if (node != null && Files.isReadable(Paths.get(node))) return node;
        }
        throw new IllegalStateException("effective sysfs path unavailable for " + resource.dumpName);
    }

    /** Sysfs node HyPer writes for a resource, or null for vendor opcodes such as 0x40804100. */
    static String boostPath(String config, String resourceName) {
        java.util.regex.Matcher entry = java.util.regex.Pattern.compile(
                "\\{[^{}]*\"Name\"\\s*:\\s*\"" + java.util.regex.Pattern.quote(resourceName) + "\"[^{}]*\\}").matcher(config);
        while (entry.find()) {
            java.util.regex.Matcher node = java.util.regex.Pattern.compile(
                    "\"BoostPath\"\\s*:\\s*\"(/sys/[A-Za-z0-9_./:,-]+)\"").matcher(entry.group());
            if (node.find() && !node.group(1).contains("..")) return node.group(1);
        }
        return null;
    }

    private static int resolveLittleMinKhz() {
        try {
            String raw = scalar("/sys/devices/system/cpu/cpufreq/policy0/cpuinfo_min_freq");
            if (raw.matches("[1-9][0-9]*")) return Integer.parseInt(raw);
        } catch (Exception ignored) { }
        return 400000;
    }

    private static String scalar(String name) throws Exception {
        byte[] bytes = bounded(Files.newInputStream(Paths.get(name)), 65536);
        return new String(bytes, StandardCharsets.UTF_8).trim();
    }

    private static byte[] bounded(InputStream input, int limit) throws Exception {
        return FrequencyProcReads.bounded(input, limit);
    }

    private static long birth(int process) throws Exception {
        String raw = scalar("/proc/" + process + "/stat");
        return FrequencyProcReads.birth(raw, process);
    }

    private static FrequencyArtifactStamp stamp(String name) throws Exception {
        return FrequencyArtifactStamp.capture(Paths.get(name));
    }

    private void captureAndVerifyArtifacts() throws Exception {
        require(fingerprint.equals(String.valueOf(property.invoke(null, "ro.build.fingerprint"))) &&
                kernel.equals(scalar("/proc/sys/kernel/osrelease")), "runtime firmware identity changed");
        int verifiedCount = 0;
        for (String path : MONITORED_ARTIFACTS) {
            Path target = Paths.get(path);
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) continue;
            verifiedCount++;
            FrequencyArtifactStamp before = stamp(path);
            require(!stamps.containsKey(path) || before.same(stamps.get(path)),
                    "artifact identity changed: " + path);
            if (stamps.containsKey(path) && before.canReuseDigest()) continue;
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            int size = 0, count;
            try (InputStream input = Files.newInputStream(target)) {
                byte[] buffer = new byte[8192];
                while ((count = input.read(buffer)) != -1) {
                    size += count;
                    require(size <= 64 * 1024 * 1024, "artifact bound exceeded");
                    hash.update(buffer, 0, count);
                }
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte value : hash.digest()) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            String digest = hex.toString();
            String prior = observedDigests.get(path);
            require(prior == null || prior.equals(digest), "HyPer artifact digest mutated: " + path);
            require(before.same(stamp(path)), "artifact changed during verification");
            if (prior == null) observedDigests.put(path, digest);
            if (!stamps.containsKey(path)) stamps.put(path, before);
        }
        require(verifiedCount > 0, "Samsung HyPer artifacts not present on this device");
    }

    private String command(int limit, long deadlineMs, String... arguments) throws Exception {
        Process child = new ProcessBuilder(arguments).redirectErrorStream(true).start();
        return new String(calls.readCommand("Frequency service lookup", deadlineMs, limit, child),
                StandardCharsets.UTF_8);
    }

    @Override public OwnedFrequencyPriorityLease.Identity identity() throws Exception {
        calls.requireOpen();
        require(!closed && (Integer) uid.invoke(null) == 0 &&
                (Integer) currentPid.invoke(null) == pid, "root worker identity changed");
        require(Boolean.TRUE.equals(binderAlive.invoke(cfmBinder)), "CFM service connection ended");
        require(boot.equals(scalar("/proc/sys/kernel/random/boot_id")), "boot changed");
        require(birth(pid) == born && birth(hyperPid) == hyperBorn, "process incarnation changed");
        String command = new String(bounded(Files.newInputStream(Paths.get("/proc/" + hyperPid + "/cmdline")), 4096),
                StandardCharsets.UTF_8).split("\0", -1)[0];
        require(command.equals(HYPER) || command.endsWith("/" + HYPER), "HyPer process changed");
        for (Map.Entry<String, FrequencyArtifactStamp> file : stamps.entrySet())
            require(file.getValue().same(stamp(file.getKey())), "artifact identity changed");
        return new OwnedFrequencyPriorityLease.Identity(boot, pid, born, resource.token, hyperPid, hyperBorn, artifactBinding);
    }

    @Override public void verifyArtifacts() throws Exception {
        identity();
        captureAndVerifyArtifacts();
        identity();
    }

    @Override public void verifyLittleHeadroomBinding() throws Exception {
        identity();
        require(resource == HyPerClockResource.LITTLE_HEADROOM, "wrong hold binding");
        Path holdPath = Paths.get("/proc/device-tree/exynos-ufcc/ufc/domain@0/hold-freq");
        require(Files.isReadable(holdPath), "Exynos UFCC LITTLE hold-freq node unavailable");
        byte[] hold = bounded(Files.newInputStream(holdPath), 4);
        int maxKhz = Integer.parseInt(scalar("/sys/devices/system/cpu/cpufreq/policy0/cpuinfo_max_freq"));
        int minKhz = Integer.parseInt(scalar("/sys/devices/system/cpu/cpufreq/policy0/cpuinfo_min_freq"));
        int holdFreq = hold.length == 4 ? ByteBuffer.wrap(hold).getInt() : 0;
        require(hold.length == 4 && holdFreq > minKhz && holdFreq < maxKhz,
                "LITTLE hold frequency outside expected range");
        String shared = scalar("/proc/device-tree/exynos-ufcc/ufc/domain@0/shared-cpus");
        require(!shared.isEmpty() && minKhz == littleMinKhz, "LITTLE policy topology changed");
        identity();
    }

    @Override public int[] littlePolicyRangeKhz() throws Exception {
        String policy = "/sys/devices/system/cpu/cpufreq/policy0/cpuinfo_";
        return new int[]{Integer.parseInt(scalar(policy + "min_freq")), Integer.parseInt(scalar(policy + "max_freq"))};
    }

    @Override public long elapsedMs() throws Exception { return (Long) elapsed.invoke(null); }

    @Override public int[] frequencies(int queryResource) throws Exception {
        identity();
        require(queryResource == resource.resourceId || queryResource == HyPerFrequencyPriorityBackend.GPU_MIN ||
                queryResource == HyPerFrequencyPriorityBackend.CPU_MIN, "unsupported resource query");
        int[] table = readSlot.call(calls, "CFM frequency query", CFM_CALL_TIMEOUT_MS,
                () -> (int[]) supported.invoke(cfms, queryResource, 0));
        identity();
        return table == null ? null : table.clone();
    }

    @Override public String dump() throws Exception {
        return dumps.read();
    }

    @Override public int effectiveMaximumKhz() throws Exception {
        String value = scalar(resolvedEffectivePath);
        require(value.matches("-?[0-9]+"), "effective maximum is unavailable");
        int result = Integer.parseInt(value);
        require(resource.validEffective(result), "effective maximum encoding");
        return result;
    }

    @Override public boolean processExited(int process, long expectedBirth) throws Exception {
        require(process > 0 && expectedBirth > 0, "previous worker identity required");
        String raw;
        try { raw = scalar("/proc/" + process + "/stat"); }
        catch (java.nio.file.NoSuchFileException absent) {
            return Files.notExists(Paths.get("/proc/" + process));
        }
        return FrequencyProcReads.exited(raw, process, expectedBirth);
    }

    @Override public boolean supportsPriorityCoexistence() throws Exception {
        identity();
        return true;
    }

    @Override public void acquireSelf(int hint, int[] resources) throws Exception {
        identity();
        if (resource == HyPerClockResource.LITTLE_HEADROOM) {
            verifyLittleHeadroomBinding();
            require(hint == -999 && resources != null && resources.length == 4 &&
                    resources[0] == resource.resourceId && resources[1] == littleMinKhz &&
                    resources[2] == HyPerFrequencyPriorityBackend.TIMEOUT &&
                    OwnedFrequencyPriorityLease.supportedLease(resources[3]),
                    "neutral finite LITTLE request required");
            int[] request = resources.clone();
            calls.call("CFM acquire", CFM_CALL_TIMEOUT_MS,
                    () -> acquire.invoke(cfms, pid, resource.token, "android", hint, request));
            return;
        }
        require(hint == HyPerFrequencyPriorityBackend.HINT && resources != null && resources.length == 8,
                "unexpected frequency request");
        int[] expected = {HyPerFrequencyPriorityBackend.CPU_MIN, -999, HyPerFrequencyPriorityBackend.GPU_MIN, -999,
                resource.resourceId, resources[5], HyPerFrequencyPriorityBackend.TIMEOUT, resources[7]};
        require(Arrays.equals(resources, expected) && resources[5] > 0 &&
                OwnedFrequencyPriorityLease.supportedLease(resources[7]), "resource-scoped finite request required");
        int[] request = resources.clone();
        calls.call("CFM acquire", CFM_CALL_TIMEOUT_MS,
                () -> acquire.invoke(cfms, pid, resource.token, "android", hint, request));
    }

    @Override public void releaseSelf() throws Exception {
        identity();
        calls.call("CFM release", CFM_CALL_TIMEOUT_MS, () -> release.invoke(cfms, pid, resource.token));
    }

    @Override public void close() {
        closed = true;
        calls.close();
    }
}
