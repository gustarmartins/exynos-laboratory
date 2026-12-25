# Sourced by exynos2200-perfctl.
# EXYNOS_PERF_FREQUENCY_CAPS_BATCH=1
PRIORITY_JAR=${0%/*}/../framework/exynos2200-perf-worker.jar
PRIORITY_LAUNCH=${0%/*}/exynos2200-frequency-java
PRIORITY_MAIN=com.mekki.exynos2200.worker.ManagedGpuPriorityWorker
FREQUENCY_MAIN=com.mekki.exynos2200.worker.ManagedFrequencyPriorityWorker

priority_uuid_valid() {
    [ "${#1}" = 36 ] || return 1
    _pu_tail=$1
    _pu_a=${_pu_tail%%-*}; _pu_tail=${_pu_tail#*-}
    _pu_b=${_pu_tail%%-*}; _pu_tail=${_pu_tail#*-}
    _pu_c=${_pu_tail%%-*}; _pu_tail=${_pu_tail#*-}
    _pu_d=${_pu_tail%%-*}; _pu_e=${_pu_tail#*-}
    [ "${#_pu_a}:${#_pu_b}:${#_pu_c}:${#_pu_d}:${#_pu_e}" = 8:4:4:4:12 ] || return 1
    case "$_pu_a$_pu_b$_pu_c$_pu_d$_pu_e" in *[!0-9a-f]*) return 1 ;; esac
}
priority_number_valid() {
    case "$1" in 0) return 0 ;; [1-9]*) ;; *) return 1 ;; esac
    case "$1" in *[!0-9]*) return 1 ;; esac
}
priority_payload_valid() {
    [ -x "$PERF_FSYNC" ] && [ "$("$PERF_FSYNC" --version)" = exynos2200-perf-fsync/1 ] || return 1
    [ -f "$PRIORITY_JAR" ] && [ ! -L "$PRIORITY_JAR" ] || return 1
    [ -f "$PRIORITY_LAUNCH" ] && [ ! -L "$PRIORITY_LAUNCH" ] || return 1
    _pp_digest=$(cat "$PRIORITY_JAR.sha256" 2>/dev/null) || return 1
    case "$_pp_digest" in ''|*[!0-9a-f]*) return 1 ;; esac
    [ "${#_pp_digest}" = 64 ] &&
        [ "$(sha256sum "$PRIORITY_JAR" | cut -d ' ' -f1)" = "$_pp_digest" ]
}
priority_firmware_candidate() {
    # Gate on HyPer being present, not on a firmware fingerprint.
    case "$(getprop ro.product.manufacturer)" in
        [Ss][Aa][Mm][Ss][Uu][Nn][Gg]) ;;
        *) return 1 ;;
    esac
    [ -r /vendor/lib64/libhyper.so ] || service check CustomFrequencyManagerService 2>/dev/null | grep -qx 'Service CustomFrequencyManagerService: found'
}
priority_capabilities() {
    priority_firmware_candidate || return 1
    priority_payload_valid || return 1
    timeout 5 sh "$PRIORITY_LAUNCH" "$PRIORITY_MAIN" capabilities
}
frequency_capabilities() {
    # CPU values are UFC selectors, not cluster clocks. Read-only.
    [ "$#" = 1 ] || return 1
    case "$1" in gpu|cpu_ufc|little_headroom) ;; *) return 1 ;; esac
    priority_firmware_candidate || return 1
    priority_payload_valid || return 1
    timeout 5 sh "$PRIORITY_LAUNCH" "$FREQUENCY_MAIN" capabilities "$1"
}
frequency_caps_cache_file() {
    printf '%s/caps-cache.v1' "$STATE_DIR"
}
frequency_caps_json_usable() {
    case "$1" in
        *'"available":true'*|*'"available": true'*) return 0 ;;
        *) return 1 ;;
    esac
}
frequency_caps_cache_invalidate() {
    rm -f "$(frequency_caps_cache_file)" 2>/dev/null || true
}
frequency_caps_cache_read() {
    _fcc_file=$(frequency_caps_cache_file)
    [ -f "$_fcc_file" ] && [ ! -L "$_fcc_file" ] || return 1
    _fcc_boot=$(priority_field "$_fcc_file" boot) || return 1
    _fcc_sha=$(priority_field "$_fcc_file" jar_sha) || return 1
    [ "$_fcc_boot" = "$(boot_id)" ] && [ "$_fcc_sha" = "$_pp_digest" ] || return 1
    _fcc_json=$(sed -n 's/^json=//p' "$_fcc_file" 2>/dev/null | head -1)
    frequency_caps_json_usable "$_fcc_json" || return 1
    printf '%s\n' "$_fcc_json"
}
frequency_caps_cache_write() {
    frequency_caps_json_usable "$1" || return 1
    ensure_dir
    _fcw_file=$(frequency_caps_cache_file)
    _fcw_tmp=$(mktemp "$STATE_DIR/.caps.XXXXXXXX") || return 1
    printf 'boot=%s\njar_sha=%s\njson=%s\n' "$(boot_id)" "$_pp_digest" "$1" > "$_fcw_tmp" || { rm -f "$_fcw_tmp"; return 1; }
    chmod 600 "$_fcw_tmp" 2>/dev/null
    mv -f "$_fcw_tmp" "$_fcw_file" || { rm -f "$_fcw_tmp"; return 1; }
}
frequency_caps_cached_check() {
    _fck_res=$1; _fck_khz=$2
    _fck_json=$(frequency_caps_cache_read) || return 1
    printf '%s\n' "$_fck_json" | awk -v res="$_fck_res" -v khz="$_fck_khz" '
        {
            key = "\"" res "\":{"
            p = index($0, key)
            if (p == 0) exit 1
            sub_s = substr($0, p + length(key))
            end = index(sub_s, "}")
            if (end > 0) sub_s = substr(sub_s, 1, end)
            if (index(sub_s, "\"available\":true") == 0) exit 1
            c = index(sub_s, "\"ceilings_khz\":[")
            if (c == 0) exit 1
            arr = substr(sub_s, c + 16)
            aend = index(arr, "]")
            if (aend == 0) exit 1
            arr = substr(arr, 1, aend - 1)
            gsub(/[[:space:]]/, "", arr)
            n = split(arr, items, ",")
            for (i = 1; i <= n; i++) if (items[i] == khz) exit 0
            exit 1
        }
    '
}
frequency_capabilities_all() {
    [ "$#" = 0 ] && priority_firmware_candidate && priority_payload_valid || return 1
    if _fca_cached=$(frequency_caps_cache_read); then
        printf '%s\n' "$_fca_cached"
        return 0
    fi
    _fca_out=$(timeout 10 sh "$PRIORITY_LAUNCH" "$FREQUENCY_MAIN" capabilities-all) || return $?
    _fca_flat=$(printf '%s' "$_fca_out" | tr '\n' ' ')
    [ -n "$_fca_flat" ] || return 1
    if frequency_caps_json_usable "$_fca_flat"; then
        frequency_caps_cache_write "$_fca_flat" >/dev/null 2>&1 || true
    else
        frequency_caps_cache_invalidate
    fi
    printf '%s\n' "$_fca_flat"
}
priority_field() {
    _pf_found=0; _pf_value=
    [ -f "$1" ] && [ ! -L "$1" ] || return 1
    while IFS='=' read -r _pf_key _pf_next || [ -n "$_pf_key$_pf_next" ]; do
        if [ "$_pf_key" = "$2" ]; then
            _pf_found=$((_pf_found + 1)); _pf_value=$_pf_next
        fi
    done < "$1"
    [ "$_pf_found" = 1 ] || return 1
    managed_scalar "$_pf_value"
}
priority_read_birth() {
    PRIORITY_BIRTH=
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    IFS= read -r _pb_stat < "$PROC_ROOT/$1/stat" || return 1
    case "$_pb_stat" in "$1 ("*) ;; *) return 1 ;; esac
    _pb_tail=${_pb_stat##*) }; set -- $_pb_tail
    [ "$#" -ge 20 ] && [ "$1" != Z ] && [ "$1" != X ] || return 1
    shift 19
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    PRIORITY_BIRTH=$1
}
priority_birth() {
    priority_read_birth "$1" && managed_scalar "$PRIORITY_BIRTH"
}
priority_owner() {
    PO_FILE=$STATE_DIR/gpu-sessions/$1/owner.v1
    [ -e "$PO_FILE" ] || PO_FILE=$STATE_DIR/gpu-sessions/$1/launch.v1
    PO_PID=$(priority_field "$PO_FILE" pid) || return 1
    PO_BIRTH=$(priority_field "$PO_FILE" birth) || return 1
    PO_PHASE=$(priority_field "$PO_FILE" phase) || return 1
    [ "$(priority_field "$PO_FILE" boot)" = "$(boot_id)" ] &&
        [ "$(priority_field "$PO_FILE" session)" = "$1" ] || return 1
    case "$PO_PID:$PO_BIRTH" in *[!0-9:]*|:*|*:) return 1 ;; esac
}
priority_live() {
    priority_owner "$1" || return 1
    case "$PO_PHASE" in STARTING|RUNNING) ;; *) return 1 ;; esac
    [ "$(priority_birth "$PO_PID" 2>/dev/null)" = "$PO_BIRTH" ]
}
priority_stopped_off() {
    priority_owner "$1" && [ "$PO_PHASE" = STOPPED ] || return 1
    _pso_status=$STATE_DIR/gpu-sessions/$1/cleanup.v1
    [ "$(priority_field "$_pso_status" boot)" = "$(boot_id)" ] &&
        [ "$(priority_field "$_pso_status" session)" = "$1" ] &&
        [ "$(priority_field "$_pso_status" pid)" = "$PO_PID" ] &&
        [ "$(priority_field "$_pso_status" birth)" = "$PO_BIRTH" ] &&
        [ "$(priority_field "$_pso_status" phase)" = STOPPED ] &&
        [ "$(priority_field "$_pso_status" status)" = OFF ] &&
        priority_number_valid "$(priority_field "$_pso_status" observed_ms)" &&
        [ "$(priority_field "$_pso_status" own_present)" = 0 ]
}
priority_validate() {
    [ "$#" = 4 ] && [ "$ORIGIN" != boot ] || return 1
    _pv_worker=$(managed_get FREQUENCY_WORKER_SESSION '')
    if [ "$(managed_get FREQUENCY_WORKER_BOOT '')" = "$(boot_id)" ] &&
            frequency_live "$_pv_worker" 2>/dev/null; then return 1; fi
    _pv_shared=$(managed_get FREQUENCY_GPU_WORKER_SESSION '')
    if [ "$(managed_get GPU_PRIORITY_BOOT '')" = "$(boot_id)" ] &&
            priority_uuid_valid "$_pv_shared" &&
            [ "$(managed_get FREQUENCY_GPU_SESSION '')" = "$(managed_get GPU_PRIORITY_SESSION '')" ]; then return 1; fi
    case "$2" in 0|1) ;; *) return 1 ;; esac
    priority_number_valid "$3" && priority_number_valid "$4" || return 1
    [ "${#3}" -le 10 ] && [ "$3" -le 2147483647 ] || return 1
    [ "$(managed_get GPU_PRIORITY_REVISION 0)" = "$4" ] || return 1
    priority_uuid_valid "$(boot_id)" || return 1
    if [ "$2" = 1 ]; then
        priority_payload_valid && [ "$3" -gt 0 ] || return 1
        _pv_session=$(managed_get GPU_PRIORITY_SESSION '')
        if [ "$(managed_get GPU_PRIORITY_BOOT '')" = "$(boot_id)" ] && [ -n "$_pv_session" ]; then
            priority_uuid_valid "$_pv_session" || return 1
        fi
        _pv_probe=$(timeout 5 sh "$PRIORITY_LAUNCH" "$PRIORITY_MAIN" check "$3" 2>/dev/null) || return 1
        [ "$_pv_probe" = qualified ] || return 1
    fi
}
priority_recover_exited() {
    priority_payload_valid && priority_owner "$1" || return 1
    _pre_pid=$PO_PID; _pre_birth=$PO_BIRTH
    _pre_proof=$(timeout 5 sh "$PRIORITY_LAUNCH" "$PRIORITY_MAIN" \
        recover "$STATE_DIR" "$(boot_id)" "$1" 2>/dev/null) || return 1
    printf '%s\n' "$_pre_proof" > "$TX/recovery.v1" || return 1
    managed_sync "$TX/recovery.v1" "$TX" || return 1
    [ "$(priority_field "$TX/recovery.v1" boot)" = "$(boot_id)" ] &&
        [ "$(priority_field "$TX/recovery.v1" session)" = "$1" ] &&
        [ "$(priority_field "$TX/recovery.v1" pid)" = "$_pre_pid" ] &&
        [ "$(priority_field "$TX/recovery.v1" birth)" = "$_pre_birth" ] &&
        [ "$(priority_field "$TX/recovery.v1" status)" = OFF ] &&
        [ "$(priority_field "$TX/recovery.v1" own_present)" = 0 ] &&
        priority_number_valid "$(priority_field "$TX/recovery.v1" observed_ms)"
}
priority_effect() {
    _pe_enabled=$2; _pe_max=$3; _pe_boot=$(boot_id)
    _pe_session=$(managed_get GPU_PRIORITY_SESSION '')
    _pe_live=0; _pe_known_off=0; _pe_start=0
    if [ "$(managed_get GPU_PRIORITY_BOOT '')" = "$_pe_boot" ] && [ -n "$_pe_session" ]; then
        priority_uuid_valid "$_pe_session" || return 1
        if priority_live "$_pe_session"; then _pe_live=1
        elif priority_stopped_off "$_pe_session"; then _pe_known_off=1
        fi
    else
        _pe_session=; _pe_known_off=1
    fi
    if [ "$_pe_live" = 0 ] && [ "$_pe_known_off" = 0 ]; then
        if priority_recover_exited "$_pe_session"; then _pe_known_off=1
        elif [ "$_pe_enabled" = 1 ]; then
            managed_receipt REJECTED 'Previous GPU session is unverified. No new worker was started.' >/dev/null
            return
        fi
    fi
    if [ "$_pe_enabled" = 1 ] && [ "$_pe_live" = 0 ]; then
        [ "$_pe_known_off" = 1 ] || return 1
        _pe_session=$(cat "$PROC_ROOT/sys/kernel/random/uuid") || return 1
        priority_uuid_valid "$_pe_session" || return 1
        mkdir -p "$STATE_DIR/gpu-sessions" || return 1
        mkdir "$STATE_DIR/gpu-sessions/$_pe_session" || return 1
        mkdir "$STATE_DIR/gpu-sessions/$_pe_session/results" || return 1
        managed_sync "$STATE_DIR/gpu-sessions/$_pe_session/results" \
            "$STATE_DIR/gpu-sessions/$_pe_session" "$STATE_DIR/gpu-sessions" "$STATE_DIR" || return 1
        _pe_start=1
    elif [ -z "$_pe_session" ]; then
        _pe_session=$(cat "$PROC_ROOT/sys/kernel/random/uuid") || return 1
        priority_uuid_valid "$_pe_session" || return 1
    fi
    printf 'boot=%s\nsession=%s\nrevision=%s\noperation=%s\nenabled=%s\nmax_khz=%s\n' \
        "$_pe_boot" "$_pe_session" "$REV" "$TXID" "$_pe_enabled" "$_pe_max" > "$TX/priority.v1" || return 1
    managed_sync "$TX/priority.v1" "$TX" || return 1
    managed_set_policy GPU_PRIORITY_SCHEMA 1 GPU_PRIORITY_BOOT "$_pe_boot" \
        GPU_PRIORITY_SESSION "$_pe_session" GPU_PRIORITY_OPERATION "$TXID" \
        GPU_PRIORITY_REVISION "$REV" GPU_PRIORITY_ENABLED "$_pe_enabled" \
        GPU_PRIORITY_MAX_KHZ "$_pe_max" || return 1
    if [ "$_pe_start" = 1 ]; then
        _pe_dir=$STATE_DIR/gpu-sessions/$_pe_session
        nohup sh "$PRIORITY_LAUNCH" "$PRIORITY_MAIN" \
            "$STATE_DIR" "$_pe_boot" "$_pe_session" </dev/null > "$_pe_dir/worker.log" 2>&1 &
        _pe_pid=$!
        _pe_birth=$(priority_birth "$_pe_pid" 2>/dev/null) || return 1
        _pe_tmp=$(mktemp "$_pe_dir/.launch.XXXXXXXX") || return 1
        printf 'schema=1\nboot=%s\nsession=%s\npid=%s\nbirth=%s\nphase=STARTING\n' \
            "$_pe_boot" "$_pe_session" "$_pe_pid" "$_pe_birth" > "$_pe_tmp"
        mv "$_pe_tmp" "$_pe_dir/launch.v1" || return 1
        managed_sync "$_pe_dir/launch.v1" "$_pe_dir" || return 1
    elif [ "$_pe_enabled" = 0 ] && [ "$_pe_live" = 0 ]; then
        if [ "$_pe_known_off" = 1 ]; then
            managed_receipt APPLIED 'GPU session is off.' >/dev/null
        else
            managed_receipt UNCERTAIN 'Off was saved; the previous worker could not verify withdrawal.' >/dev/null
        fi
    fi
}
priority_pending_reply() {
    printf '{"schema":1,"id":"%s","revision":%s,"result":"PENDING","message":"GPU request is awaiting worker readback."}\n' "$TXID" "$REV"
}
priority_snapshot() {
    printf 'boot=%s\n' "$(boot_id)"
    [ ! -r "$MANAGED" ] || cat "$MANAGED"
    _ps_session=$(managed_get GPU_PRIORITY_SESSION '')
    if priority_uuid_valid "$_ps_session"; then
        for _ps_name in owner.v1 status.v1 cleanup.v1; do
            _ps_file=$STATE_DIR/gpu-sessions/$_ps_session/$_ps_name
            [ ! -r "$_ps_file" ] || { printf '\n%s\n' "$_ps_name"; cat "$_ps_file"; }
        done
    fi
}
priority_state() {
    _pst_operation=$(managed_get GPU_PRIORITY_OPERATION '')
    _pst_receipt=null; _pst_operation_json=null
    case "$_pst_operation" in ''|*[!A-Za-z0-9_-]*) ;;
        *)
            [ "${#_pst_operation}" -le 96 ] || return 1
            _pst_operation_json=\"$_pst_operation\"
            TXID=$_pst_operation; TX=$JOURNAL/$TXID
            if [ -r "$TX/request" ] && [ -r "$TX/priority.v1" ]; then
                REV=$(cat "$TX/revision") || return 1
                priority_number_valid "$REV" || return 1
                if [ ! -r "$TX/receipt.json" ]; then
                    priority_reconcile || managed_receipt UNCERTAIN 'GPU worker receipt could not be reconciled.' >/dev/null || return 1
                fi
                [ ! -r "$TX/receipt.json" ] || _pst_receipt=$(cat "$TX/receipt.json")
            fi ;;
    esac
    _pst_read_ms=$(awk '{printf "%.0f", $1*1000}' "$PROC_ROOT/uptime" 2>/dev/null)
    priority_number_valid "$_pst_read_ms" || _pst_read_ms=null
    _pst_rev=$(managed_get GPU_PRIORITY_REVISION '')
    priority_number_valid "$_pst_rev" || _pst_rev=null
    _pst_on=$(managed_get GPU_PRIORITY_ENABLED '')
    case "$_pst_on" in 0) _pst_on=false ;; 1) _pst_on=true ;; *) _pst_on=null ;; esac
    _pst_max=$(managed_get GPU_PRIORITY_MAX_KHZ '')
    priority_number_valid "$_pst_max" || _pst_max=null
    _pst_session=$(managed_get GPU_PRIORITY_SESSION '')
    _pst_boot=$(managed_get GPU_PRIORITY_BOOT '')
    _pst_boot_json=null; _pst_current=false
    if priority_uuid_valid "$_pst_boot"; then
        _pst_boot_json=\"$_pst_boot\"
        [ "$_pst_boot" != "$(boot_id)" ] || _pst_current=true
    fi
    _pst_session_json=null; _pst_phase=UNKNOWN; _pst_alive=false
    _pst_status=UNKNOWN; _pst_observed=null; _pst_observed_rev=null; _pst_present=null; _pst_until=null
    if priority_uuid_valid "$_pst_session"; then
        _pst_session_json=\"$_pst_session\"
        if priority_owner "$_pst_session"; then
            case "$PO_PHASE" in STARTING|RUNNING|STOPPED) _pst_phase=$PO_PHASE ;; esac
            [ "$(priority_birth "$PO_PID" 2>/dev/null)" != "$PO_BIRTH" ] || _pst_alive=true
            _pst_document=$(cat "$STATE_DIR/gpu-sessions/$_pst_session/status.v1" 2>/dev/null)
            if [ "$(priority_status_field boot)" = "$(boot_id)" ] &&
                    [ "$(priority_status_field session)" = "$_pst_session" ] &&
                    [ "$(priority_status_field pid)" = "$PO_PID" ] &&
                    [ "$(priority_status_field birth)" = "$PO_BIRTH" ]; then
                _pst_value=$(priority_status_field status)
                case "$_pst_value" in ACTIVE|ACTIVE_CACHED|OBSERVATION_PENDING|OFF|SUPERSEDED|REJECTED|CONFLICT|UNCERTAIN|SESSION_CHANGED)
                    _pst_status=$_pst_value ;; esac
                _pst_value=$(priority_status_field observed_ms)
                priority_number_valid "$_pst_value" && _pst_observed=$_pst_value
                _pst_value=$(priority_status_field revision)
                priority_number_valid "$_pst_value" && _pst_observed_rev=$_pst_value
                _pst_value=$(priority_status_field possible_until_ms)
                priority_number_valid "$_pst_value" && _pst_until=$_pst_value
                case "$(priority_status_field own_present)" in
                    0) _pst_present=false ;; 1) _pst_present=true ;;
                esac
            fi
        fi
    fi
    printf '{"schema":1,"boot":"%s","revision":%s,"gpu_revision":%s,"desired_enabled":%s,"max_khz":%s,"session":%s,"intent_boot":%s,"session_current_boot":%s,"worker_phase":"%s","worker_alive":%s,"observed_status":"%s","observed_ms":%s,"observed_revision":%s,"observed_own_present":%s,"read_ms":%s,"possible_until_ms":%s,"operation":%s,"receipt":%s}\n' \
        "$(boot_id)" "$(managed_get REVISION 0)" "$_pst_rev" "$_pst_on" "$_pst_max" "$_pst_session_json" \
        "$_pst_boot_json" "$_pst_current" "$_pst_phase" "$_pst_alive" "$_pst_status" "$_pst_observed" "$_pst_observed_rev" "$_pst_present" \
        "$_pst_read_ms" "$_pst_until" "$_pst_operation_json" "$_pst_receipt"
}
priority_status_field() {
    _psf_found=0; _psf_value=
    while IFS='=' read -r _psf_key _psf_next || [ -n "$_psf_key$_psf_next" ]; do
        if [ "$_psf_key" = "$1" ]; then
            _psf_found=$((_psf_found + 1)); _psf_value=$_psf_next
        fi
    done <<EOF_STATUS
$_pst_document
EOF_STATUS
    [ "$_psf_found" = 1 ] || return 1
    managed_scalar "$_psf_value"
}
priority_reconcile() {
    _pr_meta=$TX/priority.v1
    _pr_boot=$(priority_field "$_pr_meta" boot) || return 1
    _pr_session=$(priority_field "$_pr_meta" session) || return 1
    priority_uuid_valid "$_pr_boot" && priority_uuid_valid "$_pr_session" || return 1
    [ "$(priority_field "$_pr_meta" operation)" = "$TXID" ] &&
        [ "$(priority_field "$_pr_meta" revision)" = "$REV" ] || return 1
    _pr_result=$STATE_DIR/gpu-sessions/$_pr_session/results/$REV.$TXID
    if [ -f "$_pr_result" ]; then
        priority_owner "$_pr_session" || return 1
        [ "$(priority_field "$_pr_result" boot)" = "$_pr_boot" ] &&
            [ "$(priority_field "$_pr_result" session)" = "$_pr_session" ] &&
            [ "$(priority_field "$_pr_result" operation)" = "$TXID" ] &&
            [ "$(priority_field "$_pr_result" revision)" = "$REV" ] &&
            [ "$(priority_field "$_pr_result" enabled)" = "$(priority_field "$_pr_meta" enabled)" ] &&
            [ "$(priority_field "$_pr_result" max_khz)" = "$(priority_field "$_pr_meta" max_khz)" ] &&
            [ "$(priority_field "$_pr_result" pid)" = "$PO_PID" ] &&
            [ "$(priority_field "$_pr_result" birth)" = "$PO_BIRTH" ] || return 1
        cp "$_pr_result" "$TX/worker-result.v1" || return 1
        managed_sync "$TX/worker-result.v1" "$TX" || return 1
        case "$(priority_field "$_pr_result" status)" in
            ACTIVE) [ "$(priority_field "$_pr_result" enabled)" = 1 ] &&
                        [ "$(priority_field "$_pr_result" own_present)" = 1 ] || return 1
                managed_receipt APPLIED 'Owned GPU request verified.' >/dev/null ;;
            OFF) [ "$(priority_field "$_pr_result" enabled)" = 0 ] &&
                     [ "$(priority_field "$_pr_result" own_present)" = 0 ] || return 1
                managed_receipt APPLIED 'Owned GPU request withdrawn.' >/dev/null ;;
            SUPERSEDED) managed_receipt SUPERSEDED 'A newer GPU request replaced this edit.' >/dev/null ;;
            REJECTED) managed_receipt REJECTED 'The exact GPU request was refused.' >/dev/null ;;
            CONFLICT|UNCERTAIN|SESSION_CHANGED)
                managed_receipt UNCERTAIN 'GPU ownership or effect could not be verified.' >/dev/null ;;
            *) return 1 ;;
        esac
        return
    fi
    if [ "$_pr_boot" != "$(boot_id)" ]; then
        managed_receipt UNCERTAIN 'Device restarted before request verification.' >/dev/null
    elif [ "$(managed_get GPU_PRIORITY_REVISION 0)" -gt "$REV" ]; then
        managed_receipt SUPERSEDED 'A newer GPU request replaced this edit.' >/dev/null
    elif priority_live "$_pr_session"; then
        : # Live work is pending, not an interrupted request and never replayed here.
    else
        managed_receipt UNCERTAIN 'GPU worker stopped before request verification.' >/dev/null
    fi
}
