frequency_directory() {
    [ -d "$1" ] && [ ! -L "$1" ] || return 1
    case "$1/" in
        *[!a-zA-Z0-9_./-]*|*//*|*/./*|*/../*)
            [ "$(readlink -f "$1")" = "$1" ]
            return $? ;;
        /*) ;;
        *) return 1 ;;
    esac
    _fd_parent=${1%/*}
    while [ -n "$_fd_parent" ]; do
        [ ! -L "$_fd_parent" ] || return 1
        _fd_parent=${_fd_parent%/*}
    done
}
frequency_parent() {
    if [ ! -e "$1" ] && [ ! -L "$1" ]; then mkdir "$1" || return 1; fi
    frequency_directory "$1"
}
frequency_select() {
    F_RESOURCE=$1
    case "$1" in
        gpu) F_PREFIX=GPU_PRIORITY_; F_BUCKET=gpu-sessions; F_WORKER_KEY=FREQUENCY_GPU_WORKER_SESSION; F_OWNER_SESSION=FREQUENCY_GPU_SESSION; F_RESTORE_KEY=RESTORE_BOOT_GPU ;;
        cpu_ufc) F_PREFIX=CPU_PRIORITY_; F_BUCKET=cpu-sessions; F_WORKER_KEY=FREQUENCY_CPU_WORKER_SESSION; F_OWNER_SESSION=FREQUENCY_CPU_SESSION; F_RESTORE_KEY=RESTORE_BOOT_CPU ;;
        little_headroom) F_PREFIX=LITTLE_HEADROOM_; F_BUCKET=little-sessions; F_WORKER_KEY=FREQUENCY_LITTLE_WORKER_SESSION; F_OWNER_SESSION=FREQUENCY_LITTLE_SESSION; F_RESTORE_KEY=RESTORE_BOOT_LITTLE ;;
        *) return 1 ;;
    esac
}
frequency_owner() {
    priority_uuid_valid "$1" || return 1
    FW_DIR=$STATE_DIR/frequency-sessions/$1
    frequency_directory "$FW_DIR" || return 1
    FW_FILE=$FW_DIR/owner.v1
    [ -e "$FW_FILE" ] || FW_FILE=$FW_DIR/launch.v1
    [ "$(priority_field "$FW_FILE" schema)" = 2 ] &&
        [ "$(priority_field "$FW_FILE" boot)" = "$(boot_id)" ] &&
        [ "$(priority_field "$FW_FILE" worker_session)" = "$1" ] || return 1
    FW_PID=$(priority_field "$FW_FILE" pid) || return 1
    FW_BIRTH=$(priority_field "$FW_FILE" birth) || return 1
    FW_PHASE=$(priority_field "$FW_FILE" phase) || return 1
    priority_number_valid "$FW_PID" && priority_number_valid "$FW_BIRTH" &&
        [ "$FW_PID" -gt 0 ] && [ "$FW_BIRTH" -gt 0 ] || return 1
    case "$FW_PHASE" in STARTING|RUNNING|STOPPED) ;; *) return 1 ;; esac
}
frequency_live() {
    frequency_owner "$1" || return 1
    case "$FW_PHASE" in STARTING|RUNNING) ;; *) return 1 ;; esac
    [ "$(priority_birth "$FW_PID" 2>/dev/null)" = "$FW_BIRTH" ]
}
frequency_resource_owner() {
    frequency_select "$1" && priority_uuid_valid "$2" && priority_uuid_valid "$3" || return 1
    FR_DIR=$STATE_DIR/$F_BUCKET/$2
    frequency_directory "$FR_DIR" || return 1
    FR_FILE=$FR_DIR/owner.v1
    [ -e "$FR_FILE" ] || FR_FILE=$FR_DIR/launch.v1
    [ "$(priority_field "$FR_FILE" schema)" = 2 ] &&
        [ "$(priority_field "$FR_FILE" resource)" = "$1" ] &&
        [ "$(priority_field "$FR_FILE" boot)" = "$(boot_id)" ] &&
        [ "$(priority_field "$FR_FILE" worker_session)" = "$3" ] &&
        [ "$(priority_field "$FR_FILE" session)" = "$2" ] || return 1
    FR_PID=$(priority_field "$FR_FILE" pid) || return 1
    FR_BIRTH=$(priority_field "$FR_FILE" birth) || return 1
    FR_PHASE=$(priority_field "$FR_FILE" phase) || return 1
    priority_number_valid "$FR_PID" && priority_number_valid "$FR_BIRTH" &&
        [ "$FR_PID" -gt 0 ] && [ "$FR_BIRTH" -gt 0 ] || return 1
    case "$FR_PHASE" in STARTING|RUNNING|STOPPED) ;; *) return 1 ;; esac
}
frequency_cleanup_absent() {
    frequency_resource_owner "$1" "$2" "$3" || return 1
    _fca_file=$FR_DIR/cleanup.v1
    [ "$FR_PHASE" = STOPPED ] &&
        [ "$(priority_field "$_fca_file" schema)" = 2 ] &&
        [ "$(priority_field "$_fca_file" boot)" = "$(boot_id)" ] &&
        [ "$(priority_field "$_fca_file" worker_session)" = "$3" ] &&
        [ "$(priority_field "$_fca_file" resource)" = "$1" ] &&
        [ "$(priority_field "$_fca_file" session)" = "$2" ] &&
        [ "$(priority_field "$_fca_file" pid)" = "$FR_PID" ] &&
        [ "$(priority_field "$_fca_file" birth)" = "$FR_BIRTH" ] &&
        [ "$(priority_field "$_fca_file" status)" = OFF ] &&
        [ "$(priority_field "$_fca_file" own_present)" = 0 ] &&
        priority_number_valid "$(priority_field "$_fca_file" observed_ms)"
}
frequency_legacy_clear() {
    _flc_session=$(managed_get GPU_PRIORITY_SESSION '')
    [ "$(managed_get GPU_PRIORITY_BOOT '')" = "$(boot_id)" ] && [ -n "$_flc_session" ] || return 0
    priority_uuid_valid "$_flc_session" || return 1
    _flc_worker=$(managed_get FREQUENCY_GPU_WORKER_SESSION '')
    if [ -z "$_flc_worker" ] && [ "$(managed_get FREQUENCY_GPU_SESSION '')" = "$_flc_session" ] &&
            [ "$(managed_get GPU_PRIORITY_ENABLED '')" = 0 ] &&
            [ ! -e "$STATE_DIR/gpu-sessions/$_flc_session" ] && [ ! -L "$STATE_DIR/gpu-sessions/$_flc_session" ]; then
        _flc_op=$(managed_get GPU_PRIORITY_OPERATION '')
        case "$_flc_op" in ''|*[!A-Za-z0-9_-]*) return 1 ;; esac
        [ "${#_flc_op}" -le 96 ] || return 1
        _flc_meta=$JOURNAL/$_flc_op/frequency.v1
        _flc_empty=$(priority_field "$_flc_meta" worker_session) || return 1
        [ -z "$_flc_empty" ] && [ "$(priority_field "$_flc_meta" schema)" = 2 ] &&
            [ "$(priority_field "$_flc_meta" resource)" = gpu ] &&
            [ "$(priority_field "$_flc_meta" boot)" = "$(boot_id)" ] &&
            [ "$(priority_field "$_flc_meta" session)" = "$_flc_session" ] &&
            [ "$(priority_field "$_flc_meta" enabled)" = 0 ] && return 0
        return 1
    fi
    if priority_uuid_valid "$_flc_worker" &&
            [ "$(managed_get FREQUENCY_GPU_SESSION '')" = "$_flc_session" ] &&
            [ -d "$STATE_DIR/frequency-sessions/$_flc_worker/activations" ] &&
            [ ! -L "$STATE_DIR/frequency-sessions/$_flc_worker" ] &&
            [ ! -L "$STATE_DIR/frequency-sessions/$_flc_worker/activations" ]; then
        return 0
    fi
    priority_stopped_off "$_flc_session" || frequency_legacy_proven "$_flc_session"
}
frequency_legacy_proven() {
    _flp_operation=$(managed_get FREQUENCY_LEGACY_GPU_CLEAR_OPERATION '')
    case "$_flp_operation" in ''|*[!A-Za-z0-9_-]*) return 1 ;; esac
    [ "${#_flp_operation}" -le 96 ] || return 1
    _flp_meta=$JOURNAL/$_flp_operation/legacy-gpu-clear.v1
    _flp_proof=$JOURNAL/$_flp_operation/recovery.v1
    [ "$(priority_field "$_flp_meta" schema)" = 1 ] &&
        [ "$(priority_field "$_flp_meta" operation)" = "$_flp_operation" ] &&
        [ "$(priority_field "$_flp_meta" boot)" = "$(boot_id)" ] &&
        [ "$(priority_field "$_flp_meta" session)" = "$1" ] &&
        [ "$(priority_field "$_flp_meta" revision)" = "$(managed_get GPU_PRIORITY_REVISION '')" ] || return 1
    priority_owner "$1" && [ "$(priority_field "$PO_FILE" schema)" = 1 ] || return 1
    [ "$(priority_field "$_flp_proof" schema)" = 1 ] &&
        [ "$(priority_field "$_flp_proof" boot)" = "$(boot_id)" ] &&
        [ "$(priority_field "$_flp_proof" session)" = "$1" ] &&
        [ "$(priority_field "$_flp_proof" pid)" = "$PO_PID" ] &&
        [ "$(priority_field "$_flp_proof" birth)" = "$PO_BIRTH" ] &&
        [ "$(priority_field "$_flp_proof" status)" = OFF ] &&
        [ "$(priority_field "$_flp_proof" own_present)" = 0 ] &&
        priority_number_valid "$(priority_field "$_flp_proof" observed_ms)"
}
frequency_legacy_candidate() {
    _flc_prior=$(managed_get GPU_PRIORITY_SESSION '')
    priority_owner "$_flc_prior" && [ "$(priority_field "$PO_FILE" schema)" = 1 ] || return 1
    [ "$(priority_birth "$PO_PID" 2>/dev/null)" != "$PO_BIRTH" ]
}
# A cold app_process helper took more than 5 s under load, and every retry was killed the same way.
FREQUENCY_HELPER_TIMEOUT=15
# A recovery may wait about 3 s for the controller lock before the helper starts.
FREQUENCY_RECOVERY_REQUEST_TIMEOUT=$((FREQUENCY_HELPER_TIMEOUT + 10))
frequency_read_helper() {
    _frh_stage=$1; _frh_resource=$2
    shift 2
    FREQUENCY_HELPER_FAILURE=
    FREQUENCY_HELPER_EXIT=0
    if FREQUENCY_HELPER_OUTPUT=$(timeout "$FREQUENCY_HELPER_TIMEOUT" sh "$PRIORITY_LAUNCH" "$FREQUENCY_MAIN" "$@"); then
        return 0
    else
        FREQUENCY_HELPER_EXIT=$?
    fi
    case "$FREQUENCY_HELPER_EXIT" in
        75|124) _frh_outcome=timeout; FREQUENCY_HELPER_FAILURE='timed out' ;;
        137|143) _frh_outcome=interrupted; FREQUENCY_HELPER_FAILURE='was interrupted' ;;
        *) _frh_outcome=failed; FREQUENCY_HELPER_FAILURE='failed' ;;
    esac
    printf 'frequency_helper stage=%s resource=%s exit=%s outcome=%s\n' \
        "$_frh_stage" "$_frh_resource" "$FREQUENCY_HELPER_EXIT" "$_frh_outcome" >&2
    return 1
}
frequency_validate() {
    [ "$#" = 5 ] && [ "$ORIGIN" != boot ] && frequency_select "$2" &&
        frequency_directory "$STATE_DIR" || return 1
    case "$3" in 0|1) ;; *) return 1 ;; esac
    priority_number_valid "$4" && priority_number_valid "$5" &&
        [ "${#4}" -le 10 ] && [ "$4" -le 2147483647 ] &&
        [ "$(managed_get "${F_PREFIX}REVISION" 0)" = "$5" ] &&
        priority_uuid_valid "$(boot_id)" || return 1
    { frequency_legacy_clear || frequency_legacy_candidate; } || return 1
    if [ "$3" = 1 ]; then
        priority_payload_valid && [ "$4" -gt 0 ] || return 1
        if ! frequency_caps_cached_check "$2" "$4"; then
            if ! frequency_caps_cache_read >/dev/null 2>&1; then
                frequency_capabilities_all >/dev/null 2>&1 || true
            fi
            if ! frequency_caps_cached_check "$2" "$4"; then
                if ! frequency_read_helper capability "$2" check "$2" "$4"; then
                    MANAGED_VALIDATION_FAILURE="Frequency check $FREQUENCY_HELPER_FAILURE. No frequency request was submitted."
                    return 1
                fi
                if [ "$FREQUENCY_HELPER_OUTPUT" != qualified ]; then
                    printf 'frequency_helper stage=capability resource=%s exit=0 outcome=invalid-proof\n' "$2" >&2
                    MANAGED_VALIDATION_FAILURE='Frequency check returned an invalid result. No frequency request was submitted.'
                    return 1
                fi
                # The direct check qualified a lane the cache missed (partial early-boot cache). Drop the cache.
                frequency_caps_cache_invalidate
            fi
        fi
    fi
}
frequency_atomic() {
    frequency_directory "${1%/*}" && [ ! -L "$1" ] || return 1
    _fa_tmp=$(mktemp "${1%/*}/.frequency.XXXXXXXX") || return 1
    cat > "$_fa_tmp" || return 1
    managed_sync "$_fa_tmp" || return 1
    mv -f "$_fa_tmp" "$1" || return 1
    managed_sync "${1%/*}"
}
frequency_recover_exited() {
    FREQUENCY_HELPER_EXIT=0
    FREQUENCY_RECOVERY_ISSUE=
    priority_payload_valid && frequency_owner "$1" || return 1
    _fre_worker=$1; _fre_pid=$FW_PID; _fre_birth=$FW_BIRTH
    _fre_boot=$(boot_id)
    [ "$(priority_birth "$_fre_pid" 2>/dev/null)" != "$_fre_birth" ] || return 1
    _fre_pairs=
    _fre_resources=
    _fre_count=0
    for _fre_resource in gpu cpu_ufc little_headroom; do
        _fre_activation=$STATE_DIR/frequency-sessions/$_fre_worker/activations/$_fre_resource.v1
        [ -e "$_fre_activation" ] || continue
        _fre_session=$(priority_field "$_fre_activation" session) || return 1
        priority_uuid_valid "$_fre_session" || return 1
        _fre_pairs="$_fre_pairs $_fre_resource:$_fre_session"
        _fre_resources="$_fre_resources $_fre_resource"
        _fre_count=$((_fre_count + 1))
    done
    [ "$_fre_count" -gt 0 ] || return 0
    if [ "$_fre_count" -gt 1 ]; then
        if ! frequency_read_helper recovery all \
                recover-all "$STATE_DIR" "$_fre_boot" "$_fre_worker" $_fre_pairs; then
            FREQUENCY_RECOVERY_ISSUE="Previous frequency worker check $FREQUENCY_HELPER_FAILURE. No new request was dispatched."
            return 1
        fi
        _fre_cur=
        while IFS= read -r _fre_line || [ -n "$_fre_line" ]; do
            case "$_fre_line" in
                '===RECOVERY:'*'===')
                    _fre_cur=${_fre_line#===RECOVERY:}
                    _fre_cur=${_fre_cur%===}
                    case "$_fre_cur" in
                        gpu|cpu_ufc|little_headroom) : > "$TX/recovery-$_fre_cur.v1" || return 1 ;;
                        *)
                            FREQUENCY_RECOVERY_ISSUE='Previous frequency worker returned an invalid cleanup proof. No new request was dispatched.'
                            return 1 ;;
                    esac ;;
                *)
                    [ -n "$_fre_cur" ] || continue
                    printf '%s\n' "$_fre_line" >> "$TX/recovery-$_fre_cur.v1" || return 1 ;;
            esac
        done <<EOF_RECOVERY_ALL
$FREQUENCY_HELPER_OUTPUT
EOF_RECOVERY_ALL
    else
        _fre_resource=${_fre_resources# }
        _fre_session=${_fre_pairs#*:}
        if ! frequency_read_helper recovery "$_fre_resource" \
                recover "$_fre_resource" "$STATE_DIR" "$_fre_boot" "$_fre_worker" "$_fre_session"; then
            FREQUENCY_RECOVERY_ISSUE="Previous frequency worker check $FREQUENCY_HELPER_FAILURE. No new request was dispatched."
            return 1
        fi
        printf '%s\n' "$FREQUENCY_HELPER_OUTPUT" > "$TX/recovery-$_fre_resource.v1" || return 1
    fi
    for _fre_pair in $_fre_pairs; do
        _fre_resource=${_fre_pair%%:*}
        _fre_session=${_fre_pair#*:}
        _fre_file=$TX/recovery-$_fre_resource.v1
        managed_sync "$_fre_file" "$TX" || return 1
        [ "$(priority_field "$_fre_file" schema)" = 2 ] &&
            [ "$(priority_field "$_fre_file" resource)" = "$_fre_resource" ] &&
            [ "$(priority_field "$_fre_file" boot)" = "$_fre_boot" ] &&
            [ "$(priority_field "$_fre_file" worker_session)" = "$_fre_worker" ] &&
            [ "$(priority_field "$_fre_file" session)" = "$_fre_session" ] &&
            [ "$(priority_field "$_fre_file" pid)" = "$_fre_pid" ] &&
            [ "$(priority_field "$_fre_file" birth)" = "$_fre_birth" ] &&
            [ "$(priority_field "$_fre_file" status)" = OFF ] &&
            [ "$(priority_field "$_fre_file" own_present)" = 0 ] &&
            priority_number_valid "$(priority_field "$_fre_file" observed_ms)" || {
                printf 'frequency_helper stage=recovery resource=%s exit=0 outcome=invalid-proof\n' "$_fre_resource" >&2
                FREQUENCY_RECOVERY_ISSUE='Previous frequency worker returned an invalid cleanup proof. No new request was dispatched.'
                return 1
            }
    done
}
frequency_effect() {
    _fe_resource=$2; _fe_on=$3; _fe_max=$4; _fe_boot=$(boot_id)
    _fe_legacy_clear=
    if ! frequency_legacy_clear; then
        _fe_legacy_session=$(managed_get GPU_PRIORITY_SESSION '')
        _fe_legacy_revision=$(managed_get GPU_PRIORITY_REVISION '')
        if ! frequency_legacy_candidate || ! priority_recover_exited "$_fe_legacy_session"; then
            managed_receipt UNCERTAIN 'Previous GPU worker withdrawal is unverified. No shared request was dispatched.' >/dev/null
            return
        fi
        printf 'schema=1\nboot=%s\nsession=%s\nrevision=%s\noperation=%s\n' \
            "$_fe_boot" "$_fe_legacy_session" "$_fe_legacy_revision" "$TXID" > "$TX/legacy-gpu-clear.v1" || return 1
        managed_sync "$TX/legacy-gpu-clear.v1" "$TX" || return 1
        _fe_legacy_clear=$TXID
    fi
    frequency_select "$_fe_resource" || return 1
    _fe_worker=$(managed_get FREQUENCY_WORKER_SESSION '')
    _fe_live=0; _fe_start=0; _fe_dispatch=0; _fe_session=
    if [ "$(managed_get FREQUENCY_WORKER_BOOT '')" = "$_fe_boot" ] && [ -n "$_fe_worker" ]; then
        priority_uuid_valid "$_fe_worker" || return 1
        if frequency_live "$_fe_worker"; then _fe_live=1
        elif ! frequency_recover_exited "$_fe_worker"; then
            managed_receipt UNCERTAIN "${FREQUENCY_RECOVERY_ISSUE:-Previous frequency worker is unverified. No new request was dispatched.}" >/dev/null
            return
        fi
    else _fe_worker=
    fi
    frequency_select "$_fe_resource" || return 1
    _fe_activation=
    if [ "$_fe_live" = 0 ] && [ "$_fe_on" = 0 ] && [ -n "$_fe_worker" ]; then
        _fe_old_activation=$STATE_DIR/frequency-sessions/$_fe_worker/activations/$_fe_resource.v1
        if [ -e "$_fe_old_activation" ]; then
            _fe_session=$(priority_field "$_fe_old_activation" session) || return 1
            priority_uuid_valid "$_fe_session" || return 1
        fi
    fi
    if [ "$_fe_live" = 1 ]; then
        _fe_activation=$STATE_DIR/frequency-sessions/$_fe_worker/activations/$_fe_resource.v1
        if [ -e "$_fe_activation" ]; then
            _fe_session=$(priority_field "$_fe_activation" session) || return 1
            frequency_resource_owner "$_fe_resource" "$_fe_session" "$_fe_worker" || return 1
            [ "$FR_PID:$FR_BIRTH" = "$FW_PID:$FW_BIRTH" ] || return 1
            if [ "$_fe_on" = 1 ] && [ "$FR_PHASE" = STOPPED ]; then
                if ! frequency_cleanup_absent "$_fe_resource" "$_fe_session" "$_fe_worker"; then
                    managed_receipt REJECTED 'The prior resource request is unverified. Use Off and review its result.' >/dev/null
                    return
                fi
                _fe_session= # A failed lane requires a fresh explicit resource session.
            fi
        fi
    fi
    if [ -z "$_fe_session" ]; then
        _fe_session=$(cat "$PROC_ROOT/sys/kernel/random/uuid") || return 1
        priority_uuid_valid "$_fe_session" || return 1
        if [ "$_fe_on" = 1 ]; then
            _fe_dispatch=1
            frequency_parent "$STATE_DIR/$F_BUCKET" || return 1
            mkdir "$STATE_DIR/$F_BUCKET/$_fe_session" || return 1
            mkdir "$STATE_DIR/$F_BUCKET/$_fe_session/results" || return 1
            managed_sync "$STATE_DIR/$F_BUCKET/$_fe_session/results" "$STATE_DIR/$F_BUCKET/$_fe_session" "$STATE_DIR/$F_BUCKET" "$STATE_DIR" || return 1
        fi
    fi
    if [ "$_fe_on" = 1 ] && [ "$_fe_live" = 0 ]; then
        _fe_worker=$(cat "$PROC_ROOT/sys/kernel/random/uuid") || return 1
        priority_uuid_valid "$_fe_worker" || return 1
        frequency_parent "$STATE_DIR/frequency-sessions" || return 1
        mkdir "$STATE_DIR/frequency-sessions/$_fe_worker" || return 1
        mkdir "$STATE_DIR/frequency-sessions/$_fe_worker/activations" || return 1
        managed_sync "$STATE_DIR/frequency-sessions/$_fe_worker/activations" "$STATE_DIR/frequency-sessions/$_fe_worker" "$STATE_DIR/frequency-sessions" "$STATE_DIR" || return 1
        _fe_start=1
    fi
    printf 'schema=2\nresource=%s\nboot=%s\nworker_session=%s\nsession=%s\nrevision=%s\noperation=%s\nenabled=%s\nmax_khz=%s\n' \
        "$_fe_resource" "$_fe_boot" "$_fe_worker" "$_fe_session" "$REV" "$TXID" "$_fe_on" "$_fe_max" > "$TX/frequency.v1" || return 1
    managed_sync "$TX/frequency.v1" "$TX" || return 1
    frequency_select "$_fe_resource" || return 1
    set -- "${F_PREFIX}SCHEMA" 1 "${F_PREFIX}BOOT" "$_fe_boot" \
        "${F_PREFIX}SESSION" "$_fe_session" "${F_PREFIX}OPERATION" "$TXID" \
        "${F_PREFIX}REVISION" "$REV" "${F_PREFIX}ENABLED" "$_fe_on" "${F_PREFIX}MAX_KHZ" "$_fe_max" \
        "$F_WORKER_KEY" "$_fe_worker" "$F_OWNER_SESSION" "$_fe_session" \
        "$F_RESTORE_KEY" ''
    if [ "$_fe_start" = 1 ]; then
        set -- "$@" FREQUENCY_WORKER_BOOT "$_fe_boot" FREQUENCY_WORKER_SESSION "$_fe_worker"
    fi
    if [ -n "$_fe_legacy_clear" ]; then
        set -- "$@" FREQUENCY_LEGACY_GPU_CLEAR_OPERATION "$_fe_legacy_clear"
    fi
    managed_set_policy "$@" || return 1
    if [ "$_fe_dispatch" = 1 ]; then
        printf 'schema=1\nresource=%s\nboot=%s\nsession=%s\nworker_session=%s\nrevision=%s\noperation=%s\n' \
            "$_fe_resource" "$_fe_boot" "$_fe_session" "$_fe_worker" "$REV" "$TXID" | \
            frequency_atomic "$STATE_DIR/frequency-sessions/$_fe_worker/activations/$_fe_resource.v1" || return 1
    fi
    if [ "$_fe_start" = 1 ]; then
        _fe_dir=$STATE_DIR/frequency-sessions/$_fe_worker
        nohup sh "$PRIORITY_LAUNCH" "$FREQUENCY_MAIN" \
            "$STATE_DIR" "$_fe_boot" "$_fe_worker" </dev/null > "$_fe_dir/worker.log" 2>&1 &
        FW_PID=$!; FW_BIRTH=$(priority_birth "$FW_PID" 2>/dev/null) || return 1
        printf 'schema=2\nboot=%s\nworker_session=%s\npid=%s\nbirth=%s\nphase=STARTING\n' \
            "$_fe_boot" "$_fe_worker" "$FW_PID" "$FW_BIRTH" | frequency_atomic "$_fe_dir/launch.v1" || return 1
    fi
    if [ "$_fe_dispatch" = 1 ]; then
        printf 'schema=2\nresource=%s\nboot=%s\nworker_session=%s\nsession=%s\npid=%s\nbirth=%s\nphase=STARTING\n' \
            "$_fe_resource" "$_fe_boot" "$_fe_worker" "$_fe_session" "$FW_PID" "$FW_BIRTH" | \
            frequency_atomic "$STATE_DIR/$F_BUCKET/$_fe_session/launch.v1" || return 1
    elif [ "$_fe_on" = 0 ] && { [ "$_fe_live" = 0 ] || [ ! -e "$_fe_activation" ]; }; then
        managed_receipt APPLIED 'Frequency request is off; no resource was dispatched.' >/dev/null
    fi
}
frequency_pending_reply() {
    printf '{"schema":1,"id":"%s","revision":%s,"result":"PENDING","message":"Frequency request is awaiting worker readback."}\n' "$TXID" "$REV"
}
frequency_snapshot() {
    printf 'boot=%s\n' "$(boot_id)"
    [ ! -r "$MANAGED" ] || cat "$MANAGED"
}
frequency_reconcile() {
    _fr_meta=$TX/frequency.v1
    _fr_resource=$(priority_field "$_fr_meta" resource) || return 1
    frequency_select "$_fr_resource" || return 1
    _fr_boot=$(priority_field "$_fr_meta" boot) || return 1
    _fr_worker=$(priority_field "$_fr_meta" worker_session) || return 1
    _fr_session=$(priority_field "$_fr_meta" session) || return 1
    priority_uuid_valid "$_fr_boot" && priority_uuid_valid "$_fr_worker" && priority_uuid_valid "$_fr_session" || return 1
    [ "$(priority_field "$_fr_meta" schema)" = 2 ] &&
        [ "$(priority_field "$_fr_meta" operation)" = "$TXID" ] &&
        [ "$(priority_field "$_fr_meta" revision)" = "$REV" ] || return 1
    _fr_result=$STATE_DIR/$F_BUCKET/$_fr_session/results/$REV.$TXID
    if [ -f "$_fr_result" ]; then
        frequency_resource_owner "$_fr_resource" "$_fr_session" "$_fr_worker" || return 1
        [ "$(priority_field "$_fr_result" schema)" = 2 ] &&
            [ "$(priority_field "$_fr_result" resource)" = "$_fr_resource" ] &&
            [ "$(priority_field "$_fr_result" boot)" = "$_fr_boot" ] &&
            [ "$(priority_field "$_fr_result" worker_session)" = "$_fr_worker" ] &&
            [ "$(priority_field "$_fr_result" session)" = "$_fr_session" ] &&
            [ "$(priority_field "$_fr_result" operation)" = "$TXID" ] &&
            [ "$(priority_field "$_fr_result" revision)" = "$REV" ] &&
            [ "$(priority_field "$_fr_result" enabled)" = "$(priority_field "$_fr_meta" enabled)" ] &&
            [ "$(priority_field "$_fr_result" max_khz)" = "$(priority_field "$_fr_meta" max_khz)" ] &&
            [ "$(priority_field "$_fr_result" pid)" = "$FR_PID" ] &&
            [ "$(priority_field "$_fr_result" birth)" = "$FR_BIRTH" ] || return 1
        cp "$_fr_result" "$TX/worker-result.v1" || return 1
        managed_sync "$TX/worker-result.v1" "$TX" || return 1
        case "$(priority_field "$_fr_result" status)" in
            ACTIVE) [ "$(priority_field "$_fr_result" enabled)" = 1 ] &&
                [ "$(priority_field "$_fr_result" own_present)" = 1 ] &&
                priority_number_valid "$(priority_field "$_fr_result" observed_ms)" || return 1
                managed_receipt APPLIED 'Owned frequency request verified.' >/dev/null ;;
            OFF) [ "$(priority_field "$_fr_result" own_present)" = 0 ] &&
                priority_number_valid "$(priority_field "$_fr_result" observed_ms)" || return 1
                if [ "$(priority_field "$_fr_result" enabled)" = 0 ]; then
                    managed_receipt APPLIED 'Owned frequency request withdrawn.' >/dev/null
                elif frequency_state_document "$_fr_result" && frequency_state_has 16384 && [ "$FSD_POLICY" = 1 ]; then
                    managed_receipt ACCEPTED 'Priority selection saved; its effect is paused by battery clocks.' >/dev/null
                else return 1
                fi ;;
            SUPERSEDED) managed_receipt SUPERSEDED 'A newer resource request replaced this edit.' >/dev/null ;;
            REJECTED) managed_receipt REJECTED 'The exact frequency request was refused.' >/dev/null ;;
            CONFLICT|UNCERTAIN|SESSION_CHANGED) managed_receipt UNCERTAIN 'Frequency ownership or effect could not be verified.' >/dev/null ;;
            *) return 1 ;;
        esac
    elif [ "$_fr_boot" != "$(boot_id)" ]; then
        managed_receipt UNCERTAIN 'Device restarted before request verification.' >/dev/null
    elif [ "$(managed_get "${F_PREFIX}REVISION" 0)" -gt "$REV" ]; then
        managed_receipt SUPERSEDED 'A newer resource request replaced this edit.' >/dev/null
    elif frequency_live "$_fr_worker" && frequency_resource_owner "$_fr_resource" "$_fr_session" "$_fr_worker" &&
            [ "$FR_PID:$FR_BIRTH" = "$FW_PID:$FW_BIRTH" ]; then
        : # The worker may be verifying a failed lane's new explicit Off.
    else
        managed_receipt UNCERTAIN 'Frequency worker stopped before request verification.' >/dev/null
    fi
}
frequency_state_text() {
    FST_TEXT=
    [ -r "$1" ] || return 1
    if [ -n "${KSH_VERSION:-}" ]; then FST_TEXT=$(< "$1")
    else FST_TEXT=$(cat "$1")
    fi
}
frequency_state_document() {
    [ -f "$1" ] && [ ! -L "$1" ] || return 1
    frequency_state_text "$1" || return 1
    _fsd_document=$FST_TEXT
    FSD_SEEN=0; FSD_DUPLICATE=0
    FSD_SCHEMA=; FSD_BOOT=; FSD_WORKER=; FSD_RESOURCE=; FSD_SESSION=
    FSD_PID=; FSD_BIRTH=; FSD_PHASE=; FSD_STATUS=; FSD_OBSERVED=
    FSD_REVISION=; FSD_UNTIL=; FSD_PRESENT=; FSD_RETIREMENT=; FSD_POLICY=
    FSD_OPERATION=; FSD_ENABLED=; FSD_MAX=
    _fsd_key=; _fsd_value=
    while IFS='=' read -r _fsd_key _fsd_value || [ -n "$_fsd_key$_fsd_value" ]; do
        _fsd_bit=0
        case "$_fsd_key" in
            schema) _fsd_bit=1; FSD_SCHEMA=$_fsd_value ;;
            boot) _fsd_bit=2; FSD_BOOT=$_fsd_value ;;
            worker_session) _fsd_bit=4; FSD_WORKER=$_fsd_value ;;
            resource) _fsd_bit=8; FSD_RESOURCE=$_fsd_value ;;
            session) _fsd_bit=16; FSD_SESSION=$_fsd_value ;;
            pid) _fsd_bit=32; FSD_PID=$_fsd_value ;;
            birth) _fsd_bit=64; FSD_BIRTH=$_fsd_value ;;
            phase) _fsd_bit=128; FSD_PHASE=$_fsd_value ;;
            status) _fsd_bit=256; FSD_STATUS=$_fsd_value ;;
            observed_ms) _fsd_bit=512; FSD_OBSERVED=$_fsd_value ;;
            revision) _fsd_bit=1024; FSD_REVISION=$_fsd_value ;;
            possible_until_ms) _fsd_bit=2048; FSD_UNTIL=$_fsd_value ;;
            own_present) _fsd_bit=4096; FSD_PRESENT=$_fsd_value ;;
            retirement_schema) _fsd_bit=8192; FSD_RETIREMENT=$_fsd_value ;;
            policy_suspended) _fsd_bit=16384; FSD_POLICY=$_fsd_value ;;
            operation) _fsd_bit=32768; FSD_OPERATION=$_fsd_value ;;
            enabled) _fsd_bit=65536; FSD_ENABLED=$_fsd_value ;;
            max_khz) _fsd_bit=131072; FSD_MAX=$_fsd_value ;;
        esac
        FSD_DUPLICATE=$((FSD_DUPLICATE | (FSD_SEEN & _fsd_bit)))
        FSD_SEEN=$((FSD_SEEN | _fsd_bit))
    done <<EOF_FREQUENCY_DOCUMENT
$_fsd_document
EOF_FREQUENCY_DOCUMENT
}
frequency_state_has() {
    [ "$((FSD_SEEN & $1))" = "$1" ] && [ "$((FSD_DUPLICATE & $1))" = 0 ]
}
frequency_state_worker() {
    priority_uuid_valid "$1" || return 1
    FW_DIR=$STATE_DIR/frequency-sessions/$1
    frequency_directory "$FW_DIR" || return 1
    FW_FILE=$FW_DIR/owner.v1
    [ -e "$FW_FILE" ] || FW_FILE=$FW_DIR/launch.v1
    frequency_state_document "$FW_FILE" && frequency_state_has 231 &&
        [ "$FSD_SCHEMA" = 2 ] && [ "$FSD_BOOT" = "$2" ] &&
        [ "$FSD_WORKER" = "$1" ] || return 1
    FW_PID=$FSD_PID; FW_BIRTH=$FSD_BIRTH; FW_PHASE=$FSD_PHASE
    priority_number_valid "$FW_PID" && priority_number_valid "$FW_BIRTH" &&
        [ "$FW_PID" -gt 0 ] && [ "$FW_BIRTH" -gt 0 ] || return 1
    case "$FW_PHASE" in STARTING|RUNNING|STOPPED) ;; *) return 1 ;; esac
}
frequency_state_resource() {
    frequency_select "$1" && priority_uuid_valid "$2" && priority_uuid_valid "$3" || return 1
    FR_DIR=$STATE_DIR/$F_BUCKET/$2
    frequency_directory "$FR_DIR" || return 1
    FR_FILE=$FR_DIR/owner.v1
    [ -e "$FR_FILE" ] || FR_FILE=$FR_DIR/launch.v1
    frequency_state_document "$FR_FILE" && frequency_state_has 255 &&
        [ "$FSD_SCHEMA" = 2 ] && [ "$FSD_RESOURCE" = "$1" ] &&
        [ "$FSD_BOOT" = "$4" ] && [ "$FSD_WORKER" = "$3" ] &&
        [ "$FSD_SESSION" = "$2" ] || return 1
    FR_PID=$FSD_PID; FR_BIRTH=$FSD_BIRTH; FR_PHASE=$FSD_PHASE
    priority_number_valid "$FR_PID" && priority_number_valid "$FR_BIRTH" &&
        [ "$FR_PID" -gt 0 ] && [ "$FR_BIRTH" -gt 0 ] || return 1
    case "$FR_PHASE" in STARTING|RUNNING|STOPPED) ;; *) return 1 ;; esac
}
frequency_state_intent() {
    FSI_OPERATION=; FSI_REVISION=; FSI_ENABLED=; FSI_MAX=; FSI_SESSION=
    FSI_WORKER=; FSI_BOOT=; FSI_OWNER=; FSI_GLOBAL_REVISION=0
    FSI_GLOBAL_WORKER=; FSI_GLOBAL_BOOT=
    [ -r "$MANAGED" ] || return 0
    frequency_state_text "$MANAGED" || return 1
    while IFS='=' read -r _fsi_key _fsi_value || [ -n "$_fsi_key$_fsi_value" ]; do
        case "$_fsi_key" in
            "${F_PREFIX}OPERATION") FSI_OPERATION=$_fsi_value ;;
            "${F_PREFIX}REVISION") FSI_REVISION=$_fsi_value ;;
            "${F_PREFIX}ENABLED") FSI_ENABLED=$_fsi_value ;;
            "${F_PREFIX}MAX_KHZ") FSI_MAX=$_fsi_value ;;
            "${F_PREFIX}SESSION") FSI_SESSION=$_fsi_value ;;
            "$F_WORKER_KEY") FSI_WORKER=$_fsi_value ;;
            "${F_PREFIX}BOOT") FSI_BOOT=$_fsi_value ;;
            "$F_OWNER_SESSION") FSI_OWNER=$_fsi_value ;;
            REVISION) FSI_GLOBAL_REVISION=${_fsi_value:-0} ;;
            FREQUENCY_WORKER_SESSION) FSI_GLOBAL_WORKER=$_fsi_value ;;
            FREQUENCY_WORKER_BOOT) FSI_GLOBAL_BOOT=$_fsi_value ;;
        esac
    done <<EOF_FREQUENCY_INTENT
$FST_TEXT
EOF_FREQUENCY_INTENT
}

frequency_state_uptime() {
    if IFS=' ' read -r _fsu_up _fsu_idle < "$PROC_ROOT/uptime"; then
        case "$_fsu_up" in
            *[!0-9.]*|*.*.*|.*) ;;
            *.[0-9][0-9])
                _fst_read_ms=${_fsu_up%.*}${_fsu_up#*.}0
                _fst_read_ms=${_fst_read_ms#"${_fst_read_ms%%[!0]*}"}
                _fst_read_ms=${_fst_read_ms:-0}
                return ;;
        esac
    fi
    _fst_read_ms=$(awk '{printf "%.0f", $1*1000}' "$PROC_ROOT/uptime" 2>/dev/null)
    priority_number_valid "$_fst_read_ms" || _fst_read_ms=null
}

frequency_state_recovered_off() {
    [ "$_fst_owner_match" = 1 ] && [ "$_fst_alive" = false ] &&
        [ "$_fst_kind" = shared ] && [ "$_fst_current" = true ] &&
        [ "$_fst_on" = false ] && priority_number_valid "$_fst_rev" &&
        priority_number_valid "$_fst_max" && [ -d "${TX:-}" ] && [ ! -L "$TX" ] || return 1
    case "$_fst_receipt" in
        "{\"schema\":1,\"id\":\"$_fst_operation\",\"revision\":$_fst_rev,\"result\":\"APPLIED\",\"message\":"*) ;;
        *) return 1 ;;
    esac
    frequency_state_document "$TX/frequency.v1" && frequency_state_has 230431 &&
        [ "$FSD_SCHEMA" = 2 ] && [ "$FSD_BOOT" = "$_fst_current_boot" ] &&
        [ "$FSD_RESOURCE" = "$_fst_resource" ] && [ "$FSD_WORKER" = "$_fst_worker" ] &&
        [ "$FSD_SESSION" = "$_fst_session" ] && [ "$FSD_OPERATION" = "$_fst_operation" ] &&
        [ "$FSD_REVISION" = "$_fst_rev" ] && [ "$FSD_ENABLED" = 0 ] &&
        [ "$FSD_MAX" = "$_fst_max" ] || return 1
    frequency_state_document "$TX/recovery-$_fst_resource.v1" && frequency_state_has 4991 &&
        [ "$FSD_SCHEMA" = 2 ] && [ "$FSD_BOOT" = "$_fst_current_boot" ] &&
        [ "$FSD_RESOURCE" = "$_fst_resource" ] && [ "$FSD_WORKER" = "$_fst_worker" ] &&
        [ "$FSD_SESSION" = "$_fst_session" ] && [ "$FSD_PID" = "$FW_PID" ] &&
        [ "$FSD_BIRTH" = "$FW_BIRTH" ] && [ "$FSD_STATUS" = OFF ] && [ "$FSD_PRESENT" = 0 ] &&
        priority_number_valid "$FSD_OBSERVED" && priority_number_valid "$_fst_read_ms" &&
        [ "$FSD_OBSERVED" -le "$_fst_read_ms" ] || return 1
    _fst_status=OFF; _fst_observed=$FSD_OBSERVED; _fst_observed_rev=$_fst_rev
    _fst_present=false; _fst_until=0; _fst_policy=false
}

frequency_state() {
    [ "$#" = 1 ] && frequency_select "$1" || return 1
    _fst_resource=$1; _fst_receipt=null
    frequency_state_text "$PROC_ROOT/sys/kernel/random/boot_id" || return 1
    _fst_current_boot=${FST_TEXT%%"
"*}
    priority_uuid_valid "$_fst_current_boot" || return 1
    frequency_state_intent || return 1
    _fst_operation=$FSI_OPERATION
    _fst_operation_json=null
    case "$_fst_operation" in ''|*[!A-Za-z0-9_-]*) ;;
        *) [ "${#_fst_operation}" -le 96 ] || return 1
            _fst_operation_json=\"$_fst_operation\"
            TXID=$_fst_operation; TX=$JOURNAL/$TXID
            if [ -r "$TX/request" ] && [ -r "$TX/frequency.v1" ]; then
                frequency_state_document "$TX/frequency.v1" && frequency_state_has 8 &&
                    [ "$FSD_RESOURCE" = "$_fst_resource" ] || return 1
                frequency_state_text "$TX/revision" || return 1
                REV=$FST_TEXT
                priority_number_valid "$REV" || return 1
                if [ ! -r "$TX/receipt.json" ]; then
                    frequency_reconcile || managed_receipt UNCERTAIN 'Frequency worker receipt could not be reconciled.' >/dev/null || return 1
                    frequency_select "$_fst_resource" && frequency_state_intent || return 1
                fi
                if [ -r "$TX/receipt.json" ]; then
                    frequency_state_text "$TX/receipt.json" || return 1
                    _fst_receipt=$FST_TEXT
                fi
            elif [ -r "$TX/frequency-recovery.v1" ] && [ -r "$TX/recovery-started.v1" ]; then
                [ "$(priority_field "$TX/recovery-started.v1" "${_fst_resource}_session")" = "$FSI_SESSION" ] &&
                    [ "$(priority_field "$TX/recovery-started.v1" revision)" = "$FSI_REVISION" ] &&
                    [ "$(priority_field "$TX/recovery-started.v1" operation)" = "$TXID" ] || return 1
                if [ -r "$TX/receipt.json" ]; then
                    frequency_state_text "$TX/receipt.json" || return 1
                    _fst_receipt=$FST_TEXT
                fi
            fi ;;
    esac
    frequency_select "$_fst_resource" || return 1
    _fst_rev=$FSI_REVISION
    priority_number_valid "$_fst_rev" || _fst_rev=null
    _fst_on=$FSI_ENABLED
    case "$_fst_on" in 0) _fst_on=false ;; 1) _fst_on=true ;; *) _fst_on=null ;; esac
    _fst_max=$FSI_MAX
    priority_number_valid "$_fst_max" || _fst_max=null
    _fst_session=$FSI_SESSION
    _fst_worker=$FSI_WORKER
    _fst_boot=$FSI_BOOT
    _fst_kind=none
    if [ "$_fst_rev" != null ]; then
        if [ "$FSI_OWNER" = "$_fst_session" ]; then _fst_kind=shared
        elif [ "$_fst_resource" = gpu ]; then _fst_kind=legacy
        else _fst_kind=unknown
        fi
    fi
    _fst_legacy_absent=false
    if [ "$_fst_kind" = legacy ] && frequency_legacy_clear; then _fst_legacy_absent=true; fi
    _fst_session_json=null; _fst_worker_json=null; _fst_boot_json=null; _fst_current=false
    priority_uuid_valid "$_fst_session" && _fst_session_json=\"$_fst_session\"
    priority_uuid_valid "$_fst_worker" && _fst_worker_json=\"$_fst_worker\"
    if priority_uuid_valid "$_fst_boot"; then
        _fst_boot_json=\"$_fst_boot\"
        [ "$_fst_boot" != "$_fst_current_boot" ] || _fst_current=true
    fi
    _fst_phase=UNKNOWN; _fst_lane=UNKNOWN; _fst_alive=false; _fst_owner_match=0
    _fst_policy=false
    _fst_status=UNKNOWN; _fst_observed=null; _fst_observed_rev=null; _fst_present=null; _fst_until=null
    if frequency_state_worker "$_fst_worker" "$_fst_current_boot" && frequency_state_resource "$_fst_resource" "$_fst_session" "$_fst_worker" "$_fst_current_boot" &&
            [ "$FR_PID:$FR_BIRTH" = "$FW_PID:$FW_BIRTH" ]; then
        _fst_phase=$FW_PHASE; _fst_lane=$FR_PHASE
        _fst_owner_match=1
        if priority_read_birth "$FW_PID" 2>/dev/null && [ "$PRIORITY_BIRTH" = "$FW_BIRTH" ]; then
            _fst_alive=true
        fi
        if frequency_state_document "$FR_DIR/status.v1" 2>/dev/null && frequency_state_has 127 &&
                [ "$FSD_SCHEMA" = 2 ] && [ "$FSD_BOOT" = "$_fst_current_boot" ] &&
                [ "$FSD_RESOURCE" = "$_fst_resource" ] && [ "$FSD_WORKER" = "$_fst_worker" ] &&
                [ "$FSD_SESSION" = "$_fst_session" ] && [ "$FSD_PID" = "$FW_PID" ] &&
                [ "$FSD_BIRTH" = "$FW_BIRTH" ]; then
            if frequency_state_has 256; then
                case "$FSD_STATUS" in ACTIVE|ACTIVE_CACHED|OBSERVATION_PENDING|OFF|SUPERSEDED|REJECTED|CONFLICT|UNCERTAIN|SESSION_CHANGED) _fst_status=$FSD_STATUS ;; esac
            fi
            if frequency_state_has 16384 && [ "$FSD_POLICY" = 1 ]; then _fst_policy=true; fi
            if frequency_state_has 512 && priority_number_valid "$FSD_OBSERVED"; then _fst_observed=$FSD_OBSERVED; fi
            if frequency_state_has 1024 && priority_number_valid "$FSD_REVISION"; then _fst_observed_rev=$FSD_REVISION; fi
            if frequency_state_has 2048 && priority_number_valid "$FSD_UNTIL"; then _fst_until=$FSD_UNTIL; fi
            if frequency_state_has 4096; then
                case "$FSD_PRESENT" in 0) _fst_present=false ;; 1) _fst_present=true ;; esac
            fi
        fi
    fi
    frequency_state_uptime 2>/dev/null
    frequency_state_recovered_off || :
    managed_scalar "{\"schema\":2,\"resource\":\"$_fst_resource\",\"owner_kind\":\"$_fst_kind\",\"legacy_absence_verified\":$_fst_legacy_absent,\"boot\":\"$_fst_current_boot\",\"revision\":$FSI_GLOBAL_REVISION,\"resource_revision\":$_fst_rev,\"desired_enabled\":$_fst_on,\"max_khz\":$_fst_max,\"session\":$_fst_session_json,\"worker_session\":$_fst_worker_json,\"intent_boot\":$_fst_boot_json,\"session_current_boot\":$_fst_current,\"worker_phase\":\"$_fst_phase\",\"resource_phase\":\"$_fst_lane\",\"worker_alive\":$_fst_alive,\"observed_status\":\"$_fst_status\",\"observed_ms\":$_fst_observed,\"observed_revision\":$_fst_observed_rev,\"observed_own_present\":$_fst_present,\"policy_suspended\":$_fst_policy,\"read_ms\":$_fst_read_ms,\"possible_until_ms\":$_fst_until,\"operation\":$_fst_operation_json,\"receipt\":$_fst_receipt}
"
}

frequency_states() {
    [ "$#" = 0 ] || return 1
    managed_scalar '{"schema":1,"gpu":'
    frequency_state gpu || return 1
    _fss_legacy=$_fst_kind
    managed_scalar ',"cpu_ufc":'
    frequency_state cpu_ufc || return 1
    managed_scalar ',"little_headroom":'
    frequency_state little_headroom || return 1
    managed_scalar ',"legacy_gpu":'
    if [ "$_fss_legacy" = legacy ]; then priority_state || return 1
    else managed_scalar 'null'
    fi
    managed_scalar ',"recovery":'
    frequency_recovery_capability "$_fst_current_boot" "$FSI_GLOBAL_REVISION" "$FSI_GLOBAL_WORKER" "$FSI_GLOBAL_BOOT" || return 1
    managed_scalar '}
'
}
