<div align="center">

<img src="docs/assets/app-icon.png" alt="Tweak Your Exynos Exynos Laboratory icon" width="112" height="112" />

# Tweak Your Exynos

### Exynos Laboratory

**A root app for CPU, GPU, Samsung HyPer, GOS, refresh rate and thermal controls on Samsung Galaxy phones.**
Take back ownership of your device and push it to its full potential!

[![Android](https://img.shields.io/badge/Android-12%E2%80%9317%20(API%2031%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)](#install)
[![UI](https://img.shields.io/badge/UI-Material%203%20Compose-4DE8F0?style=flat-square&logo=jetpackcompose&logoColor=0B1017)](#previews)
[![Telemetry](https://img.shields.io/badge/Telemetry-Native%20C11%20Retained--FD-1FB6FF?style=flat-square&logo=c&logoColor=white)](#highlights)
[![Root](https://img.shields.io/badge/Root-KernelSU%20%7C%20APatch%20%7C%20Magisk-8B5CF6?style=flat-square)](#install)
[![License](https://img.shields.io/badge/License-MIT-64748B?style=flat-square)](LICENSE)

</div>

> [!NOTE]
> Independent project, not affiliated with Samsung.
> Built primarily for the Exynos 2200, and also tested working on One UI Snapdragon devices (Galaxy S23 Ultra).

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
| **SDHMS Device Health** | Non-destructive LSPosed hooks for `com.sec.android.sdhms` to shift thermal thresholds beyond Thermal Guardian's −2/+2 °C range, plus switches to release CPU, GPU, brightness, and LTE/5G caps. |
| **Samsung HyPer Priority Lanes** | Managed priority leases for CPU UFC, Xclipse 920 GPU, and LITTLE headroom; your clock priorities are now respected natively by HyPer. No more throttling! |
| **Samsung GOS Control** | Live Game Optimizing Service tuning without fighting hidden limits: global & per-game profiles, `+3 °C` headroom, one-tap **100% native resolution (DSS)** unlock, uncapped FPS (DFS), **Frame Booster (GFI 60→120)**, interactive feature flags, and opt-in boot replay. |
| **Clocks, Governors & Display** | Per-cluster CPU (`policy0` / `policy4` / `policy7`) and GPU ceilings, governor control, display refresh-rate locking, and calibrated Exynos 2200 & OPP-scaled Snapdragon presets in a Material 3 Jetpack Compose UI. |
| **Energy Map & A/B Comparator** | Live kernel EMS energy tables for LITTLE, MID, BIG, and DSU with interactive A/B clock-pair comparison showing rail voltage knees, peak ceilings, and efficiency drop-offs. |
| **Native C11 Low-Overhead Telemetry** | Standalone ARM64 C11 root probe using retained sysfs file descriptors (`pread`) with selective section bitmasks — real-time battery wattage (`avminfo` parity), S2MPS25/26 PMIC per-cluster/GPU rails, clocks, TMU & Thermal HAL Skin °C thermals, DRM KMS live panel Hz, and per-core load. |
| **Floating Overlay & Live Chip** | Strictly opt-in software-layer HUD (pass-through by default, top-bezel transparent strip, Full / Short / Minimal labels, independent CPU / GPU / Battery / Skin °C toggles, 60–150% scale, screen-off pause) plus One UI 8+ status-bar Live Chip with 62 dp-calibrated Compact / Cycle / Marquee modes. |

---

## Presets

These presets were tuned based on my own usage with the S23 FE under different ambient temperatures and workloads, and all should aim towards one goal: **sustained performance**.

Treat them as strong starting points rather than the final truth for your own setup, though they should feel noticeably steadier than stock.

> [!TIP]
> **S23 FE / S22:** resist the urge to push BIG/MID clocks past the ~2.3 GHz voltage cliff (`~756 mV` at 1.92 GHz vs `~969 mV` at peak) unless you have active cooling. Above that knee, heat and power spike way faster than actual speed gains.
>
> Even though our presets cap clocks below that cliff, they do the opposite of stock Samsung: `.sdhms` constantly requests under `2.7 GHz` on the CPU priority lane, which drags the LITTLE cores down to `1.5 GHz` (or `1.3 GHz` at a 42 °C battery). Unlocking **LITTLE headroom** and pairing it with a `2.71 GHz` CPU priority lease is what actually keeps the phone snappy when it warms up.

### Exynos 2200 (S23 FE / S22 series)

| Preset | CPU Ceilings (L / M / B) | GPU Range | Governor | HyPer Priority | SDHMS / Thermal | Best for |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Light** | `1.73 / 1.73 / 1.73 GHz` | `500–711 MHz` | `energy_step` | Off | Samsung Light mode · Bypass off | Coolest battery life and great for hot weather |
| **Daily** | `1.73 / 1.92 / 1.92 GHz` | `500–903 MHz` | `energy_step` | CPU `2.71 GHz` · GPU `903 MHz` · LITTLE headroom | Stock SDHMS · Bypass off | Snappy everyday use that resists 40 °C throttling |
| **Gaming** | `1.73 / 1.92 / 2.11 GHz` | `500–1095 MHz` | `energy_step` | CPU `2.71 GHz` · GPU `1095 MHz` · LITTLE headroom | High speed · SDHMS `+6 °C` & cap release · Bypass off | Long gaming sessions (needs more testing) |
| **Maximum** | `1.82 / 2.52 / 2.80 GHz` | `500–1306 MHz` | `energy_aware` | CPU `2.80 GHz` · GPU `1306 MHz` · LITTLE headroom | Max speed · SDHMS `+6 °C` · **Bypass ON** (watchdog `48 °C` bat / `105 °C` SoC, `45 °C` charge guard) | Benchmarks & active cooling only |

- **Snapdragon phones** (tested on S23 Ultra) get 6 OPP-scaled WALT/Adreno presets read from `/sys/devices/system/cpu/cpufreq/policy*` and `/sys/class/kgsl/kgsl-3d0/devfreq/`.

---

## Install

1. Install the APK and grant root.
2. **Optional:** install the companion module from **Settings → Companion KSU Module**. It is bundled in the APK and works with KernelSU, KSU Next, APatch and Magisk. Required for HyPer priority lanes, apply-on-boot (including GOS boot replay), and refresh-rate locking.
3. **Optional:** enable the app in LSPosed for Samsung Device Health Manager (`com.sec.android.sdhms`) to use the Device Health controls.

---

## Safety

> [!WARNING]
> Thermal bypass disables hardware heat protection and can overheat your phone without active cooling or a cool environment.
> It is off by default, and never survives a full reboot.
> Only the **Maximum** preset enables it (with a 48 °C battery / 105 °C chip watchdog and 45 °C charging guard).
>
> Grant unrestricted battery access and allow notifications when using bypass so critical temperature alerts and watchdog stops always fire on time.

> [!TIP]
> Everything can be restored to the phone's defaults, and the Device Health controls never write to `com.sec.android.sdhms` app's data.
> Use **Settings → Restore Stock Defaults**, or turn off **At boot** and reboot.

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
