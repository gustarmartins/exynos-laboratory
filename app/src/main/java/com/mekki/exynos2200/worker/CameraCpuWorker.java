package com.mekki.exynos2200.worker;

import android.os.SystemClock;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;

import static com.mekki.exynos2200.worker.CameraCpuPolicy.*;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;
import static com.mekki.exynos2200.worker.ManagedFrequencyPriorityWorker.read;

/** Short-lived CPU priority holder. Never edits the camera's token or managed settings. */
public final class CameraCpuWorker {
    private static final Path ROOT = Paths.get("/data/adb/exynos2200_perf");
    private static final String PROVIDER = "vendor.samsung.hardware.camera.provider@4.0-service_64";
    private static final String CPU = "/sys/devices/system/cpu/cpufreq/policy";
    private final String boot;
    private final int watchdog, provider;
    private final long watchdogBirth, providerBirth;
    private final Path pulse;
    private final BoundedFrequencyCalls commands;
    private String acquisition;
    private long lastCheck;
    private int ceiling, cameraCap;
    private long revision;

    private CameraCpuWorker(String[] args, BoundedFrequencyCalls commands) throws Exception {
        this.commands = commands;
        boot = args[0];
        watchdog = Integer.parseInt(args[1]);
        watchdogBirth = Long.parseLong(args[2]);
        pulse = ROOT.resolve(".camera-allow." + watchdog + "." + watchdogBirth);
        String initPid = command("getprop", "init.svc_debug_pid.sec-camera-provider-4-0").trim();
        provider = Integer.parseInt(initPid.isEmpty() ? command("pidof", PROVIDER).trim() : initPid);
        require(provider > 1, "camera service unavailable");
        providerBirth = FrequencyProcReads.birth(stat(provider), provider);
        String name = read(Paths.get("/proc/" + provider + "/cmdline")).split("\0", 2)[0];
        require(name.equals(PROVIDER) || name.equals("/vendor/bin/hw/" + PROVIDER), "camera provider changed");
    }

    private static String stat(int pid) throws Exception {
        return read(Paths.get("/proc/" + pid + "/stat"));
    }

    private String command(String... args) throws Exception {
        Process child = new ProcessBuilder(args).redirectErrorStream(true).start();
        return new String(commands.readCommand("Camera check", 1200, 65536, child), StandardCharsets.UTF_8);
    }

    private boolean current() throws Exception {
        if (FrequencyProcReads.exited(stat(watchdog), watchdog, watchdogBirth) ||
                FrequencyProcReads.exited(stat(provider), provider, providerBirth)) return false;
        for (String name : new String[]{"thermal-bypass.warning", "thermal-bypass.pause", "thermal-bypass.trip"}) {
            if (!Files.notExists(ROOT.resolve(name))) return false;
        }
        Path battery = ROOT.resolve("battery-lease.v1");
        if (!Files.notExists(battery)) {
            String phase = BatteryClockDocuments.parse(read(battery)).get("phase");
            if (!"FINISHED".equals(phase) && !"WAITING".equals(phase)) return false;
        }
        if (Files.notExists(pulse)) return false;
        return allowed(BatteryClockDocuments.parse(read(ROOT.resolve("thermal-bypass.state"))),
                boot, watchdog, watchdogBirth, Long.parseLong(read(pulse).trim()), SystemClock.elapsedRealtime() / 1000);
    }

    private boolean stillFixed(HyperGpuRequestSnapshot.Entry row) throws Exception {
        if (acquisition != null && !acquisition.equals(row.acquisition)) return false;
        long now = System.currentTimeMillis();
        if (lastCheck != 0 && (now < lastCheck || now - lastCheck > 5000)) return false;
        // Read only this provider's QoS tag. Nothing from logcat is saved.
        long from = lastCheck == 0 ? now - 15000 : lastCheck - 250;
        String lines = command("/data/adb/modules/exynos2200_perf/system/bin/exynos2200-perf-fsync",
                "--camera-qos", Integer.toString(provider), Long.toString(from / 1000));
        if (acquisition == null || lines.contains("camera cpuMaxFreq is acquired")) {
            if (!fixedProfile(row, lines, ZoneId.systemDefault())) return false;
        } else if (invalidates(lines) || lines.contains("checkStaticQosScenario")) return false;
        acquisition = row.acquisition;
        lastCheck = now;
        return true;
    }

    private OwnedFrequencyPriorityLease.Desired desired() throws Exception {
        // Recheck the watchdog and managed revision right before acquiring.
        boolean on = ceiling > cameraCap && current() &&
                revision == Long.parseLong(managed().get("REVISION"));
        return new OwnedFrequencyPriorityLease.Desired(revision, on, on ? ceiling : 0);
    }

    private static Map<String,String> managed() throws Exception {
        return BatteryClockDocuments.parse(read(ROOT.resolve("managed.v1")));
    }

    private static int maximum(int policy) throws Exception {
        return Integer.parseInt(read(Paths.get(CPU + policy + "/scaling_max_freq")).trim());
    }

    private static void log(String text) {
        System.out.println(Instant.now() + " camera-cpu " + text);
    }

    private void run() throws Exception {
        if (!current()) return;
        try (HyPerCpuPriorityBackend backend = HyPerCpuPriorityBackend.open(this::desired)) {
            OwnedFrequencyPriorityLease.Identity owner = backend.identity();
            require(boot.equals(owner.boot), "boot changed");
            OwnedFrequencyPriorityLease lease = new OwnedFrequencyPriorityLease(backend);
            boolean started = false;
            try {
                while (current()) {
                    HyperGpuRequestSnapshot table = backend.snapshot();
                    HyperGpuRequestSnapshot.Entry camera = candidate(table, provider);
                    if (camera == null) return;
                    if (!started) {
                        cameraCap = camera.cpuMaxSelector;
                        if (maximum(7) != cameraCap) return;
                    }
                    Map<String,String> limits = managed();
                    int limit = userLimit(limits, boot);
                    int target = CameraCpuPolicy.target(table, camera, owner.pid, limit);
                    if (target == 0 || !backend.supportsExactCeiling(target) || !stillFixed(camera)) {
                        if (!started) log("skipped, fixed profile or available headroom unconfirmed");
                        return;
                    }
                    long nextRevision = Long.parseLong(limits.get("REVISION"));
                    if (started && (revision != nextRevision || ceiling != target)) return;
                    revision = nextRevision;
                    ceiling = target;
                    OwnedFrequencyPriorityLease.Result result = lease.step();
                    if (result.status == OwnedFrequencyPriorityLease.Status.ACTIVE) {
                        if (!started) {
                            Thread.sleep(100);
                            log("fixed=" + cameraCap + " requested=" + target + " ufc=" + result.observation.effectiveMaxKhz +
                                    " mid=" + maximum(4) + " prime=" + maximum(7));
                            started = true;
                        }
                        if (maximum(7) <= cameraCap) return;
                    } else if (result.status != OwnedFrequencyPriorityLease.Status.ACTIVE_CACHED) {
                        log("request " + result.status);
                        return;
                    }
                    Thread.sleep(1000);
                }
            } finally {
                OwnedFrequencyPriorityLease.Result result = lease.close();
                if (started || result.status != OwnedFrequencyPriorityLease.Status.OFF)
                    log("withdrawal " + result.status);
            }
        }
    }

    public static void main(String[] args) {
        try (BoundedFrequencyCalls commands = new BoundedFrequencyCalls()) {
            new CameraCpuWorker(args, commands).run();
        } catch (Exception e) {
            log("stopped " + e.getClass().getSimpleName());
        }
    }
}
