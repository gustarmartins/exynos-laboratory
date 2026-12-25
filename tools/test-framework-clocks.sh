#!/bin/sh
set -eu
bin=$(CDPATH='' cd "$(dirname "$0")/../ksu_module/exynos2200_perf/system/bin" && pwd)
. "$bin/exynos2200-hardware.sh"
STATE_DIR=$(mktemp -d)
trap 'rm -rf "$STATE_DIR"' EXIT
CPU_ROOT=$STATE_DIR/cpu
PENDING_INDEX=$STATE_DIR/pending
BATTERY_LEASE=$STATE_DIR/lease
mkdir -p "$CPU_ROOT/policy7"
boot=aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa
server=1000; model=r11s; opted=1; owned=app-last; defaults=0
boot_id() { echo "$boot"; }
priority_uuid_valid() { [ "$1" = "$boot" ]; }
tb_framework_birth() { echo "$server"; }
getprop() { echo "$model"; }
rd() { if [ -r "$1" ]; then head -1 "$1"; fi; }
frequency_atomic() { cat > "$1"; }
priority_field() { echo ACTIVE; }
log_msg() { echo "$*" >> "$STATE_DIR/events"; }
managed_get() {
    case "$1" in
        BOOT_policy7) echo "$opted";;
        CPU_policy7_DEFAULTS) echo "$defaults";;
        CPU_policy7_CORES) echo 7;;
        CPU_policy7_GOVERNOR) echo energy_step;;
        CPU_policy7_MAX) echo 2707000;;
        CPU_policy7_CAP_OWNER) echo "$owned";;
        BASE_policy7_BOOT) echo "$boot";;
        REVISION) echo 57;;
        *) echo "$2";;
    esac
}
managed_request() {
    echo "$*" >> "$STATE_DIR/calls"
    # A camera or heat limit still owns the effective ceiling.
}
cd "$CPU_ROOT/policy7"
echo 7 >related_cpus
echo exynos_cpufreq >scaling_driver
echo energy_step >scaling_governor
echo '1536000 2707000 2803000' >scaling_available_frequencies
echo 1536000 >scaling_max_freq
hardware_framework_check
hardware_framework_check
[ ! -e "$STATE_DIR/calls" ]
server=1100; touch "$BATTERY_LEASE"; hardware_framework_check
rm "$BATTERY_LEASE"; printf 'header\nstamp\npending\n' > "$PENDING_INDEX"
hardware_framework_check; rm "$PENDING_INDEX"
[ ! -e "$STATE_DIR/calls" ]
hardware_framework_check; hardware_framework_check
grep -Fxq "resume-$boot-1100-policy7 57 boot at-boot $boot policy policy7 energy_step 2707000 energy_step 1536000" "$STATE_DIR/calls"
grep -Fq 'action=requested effective=1536000' "$STATE_DIR/events"
# Apply at boot only governs full reboots.
server=1200; opted=0; hardware_framework_check
grep -Fxq "resume-$boot-1200-policy7 57 boot at-boot $boot policy policy7 energy_step 2707000 energy_step 1536000" "$STATE_DIR/calls"
server=1300; opted=1; defaults=1; hardware_framework_check
server=1400; defaults=0; owned=none; hardware_framework_check
server=1500; owned=app-last; echo 2707000 >scaling_max_freq; hardware_framework_check
server=1600; echo 1536000 >scaling_max_freq; echo 6 >related_cpus; hardware_framework_check
server=1700; echo 7 >related_cpus; model=dm3q; hardware_framework_check
model=r11s; boot=bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb; hardware_framework_check
[ "$(wc -l < "$STATE_DIR/calls")" -eq 2 ]
echo 'PASS one FE replay per framework without Apply at boot; battery, pending, topology, defaults, full reboot and Ultra guards'

(
    . "$bin/exynos2200-managed.sh"
    SELF="$STATE_DIR/check.sh"
    cat > "$SELF" <<'CHECK'
[ "$*" = "managed framework-check" ] || exit 1
echo call >> "$test_dir/probes"
[ "$(wc -l < "$test_dir/probes")" -ge 2 ] || exit 1
echo "$test_boot:1800" > "$test_dir/framework-clocks.v1"
CHECK
    export test_dir="$STATE_DIR" test_boot="$boot"
    tries=0
    sleep() { tries=$((tries+1)); }
    tb_framework_birth() { [ "$tries" -gt 1 ] && echo 1800; }
    managed_retry_framework "$boot"
    [ "$tries" = 3 ] && [ "$(wc -l < "$STATE_DIR/probes")" = 2 ] || exit 1
    tb_framework_birth() { return 1; }
    tries=0
    if managed_retry_framework "$boot"; then exit 1; fi
    [ "$tries" = 5 ] && [ "$(wc -l < "$STATE_DIR/probes")" = 2 ] || exit 1
    tries=0
    boot_id() { echo changed; }
    if managed_retry_framework "$boot"; then exit 1; fi
    [ "$tries" = 1 ]
)
echo 'PASS startup check waits for system_server, retries transient failure and stops after boot change or deadline'
