package com.mekki.exynos2200.worker;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class BatteryCpuRequest {
    static final String BINDING_PREFIX = "acme-user-max-v1:";
    private static final String NOTE_SHA256 = "c27a8627ac7866d1075ca68a19f0bf871868153e076a2cc0ab2cf05082e51b5d";
    private static final Pattern ROW = Pattern.compile("(policy(?:0|[1-9][0-9]?)): qos_max: (0|[1-9][0-9]{0,9})");
    private BatteryCpuRequest() {}

    static boolean supported(String noteSha256, String driver) {
        return NOTE_SHA256.equals(noteSha256) && "exynos_cpufreq".equals(driver);
    }
    static boolean ownsBinding(String binding) {
        return binding != null && binding.matches(BINDING_PREFIX + "[0-9a-f]{64}");
    }
    static Map<String, String> parse(String raw) {
        if (raw == null || raw.length() > 4096 || !raw.endsWith("\n"))
            throw new IllegalArgumentException("CPU request document unavailable");
        Map<String, String> values = new LinkedHashMap<>();
        for (String row : raw.substring(0, raw.length() - 1).split("\n", -1)) {
            Matcher match = ROW.matcher(row);
            if (!match.matches()) throw new IllegalArgumentException("CPU request row unavailable");
            String policy = match.group(1), value = match.group(2);
            cpu(policy);
            if (Long.parseLong(value) > Integer.MAX_VALUE || values.put(policy, value) != null)
                throw new IllegalArgumentException("Ambiguous CPU request");
        }
        return Collections.unmodifiableMap(values);
    }
    private static int cpu(String policy) {
        if (policy == null || !policy.matches("policy(0|[1-9][0-9]?)"))
            throw new IllegalArgumentException("CPU request policy");
        int id = Integer.parseInt(policy.substring(6));
        if (id >= 32) throw new IllegalArgumentException("CPU request policy");
        return id;
    }
    static String command(String policy, String value) {
        if (value == null || !value.matches("0|[1-9][0-9]{0,7}"))
            throw new IllegalArgumentException("CPU request encoding unsupported");
        return cpu(policy) + " " + value;
    }
}
