#!/system/bin/sh
# KernelSU / Magisk installer for tweak-exynos2200 Performance Module.
SKIPUNZIP=0

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm_recursive "$MODPATH/system/bin" 0 0 0755 0755
[ -f "$MODPATH/post-fs-data.sh" ] && set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
[ -f "$MODPATH/service.sh" ] && set_perm "$MODPATH/service.sh" 0 0 0755
[ -f "$MODPATH/uninstall.sh" ] && set_perm "$MODPATH/uninstall.sh" 0 0 0755
[ -f "$MODPATH/system/framework/exynos2200-perf-worker.jar" ] && set_perm "$MODPATH/system/framework/exynos2200-perf-worker.jar" 0 0 0644
[ -f "$MODPATH/system/framework/exynos2200-perf-worker.jar.sha256" ] && set_perm "$MODPATH/system/framework/exynos2200-perf-worker.jar.sha256" 0 0 0644
touch "$MODPATH/skip_mount"

mkdir -p /data/adb/exynos2200_perf
chmod 0700 /data/adb/exynos2200_perf
ui_print "- tweak-exynos2200 Performance Module installed cleanly."
