#!/bin/sh
# The lock must survive a forced reset without ever stealing a live one.
set -eu
cd "$(dirname "$0")/.."
temp=$(mktemp -d)
holder=
trap '[ -z "$holder" ] || kill "$holder" 2>/dev/null || :; rm -rf "$temp"' EXIT
cc -Wall -Wextra -Werror -O2 ksu_module/exynos2200_perf/native/perf_fsync.c -o "$temp/helper"
state=$temp/state; lock=$state/.lock; mkdir "$state"
boot=$(cat /proc/sys/kernel/random/boot_id)
old_boot=616031c5-1279-4427-9fec-ffe812657744 token=11111111-2222-4333-8444-555555555555
sleep 300 & holder=$!
birth() { sed 's/.*) //' "/proc/$1/stat" | cut -d' ' -f20; }
document() { printf 'schema=2\nboot=%s\npid=%s\nbirth=%s\ntoken=%s\n' "$1" "$2" "$3" "$token"; }
zeros() { head -c "$1" /dev/zero; }
fresh() { rm -rf "$lock"; mkdir "$lock"; }
acquire() { "$temp/helper" --controller-lock acquire "$state" "$$" 2>/dev/null; }
# check NAME acquired|busy|refused
check() {
    before=$(cat "$lock"/* 2>/dev/null | cksum)
    rc=0; got=$(acquire) || rc=$?
    case "$rc" in 0) result=acquired ;; 75) result=busy ;; *) result=refused ;; esac
    [ "$result" = "$2" ] || { echo "FAIL $1: expected $2, got $result"; exit 1; }
    if [ "$result" = acquired ]; then
        [ "$(cat "$lock/pid")" = "$$" ] && grep -qx "boot=$boot" "$lock/owner.v2" && grep -qx "token=$got" "$lock/owner.v2"
        "$temp/helper" --controller-lock release "$state" "$$" "$got"
        [ ! -e "$lock" ]
    else
        [ "$(cat "$lock"/* 2>/dev/null | cksum)" = "$before" ] || { echo "FAIL $1: lock was changed"; exit 1; }
    fi
    [ -z "$(find "$state" -name '.lock-*' ! -name .lock-admission)" ] || { echo "FAIL $1: leftovers"; exit 1; }
}
check 'no lock' acquired
fresh; document "$boot" "$holder" "$(birth "$holder")" > "$lock/owner.v2"; echo "$holder" > "$lock/pid"
check 'live holder' busy
fresh; document "$boot" "$holder" 1 > "$lock/owner.v2"; echo "$holder" > "$lock/pid"
check 'reused pid' acquired
fresh; document "$old_boot" "$holder" "$(birth "$holder")" > "$lock/owner.v2"; echo "$holder" > "$lock/pid"
check 'earlier boot' acquired
# S23 FE after a forced reset: both files keep their size and lose their data.
fresh; zeros 116 > "$lock/owner.v2"; zeros 6 > "$lock/pid"
check 'forced reset' acquired
fresh; : > "$lock/owner.v2"; : > "$lock/pid"
check 'forced reset, empty files' acquired
fresh; zeros 116 > "$lock/owner.v2"; echo "$holder" > "$lock/pid"
check 'forced reset, only the owner lost' acquired
fresh; document "$old_boot" "$holder" "$(birth "$holder")" > "$lock/owner.v2"; zeros 6 > "$lock/pid"
check 'forced reset, only the pid lost' acquired
fresh; document "$boot" "$holder" "$(birth "$holder")" > "$lock/owner.v2"; zeros 6 > "$lock/pid"
check 'this boot is never taken over' refused
fresh; zeros 6 > "$lock/pid"
check 'old lock format still being written' refused
fresh; echo damaged > "$lock/owner.v2"; echo "$holder" > "$lock/pid"
check 'unknown content' refused
fresh; zeros 116 > "$lock/owner.v2"; zeros 6 > "$lock/pid"; echo x > "$lock/other"
check 'unknown file' refused
fresh; zeros 116 > "$lock/owner.v2"; zeros 6 > "$lock/pid"
! "$temp/helper" --controller-lock release "$state" "$$" "$token" 2>/dev/null
"$temp/helper" --controller-lock abandon "$state" "$$" "$token"
[ -d "$lock" ]
echo 'PASS controller lock recovers after a forced reset and keeps live holders'
