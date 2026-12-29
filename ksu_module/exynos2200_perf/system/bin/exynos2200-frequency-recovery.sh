
frequency_service_worker_current() {
    frequency_directory "$_fsr_dir" && [ -f "$_fsr_event" ] && [ ! -L "$_fsr_event" ] &&
        [ "$(boot_id)" = "$_fsr_boot" ] &&
        [ "$(managed_get FREQUENCY_WORKER_BOOT '')" = "$_fsr_boot" ] &&
        [ "$(managed_get FREQUENCY_WORKER_SESSION '')" = "$_fsr_worker" ] &&
        frequency_owner "$_fsr_worker" &&
        [ "$FW_PID" = "$_fsr_pid" ] && [ "$FW_BIRTH" = "$_fsr_birth" ] &&
        [ "$(priority_birth "$FW_PID" 2>/dev/null)" = "$FW_BIRTH" ] &&
        [ "$(priority_field "$FW_FILE" framework_recovery_schema)" = 1 ] &&
        [ "$(priority_field "$_fsr_event" schema)" = 2 ] &&
        [ "$(priority_field "$_fsr_event" boot)" = "$_fsr_boot" ] &&
        [ "$(priority_field "$_fsr_event" worker_session)" = "$_fsr_worker" ] &&
        [ "$(priority_field "$_fsr_event" pid)" = "$_fsr_pid" ] &&
        [ "$(priority_field "$_fsr_event" birth)" = "$_fsr_birth" ] &&
        case "$(priority_field "$_fsr_event" reason)" in
            activity-binder-ended|hyper-process-ended|lane-uncertain-recovery) return 0 ;;
            *) return 1 ;;
        esac
}

frequency_hyper_replacement_ready() {
    [ "$(priority_field "$_fsr_event" reason)" = hyper-process-ended ] || return 0
    _fsr_old_pid=$(priority_field "$_fsr_event" service_pid)
    _fsr_old_birth=$(priority_field "$_fsr_event" service_birth)
    priority_number_valid "$_fsr_old_pid" && [ "$_fsr_old_pid" -gt 0 ] &&
        priority_number_valid "$_fsr_old_birth" && [ "$_fsr_old_birth" -gt 0 ] || return 1
    if [ -d "$PROC_ROOT/$_fsr_old_pid" ]; then
        _fsr_present_birth=$(priority_birth "$_fsr_old_pid") || return 1
        [ "$_fsr_present_birth" != "$_fsr_old_birth" ] || return 1
    fi
    _fsr_hyper_pid=$(timeout 2 pidof vendor.samsung.hardware.hyper-service) || return 1
    priority_number_valid "$_fsr_hyper_pid" && [ "$_fsr_hyper_pid" -gt 0 ] || return 1
    _fsr_hyper_birth=$(priority_birth "$_fsr_hyper_pid") || return 1
    [ "$_fsr_hyper_pid" != "$_fsr_old_pid" ] || [ "$_fsr_hyper_birth" != "$_fsr_old_birth" ]
}

frequency_service_recovery_lock() {
    for _fsr_lock_delay in 0 1 2; do
        [ "$_fsr_lock_delay" = 0 ] || sleep "$_fsr_lock_delay"
        acquire_lock && return 0
    done
    return 75
}

# Keep automatic recoveries 60 s apart. A damaged or older record never blocks one.
frequency_service_recovery_cooling() {
    [ -f "$_fsr_last" ] && [ ! -L "$_fsr_last" ] &&
        [ "$(priority_field "$_fsr_last" schema)" = 1 ] &&
        [ "$(priority_field "$_fsr_last" boot)" = "$_fsr_boot" ] || return 1
    _fsr_prior=$(priority_field "$_fsr_last" observed_ms)
    _fsr_now=$(awk '{printf "%.0f", $1*1000}' "$PROC_ROOT/uptime")
    priority_number_valid "$_fsr_prior" && priority_number_valid "$_fsr_now" &&
        [ "$_fsr_now" -ge "$_fsr_prior" ] && [ "$((_fsr_now - _fsr_prior))" -lt 60000 ]
}

frequency_service_recovery_wait() {
    [ "$#" = 4 ] || return 2
    _fsr_boot=$1; _fsr_worker=$2; _fsr_pid=$3; _fsr_birth=$4
    priority_uuid_valid "$_fsr_boot" && priority_uuid_valid "$_fsr_worker" &&
        priority_number_valid "$_fsr_pid" && [ "$_fsr_pid" -gt 0 ] &&
        priority_number_valid "$_fsr_birth" && [ "$_fsr_birth" -gt 0 ] || return 2
    _fsr_dir=$STATE_DIR/frequency-sessions/$_fsr_worker
    _fsr_event=$_fsr_dir/framework-ended.v1
    _fsr_started=$_fsr_dir/framework-recovery-started.v1
    _fsr_last=$STATE_DIR/frequency-framework-recovery.v1
    _fsr_id=framework-$_fsr_worker
    # Keep the old worker while Samsung restarts. A readiness timeout must not use up its one submission.
    for _fsr_delay in 0 1 2 4 8 8 8 8 8 8 10 10 10 10; do
        [ "$_fsr_delay" = 0 ] || sleep "$_fsr_delay"
        if ! frequency_service_worker_current || [ -e "$_fsr_started" ] || [ -L "$_fsr_started" ]; then
            log_msg "automatic priority recovery ended: worker $_fsr_worker was already replaced or stopped"
            return 75
        fi
        # Wait here. Leaving would let the worker exit with lanes still on and nothing to restart them.
        frequency_service_recovery_cooling && continue
        frequency_hyper_replacement_ready || continue
        [ "$(timeout 2 service check CustomFrequencyManagerService 2>/dev/null)" = \
            'Service CustomFrequencyManagerService: found' ] || continue
        frequency_service_recovery_lock || continue
        if ! frequency_service_worker_current || [ -e "$_fsr_started" ]; then
            release_lock
            log_msg "automatic priority recovery ended: worker $_fsr_worker was replaced while waiting"
            return 75
        fi
        if ! frequency_hyper_replacement_ready || ! managed_reconcile; then
            release_lock
            continue
        fi
        # The controller lock serializes this with module boot and the app.
        if command -v hardware_framework_check >/dev/null 2>&1; then
            hardware_framework_check || log_msg "framework CPU check deferred to boot"
        fi
        _fsr_revision=$(managed_get REVISION 0)
        managed_request "$_fsr_id" "$_fsr_revision" cli at-boot "$_fsr_boot" frequency-recover "$_fsr_worker"
        _fsr_rc=$?
        if [ -f "$STATE_DIR/requests/$_fsr_id/frequency-recovery.v1" ]; then
            _fsr_now=$(awk '{printf "%.0f", $1*1000}' "$PROC_ROOT/uptime")
            printf 'schema=1\nboot=%s\nworker_session=%s\noperation=%s\nobserved_ms=%s\n' \
                "$_fsr_boot" "$_fsr_worker" "$_fsr_id" "$_fsr_now" | frequency_atomic "$_fsr_started" &&
                frequency_atomic "$_fsr_last" < "$_fsr_started"
        else
            notify_recovery_failure "Could not start CPU/GPU recovery. Check priority settings and retry."
        fi
        release_lock
        if command -v thermal_bypass_framework_takeover >/dev/null 2>&1; then
            thermal_bypass_framework_takeover >/dev/null 2>&1 || :
        fi
        return "$_fsr_rc"
    done
    notify_recovery_failure "Samsung clock controls were unavailable. Use Recover priority workers to retry."
    return 75
}

frequency_boot_recover_needed() {
    FBR_WORKER=
    _fbr_boot=$(boot_id)
    [ "$(managed_get FREQUENCY_WORKER_BOOT '')" = "$_fbr_boot" ] || return 1
    _fbr_worker=$(managed_get FREQUENCY_WORKER_SESSION '')
    priority_uuid_valid "$_fbr_worker" || return 1
    frequency_owner "$_fbr_worker" || return 1
    ! frequency_live "$_fbr_worker" || return 1
    _fbr_any=0
    for _fbr_res in gpu cpu_ufc little_headroom; do
        frequency_select "$_fbr_res" || continue
        if [ "$(managed_get "${F_PREFIX}BOOT" '')" = "$_fbr_boot" ] &&
                [ "$(managed_get "${F_PREFIX}ENABLED" 0)" = 1 ]; then
            _fbr_any=1
            break
        fi
    done
    [ "$_fbr_any" = 1 ] || return 1
    FBR_WORKER=$_fbr_worker
}

frequency_boot_recover_run() {
    [ "$#" = 2 ] || return 0
    _fbr_boot=$1; _fbr_worker=$2
    priority_uuid_valid "$_fbr_boot" && priority_uuid_valid "$_fbr_worker" || return 0
    _fbr_ready=0
    for _fbr_delay in 0 1 2 4 8 8 8; do
        [ "$_fbr_delay" = 0 ] || sleep "$_fbr_delay"
        [ "$(boot_id)" = "$_fbr_boot" ] || return 0
        if [ "$(timeout 2 service check CustomFrequencyManagerService 2>/dev/null)" = \
                'Service CustomFrequencyManagerService: found' ]; then
            _fbr_ready=1
            break
        fi
    done
    if [ "$_fbr_ready" != 1 ] || ! frequency_service_recovery_lock; then
        log_msg "priority recovery after framework restart could not start: ready=$_fbr_ready"
        return 0
    fi
    if ! managed_reconcile || ! frequency_boot_recover_needed || [ "$FBR_WORKER" != "$_fbr_worker" ]; then
        release_lock
        return 0
    fi
    _fbr_rev=$(managed_get REVISION 0)
    managed_request "softboot-$_fbr_worker" "$_fbr_rev" cli at-boot "$_fbr_boot" frequency-recover "$_fbr_worker" >/dev/null
    _fbr_rc=$?
    release_lock
    return "$_fbr_rc"
}

# Restarts lanes that were on before a full reboot. The boot scrub marks them and any newer
# request clears its mark. Never includes thermal bypass.
frequency_boot_restore_pending() {
    FBRS_LANES=
    for _fbrs_res in gpu cpu_ufc little_headroom; do
        frequency_select "$_fbrs_res" || continue
        [ "$(managed_get "$F_RESTORE_KEY" '')" = "$1" ] &&
            [ "$(managed_get "${F_PREFIX}SCHEMA" '')" = 1 ] &&
            [ "$(managed_get "${F_PREFIX}ENABLED" 0)" = 0 ] || continue
        _fbrs_max=$(managed_get "${F_PREFIX}MAX_KHZ" '')
        priority_number_valid "$_fbrs_max" && [ "$_fbrs_max" -gt 0 ] || continue
        FBRS_LANES="$FBRS_LANES $_fbrs_res:$_fbrs_max"
    done
    [ -n "$FBRS_LANES" ]
}

# True when the module's boot step has not run on this boot, as on temporary root.
frequency_boot_restore_unscrubbed() {
    for _fbru_res in gpu cpu_ufc little_headroom; do
        frequency_select "$_fbru_res" || continue
        _fbru_boot=$(managed_get "${F_PREFIX}BOOT" '')
        [ -n "$_fbru_boot" ] && [ "$_fbru_boot" != "$1" ] &&
            [ "$(managed_get "${F_PREFIX}ENABLED" 0)" = 1 ] && return 0
    done
    return 1
}

# $2: "wait" at module boot, "now" when the app asks after unlock.
frequency_boot_restore_run() {
    [ "$#" = 2 ] || return 0
    _fbrr_boot=$1
    priority_uuid_valid "$_fbrr_boot" || return 0
    frequency_boot_restore_pending "$_fbrr_boot" ||
        frequency_boot_restore_unscrubbed "$_fbrr_boot" || return 0
    _fbrr_delays=0
    [ "$2" != wait ] || _fbrr_delays='0 1 2 4 8 8 8'
    _fbrr_ready=0
    for _fbrr_delay in $_fbrr_delays; do
        [ "$_fbrr_delay" = 0 ] || sleep "$_fbrr_delay"
        [ "$(boot_id)" = "$_fbrr_boot" ] || return 0
        if [ "$(timeout 2 service check CustomFrequencyManagerService 2>/dev/null)" = \
                'Service CustomFrequencyManagerService: found' ]; then
            _fbrr_ready=1
            break
        fi
    done
    if [ "$_fbrr_ready" != 1 ]; then
        log_msg "priority restore waiting for Samsung clock service; opening Tweaks retries"
        return 75
    fi
    frequency_service_recovery_lock || return 75
    if ! managed_reconcile; then
        release_lock
        return 75
    fi
    managed_scrub_prior_boot_priority
    if ! frequency_boot_restore_pending "$_fbrr_boot"; then
        release_lock
        return 0
    fi
    _fbrr_rc=0
    for _fbrr_lane in $FBRS_LANES; do
        _fbrr_res=${_fbrr_lane%%:*}
        _fbrr_max=${_fbrr_lane#*:}
        frequency_select "$_fbrr_res" || continue
        # An earlier lane in this loop changed the controller revision.
        [ "$(managed_get "$F_RESTORE_KEY" '')" = "$_fbrr_boot" ] || continue
        _fbrr_lrev=$(managed_get "${F_PREFIX}REVISION" 0)
        _fbrr_one=0
        managed_request "restore-$_fbrr_boot-$_fbrr_res-$_fbrr_lrev" "$(managed_get REVISION 0)" \
            cli at-boot "$_fbrr_boot" frequency-priority "$_fbrr_res" 1 "$_fbrr_max" "$_fbrr_lrev" \
            >/dev/null 2>&1 || _fbrr_one=$?
        [ "$_fbrr_one" = 0 ] || _fbrr_rc=1
        log_msg "priority restore after reboot $_fbrr_res max=$_fbrr_max rc=$_fbrr_one"
    done
    release_lock
    return "$_fbrr_rc"
}

frequency_recovery_capability() {
    _frc_available=false; _frc_session=null
    if [ "$4" = "$1" ] && frequency_state_worker "$3" "$1"; then
        _frc_session=\"$3\"
        if ! priority_read_birth "$FW_PID" 2>/dev/null || [ "$PRIORITY_BIRTH" != "$FW_BIRTH" ] ||
                { frequency_state_has 8192 && [ "$FSD_RETIREMENT" = 1 ]; }; then
            _frc_needed=0
            for _frc_res in gpu cpu_ufc little_headroom; do
                frequency_select "$_frc_res" || continue
                if [ "$(managed_get "${F_PREFIX}BOOT" '')" = "$1" ] &&
                        [ "$(managed_get "${F_PREFIX}ENABLED" 0)" = 1 ]; then
                    _frc_needed=1
                    break
                fi
            done
            if [ "$_frc_needed" = 0 ] && frequency_recovery_battery_requirement && [ "$FQ_BATTERY_REQUIRED" = 1 ]; then
                _frc_needed=1
            fi
            if [ "$_frc_needed" = 1 ]; then
                _frc_available=true
            fi
        fi
    fi
    managed_scalar "{\"schema\":1,\"boot\":\"$1\",\"revision\":$2,\"worker_session\":$_frc_session,\"available\":$_frc_available}"
}

frequency_recovery_result() {
    [ "$#" = 1 ] || return 2
    case "$1" in ''|*[!A-Za-z0-9_-]*) return 2 ;; esac
    [ "${#1}" -le 96 ] || return 2
    TXID=$1; TX=$JOURNAL/$TXID
    frequency_directory "$TX" &&
        [ "$(priority_field "$TX/frequency-recovery.v1" operation)" = "$TXID" ] || return 1
    REV=$(cat "$TX/revision") || return 1
    priority_number_valid "$REV" &&
        [ "$(priority_field "$TX/frequency-recovery.v1" revision)" = "$REV" ] || return 1
    if [ -r "$TX/receipt.json" ] && [ ! -L "$TX/receipt.json" ]; then
        cat "$TX/receipt.json"
    else
        frequency_recovery_pending_reply
    fi
}

# Lock-free progress, read from markers that are created once and never rewritten.
frequency_recovery_pending_reply() {
    _frp_old=$(priority_field "$TX/frequency-recovery.v1" worker_session)
    _frp_pid=$(priority_field "$TX/frequency-recovery.v1" pid)
    _frp_birth=$(priority_field "$TX/frequency-recovery.v1" birth)
    if [ -f "$TX/recovery-started.v1" ]; then
        _frp_stage=confirming; _frp_message='Confirming the restored priority lanes.'
    elif priority_uuid_valid "$_frp_old" &&
            [ -f "$STATE_DIR/frequency-sessions/$_frp_old/retire.v1" ] &&
            [ -n "$_frp_birth" ] && [ "$(priority_birth "$_frp_pid" 2>/dev/null)" = "$_frp_birth" ]; then
        _frp_stage=retiring; _frp_message='Stopping the previous priority worker.'
    elif [ -e "$TX/recovery-read-timeout" ]; then
        _frp_stage=verifying-busy; _frp_message="Samsung's clock service is busy. Still checking the old clock requests."
    else
        _frp_stage=verifying; _frp_message='Checking that the old clock requests are cleared.'
    fi
    printf '{"schema":1,"id":"%s","revision":%s,"result":"PENDING","stage":"%s","message":"%s"}\n' \
        "$TXID" "$REV" "$_frp_stage" "$_frp_message"
}

frequency_recovery_battery_requirement() {
    FQ_BATTERY_REQUIRED=0
    FQ_BATTERY_ID=$(managed_get BATTERY_RULE_ID '')
    if [ -z "$FQ_BATTERY_ID" ]; then
        [ ! -e "$BATTERY_RULE" ] && [ ! -L "$BATTERY_RULE" ] &&
            [ ! -e "$BATTERY_LEASE" ] && [ ! -L "$BATTERY_LEASE" ]
        return $?
    fi
    managed_pending_id "$FQ_BATTERY_ID" &&
        [ "$(priority_field "$BATTERY_RULE" schema)" = 1 ] &&
        [ "$(priority_field "$BATTERY_RULE" id)" = "$FQ_BATTERY_ID" ] &&
        [ -f "$JOURNAL/$FQ_BATTERY_ID/battery-rule.v1" ] &&
        [ ! -L "$JOURNAL/$FQ_BATTERY_ID/battery-rule.v1" ] &&
        cmp -s "$BATTERY_RULE" "$JOURNAL/$FQ_BATTERY_ID/battery-rule.v1" || return 1
    case "$(priority_field "$BATTERY_RULE" enabled)" in
        1) FQ_BATTERY_REQUIRED=1 ;;
        0) ;;
        *) return 1 ;;
    esac
    [ ! -L "$BATTERY_LEASE" ] || return 1
    if [ -e "$BATTERY_LEASE" ]; then
        [ "$(priority_field "$BATTERY_LEASE" schema)" = 1 ] || return 1
        if grep -Eq '^field\.[0-9]+\.phase=(OWNED|RESTORE_WAITING)$' "$BATTERY_LEASE"; then
            FQ_BATTERY_REQUIRED=1
        fi
    fi
}

# Only this boot's lanes. One saved on an earlier boot holds no request any more;
# frequency_boot_restore_run starts it. Reads the lane chosen by frequency_select from $MANAGED.
frequency_recovery_prior_boot_lane() {
    [ "$(managed_get "${F_PREFIX}SCHEMA" '')" = 1 ] || return 1
    _fpb_boot=$(managed_get "${F_PREFIX}BOOT" '')
    priority_uuid_valid "$_fpb_boot" && [ "$_fpb_boot" != "$1" ]
}

frequency_recovery_no_current_lanes() {
    for _fnc_resource in gpu cpu_ufc little_headroom; do
        frequency_select "$_fnc_resource" || return 1
        [ -z "$(managed_get "${F_PREFIX}SCHEMA" '')" ] ||
            frequency_recovery_prior_boot_lane "$1" || return 1
    done
}

frequency_recovery_no_priorities() {
    frequency_recovery_no_current_lanes "$(boot_id)" || return 1
    _fqn_activations=$STATE_DIR/frequency-sessions/$1/activations
    frequency_directory "$_fqn_activations" || return 1
    _fqn_entries=$(ls -A "$_fqn_activations") || return 1
    [ -z "$_fqn_entries" ]
}

frequency_recovery_unused_off() {
    priority_uuid_valid "$1" && [ "$_fq_on" = 0 ] || return 1
    _fuo_id=$(managed_get "${F_PREFIX}OPERATION" '')
    _fuo_rev=$(managed_get "${F_PREFIX}REVISION" '')
    managed_pending_id "$_fuo_id" && priority_number_valid "$_fuo_rev" || return 1
    _fuo_tx=$JOURNAL/$_fuo_id
    frequency_directory "$_fuo_tx" || return 1
    for _fuo_file in frequency.v1 receipt.json; do
        [ -f "$_fuo_tx/$_fuo_file" ] && [ ! -L "$_fuo_tx/$_fuo_file" ] || return 1
    done
    for _fuo_path in "$STATE_DIR/$F_BUCKET/$_fq_session" \
            "$STATE_DIR/frequency-sessions/$1/activations/$_fq_resource.v1" \
            "$STATE_DIR/frequency-sessions/$2/activations/$_fq_resource.v1"; do
        [ ! -e "$_fuo_path" ] && [ ! -L "$_fuo_path" ] || return 1
    done
    printf 'schema=2\nresource=%s\nboot=%s\nworker_session=%s\nsession=%s\nrevision=%s\noperation=%s\nenabled=0\nmax_khz=%s\n' \
        "$_fq_resource" "$_fq_boot" "$1" "$_fq_session" "$_fuo_rev" "$_fuo_id" "$_fq_max" |
        cmp -s - "$_fuo_tx/frequency.v1" || return 1
    printf '{"schema":1,"id":"%s","revision":%s,"result":"APPLIED","message":"Frequency request is off; no resource was dispatched."}\n' \
        "$_fuo_id" "$_fuo_rev" | cmp -s - "$_fuo_tx/receipt.json"
}

# A lane turned off under an earlier worker, whose own cleanup shows that its request is gone.
frequency_recovery_retired_off() {
    [ "$_fq_on" = 0 ] && [ ! -e "$STATE_DIR/frequency-sessions/$2/activations/$_fq_resource.v1" ] || return 1
    frequency_cleanup_absent "$_fq_resource" "$_fq_session" "$1"
}

frequency_recovery_validate() {
    [ "$#" = 2 ] && [ "${_mq_boot_fenced:-0}" = 1 ] && [ "$ORIGIN" != boot ] && priority_uuid_valid "$2" || return 1
    if ! priority_payload_valid; then
        MANAGED_VALIDATION_FAILURE='Priority helper is unavailable or changed. Reinstall the qualified module before recovering.'
        return 1
    fi
    frequency_legacy_clear || return 1
    [ "$(managed_get FREQUENCY_WORKER_BOOT '')" = "$(boot_id)" ] &&
        [ "$(managed_get FREQUENCY_WORKER_SESSION '')" = "$2" ] && frequency_owner "$2" || return 1
    if [ "$(priority_birth "$FW_PID" 2>/dev/null)" = "$FW_BIRTH" ] &&
            [ "$(priority_field "$FW_FILE" retirement_schema)" != 1 ]; then
        MANAGED_VALIDATION_FAILURE='The running priority worker needs the updated module before recovery.'
        return 1
    fi
    _fq_count=0
    for _fq_resource in gpu cpu_ufc little_headroom; do
        frequency_select "$_fq_resource" || return 1
        _fq_schema=$(managed_get "${F_PREFIX}SCHEMA" '')
        [ -n "$_fq_schema" ] || continue
        ! frequency_recovery_prior_boot_lane "$(boot_id)" || continue
        _fq_boot=$(managed_get "${F_PREFIX}BOOT" '')
        [ "$_fq_schema" = 1 ] && [ "$_fq_boot" = "$(boot_id)" ] || return 1
        _fq_session=$(managed_get "${F_PREFIX}SESSION" '')
        priority_uuid_valid "$_fq_session" &&
            [ "$(managed_get "$F_OWNER_SESSION" '')" = "$_fq_session" ] || return 1
        _fq_on=$(managed_get "${F_PREFIX}ENABLED" '')
        _fq_max=$(managed_get "${F_PREFIX}MAX_KHZ" '')
        case "$_fq_on" in 0|1) ;; *) return 1 ;; esac
        priority_number_valid "$_fq_max" && [ "${#_fq_max}" -le 10 ] &&
            [ "$_fq_max" -le 2147483647 ] || return 1
        _fq_lane_worker=$(managed_get "$F_WORKER_KEY" '')
        [ "$_fq_lane_worker" = "$2" ] || frequency_recovery_unused_off "$_fq_lane_worker" "$2" ||
            frequency_recovery_retired_off "$_fq_lane_worker" "$2" || return 1
        if [ "$_fq_on" = 1 ]; then
            [ "$_fq_max" -gt 0 ] || return 1
            if ! frequency_caps_cached_check "$_fq_resource" "$_fq_max"; then
                if ! frequency_caps_cache_read >/dev/null 2>&1; then
                    frequency_capabilities_all >/dev/null 2>&1 || true
                fi
                if ! frequency_caps_cached_check "$_fq_resource" "$_fq_max"; then
                    if ! frequency_read_helper recovery-capability "$_fq_resource" check "$_fq_resource" "$_fq_max"; then
                        MANAGED_VALIDATION_FAILURE="Priority recovery check $FREQUENCY_HELPER_FAILURE. No recovery was submitted."
                        return 1
                    fi
                    if [ "$FREQUENCY_HELPER_OUTPUT" != qualified ]; then
                        MANAGED_VALIDATION_FAILURE='Priority recovery check returned an invalid result. No recovery was submitted.'
                        return 1
                    fi
                    frequency_caps_cache_invalidate
                fi
            fi
        fi
        _fq_count=$((_fq_count + 1))
    done
    if ! frequency_recovery_battery_requirement; then
        MANAGED_VALIDATION_FAILURE='Battery clock permission could not be verified. No recovery was submitted.'
        return 1
    fi
    if [ "$_fq_count" = 0 ]; then
        [ "$FQ_BATTERY_REQUIRED" = 1 ] && frequency_recovery_no_priorities "$2" || return 1
    fi
}

frequency_recovery_begin() {
    _fq_old=$2
    frequency_owner "$_fq_old" || return 1
    cp "$MANAGED" "$TX/recovery-managed.v1" || return 1
    managed_sync "$TX/recovery-managed.v1" "$TX" || return 1
    _fq_begin_ms=$(awk '{printf "%.0f", $1*1000}' "$PROC_ROOT/uptime") || return 1
    priority_number_valid "$_fq_begin_ms" || return 1
    printf '%s\n' "$((_fq_begin_ms + 90000))" | frequency_atomic "$TX/recovery-deadline" || return 1
    printf 'schema=1\nboot=%s\nworker_session=%s\npid=%s\nbirth=%s\nrevision=%s\noperation=%s\n' \
        "$(boot_id)" "$_fq_old" "$FW_PID" "$FW_BIRTH" "$REV" "$TXID" |
        frequency_atomic "$TX/frequency-recovery.v1" || return 1
    # Outlives the 90 s deadline plus one full request, so the last attempt can still publish a
    # receipt. It only reconciles the request already accepted.
    nohup timeout 120 sh "$SELF" frequency-recovery-wait "$TXID" "$ORIGIN" \
        </dev/null > "$TX/recovery-runner.log" 2>&1 &
}

frequency_recovery_wait() {
    [ "$#" = 2 ] || return 2
    _fqw_id=$1; _fqw_origin=$2
    case "$_fqw_id" in ''|*[!A-Za-z0-9_-]*) return 2 ;; esac
    [ "${#_fqw_id}" -le 96 ] || return 2
    case "$_fqw_origin" in app|cli) ;; *) return 2 ;; esac
    _fqw_tx=$STATE_DIR/requests/$_fqw_id
    _fqw_boot=$(priority_field "$_fqw_tx/frequency-recovery.v1" boot) || return 2
    _fqw_worker=$(priority_field "$_fqw_tx/frequency-recovery.v1" worker_session) || return 2
    _fqw_expected=$(priority_field "$_fqw_tx/request" expected) || return 2
    priority_uuid_valid "$_fqw_boot" && priority_uuid_valid "$_fqw_worker" &&
        priority_number_valid "$_fqw_expected" || return 2
    [ "$(priority_field "$_fqw_tx/request" origin)" = "$_fqw_origin" ] &&
        [ "$(priority_field "$_fqw_tx/request" operation)" = "at-boot $_fqw_boot frequency-recover $_fqw_worker" ] || return 2
    _fqw_count=0
    while [ "$_fqw_count" -lt 150 ]; do
        [ "$(boot_id)" = "$_fqw_boot" ] || return 2
        [ ! -f "$_fqw_tx/receipt.json" ] || return 0
        timeout "$FREQUENCY_RECOVERY_REQUEST_TIMEOUT" sh "$SELF" managed request "$_fqw_id" "$_fqw_expected" "$_fqw_origin" \
            at-boot "$_fqw_boot" frequency-recover "$_fqw_worker" || :
        [ ! -f "$_fqw_tx/receipt.json" ] || return 0
        sleep 0.2
        _fqw_count=$((_fqw_count + 1))
    done
    return 75
}

frequency_recovery_reconcile() {
    _fqr_meta=$TX/frequency-recovery.v1
    _fqr_boot=$(priority_field "$_fqr_meta" boot) || return 1
    _fqr_old=$(priority_field "$_fqr_meta" worker_session) || return 1
    [ "$(priority_field "$_fqr_meta" schema)" = 1 ] &&
        [ "$(priority_field "$_fqr_meta" operation)" = "$TXID" ] &&
        [ "$(priority_field "$_fqr_meta" revision)" = "$REV" ] &&
        priority_uuid_valid "$_fqr_boot" && priority_uuid_valid "$_fqr_old" || return 1
    if [ "$_fqr_boot" != "$(boot_id)" ]; then
        managed_receipt UNCERTAIN 'Device restarted during priority recovery. Review current settings.' >/dev/null
        return
    fi
    _fqr_deadline=$(cat "$TX/recovery-deadline") || return 1
    _fqr_now=$(awk '{printf "%.0f", $1*1000}' "$PROC_ROOT/uptime") || return 1
    priority_number_valid "$_fqr_deadline" && priority_number_valid "$_fqr_now" || return 1
    if [ "$_fqr_now" -ge "$_fqr_deadline" ]; then
        if [ -e "$TX/recovery-read-timeout" ] && [ ! -e "$TX/recovery-started.v1" ]; then
            managed_receipt UNCERTAIN 'Samsung took too long to list the old clock requests. No replacement worker was started.' >/dev/null
        else
            managed_receipt UNCERTAIN 'Priority recovery timed out before all clock settings could be confirmed.' >/dev/null
        fi
        return
    fi
    if [ -f "$TX/recovery-started.v1" ]; then
        frequency_recovery_finish
        return
    fi
    if ! cmp -s "$MANAGED" "$TX/recovery-managed.v1"; then
        managed_receipt SUPERSEDED 'Newer performance settings were preserved. Review before recovering.' >/dev/null
        return
    fi
    frequency_recovery_battery_requirement || return 1
    frequency_owner "$_fqr_old" || return 1
    [ "$FW_PID" = "$(priority_field "$_fqr_meta" pid)" ] &&
        [ "$FW_BIRTH" = "$(priority_field "$_fqr_meta" birth)" ] || return 1
    if [ "$(priority_birth "$FW_PID" 2>/dev/null)" = "$FW_BIRTH" ]; then
        _fqr_marker=$STATE_DIR/frequency-sessions/$_fqr_old/retire.v1
        if ! cmp -s "$_fqr_meta" "$_fqr_marker"; then
            cat "$_fqr_meta" | frequency_atomic "$_fqr_marker" || return 1
        fi
        return 0
    fi
    frequency_recover_exited "$_fqr_old" || {
        # The HyPer dump can time out while the service is busy. Re-enter the same transaction.
        case "${FREQUENCY_HELPER_EXIT:-0}" in
            75|124) [ -e "$TX/recovery-read-timeout" ] || : > "$TX/recovery-read-timeout"; return 0 ;;
        esac
        managed_receipt UNCERTAIN "${FREQUENCY_RECOVERY_ISSUE:-Previous priority requests could not be verified absent.}" >/dev/null
        return
    }
    frequency_recovery_start
}

frequency_recovery_start() {
    frequency_recovery_battery_requirement || return 1
    _fqs_on=0; _fqs_resources=
    for _fqs_resource in gpu cpu_ufc little_headroom; do
        frequency_select "$_fqs_resource" || return 1
        [ "$(managed_get "${F_PREFIX}SCHEMA" '')" = 1 ] || continue
        ! frequency_recovery_prior_boot_lane "$_fqr_boot" || continue
        _fqs_resources="$_fqs_resources $_fqs_resource"
        [ "$(managed_get "${F_PREFIX}ENABLED" 0)" != 1 ] || _fqs_on=1
    done
    _fqs_start=$_fqs_on
    [ "$FQ_BATTERY_REQUIRED" != 1 ] || _fqs_start=1
    _fqs_worker=$_fqr_old
    if [ "$_fqs_start" = 1 ]; then
        _fqs_worker=$(cat "$PROC_ROOT/sys/kernel/random/uuid") || return 1
        priority_uuid_valid "$_fqs_worker" || return 1
        frequency_parent "$STATE_DIR/frequency-sessions" || return 1
        mkdir "$STATE_DIR/frequency-sessions/$_fqs_worker" || return 1
        mkdir "$STATE_DIR/frequency-sessions/$_fqs_worker/activations" || return 1
    fi
    _fqs_plan=$TX/recovery-started.v1
    printf 'schema=1\nboot=%s\nworker_session=%s\nresources=%s\nstarted=%s\nrevision=%s\noperation=%s\n' \
        "$_fqr_boot" "$_fqs_worker" "${_fqs_resources# }" "$_fqs_start" "$REV" "$TXID" > "$TX/recovery-starting.tmp" || return 1
    printf 'battery_required=%s\nbattery_rule_id=%s\n' "$FQ_BATTERY_REQUIRED" "$FQ_BATTERY_ID" \
        >> "$TX/recovery-starting.tmp" || return 1
    set -- FREQUENCY_WORKER_BOOT "$_fqr_boot" FREQUENCY_WORKER_SESSION "$_fqs_worker"
    for _fqs_resource in $_fqs_resources; do
        frequency_select "$_fqs_resource" || return 1
        _fqs_enabled=$(managed_get "${F_PREFIX}ENABLED" 0)
        _fqs_max=$(managed_get "${F_PREFIX}MAX_KHZ" 0)
        _fqs_session=$(managed_get "${F_PREFIX}SESSION" '')
        if [ "$_fqs_start" = 1 ]; then
            _fqs_session=$(cat "$PROC_ROOT/sys/kernel/random/uuid") || return 1
            priority_uuid_valid "$_fqs_session" || return 1
            if [ "$_fqs_enabled" = 1 ]; then
                frequency_parent "$STATE_DIR/$F_BUCKET" || return 1
                mkdir "$STATE_DIR/$F_BUCKET/$_fqs_session" || return 1
                mkdir "$STATE_DIR/$F_BUCKET/$_fqs_session/results" || return 1
            fi
        fi
        printf '%s_session=%s\n%s_enabled=%s\n%s_max=%s\n' \
            "$_fqs_resource" "$_fqs_session" "$_fqs_resource" "$_fqs_enabled" \
            "$_fqs_resource" "$_fqs_max" >> "$TX/recovery-starting.tmp" || return 1
        set -- "$@" "${F_PREFIX}SESSION" "$_fqs_session" "${F_PREFIX}OPERATION" "$TXID" \
            "${F_PREFIX}REVISION" "$REV" "$F_WORKER_KEY" "$_fqs_worker" "$F_OWNER_SESSION" "$_fqs_session"
    done
    cat "$TX/recovery-starting.tmp" | frequency_atomic "$_fqs_plan" || return 1
    battery_rebind_priorities || return 1
    managed_set_policy "$@" || return 1
    if [ "$_fqs_start" = 0 ]; then
        frequency_recovery_finish
        return
    fi
    for _fqs_resource in $_fqs_resources; do
        [ "$(priority_field "$_fqs_plan" "${_fqs_resource}_enabled")" = 1 ] || continue
        _fqs_session=$(priority_field "$_fqs_plan" "${_fqs_resource}_session") || return 1
        printf 'schema=1\nresource=%s\nboot=%s\nsession=%s\nworker_session=%s\nrevision=%s\noperation=%s\n' \
            "$_fqs_resource" "$_fqr_boot" "$_fqs_session" "$_fqs_worker" "$REV" "$TXID" |
            frequency_atomic "$STATE_DIR/frequency-sessions/$_fqs_worker/activations/$_fqs_resource.v1" || return 1
    done
    nohup sh "$PRIORITY_LAUNCH" "$FREQUENCY_MAIN" "$STATE_DIR" "$_fqr_boot" "$_fqs_worker" \
        </dev/null > "$STATE_DIR/frequency-sessions/$_fqs_worker/worker.log" 2>&1 &
    _fqs_pid=$!; _fqs_birth=$(priority_birth "$_fqs_pid" 2>/dev/null) || return 1
    printf 'schema=2\nboot=%s\nworker_session=%s\npid=%s\nbirth=%s\nphase=STARTING\n' \
        "$_fqr_boot" "$_fqs_worker" "$_fqs_pid" "$_fqs_birth" |
        frequency_atomic "$STATE_DIR/frequency-sessions/$_fqs_worker/launch.v1" || return 1
    for _fqs_resource in $_fqs_resources; do
        [ "$(priority_field "$_fqs_plan" "${_fqs_resource}_enabled")" = 1 ] || continue
        frequency_select "$_fqs_resource" || return 1
        _fqs_session=$(priority_field "$_fqs_plan" "${_fqs_resource}_session") || return 1
        printf 'schema=2\nresource=%s\nboot=%s\nworker_session=%s\nsession=%s\npid=%s\nbirth=%s\nphase=STARTING\n' \
            "$_fqs_resource" "$_fqr_boot" "$_fqs_worker" "$_fqs_session" "$_fqs_pid" "$_fqs_birth" |
            frequency_atomic "$STATE_DIR/$F_BUCKET/$_fqs_session/launch.v1" || return 1
    done
}

frequency_recovery_finish() {
    _fqf_plan=$TX/recovery-started.v1
    _fqf_worker=$(priority_field "$_fqf_plan" worker_session) || return 1
    _fqf_resources=$(priority_field "$_fqf_plan" resources) || return 1
    _fqf_started=$(priority_field "$_fqf_plan" started) || return 1
    [ "$(priority_field "$_fqf_plan" schema)" = 1 ] &&
        [ "$(priority_field "$_fqf_plan" boot)" = "$_fqr_boot" ] &&
        [ "$(priority_field "$_fqf_plan" revision)" = "$REV" ] &&
        [ "$(priority_field "$_fqf_plan" operation)" = "$TXID" ] &&
        priority_uuid_valid "$_fqf_worker" || return 1
    case "$_fqf_started" in 0|1) ;; *) return 1 ;; esac
    case "$_fqf_resources" in
        ''|gpu|cpu_ufc|little_headroom|'gpu cpu_ufc'|'gpu little_headroom'|'cpu_ufc little_headroom'|'gpu cpu_ufc little_headroom') ;;
        *) return 1 ;;
    esac
    if [ "$(managed_get FREQUENCY_WORKER_SESSION '')" != "$_fqf_worker" ] ||
            [ "$(managed_get FREQUENCY_WORKER_BOOT '')" != "$_fqr_boot" ]; then
        managed_receipt SUPERSEDED 'Newer priority settings were preserved.' >/dev/null
        return
    fi
    _fqf_pending=0
    _fqf_any_on=0
    _fqf_battery_required=0
    if grep -Eq '^battery_(required|rule_id)=' "$_fqf_plan"; then
        _fqf_battery_required=$(priority_field "$_fqf_plan" battery_required) || return 1
        case "$_fqf_battery_required" in 0|1) ;; *) return 1 ;; esac
        _fqf_battery_id=$(priority_field "$_fqf_plan" battery_rule_id) || return 1
        if [ "$(managed_get BATTERY_RULE_ID '')" != "$_fqf_battery_id" ]; then
            managed_receipt SUPERSEDED 'Newer battery clock settings were preserved.' >/dev/null
            return
        fi
        frequency_recovery_battery_requirement || return 1
        if [ "$_fqf_battery_required" = 1 ]; then
            [ "$_fqf_started" = 1 ] && frequency_live "$_fqf_worker" || return 1
            if [ "$FW_PHASE" = STARTING ]; then
                _fqf_pending=1
            else
                [ "$FW_PHASE" = RUNNING ] && [ "$(priority_field "$FW_FILE" battery_schema)" = 1 ] || return 1
            fi
        fi
    else
        _fqf_battery_required=0
    fi
    if [ -z "$_fqf_resources" ]; then
        [ "$_fqf_battery_required" = 1 ] && [ "$FQ_BATTERY_REQUIRED" = 1 ] &&
            frequency_recovery_no_priorities "$_fqf_worker" || return 1
        [ -f "$TX/recovery-managed.v1" ] && [ ! -L "$TX/recovery-managed.v1" ] || return 1
        ( MANAGED=$TX/recovery-managed.v1; frequency_recovery_no_current_lanes "$_fqr_boot" ) || return 1
    fi
    for _fqf_resource in $_fqf_resources; do
        frequency_select "$_fqf_resource" || return 1
        _fqf_session=$(priority_field "$_fqf_plan" "${_fqf_resource}_session") || return 1
        _fqf_on=$(priority_field "$_fqf_plan" "${_fqf_resource}_enabled") || return 1
        _fqf_max=$(priority_field "$_fqf_plan" "${_fqf_resource}_max") || return 1
        priority_uuid_valid "$_fqf_session" && priority_number_valid "$_fqf_max" || return 1
        case "$_fqf_on" in 0|1) ;; *) return 1 ;; esac
        if [ "$(managed_get "${F_PREFIX}OPERATION" '')" != "$TXID" ] ||
                [ "$(managed_get "${F_PREFIX}REVISION" 0)" != "$REV" ] ||
                [ "$(managed_get "${F_PREFIX}SESSION" '')" != "$_fqf_session" ] ||
                [ "$(managed_get "$F_OWNER_SESSION" '')" != "$_fqf_session" ] ||
                [ "$(managed_get "$F_WORKER_KEY" '')" != "$_fqf_worker" ] ||
                [ "$(managed_get "${F_PREFIX}BOOT" '')" != "$_fqr_boot" ] ||
                [ "$(managed_get "${F_PREFIX}ENABLED" '')" != "$_fqf_on" ] ||
                [ "$(managed_get "${F_PREFIX}MAX_KHZ" '')" != "$_fqf_max" ]; then
            managed_receipt SUPERSEDED 'Newer priority settings were preserved.' >/dev/null
            return
        fi
        [ "$_fqf_on" = 1 ] || continue
        _fqf_any_on=1
        [ "$_fqf_started" = 1 ] && frequency_live "$_fqf_worker" || return 1
        _fqf_result=$STATE_DIR/$F_BUCKET/$_fqf_session/results/$REV.$TXID
        if [ ! -f "$_fqf_result" ]; then
            frequency_live "$_fqf_worker" || return 1
            _fqf_pending=1; continue
        fi
        frequency_resource_owner "$_fqf_resource" "$_fqf_session" "$_fqf_worker" || return 1
        [ "$FR_PID:$FR_BIRTH" = "$FW_PID:$FW_BIRTH" ] && [ "$FR_PHASE" = RUNNING ] &&
            [ "$(priority_field "$_fqf_result" schema)" = 2 ] &&
            [ "$(priority_field "$_fqf_result" enabled)" = 1 ] &&
            priority_number_valid "$(priority_field "$_fqf_result" observed_ms)" &&
            [ "$(priority_field "$_fqf_result" operation)" = "$TXID" ] &&
            [ "$(priority_field "$_fqf_result" revision)" = "$REV" ] &&
            [ "$(priority_field "$_fqf_result" resource)" = "$_fqf_resource" ] &&
            [ "$(priority_field "$_fqf_result" session)" = "$_fqf_session" ] &&
            [ "$(priority_field "$_fqf_result" worker_session)" = "$_fqf_worker" ] &&
            [ "$(priority_field "$_fqf_result" boot)" = "$_fqr_boot" ] &&
            [ "$(priority_field "$_fqf_result" pid)" = "$FR_PID" ] &&
            [ "$(priority_field "$_fqf_result" birth)" = "$FR_BIRTH" ] &&
            [ "$(priority_field "$_fqf_result" max_khz)" = "$_fqf_max" ] || return 1
        _fqf_status=$(priority_field "$_fqf_result" status)
        _fqf_present=$(priority_field "$_fqf_result" own_present)
        if { [ "$_fqf_status:$_fqf_present" != ACTIVE:1 ]; } &&
                { [ "$_fqf_status:$_fqf_present" != OFF:0 ] || [ "$(priority_field "$_fqf_result" policy_suspended)" != 1 ]; }; then
            managed_receipt UNCERTAIN 'A restored priority request could not be verified. Review its result.' >/dev/null
            return
        fi
        cp "$_fqf_result" "$TX/restored-$_fqf_resource.v1" || return 1
        managed_sync "$TX/restored-$_fqf_resource.v1" "$TX" || return 1
    done
    _fqf_needed=$_fqf_any_on
    [ "$_fqf_battery_required" != 1 ] || _fqf_needed=1
    [ "$_fqf_needed" = "$_fqf_started" ] || return 1
    if [ "$_fqf_started" = 0 ]; then
        frequency_recovery_off_proofs || return 1
    fi
    [ "$_fqf_pending" = 1 ] || managed_receipt APPLIED 'Priority controls recovered with saved settings preserved.' >/dev/null
    return 0
}

frequency_recovery_off_proofs() {
    [ "$_fqf_worker" = "$_fqr_old" ] || return 1
    [ "$(priority_birth "$(priority_field "$TX/frequency-recovery.v1" pid)" 2>/dev/null)" != \
        "$(priority_field "$TX/frequency-recovery.v1" birth)" ] || return 1
    for _fqo_resource in $_fqf_resources; do
        frequency_select "$_fqo_resource" || return 1
        _fqo_session=$(priority_field "$_fqf_plan" "${_fqo_resource}_session") || return 1
        _fqo_max=$(priority_field "$_fqf_plan" "${_fqo_resource}_max") || return 1
        _fqo_proof=$TX/recovery-$_fqo_resource.v1
        _fqo_activation=$STATE_DIR/frequency-sessions/$_fqr_old/activations/$_fqo_resource.v1
        if [ ! -e "$_fqo_activation" ]; then
            [ ! -e "$STATE_DIR/$F_BUCKET/$_fqo_session" ] || return 1
            continue
        fi
        [ "$(priority_field "$_fqo_proof" schema)" = 2 ] &&
            [ "$(priority_field "$_fqo_proof" boot)" = "$_fqr_boot" ] &&
            [ "$(priority_field "$_fqo_proof" worker_session)" = "$_fqr_old" ] &&
            [ "$(priority_field "$_fqo_proof" resource)" = "$_fqo_resource" ] &&
            [ "$(priority_field "$_fqo_proof" session)" = "$_fqo_session" ] &&
            [ "$(priority_field "$_fqo_activation" session)" = "$_fqo_session" ] &&
            [ "$(priority_field "$_fqo_proof" pid)" = "$(priority_field "$TX/frequency-recovery.v1" pid)" ] &&
            [ "$(priority_field "$_fqo_proof" birth)" = "$(priority_field "$TX/frequency-recovery.v1" birth)" ] &&
            [ "$(priority_field "$_fqo_proof" status)" = OFF ] &&
            [ "$(priority_field "$_fqo_proof" own_present)" = 0 ] &&
            priority_number_valid "$(priority_field "$_fqo_proof" observed_ms)" || return 1
        { sed '/^phase=/d; /^revision=/d; /^operation=/d; /^enabled=/d; /^max_khz=/d' "$_fqo_proof"
          printf 'phase=STOPPED\nrevision=%s\noperation=%s\nenabled=0\nmax_khz=%s\n' "$REV" "$TXID" "$_fqo_max"; } |
            frequency_atomic "$STATE_DIR/$F_BUCKET/$_fqo_session/status.v1" || return 1
        cat "$_fqo_proof" | frequency_atomic "$STATE_DIR/$F_BUCKET/$_fqo_session/cleanup.v1" || return 1
    done
}
