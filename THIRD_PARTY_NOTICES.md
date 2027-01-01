# Third-Party Notices & Acknowledgments

**Exynos Laboratory** (`exynos-laboratory`) is licensed under the MIT License (see [LICENSE](LICENSE)) and builds on the following open-source libraries, platform frameworks, and Android development tooling:

## Runtime Libraries

- **AndroidX & Jetpack Compose** (`androidx.core:core-ktx`, `androidx.activity:activity-compose`, `androidx.lifecycle:*`, `androidx.compose.*`, Material 3, Material Icons Extended)
  - Copyright The Android Open Source Project
  - License: Apache License 2.0 (`https://www.apache.org/licenses/LICENSE-2.0`)
- **Kotlin Standard Library & `kotlinx.coroutines`**
  - Copyright JetBrains s.r.o. and Kotlin Programming Language contributors
  - License: Apache License 2.0 (`https://www.apache.org/licenses/LICENSE-2.0`)
- **libsu** (`com.github.topjohnwu.libsu:core`, `com.github.topjohnwu.libsu:io`)
  - Copyright John Wu (`topjohnwu`)
  - License: Apache License 2.0 (`https://www.apache.org/licenses/LICENSE-2.0`)

## Test Dependencies (Not Shipped in Release APK)

- **Robolectric** (`org.robolectric:robolectric`)
  - License: MIT / Apache License 2.0
- **Kotlin Test / JUnit 4** (`kotlin-test-junit`, `androidx.compose.ui:ui-test-junit4`)
  - License: Apache License 2.0 / Eclipse Public License 1.0

## Build Tooling, Android Platform APIs & Guidelines

- **Android SDK, Android Gradle Plugin, Gradle Wrapper, D8 & Android NDK** (Apache License 2.0 / LLVM Apache-2.0 WITH LLVM-exception)
- **Android Platform & Compose Implementation Guides:** Jetpack Compose Material 3 design system, Edge-to-Edge window insets (`enableEdgeToEdge`), Android Quick Settings `TileService`, `FileProvider` content sharing, and KernelSU / Magisk module packaging conventions.
