#!/system/bin/sh
# Arguments: APK path, expected module ZIP hash, package name.
set -eu
umask 077
active=/data/adb/modules/exynos2200_perf
stage=/data/adb/modules_update/exynos2200_perf
state=/data/adb/exynos2200_perf
ctl=$active/system/bin/exynos2200-perfctl
boot=$(cat /proc/sys/kernel/random/boot_id)

fail() { echo "$*" >&2; exit 1; }
field() { if [ -f "$1" ]; then sed -n "s/^$2=//p" "$1" | tail -1; fi; }
check_module() {
    [ -d "$1" ] && [ ! -L "$1" ] && [ ! -e "$1/disable" ] && [ ! -e "$1/remove" ] &&
        [ "$(field "$1/module.prop" id)" = exynos2200_perf ] || fail "Check the module in your root manager."
}

[ "$(id -u)" = 0 ] && [ -n "$boot" ] || fail "Root is required."
check_module "$stage"
check_module "$active"
[ -f "$stage/skip_mount" ] && [ ! -L "$state" ] || fail "Unsupported module layout."
mkdir -p "$state"
exec 7>>"$state/.activation.lock"
flock -n 0 <&7 || fail "An activation is already running."
work=$(mktemp -d "$state/live.XXXXXXXX")
cd "$work"
lock_token=''
cleanup() {
    if [ -n "$lock_token" ]; then ./helper --controller-lock release "$state" "$$" "$lock_token" || :; fi
    if [ ! -e preserve ]; then rm -rf "$work"; fi
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

unzip -p "$1" assets/tweak-exynos2200-module.zip > module.zip
[ "$(sha256sum module.zip | cut -d' ' -f1)" = "$2" ] || fail "Could not verify the bundled module."
mkdir bundled
unzip -oq module.zip 'system/*' module.prop -d bundled
cmp -s bundled/module.prop "$stage/module.prop" || fail "Stage the bundled module with Flash before activating."
(cd bundled && find system -type f -exec sha256sum {} \;) > manifest
[ -s manifest ] || fail "Missing module files."
matches() {
    [ -d "$1/system" ] && [ ! -L "$1/system" ] &&
        [ -z "$(find "$1/system" ! -type d ! -type f -print)" ] &&
        [ "$(find "$1/system" -type f | wc -l)" -eq "$(wc -l < "$work/manifest")" ] &&
        (cd "$1" && sha256sum -c "$work/manifest" >/dev/null 2>&1)
}
matches "$stage" || fail "The staged files differ from this app. Flash its bundled module first."
cp bundled/system/bin/exynos2200-perf-fsync helper
chmod 700 helper
cp -a "$stage/system" .
# Copy the root manager's file labels when the filesystem uses SELinux.
if command -v getenforce >/dev/null && [ "$(getenforce)" != Disabled ]; then
    label=$(ls -Zd "$stage/system" | awk '{print $1}')
    chcon -R "$label" system || fail "Could not preserve module labels."
fi
matches . && [ -x system/bin/exynos2200-perfctl ] && [ -x system/bin/exynos2200-perf-fsync ] ||
    fail "The prepared runtime failed verification."
for script in system/bin/*.sh system/bin/exynos2200-perfctl; do sh -n "$script"; done

exec 8>>"$state/.thermal-bypass.lock.flock"
flock -n 0 <&8 || fail "Thermal controls are busy. Try again."
lock_token=$(./helper --controller-lock acquire "$state" "$$") || fail "Clock controls are busy. Try again."
# The module closes an interrupted request on its next read, which needs the lock recovered here.
if [ -x "$ctl" ] && [ -f "$state/pending-requests.v1" ] && [ "$(wc -l < "$state/pending-requests.v1")" -gt 2 ]; then
    ./helper --controller-lock release "$state" "$$" "$lock_token"
    lock_token=''
    "$ctl" managed state 7>&- 8>&- >/dev/null 2>&1 || :
    lock_token=$(./helper --controller-lock acquire "$state" "$$") || fail "Clock controls are busy. Try again."
fi
check_module "$active"
check_module "$stage"
matches "$stage" || fail "The staged update changed during activation."
[ "$(field "$state/thermal-bypass.pause" BOOT)" != "$boot" ] || fail "Wait for the thermal pause to finish or tap Stop first."
managed=$state/managed.v1
marker=$state/live-pending.v1
worker=$(field "$managed" FREQUENCY_WORKER_SESSION)
revision=$(field "$managed" REVISION)
tx=live-$(cat /proc/sys/kernel/random/uuid)
thermal=$state/thermal-bypass.state
watchdog=$(field "$thermal" WATCHDOG_PID)
if [ "$(field "$thermal" BOOT)" != "$boot" ]; then watchdog=0; fi
if matches "$active"; then
    if [ "$(field "$marker" target)" != "$boot:$2" ]; then
        echo LIVE
        exit 0
    fi
    # Rejoin the original handoff if the app closed after the exchange.
    previous=$(field "$marker" tx)
    if [ -f "$state/requests/$previous/request" ] && [ ! -f "$state/requests/$previous/receipt.json" ]; then
        echo "RECOVERY=$previous"
        exit 0
    fi
else
    [ ! -L "$active/system" ] || fail "Unsupported active module layout."
    [ ! -e "$active/system" ] || [ -f "$active/skip_mount" ] || fail "The installed module uses mounts."
    [ ! -f "$state/pending-requests.v1" ] || [ "$(wc -l < "$state/pending-requests.v1")" -le 2 ] ||
        fail "A controller request is pending. Try again after it finishes."
    # On first install KernelSU creates only module.prop and update. Carry the mountless
    # layout forward so the next live update works too.
    if [ ! -e "$active/system" ]; then
        [ ! -L "$active/skip_mount" ] && cmp -s "$active/module.prop" "$stage/module.prop" ||
            fail "Unsupported active module layout."
        touch "$active/skip_mount" || fail "Unsupported active module layout."
    fi
    mkdir -p "$active/system"
    printf 'target=%s:%s\ntx=%s\n' "$boot" "$2" "$tx" > pending
    mv pending "$marker"
    touch preserve
    ./helper --exchange-system || fail "The filesystem could not switch module versions."
    if ! matches "$active" || ! [ -x "$ctl" ]; then
        ./helper --exchange-system || fail "Rollback failed. Check the module in your root manager."
        fail "Verification failed. Restored the prior runtime."
    fi
    echo "Previous runtime saved in $work" >&2
fi
./helper --controller-lock release "$state" "$$" "$lock_token"
lock_token=''
exec 8>&-

if [ -n "$watchdog" ] && [ "$watchdog" != 0 ]; then
    "$ctl" thermal-bypass reload-watchdog "$boot" "$watchdog" "$3" 7>&- >/dev/null ||
        fail "Module files updated. Check the thermal watchdog before retrying."
fi
if [ -n "$worker" ] && [ "$(field "$managed" FREQUENCY_WORKER_BOOT)" = "$boot" ] &&
    { grep -Eq '^(CPU_PRIORITY|GPU_PRIORITY|LITTLE_HEADROOM)_ENABLED=1$' "$managed" ||
      grep -qx 'enabled=1' "$state/battery-rule.v1" 2>/dev/null; }; then
    printf 'target=%s:%s\ntx=%s\n' "$boot" "$2" "$tx" > pending
    mv pending "$marker"
    "$ctl" managed request "$tx" "$revision" cli at-boot "$boot" frequency-recover "$worker" 7>&- >/dev/null ||
        fail "Files updated. Could not hand off the worker. Retry activation."
    [ -f "$state/requests/$tx/frequency-recovery.v1" ] || fail "Worker handoff could not be verified."
    echo "RECOVERY=$tx"
else
    rm -f "$marker"
    echo LIVE
fi
