#!/bin/sh
# "System defaults" must never pick the governor a kernel merely boots with.
set -eu
ctl_dir=$(CDPATH='' cd "$(dirname "$0")/../ksu_module/exynos2200_perf/system/bin" && pwd)
fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
CPU_ROOT=$fixture/cpufreq PROC_ROOT=$fixture/proc
EXYNOS_PERF_SYS_MODULE_ROOT=$fixture/module EXYNOS_PERF_VENDOR_INIT_ROOT=$fixture/init
mkdir -p "$CPU_ROOT/policy0" "$PROC_ROOT/sys/kernel" "$fixture/module/cpufreq/parameters" "$fixture/init"
echo 5.15.197-android13 > "$PROC_ROOT/sys/kernel/osrelease"
rd() { if [ -r "$1" ]; then head -n 1 "$1"; fi; }
boot_id() { echo this-boot; }
managed_get() { eval "printf '%s' \"\${M_$1:-$2}\""; }
. "$ctl_dir/exynos2200-hardware.sh"

# expect NAME WANT KERNEL_DEFAULT AVAILABLE [FIRST_GOVERNOR_THIS_BOOT]
expect() {
    echo "$3" > "$fixture/module/cpufreq/parameters/default_governor"
    echo "$4" > "$CPU_ROOT/policy0/scaling_available_governors"
    got=$(HARDWARE_DEFAULT_CPU_READ=0; M_BASE_policy0_BOOT=${6-this-boot}; M_BASE_policy0_GOVERNOR=${5:-}
        if hardware_default_policy_values policy0; then echo "$DEFAULT_GOV"; else echo refused; fi)
    [ "$got" = "$2" ] || { echo "FAIL $1: expected $2, got $got"; exit 1; }
}
expect 'Galaxy S23 Ultra' walt performance 'walt conservative powersave performance schedutil'
expect 'Snapdragon left on performance' walt performance 'walt powersave performance' performance
expect 'other Exynos, governor seen this boot' energy_aware performance 'energy_step energy_aware schedutil performance' energy_aware
expect 'other Exynos, earlier boot is ignored' energy_step performance 'energy_step energy_aware schedutil performance' energy_aware old-boot
expect 'other Exynos, nothing seen yet' schedutil performance 'conservative schedutil performance powersave'
expect 'a real kernel default is kept' schedutil schedutil 'energy_step schedutil performance'
expect 'no everyday governor' refused performance 'performance powersave'
echo '    write /sys/devices/system/cpu/cpufreq/policy0/scaling_governor energy_step' > "$fixture/init/init.s5e9925.rc"
expect 'Galaxy S23 FE' energy_step performance 'energy_step energy_aware schedutil performance' energy_aware
echo 'PASS stock CPU governor on Snapdragon, Galaxy S23 FE and other Exynos phones'
