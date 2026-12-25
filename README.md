# Exynos 2200 Tweaks

A root app for CPU, GPU, Samsung HyPer, refresh rate and thermal controls on Samsung Galaxy phones with the Exynos 2200. Some controls also work on the Galaxy S23 Ultra and other hardware, depending on what the kernel reports.

This is an independent project, not a Samsung tool. It comes without warranty.

## Install

1. Install the APK and grant root.
2. Optional: install the companion module from **Settings → Companion KSU Module**. It is bundled in the APK and works with KernelSU, KSU Next, APatch and Magisk. Priority lanes, the refresh rate lock and **Apply on boot** need it.
3. Optional: enable the app in LSPosed for Samsung Device Health Manager (`com.sec.android.sdhms`) to use the Device Health controls.

## Safety

Thermal bypass turns off heat protection. It is off by default, asks first and does not come back after a full reboot. The **Maximum** preset uses it. Keep the watchdog and its temperature limits on.

To undo changes, use **Settings → Restore Stock Defaults**, or turn off **Apply on boot** and reboot.

## Build

Requires JDK 17 and Android SDK 37. The Android NDK is only needed to rebuild the native helper.

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

To sign with your own key, create `keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Without it, the build uses the debug key.

## License

[MIT](LICENSE). See also the [third-party notices](THIRD_PARTY_NOTICES.md).
