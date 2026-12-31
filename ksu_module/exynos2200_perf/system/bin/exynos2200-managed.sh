# Transactions and boot handling, sourced by exynos2200-perfctl.
# EXYNOS_PERF_OBSERVATION_SCHEMA=1
MANAGED=$STATE_DIR/managed.v1
JOURNAL=$STATE_DIR/requests
PENDING_INDEX=$STATE_DIR/pending-requests.v1
SELF=${0%/*}/exynos2200-perfctl
CATALOG=${0%/*}/exynos2200-battery-controls.tsv
PERF_FSYNC=${EXYNOS_PERF_FSYNC:-${EXYNOS_PERF_FSYNC:-${0%/*}/exynos2200-perf-fsync}}

if [ -n "${KSH_VERSION:-}" ]; then
    managed_scalar() { print -rn -- "$1"; }
else
    managed_scalar() { printf '%s' "$1"; }
fi

managed_sync() {
    if [ -x "$PERF_FSYNC" ]; then
        "$PERF_FSYNC" "$@"
    else
        sync
    fi
}

managed_pending_stamp() {
    _mps_value=$(stat -c '%d:%i:%y:%z' "$JOURNAL" 2>/dev/null) || return 1
    case "$_mps_value" in
        [0-9]*:[0-9]*:????-??-??\ ??:??:??.?????????\ [+-]????:????-??-??\ ??:??:??.?????????\ [+-]????) ;;
        *) return 1 ;;
    esac
    managed_scalar "$_mps_value"
}
managed_pending_id() {
    case "$1" in ''|*[!A-Za-z0-9_-]*) return 1 ;; esac
    [ "${#1}" -le 96 ]
}
managed_pending_load() {
    MANAGED_PENDING_IDS=
    [ -f "$PENDING_INDEX" ] && [ ! -L "$PENDING_INDEX" ] || return 1
    _mpl_line=0
    while IFS= read -r _mpl_value || [ -n "$_mpl_value" ]; do
        _mpl_line=$((_mpl_line + 1))
        case "$_mpl_line" in
            1) [ "$_mpl_value" = schema=1 ] || return 1 ;;
            2) [ "$_mpl_value" = "journal=$1" ] || return 1 ;;
            *)
                managed_pending_id "$_mpl_value" || return 1
                case " $MANAGED_PENDING_IDS " in *" $_mpl_value "*) return 1 ;; esac
                MANAGED_PENDING_IDS="$MANAGED_PENDING_IDS $_mpl_value" ;;
        esac
    done < "$PENDING_INDEX"
    [ "$_mpl_line" -ge 2 ]
}
managed_pending_write() {
    for _mpw_id in $2; do
        managed_pending_id "$_mpw_id" || return 1
    done
    _mpw_tmp=$(mktemp "$STATE_DIR/.pending.XXXXXXXX") || return 1
    {
        printf '%s\n' schema=1 "journal=$1"
        for _mpw_id in $2; do
            printf '%s\n' "$_mpw_id"
        done
    } > "$_mpw_tmp" || { rm -f "$_mpw_tmp"; return 1; }
    managed_sync "$_mpw_tmp" || { rm -f "$_mpw_tmp"; return 1; }
    mv -f "$_mpw_tmp" "$PENDING_INDEX" || { rm -f "$_mpw_tmp"; return 1; }
    managed_sync "$STATE_DIR"
}
managed_pending_selected() {
    _mpc_changed=0
    [ -r "$MANAGED" ] || return 0
    while IFS='=' read -r _mpc_key _mpc_id || [ -n "$_mpc_key$_mpc_id" ]; do
        case "$_mpc_key" in
            LAST_ID|GPU_PRIORITY_OPERATION|CPU_PRIORITY_OPERATION|LITTLE_HEADROOM_OPERATION)
                managed_pending_id "$_mpc_id" || continue
                [ -r "$JOURNAL/$_mpc_id/request" ] && [ ! -r "$JOURNAL/$_mpc_id/receipt.json" ] || continue
                case " $MANAGED_PENDING_IDS " in *" $_mpc_id "*) continue ;; esac
                MANAGED_PENDING_IDS="$MANAGED_PENDING_IDS $_mpc_id"
                _mpc_changed=1 ;;
        esac
    done < "$MANAGED"
    [ "$_mpc_changed" = 0 ] || managed_pending_write "$1" "$MANAGED_PENDING_IDS"
}
managed_pending_prepare() {
    _mpp_stamp=$(managed_pending_stamp) || _mpp_stamp=
    if [ -n "$_mpp_stamp" ] && managed_pending_load "$_mpp_stamp"; then
        managed_pending_selected "$_mpp_stamp"
        return $?
    fi
    MANAGED_PENDING_IDS=
    for _mpp_tx in "$JOURNAL"/*; do
        [ -r "$_mpp_tx/request" ] && [ ! -r "$_mpp_tx/receipt.json" ] || continue
        _mpp_id=${_mpp_tx##*/}
        managed_pending_id "$_mpp_id" || return 1
        MANAGED_PENDING_IDS="$MANAGED_PENDING_IDS $_mpp_id"
    done
    [ -n "$_mpp_stamp" ] || return 0
    [ "$(managed_pending_stamp)" = "$_mpp_stamp" ] || return 1
    managed_pending_write "$_mpp_stamp" "$MANAGED_PENDING_IDS"
}
managed_pending_add() {
    managed_pending_id "$1" && managed_pending_prepare || return 1
    case " $MANAGED_PENDING_IDS " in *" $1 "*) return 0 ;; esac
    MANAGED_PENDING_IDS="$MANAGED_PENDING_IDS $1"
    [ -n "$_mpp_stamp" ] || return 0
    managed_pending_write "$_mpp_stamp" "$MANAGED_PENDING_IDS"
}
managed_pending_published() {
    _mpp_new_stamp=$(managed_pending_stamp) || return 0
    managed_pending_write "$_mpp_new_stamp" "$MANAGED_PENDING_IDS"
}
managed_pending_remove() {
    _mpr_stamp=$(managed_pending_stamp) || return 0
    managed_pending_load "$_mpr_stamp" || return 0
    case " $MANAGED_PENDING_IDS " in *" $1 "*) ;; *) return 0 ;; esac
    _mpr_ids=
    for _mpr_id in $MANAGED_PENDING_IDS; do
        [ "$_mpr_id" = "$1" ] || _mpr_ids="$_mpr_ids $_mpr_id"
    done
    managed_pending_write "$_mpr_stamp" "$_mpr_ids"
}

android_settings() {
    _as_output=$(settings "$@" </dev/null 2>&1)
    _as_result=$?
    printf '%s\n' "$_as_output"
    return "$_as_result"
}
managed_get() {
    managed_read "$1" "$2"
    managed_scalar "$MANAGED_VALUE"
}
managed_read() {
    MANAGED_VALUE=$2
    [ -r "$MANAGED" ] || return 0
    while IFS='=' read -r _mread_key _mread_value || [ -n "$_mread_key$_mread_value" ]; do
        [ "$_mread_key" != "$1" ] || MANAGED_VALUE=${_mread_value:-$2}
    done < "$MANAGED"
}

managed_render() (
    if [ -n "${KSH_VERSION:-}" ] && [ -r "$MANAGED" ]; then
        _view_keys=' '
        _view_rows=0
        _view_complete=1
        while IFS='=' read -r _view_key _view_value || [ -n "$_view_key$_view_value" ]; do
            _view_rows=$((_view_rows + 1))
            if [ "$_view_rows" -gt 512 ] || [ "${#_view_key}" -gt 128 ] || [ "${#_view_value}" -gt 4096 ]; then
                _view_complete=0
                break
            fi
            case "$_view_key" in ''|*[!A-Za-z0-9_]*) _view_complete=0; break ;; esac
            if ! typeset -n _view_slot="_managed_view_$_view_key" 2>/dev/null; then
                _view_complete=0
                break
            fi
            _view_slot=$_view_value
            _view_keys="$_view_keys$_view_key "
        done < "$MANAGED"
        if [ "$_view_complete" = 1 ]; then
            managed_read() {
                MANAGED_VALUE=$2
                case "$1" in ''|*[!A-Za-z0-9_]*) return 0 ;; esac
                case "$_view_keys" in
                    *" $1 "*)
                        typeset -n _view_slot="_managed_view_$1"
                        MANAGED_VALUE=${_view_slot:-$2} ;;
                esac
            }
        fi
    fi
    "$@"
)
managed_set() {
    _ms_tmp=$(mktemp "$STATE_DIR/managed.XXXXXXXX") || return 1
    if [ -r "$MANAGED" ]; then
        grep -v "^$1=" "$MANAGED" > "$_ms_tmp" || :
    fi
    printf '%s=%s\n' "$1" "$2" >> "$_ms_tmp"
    chmod 600 "$_ms_tmp"
    managed_sync "$_ms_tmp" || return 1
    mv -f "$_ms_tmp" "$MANAGED" || return 1
    managed_sync "$STATE_DIR"
}
managed_set_policy() {
    [ "$(( $# % 2 ))" = 0 ] || return 1
    _msp_tmp=$(mktemp "$STATE_DIR/policy.XXXXXXXX") || return 1
    _msp_input=/dev/null
    [ ! -r "$MANAGED" ] || _msp_input=$MANAGED
    awk -- '
        BEGIN {
            lastarg=ARGC-1
            for(i=1;i<lastarg;i+=2) {
                key=ARGV[i]
                if(key !~ /^[A-Za-z0-9_]+$/) { bad=1; exit 2 }
                order[i]=key; last[key]=i; value[key]=ARGV[i+1]
                delete ARGV[i]; delete ARGV[i+1]
            }
        }
        { pos=index($0,"="); key=pos ? substr($0,1,pos-1) : ""
          if(!(key in value)) print $0 }
        END { if(bad) exit 2
              for(i=1;i<lastarg;i+=2) if(last[order[i]]==i)
                  printf "%s=%s\n",order[i],value[order[i]] }
    ' "$@" "$_msp_input" > "$_msp_tmp" || { rm -f "$_msp_tmp"; return 1; }
    chmod 600 "$_msp_tmp"
    managed_sync "$_msp_tmp" || return 1
    mv -f "$_msp_tmp" "$MANAGED" || return 1
    managed_sync "$STATE_DIR"
}
managed_guard() {
    [ "$(id -u)" = 0 ] || { say 'Root access is required.' >&2; return 1; }
}
valid_cpu_mode() {
    case "$1" in none|stock|efficient|schedutil16|schedutil8|performance) return 0 ;; *) return 1 ;; esac
}
managed_setting_spec() {
    _mss_row=$(awk -F '|' -v key="$1" '$1==key {n++; row=$2 " " $3 " " $4} END {if(n==1) print row}' "$CATALOG")
    [ -n "$_mss_row" ] || return 1
    if [ "$1" = aod ] && service check AODManagerService 2>/dev/null | grep -qx 'Service AODManagerService: found'; then
        # Samsung's SettingsHelper.isAODEnabled reads System.aod_mode.
        printf 'system aod_mode 0 system_aod_mode'
    else
        set -- $_mss_row
        printf '%s %s %s %s_%s' "$1" "$2" "$3" "$1" "$2"
    fi
}
managed_validate() {
    # Legacy fixed-clock profiles are disabled in this module.
    case "$1" in
        cpu|profile|gpu|fabric|restore|boot-cpu) return 1 ;;
    esac
    case "$1" in
        battery-rule) battery_validate "$@" ;;
        display-power) display_power_validate "$@" ;;
        display-mode) display_validate "$@" ;;
        gpu-priority) priority_validate "$@" ;;
        frequency-priority) frequency_validate "$@" ;;
        frequency-recover) frequency_recovery_validate "$@" ;;
        notification-icons) statusbar_validate "$@" ;;
        default-policy|default-gpu) hardware_defaults_validate "$@" ;;
        restore-policy|restore-gpu) hardware_restore_validate "$@" ;;
        restore-selected-policy) hardware_validate_selected_policy "$@" ;;
        policy) hardware_validate_policy "$@" ;;
        gpu-policy) hardware_validate_gpu "$@" ;;
        boot-policy|boot-gpu) hardware_boot_validate "$@" ;;
        boot-cpu) [ "$#" = 2 ] && valid_cpu_mode "$2" ;;
        cpu) [ "$#" = 2 ] && valid_cpu_mode "$2" && [ "$2" != none ] ;;
        profile) [ "$#" = 2 ] || return 1
            case "$2" in stock|efficiency|balanced|game|max) return 0 ;; *) return 1 ;; esac ;;
        gpu) [ "$#" = 2 ] || return 1
            case "$2" in stock|adaptive|sustained|max) return 0 ;; *) return 1 ;; esac ;;
        fabric) [ "$#" = 2 ] || return 1
            case "$2" in stock|max) return 0 ;; *) return 1 ;; esac ;;
        restore) [ "$#" = 2 ] || return 1
            case "$2" in all|cpu|gpu|fabric) return 0 ;; *) return 1 ;; esac ;;
        governor|cpu-cap)
            [ "$#" = 4 ] || return 1
            case "$2" in policy*) _mv_id=${2#policy} ;; *) return 1 ;; esac
            case "$_mv_id" in ''|*[!0-9]*) return 1 ;; esac
            [ -d "$CPU_ROOT/$2" ] || return 1
            case "$3:$4" in *[!A-Za-z0-9_:-]*) return 1 ;; esac
            if [ "$1" = governor ]; then
                case " $(rd "$CPU_ROOT/$2/scaling_available_governors") " in *" $3 "*) ;; *) return 1 ;; esac
                hardware_governor_allowed "$2" "$3" || return 1
                [ "$(rd "$CPU_ROOT/$2/scaling_governor")" = "$4" ] || return 1
            else
                case "$3:$4" in *[!0-9:]*) return 1 ;; esac
                [ -r "$CPU_ROOT/$2/scaling_requested_max_freq" ] || return 1
                [ "$(rd "$CPU_ROOT/$2/scaling_requested_max_freq")" = "$4" ] || return 1
            fi ;;
        setting)
            { [ "$#" = 4 ] || [ "$#" = 5 ]; } || return 1
            _mv_binding=${5:-}
            case "$2" in ''|*[!a-z0-9_]*) return 1 ;; esac
            case "$3:$4" in 0:0|0:1|1:0|1:1) ;; *) return 1 ;; esac
            _mv_row=$(managed_setting_spec "$2") || return 1
            set -- $_mv_row "$3" "$4"
            [ -z "$_mv_binding" ] || [ "$_mv_binding" = "$4" ] || return 1
            [ "$(android_settings --user 0 get "$1" "$2" 2>/dev/null)" = "$6" ] ;;
        *) return 1 ;;
    esac
}
managed_snapshot() {
    if hardware_gpu; then
        for _mb_gpu_n in governor min_freq max_freq; do
            printf '%s/%s=%s\n' "$GPU_PATH" "$_mb_gpu_n" "$(rd "$GPU_PATH/$_mb_gpu_n")"
        done
    fi
    printf 'boot=%s\n' "$(boot_id)"
    [ ! -r "$MANAGED" ] || cat "$MANAGED"
    for _mb_p in "$CPU_ROOT"/policy*; do
        [ -d "$_mb_p" ] || continue
        for _mb_n in scaling_governor scaling_requested_min_freq scaling_requested_max_freq scaling_min_freq scaling_max_freq; do
            printf '%s/%s=%s\n' "$_mb_p" "$_mb_n" "$(rd "$_mb_p/$_mb_n")"
        done
    done
    for _mb_n in pwrscale min_pwrlevel max_pwrlevel force_no_nap force_clk_on force_bus_on force_rail_on devfreq/governor devfreq/min_freq devfreq/max_freq; do
        printf '%s/%s=%s\n' "$KGSL" "$_mb_n" "$(rd "$KGSL/$_mb_n")"
    done
    for _mb_p in $(fabric_nodes); do
        printf '%s/min_freq=%s\n' "$_mb_p" "$(rd "$_mb_p/min_freq")"
    done
    [ ! -r "$ACTIVE" ] || cat "$ACTIVE"
    [ ! -r "$EXPECT" ] || cat "$EXPECT"
}
managed_operation_snapshot() {
    case "$1" in
        battery-rule) battery_state ;;
        display-mode|display-power) display_observe ;;
        gpu-priority) priority_snapshot ;;
        frequency-priority|frequency-recover) frequency_snapshot ;;
        policy|default-policy|restore-policy|restore-selected-policy|gpu-policy|default-gpu|restore-gpu|boot-policy|boot-gpu|boot-cpu|setting|notification-icons)
            printf 'schema=1\nscope=%s\nboot=%s\n' "$1" "$(boot_id)"
            [ ! -r "$MANAGED" ] || cat "$MANAGED"
            case "$1" in
                policy|default-policy|restore-policy|restore-selected-policy)
                    hardware_policy_id "$2" || return 1
                    for _mos_node in related_cpus scaling_governor scaling_requested_min_freq scaling_requested_max_freq scaling_min_freq scaling_max_freq; do
                        managed_snapshot_value "$CPU_ROOT/$2/$_mos_node"
                    done ;;
                gpu-policy|default-gpu|restore-gpu)
                    if hardware_gpu; then
                        for _mos_node in governor min_freq max_freq; do
                            managed_snapshot_value "$GPU_PATH/$_mos_node"
                        done
                    fi ;;
            esac ;;
        *) managed_snapshot ;;
    esac
}
managed_snapshot_value() {
    _msv_value=
    if [ -r "$1" ]; then IFS= read -r _msv_value < "$1" || :; fi
    printf '%s=%s\n' "$1" "$_msv_value"
}
notify_recovery_failure() {
    log_msg "Priority recovery: $1"
    timeout 5 am broadcast --user 0 --async --receiver-include-background \
        -n com.mekki.exynos2200/.ThermalEventReceiver -a com.mekki.exynos2200.WORKER_RECOVERY_FAILED \
        --es reason "$1" >/dev/null 2>&1 || :
}

managed_receipt() {
    _mr_tmp=$(mktemp "$TX/receipt.XXXXXXXX") || return 1
    printf '{"schema":1,"id":"%s","revision":%s,"result":"%s","message":"%s"}\n' \
        "$TXID" "$REV" "$1" "$2" > "$_mr_tmp"
    managed_sync "$_mr_tmp" || return 1
    mv -f "$_mr_tmp" "$TX/receipt.json" || return 1
    managed_sync "$TX" || return 1
    [ "$(managed_get REVISION 0)" != "$REV" ] || managed_set LAST_ID "$TXID" || return 1
    managed_pending_remove "$TXID" || :
    if [ "$1" = APPLIED ] && [ -f "$STATE_DIR/live-pending.v1" ] &&
       grep -qxF "tx=$TXID" "$STATE_DIR/live-pending.v1"; then
        rm -f "$STATE_DIR/live-pending.v1"
    fi
    case "$TXID:$1" in
        framework-*:UNCERTAIN|softboot-*:UNCERTAIN)
            if [ -f "$TX/frequency-recovery.v1" ]; then
                notify_recovery_failure "$2"
            fi ;;
    esac
    cat "$TX/receipt.json"
}
# Module 113 wrote its marks inside the lane prefixes, which the Java worker rejects.
managed_drop_prefixed_restore_marks() {
    _mdr_re='^(GPU_PRIORITY|CPU_PRIORITY|LITTLE_HEADROOM)_RESTORE_BOOT='
    [ -r "$MANAGED" ] && grep -Eq "$_mdr_re" "$MANAGED" || return 0
    _mdr_tmp=$(mktemp "$STATE_DIR/managed.XXXXXXXX") || return 1
    grep -Ev "$_mdr_re" "$MANAGED" > "$_mdr_tmp" || :
    chmod 600 "$_mdr_tmp"
    managed_sync "$_mdr_tmp" || return 1
    mv -f "$_mdr_tmp" "$MANAGED" || return 1
    managed_sync "$STATE_DIR"
}
managed_reconcile() {
    managed_drop_prefixed_restore_marks || return 1
    [ -d "$JOURNAL" ] || return 0
    managed_pending_prepare || return 1
    for TXID in $MANAGED_PENDING_IDS; do
        TX=$JOURNAL/$TXID
        if [ ! -r "$TX/request" ] || [ -r "$TX/receipt.json" ]; then
            managed_pending_remove "$TXID" || :
            continue
        fi
        REV=$(cat "$TX/revision" 2>/dev/null)
        case "$REV" in ''|*[!0-9]*) say 'Incomplete journal metadata; repair required.' >&2; return 1 ;; esac
        _mr_current=$(managed_get REVISION 0)
        [ "$_mr_current" -ge "$REV" ] || managed_set REVISION "$REV" || return 1
        if [ -r "$TX/frequency-recovery.v1" ]; then
            frequency_recovery_reconcile || {
                managed_receipt UNCERTAIN 'Priority recovery could not be verified. Review current settings.' >/dev/null || return 1
            }
            continue
        fi
        if [ -r "$TX/frequency.v1" ]; then
            frequency_reconcile || {
                managed_receipt UNCERTAIN 'Frequency worker receipt could not be reconciled.' >/dev/null || return 1
            }
            continue
        fi
        if [ -r "$TX/priority.v1" ]; then
            priority_reconcile || {
                managed_receipt UNCERTAIN 'GPU worker receipt could not be reconciled.' >/dev/null || return 1
            }
            continue
        fi
        managed_snapshot > "$TX/reconciled-observation"
        managed_receipt UNCERTAIN 'Interrupted operation. Observations refreshed; effects were not repeated.' >/dev/null || return 1
    done
}
managed_delay_verify() {
    sleep 0.2
    [ -r "$EXPECT" ] || return 0
    while IFS='|' read -r _md_kind _md_axis _md_path _md_want; do
        [ "$_md_kind" = E ] || continue
        _md_read=$_md_path
        case "$_md_path" in */scaling_max_freq) _md_read=${_md_path%/*}/scaling_requested_max_freq ;; esac
        _md_got=$(rd "$_md_read")
        printf '%s|%s|%s\n' "$_md_path" "$_md_want" "$_md_got" >> "$TX/delayed-readback"
        if [ "$_md_got" != "$_md_want" ]; then
            say "Delayed readback mismatch: $_md_path requested=$_md_want observed=$_md_got" >&2
            ERRORS=$((ERRORS + 1))
        fi
    done < "$EXPECT"
}
managed_effect() {
    case "$1" in
        battery-rule) battery_effect ;;
        display-power) display_power_apply "$@" ;;
        display-mode) display_apply "$@" ;;
        gpu-priority) priority_effect "$@" ;;
        frequency-priority) frequency_effect "$@" ;;
        frequency-recover) frequency_recovery_begin "$@" ;;
        notification-icons) statusbar_apply "$@" ;;
        default-policy|default-gpu) hardware_defaults "$@" ;;
        restore-policy|restore-gpu) hardware_restore "$@" ;;
        restore-selected-policy) hardware_apply_selected_policy "$@" ;;
        policy) hardware_apply_policy "$@" ;;
        gpu-policy) hardware_apply_gpu "$@" ;;
        boot-policy) hardware_boot_validate "$@" && managed_set "BOOT_$2" "$3" ;;
        boot-gpu) hardware_boot_validate "$@" && managed_set BOOT_GPU "$2" ;;
        boot-cpu)
            managed_set BOOT_CPU "$2" || return 1
            [ "$(managed_get BOOT_CPU none)" = "$2" ] ;;
        setting)
            _me_id=$2; _me_want=$3; _me_before=$4
            _me_binding=${5:-}
            _me_row=$(managed_setting_spec "$2") || return 1
            set -- $_me_row
            [ -z "$_me_binding" ] || [ "$_me_binding" = "$4" ] || return 1
            printf '%s|%s|%s|%s\n' "$1" "$2" "$_me_before" "$_me_want" > "$TX/setting-before"
            managed_sync "$TX/setting-before" "$TX" || return 1
            [ "$(android_settings --user 0 get "$1" "$2")" = "$_me_before" ] || return 1
            android_settings --user 0 put "$1" "$2" "$_me_want" || return 1
            _me_got=$(android_settings --user 0 get "$1" "$2")
            sleep 0.2
            _me_delayed=$(android_settings --user 0 get "$1" "$2")
            printf '%s|%s\n' "$_me_got" "$_me_delayed" > "$TX/delayed-readback"
            [ "$_me_got" = "$_me_want" ] && [ "$_me_delayed" = "$_me_want" ] || return 1
            managed_set "SETTING_$_me_id" "$_me_want" ;;
        *)
            ensure_baseline
            cp "$EXPECT" "$TX/expected-before"
            : > "$TX/touched"
            case "$1" in
                profile) apply_profile "$2" ;;
                cpu) apply_cpu "$2"; mark_custom ;;
                gpu) apply_gpu "$2"; mark_custom ;;
                fabric) apply_fabric "$2"; mark_custom ;;
                restore)
                    case "$2" in all) restore_all ;; cpu) restore_axis CPU ;; gpu) restore_axis GPU ;; fabric) restore_axis FABRIC ;; esac
                    mark_custom ;;
                governor|cpu-cap)
                    _me_p=$CPU_ROOT/$2
                    if [ "$1" = governor ]; then
                        [ "$(rd "$_me_p/scaling_governor")" = "$4" ] || return 1
                        write_verified CPU "$_me_p/scaling_governor" "$3"
                    else
                        [ "$(rd "$_me_p/scaling_requested_max_freq")" = "$4" ] || return 1
                        write_verified_thermal CPU "$_me_p/scaling_max_freq" "$3"
                    fi
                    state_set CPU custom; mark_custom ;;
            esac
            cp "$EXPECT" "$TX/expected-after"
            awk -F '|' '$1=="E" {last[$3]=$0} END {for(p in last)print last[p]}' \
                "$TX/touched" > "$TX/changed-expected"
            _me_expect=$EXPECT
            EXPECT=$TX/changed-expected
            managed_delay_verify
            EXPECT=$_me_expect
            record_apply
            [ "$ERRORS" -eq 0 ] ;;
    esac
}
managed_request() {
    TXID=$1; _mq_expected=$2; ORIGIN=$3
    shift 3
    case "$TXID" in ''|*[!A-Za-z0-9_-]*) say 'Invalid request ID.' >&2; return 2 ;; esac
    [ "${#TXID}" -le 96 ] || return 2
    case "$_mq_expected" in ''|*[!0-9]*) say 'Invalid revision.' >&2; return 2 ;; esac
    case "$ORIGIN" in app|cli|boot) ;; *) return 2 ;; esac
    for _mq_arg in "$@"; do
        case "$_mq_arg" in ''|*[!A-Za-z0-9_-]*) say 'Invalid operation token.' >&2; return 2 ;; esac
    done
    _mq_request=$(printf '%s\n' "schema=1" "expected=$_mq_expected" "origin=$ORIGIN" "operation=$*")
    TX=$JOURNAL/$TXID
    if [ -r "$TX/request" ]; then
        [ "$(cat "$TX/request")" = "$_mq_request" ] || { say 'Request ID collision.' >&2; return 2; }
        if [ -r "$TX/receipt.json" ]; then cat "$TX/receipt.json"
        elif [ -r "$TX/frequency-recovery.v1" ]; then
            REV=$(cat "$TX/revision") || return 1
            frequency_pending_reply
        elif [ -r "$TX/frequency.v1" ]; then
            REV=$(cat "$TX/revision") || return 1
            frequency_pending_reply
        elif [ -r "$TX/priority.v1" ]; then
            REV=$(cat "$TX/revision") || return 1
            priority_pending_reply
        else return 1
        fi
        return 0
    fi
    _mq_boot_fenced=0
    if [ "$1" = at-boot ]; then
        [ "$#" -ge 3 ] && [ "$2" = "$(boot_id)" ] || { say 'Device restarted. Refresh and review the control.' >&2; return 2; }
        shift 2
        _mq_boot_fenced=1
    fi
    REV=$(managed_get REVISION 0)
    [ "$REV" = "$_mq_expected" ] || { say 'Controller state changed. Refresh and retry.' >&2; return 2; }
    MANAGED_VALIDATION_FAILURE=
    managed_validate "$@" || {
        if [ -n "$MANAGED_VALIDATION_FAILURE" ]; then
            printf 'EXYNOS_PERF_REFUSED|1|%s|validation\n' "$TXID" >&2
        fi
        say "${MANAGED_VALIDATION_FAILURE:-Unsupported operation or changed prior value. Refresh and review the control.}" >&2
        return 2
    }
    case "$1" in cpu|profile|boot-cpu)
        if [ "$2" != none ]; then
            for _mq_p in "$CPU_ROOT"/policy*; do
                [ -r "$_mq_p/scaling_requested_max_freq" ] || { say 'Requested CPU-policy readback is unavailable.' >&2; return 2; }
            done
        fi ;;
    esac
    REV=$((REV + 1))
    mkdir -p "$JOURNAL" || return 1
    managed_pending_add "$TXID" || return 1
    _mq_stage=$(mktemp -d "$JOURNAL/.prepare.XXXXXXXX") || return 1
    printf '%s\n' "$REV" > "$_mq_stage/revision"
    managed_operation_snapshot "$@" > "$_mq_stage/before.state" || return 1
    printf '%s\n' "$_mq_request" > "$_mq_stage/request"
    managed_sync "$_mq_stage/revision" "$_mq_stage/before.state" "$_mq_stage/request" "$_mq_stage" || return 1
    mv "$_mq_stage" "$TX" || return 1
    managed_sync "$JOURNAL" || return 1
    managed_pending_published || return 1
    managed_set REVISION "$REV" || return 1
    HARDWARE_ACCEPTED=0
    MANAGED_SUCCESS_MESSAGE=
    HARDWARE_FAILURE=
    if managed_effect "$@" > "$TX/effect.log" 2>&1; then
        managed_operation_snapshot "$@" > "$TX/after.state" || return 1
        managed_sync "$TX/after.state" "$TX/effect.log" "$TX" || return 1
        case "$1" in
            profile|cpu|gpu|fabric|restore|governor|cpu-cap)
                for _mq_state in "$BASELINE" "$ACTIVE" "$EXPECT"; do
                    [ ! -f "$_mq_state" ] || managed_sync "$_mq_state" || return 1
                done ;;
        esac
        managed_sync "$STATE_DIR" || return 1
        if [ "$1" = frequency-recover ]; then
            if [ ! -r "$TX/receipt.json" ]; then
                frequency_recovery_reconcile || managed_receipt UNCERTAIN 'Priority recovery could not be verified.' >/dev/null
            fi
            if [ -r "$TX/receipt.json" ]; then cat "$TX/receipt.json"; else frequency_pending_reply; fi
        elif [ "$1" = frequency-priority ]; then
            if [ ! -r "$TX/receipt.json" ]; then
                frequency_reconcile || managed_receipt UNCERTAIN 'Frequency worker receipt could not be reconciled.' >/dev/null
            fi
            if [ -r "$TX/receipt.json" ]; then cat "$TX/receipt.json"; else frequency_pending_reply; fi
        elif [ "$1" = gpu-priority ]; then
            if [ ! -r "$TX/receipt.json" ]; then
                priority_reconcile || managed_receipt UNCERTAIN 'GPU worker receipt could not be reconciled.' >/dev/null
            fi
            if [ -r "$TX/receipt.json" ]; then cat "$TX/receipt.json"; else priority_pending_reply; fi
        elif [ "$HARDWARE_ACCEPTED" = 1 ]; then
            managed_receipt ACCEPTED "${MANAGED_SUCCESS_MESSAGE:-Clock request accepted; exact requested-value readback is unavailable. Effective clocks may differ.}"
        else
            managed_receipt APPLIED "${MANAGED_SUCCESS_MESSAGE:-Requested values verified.}"
        fi
    else
        managed_operation_snapshot "$@" > "$TX/after.state" || return 1
        managed_sync "$TX/after.state" "$TX/effect.log" "$TX" || return 1
        managed_receipt PARTIAL "${HARDWARE_FAILURE:-Some values were refused or changed. Review readback before retrying.}"
    fi
}
managed_state_header() {
    _mst_saved=$(sed -n 's/^BOOT|\([^|]*\).*/\1/p' "$BASELINE" 2>/dev/null | head -1)
    if [ "$_mst_saved" = "$(boot_id)" ]; then
        _mst_profile=$(state_get PROFILE unknown); _mst_cpu=$(state_get CPU unknown)
        _mst_gpu=$(state_get GPU unknown); _mst_fabric=$(state_get FABRIC unknown)
    else
        _mst_profile=unknown; _mst_cpu=unknown; _mst_gpu=unknown; _mst_fabric=unknown
    fi
    printf '{"schema":1,"display_control":1,"boot_guard":true,"boot":"%s","revision":%s,"boot_cpu":"%s","profile":"%s","cpu_mode":"%s","gpu_mode":"%s","fabric_mode":"%s",' \
        "$(boot_id)" "$(managed_get REVISION 0)" "$(managed_get BOOT_CPU none)" "$_mst_profile" \
        "$_mst_cpu" "$_mst_gpu" "$_mst_fabric"
    printf '"last_receipt":'
    _mst_id=$(managed_get LAST_ID '')
    if [ -n "$_mst_id" ] && [ -r "$JOURNAL/$_mst_id/receipt.json" ]; then cat "$JOURNAL/$_mst_id/receipt.json"; else printf null; fi
}
managed_clock_state() {
    managed_state_header
    printf ',"clock_only":true'
    hardware_state
    printf '}\n'
}
managed_state() {
    managed_state_header
    printf ',"settings":['
    _mst_sep=''
    _mst_dir=$(mktemp -d "$STATE_DIR/.settings.XXXXXXXX") || return 1
    for _mst_ns in secure system global; do
        android_settings --user 0 list "$_mst_ns" > "$_mst_dir/$_mst_ns" 2>/dev/null || : > "$_mst_dir/$_mst_ns"
    done
    _mst_aod=0
    if service check AODManagerService 2>/dev/null | grep -qx 'Service AODManagerService: found'; then _mst_aod=1; fi
    _mst_managed=$MANAGED
    [ -r "$_mst_managed" ] || _mst_managed=/dev/null
    awk -v aod="$_mst_aod" '
        FILENAME == ARGV[1] {
            split($0, parts, "="); key=parts[1]
            desired[key]=substr($0,length(key)+2); next
        }
        FILENAME != ARGV[5] {
            split($0, parts, "="); key=parts[1]
            ns=FILENAME; sub(/^.*\//,"",ns)
            values[ns SUBSEP key]=substr($0,length(key)+2)
            count[ns SUBSEP key]++; next
        }
        {
            split($0, parts, "|"); id=parts[1]; ns=parts[2]; key=parts[3]
            if (id == "") next
            if (id == "aod" && aod == 1) { ns="system"; key="aod_mode" }
            value=values[ns SUBSEP key]
            if (count[ns SUBSEP key] != 1 || (value != "0" && value != "1")) value="null"
            want=desired["SETTING_" id]
            if (want != "0" && want != "1") want="null"
            printf "%s{\"id\":\"%s\",\"value\":%s,\"desired\":%s,\"binding\":\"%s_%s\"}",sep,id,value,want,ns,key
            sep=","
        }
    ' "$_mst_managed" "$_mst_dir/secure" "$_mst_dir/system" "$_mst_dir/global" "$CATALOG"
    rm -rf "$_mst_dir"
    printf ']'
    hardware_state
    statusbar_state
    printf '}\n'
}
managed_scrub_prior_boot_priority() {
    _msb_boot=$(boot_id)
    [ -n "$_msb_boot" ] && [ -r "$MANAGED" ] || return 0
    _msb_worker_boot=$(managed_get FREQUENCY_WORKER_BOOT '')
    set --
    if [ -n "$_msb_worker_boot" ] && [ "$_msb_worker_boot" != "$_msb_boot" ]; then
        set -- "$@" FREQUENCY_WORKER_BOOT '' FREQUENCY_WORKER_SESSION ''
    fi
    for _msb_res in gpu cpu_ufc little_headroom; do
        frequency_select "$_msb_res" || continue
        _msb_rboot=$(managed_get "${F_PREFIX}BOOT" '')
        if [ -n "$_msb_rboot" ] && [ "$_msb_rboot" != "$_msb_boot" ] &&
                [ "$(managed_get "${F_PREFIX}ENABLED" 0)" = 1 ]; then
            # Nothing was held on this boot. Mark the lane so the restore below starts it again.
            set -- "$@" "${F_PREFIX}ENABLED" 0 "$F_RESTORE_KEY" "$_msb_boot"
        fi
    done
    if [ "$#" -gt 0 ]; then
        managed_set_policy "$@" || :
    fi
}
gos_boot_replay() {
    _gbr_conf=$STATE_DIR/gos-boot-replay.conf
    [ -f "$_gbr_conf" ] && [ ! -L "$_gbr_conf" ] || return 0
    _gbr_enabled=0
    _gbr_apk=''
    _gbr_b64=''
    _gbr_heat=''
    _gbr_autotemp=''
    while IFS='=' read -r _gbr_k _gbr_v || [ -n "$_gbr_k$_gbr_v" ]; do
        case "$_gbr_k" in
            ENABLED) _gbr_enabled=$_gbr_v ;;
            APK_PATH) _gbr_apk=$_gbr_v ;;
            PAYLOAD_B64) _gbr_b64=$_gbr_v ;;
            ALLOW_MORE_HEAT) _gbr_heat=$_gbr_v ;;
            AUTO_TEMP) _gbr_autotemp=$_gbr_v ;;
        esac
    done < "$_gbr_conf"
    [ "$_gbr_enabled" = 1 ] || return 0
    _gbr_live_apk=$(pm path com.mekki.exynos2200 2>/dev/null | sed -n 's/^package://p' | head -1)
    [ -n "$_gbr_live_apk" ] && [ -r "$_gbr_live_apk" ] && _gbr_apk=$_gbr_live_apk
    _gbr_db=/data/data/com.samsung.android.game.gos/databases/gos-db.db
    if [ -n "$_gbr_b64" ] && [ -r "$_gbr_apk" ] && [ -f "$_gbr_db" ]; then
        _gbr_owner=$(stat -c '%u:%g' "$_gbr_db" 2>/dev/null || true)
        if (unset LD_LIBRARY_PATH LD_PRELOAD; CLASSPATH=$_gbr_apk /system/bin/app_process /system/bin com.mekki.exynos2200.gos.GosIpcHelper write "$_gbr_db" set_global_data "$_gbr_b64" >/dev/null 2>&1); then
            [ -n "$_gbr_owner" ] && chown "$_gbr_owner" "${_gbr_db}"* 2>/dev/null || :
            log_msg "replayed saved GOS global prefs on boot"
        else
            log_msg "GOS boot replay write failed"
        fi
    fi
    case "$_gbr_heat" in
        0|30) settings put secure allow_more_heat_value "$_gbr_heat" >/dev/null 2>&1 || : ;;
    esac
    case "$_gbr_autotemp" in
        0|1|2|3) settings put secure game_auto_temperature_control "$_gbr_autotemp" >/dev/null 2>&1 || : ;;
    esac
    am startservice -n com.samsung.android.game.gos/.service.MainIntentService --ei type 9 >/dev/null 2>&1 || :
}

managed_boot() {
    managed_scrub_prior_boot_priority
    _mb_thermal_takeover=
    if command -v thermal_bypass_reconcile >/dev/null 2>&1; then
        if command -v tb_needs_framework_takeover >/dev/null 2>&1 && tb_needs_framework_takeover; then
            _mb_thermal_takeover=$(boot_id)
        else
            thermal_bypass_reconcile >/dev/null 2>&1 || :
        fi
    fi
    _mb_retry_framework=
    if ! hardware_framework_check; then
        _mb_retry_framework=$(boot_id)
        log_msg "framework CPU check unavailable during boot, deferring until Android is ready"
    fi
    _mb_mode=$(managed_get BOOT_CPU none)
    _mb_has_gos=0
    [ -f "$STATE_DIR/gos-boot-replay.conf" ] && [ ! -L "$STATE_DIR/gos-boot-replay.conf" ] && _mb_has_gos=1
    if [ "$_mb_mode" = none ] && [ "$_mb_has_gos" = 0 ] && ! grep -Eq '^(BOOT_(policy[0-9]+|GPU)|HIDE_NOTIFICATION_ICONS)=1$' "$MANAGED" 2>/dev/null; then return 0; fi
    _mb_boot=$(boot_id)
    [ -n "$_mb_boot" ] || return 1
    _mb_claim=$STATE_DIR/boot-$_mb_boot
    [ ! -e "$_mb_claim" ] || { say 'Boot profile already claimed; no replay.'; return 0; }
    printf '%s\n' "$_mb_mode" > "$_mb_claim" || return 1
    managed_sync "$_mb_claim" "$STATE_DIR" || return 1
    if [ "$_mb_mode" != none ]; then
        managed_request "boot-$_mb_boot" "$(managed_get REVISION 0)" boot cpu "$_mb_mode" || :
    fi
    hardware_boot
    if [ "$(managed_get HIDE_NOTIFICATION_ICONS 0)" = 1 ]; then
        _mb_icons=$(statusbar_hidden) && managed_request "boot-$_mb_boot-icons" "$(managed_get REVISION 0)" boot notification-icons 1 "$_mb_icons"
    fi
    [ "$_mb_has_gos" = 1 ] && gos_boot_replay || :
}
# A late module load can overlap a system_server restart while sys.boot_completed is still 1.
# Retry outside the lock; never run managed_boot twice.
managed_retry_framework() {
    priority_uuid_valid "$1" || return 1
    for _mrf_delay in 1 2 4 8 15; do
        sleep "$_mrf_delay"
        [ "$(boot_id)" = "$1" ] || return 1
        tb_framework_birth >/dev/null || continue
        sh "$SELF" managed framework-check >/dev/null || continue
        _mrf_now=$(tb_framework_birth) || continue
        [ "$(rd "$STATE_DIR/framework-clocks.v1")" = "$1:$_mrf_now" ] || continue
        log_msg "framework CPU check recovered after startup"
        return 0
    done
    log_msg "framework CPU check still pending, retry on next app start"
    return 1
}

managed_main() {
    managed_guard || return 2
    umask 077
    case "$1" in
        framework-check)
            # An app restart must not queue behind a long request.
            _mm_birth=$(tb_framework_birth) || return 1
            [ "$(rd "$STATE_DIR/framework-clocks.v1")" != "$(boot_id):$_mm_birth" ] || return 0 ;;
        battery-state) battery_state; return $? ;;
        frequency-capabilities-all) shift; frequency_capabilities_all "$@"; return $? ;;
        frequency-capabilities) shift; frequency_capabilities "$@"; return $? ;;
        cpu-capabilities) frequency_capabilities cpu_ufc; return $? ;;
        gpu-capabilities) priority_capabilities; return $? ;;
        # Lock-free: the files exist before the id is returned and the receipt is published atomically.
        frequency-recovery-result) shift; frequency_recovery_result "$@"; return $? ;;
        # No-op without the lock when nothing is marked.
        priority-restore) frequency_boot_restore_run "$(boot_id)" now; return $? ;;
    esac
    if [ "$1" = battery-plan ]; then
        shift
        battery_plan "$@"
        return $?
    fi
    acquire_lock || return 2
    case "$1" in
        observe|clock-observe)
            if [ "$1" = observe ]; then managed_render managed_state; else managed_render managed_clock_state; fi
            _mm_rc=$?; release_lock; return "$_mm_rc" ;;
        display-state|display-observe)
            if [ "$1" = display-state ]; then display_state; else display_observe; fi
            _mm_rc=$?; release_lock; return "$_mm_rc" ;;
        frequency-states)
            shift; frequency_states "$@"
            _mm_rc=$?; release_lock; return "$_mm_rc" ;;
        frequency-state)
            shift; frequency_state "$@"
            _mm_rc=$?; release_lock; return "$_mm_rc" ;;
        gpu-state)
            priority_state
            _mm_rc=$?; release_lock; return "$_mm_rc" ;;
    esac
    managed_reconcile || { release_lock; return 2; }
    case "$1" in
        framework-check) hardware_framework_check ;;
        state) managed_render managed_state ;;
        clock-state) managed_render managed_clock_state ;;
        request) shift; managed_request "$@" ;;
        boot)
            managed_boot
            _mm_boot_rc=$?
            battery_boot
            _mm_battery_rc=$?
            _mm_freq_worker=
            if frequency_boot_recover_needed; then _mm_freq_worker=$FBR_WORKER; fi
            release_lock
            _mm_freq_rc=0
            if [ -n "$_mm_freq_worker" ]; then
                frequency_boot_recover_run "$(boot_id)" "$_mm_freq_worker"
                _mm_freq_rc=$?
            fi
            if [ -n "$_mb_thermal_takeover" ]; then
                thermal_bypass_framework_takeover >/dev/null 2>&1 || :
            fi
            if [ -n "$_mb_retry_framework" ]; then
                managed_retry_framework "$_mb_retry_framework" || :
            fi
            frequency_boot_restore_run "$(boot_id)" wait || :
            [ "$_mm_boot_rc" = 0 ] && [ "$_mm_battery_rc" = 0 ] && [ "$_mm_freq_rc" = 0 ]
            return $? ;;
        cli) shift; managed_request "cli-$(date +%s)-$$" "$(managed_get REVISION 0)" cli "$@" ;;
        *) say 'Usage: managed state|clock-state|request ID REVISION ORIGIN OP ARGS|boot' >&2; release_lock; return 2 ;;
    esac
    _mm_rc=$?
    release_lock
    return "$_mm_rc"
}
