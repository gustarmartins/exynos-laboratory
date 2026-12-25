#!/system/bin/sh
MODDIR=${0%/*}
tries=0
while [ "$(getprop sys.boot_completed)" != 1 ]; do
    tries=$((tries + 1))
    [ "$tries" -lt 120 ] || exit 1
    sleep 2
done
exec sh "$MODDIR/system/bin/exynos2200-perfctl" managed boot
