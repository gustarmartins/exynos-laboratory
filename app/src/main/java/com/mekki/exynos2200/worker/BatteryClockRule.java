package com.mekki.exynos2200.worker;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public final class BatteryClockRule {
    public enum Mode { DEFAULTS, PRESET }
    public final String id, name;
    public final boolean enabled, followSystemSaver;
    public final Integer belowPercent;
    public final Mode mode;
    public final Map<String, String> values;

    public BatteryClockRule(String id, String name, boolean enabled, Integer belowPercent,
                            boolean followSystemSaver, Mode mode, Map<String, String> values) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,96}") || name == null || name.length() > 80 ||
                belowPercent != null && (belowPercent < 0 || belowPercent > 100))
            throw new IllegalArgumentException("Invalid battery rule identity or threshold");
        if (enabled && belowPercent == null && !followSystemSaver)
            throw new IllegalArgumentException("Choose a battery trigger");
        this.id = id; this.name = name; this.enabled = enabled;
        this.belowPercent = belowPercent; this.followSystemSaver = followSystemSaver;
        this.mode = Objects.requireNonNull(mode);
        Map<String, String> copy = new LinkedHashMap<>(Objects.requireNonNull(values));
        if (copy.size() > 64 || mode == Mode.DEFAULTS && !copy.isEmpty() ||
                mode == Mode.PRESET && copy.isEmpty()) throw new IllegalArgumentException("Invalid clock selection");
        for (Map.Entry<String, String> field : copy.entrySet()) {
            String key = field.getKey(), value = field.getValue();
            if (key == null || !key.matches("policy[0-9]+\\.(governor|max)|gpu\\.(governor|min|max)"))
                throw new IllegalArgumentException("Unsupported battery clock field");
            if (value == null || (key.endsWith(".governor") ? !value.matches("[A-Za-z0-9_-]{1,64}") :
                    !value.matches("[0-9]{1,15}"))) throw new IllegalArgumentException("Invalid clock value");
        }
        this.values = Collections.unmodifiableMap(copy);
    }

    public enum Trigger { ACTIVE, INACTIVE, UNKNOWN }
    public Trigger trigger(Sample sample) {
        if (!enabled) return Trigger.INACTIVE;
        if (sample == null || sample.charging == null) return Trigger.UNKNOWN;
        if (sample.charging) return Trigger.INACTIVE;
        boolean percentKnown = belowPercent == null || sample.percent != null;
        boolean saverKnown = !followSystemSaver || sample.systemSaver != null;
        if (belowPercent != null && sample.percent != null && sample.percent < belowPercent ||
                followSystemSaver && Boolean.TRUE.equals(sample.systemSaver)) return Trigger.ACTIVE;
        return percentKnown && saverKnown ? Trigger.INACTIVE : Trigger.UNKNOWN;
    }

    public static final class Sample {
        public final Integer percent;
        public final Boolean charging, systemSaver;
        public Sample(Integer percent, Boolean charging, Boolean systemSaver) {
            if (percent != null && (percent < 0 || percent > 100))
                throw new IllegalArgumentException("Invalid battery observation");
            this.percent = percent; this.charging = charging; this.systemSaver = systemSaver;
        }
    }
}
