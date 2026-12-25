# EXYNOS_PERF_BATTERY_SCHEMA=1
BATTERY_RULE=$STATE_DIR/battery-rule.v1
BATTERY_LEASE=$STATE_DIR/battery-lease.v1
BATTERY_MANUAL=$STATE_DIR/battery-manual.v1
BATTERY_COMMAND=com.mekki.exynos2200.worker.BatteryClockCommand

battery_validate() {
    [ "$#" = 2 ] && [ "$1" = battery-rule ] && [ "$ORIGIN" != boot ] || return 1
    case "$2" in ''|*[!0-9a-f]*) return 1 ;; esac
    [ "${#2}" -le 65536 ] || return 1
    priority_payload_valid || {
        MANAGED_VALIDATION_FAILURE='Priority helper is unavailable or changed. Reinstall Performance controls.'
        return 1
    }
    BATTERY_CONFIG_CANDIDATE=$(timeout 5 sh "$PRIORITY_LAUNCH" "$BATTERY_COMMAND" validate "$2") || return 1
    [ -n "$BATTERY_CONFIG_CANDIDATE" ] || return 1
    _bv_worker=$(managed_get FREQUENCY_WORKER_SESSION '')
    _bv_enabled=$(printf '%s\n' "$BATTERY_CONFIG_CANDIDATE" | awk -F= '$1=="enabled" {print $2}')
    if [ "$_bv_enabled" = 1 ] && [ -n "$_bv_worker" ] && frequency_live "$_bv_worker"; then
        [ "$(priority_field "$FW_FILE" battery_schema)" = 1 ] || {
            MANAGED_VALIDATION_FAILURE='Recover priority controls before enabling battery clocks.'
            return 1
        }
    fi
}

battery_manual_path() {
    [ -r "$BATTERY_LEASE" ] || return 0
    _bmp_phase=$(priority_field "$BATTERY_LEASE" phase)
    case "$_bmp_phase" in PREPARING|ACTIVE|ENDING|ATTENTION) ;; *) return 0 ;; esac
    _bmp_key=
    case "$1" in
        "$CPU_ROOT"/policy*/scaling_governor|"$CPU_ROOT"/policy*/scaling_max_freq)
            _bmp_dir=${1%/*}; _bmp_id=${_bmp_dir##*/}
            hardware_policy_id "$_bmp_id" || return 1
            case "${1##*/}" in
                scaling_governor) _bmp_key=$_bmp_id.governor ;;
                scaling_max_freq) _bmp_key=$_bmp_id.max ;;
            esac ;;
        */governor|*/min_freq|*/max_freq)
            hardware_gpu || return 0
            [ "${1%/*}" = "$GPU_PATH" ] || return 0
            case "${1##*/}" in
                governor) _bmp_key=gpu.governor ;;
                min_freq) _bmp_key=gpu.min ;;
                max_freq) _bmp_key=gpu.max ;;
            esac ;;
    esac
    [ -n "$_bmp_key" ] || return 0
    _bmp_input=/dev/null
    [ ! -f "$BATTERY_MANUAL" ] || _bmp_input=$BATTERY_MANUAL
    _bmp_temp=$(mktemp "$STATE_DIR/.battery-manual.XXXXXXXX") || return 1
    awk -v key="$_bmp_key" -v owner="$TXID" '
        { split($0,pair,"="); if(pair[1]!=key) print }
        END { print key "=" owner }
    ' "$_bmp_input" > "$_bmp_temp" || { rm -f "$_bmp_temp"; return 1; }
    managed_sync "$_bmp_temp" || { rm -f "$_bmp_temp"; return 1; }
    mv -f "$_bmp_temp" "$BATTERY_MANUAL" && managed_sync "$STATE_DIR"
}

battery_effect() {
    [ -n "$BATTERY_CONFIG_CANDIDATE" ] || return 1
    printf '%s\n' "$BATTERY_CONFIG_CANDIDATE" | awk -v id="$TXID" '
        /^id=/ {print "id=" id;next} {print}
    ' > "$TX/battery-rule.v1" || return 1
    managed_sync "$TX/battery-rule.v1" "$TX" || return 1
    cat "$TX/battery-rule.v1" | frequency_atomic "$BATTERY_RULE" || return 1
    managed_set_policy BATTERY_RULE_ID "$TXID" || return 1
    if [ "$(priority_field "$BATTERY_RULE" enabled)" = 1 ] ||
        { [ -f "$BATTERY_LEASE" ] && [ ! -L "$BATTERY_LEASE" ] &&
          grep -Eq '^field\.[0-9]+\.phase=(OWNED|RESTORE_WAITING)$' "$BATTERY_LEASE"; }; then
        if ! battery_ensure_worker; then
            HARDWARE_FAILURE='Rule saved; the battery clock worker could not be started. Reconnect to retry.'
            return 1
        fi
    fi
    HARDWARE_ACCEPTED=1
    MANAGED_SUCCESS_MESSAGE='Battery clock rule saved; worker confirmation is pending.'
}

battery_plan() {
    [ "$#" = 2 ] && priority_number_valid "$1" && [ "$1" -gt 0 ] || return 1
    [ "$2" = "$(boot_id)" ] && [ -d "$LOCK" ] && [ ! -L "$LOCK" ] &&
        [ "$(cat "$LOCK/pid" 2>/dev/null)" = "$1" ] || return 1
    managed_clock_state
}

battery_ensure_worker() {
    priority_payload_valid || return 1
    _bew_boot=$(boot_id)
    _bew_worker=$(managed_get FREQUENCY_WORKER_SESSION '')
    if [ "$(managed_get FREQUENCY_WORKER_BOOT '')" = "$_bew_boot" ] && [ -n "$_bew_worker" ]; then
        if frequency_live "$_bew_worker"; then
            [ "$(priority_field "$FW_FILE" battery_schema)" = 1 ]
            return $?
        fi
        frequency_recover_exited "$_bew_worker" || return 1
    fi
    frequency_legacy_clear || return 1
    _bew_worker=$(cat "$PROC_ROOT/sys/kernel/random/uuid") || return 1
    priority_uuid_valid "$_bew_worker" || return 1
    frequency_parent "$STATE_DIR/frequency-sessions" || return 1
    _bew_dir=$STATE_DIR/frequency-sessions/$_bew_worker
    mkdir "$_bew_dir" && mkdir "$_bew_dir/activations" || return 1
    managed_sync "$_bew_dir/activations" "$_bew_dir" "$STATE_DIR/frequency-sessions" "$STATE_DIR" || return 1
    managed_set_policy FREQUENCY_WORKER_BOOT "$_bew_boot" FREQUENCY_WORKER_SESSION "$_bew_worker" || return 1
    nohup sh "$PRIORITY_LAUNCH" "$FREQUENCY_MAIN" \
        "$STATE_DIR" "$_bew_boot" "$_bew_worker" </dev/null > "$_bew_dir/worker.log" 2>&1 &
    _bew_pid=$!; _bew_birth=$(priority_birth "$_bew_pid" 2>/dev/null) || return 1
    printf 'schema=2\nboot=%s\nworker_session=%s\npid=%s\nbirth=%s\nphase=STARTING\n' \
        "$_bew_boot" "$_bew_worker" "$_bew_pid" "$_bew_birth" | frequency_atomic "$_bew_dir/launch.v1"
}

battery_boot() {
    [ -r "$BATTERY_RULE" ] || return 0
    [ "$(priority_field "$BATTERY_RULE" schema)" = 1 ] &&
        [ "$(priority_field "$BATTERY_RULE" enabled)" = 1 ] || return 0
    _bb_id=$(managed_get BATTERY_RULE_ID '')
    managed_pending_id "$_bb_id" && [ "$(priority_field "$BATTERY_RULE" id)" = "$_bb_id" ] || return 1
    cmp -s "$BATTERY_RULE" "$JOURNAL/$_bb_id/battery-rule.v1" || return 1
    battery_ensure_worker
}

battery_state() {
    printf 'EXYNOS_BATTERY_CLOCKS|1\nBOOT|%s\nREVISION|%s\nBEGIN|rule\n' "$(boot_id)" "$(managed_get REVISION 0)"
    [ ! -r "$BATTERY_RULE" ] || cat "$BATTERY_RULE"
    printf 'END|rule\nBEGIN|status\n'
    [ ! -r "$STATE_DIR/battery-status.json" ] || cat "$STATE_DIR/battery-status.json"
    printf 'END|status\nBEGIN|worker\n'
    _bs_worker=$(managed_get FREQUENCY_WORKER_SESSION '')
    if [ -n "$_bs_worker" ] && frequency_live "$_bs_worker"; then
        printf 'alive=1\nprotocol=%s\n' "$(priority_field "$FW_FILE" battery_schema)"
        [ ! -r "$FW_DIR/battery-error.v1" ] || cat "$FW_DIR/battery-error.v1"
    else printf 'alive=0\nprotocol=0\n'
    fi
    printf 'END|worker\nDONE|3\n'
}

battery_rebind_priorities() {
    [ -r "$BATTERY_LEASE" ] || return 0
    case "$(priority_field "$BATTERY_LEASE" phase)" in PREPARING|ACTIVE|ENDING) ;; *) return 0 ;; esac
    timeout 5 sh "$PRIORITY_LAUNCH" "$BATTERY_COMMAND" rebind "$STATE_DIR" "$TXID" "$(boot_id)" "$$"
}
