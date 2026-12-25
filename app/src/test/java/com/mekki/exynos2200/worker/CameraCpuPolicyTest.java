package com.mekki.exynos2200.worker;

import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

import static com.mekki.exynos2200.worker.CameraCpuPolicy.*;
import static org.junit.Assert.*;

public final class CameraCpuPolicyTest {
    // Request copied from an S23 FE UHD60 recording; the static scenario line is made up.
    private static final String CAMERA = "12/10 19:34:40.951 | 1093 | 625546 | 5000(3200) => [CPUMaxFreq  1152000] #camera[N/A]\n";
    private static final String STATIC = "1796931280.941 I WNC]QosController: [checkStaticQosScenario:193] [QOS - Static] shotMode = 2, scenario = 9, epicSubMode = 0\n";
    private static final String ACQUIRE = "1796931280.951 I WNC]QosController: [requestHyperHalCpuMaxFreq:795] [QOS HyperHAL] camera cpuMaxFreq is acquired(1093, 25) = 1152000\n";
    private static final String THERMAL = "1796931280.945 I WNC]QosController: [setDynamicQosForSiop:677] [QOS] DeviceTemp. = (38.0), set dynamic qos by temperature\n";

    private static HyperGpuRequestSnapshot table(String rows) {
        String data = "REQ TIME | PID | REQID | TIMEOUT\n-----\n" + rows + "=====\n";
        return HyperGpuRequestSnapshot.parse("****HyPerDump****\n" +
                Base64.getEncoder().encodeToString(data.getBytes(StandardCharsets.UTF_8)) + "\n****HyPerDump****");
    }

    @Test public void fixedProfileRequiresMatchingTimePidTokenAndScenario() {
        HyperGpuRequestSnapshot.Entry row = candidate(table(CAMERA), 1093);
        assertTrue(fixedProfile(row, STATIC + ACQUIRE, ZoneOffset.UTC));
        assertFalse(fixedProfile(row, ACQUIRE, ZoneOffset.UTC));
        assertFalse(fixedProfile(row, STATIC.replace("9,", "8,") + ACQUIRE, ZoneOffset.UTC));
        assertFalse(fixedProfile(row, STATIC + ACQUIRE.replace("1093", "1094"), ZoneOffset.UTC));
        assertFalse(fixedProfile(row, STATIC + ACQUIRE.replace("25)", "24)"), ZoneOffset.UTC));
        assertFalse(fixedProfile(row, (STATIC + ACQUIRE).replace("1280.", "1283."), ZoneOffset.UTC));
        assertFalse(fixedProfile(row, STATIC + ACQUIRE.replace("1152000", "1536000"), ZoneOffset.UTC));
    }

    @Test public void everyQualifiedStaticProfileMatchesOnlyItsOwnCeiling() {
        int[] caps = {1344, 2208, 1344, 0, 0, 0, 2208, 1920, 1920, 1152, 1344, 1344, 0, 2515, 0, 768, 0};
        for (int i = 0; i < caps.length; i++) {
            String frequency = Integer.toString(1000 * caps[i]);
            String selection = STATIC.replace("9,", i + ",");
            assertEquals(caps[i] * 1000, staticMaximum(i));
            if (caps[i] > 0) {
                HyperGpuRequestSnapshot.Entry row = candidate(table(CAMERA.replace("1152000", frequency)), 1093);
                assertTrue(fixedProfile(row, selection + ACQUIRE.replace("1152000", frequency), ZoneOffset.UTC));
            }
            assertEquals(i == 9, fixedProfile(candidate(table(CAMERA), 1093), selection + ACQUIRE, ZoneOffset.UTC));
        }
        assertFalse(fixedProfile(candidate(table(CAMERA), 1093), STATIC.replace("Static]", "Siop]") + ACQUIRE, ZoneOffset.UTC));
    }

    @Test public void temperatureSwitchOrCloseCancelsEvenAtIdenticalFrequency() {
        HyperGpuRequestSnapshot.Entry row = candidate(table(CAMERA), 1093);
        assertFalse(fixedProfile(row, STATIC + THERMAL + ACQUIRE, ZoneOffset.UTC));
        assertFalse(fixedProfile(row, STATIC + ACQUIRE + THERMAL, ZoneOffset.UTC));
        assertFalse(fixedProfile(row, STATIC + ACQUIRE + THERMAL.replace("setDynamicQosForSiop", "cpu/gpu max freq released"), ZoneOffset.UTC));
    }

    @Test public void rejectsUnknownCompoundPriorityAndForeignRequests() {
        assertNull(candidate(table(CAMERA), 1092));
        for (String bad : new String[]{CAMERA.replace("5000(", "N/A("), CAMERA.replace("N/A]", "1100]"),
                CAMERA.replace("Freq ", "Freq* "),
                CAMERA.replace("#camera", "[GPUMaxFreq 500000] #camera"),
                CAMERA + CAMERA.replace("625546", "625547")}) {
            assertNull(candidate(table(bad), 1093));
        }
    }

    @Test public void ceilingTracksOtherRequestsAndYieldsToPriority() {
        String other = "12/10 19:34:41.000 | 4445 | 10101010 | N/A(300) => [CPUMaxFreq 1536000] #sdhms[N/A]\n";
        HyperGpuRequestSnapshot t = table(CAMERA + other);
        assertEquals(1536000, target(t, candidate(t, 1093), 1555, 2400000));
        assertEquals(1344000, target(t, candidate(t, 1093), 1555, 1344000));
        t = table(CAMERA + other.replace("1536000", "960000"));
        assertEquals(0, target(t, candidate(t, 1093), 1555, 2400000));
        t = table(CAMERA + other.replace("Freq ", "Freq* "));
        assertEquals(0, target(t, candidate(t, 1093), 1555, 2400000));
        String own = other.replace("4445", "1555").replace("10101010",
                Long.toString(HyperGpuRequestSnapshot.requestId(1555, 75))).replace("Freq ", "Freq* ")
                .replace("#sdhms[N/A]", "#android[1100]").replace("N/A(", "8000(");
        t = table(CAMERA + own);
        assertEquals(2400000, target(t, candidate(t, 1093), 1555, 2400000));
    }

    @Test public void respectsSavedClockAndPriorityBoundsOnThisBootOnly() {
        Map<String,String> settings = new HashMap<>();
        settings.put("CPU_policy7_DEFAULTS", "0");
        settings.put("BASE_policy7_BOOT", "a");
        settings.put("CPU_policy7_MAX", "2400000");
        assertEquals(2400000, userLimit(settings, "a"));
        settings.put("CPU_PRIORITY_ENABLED", "1");
        settings.put("CPU_PRIORITY_BOOT", "a");
        settings.put("CPU_PRIORITY_MAX_KHZ", "2016000");
        assertEquals(2016000, userLimit(settings, "a"));
        assertEquals(0, userLimit(settings, "b"));
    }

    @Test public void permissionEndsWithSensorPulseOrWatchdogSession() {
        Map<String,String> state = BatteryClockDocuments.parse(
                "BOOT=a\nENABLED=1\nWATCHDOG=1\nWATCHDOG_PID=12\nWATCHDOG_BIRTH=87\nAUX_TMU=1\n");
        assertTrue(allowed(state, "a", 12, 87, 10, 12));
        assertFalse(allowed(state, "a", 12, 88, 10, 12));
        assertFalse(allowed(state, "a", 13, 87, 10, 12));
        assertFalse(allowed(state, "b", 12, 87, 10, 12));
        assertFalse(allowed(state, "a", 12, 87, 10, 15));
        assertFalse(allowed(state, "a", 12, 87, 20, 12));
        for (String key : new String[]{"AUX_TMU","ENABLED","WATCHDOG"}) {
            state.put(key, "0");
            assertFalse(allowed(state, "a", 12, 87, 10, 12));
            state.put(key, "1");
        }
    }
}
