package com.mekki.exynos2200.xposed;

import android.content.ContentResolver;
import android.content.Context;
import android.os.Binder;
import android.os.Handler;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.XposedHelpers;

final class SdhmsCompatibility {
    private static final Profile[] PROFILES = {
            new Profile("One UI 8", "I1.g", "R1.X1", "v", "n", "t", "u", "Q1.j2", "p",
                    "Q1.b0", "Q1.a0", "Q1.D0"),
            new Profile("One UI 8.5", "w4.g", "l5.f5", "F", "t", "D", "E", "k5.m5", "o",
                    "k5.b1", "k5.a1", "k5.e2", "k5.h1"),
            // Class hints for S918BXXUAZZI8 (SDHMS vc 37). Other builds rename them; the registry below
            // resolves limiters by Samsung's own names.
            new Profile("One UI 9", "v4.g", "k5.w4", "F", "t", "D", "E", "j5.m5", "o",
                    "j5.c1", "j5.b1", "j5.e2", "j5.h1"),
    };

    // This class and field keep their names on every verified build. The field's type is the registry
    // that holds each limiter under a fixed name.
    static final String HIGH_BRIGHTNESS_SCENARIO = "com.sec.android.sdhms.thermal.siop.scenario.HighBrightness";
    static final String LIMITER_HELPER_FIELD = "mLimiterHelper";
    static final String LIMITER_CPU = "CPUFreqMax";
    static final String LIMITER_LITTLE_CPU = "CPUFreqLittleMax";
    static final String LIMITER_GPU = "GPUFreqMax";
    static final String LIMITER_CHARGING = "Charging";

    private SdhmsCompatibility() {
    }

    static LimiterRegistry resolveLimiterRegistry(ClassLoader classLoader) {
        try {
            return resolveLimiterRegistry(Class.forName(HIGH_BRIGHTNESS_SCENARIO, false, classLoader));
        } catch (Throwable ignored) {
            return null;
        }
    }

    // Registry shape: one lookup(String) returning an abstract base with k(int, boolean), and one
    // register(String, base).
    static LimiterRegistry resolveLimiterRegistry(Class<?> scenarioClass) {
        if (scenarioClass == null) return null;
        Class<?> registry;
        try {
            registry = scenarioClass.getDeclaredField(LIMITER_HELPER_FIELD).getType();
        } catch (Throwable ignored) {
            return null;
        }
        if (registry.isPrimitive() || registry.isInterface() || registry.getName().startsWith("java.")) {
            return null;
        }
        Method lookup = null;
        for (Method method : registry.getDeclaredMethods()) {
            Class<?>[] params = method.getParameterTypes();
            if (Modifier.isStatic(method.getModifiers()) || params.length != 1 || params[0] != String.class
                    || !isLimiterBase(method.getReturnType())) {
                continue;
            }
            if (lookup != null) return null;
            lookup = method;
        }
        if (lookup == null) return null;
        Class<?> base = lookup.getReturnType();
        Method register = null;
        for (Method method : registry.getDeclaredMethods()) {
            Class<?>[] params = method.getParameterTypes();
            if (Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class
                    || params.length != 2 || params[0] != String.class || params[1] != base) {
                continue;
            }
            if (register != null) return null;
            register = method;
        }
        return register == null ? null : new LimiterRegistry(registry, base, lookup, register);
    }

    static boolean isLimiterBase(Class<?> type) {
        if (type == null || type.isInterface() || !Modifier.isAbstract(type.getModifiers())) return false;
        try {
            return type.getDeclaredMethod("k", int.class, boolean.class).getReturnType() == void.class;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }

    // Live registry held by the HighBrightness scenario.
    static Object limiterRegistryInstance(Object service, LimiterRegistry registry) {
        return limiterRegistryInstance(service, registry, HIGH_BRIGHTNESS_SCENARIO);
    }

    static Object limiterRegistryInstance(Object service, LimiterRegistry registry, String scenarioClassName) {
        if (service == null || registry == null) return null;
        Object scenario = fieldValueByType(service, scenarioClassName);
        Object helper = findFieldValue(scenario, LIMITER_HELPER_FIELD);
        return registry.registryClass.isInstance(helper) ? helper : null;
    }

    // Samsung's limiter manager: g(Context) singleton with the brightness (h/k) and modem (i/l) switches.
    static boolean matchesHiddenManagerContract(Class<?> type, Class<?> limiterBase) {
        if (type == null) return false;
        try {
            Method get = type.getDeclaredMethod("g", Context.class);
            if (!Modifier.isStatic(get.getModifiers()) || get.getReturnType() != type
                    || type.getDeclaredMethod("h").getReturnType() != boolean.class
                    || type.getDeclaredMethod("i").getReturnType() != boolean.class
                    || type.getDeclaredMethod("k", boolean.class).getReturnType() != void.class
                    || type.getDeclaredMethod("l", boolean.class).getReturnType() != void.class) {
                return false;
            }
        } catch (NoSuchMethodException ignored) {
            return false;
        }
        boolean hasList = false;
        boolean hasLimiter = limiterBase == null;
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            if (List.class.isAssignableFrom(field.getType())) hasList = true;
            if (limiterBase != null && field.getType() == limiterBase) hasLimiter = true;
        }
        return hasList && hasLimiter;
    }

    // Try the hint, then the same simple name in the registry's package (builds move whole packages,
    // e.g. k5.m5 -> j5.m5), then that package's short names.
    static Class<?> resolveHiddenManager(ClassLoader classLoader, Profile profile, LimiterRegistry registry) {
        Class<?> base = registry == null ? null : registry.baseClass;
        String hint = profile == null ? null : profile.hiddenLimiterClassName;
        Class<?> found = loadMatchingHiddenManager(classLoader, hint, base);
        if (found != null || registry == null) return found;
        String pkg = packageOf(registry.registryClass.getName());
        if (pkg == null) return null;
        if (hint != null) {
            found = loadMatchingHiddenManager(classLoader, pkg + "." + simpleNameOf(hint), base);
            if (found != null) return found;
        }
        for (char c = 'a'; c <= 'z'; c++) {
            found = loadMatchingHiddenManager(classLoader, pkg + "." + c, base);
            if (found != null) return found;
            for (int d = 0; d <= 9; d++) {
                found = loadMatchingHiddenManager(classLoader, pkg + "." + c + d, base);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Class<?> loadMatchingHiddenManager(ClassLoader classLoader, String name, Class<?> base) {
        if (name == null || name.isEmpty()) return null;
        try {
            Class<?> type = Class.forName(name, false, classLoader);
            return matchesHiddenManagerContract(type, base) ? type : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String packageOf(String className) {
        int dot = className == null ? -1 : className.lastIndexOf('.');
        return dot <= 0 ? null : className.substring(0, dot);
    }

    private static String simpleNameOf(String className) {
        int dot = className.lastIndexOf('.');
        return dot < 0 ? className : className.substring(dot + 1);
    }

    static Profile detect(ClassLoader classLoader) {
        for (Profile profile : PROFILES) {
            try {
                Class<?> serviceClass = Class.forName(profile.serviceClassName, false, classLoader);
                if (matchesServiceContract(serviceClass, profile)) {
                    return profile;
                }
            } catch (Throwable ignored) {
                // Try the next One UI generation.
            }
        }
        return null;
    }

    static boolean matchesServiceContract(Class<?> serviceClass, Profile profile) {
        if (serviceClass == null || profile == null
                || !profile.serviceClassName.equals(serviceClass.getName())) {
            return false;
        }
        try {
            return serviceClass.getDeclaredMethod("D").getReturnType() == boolean.class
                    && serviceClass.getDeclaredMethod("G", int.class).getReturnType() == boolean.class
                    && serviceClass.getDeclaredMethod("H", int.class).getReturnType() == boolean.class
                    && serviceClass.getDeclaredMethod("I", String.class, int.class)
                    .getReturnType() == boolean.class;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }

    static boolean matchesSiopCapContract(Class<?> capClass) {
        if (capClass == null) {
            return false;
        }
        boolean hasCapMethod = false;
        for (Method method : capClass.getDeclaredMethods()) {
            if (!"k".equals(method.getName())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length >= 1 && params[0] == int.class && method.getReturnType() == void.class) {
                hasCapMethod = true;
                break;
            }
        }
        if (!hasCapMethod) {
            return false;
        }
        for (Class<?> type = capClass; type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType().getName().contains("SemDvfsManager")) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean matchesChargingSiopContract(Class<?> capClass) {
        if (capClass == null) {
            return false;
        }
        try {
            return capClass.getDeclaredMethod("k", int.class, boolean.class).getReturnType() == void.class;
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }

    static Object fieldValueByType(Object owner, String className) {
        if (owner == null || className == null) {
            return null;
        }
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (!className.equals(field.getType().getName())) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(owner);
                    if (value != null) {
                        return value;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    static Object findFieldValue(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (IllegalAccessException ignored) {
                return null;
            }
        }
        return null;
    }

    static Object invokeStaticNoArg(String className, String methodName, ClassLoader classLoader) {
        try {
            Class<?> type = XposedHelpers.findClass(className, classLoader);
            Method method = type.getDeclaredMethod(methodName);
            method.setAccessible(true);
            return method.invoke(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Object firstContextFromObject(Object target) {
        Object context = findFieldValue(target, "f5510a");
        if (context == null) context = findFieldValue(target, "f3031a");
        if (context == null) context = findFieldValue(target, "mContext");
        if (context == null) context = findFieldValue(target, "context");
        if (context == null && target != null) {
            for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (!Context.class.isAssignableFrom(field.getType())) {
                        continue;
                    }
                    try {
                        field.setAccessible(true);
                        context = field.get(target);
                        if (context != null) {
                            return context;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return context;
    }

    static ContentResolver resolverFromContextObject(Object context) {
        if (context == null) {
            return null;
        }
        try {
            return (ContentResolver) XposedHelpers.callMethod(context, "getContentResolver");
        } catch (Throwable ignored) {
            return null;
        }
    }

    static ContentResolver resolverFromAnyContext(Object target) {
        ContentResolver resolver = resolverFromContextObject(firstContextFromObject(target));
        if (resolver != null) {
            return resolver;
        }
        Object application = invokeStaticNoArg(
                "android.app.ActivityThread",
                "currentApplication",
                target == null ? SdhmsCompatibility.class.getClassLoader() : target.getClass().getClassLoader()
        );
        return resolverFromContextObject(application);
    }

    static boolean isCallingAppOrShell(Object context) {
        int uid = Binder.getCallingUid();
        if (uid == 2000) {
            return true;
        }
        if (context == null) {
            return false;
        }
        try {
            Object packageManager = XposedHelpers.callMethod(context, "getPackageManager");
            String[] packages = (String[]) XposedHelpers.callMethod(
                    packageManager,
                    "getPackagesForUid",
                    uid
            );
            if (packages == null) {
                return false;
            }
            for (String packageName : packages) {
                if (SdhmsHookContract.isAllowedCallerPackage(packageName)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    static Handler ownerHandler(Object service, Profile profile) {
        Object controller = profile == null ? null : fieldValueByType(service, profile.controllerClassName);
        Object handler = fieldValueByType(controller, Handler.class.getName());
        if (!(handler instanceof Handler)) {
            handler = fieldValueByType(service, Handler.class.getName());
        }
        return handler instanceof Handler ? (Handler) handler : null;
    }

    static boolean controllerReady(Object service, Object binder, Profile profile) {
        if (service == null || binder == null || profile == null) return false;
        Object controller = fieldValueByType(service, profile.controllerClassName);
        if (controller == null || fieldValueByType(controller,
                "com.sec.android.sdhms.thermal.database.AppDatabase") == null) {
            return false;
        }
        try {
            // Room applies control flags last; the getter returns -1 until then.
            Object flags = XposedHelpers.callMethod(binder, "getThermalControlFlag");
            return flags instanceof Integer && (Integer) flags >= 0;
        } catch (Throwable unavailable) {
            return false;
        }
    }

    static Object thermalServiceFromBinder(Object binderService, Class<?> expectedServiceClass) {
        if (binderService == null) {
            return null;
        }
        for (Class<?> type = binderService.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                Object host;
                try {
                    field.setAccessible(true);
                    host = field.get(binderService);
                } catch (Throwable ignored) {
                    continue;
                }
                if (host == null || !"com.sec.android.sdhms.MainApplication".equals(host.getClass().getName())) {
                    continue;
                }
                Object service = lookupThermalService(host, expectedServiceClass);
                if (service != null) {
                    return service;
                }
            }
        }
        return null;
    }

    private static Object lookupThermalService(Object host, Class<?> expectedServiceClass) {
        for (String methodName : new String[]{"c", "b"}) {
            for (Class<?> type = host.getClass(); type != null; type = type.getSuperclass()) {
                try {
                    Method method = type.getDeclaredMethod(methodName, String.class);
                    method.setAccessible(true);
                    Object service = method.invoke(host, "Thermal");
                    if (isExpectedThermalService(service, expectedServiceClass)) {
                        return service;
                    }
                } catch (NoSuchMethodException ignored) {
                    // Lookup method of the other One UI generation.
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static boolean isExpectedThermalService(Object service, Class<?> expectedServiceClass) {
        if (service == null) {
            return false;
        }
        if (expectedServiceClass != null) {
            return expectedServiceClass.isInstance(service);
        }
        try {
            service.getClass().getDeclaredMethod("H", int.class);
            service.getClass().getDeclaredMethod("I", String.class, int.class);
            service.getClass().getDeclaredMethod("G", int.class);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // OEM RIL packet built like k5.r1.p(int): header 0x11 0x98, length 7, enabled=0, mask=0.
    static byte[] buildCpZeroClearPayload() {
        return new byte[]{0x11, (byte) 0x98, 0x00, 0x07, 0x00, 0x00, 0x00};
    }

    // While released, the modem mask is always 0, whatever Samsung's raw bitmask says.
    static int effectiveCpDesiredMask(boolean modemReleased, int rawMask) {
        return modemReleased ? 0 : (rawMask & 0xffff);
    }

    static boolean shouldSendCpZeroClear(
            boolean modemReleased,
            boolean generationConfirmed,
            int sentMask,
            boolean sentEnabled,
            boolean forceArmed
    ) {
        return modemReleased && (!generationConfirmed || sentMask != 0 || sentEnabled || forceArmed);
    }

    static boolean permitsCpCooldown(boolean disabled, int desiredMask, int sentMask) {
        return permitsCpCooldown(disabled, desiredMask, sentMask, desiredMask != 0, sentMask != 0);
    }

    // A resend may only clear throttling while released. Stock SDHMS sends nothing in that state.
    static boolean permitsCpForceSend(boolean disabled, int desiredMask) {
        return desiredMask >= 0 && desiredMask <= 0xffff && (!disabled || desiredMask == 0);
    }

    // Lets Samsung's sender through only to clear bits it already sent.
    static boolean permitsCpCooldown(
            boolean disabled,
            int desiredMask,
            int sentMask,
            boolean desiredEnabled,
            boolean sentEnabled
    ) {
        return disabled && desiredMask >= 0 && desiredMask <= 0xffff
                && sentMask >= 0 && sentMask <= 0xffff
                && (desiredMask != sentMask || !desiredEnabled && sentEnabled)
                && (desiredMask & ~sentMask) == 0 && (!desiredEnabled || sentEnabled);
    }

    static final class CpSendWitness {
        static final class Attempt {
            final long epoch;
            final String generation;
            final Object owner;
            final Object binder;
            final Set<?> subscriptions;
            final int mask;
            final boolean enabled;

            private Attempt(long epoch, String generation, Object owner, Object binder,
                    Set<?> subscriptions, int mask, boolean enabled) {
                this.epoch = epoch;
                this.generation = generation;
                this.owner = owner;
                this.binder = binder;
                this.subscriptions = new HashSet<>(subscriptions);
                this.mask = mask;
                this.enabled = enabled;
            }
        }

        private long epoch;
        private String generation;
        private Object owner;
        private Object binder;
        private Set<?> subscriptions;
        private int mask;
        private boolean enabled;

        synchronized void invalidate() {
            epoch++;
            generation = null;
            owner = null;
            binder = null;
            subscriptions = null;
        }

        private static boolean validSubscriptions(Set<?> ids) {
            if (ids == null || ids.isEmpty()) return false;
            for (Object id : ids) if (!(id instanceof Integer) || (Integer) id < 0) return false;
            return true;
        }

        synchronized Attempt beginZeroClear(
                String currentGeneration,
                Object candidateOwner,
                Object candidateBinder,
                boolean binderAlive,
                Set<?> currentSubscriptions,
                boolean ready
        ) {
            if (currentGeneration == null || currentGeneration.isEmpty() || candidateOwner == null
                    || candidateBinder == null || !binderAlive || !ready
                    || !validSubscriptions(currentSubscriptions)) {
                return null;
            }
            return new Attempt(epoch, currentGeneration, candidateOwner, candidateBinder,
                    currentSubscriptions, 0, false);
        }

        synchronized boolean acknowledgeZeroClear(
                Attempt before,
                String currentGeneration,
                Object candidateOwner,
                Object usedBinder,
                boolean binderAlive,
                Set<?> currentSubscriptions,
                boolean ipcSucceeded,
                boolean ready,
                boolean forceStillArmed,
                int sentMask,
                boolean sentEnabled
        ) {
            return acknowledge(before, currentGeneration, candidateOwner, usedBinder, binderAlive,
                    currentSubscriptions, ipcSucceeded, ready, forceStillArmed, 0, sentMask, false, sentEnabled);
        }

        synchronized Attempt begin(
                String currentGeneration,
                Object candidateOwner,
                Object previousBinder,
                boolean previousBinderAlive,
                Set<?> currentSubscriptions,
                boolean ready,
                boolean disabled,
                boolean forced,
                int desiredMask,
                int sentMask,
                boolean desiredEnabled,
                boolean sentEnabled
        ) {
            if (currentGeneration == null || currentGeneration.isEmpty() || candidateOwner == null
                    || (previousBinder != null && !previousBinderAlive) || !validSubscriptions(currentSubscriptions)
                    || !ready || disabled || desiredMask < 0 || desiredMask > 0xffff
                    || sentMask < 0 || sentMask > 0xffff
                    || (!forced && desiredMask == sentMask && desiredEnabled == sentEnabled)) {
                return null;
            }
            return new Attempt(epoch, currentGeneration, candidateOwner, previousBinder,
                    currentSubscriptions, desiredMask, desiredEnabled);
        }

        synchronized boolean matches(
                String currentGeneration,
                Object candidateOwner,
                Object candidateBinder,
                Set<?> candidateSubscriptions,
                int sentMask,
                boolean sentEnabled
        ) {
            return owner != null && owner == candidateOwner && binder != null && binder == candidateBinder
                    && generation != null && generation.equals(currentGeneration)
                    && subscriptions != null && !subscriptions.isEmpty()
                    && subscriptions.equals(candidateSubscriptions) && mask == sentMask && enabled == sentEnabled;
        }

        synchronized boolean generationReady(
                String currentGeneration,
                Object candidateOwner,
                Object candidateBinder,
                boolean binderAlive,
                Set<?> candidateSubscriptions,
                boolean controllerReady,
                boolean forceArmed,
                int sentMask,
                boolean sentEnabled
        ) {
            return binderAlive && controllerReady && !forceArmed
                    && matches(currentGeneration, candidateOwner, candidateBinder, candidateSubscriptions, sentMask, sentEnabled);
        }

        synchronized boolean acknowledge(
                Attempt before,
                String currentGeneration,
                Object candidateOwner,
                Object usedBinder,
                boolean binderAlive,
                Set<?> currentSubscriptions,
                boolean nativeReturned,
                boolean ready,
                boolean forceStillArmed,
                int desiredMask,
                int sentMask,
                boolean desiredEnabled,
                boolean sentEnabled
        ) {
            if (before == null) return false;
            boolean sameEpoch = before.epoch == epoch;
            invalidate();
            if (!sameEpoch || !nativeReturned || !ready || forceStillArmed || !binderAlive
                    || usedBinder == null || (before.binder != null && before.binder != usedBinder)
                    || before.owner != candidateOwner || !before.generation.equals(currentGeneration)
                    || !validSubscriptions(currentSubscriptions) || !before.subscriptions.equals(currentSubscriptions)
                    || before.mask != desiredMask || before.mask != sentMask
                    || before.enabled != desiredEnabled || before.enabled != sentEnabled) {
                return false;
            }
            generation = currentGeneration;
            owner = candidateOwner;
            binder = usedBinder;
            subscriptions = new HashSet<>(currentSubscriptions);
            mask = before.mask;
            enabled = before.enabled;
            return true;
        }
    }

    static final class LimiterRegistry {
        final Class<?> registryClass;
        final Class<?> baseClass;
        final Method lookup;
        final Method register;

        LimiterRegistry(Class<?> registryClass, Class<?> baseClass, Method lookup, Method register) {
            this.registryClass = registryClass;
            this.baseClass = baseClass;
            this.lookup = lookup;
            this.register = register;
        }
    }

    static final class Profile {
        final String label;
        final String serviceClassName;
        final String controllerClassName;
        final String controllerSetDeltaMethod;
        final String controllerGetDeltaMethod;
        final String controllerShiftDeltaMethod;
        final String controllerSetFlagsMethod;
        final String hiddenLimiterClassName;
        final String temperatureShiftMethod;
        final String cpuCapClassName;
        final String littleCpuCapClassName;
        final String gpuCapClassName;
        final String chargingCapClassName;

        Profile(
                String label,
                String serviceClassName,
                String controllerClassName,
                String controllerSetDeltaMethod,
                String controllerGetDeltaMethod,
                String controllerShiftDeltaMethod,
                String controllerSetFlagsMethod,
                String hiddenLimiterClassName,
                String temperatureShiftMethod
        ) {
            this(label, serviceClassName, controllerClassName, controllerSetDeltaMethod,
                    controllerGetDeltaMethod, controllerShiftDeltaMethod, controllerSetFlagsMethod,
                    hiddenLimiterClassName, temperatureShiftMethod, null, null, null);
        }

        Profile(
                String label,
                String serviceClassName,
                String controllerClassName,
                String controllerSetDeltaMethod,
                String controllerGetDeltaMethod,
                String controllerShiftDeltaMethod,
                String controllerSetFlagsMethod,
                String hiddenLimiterClassName,
                String temperatureShiftMethod,
                String cpuCapClassName,
                String littleCpuCapClassName,
                String gpuCapClassName
        ) {
            this(label, serviceClassName, controllerClassName, controllerSetDeltaMethod,
                    controllerGetDeltaMethod, controllerShiftDeltaMethod, controllerSetFlagsMethod,
                    hiddenLimiterClassName, temperatureShiftMethod,
                    cpuCapClassName, littleCpuCapClassName, gpuCapClassName, null);
        }

        Profile(
                String label,
                String serviceClassName,
                String controllerClassName,
                String controllerSetDeltaMethod,
                String controllerGetDeltaMethod,
                String controllerShiftDeltaMethod,
                String controllerSetFlagsMethod,
                String hiddenLimiterClassName,
                String temperatureShiftMethod,
                String cpuCapClassName,
                String littleCpuCapClassName,
                String gpuCapClassName,
                String chargingCapClassName
        ) {
            this.label = label;
            this.serviceClassName = serviceClassName;
            this.controllerClassName = controllerClassName;
            this.controllerSetDeltaMethod = controllerSetDeltaMethod;
            this.controllerGetDeltaMethod = controllerGetDeltaMethod;
            this.controllerShiftDeltaMethod = controllerShiftDeltaMethod;
            this.controllerSetFlagsMethod = controllerSetFlagsMethod;
            this.hiddenLimiterClassName = hiddenLimiterClassName;
            this.temperatureShiftMethod = temperatureShiftMethod;
            this.cpuCapClassName = cpuCapClassName;
            this.littleCpuCapClassName = littleCpuCapClassName;
            this.gpuCapClassName = gpuCapClassName;
            this.chargingCapClassName = chargingCapClassName;
        }
    }
}
