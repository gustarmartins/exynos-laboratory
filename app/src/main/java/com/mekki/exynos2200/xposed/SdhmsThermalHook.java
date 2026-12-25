package com.mekki.exynos2200.xposed;

import android.annotation.SuppressLint;
import android.app.AndroidAppHelper;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.IntentFilter;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;

import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

final class SdhmsThermalHook {
    private static final String SDHMS_BINDER_SERVICE = "com.sec.android.sdhms.b";
    private static final String SEM_MULTIWINDOW_MANAGER = "com.samsung.android.app.SemMultiWindowManager";
    private static final String SSRM_REQUESTER = "SSRM";
    // SDHMS APKs verified for the k5.r1 repair.
    private static final String QUALIFIED_SDHMS_SHA256 =
            "4df2a7b6a4c33a44fe82d606938555a4167b1a1ad87d5385f7d8dce778272574";

    private static final AtomicBoolean PROCESSING_REPORTED = new AtomicBoolean(false);
    private static final AtomicBoolean CP_CLEAR_IN_FLIGHT = new AtomicBoolean(false);
    private static final int MAX_CP_CONSECUTIVE_FAILURES = 3;
    private static final String BATTERY_TEMP_SYSFS = "/sys/class/power_supply/battery/temp";
    private static final Object CAP_OWNERS_LOCK = new Object();
    private static final Set<Object> CPU_CAP_OWNERS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<Object> GPU_CAP_OWNERS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final WeakHashMap<Object, ChargingRequest> chargingRequests = new WeakHashMap<>();
    private static final Set<Class<?>> HOOKED_LIMITER_CLASSES = new HashSet<>();
    private static volatile SdhmsCompatibility.LimiterRegistry limiterRegistry;
    private static final Object HIDDEN_MANAGER_LOCK = new Object();
    private static volatile boolean hiddenManagerResolved;
    private static volatile Class<?> hiddenManagerClass;
    private static BroadcastReceiver chargingTemperatureReceiver;
    private static Boolean lastChargingTempInRange;

    private static final class ChargingRequest {
        final Method method;
        final int level;
        final boolean override;
        ChargingRequest(Method method, int level, boolean override) {
            this.method = method;
            this.level = level;
            this.override = override;
        }
    }
    private static volatile boolean cpCooldownQualified;
    private static volatile boolean powerBackOffQualified;
    private static volatile Object cpOwner;
    private static volatile Object powerBackOffOwner;
    private static final SdhmsCompatibility.CpSendWitness CP_SEND = new SdhmsCompatibility.CpSendWitness();
    private static volatile int cpConsecutiveFailures;
    private static volatile boolean cpSyncPublished;

    private static volatile Context ownerContext;
    private static volatile Object ownerService;
    private static volatile Object ownerBinder;
    private static volatile Handler ownerHandler;
    private static volatile SdhmsCompatibility.Profile ownerProfile;
    private static volatile ClassLoader ownerClassLoader;
    private static final Runnable RECONCILE = SdhmsThermalHook::reconcileOnOwnerThread;
    private static final SdhmsReconciler RECONCILER = new SdhmsReconciler(new OwnerReconcileHost());

    private SdhmsThermalHook() {
    }

    static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        SdhmsCompatibility.Profile profile = SdhmsCompatibility.detect(lpparam.classLoader);
        Class<?> implClass = profile == null ? null : XposedHelpers.findClassIfExists(
                profile.serviceClassName,
                lpparam.classLoader
        );
        hookProcessingSupport(lpparam);
        hookOwnerLifecycle(lpparam, implClass, profile);
        hookCpCooldown(lpparam);
        hookSdhmsBinderService(lpparam, implClass, profile);
        hookSsrmMultiWindowLimit(lpparam);
        boolean registryHooked = hookLimiterRegistry(lpparam.classLoader);
        if (profile == null || implClass == null) {
            Log.w(SdhmsHookContract.TAG, "SDHMS implementation profile unavailable; stable hooks remain active");
            persistentLog("SDHMS implementation profile unavailable; stable hooks remain active");
            return;
        }
        Log.i(SdhmsHookContract.TAG, "Matched SDHMS profile: " + profile.label);
        persistentLog("Matched SDHMS profile: " + profile.label);
        hookSdhmsService(lpparam, implClass, profile);
        hookSdhmsThermalDeltaController(lpparam, profile);
        if (!registryHooked) hookSdhmsSiopCaps(lpparam, profile);
    }

    // Zygote loads the feature list, so a missing flag can only be answered inside SDHMS.
    private static void hookProcessingSupport(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.samsung.android.feature.SemFloatingFeature",
                    lpparam.classLoader,
                    "getBoolean",
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable()
                                    || !SdhmsHookContract.FEATURE_PROCESSING.equals(param.args[0])
                                    || Boolean.TRUE.equals(param.getResult())
                                    || !processingSupportRequested()) {
                                return;
                            }
                            param.setResult(true);
                            reportProcessingApplied();
                        }
                    });
        } catch (Throwable t) {
            persistentLog("Processing speed support hook unavailable");
            XposedBridge.log(t);
        }
    }

    private static void reportProcessingApplied() {
        if (!PROCESSING_REPORTED.compareAndSet(false, true)) return;
        persistentLog("Processing speed support enabled by the owner");
        try {
            Settings.Global.putInt(AndroidAppHelper.currentApplication().getContentResolver(),
                    SdhmsHookContract.KEY_PROCESSING_APPLIED, Process.myPid());
        } catch (Throwable t) {
            PROCESSING_REPORTED.set(false);
            XposedBridge.log(t);
        }
    }

    private static boolean processingSupportRequested() {
        try {
            Context context = ownerContext != null ? ownerContext : AndroidAppHelper.currentApplication();
            return context != null && Settings.Global.getInt(
                    context.getContentResolver(), SdhmsHookContract.KEY_PROCESSING_SUPPORT, 0) == 1;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return false;
        }
    }

    // Samsung registers each limiter under a fixed name while the obfuscated classes move between
    // builds. Adopt the classes as they register.
    private static boolean hookLimiterRegistry(ClassLoader classLoader) {
        SdhmsCompatibility.LimiterRegistry registry = SdhmsCompatibility.resolveLimiterRegistry(classLoader);
        if (registry == null) {
            persistentLog("SDHMS limiter registry unavailable; using profile limiter hints");
            return false;
        }
        try {
            XposedBridge.hookMethod(registry.register, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || param.args == null || param.args.length != 2
                            || !(param.args[0] instanceof String)) {
                        return;
                    }
                    adoptLimiter((String) param.args[0], param.args[1]);
                }
            });
            limiterRegistry = registry;
            persistentLog("Hooked SDHMS limiter registry: " + registry.registryClass.getName());
            return true;
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS limiter registry hook failed");
            XposedBridge.log(t);
            return false;
        }
    }

    // Covers a registry filled before the hook was in place.
    private static void adoptRegisteredLimiters(Object service) {
        SdhmsCompatibility.LimiterRegistry registry = limiterRegistry;
        Object instance = SdhmsCompatibility.limiterRegistryInstance(service, registry);
        if (instance == null) return;
        for (String name : new String[]{
                SdhmsCompatibility.LIMITER_CPU, SdhmsCompatibility.LIMITER_LITTLE_CPU,
                SdhmsCompatibility.LIMITER_GPU, SdhmsCompatibility.LIMITER_CHARGING}) {
            try {
                registry.lookup.setAccessible(true);
                adoptLimiter(name, registry.lookup.invoke(instance, name));
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        }
    }

    private static void adoptLimiter(String name, Object limiter) {
        if (limiter == null) return;
        switch (name) {
            case SdhmsCompatibility.LIMITER_CPU:
                hookSingleSiopCapClass(limiter.getClass(), "SIOP_ARM_MAX", false);
                break;
            case SdhmsCompatibility.LIMITER_LITTLE_CPU:
                hookSingleSiopCapClass(limiter.getClass(), "SIOP_LITTLE_ARM_MAX", false);
                break;
            case SdhmsCompatibility.LIMITER_GPU:
                hookSingleSiopCapClass(limiter.getClass(), "SIOP_GPU_FREQ_MAX", true);
                break;
            case SdhmsCompatibility.LIMITER_CHARGING:
                hookChargingSiopClass(limiter.getClass());
                break;
            default:
                break;
        }
    }

    private static boolean markLimiterClassHooked(Class<?> type) {
        synchronized (HOOKED_LIMITER_CLASSES) {
            return HOOKED_LIMITER_CLASSES.add(type);
        }
    }

    // Samsung's modem switch (k5.m5.l(true)) calls k5.r1.p(-1) before it sets its flag, which sends the
    // current throttle mask to the modem when hot. It also leaves out PowerBackOff (k5.v2).
    private static void hookCpCooldown(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!SdhmsHookContract.ENABLE_CP_FORCE_SEND_REPAIR) {
            cpCooldownQualified = false;
            powerBackOffQualified = false;
            persistentLog("CP cooldown force-send repair gated off (stock CP sender)");
            return;
        }
        try {
            if (lpparam.appInfo == null || !QUALIFIED_SDHMS_SHA256.equals(sha256(lpparam.appInfo.sourceDir))) {
                persistentLog("CP zero-clear release skipped: unrecognized SDHMS build");
                return;
            }
            Class<?> type = XposedHelpers.findClass("k5.r1", lpparam.classLoader);
            for (String field : new String[]{"h", "i", "n"}) {
                if (type.getDeclaredField(field).getType() != boolean.class) return;
            }
            for (String field : new String[]{"j", "k"}) {
                if (type.getDeclaredField(field).getType() != short.class) return;
            }
            if (type.getDeclaredField("f").getType() != int.class
                    || type.getDeclaredField("g").getType() != int.class
                    || type.getDeclaredMethod("q", int.class).getReturnType() != short.class
                    || type.getDeclaredMethod("p", int.class).getReturnType() != void.class
                    || type.getDeclaredMethod("b").getReturnType() != boolean.class
                    || type.getDeclaredMethod("c").getReturnType() != boolean.class
                    || type.getDeclaredMethod("s").getReturnType() != void.class
                    || type.getDeclaredMethod("w").getReturnType() != void.class
                    || !android.os.IInterface.class.isAssignableFrom(type.getDeclaredField("d").getType())
                    || !android.os.IInterface.class.isAssignableFrom(type.getDeclaredMethod("r").getReturnType())) {
                return;
            }
            Class<?> aggregate = XposedHelpers.findClass("k5.o3", lpparam.classLoader);
            if (aggregate.getDeclaredField("p").getType() != boolean.class
                    || !Set.class.isAssignableFrom(aggregate.getDeclaredField("r").getType())
                    || type.getDeclaredField("q").getType() != aggregate
                    || aggregate.getDeclaredMethod("b0", String.class) == null) {
                return;
            }
            Class<?> subscriptionEvents = XposedHelpers.findClass("k5.p0", lpparam.classLoader);
            if (subscriptionEvents.getDeclaredField("a").getType() != aggregate) return;
            Class<?> death = XposedHelpers.findClass("k5.p1", lpparam.classLoader);
            if (death.getDeclaredField("a").getType() != type) return;

            XposedBridge.hookAllMethods(type, "p", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!cpCooldownQualified || param.args == null || param.args.length != 1) return;
                    cpOwner = param.thisObject;
                    if (!isModemReleaseDesired(param.thisObject)) {
                        param.setObjectExtra("exynos2200.cp.released", Boolean.FALSE);
                        return;
                    }
                    // Block Samsung's sender while released so no throttle mask reaches the modem.
                    param.setObjectExtra("exynos2200.cp.released", Boolean.TRUE);
                    param.setResult(null);
                    try {
                        ensureCpZeroCleared(param.thisObject);
                    } catch (Throwable error) {
                        XposedBridge.log(error);
                    }
                    publishCpState(param.thisObject);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!cpCooldownQualified) return;
                    if (Boolean.FALSE.equals(param.getObjectExtra("exynos2200.cp.released"))) {
                        publishCpState(param.thisObject);
                    }
                }
            });

            XC_MethodHook stateHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!cpCooldownQualified) return;
                    cpOwner = param.thisObject;
                    String name = param.method.getName();
                    if ("w".equals(name)) {
                        if (!param.hasThrowable() && isModemReleaseDesired(param.thisObject)) {
                            invalidateCpWitness();
                        }
                        return;
                    }
                    publishCpState(param.thisObject);
                }
            };
            for (String method : new String[]{"b", "c", "o", "u", "w"}) {
                XposedBridge.hookAllMethods(type, method, stateHook);
            }

            XC_MethodHook generationChanged = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!cpCooldownQualified) return;
                    try {
                        if (!"binderDied".equals(param.method.getName())) {
                            Object aggregateOwner = XposedHelpers.getObjectField(param.thisObject, "a");
                            param.setObjectExtra("exynos2200.cp.ready-before",
                                    XposedHelpers.getBooleanField(aggregateOwner, "p"));
                            Object set = XposedHelpers.getObjectField(aggregateOwner, "r");
                            param.setObjectExtra("exynos2200.cp.subscriptions-before",
                                    set instanceof Set<?> ? new HashSet<>((Set<?>) set) : null);
                        }
                    } catch (Throwable error) {
                        XposedBridge.log(error);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!cpCooldownQualified) return;
                    try {
                        if ("binderDied".equals(param.method.getName())) {
                            onTelephonyGenerationChanged(cpOwner);
                            return;
                        }
                        Object aggregateOwner = XposedHelpers.getObjectField(param.thisObject, "a");
                        boolean ready = XposedHelpers.getBooleanField(aggregateOwner, "p");
                        Object set = XposedHelpers.getObjectField(aggregateOwner, "r");
                        if (!Boolean.valueOf(ready).equals(param.getObjectExtra("exynos2200.cp.ready-before"))
                                || !Objects.equals(set, param.getObjectExtra("exynos2200.cp.subscriptions-before"))) {
                            onTelephonyGenerationChanged(cpOwner);
                        }
                    } catch (Throwable error) {
                        XposedBridge.log(error);
                    }
                }
            };
            XposedBridge.hookAllMethods(subscriptionEvents, "d", generationChanged);
            XposedBridge.hookAllMethods(subscriptionEvents, "e", generationChanged);
            XposedBridge.hookAllMethods(death, "binderDied", generationChanged);

            hookPowerBackOff(lpparam.classLoader, aggregate);
            cpCooldownQualified = true;
            persistentLog("Qualified lock-free CP zero-clear release installed"
                    + (powerBackOffQualified ? " (+ PowerBackOff)" : ""));
        } catch (Throwable error) {
            XposedBridge.log(error);
        }
    }

    private static void hookPowerBackOff(ClassLoader classLoader, Class<?> aggregate) {
        try {
            Class<?> powerBackOff = XposedHelpers.findClass("k5.v2", classLoader);
            for (String field : new String[]{"e", "f", "g"}) {
                if (powerBackOff.getDeclaredField(field).getType() != boolean.class) return;
            }
            if (powerBackOff.getDeclaredField("h").getType() != aggregate
                    || powerBackOff.getDeclaredMethod("b").getReturnType() != boolean.class
                    || powerBackOff.getDeclaredMethod("c").getReturnType() != boolean.class
                    || powerBackOff.getDeclaredMethod("j", int.class).getReturnType() != void.class) {
                return;
            }
            XposedBridge.hookAllMethods(powerBackOff, "j", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!cpCooldownQualified || !powerBackOffQualified || param.args == null
                            || param.args.length != 1 || !(param.args[0] instanceof Integer)) {
                        return;
                    }
                    powerBackOffOwner = param.thisObject;
                    if (!isModemReleaseDesired(param.thisObject)) return;
                    if ((Integer) param.args[0] != 1) return;
                    // Keep Samsung's saved request for a later restore, but never send enable (0x01).
                    XposedHelpers.setBooleanField(param.thisObject, "f", true);
                    boolean disabled = XposedHelpers.getBooleanField(param.thisObject, "g");
                    boolean active = XposedHelpers.getBooleanField(param.thisObject, "e");
                    if (!disabled && active) {
                        param.args[0] = -1;
                    } else {
                        param.setResult(null);
                    }
                }
            });
            powerBackOffQualified = true;
        } catch (Throwable error) {
            powerBackOffQualified = false;
            XposedBridge.log(error);
        }
    }

    private static void hookOwnerLifecycle(
            XC_LoadPackage.LoadPackageParam lpparam,
            Class<?> implClass,
            SdhmsCompatibility.Profile profile
    ) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.sec.android.sdhms.MainApplication",
                    lpparam.classLoader,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Context) {
                                ownerContext = (Context) param.thisObject;
                                if (ownerService == null) publishHookStatus("pending:owner-init", "pending:core");
                            }
                        }
                    });
            Class<?> serviceManager = XposedHelpers.findClass("android.os.ServiceManager", lpparam.classLoader);
            XposedBridge.hookAllMethods(serviceManager, "addService", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || param.args == null || param.args.length < 2
                            || !SdhmsHookContract.SDHMS_SERVICE.equals(param.args[0])) {
                        return;
                    }
                    if (ownerBinder == param.args[1] && ownerHandler != null) return;
                    RECONCILER.resetAll();
                    Object service = SdhmsCompatibility.thermalServiceFromBinder(param.args[1], implClass);
                    Object context = SdhmsCompatibility.firstContextFromObject(service);
                    if (context instanceof Context) ownerContext = (Context) context;
                    ownerService = service;
                    ownerBinder = param.args[1];
                    ownerProfile = profile;
                    ownerClassLoader = lpparam.classLoader;
                    ownerHandler = SdhmsCompatibility.ownerHandler(service, profile);
                    adoptRegisteredLimiters(service);
                    if (ownerHandler == null || ownerContext == null || profile == null) {
                        publishHookStatus("unavailable:profile", "unavailable:core");
                        return;
                    }
                    SdhmsHookConfig.observe(ownerContext.getContentResolver(), ignored -> requestReconcile());
                    requestReconcile();
                }
            });
            persistentLog("Hooked SDHMS owner lifecycle");
        } catch (Throwable t) {
            publishHookStatus("unavailable:lifecycle", "unavailable:core");
            persistentLog("SDHMS owner lifecycle hook failed");
            XposedBridge.log(t);
        }
    }

    private static void requestReconcile() {
        Handler handler = ownerHandler;
        if (handler == null) return;
        handler.removeCallbacks(RECONCILE);
        handler.post(RECONCILE);
    }

    private static void reconcileOnOwnerThread() {
        if (ownerContext == null || ownerProfile == null || ownerService == null) return;
        RECONCILER.reconcile();
    }

    private static final class OwnerReconcileHost implements SdhmsReconciler.Host {
        @Override
        public boolean isControllerReady() {
            return SdhmsCompatibility.controllerReady(ownerService, ownerBinder, ownerProfile);
        }

        @Override
        public SdhmsHookConfig.Snapshot readDesired() {
            Context context = ownerContext;
            return context == null ? null : SdhmsHookConfig.desired(context.getContentResolver());
        }

        @Override
        public boolean isCpCooldownQualified() {
            return cpCooldownQualified;
        }

        @Override
        public void setCoreReady(boolean ready) {
            SdhmsHookConfig.setCoreReady(ready);
        }

        @Override
        public void setModemReady(boolean ready) {
            SdhmsHookConfig.setModemReady(ready);
        }

        @Override
        public boolean syncBrightness(boolean enabled) {
            return syncHiddenBrightnessControl(ownerService, enabled, ownerClassLoader, ownerProfile);
        }

        @Override
        public boolean syncModemControl(boolean enabled) {
            return syncHiddenModemControl(ownerService, enabled, ownerClassLoader, ownerProfile);
        }

        @Override
        public int readLiveDelta() {
            return readDeltaSafe();
        }

        @Override
        public boolean applyStartupDelta(int delta) {
            Boolean applied = setCustomThermalDeltaDirect(ownerService, delta, ownerClassLoader, ownerProfile);
            if (Boolean.TRUE.equals(applied)) {
                persistentLog("Replayed SDHMS thermal delta on startup: " + delta);
                return true;
            }
            return false;
        }

        @Override
        public void resetDeltaToZero() {
            invokeNativeControllerDeltaZero();
        }

        @Override
        public void releaseCpuSiopCaps() {
            releaseObservedSiopCaps(false);
        }

        @Override
        public void releaseGpuSiopCaps() {
            releaseObservedSiopCaps(true);
        }

        @Override
        public void updateChargingObserver(boolean enabled) {
            SdhmsThermalHook.updateChargingObserver(enabled);
        }

        @Override
        public SdhmsReconciler.CpSyncOutcome synchronizeCpGeneration() {
            try {
                return SdhmsThermalHook.synchronizeCpGeneration();
            } catch (Throwable error) {
                XposedBridge.log(error);
                return SdhmsReconciler.CpSyncOutcome.FAILED_SYNC;
            }
        }

        @Override
        public void publishStatus(String coreState, String modemState) {
            publishHookStatus(coreState, modemState);
        }

        @Override
        public void scheduleRetry(long delayMs) {
            Handler handler = ownerHandler;
            if (handler != null) {
                handler.removeCallbacks(RECONCILE);
                handler.postDelayed(RECONCILE, delayMs);
            }
        }

        @Override
        public void cancelRetry() {
            Handler handler = ownerHandler;
            if (handler != null) {
                handler.removeCallbacks(RECONCILE);
            }
        }

        @Override
        public void onCoreError(Throwable error) {
            XposedBridge.log(error);
        }
    }

    private static void hookSdhmsService(
            XC_LoadPackage.LoadPackageParam lpparam,
            Class<?> implClass,
            SdhmsCompatibility.Profile profile
    ) {
        hookSdhmsMethod(implClass, "D", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                ContentResolver resolver = SdhmsCompatibility.resolverFromAnyContext(param.thisObject);
                if (resolver != null && SdhmsHookConfig.current(resolver).thermalEnabled
                        && SdhmsCompatibility.isCallingAppOrShell(
                                SdhmsCompatibility.firstContextFromObject(param.thisObject))) {
                    param.setResult(Boolean.TRUE);
                }
            }
        });
        hookSdhmsMethod(implClass, "w", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                ContentResolver resolver = SdhmsCompatibility.resolverFromAnyContext(param.thisObject);
                if (resolver != null && SdhmsHookConfig.current(resolver).thermalEnabled) {
                    param.setResult(2);
                }
            }
        });
        hookSdhmsMethod(implClass, "H", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                ContentResolver resolver = SdhmsCompatibility.resolverFromAnyContext(param.thisObject);
                SdhmsHookConfig.Snapshot config = SdhmsHookConfig.current(resolver);
                // 0 °C goes through Samsung's own path so its database and SKIN offset reset together.
                if (resolver == null || !config.thermalEnabled
                        || param.args == null || param.args.length != 1
                        || Integer.valueOf(0).equals(param.args[0])) {
                    return;
                }
                Boolean result = setCustomThermalDeltaDirect(
                        param.thisObject, param.args[0], lpparam.classLoader, profile);
                if (result != null) {
                    param.setResult(result);
                }
            }
        });
        hookSdhmsMethod(implClass, "I", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                ContentResolver resolver = SdhmsCompatibility.resolverFromAnyContext(param.thisObject);
                SdhmsHookConfig.Snapshot config = SdhmsHookConfig.current(resolver);
                if (resolver == null || !config.thermalEnabled
                        || param.args == null || param.args.length != 2
                        || Integer.valueOf(0).equals(param.args[1])
                        || !SdhmsHookContract.isAllowedCallerPackage(String.valueOf(param.args[0]))) {
                    return;
                }
                Boolean result = setCustomThermalDeltaDirect(
                        param.thisObject, param.args[1], lpparam.classLoader, profile);
                if (result != null) {
                    param.setResult(result);
                }
            }
        });
        hookSdhmsMethod(implClass, "G", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                ContentResolver resolver = SdhmsCompatibility.resolverFromAnyContext(param.thisObject);
                SdhmsHookConfig.Snapshot config = SdhmsHookConfig.current(resolver);
                if (resolver == null || !config.thermalEnabled
                        || param.args == null || param.args.length != 1
                        || Integer.valueOf(0).equals(param.args[0])) {
                    return;
                }
                Boolean result = callThermalGuardianControllerBoolean(
                        param.thisObject, profile.controllerClassName, profile.controllerSetFlagsMethod, param.args[0]);
                if (result != null) {
                    param.setResult(result);
                }
            }
        });
    }

    private static void hookSdhmsBinderService(
            XC_LoadPackage.LoadPackageParam lpparam,
            Class<?> implClass,
            SdhmsCompatibility.Profile profile
    ) {
        try {
            Class<?> binderClass = XposedHelpers.findClass(SDHMS_BINDER_SERVICE, lpparam.classLoader);
            XposedBridge.hookAllMethods(binderClass, "setThermalThrottlingDelta", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length != 1
                            || Integer.valueOf(0).equals(param.args[0])) {
                        return;
                    }
                    Object thermalService = SdhmsCompatibility.thermalServiceFromBinder(param.thisObject, implClass);
                    ContentResolver resolver = SdhmsCompatibility.resolverFromAnyContext(thermalService);
                    if (resolver == null) resolver = SdhmsCompatibility.resolverFromAnyContext(param.thisObject);
                    SdhmsHookConfig.Snapshot config = SdhmsHookConfig.current(resolver);
                    if (resolver == null || !config.thermalEnabled) return;
                    Boolean result = setCustomThermalDeltaDirect(
                            thermalService, param.args[0], lpparam.classLoader, profile);
                    if (result != null) param.setResult(result);
                }
            });
            XposedBridge.hookAllMethods(binderClass, "setThermalThrottlingDeltaWithPackageName", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length != 2
                            || Integer.valueOf(0).equals(param.args[1])
                            || !SdhmsHookContract.isAllowedCallerPackage(String.valueOf(param.args[0]))) {
                        return;
                    }
                    Object thermalService = SdhmsCompatibility.thermalServiceFromBinder(param.thisObject, implClass);
                    ContentResolver resolver = SdhmsCompatibility.resolverFromAnyContext(thermalService);
                    if (resolver == null) resolver = SdhmsCompatibility.resolverFromAnyContext(param.thisObject);
                    SdhmsHookConfig.Snapshot config = SdhmsHookConfig.current(resolver);
                    if (resolver == null || !config.thermalEnabled) return;
                    Boolean result = setCustomThermalDeltaDirect(
                            thermalService, param.args[1], lpparam.classLoader, profile);
                    if (result != null) param.setResult(result);
                }
            });
            persistentLog("Hooked SDHMS binder thermal delta entry");
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS binder hook failed");
            XposedBridge.log(t);
        }
    }

    private static void hookSdhmsThermalDeltaController(
            XC_LoadPackage.LoadPackageParam lpparam,
            SdhmsCompatibility.Profile profile
    ) {
        try {
            Class<?> controllerClass = XposedHelpers.findClass(profile.controllerClassName, lpparam.classLoader);
            XposedBridge.hookAllMethods(controllerClass, profile.controllerSetDeltaMethod, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length != 1 || !(param.args[0] instanceof Integer)) return;
                    if (Integer.valueOf(0).equals(param.args[0])) return;
                    Object context = SdhmsCompatibility.firstContextFromObject(param.thisObject);
                    ContentResolver resolver = SdhmsCompatibility.resolverFromContextObject(context);
                    if (resolver == null || !SdhmsHookConfig.current(resolver).thermalEnabled
                            || !SdhmsCompatibility.isCallingAppOrShell(context)) {
                        return;
                    }
                    Boolean result = setCustomThermalDeltaFromController(
                            param.thisObject, context, param.args[0], profile);
                    if (result != null) param.setResult(result);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS controller hook failed");
            XposedBridge.log(t);
        }
    }

    private static void hookSdhmsSiopCaps(
            XC_LoadPackage.LoadPackageParam lpparam,
            SdhmsCompatibility.Profile profile
    ) {
        hookSingleSiopCapClass(lpparam.classLoader, profile.cpuCapClassName, "SIOP_ARM_MAX", false);
        hookSingleSiopCapClass(lpparam.classLoader, profile.littleCpuCapClassName, "SIOP_LITTLE_ARM_MAX", false);
        hookSingleSiopCapClass(lpparam.classLoader, profile.gpuCapClassName, "SIOP_GPU_FREQ_MAX", true);
        hookChargingSiopClass(lpparam.classLoader, profile.chargingCapClassName);
    }

    private static int readRealBatteryTempTenthsC() {
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.FileReader(BATTERY_TEMP_SYSFS))) {
            String line = reader.readLine();
            if (line != null) {
                return Integer.parseInt(line.trim());
            }
        } catch (Throwable ignored) {
        }
        Context ctx = ownerContext;
        if (ctx != null) {
            try {
                android.content.Intent battery = ctx.registerReceiver(
                        null, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
                if (battery != null) {
                    int temp = battery.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Integer.MAX_VALUE);
                    if (temp != Integer.MAX_VALUE) {
                        return temp;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return Integer.MAX_VALUE;
    }

    private static void hookChargingSiopClass(ClassLoader classLoader, String className) {
        if (className == null || className.isEmpty()) return;
        Class<?> capClass = XposedHelpers.findClassIfExists(className, classLoader);
        if (capClass == null) {
            persistentLog("Charging SIOP hook skipped (class missing): " + className);
            return;
        }
        hookChargingSiopClass(capClass);
    }

    private static void hookChargingSiopClass(Class<?> capClass) {
        String className = capClass.getName();
        try {
            if (!SdhmsCompatibility.matchesChargingSiopContract(capClass)) {
                persistentLog("Charging SIOP hook skipped (contract mismatch): " + className);
                return;
            }
            if (!markLimiterClassHooked(capClass)) return;
            Method method = capClass.getDeclaredMethod("k", int.class, boolean.class);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    int level = (Integer) param.args[0];
                    synchronized (CAP_OWNERS_LOCK) {
                        chargingRequests.put(param.thisObject, new ChargingRequest(method, level, (Boolean) param.args[1]));
                    }
                    Context context = ownerContext;
                    if (context == null || level < 0 || level >= 100) return;
                    SdhmsHookConfig.Snapshot desired = SdhmsHookConfig.current(context.getContentResolver());
                    if (desired.thermalEnabled && desired.chargingLimitDisabled && chargingTemperatureInRange()) {
                        param.args[0] = 100;
                    }
                }
            });
            persistentLog("Hooked SDHMS Charging SIOP controller: " + className);
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS Charging SIOP hook failed: " + className);
            XposedBridge.log(t);
        }
    }

    // Same limit as the module's charging guard, so both release together.
    private static int chargingMaxTenthsC() {
        int c = SdhmsHookContract.CHARGING_MAX_C_DEFAULT;
        Context ctx = ownerContext;
        if (ctx != null) {
            try {
                c = Settings.Global.getInt(ctx.getContentResolver(),
                        SdhmsHookContract.KEY_CHARGING_MAX_C, c);
            } catch (Throwable ignored) {
            }
        }
        if (c < SdhmsHookContract.CHARGING_MAX_C_MIN || c > SdhmsHookContract.CHARGING_MAX_C_MAX) {
            c = SdhmsHookContract.CHARGING_MAX_C_DEFAULT;
        }
        return c * 10;
    }

    private static boolean chargingTemperatureInRange() {
        int temp = readRealBatteryTempTenthsC();
        return temp > 0 && temp <= chargingMaxTenthsC();
    }

    private static void updateChargingObserver(boolean enabled) {
        if (enabled && chargingTemperatureReceiver == null) {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (!Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction()) || chargingTemperatureReceiver != this) return;
                    boolean inRange = chargingTemperatureInRange();
                    if (!Objects.equals(inRange, lastChargingTempInRange)) {
                        lastChargingTempInRange = inRange;
                        reapplyChargingSiopLevel(inRange);
                    }
                }
            };
            ownerContext.registerReceiver(receiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED), null, ownerHandler);
            chargingTemperatureReceiver = receiver;
        } else if (!enabled && chargingTemperatureReceiver != null) {
            ownerContext.unregisterReceiver(chargingTemperatureReceiver);
            chargingTemperatureReceiver = null;
        }
        lastChargingTempInRange = enabled && chargingTemperatureInRange();
        reapplyChargingSiopLevel(lastChargingTempInRange);
    }

    private static void reapplyChargingSiopLevel(boolean release) {
        List<Object> owners;
        synchronized (CAP_OWNERS_LOCK) {
            owners = new ArrayList<>(chargingRequests.keySet());
        }
        for (Object owner : owners) {
            if (owner == null) continue;
            synchronized (owner) {
                ChargingRequest request;
                synchronized (CAP_OWNERS_LOCK) {
                    request = chargingRequests.get(owner);
                }
                if (request == null) continue;
                try {
                    int level = release && request.level >= 0 && request.level < 100 ? 100 : request.level;
                    XposedBridge.invokeOriginalMethod(request.method, owner, new Object[]{level, request.override});
                } catch (Throwable error) {
                    XposedBridge.log(error);
                }
            }
        }
    }

    private static void hookSingleSiopCapClass(
            ClassLoader classLoader,
            String className,
            String label,
            boolean isGpu
    ) {
        if (className == null || className.isEmpty()) return;
        Class<?> capClass = XposedHelpers.findClassIfExists(className, classLoader);
        if (capClass == null) {
            persistentLog("SIOP cap hook skipped (class missing): " + label + " (" + className + ")");
            return;
        }
        hookSingleSiopCapClass(capClass, label, isGpu);
    }

    private static void hookSingleSiopCapClass(Class<?> capClass, String label, boolean isGpu) {
        String className = capClass.getName();
        try {
            if (!SdhmsCompatibility.matchesSiopCapContract(capClass)) {
                persistentLog("SIOP cap hook skipped (contract mismatch): " + label + " (" + className + ")");
                return;
            }
            if (!markLimiterClassHooked(capClass)) return;
            XposedBridge.hookAllMethods(capClass, "k", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.thisObject != null) {
                        synchronized (CAP_OWNERS_LOCK) {
                            (isGpu ? GPU_CAP_OWNERS : CPU_CAP_OWNERS).add(param.thisObject);
                        }
                    }
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Integer)) {
                        return;
                    }
                    int freq = (Integer) param.args[0];
                    if (freq <= 0) return;
                    ContentResolver resolver = SdhmsCompatibility.resolverFromAnyContext(param.thisObject);
                    if (resolver == null && ownerContext != null) {
                        resolver = ownerContext.getContentResolver();
                    }
                    SdhmsHookConfig.Snapshot config = SdhmsHookConfig.current(resolver);
                    if (config.thermalEnabled && (isGpu ? config.gpuCapRelease : config.cpuCapRelease)) {
                        param.args[0] = -1;
                    }
                }
            });
            persistentLog("Hooked SDHMS SIOP cap controller: " + label + " (" + className + ")");
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS SIOP cap hook failed: " + label);
            XposedBridge.log(t);
        }
    }

    private static void releaseObservedSiopCaps(boolean isGpu) {
        List<Object> snapshot;
        synchronized (CAP_OWNERS_LOCK) {
            snapshot = new ArrayList<>(isGpu ? GPU_CAP_OWNERS : CPU_CAP_OWNERS);
        }
        for (Object owner : snapshot) {
            if (owner == null) continue;
            try {
                Method target = null;
                for (Method method : owner.getClass().getDeclaredMethods()) {
                    if (!"k".equals(method.getName()) || method.getReturnType() != void.class) continue;
                    Class<?>[] params = method.getParameterTypes();
                    if (params.length == 2 && params[0] == int.class && params[1] == boolean.class) {
                        target = method;
                        break;
                    }
                    if (params.length == 1 && params[0] == int.class && target == null) {
                        target = method;
                    }
                }
                if (target != null) {
                    target.setAccessible(true);
                    if (target.getParameterTypes().length == 2) {
                        target.invoke(owner, -1, false);
                    } else {
                        target.invoke(owner, -1);
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        }
    }

    private static void hookSsrmMultiWindowLimit(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> managerClass = XposedHelpers.findClass(SEM_MULTIWINDOW_MANAGER, lpparam.classLoader);
            XposedBridge.hookAllMethods(managerClass, "setMultiWindowEnabled", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 2
                            || !SSRM_REQUESTER.equals(String.valueOf(param.args[0]))
                            || !Boolean.FALSE.equals(param.args[1])) {
                        return;
                    }
                    ContentResolver resolver = SdhmsCompatibility.resolverFromAnyContext(param.thisObject);
                    SdhmsHookConfig.Snapshot config = SdhmsHookConfig.current(resolver);
                    if (config.thermalEnabled && config.ssrmMultiWindowLimitDisabled) {
                        param.args[1] = true;
                    }
                }
            });
            persistentLog("Hooked SDHMS SSRM multi-window limit");
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS SSRM multi-window hook failed");
            XposedBridge.log(t);
        }
    }

    private static void hookSdhmsMethod(Class<?> implClass, String methodName, XC_MethodHook callback) {
        try {
            XposedBridge.hookAllMethods(implClass, methodName, callback);
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS service method hook failed: " + methodName);
            XposedBridge.log(t);
        }
    }

    private static Boolean callThermalGuardianControllerBoolean(
            Object service,
            String controllerClassName,
            String methodName,
            Object arg
    ) {
        Object controller = SdhmsCompatibility.fieldValueByType(service, controllerClassName);
        if (controller == null) return null;
        try {
            Object result = XposedHelpers.callMethod(controller, methodName, arg);
            return result instanceof Boolean ? (Boolean) result : null;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return null;
        }
    }

    private static Boolean setCustomThermalDeltaDirect(
            Object service,
            Object arg,
            ClassLoader classLoader,
            SdhmsCompatibility.Profile profile
    ) {
        if (!(arg instanceof Integer)) return null;
        int delta = SdhmsHookContract.clampDelta((Integer) arg);
        Object context = SdhmsCompatibility.firstContextFromObject(service);
        if (context == null) {
            context = SdhmsCompatibility.invokeStaticNoArg(
                    "android.app.ActivityThread", "currentApplication", classLoader);
        }
        try {
            Class<?> temperatureClass = XposedHelpers.findClass(
                    "com.sec.android.sdhms.thermal.siop.Temperature", classLoader);
            Object skin = temperatureClass.getMethod("valueOf", String.class).invoke(null, "SKIN");
            Method shift = findTemperatureShiftMethod(skin.getClass(), profile);
            if (shift == null) return null;
            shift.invoke(skin, Math.multiplyExact(delta, -10));
            if (context instanceof Context) {
                sendThermalDeltaChanged((Context) context, delta);
            }
            return Boolean.TRUE;
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": direct thermal delta failed");
            XposedBridge.log(t);
            return null;
        }
    }

    private static Method findTemperatureShiftMethod(
            Class<?> temperatureClass,
            SdhmsCompatibility.Profile profile
    ) {
        String preferred = profile == null ? null : profile.temperatureShiftMethod;
        String[] candidates = preferred == null ? new String[]{"p", "o"} : new String[]{preferred, "p", "o"};
        for (String name : candidates) {
            try {
                Method method = temperatureClass.getDeclaredMethod(name, int.class);
                method.setAccessible(true);
                return method;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Boolean setCustomThermalDeltaFromController(
            Object controller,
            Object context,
            Object arg,
            SdhmsCompatibility.Profile profile
    ) {
        if (!(arg instanceof Integer) || controller == null || !(context instanceof Context)) return null;
        int delta = SdhmsHookContract.clampDelta((Integer) arg);
        try {
            int current = (Integer) XposedHelpers.callMethod(controller, profile.controllerGetDeltaMethod);
            Method shift = controller.getClass().getDeclaredMethod(profile.controllerShiftDeltaMethod, int.class);
            shift.setAccessible(true);
            shift.invoke(controller, current * -1);
            shift.invoke(controller, delta);
            sendThermalDeltaChanged((Context) context, delta);
            return Boolean.TRUE;
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": controller thermal delta failed");
            XposedBridge.log(t);
            return null;
        }
    }

    @SuppressLint("WrongConstant")
    private static void sendThermalDeltaChanged(Context context, int delta) {
        Intent intent = new Intent("com.sec.android.sdhms.action.THERMAL_THROTTLING_DELTA_CHANGED");
        intent.addFlags(16777216);
        intent.putExtra("time", System.currentTimeMillis());
        intent.putExtra("delta", delta);
        context.sendBroadcast(intent);
    }

    private static void invokeNativeControllerDeltaZero() {
        try {
            Object controller = SdhmsCompatibility.fieldValueByType(ownerService, ownerProfile.controllerClassName);
            if (controller == null) return;
            Method method = controller.getClass().getDeclaredMethod(ownerProfile.controllerSetDeltaMethod, int.class);
            method.setAccessible(true);
            XposedBridge.invokeOriginalMethod(method, controller, new Object[]{0});
        } catch (Throwable ignored) {
            setCustomThermalDeltaDirect(ownerService, 0, ownerClassLoader, ownerProfile);
        }
    }

    private static int readDeltaSafe() {
        try {
            Object controller = SdhmsCompatibility.fieldValueByType(ownerService, ownerProfile.controllerClassName);
            if (controller == null) return 0;
            Object value = XposedHelpers.callMethod(controller, ownerProfile.controllerGetDeltaMethod);
            return value instanceof Integer ? (Integer) value : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean syncHiddenBrightnessControl(
            Object service,
            boolean brightness,
            ClassLoader classLoader,
            SdhmsCompatibility.Profile profile
    ) {
        if (service == null) return false;
        try {
            Object manager = hiddenManager(service, classLoader, profile);
            if (manager == null) return false;
            if (!writeHiddenIfChanged(manager, "h", "k", brightness)) return false;
            return Boolean.valueOf(brightness).equals(XposedHelpers.callMethod(manager, "h"));
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS hidden brightness sync failed");
            XposedBridge.log(t);
            return false;
        }
    }

    private static boolean syncHiddenModemControl(
            Object service,
            boolean modem,
            ClassLoader classLoader,
            SdhmsCompatibility.Profile profile
    ) {
        if (service == null) return false;
        try {
            Object manager = hiddenManager(service, classLoader, profile);
            if (manager == null) return false;
            if (!modem) {
                CP_SEND.invalidate();
                cpConsecutiveFailures = 0;
                cpSyncPublished = false;
            }
            if (!writeHiddenIfChanged(manager, "i", "l", modem)) return false;
            Object cp = cpController(manager);
            if (cp != null) cpOwner = cp;
            syncPowerBackOffControl(cp, modem);
            if (cp != null && cpCooldownQualified) {
                if (!modem) {
                    // Arm the resend directly; reconciling here would invalidate itself.
                    XposedHelpers.setBooleanField(cp, "n", true);
                    XposedHelpers.callMethod(cp, "s");
                }
                publishCpState(cp);
            }
            return Boolean.valueOf(modem).equals(XposedHelpers.callMethod(manager, "i"));
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS hidden modem sync failed");
            XposedBridge.log(t);
            return false;
        }
    }

    private static void syncPowerBackOffControl(Object cp, boolean modem) {
        if (!powerBackOffQualified) return;
        try {
            Object pb = powerBackOffOwner;
            if (pb == null && cp != null) {
                Object aggregate = XposedHelpers.getObjectField(cp, "q");
                if (aggregate != null) {
                    Object found = XposedHelpers.callMethod(aggregate, "b0", "PowerBackOff");
                    if (found != null && "k5.v2".equals(found.getClass().getName())) {
                        pb = found;
                        powerBackOffOwner = found;
                    }
                }
            }
            if (pb != null) {
                XposedHelpers.callMethod(pb, modem ? "b" : "c");
            }
        } catch (Throwable error) {
            XposedBridge.log(error);
        }
    }

    private static boolean writeHiddenIfChanged(Object manager, String getter, String setter, boolean desired) {
        Object current = XposedHelpers.callMethod(manager, getter);
        if (!(current instanceof Boolean)) return false;
        if ((Boolean) current != desired) XposedHelpers.callMethod(manager, setter, desired);
        return true;
    }

    private static Object hiddenManager(
            Object service,
            ClassLoader classLoader,
            SdhmsCompatibility.Profile profile
    ) throws Exception {
        Object context = SdhmsCompatibility.firstContextFromObject(service);
        if (!(context instanceof Context) || profile == null) return null;
        Class<?> type = hiddenManagerClass(classLoader, profile);
        if (type == null) return null;
        Method get = type.getDeclaredMethod("g", Context.class);
        get.setAccessible(true);
        return get.invoke(null, context);
    }

    private static Class<?> hiddenManagerClass(ClassLoader classLoader, SdhmsCompatibility.Profile profile) {
        if (hiddenManagerResolved) return hiddenManagerClass;
        synchronized (HIDDEN_MANAGER_LOCK) {
            if (!hiddenManagerResolved) {
                Class<?> resolved = SdhmsCompatibility.resolveHiddenManager(classLoader, profile, limiterRegistry);
                hiddenManagerClass = resolved;
                hiddenManagerResolved = true;
                persistentLog(resolved == null
                        ? "SDHMS hidden limiter manager unavailable (brightness/modem switches skipped)"
                        : "Resolved SDHMS hidden limiter manager: " + resolved.getName());
            }
            return hiddenManagerClass;
        }
    }

    private static Object cpController(Object manager) {
        Object limiters = SdhmsCompatibility.fieldValueByType(manager, List.class.getName());
        if (limiters instanceof List<?>) {
            for (Object candidate : (List<?>) limiters) {
                if (candidate != null && "k5.r1".equals(candidate.getClass().getName())) return candidate;
            }
        }
        return null;
    }

    private static boolean isModemReleaseDesired(Object target) {
        Context context = ownerContext;
        ContentResolver resolver = context != null ? context.getContentResolver() : null;
        if (resolver == null && target != null) {
            Object aggregate = SdhmsCompatibility.findFieldValue(target, "q");
            if (aggregate == null || !"k5.o3".equals(aggregate.getClass().getName())) {
                aggregate = SdhmsCompatibility.findFieldValue(target, "h");
            }
            if (aggregate != null && "k5.o3".equals(aggregate.getClass().getName())) {
                Object aggContext = SdhmsCompatibility.findFieldValue(aggregate, "E");
                if (aggContext instanceof Context) {
                    resolver = ((Context) aggContext).getContentResolver();
                }
            }
        }
        if (resolver == null) {
            resolver = SdhmsCompatibility.resolverFromAnyContext(target);
        }
        if (resolver == null) return false;
        SdhmsHookConfig.Snapshot desired = SdhmsHookConfig.desired(resolver);
        return desired != null && desired.thermalEnabled && desired.cpThermalMitigationDisabled;
    }

    private static SdhmsReconciler.CpSyncOutcome synchronizeCpGeneration() throws Exception {
        if (!SdhmsHookContract.ENABLE_CP_FORCE_SEND_REPAIR || !cpCooldownQualified) {
            return SdhmsReconciler.CpSyncOutcome.READY;
        }
        if (Looper.myLooper() != ownerHandler.getLooper()) {
            throw new IllegalStateException("wrong-owner-thread");
        }
        Object manager = hiddenManager(ownerService, ownerClassLoader, ownerProfile);
        Object owner = cpController(manager);
        if (owner == null) return SdhmsReconciler.CpSyncOutcome.FAILED_SYNC;
        cpOwner = owner;
        if (!isModemReleaseDesired(owner)) {
            publishCpState(owner);
            return SdhmsReconciler.CpSyncOutcome.READY;
        }
        return ensureCpZeroCleared(owner);
    }

    private static SdhmsReconciler.CpSyncOutcome ensureCpZeroCleared(Object owner) throws Exception {
        if (owner == null) return SdhmsReconciler.CpSyncOutcome.FAILED_SYNC;
        Object aggregate = XposedHelpers.getObjectField(owner, "q");
        Set<?> subscribers = cpSubscriptions(owner);
        if (!XposedHelpers.getBooleanField(aggregate, "p") || !validSubscribers(subscribers)) {
            return SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
        }
        IBinder previous = cpBinder(owner);
        int currentSent = XposedHelpers.getShortField(owner, "j") & 0xffff;
        boolean currentEnabled = XposedHelpers.getBooleanField(owner, "i");
        boolean forceArmed = XposedHelpers.getBooleanField(owner, "n");
        boolean genReady = CP_SEND.generationReady(cpGeneration(), owner, previous,
                previous != null && previous.isBinderAlive(), subscribers,
                true, forceArmed, currentSent, currentEnabled);
        if (!SdhmsCompatibility.shouldSendCpZeroClear(true, genReady, currentSent, currentEnabled, forceArmed)) {
            if (!cpSyncPublished) publishCpSync(owner, subscribers.size());
            cpConsecutiveFailures = 0;
            return SdhmsReconciler.CpSyncOutcome.READY;
        }
        if (!CP_CLEAR_IN_FLIGHT.compareAndSet(false, true)) {
            return SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
        }
        try {
            if (!isModemReleaseDesired(owner)) {
                return SdhmsReconciler.CpSyncOutcome.READY;
            }
            subscribers = cpSubscriptions(owner);
            if (!XposedHelpers.getBooleanField(aggregate, "p") || !validSubscribers(subscribers)) {
                return SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
            }
            previous = cpBinder(owner);
            currentSent = XposedHelpers.getShortField(owner, "j") & 0xffff;
            currentEnabled = XposedHelpers.getBooleanField(owner, "i");
            forceArmed = XposedHelpers.getBooleanField(owner, "n");
            genReady = CP_SEND.generationReady(cpGeneration(), owner, previous,
                    previous != null && previous.isBinderAlive(), subscribers,
                    true, forceArmed, currentSent, currentEnabled);
            if (!SdhmsCompatibility.shouldSendCpZeroClear(true, genReady, currentSent, currentEnabled, forceArmed)) {
                if (!cpSyncPublished) publishCpSync(owner, subscribers.size());
                cpConsecutiveFailures = 0;
                return SdhmsReconciler.CpSyncOutcome.READY;
            }

            Object telephony = ensureLiveSemTelephony(owner);
            IBinder binder = binderOf(telephony);
            if (telephony == null || binder == null || !binder.isBinderAlive()) {
                return SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
            }
            String pinnedBoot = kernelBoot();
            String generation = cpGeneration();
            SdhmsCompatibility.CpSendWitness.Attempt before = CP_SEND.beginZeroClear(
                    generation, owner, binder, binder.isBinderAlive(), subscribers,
                    XposedHelpers.getBooleanField(aggregate, "p"));
            if (before == null) {
                return SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
            }

            // Lock-free: this crosses Binder once per active subscription.
            byte[] payload = SdhmsCompatibility.buildCpZeroClearPayload();
            try {
                for (Object id : subscribers) {
                    XposedHelpers.callMethod(telephony, "invokeOemRilRequestRawForSubscriber",
                            ((Integer) id).intValue(), payload.clone(), new byte[0]);
                }
            } catch (Throwable error) {
                XposedHelpers.setObjectField(owner, "d", null);
                CP_SEND.invalidate();
                cpSyncPublished = false;
                int failures = ++cpConsecutiveFailures;
                persistentLog("CP zero-clear RIL send failed (attempt " + failures + "): " + error.getMessage());
                XposedBridge.log(error);
                return failures >= MAX_CP_CONSECUTIVE_FAILURES
                        ? SdhmsReconciler.CpSyncOutcome.FAILED_SYNC
                        : SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
            }

            if (!isModemReleaseDesired(owner)) {
                CP_SEND.invalidate();
                cpSyncPublished = false;
                XposedHelpers.setBooleanField(owner, "n", true);
                XposedHelpers.callMethod(owner, "s");
                return SdhmsReconciler.CpSyncOutcome.READY;
            }

            XposedHelpers.setBooleanField(owner, "i", false);
            XposedHelpers.setShortField(owner, "j", (short) 0);
            XposedHelpers.setBooleanField(owner, "n", false);
            logSsrmCpZeroClear(owner);

            Set<?> afterSubs = cpSubscriptions(owner);
            IBinder afterBinder = cpBinder(owner);
            boolean accepted = pinnedBoot.equals(kernelBoot()) && CP_SEND.acknowledgeZeroClear(
                    before, cpGeneration(), owner, afterBinder,
                    afterBinder != null && afterBinder.isBinderAlive(), afterSubs,
                    true, XposedHelpers.getBooleanField(aggregate, "p"),
                    XposedHelpers.getBooleanField(owner, "n"),
                    XposedHelpers.getShortField(owner, "j") & 0xffff,
                    XposedHelpers.getBooleanField(owner, "i"));
            if (!accepted) {
                cpSyncPublished = false;
                return SdhmsReconciler.CpSyncOutcome.PENDING_TELEPHONY;
            }
            cpConsecutiveFailures = 0;
            publishCpSync(owner, afterSubs.size());
            publishCpState(owner);
            persistentLog("CP zero-clear confirmed for " + afterSubs.size()
                    + " sub(s) (raw k=0x" + Integer.toHexString(XposedHelpers.getShortField(owner, "k") & 0xffff) + ")");
            return SdhmsReconciler.CpSyncOutcome.READY;
        } finally {
            CP_CLEAR_IN_FLIGHT.set(false);
        }
    }

    private static Object ensureLiveSemTelephony(Object owner) throws Exception {
        Object telephony = XposedHelpers.getObjectField(owner, "d");
        IBinder existing = binderOf(telephony);
        if (telephony != null && existing != null && existing.isBinderAlive()) {
            return telephony;
        }
        ClassLoader loader = ownerClassLoader != null ? ownerClassLoader : owner.getClass().getClassLoader();
        Class<?> serviceManager = XposedHelpers.findClass("android.os.ServiceManager", loader);
        Object available = XposedHelpers.callStaticMethod(serviceManager, "checkService", "isemtelephony");
        if (!(available instanceof IBinder) || !((IBinder) available).isBinderAlive()) {
            return null;
        }
        Method getter = owner.getClass().getDeclaredMethod("r");
        getter.setAccessible(true);
        Object acquired = getter.invoke(owner);
        IBinder acquiredBinder = binderOf(acquired);
        if (acquired == null || acquiredBinder == null || !acquiredBinder.isBinderAlive()) {
            return null;
        }
        XposedHelpers.setObjectField(owner, "d", acquired);
        return acquired;
    }

    private static void logSsrmCpZeroClear(Object owner) {
        try {
            Class<?> ssrmLog = XposedHelpers.findClass("e5.g", owner.getClass().getClassLoader());
            XposedHelpers.callStaticMethod(ssrmLog, "k", "CP Low Mode : false (r:0x0)");
        } catch (Throwable ignored) {
        }
        try {
            Object aggregate = XposedHelpers.getObjectField(owner, "q");
            Object handler = XposedHelpers.getObjectField(aggregate, "c");
            Object history = XposedHelpers.getObjectField(aggregate, "x");
            if (handler instanceof Handler && history != null) {
                ((Handler) handler).post(() -> {
                    try {
                        XposedHelpers.callMethod(history, "i", 3, -1);
                    } catch (Throwable ignored) {
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean validSubscribers(Set<?> subscribers) {
        if (subscribers == null || subscribers.isEmpty()) return false;
        for (Object id : subscribers) {
            if (!(id instanceof Integer) || (Integer) id < 0) return false;
        }
        return true;
    }

    private static IBinder binderOf(Object iface) {
        if (iface == null) return null;
        try {
            Object binder = XposedHelpers.callMethod(iface, "asBinder");
            return binder instanceof IBinder ? (IBinder) binder : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int cpDesiredMask(Object owner, int level) {
        int own = ((Number) XposedHelpers.callMethod(owner, "q", level)).intValue() & 0xffff;
        return own | (XposedHelpers.getShortField(owner, "k") & 0xffff);
    }

    private static boolean cpDesiredEnabled(Object owner, int desired) {
        Class<?> otherLimiters = XposedHelpers.findClass("k5.t4", owner.getClass().getClassLoader());
        boolean suppressed = Boolean.TRUE.equals(XposedHelpers.callStaticMethod(otherLimiters, "i"));
        return desired != 0 && !suppressed;
    }

    private static IBinder cpBinder(Object owner) {
        return binderOf(XposedHelpers.getObjectField(owner, "d"));
    }

    private static Set<?> cpSubscriptions(Object owner) {
        Object aggregate = XposedHelpers.getObjectField(owner, "q");
        Object subscribers = XposedHelpers.getObjectField(aggregate, "r");
        return subscribers instanceof Set<?> ? new HashSet<>((Set<?>) subscribers) : null;
    }

    private static String cpGeneration() throws Exception {
        return kernelBoot() + ":" + Process.myPid() + ":" + processStartTicks();
    }

    private static boolean cpCoherent(Object owner) throws Exception {
        int sent = XposedHelpers.getShortField(owner, "j") & 0xffff;
        boolean enabled = XposedHelpers.getBooleanField(owner, "i");
        boolean forceArmed = XposedHelpers.getBooleanField(owner, "n");
        boolean ready = XposedHelpers.getBooleanField(XposedHelpers.getObjectField(owner, "q"), "p");
        boolean released = isModemReleaseDesired(owner);
        if (released) {
            IBinder binder = cpBinder(owner);
            Set<?> subscribers = cpSubscriptions(owner);
            return cpSyncPublished && binder != null && binder.isBinderAlive()
                    && CP_SEND.matches(cpGeneration(), owner, binder, subscribers, 0, false)
                    && !forceArmed && ready && sent == 0 && !enabled;
        }
        int rawDesired = cpDesiredMask(owner, XposedHelpers.getIntField(owner, "f"));
        return !forceArmed && ready && rawDesired == sent && enabled == cpDesiredEnabled(owner, rawDesired);
    }

    private static void onTelephonyGenerationChanged(Object owner) {
        if (isModemReleaseDesired(owner)) {
            invalidateCpWitness();
        } else {
            CP_SEND.invalidate();
            cpConsecutiveFailures = 0;
            cpSyncPublished = false;
            if (owner != null) publishCpState(owner);
        }
    }

    private static void invalidateCpWitness() {
        CP_SEND.invalidate();
        cpConsecutiveFailures = 0;
        cpSyncPublished = false;
        RECONCILER.invalidateModem();
        if (cpOwner != null) publishCpState(cpOwner);
        requestReconcile();
    }

    private static void publishCpSync(Object owner, int subscriptions) throws Exception {
        cpSyncPublished = false;
        String generation = cpGeneration();
        IBinder binder = cpBinder(owner);
        Set<?> currentSubscribers = cpSubscriptions(owner);
        int sent = XposedHelpers.getShortField(owner, "j") & 0xffff;
        boolean enabled = XposedHelpers.getBooleanField(owner, "i");
        if (binder == null || !binder.isBinderAlive() || currentSubscribers == null
                || currentSubscribers.size() != subscriptions
                || !CP_SEND.matches(generation, owner, binder, currentSubscribers, sent, enabled)) {
            throw new IllegalStateException("cp-witness-payload-changed");
        }
        String value = generation + ":" + sent + ":" + (enabled ? "1" : "0") + ":" + subscriptions;
        if (!value.equals(Settings.Global.getString(ownerContext.getContentResolver(), SdhmsHookContract.KEY_CP_SYNC))) {
            writeChecked(SdhmsHookContract.KEY_CP_SYNC, value);
        }
        cpSyncPublished = true;
    }

    private static void publishCpState(Object owner) {
        if (ownerContext == null) return;
        try {
            String value = kernelBoot() + ":" + Process.myPid() + ":" + processStartTicks()
                    + ":" + (XposedHelpers.getShortField(owner, "k") & 0xffff)
                    + ":" + cpDesiredMask(owner, XposedHelpers.getIntField(owner, "f"))
                    + ":" + (XposedHelpers.getShortField(owner, "j") & 0xffff)
                    + ":" + (XposedHelpers.getBooleanField(owner, "h") ? "1" : "0")
                    + ":" + (XposedHelpers.getBooleanField(owner, "i") ? "1" : "0")
                    + ":" + (cpCoherent(owner) ? "1" : "0");
            if (!value.equals(Settings.Global.getString(ownerContext.getContentResolver(), SdhmsHookContract.KEY_CP_STATE))) {
                writeChecked(SdhmsHookContract.KEY_CP_STATE, value);
            }
        } catch (Throwable error) {
            XposedBridge.log(error);
        }
    }

    private static void publishHookStatus(String coreState, String modemState) {
        Context context = ownerContext;
        if (context == null) return;
        try {
            String profile = ownerProfile == null ? "unknown" : ownerProfile.label;
            String modem = modemState == null || modemState.isEmpty() ? "pending:core" : modemState;
            String value = kernelBoot() + "|" + Process.myPid() + "|" + profile
                    + "|" + (cpCooldownQualified ? "1" : "0") + "|" + coreState
                    + "|" + modem + "|" + processStartTicks();
            if (!value.equals(Settings.Global.getString(context.getContentResolver(), SdhmsHookContract.KEY_HOOK_STATUS))) {
                writeChecked(SdhmsHookContract.KEY_HOOK_STATUS, value);
            }
        } catch (Throwable error) {
            XposedBridge.log(error);
        }
    }

    private static void writeChecked(String key, String value) {
        ContentResolver resolver = ownerContext.getContentResolver();
        if (!Settings.Global.putString(resolver, key, value)
                || !value.equals(Settings.Global.getString(resolver, key))) {
            throw new IllegalStateException("settings-write-failed:" + key);
        }
    }

    private static String sha256(String path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(path)) {
            byte[] buffer = new byte[32768];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        StringBuilder result = new StringBuilder();
        for (byte value : digest.digest()) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return result.toString();
    }

    private static long processStartTicks() throws Exception {
        String stat = new String(Files.readAllBytes(Paths.get("/proc/self/stat")), StandardCharsets.US_ASCII);
        String[] fields = stat.substring(stat.lastIndexOf(')') + 2).trim().split("\\s+");
        return Long.parseLong(fields[19]);
    }

    private static String kernelBoot() throws Exception {
        String boot = new String(Files.readAllBytes(Paths.get("/proc/sys/kernel/random/boot_id")),
                StandardCharsets.US_ASCII).trim();
        if (!boot.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalStateException("kernel-boot-unavailable");
        }
        return boot;
    }

    private static void persistentLog(String message) {
        XposedBridge.log(SdhmsHookContract.TAG + ": " + message);
    }
}
