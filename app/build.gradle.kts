import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        keystorePropsFile.inputStream().use(::load)
    }
}

val releaseStoreFile = keystoreProps.getProperty("storeFile") ?: System.getenv("RELEASE_STORE_FILE")
val releaseStorePassword = keystoreProps.getProperty("storePassword") ?: System.getenv("RELEASE_STORE_PASSWORD")
val releaseKeyAlias = keystoreProps.getProperty("keyAlias") ?: System.getenv("RELEASE_KEY_ALIAS")
val releaseKeyPassword = keystoreProps.getProperty("keyPassword") ?: System.getenv("RELEASE_KEY_PASSWORD")
val hasReleaseKeystore = !releaseStoreFile.isNullOrBlank() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank() &&
    file(releaseStoreFile).isFile

// Optional external guide module (disabled by default).
val guideDir = rootProject.file("wiki")
val withGuide = providers.gradleProperty("withGuide").isPresent
if (withGuide) require(File(guideDir, "content/guide.xml").isFile) { "-PwithGuide needs ${guideDir.path}/content/guide.xml" }

val bundledModule = Properties().apply {
    load(providers.fileContents(rootProject.layout.projectDirectory.file("ksu_module/exynos2200_perf/module.prop")).asText.get().reader())
}

android {
    namespace = "com.mekki.exynos2200"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.mekki.exynos2200"
        minSdk = 31
        targetSdk = 37
        versionCode = 47
        versionName = "1.0.32"
        if (withGuide) versionNameSuffix = "-guide"
        buildConfigField("int", "MODULE_VERSION_CODE", bundledModule.getProperty("versionCode"))
        buildConfigField("String", "MODULE_VERSION", "\"${bundledModule.getProperty("version")}\"")
        testInstrumentationRunner = "com.mekki.exynos2200.MonitorProbe"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    sourceSets {
        if (withGuide) {
            getByName("main") {
                kotlin.directories.add("$guideDir/app/java")
                res.directories.add("$guideDir/app/res")
                resources.directories.add("$guideDir/content")
            }
            getByName("test").kotlin.directories.add("$guideDir/app/test/java")
        } else {
            getByName("main").kotlin.directories.add("src/noGuide/java")
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    packaging {
        jniLibs {
            // Extract native helpers to nativeLibraryDir so root can exec them.
            useLegacyPackaging = true
        }
    }

    compileOptions {
        targetCompatibility = JavaVersion.VERSION_17
        sourceCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
}

val syncKsuModule = tasks.register<Exec>("syncKsuModule") {
    group = "build"
    description = "Rebuilds the HyPer worker JAR, native fsync helper, and bundled KSU module ZIP into app assets."

    val workerScript = rootProject.file("tools/build-perf-worker.py")
    val ksuModuleDir = rootProject.file("ksu_module/exynos2200_perf")
    val workDir = rootProject.file(".build-worker")

    inputs.file(workerScript).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        fileTree("src/main/java/com/mekki/exynos2200/worker") {
            include("*.java")
        },
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        File(ksuModuleDir, "native/perf_fsync.c"),
        File(ksuModuleDir, "native/cluster_ceiling.h"),
        File(ksuModuleDir, "native/camera_qos.h"),
        File(ksuModuleDir, "native/power_probe.c"),
        File(ksuModuleDir, "native/power_probe.h"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(
        rootProject.fileTree(ksuModuleDir) {
            exclude(
                "native/**",
                "system/framework/exynos2200-perf-worker.jar",
                "system/framework/exynos2200-perf-worker.jar.sha256",
                "system/bin/exynos2200-perf-fsync",
                "system/bin/exynos2200-power-probe",
            )
        },
    ).withPathSensitivity(PathSensitivity.RELATIVE)

    outputs.files(
        file("src/main/assets/tweak-exynos2200-module.zip"),
        file("src/main/assets/tweak-exynos2200-module.zip.sha256"),
        file("src/main/jniLibs/arm64-v8a/libexynos2200_power_probe.so"),
        File(ksuModuleDir, "system/framework/exynos2200-perf-worker.jar"),
        File(ksuModuleDir, "system/framework/exynos2200-perf-worker.jar.sha256"),
        File(ksuModuleDir, "system/bin/exynos2200-perf-fsync"),
        File(ksuModuleDir, "system/bin/exynos2200-power-probe"),
    )

    workingDir = rootProject.projectDir
    commandLine(
        "python3",
        workerScript.absolutePath,
        "--output",
        workDir.absolutePath,
        "--sync-module",
        "--allow-package-only",
        "--no-build-quota",
    )
}

tasks.matching {
    it.name == "preBuild" ||
        (it.name.startsWith("merge") && (it.name.endsWith("Assets") || it.name.endsWith("JniLibFolders")))
}.configureEach {
    dependsOn(syncKsuModule)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.foundation)

    implementation(libs.core)
    implementation(libs.io)
    compileOnly(libs.xposed.api)

    testImplementation(kotlin("test-junit"))
    testImplementation(libs.robolectric)
    testImplementation(libs.xposed.api)
    testImplementation("androidx.compose.ui:ui-test-junit4:${libs.versions.composeUi.get()}")
    debugImplementation("androidx.compose.ui:ui-test-manifest:${libs.versions.composeUi.get()}")
}
