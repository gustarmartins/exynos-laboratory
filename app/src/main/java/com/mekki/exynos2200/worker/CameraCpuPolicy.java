package com.mekki.exynos2200.worker;

import java.time.Instant;
import java.time.ZoneId;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.Entry;

/** SM-S711B GZG1. Temperature-driven profiles also use the 1152 MHz selector. */
final class CameraCpuPolicy {
    private static final Pattern ORDINARY = Pattern.compile("\\[CPUMaxFreq\\s+[0-9]+\\]");
    private static final Pattern STATIC = Pattern.compile("\\[checkStaticQosScenario:193\\] \\[QOS - Static\\].*\\bscenario = (\\d+),");
    private static final Pattern ACQUIRE = Pattern.compile("camera cpuMaxFreq is acquired\\((\\d+), (\\d+)\\) = (\\d+)");
    private static final Pattern TIME = Pattern.compile("^\\s*(\\d{9,11})\\.(\\d{3})\\d*\\s");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuu M/d HH:mm:ss.SSS", Locale.ROOT);

    private CameraCpuPolicy() {}

    // Upper half of each static profile's first frequency word. Only GZG1 UFC selectors qualify.
    static int staticMaximum(int profile) {
        switch (profile) {
            case 0: case 2: case 10: case 11: return 1344000;
            case 1: case 6: return 2208000;
            case 7: case 8: return 1920000;
            case 9: return 1152000;
            case 13: return 2515000;
            case 15: return 768000;
            default: return 0;
        }
    }

    static Entry candidate(HyperGpuRequestSnapshot table, int cameraPid) {
        Entry found = null;
        for (Entry row : table.entries) {
            if (row.pid != cameraPid || !row.resources.contains("[CPUMaxFreq")) continue;
            if (found != null || row.leaseMs != 5000 || !row.hint.equals("N/A") ||
                    row.cpuMaxSelector <= 0 || !ORDINARY.matcher(row.resources).matches()) return null;
            found = row;
        }
        return found;
    }

    // HyPer keeps the first timestamp on equal renewals. Bind the first provider log to that exact
    // PID, request id and time, even when the camera reopens.
    static boolean fixedProfile(Entry row, String logs, ZoneId zone) {
        long selected = -1;
        boolean confirmed = false;
        for (String line : logs.split("\n")) {
            if (!line.contains("QosController")) continue;
            Matcher time = TIME.matcher(line);
            if (!time.find()) return false;
            long ms = Long.parseLong(time.group(1)) * 1000 + Long.parseLong(time.group(2));
            if (line.contains("checkStaticQosScenario")) {
                confirmed = false;
                Matcher profile = STATIC.matcher(line);
                selected = profile.find() && staticMaximum(Integer.parseInt(profile.group(1))) == row.cpuMaxSelector
                        ? ms : -1;
            } else if (invalidates(line)) {
                selected = -1;
                confirmed = false;
            } else if (line.contains("camera cpuMaxFreq is acquired")) {
                Matcher m = ACQUIRE.matcher(line);
                if (!m.find() || selected < 0 || ms < selected || ms - selected > 2500 ||
                        Integer.parseInt(m.group(1)) != row.pid ||
                        Integer.parseInt(m.group(3)) != row.cpuMaxSelector ||
                        HyperGpuRequestSnapshot.requestId(row.pid, Integer.parseInt(m.group(2))) != row.requestId) {
                    confirmed = false;
                    selected = -1;
                    continue;
                }
                // The provider logs the submit; HyPer records when it was processed.
                String created = row.created.replaceAll(" +", " ");
                int year = Instant.ofEpochMilli(ms).atZone(zone).getYear();
                long acquired = LocalDateTime.parse(year + " " + created, STAMP).atZone(zone).toInstant().toEpochMilli();
                confirmed = Math.abs(acquired - ms) <= 500;
                selected = -1;
            }
        }
        return confirmed;
    }

    static boolean invalidates(String line) {
        return line.contains("setDynamicQos") || line.contains("dynamic qos by temperature") ||
                line.contains("cpu/gpu max freq released") || line.contains("QosController created") ||
                line.contains("restoreQosControl") || line.contains("clearPrevQosControl");
    }

    // A priority request shadows the ordinary table. Carry every other maximum forward and yield to a
    // real priority worker.
    static int target(HyperGpuRequestSnapshot table, Entry camera, int ownPid, int ceiling) {
        if (camera == null) return 0;
        for (Entry row : table.entries) {
            if (row == camera || !row.resources.contains("[CPUMaxFreq")) continue;
            if (row.pid == ownPid && row.singlePriorityCpu &&
                    row.requestId == HyperGpuRequestSnapshot.requestId(ownPid, HyPerClockResource.CPU_UFC.token)) continue;
            if (row.containsPriorityCpu || row.cpuMaxSelector <= 0) return 0;
            ceiling = Math.min(ceiling, row.cpuMaxSelector);
        }
        return ceiling > camera.cpuMaxSelector ? ceiling : 0;
    }

    static int userLimit(Map<String, String> settings, String boot) {
        int max = 2803000;
        if ("1".equals(settings.get("CPU_PRIORITY_ENABLED"))) {
            if (!boot.equals(settings.get("CPU_PRIORITY_BOOT"))) return 0;
            max = Math.min(max, Integer.parseInt(settings.get("CPU_PRIORITY_MAX_KHZ")));
        }
        if ("0".equals(settings.get("CPU_policy7_DEFAULTS"))) {
            if (!boot.equals(settings.get("BASE_policy7_BOOT"))) return 0;
            String saved = settings.get("CPU_policy7_MAX");
            if (!"keep".equals(saved)) max = Math.min(max, Integer.parseInt(saved));
        }
        return max;
    }

    static boolean allowed(Map<String, String> state, String boot, int pid, long birth,
                           long pulseSeconds, long uptimeSeconds) {
        return pulseSeconds > 0 && uptimeSeconds >= pulseSeconds && uptimeSeconds - pulseSeconds <= 4 &&
                boot.equals(state.get("BOOT")) && "1".equals(state.get("ENABLED")) &&
                "1".equals(state.get("AUX_TMU")) && "1".equals(state.get("WATCHDOG")) &&
                Integer.toString(pid).equals(state.get("WATCHDOG_PID")) &&
                Long.toString(birth).equals(state.get("WATCHDOG_BIRTH"));
    }
}
