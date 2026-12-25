package com.mekki.exynos2200.worker;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import static com.mekki.exynos2200.worker.BatteryClockLease.*;

public final class BatteryClockDocuments {
    private BatteryClockDocuments() {}
    public static String hex(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 32768) throw new IllegalArgumentException("Text bound");
        char[] encoded = new char[bytes.length * 2];
        String digits = "0123456789abcdef";
        for (int i = 0; i < bytes.length; i++) {
            encoded[i * 2] = digits.charAt((bytes[i] & 255) >>> 4);
            encoded[i * 2 + 1] = digits.charAt(bytes[i] & 15);
        }
        return new String(encoded);
    }
    public static String unhex(String value) {
        if (value == null || value.length() > 65536 || (value.length() & 1) != 0 || !value.matches("[0-9a-f]*"))
            throw new IllegalArgumentException("Text encoding");
        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        String decoded = new String(bytes, StandardCharsets.UTF_8);
        if (!hex(decoded).equals(value)) throw new IllegalArgumentException("Invalid UTF-8");
        return decoded;
    }
    public static Map<String, String> parse(String text) {
        if (text == null || text.length() > 65536 || text.indexOf('\r') >= 0 || text.indexOf('\0') >= 0 ||
                !text.endsWith("\n")) throw new IllegalArgumentException("Document encoding");
        Map<String, String> fields = new LinkedHashMap<>();
        for (String line : text.substring(0, text.length() - 1).split("\n", -1)) {
            int split = line.indexOf('=');
            if (split <= 0 || split != line.lastIndexOf('=') || !line.substring(0, split).matches("[a-zA-Z0-9_.]+"))
                throw new IllegalArgumentException("Document field");
            if (fields.put(line.substring(0, split), line.substring(split + 1)) != null)
                throw new IllegalArgumentException("Duplicate document field");
        }
        return fields;
    }
    private static String text(Map<String, String> fields) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> field : fields.entrySet()) out.append(field.getKey()).append('=').append(field.getValue()).append('\n');
        String value = out.toString(); parse(value); return value;
    }
    private static String take(Map<String, String> fields, String key) {
        String value = fields.remove(key);
        if (value == null) throw new IllegalArgumentException("Missing " + key);
        return value;
    }
    private static long number(String value) {
        if (!value.matches("0|[1-9][0-9]*")) throw new IllegalArgumentException("Number encoding");
        return Long.parseLong(value);
    }
    private static boolean bool(String value) {
        if (!value.equals("0") && !value.equals("1")) throw new IllegalArgumentException("Boolean encoding");
        return value.equals("1");
    }
    private static void schema(Map<String, String> fields) {
        if (!take(fields, "schema").equals("1")) throw new IllegalArgumentException("Document schema");
    }
    public static String encode(State state) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("schema", "1"); fields.put("id", hex(state.id)); fields.put("boot", hex(state.boot));
        fields.put("rule", hex(state.rule)); fields.put("generation", Long.toString(state.generation));
        fields.put("phase", state.phase.name()); fields.put("count", Integer.toString(state.fields.size()));
        for (Map.Entry<String, String> binding : state.priorities.entrySet())
            fields.put("priority." + binding.getKey(), hex(binding.getValue()));
        int index = 0;
        for (Field value : state.fields.values()) {
            String p = "field." + (index++) + ".";
            fields.put(p + "key", hex(value.plan.key)); fields.put(p + "baseline", hex(value.plan.baseline));
            fields.put(p + "target", hex(value.plan.target)); fields.put(p + "before", hex(value.plan.before.value));
            fields.put(p + "binding", hex(value.plan.before.binding)); fields.put(p + "manual", hex(value.plan.before.manualVersion));
            fields.put(p + "exact", value.plan.exact ? "1" : "0"); fields.put(p + "phase", value.phase.name());
            fields.put(p + "observed", value.observed == null ? "none" : hex(value.observed));
            fields.put(p + "detail", hex(value.detail));
        }
        return text(fields);
    }
    public static State state(String encoded) {
        Map<String, String> input = parse(encoded); schema(input);
        String id = unhex(take(input, "id")), boot = unhex(take(input, "boot")), rule = unhex(take(input, "rule"));
        long generation = number(take(input, "generation")); Phase phase = Phase.valueOf(take(input, "phase"));
        long count = number(take(input, "count"));
        if (count > 64) throw new IllegalArgumentException("Clock count");
        Map<String, Field> fields = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            String p = "field." + i + ".";
            String key = unhex(take(input, p + "key")), baseline = unhex(take(input, p + "baseline"));
            String target = unhex(take(input, p + "target"));
            Observation before = new Observation(unhex(take(input, p + "before")), unhex(take(input, p + "binding")),
                    unhex(take(input, p + "manual")));
            boolean exact = bool(take(input, p + "exact")); FieldPhase fieldPhase = FieldPhase.valueOf(take(input, p + "phase"));
            String observed = take(input, p + "observed"), detail = unhex(take(input, p + "detail"));
            Plan plan = new Plan(key, baseline, target, before, exact);
            if (fields.put(key, new Field(plan, fieldPhase, observed.equals("none") ? null : unhex(observed), detail)) != null)
                throw new IllegalArgumentException("Duplicate clock target");
        }
        Map<String, String> priorities = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : input.entrySet()) {
            if (!entry.getKey().matches("priority\\.(gpu|cpu_ufc|little_headroom)"))
                throw new IllegalArgumentException("Unknown lease fields");
            priorities.put(entry.getKey().substring(9), unhex(entry.getValue()));
        }
        return new State(id, boot, rule, generation, phase, fields, priorities);
    }

    public static final class Configuration {
        public final BatteryClockRule rule;
        public final Map<String, String> bindings;
        public Configuration(BatteryClockRule rule, Map<String, String> bindings) {
            this.rule = rule; this.bindings = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(bindings));
            for (Map.Entry<String, String> field : bindings.entrySet())
                if (!field.getKey().matches("policy[0-9]+|gpu") || field.getValue() == null || field.getValue().length() > 256)
                    throw new IllegalArgumentException("Clock binding");
            if (rule.mode == BatteryClockRule.Mode.PRESET) for (String key : rule.values.keySet())
                if (!bindings.containsKey(key.substring(0, key.indexOf('.')))) throw new IllegalArgumentException("Missing clock binding");
        }
    }
    public static String encode(Configuration config) {
        BatteryClockRule rule = config.rule;
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("schema", "1"); fields.put("id", rule.id); fields.put("name", hex(rule.name));
        fields.put("enabled", rule.enabled ? "1" : "0");
        fields.put("below", rule.belowPercent == null ? "none" : rule.belowPercent.toString());
        fields.put("saver", rule.followSystemSaver ? "1" : "0"); fields.put("mode", rule.mode.name());
        for (Map.Entry<String, String> value : rule.values.entrySet()) fields.put("value." + value.getKey(), value.getValue());
        for (Map.Entry<String, String> binding : config.bindings.entrySet()) fields.put("binding." + binding.getKey(), hex(binding.getValue()));
        return text(fields);
    }
    public static Configuration configuration(String encoded) {
        Map<String, String> fields = parse(encoded); schema(fields);
        String id = take(fields, "id"), name = unhex(take(fields, "name"));
        boolean enabled = bool(take(fields, "enabled")); String below = take(fields, "below");
        Integer threshold = below.equals("none") ? null : Math.toIntExact(number(below));
        boolean saver = bool(take(fields, "saver")); BatteryClockRule.Mode mode = BatteryClockRule.Mode.valueOf(take(fields, "mode"));
        Map<String, String> values = new LinkedHashMap<>(), bindings = new LinkedHashMap<>();
        for (Map.Entry<String, String> field : fields.entrySet()) {
            if (field.getKey().startsWith("value.")) values.put(field.getKey().substring(6), field.getValue());
            else if (field.getKey().startsWith("binding.")) bindings.put(field.getKey().substring(8), unhex(field.getValue()));
            else throw new IllegalArgumentException("Unknown battery rule field");
        }
        return new Configuration(new BatteryClockRule(id, name, enabled, threshold, saver, mode, values), bindings);
    }
}
