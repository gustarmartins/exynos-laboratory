<div align="center">

<img src="docs/assets/app-icon.png" alt="Tweak Your Exynos Exynos Laboratory icon" width="112" height="112" />

# Tweak Your Exynos

### Exynos Laboratory

**A root app for CPU, GPU, Samsung HyPer, refresh rate and thermal controls on Samsung Galaxy phones with the Exynos 2200.**
Take ownership back of your device and use it to its maximum.

[![Android](https://img.shields.io/badge/Android-12%E2%80%9316%20(API%2031%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)](#install)
[![UI](https://img.shields.io/badge/UI-Material%203%20Compose-4DE8F0?style=flat-square&logo=jetpackcompose&logoColor=0B1017)](#previews)
[![Telemetry](https://img.shields.io/badge/Telemetry-Native%20C11%20Retained--FD-1FB6FF?style=flat-square&logo=c&logoColor=white)](#highlights)
[![Root](https://img.shields.io/badge/Root-KernelSU%20%7C%20APatch%20%7C%20Magisk-8B5CF6?style=flat-square)](#install)
[![License](https://img.shields.io/badge/License-MIT-64748B?style=flat-square)](LICENSE)

</div>

> [!NOTE]
> This is an independent project not affiliated to Samsung;
> Despite its main target of Exynos chipsets, it was tested and proven working on Snapdragon (S23 Ultra).

---

## Previews

<div align="center">
<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/01-clocks-power.png" alt="Clocks and live power telemetry" width="220" /><br />
      <sub><b>Clocks &amp; Live Power</b><br />Battery W, SoC PMIC rails &amp; cluster ceilings</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/02-hyper-priority.png" alt="Samsung HyPer priority lanes" width="220" /><br />
      <sub><b>HyPer Priority Lanes</b><br />CPU UFC, GPU &amp; LITTLE headroom leases</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/03-system-sdhms.png" alt="System, SDHMS and display controls" width="220" /><br />
      <sub><b>System &amp; SDHMS</b><br />Device Health hooks, thermal &amp; refresh rate</sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/04-overlay-live-chip.png" alt="Floating overlay and Android 16 live chip settings" width="220" /><br />
      <sub><b>Overlay &amp; Live Chip</b><br />HUD styles, metric toggles &amp; One UI marquee chip</sub>
    </td>
  </tr>
</table>
</div>

---

## Highlights

| Layer | What it gives you |
| :--- | :--- |
| **SDHMS Device Health** | Hooks for `com.sec.android.sdhms` to shift thermal delta offset beyond Thermal Guardian -2/+2C and CPU/GPU/brightness/LTE,NR cap-release switches. |
| **Samsung HyPer Priority Lanes** | Managed priority leases for CPU UFC, Xclipse 920 GPU, and LITTLE headroom; your clock priorities are now respected natively by HyPer. No more throttling! |
| **Clocks, Governors & Display** | Per-cluster CPU (`policy0` / `policy4` / `policy7`) and GPU frequency ceilings, governor control and 4 live-calibrated S23 FE presets (**Light**, **Daily**, **Gaming**, **Maximum**) inside a clean Material 3 Jetpack Compose UI. |
| **Energy Map & A/B Comparator** | Live kernel EMS energy tables for LITTLE, MID, BIG, and DSU with interactive A/B clock-pair comparison showing rail voltage knees, peak ceilings, and efficiency drop-offs. |
| **Native C11 Low-Overhead Telemetry** | Standalone ARM64 C11 root probe using retained sysfs file descriptors (`pread`) with selective section bitmasks — real-time battery wattage (`avminfo` parity), S2MPS25/26 PMIC per-cluster/GPU rails, clocks, TMU thermals, and per-core load. |
| **Floating Overlay & Live Chip** | Strictly opt-in software-layer HUD (pass-through by default, top-bezel transparent strip, center/edge snap, 60–150% text scale, screen-off pause) plus ongoing & Android 16 / One UI 8+ status-bar Live Chip with Compact / Standard / Marquee widths. |

---

## Presets

I tested on my personal S23 FE (Exynos 2200) under several weather conditions / workloads. It is not the final truth and does not mean it will work for you, although I can guarantee it shall provide you a very different experience than stock, meaning more performance and less heat can be expected by using the set 'n forget presets!

---


## Install

1. Install the APK and grant root.
2. **Optional:** install the companion module from **Settings → Companion KSU Module**. It is bundled in the APK and works with KernelSU, KSU Next, APatch and Magisk. It is mandatory for HyPer prio, boot apply and locking refresh rate.
3. **Optional:** enable the app in LSPosed for Samsung Device Health Manager (`com.sec.android.sdhms`) to use the Device Health controls.

---

## Safety

> [!WARNING]
> Thermal bypass turns off heat protection, and it is dangerous without a cool environment / proper cooling devices. It is off by default, asks first and does not come back after a full reboot.
> Some presets for the S23 FE may use it.
>
> Make sure to grant unrestricted battery access to the app and allow notifications when using the bypass. That way you shall be warned about temperature crossing critical thresholds.

> [!TIP]
> Everything can be restored to the phone's defaults, and the Device Health controls never write to `com.sec.android.sdhms` app's data.
> Use **Settings → Restore Stock Defaults**, or turn off **Apply on boot** and reboot.

---


## Build

Requires **JDK 17** and **Android SDK 37**. The Android NDK is only needed to rebuild the native helper.

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

For your release, create `keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Without it, the build uses the debug key.

---

## License

[MIT](LICENSE). See also the [third-party notices](THIRD_PARTY_NOTICES.md).

## Thanks to

- **@pedrada13** for testing it with me on his S23 FE!
- **OneLab** project for inspiring me to build its features for Exynos!
- **rva** tool for the biggest wins and cool stuff found xP
