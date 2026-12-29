-keepattributes SourceFile,LineNumberTable

# The worker classes are also compiled into exynos2200-perf-worker.jar.
-keep class com.mekki.exynos2200.worker.** { *; }

# Standalone app_process helper invoked as uid=1000 for Samsung GOS IPC.
-keep class com.mekki.exynos2200.gos.GosIpcHelper { *; }
-keep class com.mekki.exynos2200.gos.GosIpcHelper$* { *; }

# AndroidViewModel falls back to this constructor through reflection.
-keepclassmembers class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}

# LSPosed entry point, loaded by name.
-keep class com.mekki.exynos2200.xposed.SdhmsEntry {
    <init>();
    public void handleLoadPackage(de.robv.android.xposed.callbacks.XC_LoadPackage$LoadPackageParam);
}
-dontwarn de.robv.android.xposed.**
