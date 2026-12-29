#!/usr/bin/env python3
"""Compile the standalone Exynos 2200 HyPer worker JAR, native fsync helper, and KSU module zip."""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import zipfile

def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--output", type=Path, required=True)
    ap.add_argument("--sync-module", action="store_true", help="Copy compiled worker JAR + fsync into ksu_module/ and assets zip")
    ap.add_argument("--allow-package-only", action="store_true", help="If SDK/NDK tools are missing, re-zip ksu_module/ using existing prebuilt binaries")
    ap.add_argument("--no-build-quota", action="store_true", help="Run compiler commands directly without wrapping in build-quota")
    ap.add_argument("--android-jar", type=Path, default=Path.home() / "Android/Sdk/platforms/android-37.0/android.jar")
    ap.add_argument("--d8", type=Path, default=Path.home() / "Android/Sdk/build-tools/36.1.0/d8")
    ap.add_argument("--cc", type=Path, default=Path.home() / "Android/Sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android31-clang")
    a = ap.parse_args()

    repo = Path(__file__).resolve().parents[1]
    if a.output.exists():
        shutil.rmtree(a.output)
    a.output.mkdir(parents=True)
    sources = a.output / "source"; sources.mkdir()
    classes = a.output / "classes"; classes.mkdir()

    manifest = dict(source_sha256={}, steps=[])
    for original in sorted((repo / "app/src/main/java/com/mekki/exynos2200/worker").glob("*.java")):
        data = original.read_bytes()
        (sources / original.name).write_bytes(data)
        manifest["source_sha256"][str(original.relative_to(repo))] = hashlib.sha256(data).hexdigest()

    native = repo / "ksu_module/exynos2200_perf/native/perf_fsync.c"
    power_probe = repo / "ksu_module/exynos2200_perf/native/power_probe.c"
    for source in (
        native,
        native.with_name("cluster_ceiling.h"),
        native.with_name("camera_qos.h"),
        power_probe,
        power_probe.with_name("power_probe.h"),
    ):
        data = source.read_bytes()
        (sources / source.name).write_bytes(data)
        manifest["source_sha256"][str(source.relative_to(repo))] = hashlib.sha256(data).hexdigest()

    def run_step(name, cmd):
        use_quota = (not a.no_build_quota) and shutil.which("build-quota")
        full_cmd = ["build-quota", "run", "--", *cmd] if use_quota else cmd
        res = subprocess.run(full_cmd, capture_output=True, text=True)
        (a.output / f"{name}.log").write_text(res.stdout + res.stderr)
        manifest["steps"].append(dict(name=name, rc=res.returncode))
        if res.returncode:
            print(f"[{name}] FAILED:\n{res.stdout}{res.stderr}")
            raise SystemExit(res.returncode)

    module = repo / "ksu_module/exynos2200_perf"
    toolchain_ready = a.android_jar.is_file() and a.d8.is_file() and a.cc.is_file() and shutil.which("javac") is not None
    if toolchain_ready:
        java_sources = sorted(sources.glob("*.java"))
        if not java_sources:
            raise SystemExit("No Java worker sources found")
        run_step("javac", [
            "javac", "--release", "8", "-Xlint:all,-options", "-Werror",
            "-cp", str(a.android_jar), "-d", str(classes), *map(str, java_sources),
        ])
        class_files = sorted(classes.rglob("*.class"))
        if not class_files:
            raise SystemExit("javac produced no .class files")
        run_step("d8", [
            str(a.d8), "--min-api", "31", "--lib", str(a.android_jar),
            "--output", str(a.output / "exynos2200-perf-worker.jar"), *map(str, class_files),
        ])
        with zipfile.ZipFile(a.output / "exynos2200-perf-worker.jar") as zf:
            if "classes.dex" not in zf.namelist() or zf.getinfo("classes.dex").file_size < 1024:
                raise SystemExit("d8 produced an empty or missing classes.dex")
        run_step("fsync", [
            str(a.cc), "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-D_FORTIFY_SOURCE=2",
            "-fstack-protector-strong", "-Wl,-z,relro,-z,now,-z,noexecstack",
            str(sources / native.name), "-ldl", "-o", str(a.output / "exynos2200-perf-fsync"),
        ])
        run_step("power_probe", [
            str(a.cc), "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-D_FORTIFY_SOURCE=2",
            "-fstack-protector-strong", "-fPIE", "-pie", "-Wl,-z,relro,-z,now,-z,noexecstack",
            str(sources / power_probe.name), "-o", str(a.output / "exynos2200-power-probe"),
        ])

        jar_sha = hashlib.sha256((a.output / "exynos2200-perf-worker.jar").read_bytes()).hexdigest()
        fsync_sha = hashlib.sha256((a.output / "exynos2200-perf-fsync").read_bytes()).hexdigest()
        power_sha = hashlib.sha256((a.output / "exynos2200-power-probe").read_bytes()).hexdigest()
        (a.output / "exynos2200-perf-worker.jar.sha256").write_text(jar_sha + "\n")
        manifest["jar_sha256"] = jar_sha
        manifest["fsync_sha256"] = fsync_sha
        manifest["power_probe_sha256"] = power_sha
        manifest["mode"] = "full"

        if a.sync_module:
            jni_probe = repo / "app/src/main/jniLibs/arm64-v8a/libexynos2200_power_probe.so"
            for src, dst, mode in [
                (a.output / "exynos2200-perf-worker.jar", module / "system/framework/exynos2200-perf-worker.jar", 0o644),
                (a.output / "exynos2200-perf-worker.jar.sha256", module / "system/framework/exynos2200-perf-worker.jar.sha256", 0o644),
                (a.output / "exynos2200-perf-fsync", module / "system/bin/exynos2200-perf-fsync", 0o755),
                (a.output / "exynos2200-power-probe", module / "system/bin/exynos2200-power-probe", 0o755),
                (a.output / "exynos2200-power-probe", jni_probe, 0o755),
            ]:
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(src, dst)
                dst.chmod(mode)
    elif a.allow_package_only:
        jar_path = module / "system/framework/exynos2200-perf-worker.jar"
        fsync_path = module / "system/bin/exynos2200-perf-fsync"
        power_path = module / "system/bin/exynos2200-power-probe"
        if not jar_path.is_file() or not fsync_path.is_file() or not power_path.is_file():
            raise SystemExit("Toolchain missing and prebuilt worker JAR / perf-fsync / power-probe not found in ksu_module/")
        jar_sha = hashlib.sha256(jar_path.read_bytes()).hexdigest()
        fsync_sha = hashlib.sha256(fsync_path.read_bytes()).hexdigest()
        power_sha = hashlib.sha256(power_path.read_bytes()).hexdigest()
        manifest["jar_sha256"] = jar_sha
        manifest["fsync_sha256"] = fsync_sha
        manifest["power_probe_sha256"] = power_sha
        manifest["mode"] = "package-only"
        if a.sync_module:
            jni_probe = repo / "app/src/main/jniLibs/arm64-v8a/libexynos2200_power_probe.so"
            jni_probe.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(power_path, jni_probe)
            jni_probe.chmod(0o755)
        print("[build-perf-worker] SDK/NDK toolchain not found; packaging existing prebuilt binaries + latest scripts")
    else:
        raise SystemExit(
            f"Missing toolchain: android_jar={a.android_jar.is_file()}, d8={a.d8.is_file()}, "
            f"cc={a.cc.is_file()}, javac={shutil.which('javac') is not None}"
        )

    manifest["utc"] = datetime.datetime.now(datetime.timezone.utc).isoformat()

    staged = a.output / "module"; staged.mkdir()
    candidates = [module / n for n in ["module.prop", "customize.sh", "service.sh", "post-fs-data.sh", "uninstall.sh", "skip_mount"]]
    if (module / "META-INF").is_dir():
        candidates += sorted((module / "META-INF").rglob("*"))
    candidates += sorted((module / "system").rglob("*"))
    for p in candidates:
        if p.is_dir():
            continue
        rel = p.relative_to(module)
        dst = staged / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(p, dst)
        dst.chmod(p.stat().st_mode & 0o777)

    archive = a.output / "tweak-exynos2200-module.zip"
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as zf:
        for p in sorted(staged.rglob("*")):
            if p.is_file():
                zf.write(p, p.relative_to(staged))
    with zipfile.ZipFile(archive) as zf:
        if zf.testzip() is not None:
            raise ValueError("module zip verification failed")

    zip_sha = hashlib.sha256(archive.read_bytes()).hexdigest()
    manifest["module_zip_sha256"] = zip_sha
    if a.sync_module:
        asset_zip = repo / "app/src/main/assets/tweak-exynos2200-module.zip"
        asset_zip.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(archive, asset_zip)
        (repo / "app/src/main/assets/tweak-exynos2200-module.zip.sha256").write_text(zip_sha + "\n")

    (a.output / "build.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(json.dumps({
        "status": "ok",
        "jar_sha256": jar_sha,
        "fsync_sha256": fsync_sha,
        "power_probe_sha256": power_sha,
        "module_zip_sha256": zip_sha,
    }, indent=2))

if __name__ == "__main__":
    main()
