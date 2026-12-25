package com.mekki.exynos2200.worker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class BatteryClockLease {
    static final String WITHDRAWAL_FAILED = "Priority withdrawal could not be confirmed";
    public enum Phase { WAITING, PREPARING, ACTIVE, ENDING, FINISHED, ATTENTION }
    public enum PriorityHandoff { READY, PENDING, STOPPED }
    public enum FieldPhase { PREPARED, APPLYING, OWNED, RESTORE_WAITING, RESTORING, RESTORED, SUPERSEDED, UNAVAILABLE, UNCERTAIN }

    public static final class Observation {
        public final String value, binding, manualVersion;
        public Observation(String value, String binding, String manualVersion) {
            this.value = Objects.requireNonNull(value);
            this.binding = Objects.requireNonNull(binding);
            this.manualVersion = Objects.requireNonNull(manualVersion);
        }
        boolean sameOwner(Observation other) {
            return other != null && binding.equals(other.binding) && manualVersion.equals(other.manualVersion);
        }
    }
    public static final class Plan {
        public final String key, baseline, target;
        public final Observation before;
        public final boolean exact;
        public Plan(String key, String baseline, String target, Observation before, boolean exact) {
            this.key = Objects.requireNonNull(key); this.baseline = Objects.requireNonNull(baseline);
            this.target = Objects.requireNonNull(target); this.before = Objects.requireNonNull(before);
            this.exact = exact;
        }
    }
    public static final class Field {
        public final Plan plan;
        public final FieldPhase phase;
        public final String observed, detail;
        public Field(Plan plan, FieldPhase phase, String observed, String detail) {
            this.plan = Objects.requireNonNull(plan); this.phase = Objects.requireNonNull(phase);
            this.observed = observed; this.detail = Objects.requireNonNull(detail);
        }
        Field with(FieldPhase next, String value, String message) { return new Field(plan, next, value, message); }
    }
    public static final class State {
        public final String id, boot, rule;
        public final long generation;
        public final Phase phase;
        public final Map<String, Field> fields;
        public final Map<String, String> priorities;
        public State(String id, String boot, String rule, long generation, Phase phase, Map<String, Field> fields) {
            this(id, boot, rule, generation, phase, fields, Collections.emptyMap());
        }
        public State(String id, String boot, String rule, long generation, Phase phase, Map<String, Field> fields,
                     Map<String, String> priorities) {
            this.id = Objects.requireNonNull(id); this.boot = Objects.requireNonNull(boot);
            this.rule = Objects.requireNonNull(rule); this.generation = generation;
            if (generation < 0) throw new IllegalArgumentException("Invalid lease generation");
            this.phase = Objects.requireNonNull(phase);
            this.fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
            this.priorities = Collections.unmodifiableMap(new LinkedHashMap<>(priorities));
        }
        State phase(Phase next) { return new State(id, boot, rule, generation, next, fields, priorities); }
        State field(String key, Field value) {
            Map<String, Field> copy = new LinkedHashMap<>(fields); copy.put(key, value);
            return new State(id, boot, rule, generation, phase, copy, priorities);
        }
        boolean withdrawalFailed() {
            if (phase != Phase.ATTENTION || priorities.isEmpty()) return false;
            for (Field field : fields.values())
                if (field.phase != FieldPhase.UNAVAILABLE || !WITHDRAWAL_FAILED.equals(field.detail)) return false;
            return true;
        }
        public boolean unresolved() {
            for (Field field : fields.values()) if (field.phase == FieldPhase.UNCERTAIN ||
                    field.phase == FieldPhase.APPLYING || field.phase == FieldPhase.RESTORING ||
                    field.phase == FieldPhase.RESTORE_WAITING) return true;
            return false;
        }
    }
    public interface Port {
        String boot() throws Exception;
        String newId();
        State load() throws Exception;
        void store(State state) throws Exception;
        List<Plan> plan(BatteryClockRule rule) throws Exception;
        default Map<String, String> priorityBindings() throws Exception { return Collections.emptyMap(); }
        default PriorityHandoff priorityHandoff(State state) throws Exception { return PriorityHandoff.READY; }
        Observation observe(Plan plan) throws Exception;
        default boolean separateRequest(Plan plan) { return false; }
        Observation write(Plan plan, String value) throws Exception;
    }

    private final Port port;
    public BatteryClockLease(Port port) { this.port = Objects.requireNonNull(port); }
    private State save(State state) throws Exception { port.store(state); return state; }
    private State field(State state, Field field) throws Exception { return save(state.field(field.plan.key, field)); }
    private static boolean current(Plan plan, Observation value, String expected) {
        return plan.before.sameOwner(value) && value.value.equals(expected);
    }

    static List<Plan> orderedPlans(List<Plan> input) {
        List<Plan> plans = new ArrayList<>(input);
        for (Plan governor : new ArrayList<>(plans)) {
            if (!governor.key.matches("policy[0-9]+\\.governor")) continue;
            String maximumKey = governor.key.substring(0, governor.key.indexOf('.')) + ".max";
            for (int i = 0; i < plans.size(); i++) {
                if (!plans.get(i).key.equals(maximumKey)) continue;
                if (plans.indexOf(governor) > i) {
                    plans.remove(governor);
                    plans.add(i, governor);
                }
                break;
            }
        }
        Plan min = null, max = null;
        for (Plan plan : plans) {
            if (plan.key.equals("gpu.min")) min = plan;
            if (plan.key.equals("gpu.max")) max = plan;
        }
        if (min == null || max == null) return plans;
        int first = Math.min(plans.indexOf(min), plans.indexOf(max));
        boolean raiseFirst = Long.parseLong(min.target) > Long.parseLong(max.before.value);
        plans.remove(min); plans.remove(max);
        plans.add(first, raiseFirst ? max : min);
        plans.add(first + 1, raiseFirst ? min : max);
        return plans;
    }

    public State update(BatteryClockRule rule, BatteryClockRule.Sample sample) throws Exception {
        String boot = port.boot();
        State state = port.load();
        if (state == null || !state.boot.equals(boot)) {
            state = save(new State(port.newId(), boot, rule.id, 0, Phase.WAITING, Collections.emptyMap()));
        }
        for (Field value : new ArrayList<>(state.fields.values())) {
            if (value.phase == FieldPhase.APPLYING || value.phase == FieldPhase.RESTORING)
                state = field(state, value.with(FieldPhase.UNCERTAIN, value.observed, "Interrupted write; review required"));
            else if (value.phase == FieldPhase.PREPARED && state.phase != Phase.PREPARING)
                state = field(state, value.with(FieldPhase.UNAVAILABLE, null, "Interrupted activation; no replay"));
        }
        BatteryClockRule.Trigger trigger = rule.trigger(sample);
        boolean changedRule = !state.rule.equals(rule.id);
        boolean ending = changedRule || trigger == BatteryClockRule.Trigger.INACTIVE || state.phase == Phase.ENDING;
        if (ending && state.withdrawalFailed()) {
            state = save(new State(port.newId(), boot, rule.id, state.generation, Phase.WAITING, Collections.emptyMap()));
            changedRule = false;
        }
        if (state.phase == Phase.PREPARING || state.phase == Phase.ACTIVE || state.phase == Phase.ENDING || state.phase == Phase.ATTENTION) {
            state = observeOverrides(state);
            if (!ending) return state.phase == Phase.PREPARING && trigger == BatteryClockRule.Trigger.ACTIVE ? activate(state) : state;
            state = restore(state);
            if (state.unresolved()) return save(state.phase(Phase.ATTENTION));
            state = save(state.phase(Phase.FINISHED));
        }
        if (trigger == BatteryClockRule.Trigger.INACTIVE) {
            if (state.phase != Phase.WAITING || changedRule)
                state = save(new State(state.id, boot, rule.id, state.generation, Phase.WAITING, state.fields, state.priorities));
            return state;
        }
        if (trigger == BatteryClockRule.Trigger.UNKNOWN || state.unresolved()) return state;
        if (state.phase != Phase.WAITING && !changedRule) return state;
        List<Plan> plans = orderedPlans(port.plan(rule));
        Map<String, String> priorities = port.priorityBindings();
        if (plans.isEmpty() && priorities.isEmpty() || plans.size() > 64)
            throw new IllegalArgumentException("No qualified clock targets");
        Map<String, Field> fields = new LinkedHashMap<>();
        for (Plan plan : plans) if (fields.put(plan.key, new Field(plan, FieldPhase.PREPARED, null, "")) != null)
            throw new IllegalArgumentException("Duplicate clock target");
        state = save(new State(port.newId(), boot, rule.id, Math.addExact(state.generation, 1),
                priorities.isEmpty() ? Phase.ACTIVE : Phase.PREPARING, fields, priorities));
        return activate(state);
    }

    private State activate(State state) throws Exception {
        if (state.phase == Phase.PREPARING) {
            PriorityHandoff handoff = port.priorityHandoff(state);
            if (handoff == PriorityHandoff.PENDING) return state;
            if (handoff == PriorityHandoff.STOPPED) {
                Map<String, Field> fields = new LinkedHashMap<>(state.fields);
                fields.replaceAll((key, value) -> value.phase == FieldPhase.PREPARED
                        ? value.with(FieldPhase.UNAVAILABLE, null, WITHDRAWAL_FAILED) : value);
                return save(new State(state.id, state.boot, state.rule, state.generation, Phase.ATTENTION,
                        fields, state.priorities));
            }
            for (Field field : new ArrayList<>(state.fields.values())) {
                Plan plan = field.plan;
                if (plan.exact) continue;
                Observation afterSuspension;
                try { afterSuspension = port.observe(plan); } catch (Exception unavailable) { continue; }
                if (plan.before.sameOwner(afterSuspension)) state = field(state, new Field(
                        new Plan(plan.key, plan.baseline, plan.target, afterSuspension, false), field.phase, null, ""));
            }
            state = save(state.phase(Phase.ACTIVE));
        }
        for (String key : new ArrayList<>(state.fields.keySet())) {
            state = apply(state, state.fields.get(key));
            state = refreshMaximumAfterGovernor(state, state.fields.get(key));
        }
        return state;
    }

    private State refreshMaximumAfterGovernor(State state, Field governor) throws Exception {
        if (governor.phase != FieldPhase.OWNED || !governor.plan.exact ||
                !governor.plan.key.matches("policy[0-9]+\\.governor")) return state;
        String key = governor.plan.key.substring(0, governor.plan.key.indexOf('.')) + ".max";
        Field maximum = state.fields.get(key);
        if (maximum == null || maximum.phase != FieldPhase.PREPARED || maximum.plan.exact) return state;
        Observation afterGovernor;
        try { afterGovernor = port.observe(maximum.plan); }
        catch (Exception unavailable) { return state; }
        if (!maximum.plan.before.sameOwner(afterGovernor)) return state;
        Plan refreshed = new Plan(key, maximum.plan.baseline, maximum.plan.target, afterGovernor, false);
        return field(state, new Field(refreshed, FieldPhase.PREPARED, null, ""));
    }

    private State apply(State state, Field value) throws Exception {
        Observation before;
        try { before = port.observe(value.plan); }
        catch (Exception unavailable) { return field(state, value.with(FieldPhase.UNAVAILABLE, null, "Read unavailable")); }
        if (!current(value.plan, before, value.plan.before.value))
            return field(state, value.with(FieldPhase.SUPERSEDED, before.value, "Clock changed before activation"));
        if (value.plan.baseline.equals(value.plan.target))
            return field(state, value.with(FieldPhase.RESTORED, before.value, "Already selected"));
        state = field(state, value.with(FieldPhase.APPLYING, before.value, ""));
        Field result;
        try {
            Observation after = port.write(value.plan, value.plan.target);
            if (!value.plan.before.sameOwner(after) || value.plan.exact && !after.value.equals(value.plan.target))
                result = value.with(FieldPhase.UNCERTAIN, after.value, "Requested value not verified");
            else result = value.with(FieldPhase.OWNED, after.value, value.plan.exact ? "Applied" : "Accepted; aggregate readback");
        } catch (Exception failed) { result = value.with(FieldPhase.UNCERTAIN, null, "Write not confirmed; no replay"); }
        return field(state, result);
    }

    private State observeOverrides(State state) throws Exception {
        for (Field value : new ArrayList<>(state.fields.values())) if (value.phase == FieldPhase.OWNED ||
                value.phase == FieldPhase.UNCERTAIN || value.phase == FieldPhase.RESTORE_WAITING) {
            Observation now;
            try { now = port.observe(value.plan); }
            catch (Exception unavailable) { continue; }
            if (value.phase != FieldPhase.UNCERTAIN && value.plan.exact && port.separateRequest(value.plan) &&
                    value.plan.before.binding.equals(now.binding) && !now.value.equals(value.observed)) {
                state = field(state, value.with(FieldPhase.SUPERSEDED, now.value, "A newer limit takes precedence"));
                continue;
            }
            if (!value.plan.before.sameOwner(now) && value.plan.before.binding.equals(now.binding) &&
                    value.plan.exact && port.separateRequest(value.plan)) {
                if (value.phase == FieldPhase.UNCERTAIN) continue;
                if (now.value.equals(value.observed)) {
                    state = releaseSeparateRequest(state, value, now);
                    continue;
                }
            }
            if (!value.plan.before.sameOwner(now))
                state = field(state, value.with(FieldPhase.SUPERSEDED, now.value, "A newer clock choice takes precedence"));
        }
        return state;
    }

    private State releaseSeparateRequest(State state, Field value, Observation current) throws Exception {
        Plan release = new Plan(value.plan.key, value.plan.baseline, value.plan.target, current, true);
        state = field(state, new Field(release, FieldPhase.RESTORING, current.value,
                "Clearing temporary limit for the newer choice"));
        Field result;
        try {
            Observation after = port.write(release, release.baseline);
            result = new Field(release,
                    current.sameOwner(after) && after.value.equals(release.baseline) ? FieldPhase.RESTORED : FieldPhase.UNCERTAIN,
                    after.value, current.sameOwner(after) && after.value.equals(release.baseline)
                            ? "Temporary limit cleared" : "Temporary limit release not verified");
        } catch (Exception failed) {
            result = new Field(release, FieldPhase.UNCERTAIN, null, "Temporary limit release not confirmed; no replay");
        }
        return field(state, result);
    }

    static void validateRequestWrite(Plan plan, String value, Field durable, Observation current) {
        if (durable == null || !plan.exact || !durable.plan.exact || !durable.plan.key.equals(plan.key) ||
                !durable.plan.before.sameOwner(plan.before) || !durable.plan.before.value.equals(plan.before.value) ||
                !durable.plan.baseline.equals(plan.baseline) || !durable.plan.target.equals(plan.target) ||
                durable.phase != FieldPhase.APPLYING && durable.phase != FieldPhase.RESTORING)
            throw new IllegalArgumentException("Clock request intent changed");
        boolean applying = durable.phase == FieldPhase.APPLYING;
        String expected = applying ? durable.plan.before.value : durable.observed;
        if (!value.equals(applying ? plan.target : plan.baseline) ||
                !plan.before.sameOwner(current) || !current.value.equals(expected))
            throw new IllegalArgumentException("Clock request changed before write");
    }

    private State restore(State state) throws Exception {
        boolean restorable = false;
        for (Field value : state.fields.values())
            if (value.phase == FieldPhase.OWNED || value.phase == FieldPhase.RESTORE_WAITING) restorable = true;
        if (!restorable) return state;
        if (state.phase != Phase.ENDING) state = save(state.phase(Phase.ENDING));
        List<Field> reverse = new ArrayList<>(state.fields.values());
        Collections.reverse(reverse);
        for (Field value : reverse) {
            if (value.phase != FieldPhase.OWNED && value.phase != FieldPhase.RESTORE_WAITING) continue;
            Observation before;
            try { before = port.observe(value.plan); }
            catch (Exception unavailable) {
                state = field(state, value.with(FieldPhase.RESTORE_WAITING, value.observed, "Restore read unavailable")); continue;
            }
            if (!current(value.plan, before, value.observed)) {
                if (!value.plan.exact && value.plan.before.sameOwner(before)) {
                    state = field(state, value.with(FieldPhase.RESTORE_WAITING, value.observed,
                            "Effective limit changed; restore not attempted")); continue;
                }
                state = field(state, value.with(FieldPhase.SUPERSEDED, before.value, "Changed clock preserved")); continue;
            }
            state = field(state, value.with(FieldPhase.RESTORING, before.value, ""));
            Field result;
            try {
                Observation after = port.write(value.plan, value.plan.baseline);
                if (!value.plan.before.sameOwner(after) || value.plan.exact && !after.value.equals(value.plan.baseline))
                    result = value.with(FieldPhase.UNCERTAIN, after.value, "Restore not verified");
                else result = value.with(FieldPhase.RESTORED, after.value, value.plan.exact ? "Restored" : "Restore accepted; aggregate readback");
            } catch (Exception failed) { result = value.with(FieldPhase.UNCERTAIN, null, "Restore not confirmed; no replay"); }
            state = field(state, result);
        }
        return state;
    }
}
