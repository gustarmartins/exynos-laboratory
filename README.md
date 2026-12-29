# Exynos 2200 Tweaks

A root app for CPU, GPU, Samsung HyPer, refresh rate and thermal controls on Samsung Galaxy phones with the Exynos 2200.

This is an independent project and shall also work with other devices; i.e Snapdragon (S23 Ultra). Despite its name, it is not an official OEM tool and comes without warranty.

## Install

1. Install the APK and grant root.
2. Optional: install the companion module from **Settings → Companion KSU Module**. It is bundled in the APK and works with KernelSU, KSU Next, APatch and Magisk. It is mandatory for HyPer prio, boot apply and locking refresh rate.
3. Optional: enable the app in LSPosed for Samsung Device Health Manager (`com.sec.android.sdhms`) to use the Device Health controls.

## Safety

Thermal bypass turns off heat protection, and it is dangerous without a cool envinroment / proper cooling devices. It is off by default, asks first and does not come back after a full reboot. 
Some presets for the S23 FE may use it. 

Make sure to grant unrestricted battery access to the app and allow notifications when using the bypass. That way you shall be warned about temperature crossing critical thresholds.

Everything can be restored to the phone's defaults, and the Device Health controls never write to `com.sec.android.sdhms` app's data.
Use **Settings → Restore Stock Defaults**, or turn off **Apply on boot** and reboot.


## Build

Requires JDK 17 and Android SDK 37. The Android NDK is only needed to rebuild the native helper.

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

For your release, create `keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Without it, the build uses the debug key.

## License

[MIT](LICENSE). See also the [third-party notices](THIRD_PARTY_NOTICES.md).

## Thanks to
@pedrada13 for testing it with me on his S23 FE!
OneLab project for inspiring me to build its features for Exynos!
rva... for the cool stuff. xP
