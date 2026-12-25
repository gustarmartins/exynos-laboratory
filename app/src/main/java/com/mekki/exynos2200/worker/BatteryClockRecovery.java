package com.mekki.exynos2200.worker;

import java.util.LinkedHashMap;
import java.util.Map;
import static com.mekki.exynos2200.worker.BatteryClockLease.*;

final class BatteryClockRecovery {
    private BatteryClockRecovery() {}
    static String binding(ManagedFrequencyPriorityIntent intent) {
        return intent.boot + "|" + intent.session + "|" + intent.revision + "|" + intent.operation;
    }
    static State rebind(State state, String before, String planned, String request) {
        if (state.phase != Phase.ACTIVE && state.phase != Phase.PREPARING && state.phase != Phase.ENDING || state.priorities.isEmpty()) return state;
        Map<String, String> old = BatteryClockDocuments.parse(before), plan = BatteryClockDocuments.parse(planned);
        Map<String, String> operation = BatteryClockDocuments.parse(request);
        require("1".equals(plan.get("schema")) && state.boot.equals(plan.get("boot")), "Recovery boot");
        String id = plan.get("operation"), revision = plan.get("revision");
        require(id != null && id.matches("[A-Za-z0-9_-]{1,96}") && revision != null && revision.matches("[1-9][0-9]*"), "Recovery intent");
        require(revision.equals(old.get("REVISION")) && "1".equals(operation.get("schema")) &&
                ("at-boot " + state.boot + " frequency-recover " + old.get("FREQUENCY_WORKER_SESSION")).equals(operation.get("operation")),
                "Recovery request binding");
        long next = Long.parseLong(revision);
        Map<String, String> bindings = new LinkedHashMap<>(state.priorities);
        for (HyPerClockResource resource : HyPerClockResource.values()) {
            String key = ManagedFrequencyPriorityRecovery.resourceKey(resource);
            if (!bindings.containsKey(key)) continue;
            ManagedFrequencyPriorityIntent previous = ManagedFrequencyPriorityIntent.parse(before, resource);
            if (!binding(previous).equals(bindings.get(key))) continue;
            String session = plan.get(key + "_session");
            require(session != null && session.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}") &&
                    "1".equals(plan.get(key + "_enabled")) && previous.enabled && next > previous.revision &&
                    Integer.toString(previous.ceilingKhz).equals(plan.get(key + "_max")), "Recovery changed selected clocks");
            bindings.put(key, state.boot + "|" + session + "|" + revision + "|" + id);
        }
        return new State(state.id, state.boot, state.rule, state.generation, state.phase, state.fields, bindings);
    }
    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}
