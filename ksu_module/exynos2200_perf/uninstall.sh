#!/system/bin/sh
# Same lock, journal and verified restore as the app.
ctl="${0%/*}/system/bin/exynos2200-perfctl"
if [ -d /data/adb/exynos2200_perf ]; then : > /data/adb/exynos2200_perf/.release-cluster-ceilings; fi
sh "$ctl" thermal-bypass restore >/dev/null || exit 1
