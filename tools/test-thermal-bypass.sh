#!/bin/sh
# Runs the real controller on synthetic nodes. No root or Android needed.
set -eu
ctl_dir=$(CDPATH='' cd "$(dirname "$0")/../ksu_module/exynos2200_perf/system/bin" && pwd)
fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
STATE_DIR=$fixture/state
THERMAL_ZONE_ROOT=$fixture/zones
POWER_SUPPLY_ROOT=$fixture/supply
UFCC_ROOT=$fixture/ufc
SGPU_ROOT=$fixture/gpu
SEC_PM_ROOT=$fixture/pm
mkdir -p "$STATE_DIR" "$THERMAL_ZONE_ROOT" "$POWER_SUPPLY_ROOT/battery" "$UFCC_ROOT" "$SGPU_ROOT" "$SEC_PM_ROOT"
boot_id() { echo fixture-boot; }
rd() { if [ -r "$1" ]; then head -n 1 "$1"; fi; }
ensure_dir() { mkdir -p "$STATE_DIR"; }
log_msg() { echo "$*" >> "$STATE_DIR/log"; }
priority_birth() { echo 123; }
battery_temp() { echo 38000; }
. "$ctl_dir/exynos2200-thermal-bypass.sh"

zone=0
for kind in BIG MID LITTLE G3D ISP NPU CP ac battery; do
    path=$THERMAL_ZONE_ROOT/thermal_zone$zone
    mkdir "$path"
    echo "$kind" > "$path/type"
    echo enabled > "$path/mode"
    echo 38000 > "$path/temp"
    zone=$((zone + 1))
done
big=$THERMAL_ZONE_ROOT/thermal_zone0/mode
mid=$THERMAL_ZONE_ROOT/thermal_zone1/mode
gpu=$SGPU_ROOT/gpu_siop_max_clock
echo '500000 999000 1306000' > "$SGPU_ROOT/gpu_freq_table"
echo 999000 > "$gpu"
echo 2707000 > "$UFCC_ROOT/cpufreq_max_limit"
echo -1 > "$UFCC_ROOT/little_max_limit"
echo 900000 > "$SEC_PM_ROOT/gpu_freq_max_pm_qos"
echo '32767 32767 32767 32767 32767 32767 0' > "$POWER_SUPPLY_ROOT/battery/batt_temp_test"
apply() { thermal_bypass_apply 1 0 0 1 0 48 100 0 43 >/dev/null; }
apply
apply
[ "$(cat "$big")" = disabled ]
[ "$(cat "$gpu")" = 1306000 ]
[ "$(cat "$THERMAL_ZONE_ROOT/thermal_zone8/mode")" = enabled ]
# Something else changed one cap while bypass was active.
echo 800000 > "$SEC_PM_ROOT/gpu_freq_max_pm_qos"
echo 2400000 > "$UFCC_ROOT/cpufreq_max_limit"
apply
thermal_bypass_restore >/dev/null
[ "$(cat "$big")" = enabled ]
[ "$(cat "$gpu")" = 999000 ]
[ "$(cat "$SEC_PM_ROOT/gpu_freq_max_pm_qos")" = 800000 ]
[ "$(cat "$UFCC_ROOT/cpufreq_max_limit")" = 2400000 ]
echo 'PASS repeated apply and newer cap ownership'

apply
# Dead watchdog on the same boot, with a poisoned schema-1 original.
tb_write_state fixture-boot 1 1 0 0 1 1 48 100 99999999 111 0 43
printf 'NODE|cpu_tmu|%s|disabled\n' "$big" >> "$TB_ORIG"
thermal_bypass_reconcile >/dev/null
[ "$(cat "$big")" = enabled ] && [ -f "$TB_TRIP" ] && [ ! -f "$TB_STATE" ]
echo 'PASS watchdog loss, poisoned original and same-boot reconciliation'

(
    # The new worker takes over the session, leaves zone votes alone and uses the current cutoffs.
    server=100
    tb_framework_birth() { echo "$server"; }
    tb_uptime_seconds() { echo 111; }
    tb_read_skin_status() { echo "${skin:-1}"; }
    tb_read_battery_mc() { echo "${bat:-38000}"; }
    tb_read_soc_max_mc() { echo "${soc:-71000}"; }
    tb_watchdog_alive() { return 1; }
    apply
    tb_write_state fixture-boot 1 1 0 0 1 1 48 105 99999999 500 1 45 com.mekki.exynos2200
    if tb_framework_handoff_allowed; then exit 71; fi
    server=10000
    tb_framework_handoff_allowed
    # Pause or trip flags from this boot block takeover; older ones do not.
    touch "$TB_PAUSE"
    if tb_framework_handoff_allowed || [ "$TB_HANDOFF_REFUSED" != pause ]; then exit 72; fi
    printf 'BOOT=prior-boot\nTOKEN=old\n' > "$TB_PAUSE"
    tb_framework_handoff_allowed
    printf 'BOOT=fixture-boot\nTOKEN=now\n' > "$TB_PAUSE"
    if tb_framework_handoff_allowed || [ "$TB_HANDOFF_REFUSED" != pause ]; then exit 72; fi
    rm "$TB_PAUSE"
    touch "$TB_TRIP"
    if tb_framework_handoff_allowed || [ "$TB_HANDOFF_REFUSED" != trip ]; then exit 72; fi
    printf 'BOOT=prior-boot\nREASON=old\n' > "$TB_TRIP"
    tb_framework_handoff_allowed
    printf 'BOOT=fixture-boot\nREASON=now\n' > "$TB_TRIP"
    if tb_framework_handoff_allowed || [ "$TB_HANDOFF_REFUSED" != trip ]; then exit 72; fi
    rm "$TB_TRIP"
    printf 'TOKEN=fixture-boot:99999999:500:1\nTEXT=Battery reached 50.0C.\n' > "$TB_WARNING"
    tb_framework_handoff_allowed
    if bat=48000 tb_framework_handoff_allowed; then exit 72; fi
    rm "$TB_WARNING"
    if bat=48000 tb_framework_handoff_allowed || soc=105000 tb_framework_handoff_allowed ||
        skin=3 tb_framework_handoff_allowed || skin=-1 tb_framework_handoff_allowed ||
        bat=0 tb_framework_handoff_allowed; then exit 73; fi
    echo enabled > "$big"
    if tb_framework_handoff_allowed; then exit 74; fi
    echo disabled > "$big"
    if (tb_uptime_seconds() { echo 281; }; tb_framework_handoff_allowed); then exit 75; fi
    if (boot_id() { echo new-boot; }; tb_framework_handoff_allowed); then exit 76; fi
    tb_apply_locked() {
        [ "$_trw_reload:$*" = "1:1 0 0 1 1 48 105 1 45 com.mekki.exynos2200" ] || exit 77
        tb_write_state fixture-boot 1 1 0 0 1 1 48 105 99999998 10500 1 45 com.mekki.exynos2200
        tb_lock_release
    }
    thermal_bypass_reconcile >/dev/null
    [ "$(cat "$big")" = disabled ] && [ "$(tb_kv_get "$TB_STATE" WATCHDOG_PID 0)" = 99999998 ]
    # A second death under the same system_server restores stock.
    thermal_bypass_reconcile >/dev/null
    [ "$(cat "$big")" = enabled ] && [ -f "$TB_TRIP" ] && [ ! -e "$TB_STATE" ]
)
echo 'PASS same-boot watchdog handoff, sensor gates, session ownership and second loss'

apply
# A sysfs store can succeed yet leave the mode unchanged.
(
    tb_write_node() { [ "$1" = "$mid" ] || printf '%s\n' "$2" > "$1"; }
    if thermal_bypass_restore >/dev/null 2>&1; then exit 1; fi
)
[ -f "$TB_STATE" ] && [ "$(cat "$mid")" = disabled ]
thermal_bypass_restore >/dev/null
[ "$(cat "$mid")" = enabled ] && [ ! -e "$TB_STATE" ]
echo 'PASS failed readback retains recoverable state'

# Shorter wait, but the real flock and entry points.
(
    exec 7>>"$TB_LOCK.flock"
    flock -n 0 <&7
    sleep() { :; }
    for op in apply thermal_bypass_restore thermal_bypass_reconcile; do
        if "$op" >/dev/null 2>&1; then exit 1; fi
        [ "$(cat "$big")" = enabled ]
    done
)
mkdir "$TB_LOCK"; echo "$$" > "$TB_LOCK/pid"
(
    sleep() { :; }
    if thermal_bypass_restore >/dev/null 2>&1; then exit 1; fi
)
[ "$(cat "$TB_LOCK/pid")" = "$$" ]
rm "$TB_LOCK/pid"; rmdir "$TB_LOCK"
echo 'PASS live lock excludes all mutations and preserves legacy owner'

echo '32767 32767 32767 32767 32767 32767 315' > "$POWER_SUPPLY_ROOT/battery/batt_temp_test"
thermal_bypass_reconcile >/dev/null
thermal_bypass_restore >/dev/null
[ "$(tb_read_lrp_test)" = 315 ]
echo 'PASS foreign charging override preserved'

(
    batt="$POWER_SUPPLY_ROOT/battery"
    echo 439 > "$batt/lrp"
    echo 400 > "$batt/temp"
    for f in chg_temp dchg_temp usb_temp; do echo 380 > "$batt/$f"; done
    # The kernel's "r N" command updates LRP and the seventh test field.
    tb_write_node() {
        if [ "$1" = "$batt/batt_temp_test" ]; then
            value=${2#r }
            printf '32767 32767 32767 32767 32767 32767 %s\n' "$value" > "$1"
            echo "$value" > "$batt/lrp"
        else
            printf '%s\n' "$2" > "$1"
        fi
    }
    tb_write_node "$batt/batt_temp_test" 'r 0'
    echo 439 > "$batt/lrp"
    tb_charging_guard_apply
    [ "$(tb_read_lrp_test)" = 350 ] && [ -f "$TB_LRP" ]
    tb_charging_guard_restore
    [ "$(tb_read_lrp_test)" = 0 ] && [ "$(cat "$batt/lrp")" = 439 ] && [ ! -f "$TB_LRP" ]
)
echo 'PASS charging LRP apply and verified LRP withdrawal'

skin_sample() {
    printf 'IsStatusOverride: %s\nHAL Ready: %s\n' "$1" "$2"
    printf 'Cached temperatures:\nTemperature{mValue=49.0, mType=3, mName=SKIN, mStatus=4}\n'
    printf 'Current temperatures from HAL:\n Temperature{mValue=74.0, mType=0, mName=AP, mStatus=0}\n'
    [ -z "$3" ] || printf ' Temperature{mValue=45.0, mType=3, mName=SKIN, mStatus=%s}\n' "$3"
    printf 'Current cooling devices from HAL:\n'
}
[ "$(skin_sample false true 0 | tb_parse_skin_status)" = 0 ]
[ "$(skin_sample false true 4 | tb_parse_skin_status)" = 4 ]
[ "$(skin_sample true true 4 | tb_parse_skin_status)" = -1 ]
[ "$(skin_sample false false 4 | tb_parse_skin_status)" = -1 ]
[ "$(skin_sample false true '' | tb_parse_skin_status)" = -1 ]
echo 'PASS current physical skin severity, override and unavailable HAL handling'

mkdir -p "$POWER_SUPPLY_ROOT/ac"
echo 1 > "$POWER_SUPPLY_ROOT/ac/online"
for f in chg_temp dchg_temp usb_temp; do echo 320 > "$POWER_SUPPLY_ROOT/battery/$f"; done
if tb_skin_trip_required 4 38000; then exit 1; fi
tb_skin_trip_required 4 42100
echo 565 > "$POWER_SUPPLY_ROOT/battery/chg_temp"
tb_skin_trip_required 4 38000
echo 32767 > "$POWER_SUPPLY_ROOT/battery/chg_temp"
if tb_skin_trip_required 4 38000; then exit 1; fi
tb_skin_trip_required 5 38000
echo 'PASS critical model requires corroboration and emergency restores stock'

(
    tb_read_skin_status() { echo 0; }
    nohup() { return 1; }
    if thermal_bypass_apply 1 0 0 0 1 0 0 0 43 >/dev/null 2>&1; then exit 1; fi
    [ ! -f "$TB_STATE" ] && [ "$(cat "$big")" = enabled ]
)
echo 'PASS zero optional limits still require a running watchdog'

(
    # This shell acts as the live worker.
    _tbw_boot=fixture-boot _tbw_birth=123 _tbw_cg=1
    session="fixture-boot:$$:123"
    tb_write_state fixture-boot 1 1 0 0 1 1 0 0 "$$" 123 1 45 com.mekki.exynos2200
    printf 'TOKEN=%s:1\nTEXT=Already warned\n' "$session" > "$TB_WARNING"
    tb_watchdog_config
    [ "$_tbw_bat_mc:$_tbw_soc_mc:$_tbw_cg_mc" = 0:0:45000 ]
    tb_stop_watchdog() { exit 97; }
    tb_write_node() { exit 98; }
    tb_charging_guard_restore() { echo restored >> "$fixture/withdrawals"; }
    thermal_bypass_limits "$session" 0:0:45 48 105 45 > "$fixture/limits.json"
    grep -qF "\"live_limit_session\":\"$session\"" "$fixture/limits.json"
    grep -qF '"bat_limit_c":48,"soc_limit_c":105' "$fixture/limits.json"
    [ ! -e "$fixture/withdrawals" ]
    tb_watchdog_config
    [ "$_tbw_bat_mc:$_tbw_soc_mc:$_tbw_cg_mc" = 48000:105000:45000 ]
    _tbw_skin=0 _tbw_bat=48000 _tbw_soc=75000 TB_EVENT_PACKAGE=com.mekki.exynos2200
    tb_choose_trip
    case "$_tbw_reason" in 'Battery reached 48.0°C'*) ;; *) exit 1 ;; esac
    thermal_bypass_limits "$session" 48:105:45 0 0 43 >/dev/null
    tb_watchdog_config
    tb_choose_trip
    [ -z "$_tbw_reason" ] && [ "$_tbw_cg_mc" = 43000 ]
    [ "$(cat "$fixture/withdrawals")" = restored ]
    [ "$(tb_kv_get "$TB_WARNING" TOKEN '')" = "$session:1" ]
    [ "$(tb_kv_get "$TB_STATE" ZONES_cpu_tmu '')" = "BIG MID LITTLE " ]
    cp "$TB_STATE" "$fixture/before"
    for args in "old 0:0:43 50 100 43" "$session 0:0:45 50 100 43" "$session 0:0:43 22 100 43"; do
        if thermal_bypass_limits $args >/dev/null; then exit 1; fi
        cmp "$fixture/before" "$TB_STATE"
    done
    sed 's/LIVE_LIMITS=1/LIVE_LIMITS=0/' "$fixture/before" > "$TB_STATE"
    if thermal_bypass_limits "$session" 0:0:43 50 100 43 >/dev/null; then exit 1; fi
    rm "$TB_STATE" "$TB_WARNING"
    if thermal_bypass_limits "$session" 0:0:43 50 100 43 >/dev/null; then exit 1; fi
    [ ! -e "$TB_STATE" ]
)
echo 'PASS live limits preserve the watchdog, warning and zones, reject stale edits and honor the new trip'

(
    TB_EVENT_PACKAGE=com.mekki.exynos2200
    _tbw_boot=fixture-boot; _tbw_birth=123; _tbw_sequence=0
    _tbw_bat_mc=0; _tbw_soc_mc=0; _tbw_skin=0
    _tbw_next_bat=50000; _tbw_next_soc=100000
    tb_signal_app() { echo event >> "$fixture/events"; }
    sample() {
        _tbw_bat=$1; _tbw_soc=$2
        tb_choose_trip
        [ -z "$_tbw_reason" ]
        tb_warn_if_hotter
    }
    sample 49900 90000
    [ ! -f "$TB_WARNING" ]
    sample 50000 95000
    sample 49900 99000
    sample 54900 99900
    [ "$_tbw_sequence" = 1 ]
    sample 55000 100000
    [ "$_tbw_sequence" = 2 ]
    case "$(tb_kv_get "$TB_WARNING" TEXT '')" in *55.0*100.0*) ;; *) exit 1 ;; esac
    sample 55000 105000
    sample 60000 104000
    sample 60000 105000
    [ "$_tbw_sequence" = 4 ]
    _tbw_skin=5
    sample 58000 97000
    [ "$_tbw_sequence" = 4 ]
    _tbw_sequence=0; _tbw_next_bat=50000; _tbw_next_soc=100000
    sample 46300 74000
    [ "$_tbw_sequence" = 1 ]
    _tbw_skin=0
    sample 44100 79000
    sample 44100 84000
    sample 49900 99900
    [ "$_tbw_sequence" = 1 ]
    sample 50000 99900
    sample 50000 100000
    [ "$_tbw_sequence" = 3 ]
    # With the app listening, only the set limits stop bypass, even at critical surface heat.
    _tbw_bat_mc=50000
    for heat in 4:46200 5:46500 6:49900; do
        _tbw_skin=${heat%:*}; _tbw_bat=${heat#*:}
        tb_choose_trip
        [ -z "$_tbw_reason" ]
    done
    _tbw_bat=50000; tb_choose_trip
    case "$_tbw_reason" in 'Battery reached 50.0°C'*) ;; *) exit 1 ;; esac
    # A lost reading for a set limit still stops it.
    _tbw_bat=0
    tb_choose_trip
    [ "$_tbw_reason" = 'Watchdog temperature unavailable' ]
    # Without the app, surface heat still stops it.
    TB_EVENT_PACKAGE=''; _tbw_bat_mc=48000; _tbw_bat=46500; _tbw_skin=5
    tb_choose_trip
    case "$_tbw_reason" in 'Android skin severity 5.'*) ;; *) exit 1 ;; esac
    _tbw_bat_mc=0
    tb_choose_trip
    [ -n "$_tbw_reason" ]
)
echo 'PASS independent warning thresholds, repeated readings, surface heat, and legacy callers'

(
    # Starting bypass follows the same rule. No watchdog runs here, so each apply ends restored and the
    # trip record shows whether surface heat refused it.
    tb_read_skin_status() { echo 4; }
    tb_read_battery_mc() { echo 46200; }
    tb_read_soc_max_mc() { echo 70000; }
    nohup() { return 1; }
    thermal_bypass_apply 1 0 0 1 1 50 0 0 45 com.mekki.exynos2200 >/dev/null 2>&1 || :
    if grep -q 'Android skin severity' "$TB_TRIP" 2>/dev/null; then exit 1; fi
    rm -f "$TB_TRIP"
    if thermal_bypass_apply 1 0 0 1 1 50 0 0 45 >/dev/null 2>&1; then exit 1; fi
    grep -q 'Android skin severity 4' "$TB_TRIP"
    [ "$(cat "$big")" = enabled ]
)
rm -f "$TB_TRIP"
echo 'PASS apply from the app ignores surface heat; a caller without the app is still refused'

(
    tb_signal_app() { :; }
    tb_stop_watchdog() { :; }
    nohup() { :; }
    tb_uptime_seconds() { echo "$clock"; }
    tb_read_skin_status() { echo 0; }
    token=fixture-boot:1234:123:1
    start_warning() {
        apply
        tb_write_state fixture-boot 1 1 0 0 1 1 0 0 1234 123 0 43 com.mekki.exynos2200
        printf 'TOKEN=%s\nTEXT=Hot\n' "$token" > "$TB_WARNING"
    }
    clock=10
    start_warning
    if thermal_warning_action stop old-token >/dev/null 2>&1; then exit 1; fi
    thermal_warning_action pause "$token" >/dev/null
    [ "$(cat "$big")" = enabled ] && [ ! -e "$TB_STATE" ]
    [ "$(tb_kv_get "$TB_PAUSE" DUE 0)" = 910 ]
    clock=909
    tb_resume_due "$token"
    [ -f "$TB_PAUSE" ] && [ ! -f "$TB_STATE" ]
    clock=910
    ( tb_read_battery_mc() { echo 51000; }; tb_resume_due "$token" )
    [ ! -f "$TB_PAUSE" ] && [ ! -f "$TB_STATE" ]
    case "$(tb_kv_get "$TB_TRIP" REASON '')" in *'still hot'*) ;; *) exit 1 ;; esac
    start_warning
    thermal_warning_action pause "$token" >/dev/null
    clock=1810
    ( tb_apply_locked() { echo "$*" > "$fixture/resumed"; tb_lock_release; }; tb_resume_due "$token" )
    [ "$(cat "$fixture/resumed")" = '1 0 0 1 1 0 0 0 43 com.mekki.exynos2200' ]
    thermal_warning_action stop "$token" >/dev/null
    tb_resume_due "$token"
    [ ! -f "$TB_PAUSE" ] && [ ! -f "$TB_STATE" ]
    start_warning
    thermal_warning_action stop "$token" >/dev/null
    [ "$(cat "$big")" = enabled ] && [ ! -e "$TB_STATE" ] && [ ! -e "$TB_PAUSE" ]
)
echo 'PASS session-bound pause, 900-second deadline, hot and cool expiry, and Stop'

(
    tb_wired_charger_online() { return 0; }
    echo Charging > "$POWER_SUPPLY_ROOT/battery/status"
    echo Good > "$POWER_SUPPLY_ROOT/battery/health"
    _tbw_cg_mc=45000; _tbw_cg_cooled=1; _tbw_bat=45000; _tbw_skin=0
    tb_charge_allowed
    # Only the battery limit gates the guard. Skin severity and hot charger thermistors must not.
    _tbw_skin=4
    for f in chg_temp dchg_temp usb_temp; do echo 600 > "$POWER_SUPPLY_ROOT/battery/$f"; done
    _tbw_bat=41200
    tb_charge_allowed
    _tbw_bat=45100; _tbw_skin=0
    if tb_charge_allowed; then exit 1; fi
    _tbw_bat=44000
    if tb_charge_allowed; then exit 1; fi
    _tbw_bat=43000
    tb_charge_allowed
    echo Overheat > "$POWER_SUPPLY_ROOT/battery/health"
    if tb_charge_allowed; then exit 1; fi
    echo Good > "$POWER_SUPPLY_ROOT/battery/health"
    echo Discharging > "$POWER_SUPPLY_ROOT/battery/status"
    if tb_charge_allowed; then exit 1; fi
)
echo 'PASS 45°C wired charging ceiling is the only gate (skin and charger heat ignored) and 43°C rearm'

(
    rm -f "$TB_PAUSE" "$TB_TRIP" "$TB_WARNING"
    _tbw_camera=1 _tls_aux=1 _tbw_bat=38000 _tbw_soc=63000 _tbw_skin=0
    _tbw_helper=$$ _tbw_pulse="$STATE_DIR/camera-test"
    for port in ac usb pd; do mkdir -p "$POWER_SUPPLY_ROOT/$port"; echo 0 > "$POWER_SUPPLY_ROOT/$port/online"; done
    mkdir -p "$POWER_SUPPLY_ROOT/wireless"
    echo 0 > "$POWER_SUPPLY_ROOT/wireless/online"
    echo Discharging > "$POWER_SUPPLY_ROOT/battery/status"
    tb_camera_tick
    [ -s "$_tbw_pulse" ]
    for bad in _tls_aux=0 _tbw_bat=40000 _tbw_soc=80000 _tbw_skin=1 _tbw_bat=0 _tbw_soc=0 _tbw_skin=-1; do
        (export "$bad"; tb_camera_tick; [ ! -e "$_tbw_pulse" ])
        tb_camera_tick
    done
    for f in "$TB_WARNING" "$TB_TRIP" "$TB_PAUSE"; do
        touch "$f"; tb_camera_tick; [ ! -e "$_tbw_pulse" ]
        rm "$f"; tb_camera_tick
    done
    echo 1 > "$POWER_SUPPLY_ROOT/wireless/online"
    tb_camera_tick; [ ! -e "$_tbw_pulse" ]
    echo 0 > "$POWER_SUPPLY_ROOT/wireless/online"
    echo Charging > "$POWER_SUPPLY_ROOT/battery/status"
    if tb_camera_cool; then exit 1; fi
    echo Discharging > "$POWER_SUPPLY_ROOT/battery/status"
    _tbw_helper=0 _tbw_last_cap=0
    echo 1536000 > "$UFCC_ROOT/cpufreq_max_limit"
    tb_camera_tick
    [ ! -e "$_tbw_pulse" ]
    echo 1152000 > "$UFCC_ROOT/cpufreq_max_limit"
    _tbw_camera=0
    tb_camera_tick
    [ ! -e "$_tbw_pulse" ]
)
echo 'PASS camera CPU permission follows fresh cooling, charger, alerts, device and selector'

(
    _tbw_camera=1 _tls_aux=1 _tbw_bat=38000 _tbw_soc=63000 _tbw_skin=0
    _tbw_boot=fixture _tls_pid=12 _tbw_birth=56 _tbw_last_cap=0 _tbw_helper=0
    _tbw_pulse=$STATE_DIR/camera-fixture
    PRIORITY_LAUNCH=$STATE_DIR/dummy.sh
    LOG=$STATE_DIR/camera-log
    priority_payload_valid() { return 0; }
    echo 'echo "$*"' > "$PRIORITY_LAUNCH"
    for cap in 768000 1152000 1344000 1920000 2208000 2515000; do
        echo "$cap" > "$UFCC_ROOT/cpufreq_max_limit"
        tb_camera_tick
        [ "$_tbw_helper" -gt 0 ] && [ -s "$_tbw_pulse" ] || exit 1
        wait "$_tbw_helper"
        tb_camera_tick
        [ "$_tbw_helper" = 0 ] && [ ! -e "$_tbw_pulse" ] || exit 1
    done
    [ "$(grep -Fxc 'com.mekki.exynos2200.worker.CameraCpuWorker fixture 12 56' "$LOG")" = 6 ]
)
echo 'PASS one camera helper launch per matching selector change'

# The backup never sees EOF, so it must check the watchdog itself and tolerate a slow one.
(
    TB_CGROUP_ROOT=$fixture/no-cgroup
    TB_CGROUP_V1_ROOTS=''
    TB_HEARTBEAT_SLICE_S=1
    TB_HEARTBEAT_MISSES=4
    tb_session() { echo fixture-boot:4242:99; }
    tb_restore_locked() { : > "$fixture/backup-restored"; }
    tb_signal_app() { :; }
    alive=$fixture/watchdog-alive; : > "$alive"
    tb_watchdog_alive() { [ "$1:$2" = 4242:99 ] && [ -f "$alive" ]; }
    run_backup() {
        rm -f "$fixture/backup-restored" "$fixture/hb" "$TB_TRIP"; mkfifo "$fixture/hb"
        exec 6<>"$fixture/hb"; rm -f "$fixture/hb"
        tb_charge_backup fixture-boot 4242 99 <&6 &
        backup=$!
    }
    # Tenths of a second from uptime; loop counts run short on a loaded phone. The 1 prefix stops 08
    # from being read as octal.
    tenths() { read -r _up _ < /proc/uptime; echo $(( ${_up%.*} * 10 + 1${_up#*.} / 10 - 10 )); }
    wait_restored() {
        started=$(tenths); waited=0
        while [ ! -e "$fixture/backup-restored" ] && [ "$waited" -lt "$1" ]; do
            sleep 0.1; waited=$(($(tenths) - started))
        done
        [ -e "$fixture/backup-restored" ]
    }
    run_backup
    printf 'ok\n' >&6
    sleep 3
    printf 'ok\n' >&6
    kill -0 "$backup"
    [ ! -e "$fixture/backup-restored" ]
    rm -f "$alive"
    wait_restored 60
    [ "$waited" -lt 50 ]
    wait "$backup"
    case "$(tb_kv_get "$TB_TRIP" REASON '')" in 'Watchdog died.'*) ;; *) exit 1 ;; esac
    : > "$alive"
    run_backup
    wait_restored 90
    [ "$waited" -ge 35 ]
    wait "$backup"
    case "$(tb_kv_get "$TB_TRIP" REASON '')" in 'Watchdog stopped responding.'*) ;; *) exit 1 ;; esac
    grep -q 'heartbeat missed' "$STATE_DIR/log"
    exec 6>&-
)
rm -f "$TB_TRIP"
echo 'PASS charging backup tolerates a slow live watchdog and restores quickly after it dies'

(
    grep -qx '0::/' "/proc/$$/cgroup" 2>/dev/null && exit 0
    mkdir -p "$fixture/cgroup"
    : > "$fixture/cgroup/cgroup.controllers"; : > "$fixture/cgroup/cgroup.procs"
    TB_CGROUP_ROOT=$fixture/cgroup
    TB_CGROUP_V1_ROOTS=''
    rm -f "$STATE_DIR/.charge-ready.99.4242"
    tb_session() { echo fixture-boot:4242:99; }
    tb_restore_locked() { :; }
    if tb_charge_backup fixture-boot 4242 99 </dev/null; then exit 1; fi
    [ ! -e "$STATE_DIR/.charge-ready.99.4242" ]
)
echo 'PASS charging backup refuses to run outside the root cgroup'

# One tick: beat first, sample skin every fourth tick while cool, lock only when the guard changes.
(
    trace=$fixture/wd-trace; : > "$trace"
    saved_test=$(cat "$POWER_SUPPLY_ROOT/battery/batt_temp_test")
    printf '%s\n' "$saved_test" > "$fixture/saved-test"
    TB_CGROUP_ROOT=$fixture/no-cgroup
    TB_CGROUP_V1_ROOTS=''
    mkdir -p "$POWER_SUPPLY_ROOT/ac"; echo 1 > "$POWER_SUPPLY_ROOT/ac/online"
    tb_watchdog_exit() { :; }
    tb_lock_acquire() { echo lock >> "$trace"; }
    tb_lock_release() { :; }
    tb_watchdog_config() { :; }
    tb_read_battery_mc() { echo "$bat"; }
    tb_read_soc_max_mc() { echo 60000; }
    tb_read_skin_status() { echo skin >> "$trace"; echo 0; }
    tb_choose_trip() { _tbw_reason=''; }
    tb_warn_if_hotter() { :; }
    tb_camera_supported() { return 1; }
    tb_start_charge_backup() { exec 6>>"$trace"; _tbw_backup=777; _tbw_backup_birth=1; }
    tb_watchdog_alive() { return 0; }
    tb_charge_allowed() { return 0; }
    tb_charging_guard_apply() {
        echo apply >> "$trace"
        printf 'fixture-boot|300\n' > "$TB_LRP"
        echo '32767 32767 32767 32767 32767 32767 350' > "$POWER_SUPPLY_ROOT/battery/batt_temp_test"
    }
    run_loop() {
        rm -f "$TB_LRP"; echo "$saved_test" > "$POWER_SUPPLY_ROOT/battery/batt_temp_test"; : > "$trace"
        ( ticks=0
          sleep() { echo tick >> "$trace"; ticks=$((ticks + 1)); [ "$ticks" -lt 8 ] || exit 0; }
          thermal_bypass_watchdog fixture-boot 0 0 1 45000 com.mekki.exynos2200 )
    }
    bat=38000; run_loop
    # Every skin read and lock comes after that tick's heartbeat.
    awk '/^tick$/ { beat=0; next } /^$/ { beat=1; next } /^(skin|lock)$/ && NR > 1 && !beat { bad=1 } END { exit bad }' \
        "$trace"
    [ "$(grep -c '^skin$' "$trace")" = 2 ]
    [ "$(grep -c '^lock$' "$trace")" = 2 ]
    [ "$(grep -c '^apply$' "$trace")" = 1 ]
    bat=43000; run_loop
    [ "$(grep -c '^skin$' "$trace")" = 8 ]
    # A foreign override is left alone, so it needs no lock.
    bat=38000; saved_test='32767 32767 32767 32767 32767 32767 315'; run_loop
    [ "$(grep -c '^lock$' "$trace")" = 1 ]
    [ "$(grep -c '^apply$' "$trace")" = 0 ]
    saved_test=$(sed -n 1p "$fixture/saved-test")
    echo "$saved_test" > "$POWER_SUPPLY_ROOT/battery/batt_temp_test"; rm -f "$TB_LRP" "$POWER_SUPPLY_ROOT/ac/online"
)
echo 'PASS watchdog beats before slow calls, paces skin reads while cool and stops per-tick locking'

# The thermal service may not answer right after a system_server restart.
(
    server=100
    tb_framework_birth() { echo "$server"; }
    tb_uptime_seconds() { echo 111; }
    reads=$fixture/skin-reads; : > "$reads"
    tb_read_skin_status() { echo x >> "$reads"; if [ "$(wc -l < "$reads")" -lt 3 ]; then echo -1; else echo 1; fi; }
    tb_read_battery_mc() { echo 38000; }
    tb_read_soc_max_mc() { echo 71000; }
    tb_watchdog_alive() { return 1; }
    sleep() { :; }
    apply
    tb_write_state fixture-boot 1 1 0 0 1 1 0 0 99999999 500 1 45 com.mekki.exynos2200
    server=10000
    tb_framework_handoff_allowed
    [ "$(wc -l < "$reads")" = 3 ]
    : > "$reads"; tb_read_skin_status() { echo x >> "$reads"; echo -1; }
    if tb_framework_handoff_allowed; then exit 1; fi
    [ "$(wc -l < "$reads")" = 3 ]
    [ "$TB_HANDOFF_REFUSED" = skin-unavailable ]
    thermal_bypass_reconcile >/dev/null
    grep -q 'handoff refused: skin-unavailable' "$STATE_DIR/log"
    [ "$(cat "$big")" = enabled ] && [ ! -e "$TB_STATE" ]
)
echo 'PASS framework handoff re-reads a starting thermal service and logs why it refused'

# A preset that turns bypass off records the reason, so no unexpected-stop alert fires.
(
    apply
    out=$(thermal_bypass_restore preset)
    [ "$(cat "$big")" = enabled ] && [ ! -e "$TB_STATE" ] && [ -f "$TB_TRIP" ]
    [ "$(tb_kv_get "$TB_TRIP" REASON '')" = 'Preset turned thermal bypass off.' ]
    printf '%s\n' "$out" | grep -Fq '"active":false'
    printf '%s\n' "$out" | grep -Fq '"trip_reason":"Preset turned thermal bypass off."'
    # A plain restore clears the trip record.
    thermal_bypass_restore >/dev/null
    [ ! -e "$TB_TRIP" ]
)
echo 'PASS preset restore records stop reason while plain restore clears it'

# A slow watchdog start gets time, and a failed one reports the reason.
(
    tb_read_skin_status() { echo 0; }
    tb_read_battery_mc() { echo 38000; }
    tb_read_soc_max_mc() { echo 70000; }
    # Ready after 45 ticks.
    ticks=0
    sleep() {
        ticks=$((ticks + 1))
        if [ "$ticks" = 45 ]; then
            printf 'fixture-boot:%s\n' "$_tba_wd_birth" > "$STATE_DIR/.thermal-watchdog-ready.$_tba_wd_pid"
        fi
    }
    tb_watchdog_alive() { return 0; }
    nohup() { :; }
    thermal_bypass_apply 1 0 0 1 1 48 100 0 43 com.mekki.exynos2200 >/dev/null
    [ "$ticks" = 45 ] && [ -f "$TB_STATE" ]
    thermal_bypass_restore >/dev/null

    sleep() { :; }
    rm -f "$fixture/err.txt"
    (
        tb_watchdog_alive() { kill -0 "$1" 2>/dev/null; }
        nohup() {
            exec sh -c 'printf "%s\n" "Watchdog could not enter the root cgroup." > "'"$STATE_DIR"'/.thermal-watchdog-err.$$"; exit 1'
        }
        if thermal_bypass_apply 1 0 0 1 1 48 100 0 43 com.mekki.exynos2200 >/dev/null 2>"$fixture/err.txt"; then exit 1; fi
    )
    grep -Fxq 'Watchdog could not enter the root cgroup.' "$fixture/err.txt"
    [ ! -f "$TB_STATE" ] && [ "$(cat "$big")" = enabled ]

    (
        tb_enter_root_cgroup() { return 1; }
        if (thermal_bypass_watchdog fixture-boot 48000 100000 0 43000 com.mekki.exynos2200); then exit 1; fi
    )
    found_err=$(cat "$STATE_DIR"/.thermal-watchdog-err.* 2>/dev/null | head -n 1)
    [ "$found_err" = 'Watchdog could not enter the root cgroup.' ]
    rm -f "$STATE_DIR"/.thermal-watchdog-err.*

    # A watchdog that never gets ready is killed and reported.
    TB_WATCHDOG_READY_WAIT=3
    sleep() { :; }
    killed=$fixture/killed-pid; rm -f "$killed"
    kill() { echo "$*" >> "$killed"; }
    tb_watchdog_alive() { return 0; }
    nohup() { :; }
    if thermal_bypass_apply 1 0 0 1 1 48 100 0 43 com.mekki.exynos2200 >/dev/null 2>"$fixture/timeout.txt"; then exit 1; fi
    grep -Fxq 'Thermal watchdog timed out before becoming ready.' "$fixture/timeout.txt"
    [ -s "$killed" ] && [ ! -f "$TB_STATE" ] && [ "$(cat "$big")" = enabled ]
)
echo 'PASS watchdog startup waits longer and reports exact failure reasons'

# Takeover waits for the new system_server and thermal HAL.
(
    TB_TAKEOVER_DELAYS='0 1 1 1'
    server=100
    skin=-1
    step=0
    sleep() {
        step=$((step + 1))
        [ "$step" -ge 1 ] && server=10000
        [ "$step" -ge 2 ] && skin=0
        :
    }
    tb_framework_birth() { [ -n "$server" ] && echo "$server"; }
    tb_uptime_seconds() { echo 111; }
    tb_read_skin_status() { echo "$skin"; }
    tb_read_battery_mc() { echo 38000; }
    tb_read_soc_max_mc() { echo 71000; }
    tb_watchdog_alive() { return 1; }
    tb_signal_app() { echo signaled >> "$fixture/takeover-signal"; }
    apply
    tb_write_state fixture-boot 1 1 0 0 1 1 48 105 99999999 500 1 45 com.mekki.exynos2200
    # Restarting (no pid), then a new system_server, then the HAL.
    server=''
    tb_apply_locked() {
        tb_write_state fixture-boot 1 1 0 0 1 1 48 105 99999997 10500 1 45 com.mekki.exynos2200
        tb_lock_release
    }
    thermal_bypass_framework_takeover
    [ "$(cat "$big")" = disabled ]
    [ "$(tb_kv_get "$TB_STATE" WATCHDOG_PID 0)" = 99999997 ]
    [ -s "$fixture/takeover-signal" ]

    # An unchanged framework restores stock at once.
    step=0; server=10500; skin=0
    tb_write_state fixture-boot 1 1 0 0 1 1 48 105 99999996 10501 0 43 com.mekki.exynos2200
    # Match server=10500.
    sed -i 's/^FRAMEWORK_BIRTH=.*/FRAMEWORK_BIRTH=10500/' "$TB_STATE"
    thermal_bypass_framework_takeover
    [ "$step" = 0 ]
    [ "$(cat "$big")" = enabled ] && [ ! -e "$TB_STATE" ] && [ -f "$TB_TRIP" ]
    rm -f "$TB_TRIP"
)
echo 'PASS module-side framework takeover waits for restart + HAL and restores immediately if unchanged'

# The backup withdraws the charging override and hands over during a framework restart.
(
    TB_CGROUP_ROOT=$fixture/no-cgroup
    TB_CGROUP_V1_ROOTS=''
    TB_HEARTBEAT_SLICE_S=1
    TB_HEARTBEAT_MISSES=4
    echo 100 > "$fixture/fw-server"
    tb_framework_birth() { cat "$fixture/fw-server"; }
    apply
    tb_write_state fixture-boot 1 1 0 0 1 1 48 105 4242 99 1 45 com.mekki.exynos2200
    alive=$fixture/fw-alive; : > "$alive"
    tb_watchdog_alive() { [ "$1:$2" = 4242:99 ] && [ -f "$alive" ]; }
    tb_charging_guard_restore() { echo cg-withdrawn > "$fixture/cg-withdrawn"; }
    thermal_bypass_framework_takeover() { echo handed-off > "$fixture/handed-off"; }
    rm -f "$fixture/cg-withdrawn" "$fixture/handed-off" "$fixture/fw-hb"
    mkfifo "$fixture/fw-hb"
    exec 6<>"$fixture/fw-hb"; rm -f "$fixture/fw-hb"
    tb_charge_backup fixture-boot 4242 99 <&6 &
    backup=$!
    echo 20000 > "$fixture/fw-server"
    rm -f "$alive"
    wait "$backup"
    exec 6>&-
    [ -f "$fixture/cg-withdrawn" ] && [ -f "$fixture/handed-off" ]
    thermal_bypass_restore >/dev/null
)
echo 'PASS charging backup withdraws LRP and hands off on framework restart'

# Without the charging guard, the handoff watcher starts the takeover.
(
    TB_CGROUP_ROOT=$fixture/no-cgroup
    TB_CGROUP_V1_ROOTS=''
    TB_HANDOFF_WATCHER_SLICE_S=1
    apply
    tb_write_state fixture-boot 1 1 0 0 1 1 48 105 4243 99 0 43 com.mekki.exynos2200
    tb_watchdog_alive() { return 1; }
    thermal_bypass_framework_takeover() { echo watcher-takeover > "$fixture/watcher-takeover"; }
    rm -f "$fixture/watcher-takeover"
    tb_handoff_watcher fixture-boot 4243 99
    [ -f "$fixture/watcher-takeover" ]
    thermal_bypass_restore >/dev/null
)
echo 'PASS handoff watcher triggers framework takeover when charging guard is off'

# Root cgroups: v2, every v1 hierarchy and oom_score_adj.
(
    cg2=$fixture/cg-v2
    dev=$fixture/cg-dev
    proc=$fixture/cg-proc
    mkdir -p "$cg2" "$proc/4242"
    : > "$cg2/cgroup.controllers"
    : > "$cg2/cgroup.procs"
    v1_roots=''
    for name in acct freezer cpuctl cpuset blkio; do
        mkdir -p "$dev/$name"
        : > "$dev/$name/cgroup.procs"
        v1_roots="$v1_roots $dev/$name"
    done
    TB_CGROUP_ROOT=$cg2
    TB_CGROUP_V1_ROOTS=${v1_roots# }
    TB_PROC_ROOT=$proc
    TB_OOM_SCORE_ADJ=-1000
    echo 200 > "$proc/4242/oom_score_adj"
    printf '5:freezer:/\n4:cpuset:/\n3:cpuacct:/\n2:cpu:/\n1:blkio:/\n0::/\n' > "$proc/4242/cgroup"
    tb_enter_root_cgroup 4242
    [ "$(cat "$cg2/cgroup.procs")" = 4242 ]
    for name in acct freezer cpuctl cpuset blkio; do
        [ "$(cat "$dev/$name/cgroup.procs")" = 4242 ]
    done
    [ "$(cat "$proc/4242/oom_score_adj")" = -1000 ]

    printf '5:freezer:/\n4:cpuset:/\n3:cpuacct:/\n2:cpu:/\n1:blkio:/\n0::/apps/uid_10357/pid_4242\n' > "$proc/4242/cgroup"
    if tb_enter_root_cgroup 4242; then exit 1; fi
    for bad_line in \
        '5:freezer:/frozen' \
        '4:cpuset:/moderate' \
        '3:cpuacct:/uid_10357' \
        '2:cpu:/background' \
        '1:blkio:/background' \
        '2:cpu,cpuacct:/background'; do
        printf '%s\n0::/\n' "$bad_line" > "$proc/4242/cgroup"
        if tb_enter_root_cgroup 4242; then exit 1; fi
    done
    printf '5:freezer:/\n4:cpuset:/\n2:cpu,cpuacct:/\n1:blkio:/\n0::/\n' > "$proc/4242/cgroup"
    tb_enter_root_cgroup 4242

    # An unreadable cgroup file fails closed.
    rm -f "$proc/4242/cgroup"
    if tb_enter_root_cgroup 4242; then exit 1; fi

    # The backup refuses to start if a v1 hierarchy is not at root, even when v2 is.
    mkdir -p "$proc/$$"
    printf '5:freezer:/frozen\n4:cpuset:/\n3:cpuacct:/\n2:cpu:/\n1:blkio:/\n0::/\n' > "$proc/$$/cgroup"
    rm -f "$STATE_DIR/.charge-ready.99.4242"
    tb_session() { echo fixture-boot:4242:99; }
    tb_restore_locked() { :; }
    if tb_charge_backup fixture-boot 4242 99 </dev/null; then exit 1; fi
    [ ! -e "$STATE_DIR/.charge-ready.99.4242" ]
)
echo 'PASS tb_enter_root_cgroup escapes cgroup v2, all v1 hierarchies, and sets oom_score_adj'

# Detached helpers use setsid when available.
(
    fake_bin=$fixture/bin
    mkdir -p "$fake_bin"
    printf '#!/bin/sh\nexec "$@"\n' > "$fake_bin/fake-setsid"
    chmod +x "$fake_bin/fake-setsid"
    TB_SETSID="$fake_bin/fake-setsid"
    launches=$fixture/launches
    : > "$launches"
    nohup() { printf '%s\n' "$*" >> "$launches"; }

    # Watchdog
    tb_read_skin_status() { echo 0; }
    tb_read_battery_mc() { echo 38000; }
    tb_read_soc_max_mc() { echo 70000; }
    tb_watchdog_alive() { return 0; }
    sleep() {
        printf 'fixture-boot:%s\n' "$_tba_wd_birth" > "$STATE_DIR/.thermal-watchdog-ready.$_tba_wd_pid"
    }
    thermal_bypass_apply 1 0 0 1 1 48 100 0 43 com.mekki.exynos2200 >/dev/null
    grep -Fq "$TB_SETSID /system/bin/sh" "$launches"
    grep -Fq 'thermal-bypass-watchdog' "$launches"

    # Charging backup
    : > "$launches"
    _tbw_boot=fixture-boot _tbw_birth=123 TB_BACKUP_READY_WAIT=1
    sleep() { :; }
    tb_start_charge_backup || :
    exec 6>&-
    grep -Fq "$TB_SETSID /system/bin/sh" "$launches"
    grep -Fq 'charge-backup' "$launches"

    # Handoff watcher
    : > "$launches"
    tb_start_handoff_watcher
    wait
    grep -Fq "$TB_SETSID /system/bin/sh" "$launches"
    grep -Fq 'handoff-watcher' "$launches"

    # Pause waiter
    : > "$launches"
    tb_signal_app() { :; }
    tb_stop_watchdog() { :; }
    tb_uptime_seconds() { echo 100; }
    token=fixture-boot:1234:123:1
    tb_write_state fixture-boot 1 1 0 0 1 1 0 0 1234 123 0 43 com.mekki.exynos2200
    printf 'TOKEN=%s\nTEXT=Hot\n' "$token" > "$TB_WARNING"
    thermal_warning_action pause "$token" >/dev/null
    wait
    grep -Fq "$TB_SETSID /system/bin/sh" "$launches"
    grep -Fq 'wait-pause' "$launches"

    # Without setsid
    : > "$launches"
    TB_SETSID=''
    tb_start_handoff_watcher
    wait
    case "$(cat "$launches")" in
        '/system/bin/sh '*'handoff-watcher'*) ;;
        *) exit 1 ;;
    esac

    : > "$fixture/wait-pause-cg"
    tb_enter_root_cgroup() { echo "$1" > "$fixture/wait-pause-cg"; }
    tb_pause_current() { return 1; }
    tb_wait_pause "$token"
    [ "$(cat "$fixture/wait-pause-cg")" = "$$" ]

    # setsid detaches the session without changing the child PID.
    if command -v setsid >/dev/null 2>&1; then
        unset -f nohup
        parent_sid=$(awk '{print $6}' "/proc/$$/stat")
        child_info=$fixture/setsid-child
        nohup setsid sh -c 'printf "%s %s %s\n" "$$" "$(awk "{print \$5}" "/proc/$$/stat")" "$(awk "{print \$6}" "/proc/$$/stat")" > "'"$child_info"'"' </dev/null >/dev/null 2>&1 &
        bg_pid=$!
        wait "$bg_pid"
        read -r c_pid c_pgrp c_sid < "$child_info"
        [ "$c_pid" = "$bg_pid" ] && [ "$c_pgrp" = "$c_pid" ] && [ "$c_sid" = "$c_pid" ] && [ "$c_sid" != "$parent_sid" ]
    fi
    rm -f "$TB_PAUSE" "$TB_WARNING" "$TB_TRIP" "$TB_STATE"
)
echo 'PASS detached helpers use setsid with same-PID session isolation and wait-pause escapes cgroups'

# Two passes: zones sharing a cooling device must all be off before its vote is cleared.
(
    tz_root=$fixture/shared-cdev-tz
    mkdir -p "$tz_root/thermal_zone0/cdev0" "$tz_root/thermal_zone1/cdev0" "$tz_root/shared_cdev"
    echo BIG > "$tz_root/thermal_zone0/type"
    echo enabled > "$tz_root/thermal_zone0/mode"
    echo MID > "$tz_root/thermal_zone1/type"
    echo enabled > "$tz_root/thermal_zone1/mode"
    echo thermal-cpufreq-1 > "$tz_root/shared_cdev/type"
    echo 3 > "$tz_root/shared_cdev/cur_state"
    rm -rf "$tz_root/thermal_zone0/cdev0" "$tz_root/thermal_zone1/cdev0"
    ln -s "$tz_root/shared_cdev" "$tz_root/thermal_zone0/cdev0"
    ln -s "$tz_root/shared_cdev" "$tz_root/thermal_zone1/cdev0"
    THERMAL_ZONE_ROOT=$tz_root
    # An enabled sibling votes again if the shared device is cleared too early.
    tb_write_node() {
        _twn_path=$1; _twn_val=$2
        [ -w "$_twn_path" ] || return 1
        case "$_twn_path" in
            */cdev0/cur_state)
                if [ "$(rd "$tz_root/thermal_zone1/mode")" = enabled ]; then
                    printf '2\n' > "$_twn_path"
                    return 0
                fi
                ;;
        esac
        printf '%s\n' "$_twn_val" > "$_twn_path"
    }
    tb_apply_tmu_layer cpu_tmu 1
    [ "$(rd "$tz_root/thermal_zone0/mode")" = disabled ]
    [ "$(rd "$tz_root/thermal_zone1/mode")" = disabled ]
    [ "$(rd "$tz_root/shared_cdev/cur_state")" = 0 ]

    # A kworker in flight votes once more; the retry clears it.
    echo 4 > "$tz_root/shared_cdev/cur_state"
    bounces=$fixture/cdev-bounces; rm -f "$bounces"
    sleep() { :; }
    tb_write_node() {
        _twn_path=$1; _twn_val=$2
        [ -w "$_twn_path" ] || return 1
        if [ ! -e "$bounces" ]; then
            : > "$bounces"
            printf '1\n' > "$_twn_path"
            return 0
        fi
        printf '%s\n' "$_twn_val" > "$_twn_path"
    }
    tb_clear_cdev_for_zone "$tz_root/thermal_zone0"
    [ "$(rd "$tz_root/shared_cdev/cur_state")" = 0 ]
)
echo 'PASS two-pass TMU disable and cdev retry avoid shared cooling-device race'

# The heartbeat FIFO stays off stdin and "ok\n" may be split by a timeout.
(
    TB_CGROUP_ROOT=$fixture/no-cgroup
    TB_CGROUP_V1_ROOTS=''
    TB_HEARTBEAT_SLICE_S=1
    TB_HEARTBEAT_MISSES=4
    pipe=$fixture/charge-split-pipe
    mkfifo "$pipe"
    exec 6<>"$pipe"
    rm -f "$pipe"
    tb_session() { echo fixture-boot:4242:99; }
    tb_watchdog_alive() {
        # Helper stdin is /dev/null, so it cannot take queued heartbeat bytes.
        _stolen=''
        IFS= read -r -t 0.05 _stolen || :
        [ -z "$_stolen" ] || echo "$_stolen" > "$fixture/stolen-stdin"
        return 0
    }
    tb_restore_locked() { : > "$fixture/split-restored"; return 0; }
    tb_signal_app() { :; }
    rm -f "$fixture/stolen-stdin" "$fixture/split-restored" "$TB_TRIP"
    : > "$STATE_DIR/log"
    tb_charge_backup fixture-boot 4242 99 <&6 &
    backup=$!
    ready_wait=0
    while [ ! -s "$STATE_DIR/.charge-ready.99.4242" ] && [ "$ready_wait" -lt 40 ]; do
        sleep 0.05; ready_wait=$((ready_wait + 1))
    done
    [ -s "$STATE_DIR/.charge-ready.99.4242" ]
    rm -f "$STATE_DIR/.charge-ready.99.4242"
    # "o", timeout, "k\n".
    printf 'o' >&6
    sleep 1.3
    printf 'k\n' >&6
    sleep 0.3
    kill -0 "$backup"
    [ ! -e "$fixture/split-restored" ]
    [ ! -e "$fixture/stolen-stdin" ]
    # An unexpected payload still trips and is logged.
    printf 'bad\n' >&6
    wait "$backup"
    [ -e "$fixture/split-restored" ]
    grep -Fq 'unexpected heartbeat (bad)' "$STATE_DIR/log"
    exec 6>&-
)
rm -f "$TB_TRIP"
echo 'PASS charging backup isolates FIFO stdin, handles split heartbeat, and logs bad payloads'

# A one-byte beat cannot be split, and quick EINTR returns do not use up the budget.
(
    TB_CGROUP_ROOT=$fixture/no-cgroup
    TB_CGROUP_V1_ROOTS=''
    TB_HEARTBEAT_SLICE_S=1
    TB_HEARTBEAT_MISSES=3
    pipe=$fixture/charge-1byte-pipe
    mkfifo "$pipe"
    exec 6<>"$pipe"
    rm -f "$pipe"
    tb_session() { echo fixture-boot:4242:99; }
    tb_watchdog_alive() { return 0; }
    tb_restore_locked() { : > "$fixture/onebyte-restored"; return 0; }
    tb_signal_app() { :; }
    rm -f "$fixture/onebyte-restored" "$TB_TRIP"
    : > "$STATE_DIR/log"
    _tbw_backup=1
    beat_hex=$(tb_beat 6>&1 | od -An -tx1 | tr -d ' \n')
    [ "$beat_hex" = 0a ]
    tb_charge_backup fixture-boot 4242 99 <&6 &
    backup=$!
    ready_wait=0
    while [ ! -s "$STATE_DIR/.charge-ready.99.4242" ] && [ "$ready_wait" -lt 40 ]; do
        sleep 0.05; ready_wait=$((ready_wait + 1))
    done
    [ -s "$STATE_DIR/.charge-ready.99.4242" ]
    rm -f "$STATE_DIR/.charge-ready.99.4242"
    for _i in 1 2 3 4 5; do
        tb_beat
        kill -CONT "$backup" 2>/dev/null || :
        sleep 0.4
    done
    kill -0 "$backup"
    [ ! -e "$fixture/onebyte-restored" ]
    printf 'k\n' >&6
    wait "$backup"
    [ -e "$fixture/onebyte-restored" ]
    grep -Fq 'unexpected heartbeat (k)' "$STATE_DIR/log"
    exec 6>&-
)
rm -f "$TB_TRIP"
echo 'PASS single-byte heartbeat survives signal bursts while rejecting unexpected payloads'

# Snapdragon 8 Gen 2 zone names and trips, as read on an S23 Ultra.
(
    sd=$fixture/snapdragon
    THERMAL_ZONE_ROOT=$sd/zones UFCC_ROOT=$sd/cflm SGPU_ROOT=$sd/gpu SEC_PM_ROOT=$sd/none KGSL_ROOT=$sd/kgsl
    STATE_DIR=$sd/state
    for name in STATE ORIG TRIP LRP WARNING PAUSE; do eval "TB_$name=\$STATE_DIR/$name"; done
    TB_LOCK=$STATE_DIR/lock TB_SOC_ZONES=''
    mkdir -p "$THERMAL_ZONE_ROOT" "$UFCC_ROOT" "$SGPU_ROOT" "$KGSL_ROOT" "$STATE_DIR"
    n=0
    sd_zone() { # type mode temp [cdev trip-millidegrees]...
        z=$THERMAL_ZONE_ROOT/thermal_zone$n; n=$((n + 1)); mkdir "$z"
        echo "$1" > "$z/type"; echo "$2" > "$z/mode"; echo "$3" > "$z/temp"; shift 3; c=0
        while [ "$#" -ge 2 ]; do
            mkdir -p "$sd/cdev/$1"; echo "$1" > "$sd/cdev/$1/type"
            [ -f "$sd/cdev/$1/cur_state" ] || echo 0 > "$sd/cdev/$1/cur_state"
            ln -s "$sd/cdev/$1" "$z/cdev$c"; echo "$c" > "$z/cdev${c}_trip_point"; echo "$2" > "$z/trip_point_${c}_temp"
            c=$((c + 1)); shift 2
        done
    }
    gpu_cdev=devfreq-3d00000.qcom,kgsl-3d0
    sd_zone cpu-1-5 enabled 61000 thermal-pause-20 108000 cpu-hotplug5 110000
    sd_zone cpuss-0 enabled 62000
    sd_zone gpuss-0 enabled 96000 "$gpu_cdev" 95000
    sd_zone nspss-0 enabled 60000 cdsp 95000
    sd_zone ddr enabled 50000 cpufreq-cpu3 90000 cpufreq-cpu7 90000
    sd_zone pm8550-bcl-lvl0 enabled 0 thermal-pause-38 1 "$gpu_cdev" 1
    sd_zone xo-therm enabled 35000 thermal-pause-F8 78000 "$gpu_cdev" 78000
    sd_zone pm8550b_tz disabled 0
    sd_zone battery enabled 33000
    mode_of() { for z in "$THERMAL_ZONE_ROOT"/*; do [ "$(cat "$z/type")" != "$1" ] || cat "$z/mode"; done; }
    echo 2726400 > "$UFCC_ROOT/cpufreq_max_limit"
    echo '719 680 615 124 ' > "$SGPU_ROOT/gpu_freq_table"; echo 615 > "$SGPU_ROOT/gpu_max_clock"

    status=$(thermal_bypass_status)
    case "$status" in
        *'"layers":{"cpu_tmu":true,"gpu_tmu":true,"aux_tmu":true,"direct_limits":true,"charging_guard":false}'*) ;;
        *) echo "$status"; exit 81 ;;
    esac
    case "$status" in *'"orphaned_disabled_zones":[]'*) ;; *) exit 82 ;; esac

    echo 4 > "$sd/cdev/$gpu_cdev/cur_state"
    thermal_bypass_apply 1 1 0 1 0 48 100 1 43 >/dev/null
    for name in cpu-1-5 cpuss-0 gpuss-0; do [ "$(mode_of $name)" = disabled ] || exit 83; done
    for name in nspss-0 ddr pm8550-bcl-lvl0 xo-therm battery; do [ "$(mode_of $name)" = enabled ] || exit 84; done
    [ "$(cat "$sd/cdev/$gpu_cdev/cur_state")" = 0 ] || exit 85
    [ "$(cat "$UFCC_ROOT/cpufreq_max_limit")" = -1 ] && [ "$(cat "$SGPU_ROOT/gpu_max_clock")" = 719 ] || exit 86
    grep -q '^CHARGING_GUARD=0' "$TB_STATE" || exit 87
    thermal_bypass_restore >/dev/null
    for name in cpu-1-5 cpuss-0 gpuss-0; do [ "$(mode_of $name)" = enabled ] || exit 88; done
    [ "$(mode_of pm8550b_tz)" = disabled ] || exit 89
    # A released HyPer limit has its own owner. Never write the old value back.
    [ "$(cat "$UFCC_ROOT/cpufreq_max_limit")" = -1 ] || exit 90

    # Battery protection holds the GPU: its vote stays and is not reported as stuck.
    for z in "$THERMAL_ZONE_ROOT"/*; do [ "$(cat "$z/type")" != pm8550-bcl-lvl0 ] || echo 1 > "$z/temp"; done
    echo 3 > "$sd/cdev/$gpu_cdev/cur_state"
    thermal_bypass_apply 0 1 0 0 0 48 100 0 43 > "$sd/out"
    [ "$(cat "$sd/cdev/$gpu_cdev/cur_state")" = 3 ] || exit 91
    grep -q '"stuck_cdevs":\[\]' "$sd/out" || exit 92
    thermal_bypass_restore >/dev/null

    tb_cache_soc_zones
    [ "$(tb_read_soc_max_mc)" = 96000 ] || exit 93
)
echo 'PASS Snapdragon layers leave battery, power, memory and board protection alone'
