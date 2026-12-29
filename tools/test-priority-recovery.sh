#!/bin/sh
# Runs the real recovery transaction around a slow read of Samsung's requests.
set -eu
scripts=$(CDPATH='' cd "$(dirname "$0")/../ksu_module/exynos2200_perf/system/bin" && pwd)
. "$scripts/exynos2200-frequency-recovery.sh"
state=$(mktemp -d)
trap 'rm -rf "$state"' EXIT
TX=$state/request; PROC_ROOT=$state/proc; MANAGED=$state/managed
mkdir "$TX" "$PROC_ROOT"
TXID=framework-test; REV=17
boot=00000000-0000-0000-0000-000000000001
worker=00000000-0000-0000-0000-000000000002
printf 'schema=1\noperation=%s\nrevision=%s\nboot=%s\nworker_session=%s\npid=123\nbirth=456\n' \
    "$TXID" "$REV" "$boot" "$worker" > "$TX/frequency-recovery.v1"
echo '100.0 50.0' > "$PROC_ROOT/uptime"
echo 110000 > "$TX/recovery-deadline"
echo 'config' > "$MANAGED"; cp "$MANAGED" "$TX/recovery-managed.v1"
priority_field() { sed -n "s/^$2=//p" "$1"; }
priority_uuid_valid() { [ "$1" = "$boot" ] || [ "$1" = "$worker" ]; }
priority_number_valid() { case "$1" in ''|*[!0-9]*) return 1;; *) return 0;; esac; }
boot_id() { echo "$boot"; }
frequency_recovery_battery_requirement() { :; }
frequency_owner() { FW_PID=123; FW_BIRTH=456; }
priority_birth() { return 1; }
frequency_recover_exited() { FREQUENCY_HELPER_EXIT=$read_exit; [ "$read_exit" = 0 ]; }
frequency_recovery_start() { echo started >> "$state/starts"; }
managed_receipt() { echo "$1 $2" > "$state/receipt"; }
for read_exit in 75 124; do
    frequency_recovery_reconcile
    [ ! -e "$state/starts" ] && [ ! -e "$state/receipt" ]
done
read_exit=0; frequency_recovery_reconcile
[ "$(cat "$state/starts")" = started ]
read_exit=2; frequency_recovery_reconcile
case "$(cat "$state/receipt")" in UNCERTAIN*) ;; *) exit 1;; esac
read_exit=75; echo '111.0 51.0' > "$PROC_ROOT/uptime"
frequency_recovery_reconcile
case "$(cat "$state/receipt")" in *'too long to list'*) ;; *) exit 1;; esac
[ "$(wc -l < "$state/starts")" -eq 1 ]
echo 'PASS temporary timeouts retry, replacement requires a successful proof, and recovery stays bounded'

(
    STATE_DIR=$state
    mkdir -p "$state/frequency-sessions/$worker" "$state/requests"
    echo 'observed_ms=110000' > "$state/frequency-sessions/$worker/framework-ended.v1"
    frequency_service_recovery_lock() { return 0; }
    release_lock() { :; }
    frequency_service_worker_current() { return 0; }
    frequency_hyper_replacement_ready() { return 0; }
    frequency_atomic() { cat > "$1"; }
    managed_get() { echo 17; }
    managed_reconcile() { :; }
    thermal_bypass_framework_takeover() { echo takeover >> "$state/tb-takeover"; }
    notify_recovery_failure() { echo "$*" >> "$state/alerts"; }
    log_msg() { echo "$*" >> "$state/log"; }
    managed_request() {
        mkdir "$state/requests/$1"
        touch "$state/requests/$1/frequency-recovery.v1"
        echo "$1" >> "$state/submissions"
    }
    attempts=0
    sleep() { attempts=$((attempts + 1)); }
    timeout() { [ "$attempts" -ge "$ready_after" ] && echo 'Service CustomFrequencyManagerService: found'; }
    ready_after=100
    if frequency_service_recovery_wait "$boot" "$worker" 123 456; then exit 1; fi
    [ ! -e "$state/frequency-framework-recovery.v1" ]
    [ ! -e "$state/frequency-sessions/$worker/framework-recovery-started.v1" ]
    [ ! -e "$state/tb-takeover" ]
    [ "$(wc -l < "$state/alerts")" -eq 1 ]
    attempts=0
    ready_after=11
    frequency_service_recovery_wait "$boot" "$worker" 123 456
    [ "$(cat "$state/submissions")" = "framework-$worker" ]
    [ -s "$state/frequency-framework-recovery.v1" ]
    [ "$(wc -l < "$state/tb-takeover")" -eq 1 ]
    if frequency_service_recovery_wait "$boot" "$worker" 123 456; then exit 1; fi
    [ "$(wc -l < "$state/submissions")" -eq 1 ]
    [ "$(wc -l < "$state/tb-takeover")" -eq 1 ]

    # A second failure within 60 s of a recovery used to leave priority off.
    again() {
        rm -rf "$state/frequency-sessions/$worker/framework-recovery-started.v1" "$state/requests" "$state/submissions" "$state/waited"
        mkdir "$state/requests"; echo "$1.0 1.0" > "$PROC_ROOT/uptime"; ready_after=0; attempts=0
    }
    last() { printf 'schema=1\nboot=%s\nobserved_ms=%s\n' "$1" "$2" > "$state/frequency-framework-recovery.v1"; }
    sleep() { attempts=$((attempts + 1)); clock=$((clock + $1)); echo "$clock.0 1.0" > "$PROC_ROOT/uptime"; echo "$1" >> "$state/waited"; }
    clock=200; again 200; last "$boot" 188000
    frequency_service_recovery_wait "$boot" "$worker" 123 456
    [ "$(wc -l < "$state/submissions")" -eq 1 ] && [ "$clock" -ge 248 ] && [ "$clock" -lt 260 ]
    # A record from another boot, or one blanked by a forced reset, never delays recovery.
    clock=300; again 300; last "$worker" 299000
    frequency_service_recovery_wait "$boot" "$worker" 123 456
    [ "$(wc -l < "$state/submissions")" -eq 1 ] && [ ! -e "$state/waited" ]
    clock=400; again 400; head -c 179 /dev/zero > "$state/frequency-framework-recovery.v1"
    frequency_service_recovery_wait "$boot" "$worker" 123 456
    [ "$(wc -l < "$state/submissions")" -eq 1 ] && [ ! -e "$state/waited" ]
    # A phone that slept through the event recovers once it wakes.
    clock=90000; again 90000; last "$boot" 500000
    frequency_service_recovery_wait "$boot" "$worker" 123 456
    [ "$(wc -l < "$state/submissions")" -eq 1 ]
    # Leaving without a submission is always logged.
    again 90100; frequency_service_worker_current() { return 1; }
    if frequency_service_recovery_wait "$boot" "$worker" 123 456; then exit 1; fi
    [ ! -e "$state/submissions" ] && grep -q 'already replaced or stopped' "$state/log"
)
echo 'PASS slow Samsung service, failure alert, one submission, and a second failure inside a minute still recovers'

# A slow cold helper must finish instead of being killed and retried until the deadline.
(
    . "$scripts/exynos2200-frequency-priority.sh"
    PRIORITY_LAUNCH=$state/launch.sh; FREQUENCY_MAIN=main
    printf 'echo helper-ok\n' > "$PRIORITY_LAUNCH"
    helper_runtime=7
    timeout() { _t=$1; shift; [ "$_t" -ge "$helper_runtime" ] || return 124; "$@"; }
    frequency_read_helper recovery all recover-all 2>/dev/null
    [ "$FREQUENCY_HELPER_OUTPUT" = helper-ok ]
    # Each re-entry covers the helper plus a full lock wait.
    [ "$FREQUENCY_RECOVERY_REQUEST_TIMEOUT" -ge $((FREQUENCY_HELPER_TIMEOUT + 4)) ]
)
echo 'PASS slow ART helper completes within its bounded budget'

# Polling a receipt never waits for the lock that the background recovery holds.
(
    STATE_DIR=$state/lockfree; mkdir -p "$STATE_DIR"
    . "$scripts/exynos2200-managed.sh"
    managed_guard() { return 0; }
    acquire_lock() { echo attempt >> "$state/lock-attempts"; return 1; }
    frequency_recovery_result() { echo '{"result":"PENDING"}'; }
    out=$(managed_main frequency-recovery-result tx-1)
    [ "$out" = '{"result":"PENDING"}' ]
    [ ! -e "$state/lock-attempts" ]
)
echo 'PASS recovery result is read without the controller lock'

# Pending replies name the recovery stage.
(
    . "$scripts/exynos2200-frequency-priority.sh"
    JOURNAL=$state/journal; STATE_DIR=$state/stage-state
    TXID=framework-stage; TX=$JOURNAL/$TXID
    mkdir -p "$TX" "$STATE_DIR/frequency-sessions/$worker"
    printf 'schema=1\noperation=%s\nrevision=17\nboot=%s\nworker_session=%s\npid=123\nbirth=456\n' \
        "$TXID" "$boot" "$worker" > "$TX/frequency-recovery.v1"
    echo 17 > "$TX/revision"
    old_alive=0
    priority_birth() { [ "$old_alive" = 1 ] && [ "$1" = 123 ] && echo 456; }
    stage() { frequency_recovery_result "$TXID" | sed -n 's/.*"stage":"\([a-z-]*\)".*/\1/p'; }
    [ "$(stage)" = verifying ]
    frequency_recovery_result "$TXID" | grep -q '"result":"PENDING"'
    cp "$TX/frequency-recovery.v1" "$STATE_DIR/frequency-sessions/$worker/retire.v1"; old_alive=1
    [ "$(stage)" = retiring ]
    old_alive=0; : > "$TX/recovery-read-timeout"
    [ "$(stage)" = verifying-busy ]
    : > "$TX/recovery-started.v1"
    [ "$(stage)" = confirming ]
    echo '{"schema":1,"result":"APPLIED"}' > "$TX/receipt.json"
    [ "$(frequency_recovery_result "$TXID")" = '{"schema":1,"result":"APPLIED"}' ]
)
echo 'PASS pending recovery replies report verifying, retiring, busy and confirming stages'

# A lane saved on an earlier boot must not block recovery of this boot's lanes.
(
    STATE_DIR=$state/prior-boot; mkdir -p "$STATE_DIR"
    . "$scripts/exynos2200-gpu-priority.sh"
    . "$scripts/exynos2200-frequency-priority.sh"
    . "$scripts/exynos2200-managed.sh"
    . "$scripts/exynos2200-frequency-recovery.sh"
    cur=00000000-0000-0000-0000-0000000000c1; old=00000000-0000-0000-0000-0000000000b0
    w=00000000-0000-0000-0000-0000000000a1; oldw=00000000-0000-0000-0000-0000000000a0
    gs=00000000-0000-0000-0000-0000000000d1; cs=00000000-0000-0000-0000-0000000000d2
    ls=00000000-0000-0000-0000-0000000000d3; fresh=00000000-0000-0000-0000-0000000000e1
    boot_id() { echo "$cur"; }
    ORIGIN=app; _mq_boot_fenced=1
    priority_payload_valid() { :; }
    frequency_legacy_clear() { :; }
    frequency_owner() { FW_PID=123; FW_BIRTH=456; FW_FILE=$STATE_DIR/owner; }
    priority_birth() { [ "$1" = 123 ] && return 1; echo 789; }
    frequency_caps_cached_check() { :; }
    battery_required=0
    frequency_recovery_battery_requirement() { FQ_BATTERY_REQUIRED=$battery_required; FQ_BATTERY_ID=; }
    managed_sync() { :; }
    battery_rebind_priorities() { :; }
    lanes() {
        printf 'FREQUENCY_WORKER_BOOT=%s\nFREQUENCY_WORKER_SESSION=%s\n' "$cur" "$w"
        if [ "$1" = with-current ]; then
            printf 'GPU_PRIORITY_SCHEMA=1\nGPU_PRIORITY_BOOT=%s\nGPU_PRIORITY_SESSION=%s\nGPU_PRIORITY_OPERATION=app-1\nGPU_PRIORITY_REVISION=431\nGPU_PRIORITY_ENABLED=1\nGPU_PRIORITY_MAX_KHZ=1210000\nFREQUENCY_GPU_WORKER_SESSION=%s\nFREQUENCY_GPU_SESSION=%s\n' "$cur" "$gs" "$w" "$gs"
            printf 'CPU_PRIORITY_SCHEMA=1\nCPU_PRIORITY_BOOT=%s\nCPU_PRIORITY_SESSION=%s\nCPU_PRIORITY_OPERATION=app-2\nCPU_PRIORITY_REVISION=432\nCPU_PRIORITY_ENABLED=1\nCPU_PRIORITY_MAX_KHZ=2803000\nFREQUENCY_CPU_WORKER_SESSION=%s\nFREQUENCY_CPU_SESSION=%s\n' "$cur" "$cs" "$w" "$cs"
        fi
        printf 'LITTLE_HEADROOM_SCHEMA=1\nLITTLE_HEADROOM_BOOT=%s\nLITTLE_HEADROOM_SESSION=%s\nLITTLE_HEADROOM_OPERATION=app-0\nLITTLE_HEADROOM_REVISION=383\nLITTLE_HEADROOM_ENABLED=%s\nLITTLE_HEADROOM_MAX_KHZ=0\nFREQUENCY_LITTLE_WORKER_SESSION=%s\nFREQUENCY_LITTLE_SESSION=%s\n' "$2" "$ls" "${3:-0}" "$oldw" "$ls"
        echo REVISION=437
    }

    lanes with-current "$old" > "$MANAGED"
    frequency_recovery_validate frequency-recover "$w"

    # A lane turned off under a worker that already exited. Only its cleanup proof lets it pass.
    retired() {
        lanes with-current "$cur" "$1" > "$MANAGED"
        mkdir -p "$STATE_DIR/little-sessions/$ls"
        for f in owner cleanup; do
            printf 'schema=2\nresource=little_headroom\nboot=%s\nworker_session=%s\nsession=%s\npid=9\nbirth=8\nphase=STOPPED\nstatus=OFF\nown_present=%s\nobserved_ms=5\n' \
                "$cur" "$oldw" "$ls" "$2" > "$STATE_DIR/little-sessions/$ls/$f.v1"
        done
    }
    retired 0 0; frequency_recovery_validate frequency-recover "$w"
    retired 0 1; if frequency_recovery_validate frequency-recover "$w"; then echo 'FAIL live request accepted'; exit 1; fi
    retired 1 0; if frequency_recovery_validate frequency-recover "$w"; then echo 'FAIL lane left on accepted'; exit 1; fi
    retired 0 0; rm "$STATE_DIR/little-sessions/$ls/cleanup.v1"
    if frequency_recovery_validate frequency-recover "$w"; then echo 'FAIL missing proof accepted'; exit 1; fi
    rm -r "$STATE_DIR/little-sessions"

    # A malformed lane is refused, not skipped.
    lanes with-current not-a-boot > "$MANAGED"
    if frequency_recovery_validate frequency-recover "$w"; then exit 1; fi

    lanes with-current "$old" > "$MANAGED"
    mkdir -p "$STATE_DIR/proc/sys/kernel/random" "$STATE_DIR/requests/recovery-1"
    echo "$fresh" > "$STATE_DIR/proc/sys/kernel/random/uuid"
    PROC_ROOT=$STATE_DIR/proc; TXID=recovery-1; TX=$STATE_DIR/requests/recovery-1; REV=437
    PRIORITY_LAUNCH=$STATE_DIR/launch.sh; : > "$PRIORITY_LAUNCH"
    _fqr_boot=$cur; _fqr_old=$w
    frequency_recovery_start
    [ "$(priority_field "$TX/recovery-started.v1" resources)" = 'gpu cpu_ufc' ]
    [ "$(managed_get GPU_PRIORITY_OPERATION '')" = recovery-1 ]
    [ "$(managed_get CPU_PRIORITY_OPERATION '')" = recovery-1 ]
    [ "$(managed_get LITTLE_HEADROOM_OPERATION '')" = app-0 ]
    [ "$(managed_get FREQUENCY_LITTLE_WORKER_SESSION '')" = "$oldw" ]

    battery_required=1
    lanes only "$old" > "$MANAGED"
    mkdir -p "$STATE_DIR/frequency-sessions/$w/activations"
    frequency_recovery_validate frequency-recover "$w"

    w2=00000000-0000-0000-0000-0000000000a2
    { lanes only "$old"; printf 'FREQUENCY_WORKER_SESSION=%s\nBATTERY_RULE_ID=battery-1\n' "$w2"; } > "$MANAGED"
    TXID=recovery-2; TX=$STATE_DIR/requests/recovery-2; mkdir -p "$TX" "$STATE_DIR/frequency-sessions/$w2/activations"
    cp "$MANAGED" "$TX/recovery-managed.v1"
    printf 'schema=1\nboot=%s\nworker_session=%s\nresources=\nstarted=1\nrevision=437\noperation=recovery-2\nbattery_required=1\nbattery_rule_id=battery-1\n' \
        "$cur" "$w2" > "$TX/recovery-started.v1"
    printf 'battery_schema=1\n' > "$STATE_DIR/worker2"
    frequency_live() { FW_PHASE=RUNNING; FW_FILE=$STATE_DIR/worker2; }
    managed_receipt() { echo "$1" > "$STATE_DIR/receipt"; }
    frequency_recovery_finish
    [ "$(cat "$STATE_DIR/receipt")" = APPLIED ]
)
echo 'PASS an earlier-boot lane neither blocks recovery nor is rewritten by it'
echo 'PASS a lane turned off under an earlier worker blocks recovery only without proof that its request is gone'

# "Activate now" deletes its folder while the handoff still runs in it.
(
    mkdir -p "$state/stub" "$state/gone" "$state/mod/system/bin" "$state/mod/system/framework"
    cp "$scripts/exynos2200-frequency-java" "$state/mod/system/bin/"
    : > "$state/mod/system/framework/exynos2200-perf-worker.jar"
    printf '#!/bin/sh\necho 0\n' > "$state/stub/id"
    printf '#!/bin/sh\necho mnt\n' > "$state/stub/readlink"
    printf '#!/bin/sh\necho u:r:ksu:s0\n' > "$state/stub/cat"
    printf '#!/bin/sh\n/bin/pwd -P\n' > "$state/stub/app_process"
    chmod +x "$state/stub/"*
    cd "$state/gone"; rmdir "$state/gone"
    out=$(PATH=$state/stub:$PATH sh "$state/mod/system/bin/exynos2200-frequency-java" com.mekki.exynos2200.worker.ManagedFrequencyPriorityWorker recover-all 2>/dev/null) || out="failed: $out"
    [ "$out" = / ] || { echo "FAIL helper started in a deleted folder ($out)"; exit 1; }
)
echo 'PASS the priority helper starts even after its working folder was deleted'
