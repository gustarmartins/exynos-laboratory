# The kernel's "no limit" CPU maximum. For the GPU, 0 releases either bound.
HARDWARE_NO_LIMIT=2147483647
hardware_gpu() {
    GPU_PATH= GPU_KIND= GPU_HZ=1
    if [ -r "$KGSL/devfreq/governor" ] && [ -r "$KGSL/devfreq/available_frequencies" ]; then
        GPU_PATH=$KGSL/devfreq; GPU_KIND=kgsl; GPU_HZ=1
        return 0
    fi
    _hg_count=0
    for _hg_p in "$DEVFREQ_ROOT"/*; do
        [ -r "$_hg_p/governor" ] && [ -r "$_hg_p/available_frequencies" ] || continue
        case "${_hg_p##*/}" in
            *.sgpu)
                case " $(rd "$_hg_p/available_governors") " in
                    *" sgpu_governor "*) GPU_PATH=$_hg_p; GPU_KIND=sgpu; GPU_HZ=1000; _hg_count=$((_hg_count + 1)) ;;
                esac ;;
        esac
    done
    [ "$_hg_count" = 1 ] && return 0
    GPU_PATH= GPU_KIND=; return 1
}
hardware_cpu_read_path() {
    if [ -r "$CPU_ROOT/$1/scaling_requested_max_freq" ]; then
        printf '%s/scaling_requested_max_freq' "$CPU_ROOT/$1"
    else
        printf '%s/scaling_max_freq' "$CPU_ROOT/$1"
    fi
}
hardware_token() {
    case "$1" in ''|*[!A-Za-z0-9_-]*) return 1 ;; esac
}
hardware_uint() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    [ "${#1}" -le 15 ]
}
hardware_frequency() {
    [ "$1" = keep ] || hardware_uint "$1"
}
hardware_frequency_le() {
    hardware_uint "$1" && hardware_uint "$2" || return 1
    awk -v lower="$1" -v upper="$2" 'BEGIN {exit !(lower <= upper)}'
}
hardware_policy_id() {
    case "$1" in policy*) _hpi=${1#policy} ;; *) return 1 ;; esac
    hardware_uint "$_hpi" && [ -d "$CPU_ROOT/$1" ]
}
# On Qualcomm kernels with cpufreq_limit and sched_walt, cpufreq_walt_get_adaptive_freq reads
# governor_data as waltgov_policy without checking the governor. schedutil, conservative and
# ondemand set that field and panic the kernel. walt, performance and powersave are safe.
hardware_cflm_walt_policy() {
    _hcwp_mod=${EXYNOS_PERF_SYS_MODULE_ROOT:-/sys/module}
    [ -d "$_hcwp_mod/cpufreq_limit" ] || return 1
    if [ -d "$_hcwp_mod/sched_walt" ] || [ -d "$CPU_ROOT/$1/walt" ]; then
        return 0
    fi
    case " $(rd "$CPU_ROOT/$1/scaling_available_governors") " in *" walt "*) return 0 ;; esac
    return 1
}
hardware_governor_allowed() {
    hardware_cflm_walt_policy "$1" || return 0
    case "$2" in
        walt|performance|powersave) return 0 ;;
        *)
            MANAGED_VALIDATION_FAILURE="Governor $2 is blocked on Samsung cpufreq_limit + sched_walt kernels (causes cpufreq_walt_get_adaptive_freq panic). Use walt."
            HARDWARE_FAILURE=$MANAGED_VALIDATION_FAILURE
            return 1 ;;
    esac
}
hardware_validate_policy() {
    [ "$#" = 6 ] && hardware_policy_id "$2" || return 1
    hardware_token "$3" && hardware_frequency "$4" && hardware_token "$5" || return 1
    case " $(rd "$CPU_ROOT/$2/scaling_available_governors") " in *" $3 "*) ;; *) return 1 ;; esac
    hardware_governor_allowed "$2" "$3" || return 1
    [ -w "$CPU_ROOT/$2/scaling_governor" ] && [ "$(rd "$CPU_ROOT/$2/scaling_governor")" = "$5" ] || return 1
    [ "$4" = keep ] && return 0
    hardware_uint "$6" && [ -w "$CPU_ROOT/$2/scaling_max_freq" ] || return 1
    if [ -r "$CPU_ROOT/$2/scaling_requested_max_freq" ]; then
        [ "$(rd "$CPU_ROOT/$2/scaling_requested_max_freq")" = "$6" ]
    else
        hardware_uint "$(rd "$CPU_ROOT/$2/scaling_max_freq")"
    fi
}
hardware_validate_gpu_bound() {
    hardware_uint "$2" && [ -w "$1" ] || return 1
    _hvgb_live=$(rd "$1")
    if [ "$GPU_KIND" = sgpu ] || [ "$GPU_KIND" = kgsl ]; then
        # SGPU and KGSL devfreq reads return the aggregate of all votes (thermal, HyPer, PM QoS),
        # not just our prior value. The managed revision guards ours.
        hardware_uint "$_hvgb_live"
    else
        [ "$_hvgb_live" = "$2" ]
    fi
}
hardware_validate_gpu() {
    [ "$#" = 8 ] && hardware_gpu && [ "$GPU_KIND" = "$2" ] || return 1
    hardware_token "$3" && hardware_token "$6" || return 1
    hardware_frequency "$4" && hardware_frequency "$5" || return 1
    if [ "$GPU_KIND" != sgpu ] && { [ "$4" != keep ] || [ "$5" != keep ]; }; then
        _hvg_min=$4; _hvg_max=$5
        [ "$_hvg_min" != keep ] || _hvg_min=$(rd "$GPU_PATH/min_freq")
        [ "$_hvg_max" != keep ] || _hvg_max=$(rd "$GPU_PATH/max_freq")
        [ "$_hvg_max" = 0 ] || hardware_frequency_le "$_hvg_min" "$_hvg_max" || return 1
    fi
    # SGPU stores update independent PM QoS requests while reads return the aggregate, so an untouched
    # sibling is not our bound. Saved votes may cross (the ceiling wins), including max=0. Keep them.
    case " $(rd "$GPU_PATH/available_governors") " in *" $3 "*) ;; *) return 1 ;; esac
    [ -w "$GPU_PATH/governor" ] && [ "$(rd "$GPU_PATH/governor")" = "$6" ] || return 1
    if [ "$4" != keep ]; then
        hardware_validate_gpu_bound "$GPU_PATH/min_freq" "$7" || return 1
    fi
    if [ "$5" != keep ]; then
        hardware_validate_gpu_bound "$GPU_PATH/max_freq" "$8" || return 1
    fi
}
hardware_write_label() {
    case "$1" in
        */governor|*/scaling_governor) HARDWARE_LABEL=Governor ;;
        */min_freq|*/scaling_min_freq) HARDWARE_LABEL='Minimum frequency' ;;
        */max_freq|*/scaling_max_freq) HARDWARE_LABEL='Maximum frequency' ;;
        *) HARDWARE_LABEL=Control ;;
    esac
}
hardware_write() {
    _hw_path=$1; _hw_want=$2; _hw_read=${3:-$1}
    HARDWARE_FAILURE='Could not save the hardware journal; this write was not attempted.'
    printf '%s|%s|%s\n' "$_hw_path" "$(rd "$_hw_read")" "$_hw_want" >> "$TX/hardware-before" || return 1
    managed_sync "$TX/hardware-before" || return 1
    battery_manual_path "$_hw_path" || return 1
    hardware_write_label "$_hw_path"
    HARDWARE_FAILURE="$HARDWARE_LABEL write was rejected."
    printf '%s' "$_hw_want" > "$_hw_path" || return 1
    HARDWARE_FAILURE="$HARDWARE_LABEL readback changed after the request."
    _hw_now=$(rd "$_hw_read")
    sleep 0.03
    _hw_later=$(rd "$_hw_read")
    if [ "$_hw_now" != "$_hw_want" ] || [ "$_hw_later" != "$_hw_want" ]; then
        sleep 0.1
        _hw_now=$(rd "$_hw_read")
        _hw_later=$_hw_now
    fi
    printf '%s|%s|%s|%s\n' "$_hw_path" "$_hw_want" "$_hw_now" "$_hw_later" >> "$TX/delayed-readback"
    [ "$_hw_now" = "$_hw_want" ] && [ "$_hw_later" = "$_hw_want" ] || return 1
    HARDWARE_FAILURE=
}
hardware_request_frequency() {
    _hrf_path=$1; _hrf_want=$2
    [ "$_hrf_want" = keep ] && return 0
    HARDWARE_FAILURE='Could not save the hardware journal; this write was not attempted.'
    printf '%s|%s|%s\n' "$_hrf_path" "$(rd "$_hrf_path")" "$_hrf_want" >> "$TX/hardware-before" || return 1
    managed_sync "$TX/hardware-before" || return 1
    battery_manual_path "$_hrf_path" || return 1
    hardware_write_label "$_hrf_path"
    HARDWARE_FAILURE="$HARDWARE_LABEL request was rejected."
    printf '%s' "$_hrf_want" > "$_hrf_path" || return 1
    HARDWARE_FAILURE="$HARDWARE_LABEL readback is unavailable; the request is unverified."
    _hrf_now=$(rd "$_hrf_path")
    sleep 0.03
    _hrf_later=$(rd "$_hrf_path")
    if ! hardware_uint "$_hrf_now" || ! hardware_uint "$_hrf_later"; then
        sleep 0.1
        _hrf_now=$(rd "$_hrf_path")
        _hrf_later=$_hrf_now
    fi
    printf '%s|%s|%s|%s|effective-only\n' "$_hrf_path" "$_hrf_want" "$_hrf_now" "$_hrf_later" >> "$TX/delayed-readback"
    hardware_uint "$_hrf_now" && hardware_uint "$_hrf_later" || return 1
    HARDWARE_ACCEPTED=1
    HARDWARE_FAILURE=
}
hardware_default_cpu_governor() {
    if [ "${HARDWARE_DEFAULT_CPU_READ:-0}" != 1 ]; then
        HARDWARE_DEFAULT_CPU_READ=1
        HARDWARE_DEFAULT_CPU_SOURCE=kernel
        # Read the stock boot governor from Samsung's vendor init.
        _hdcg_vendor_dir=${EXYNOS_PERF_VENDOR_INIT_ROOT:-/vendor/etc/init}
        for _hdcg_rc in "$_hdcg_vendor_dir"/init.s5e*.rc "$_hdcg_vendor_dir"/init.exynos*.rc; do
            [ -r "$_hdcg_rc" ] || continue
            _hdcg_found=$(awk '$1=="write" && $2 ~ /\/cpufreq\/policy0\/scaling_governor$/ {g=$3} END {if (g != "") print g}' "$_hdcg_rc" 2>/dev/null)
            if hardware_token "$_hdcg_found"; then
                HARDWARE_DEFAULT_CPU=$_hdcg_found
                HARDWARE_DEFAULT_CPU_SOURCE=vendor
                DEFAULT_GOV=$HARDWARE_DEFAULT_CPU
                return 0
            fi
        done
        _hdcg_root=${EXYNOS_PERF_SYS_MODULE_ROOT:-/sys/module}
        HARDWARE_DEFAULT_CPU=$(rd "$_hdcg_root/cpufreq/parameters/default_governor")
        if ! hardware_token "$HARDWARE_DEFAULT_CPU"; then
            HARDWARE_DEFAULT_CPU=$(awk '{for(i=1;i<=NF;i++) if($i ~ /^cpufreq.default_governor=/) {sub(/^cpufreq.default_governor=/,"",$i);print $i}}' "$PROC_ROOT/cmdline" 2>/dev/null)
        fi
        if ! hardware_token "$HARDWARE_DEFAULT_CPU" && [ -r "$PROC_ROOT/config.gz" ]; then
            HARDWARE_DEFAULT_CPU=$(gzip -dc "$PROC_ROOT/config.gz" 2>/dev/null | awk -F= '$1 ~ /^CONFIG_CPU_FREQ_DEFAULT_GOV_[A-Z_]+$/ && $2=="y" {name=$1;sub(/^CONFIG_CPU_FREQ_DEFAULT_GOV_/,"",name);value=tolower(name);n++} END {if(n==1)print value}')
        fi
    fi
    hardware_token "$HARDWARE_DEFAULT_CPU" || return 1
    DEFAULT_GOV=$HARDWARE_DEFAULT_CPU
}
# Many kernels boot on "performance" and a vendor script picks the real governor later (Snapdragon
# 8 Gen 2 does). Never treat it as stock. Prefer walt, then this boot's first, then Samsung's.
hardware_default_governor_for() {
    [ "${HARDWARE_DEFAULT_CPU_SOURCE:-kernel}" != vendor ] || return 0
    _hdgf_all=" $(rd "$CPU_ROOT/$1/scaling_available_governors") "
    case "$_hdgf_all" in *' walt '*) DEFAULT_GOV=walt; return 0 ;; esac
    case "$DEFAULT_GOV" in performance|powersave|userspace) ;; *) return 0 ;; esac
    _hdgf_base=''
    [ "$(managed_get "BASE_${1}_BOOT" '')" != "$(boot_id)" ] || _hdgf_base=$(managed_get "BASE_${1}_GOVERNOR" '')
    for _hdgf_gov in "$_hdgf_base" energy_step energy_aware schedutil; do
        case "$_hdgf_gov" in ''|performance|powersave|userspace) continue ;; esac
        case "$_hdgf_all" in *" $_hdgf_gov "*) DEFAULT_GOV=$_hdgf_gov; return 0 ;; esac
    done
    return 1
}
hardware_default_policy_values() {
    hardware_policy_id "$1" && hardware_default_cpu_governor && hardware_default_governor_for "$1" || return 1
    case " $(rd "$CPU_ROOT/$1/scaling_available_governors") " in *" $DEFAULT_GOV "*) ;; *) return 1 ;; esac
    hardware_governor_allowed "$1" "$DEFAULT_GOV" || return 1
    DEFAULT_MAX=keep; DEFAULT_MODE=governor-only
    if [ -r "$CPU_ROOT/$1/scaling_requested_max_freq" ]; then
        DEFAULT_MAX=$(rd "$CPU_ROOT/$1/cpuinfo_max_freq")
        hardware_uint "$DEFAULT_MAX" || return 1
        DEFAULT_MODE=requested-range
    elif awk -F. 'NR==1 {known=($1>5 || ($1==5 && $2>=4))} END {exit !known}' "$PROC_ROOT/sys/kernel/osrelease" 2>/dev/null; then
        DEFAULT_MAX=$HARDWARE_NO_LIMIT; DEFAULT_MODE=freq-qos-release
    fi
}
hardware_default_gpu_values() {
    hardware_gpu || return 1
    _hdgv_class=${EXYNOS_PERF_DEVFREQ_CLASS_ROOT:-/sys/class/devfreq}
    [ "$(readlink -f "$GPU_PATH/subsystem" 2>/dev/null)" = "$(readlink -f "$_hdgv_class" 2>/dev/null)" ] &&
        [ -d "$_hdgv_class" ] || return 1
    DEFAULT_GOV=$(rd "$GPU_PATH/default_governor")
    if ! hardware_token "$DEFAULT_GOV"; then
        set -- $(rd "$GPU_PATH/available_governors")
        [ "$#" = 1 ] || return 1
        DEFAULT_GOV=$1
    fi
    hardware_token "$DEFAULT_GOV" || return 1
    case " $(rd "$GPU_PATH/available_governors") " in *" $DEFAULT_GOV "*) ;; *) return 1 ;; esac
}
hardware_defaults_validate() {
    case "$1" in
        default-policy)
            [ "$#" = 4 ] && hardware_default_policy_values "$2" || return 1
            hardware_validate_policy policy "$2" "$DEFAULT_GOV" "$DEFAULT_MAX" "$3" "$4" ;;
        default-gpu)
            [ "$#" = 5 ] && hardware_default_gpu_values && [ "$GPU_KIND" = "$2" ] || return 1
            hardware_uint "$4" && hardware_uint "$5" &&
            hardware_validate_gpu gpu-policy "$2" "$DEFAULT_GOV" keep keep "$3" "$4" "$5" &&
                hardware_validate_gpu_bound "$GPU_PATH/min_freq" "$4" &&
                hardware_validate_gpu_bound "$GPU_PATH/max_freq" "$5" ;;
        *) return 1 ;;
    esac
}
hardware_defaults() {
    hardware_defaults_validate "$@" || return 1
    case "$1" in
        default-policy)
            _hd_id=$2
            HARDWARE_SETTING_DEFAULT=1
            hardware_apply_policy policy "$2" "$DEFAULT_GOV" "$DEFAULT_MAX" "$3" "$4"
            _hd_result=$?; HARDWARE_SETTING_DEFAULT=0
            return "$_hd_result" ;;
        default-gpu)
            _hd_gov=$DEFAULT_GOV
            hardware_capture_gpu && hardware_write "$GPU_PATH/governor" "$_hd_gov" || return 1
            hardware_request_frequency "$GPU_PATH/min_freq" 0 && hardware_request_frequency "$GPU_PATH/max_freq" 0 || return 1
            managed_set_policy GPU_KIND "$GPU_KIND" GPU_PATH "$GPU_PATH" GPU_HZ "$GPU_HZ" \
                GPU_GOVERNOR "$_hd_gov" GPU_MIN keep GPU_MAX keep GPU_DEFAULTS 1 ;;
    esac
}
# Saved clocks are in force only if they were applied on this kernel boot.
hardware_applied_this_boot() {
    managed_read "BASE_${1}_BOOT" ''
    [ -n "$MANAGED_VALUE" ] && [ "$MANAGED_VALUE" = "$(boot_id)" ]
}
hardware_capture_policy() {
    _hcp_id=$1; _hcp_cores=$(rd "$CPU_ROOT/$1/related_cpus")
    if [ "$(managed_get "BASE_${1}_BOOT" '')" = "$(boot_id)" ] &&
        [ "$(managed_get "BASE_${1}_CORES" '')" = "$_hcp_cores" ]; then return 0; fi
    _hcp_gov=$(rd "$CPU_ROOT/$1/scaling_governor")
    hardware_token "$_hcp_gov" || return 1
    _hcp_max=$(rd "$CPU_ROOT/$1/scaling_requested_max_freq")
    hardware_uint "$_hcp_max" || _hcp_max=keep
    managed_set_policy "BASE_${_hcp_id}_BOOT" "$(boot_id)" "BASE_${_hcp_id}_CORES" "$_hcp_cores" \
        "BASE_${_hcp_id}_GOVERNOR" "$_hcp_gov" "BASE_${_hcp_id}_MAX" "$_hcp_max"
}
hardware_capture_gpu() {
    if [ "$(managed_get BASE_GPU_BOOT '')" = "$(boot_id)" ] &&
        [ "$(managed_get BASE_GPU_PATH '')" = "$GPU_PATH" ] &&
        [ "$(managed_get BASE_GPU_KIND ''):$(managed_get BASE_GPU_HZ '')" = "$GPU_KIND:$GPU_HZ" ]; then return 0; fi
    _hcg_gov=$(rd "$GPU_PATH/governor")
    hardware_token "$_hcg_gov" || return 1
    managed_set_policy BASE_GPU_BOOT "$(boot_id)" BASE_GPU_PATH "$GPU_PATH" \
        BASE_GPU_KIND "$GPU_KIND" BASE_GPU_HZ "$GPU_HZ" BASE_GPU_GOVERNOR "$_hcg_gov"
}
hardware_policy_restore_values() {
    hardware_policy_id "$1" || return 1
    managed_read "BASE_${1}_BOOT" ''
    [ "$MANAGED_VALUE" = "$(boot_id)" ] || return 1
    managed_read "BASE_${1}_CORES" ''
    [ "$MANAGED_VALUE" = "$(rd "$CPU_ROOT/$1/related_cpus")" ] || return 1
    managed_read "BASE_${1}_GOVERNOR" ''
    RESTORE_GOV=$MANAGED_VALUE
    managed_read "BASE_${1}_MAX" ''
    RESTORE_MAX=$MANAGED_VALUE
    hardware_token "$RESTORE_GOV" && hardware_frequency "$RESTORE_MAX" || return 1
    case " $(rd "$CPU_ROOT/$1/scaling_available_governors") " in *" $RESTORE_GOV "*) ;; *) return 1 ;; esac
}
hardware_gpu_restore_values() {
    hardware_gpu || return 1
    managed_read BASE_GPU_BOOT ''
    [ "$MANAGED_VALUE" = "$(boot_id)" ] || return 1
    managed_read BASE_GPU_PATH ''
    [ "$MANAGED_VALUE" = "$GPU_PATH" ] || return 1
    managed_read BASE_GPU_KIND ''
    [ "$MANAGED_VALUE" = "$GPU_KIND" ] || return 1
    managed_read BASE_GPU_HZ ''
    [ "$MANAGED_VALUE" = "$GPU_HZ" ] || return 1
    managed_read BASE_GPU_GOVERNOR ''
    RESTORE_GOV=$MANAGED_VALUE
    hardware_token "$RESTORE_GOV" || return 1
    case " $(rd "$GPU_PATH/available_governors") " in *" $RESTORE_GOV "*) ;; *) return 1 ;; esac
}
hardware_restore_validate() {
    case "$1" in
        restore-policy)
            [ "$#" = 4 ] && hardware_policy_restore_values "$2" || return 1
            hardware_validate_policy policy "$2" "$RESTORE_GOV" "$RESTORE_MAX" "$3" "$4" ;;
        restore-gpu)
            [ "$#" = 5 ] && hardware_gpu_restore_values && [ "$2" = "$GPU_KIND" ] || return 1
            hardware_validate_gpu gpu-policy "$2" "$RESTORE_GOV" keep keep "$3" "$4" "$5" ;;
        *) return 1 ;;
    esac
}
hardware_restore() {
    hardware_restore_validate "$@" || return 1
    case "$1" in
        restore-policy)
            HARDWARE_RESTORING_POLICY=1
            hardware_apply_policy policy "$2" "$RESTORE_GOV" "$RESTORE_MAX" "$3" "$4"
            _hr_result=$?; HARDWARE_RESTORING_POLICY=0
            return "$_hr_result" ;;
        restore-gpu) hardware_apply_gpu gpu-policy "$2" "$RESTORE_GOV" keep keep "$3" "$4" "$5" ;;
    esac
}
hardware_validate_selected_policy() {
    [ "$#" = 7 ] && hardware_policy_id "$2" || return 1
    case "$5" in ''|*[!0-9a-f]*) return 1 ;; esac
    [ "${#5}" = 64 ] && hardware_uint "$7" || return 1
    _hvs_cores=$(rd "$CPU_ROOT/$2/related_cpus")
    [ -n "$_hvs_cores" ] && [ "$(managed_get "CPU_${2}_CORES" '')" = "$_hvs_cores" ] || return 1
    [ "$(printf '%s' "$_hvs_cores" | sha256sum | cut -d ' ' -f1)" = "$5" ] || return 1
    [ "$(managed_get "CPU_${2}_DEFAULTS" 0)" = 1 ] &&
        [ "$(managed_get "CPU_${2}_DEFAULTS_BOOT" '')" = "$(boot_id)" ] &&
        [ "$(managed_get "CPU_${2}_GOVERNOR" '')" = "$6" ] || return 1
    hardware_validate_policy policy "$2" "$3" "$4" "$6" "$7"
}
hardware_apply_selected_policy() {
    hardware_validate_selected_policy "$@" || return 1
    HARDWARE_RESTORING_SELECTION=1
    HARDWARE_SELECTION_CORES=$_hvs_cores
    hardware_apply_policy policy "$2" "$3" "$4" "$6" "$7"
    _has_result=$?
    HARDWARE_RESTORING_SELECTION=0
    HARDWARE_SELECTION_CORES=
    return "$_has_result"
}
hardware_apply_policy() {
    hardware_validate_policy "$@" || return 1
    _hap_id=$2; _hap_gov=$3; _hap_max=$4
    if [ "${HARDWARE_RESTORING_SELECTION:-0}" = 1 ]; then
        [ "$(rd "$CPU_ROOT/$_hap_id/related_cpus")" = "$HARDWARE_SELECTION_CORES" ] || return 1
    fi
    _hap_applied=0
    ! hardware_applied_this_boot "$_hap_id" || _hap_applied=1
    hardware_capture_policy "$_hap_id" || return 1
    if [ "$(rd "$CPU_ROOT/$_hap_id/scaling_governor")" != "$_hap_gov" ]; then
        hardware_write "$CPU_ROOT/$_hap_id/scaling_governor" "$_hap_gov" || return 1
    fi
    if [ "$_hap_max" != keep ]; then
        if [ -r "$CPU_ROOT/$_hap_id/scaling_requested_max_freq" ]; then
            hardware_write "$CPU_ROOT/$_hap_id/scaling_max_freq" "$_hap_max" "$(hardware_cpu_read_path "$_hap_id")" || return 1
        else
            hardware_request_frequency "$CPU_ROOT/$_hap_id/scaling_max_freq" "$_hap_max" || return 1
        fi
    fi
    _hap_cores=$(rd "$CPU_ROOT/$_hap_id/related_cpus")
    if [ "${HARDWARE_RESTORING_SELECTION:-0}" = 1 ] && [ "$_hap_cores" != "$HARDWARE_SELECTION_CORES" ]; then
        HARDWARE_FAILURE='CPU policy membership changed during restoration. Review the partial result.'
        return 1
    fi
    # A governor change must not claim a maximum from an earlier boot.
    if [ "${HARDWARE_RESTORING_SELECTION:-0}" != 1 ] && [ "$_hap_max" = keep ] && [ "$_hap_applied" = 1 ] &&
       [ "$(managed_get "CPU_${_hap_id}_CORES" '')" = "$_hap_cores" ]; then
        _hap_max=$(managed_get "CPU_${_hap_id}_MAX" keep)
    fi
    HARDWARE_FAILURE="Live values changed, but the saved CPU policy could not be recorded."
    _hap_defaults_boot=none
    [ "${HARDWARE_SETTING_DEFAULT:-0}" != 1 ] || _hap_defaults_boot=$(boot_id)
    _hap_owner=$(managed_get "CPU_${_hap_id}_CAP_OWNER" none)
    _hap_arm=0
    if [ "${HARDWARE_SETTING_DEFAULT:-0}" = 1 ] || [ "${HARDWARE_RESTORING_POLICY:-0}" = 1 ] || [ "$_hap_max" = keep ]; then
        _hap_owner=none
    elif [ "$4" = "$HARDWARE_NO_LIMIT" ]; then
        _hap_owner=none
        HARDWARE_ACCEPTED=0
        MANAGED_SUCCESS_MESSAGE='Clock limit removed.'
    elif [ "$4" != keep ]; then
        _hap_owner=none
        if [ "$CPU_ROOT" = /sys/devices/system/cpu/cpufreq ] && [ "$(getprop ro.product.device)" = r11s ] &&
           [ "$(rd "$CPU_ROOT/$_hap_id/scaling_driver")" = exynos_cpufreq ]; then
            case "$_hap_id:$_hap_cores" in
                "policy0:0 1 2 3"|"policy4:4 5 6"|"policy7:7") _hap_arm=1; _hap_owner=$TXID ;;
            esac
        fi
    fi
    managed_set_policy "CPU_${_hap_id}_GOVERNOR" "$_hap_gov" \
        "CPU_${_hap_id}_MAX" "$_hap_max" "CPU_${_hap_id}_CORES" "$_hap_cores" \
        "CPU_${_hap_id}_DEFAULTS" "${HARDWARE_SETTING_DEFAULT:-0}" \
        "CPU_${_hap_id}_DEFAULTS_BOOT" "$_hap_defaults_boot" "CPU_${_hap_id}_CAP_OWNER" "$_hap_owner" || return 1
    if [ "$_hap_arm" = 1 ]; then
        HARDWARE_FAILURE='Could not hold the selected cluster clock ceiling.'
        "$PERF_FSYNC" --hold-cluster-ceiling "$STATE_DIR" "$_hap_id" "$_hap_max" "$_hap_owner" || return 1
        sleep 0.1
        _hap_effective=$(rd "$CPU_ROOT/$_hap_id/scaling_max_freq")
        hardware_uint "$_hap_effective" && [ "$_hap_effective" -le "$_hap_max" ] || return 1
        HARDWARE_ACCEPTED=0
        MANAGED_SUCCESS_MESSAGE='Cluster ceiling applied and verified.'
    elif [ "$4" = "$HARDWARE_NO_LIMIT" ]; then
        # The previous holder drops its vote as soon as it sees the new owner.
        sleep 0.1
    fi
    HARDWARE_FAILURE=
}
hardware_apply_gpu() {
    hardware_validate_gpu "$@" || {
        HARDWARE_FAILURE='GPU controls changed before any hardware write. Refresh and review.'
        return 1
    }
    _hag_gov=$3; _hag_min=$4; _hag_max=$5
    _hag_applied=0
    ! hardware_applied_this_boot GPU || _hag_applied=1
    hardware_capture_gpu || return 1
    if [ "$(rd "$GPU_PATH/governor")" != "$_hag_gov" ]; then
        hardware_write "$GPU_PATH/governor" "$_hag_gov" || return 1
    fi
    _hag_live_max=$(rd "$GPU_PATH/max_freq")
    if [ "$_hag_min" != keep ] && [ "$_hag_max" != keep ] && { ! hardware_frequency_le "$_hag_min" "${_hag_live_max:-$8}" || [ "$_hag_max" = 0 ]; }; then
        hardware_request_frequency "$GPU_PATH/max_freq" "$_hag_max" && hardware_request_frequency "$GPU_PATH/min_freq" "$_hag_min" || return 1
    else
        hardware_request_frequency "$GPU_PATH/min_freq" "$_hag_min" && hardware_request_frequency "$GPU_PATH/max_freq" "$_hag_max" || return 1
    fi
    if [ "$_hag_applied" = 1 ] && [ "$GPU_KIND" = "$(managed_get GPU_KIND '')" ] && [ "$GPU_PATH" = "$(managed_get GPU_PATH '')" ] && [ "$GPU_HZ" = "$(managed_get GPU_HZ '')" ]; then
        [ "$_hag_min" != keep ] || _hag_min=$(managed_get GPU_MIN keep)
        [ "$_hag_max" != keep ] || _hag_max=$(managed_get GPU_MAX keep)
    fi
    HARDWARE_FAILURE="Live values changed, but the saved GPU policy could not be recorded."
    managed_set_policy GPU_KIND "$GPU_KIND" GPU_PATH "$GPU_PATH" GPU_HZ "$GPU_HZ" \
        GPU_GOVERNOR "$_hag_gov" GPU_MIN "$_hag_min" GPU_MAX "$_hag_max" GPU_DEFAULTS 0
}
hardware_boot_validate() {
    case "$1" in
        boot-policy)
            [ "$#" = 3 ] && hardware_policy_id "$2" || return 1
            case "$3" in 0) return 0 ;; 1)
                _hbv_gov=$(managed_get "CPU_${2}_GOVERNOR" '')
                hardware_token "$_hbv_gov" &&
                hardware_governor_allowed "$2" "$_hbv_gov" &&
                hardware_frequency "$(managed_get "CPU_${2}_MAX" '')" &&
                [ "$(managed_get "CPU_${2}_CORES" '')" = "$(rd "$CPU_ROOT/$2/related_cpus")" ] ;;
                *) return 1 ;;
            esac ;;
        boot-gpu)
            [ "$#" = 2 ] || return 1
            case "$2" in 0) return 0 ;; 1)
                hardware_gpu && [ "$GPU_KIND" = "$(managed_get GPU_KIND '')" ] &&
                [ "$GPU_PATH" = "$(managed_get GPU_PATH '')" ] && [ "$GPU_HZ" = "$(managed_get GPU_HZ '')" ] &&
                hardware_token "$(managed_get GPU_GOVERNOR '')" && hardware_frequency "$(managed_get GPU_MIN '')" && hardware_frequency "$(managed_get GPU_MAX '')" ;;
                *) return 1 ;;
            esac ;;
        *) return 1 ;;
    esac
}
# A soft restart keeps the Linux boot id. Handle each new system_server once, even if several
# callers race, and restore the CPU maxima set on this kernel boot.
hardware_framework_check() {
    [ "$(getprop ro.product.device 2>/dev/null)" = r11s ] || return 0
    _hfc_boot=$(boot_id) || return 1
    priority_uuid_valid "$_hfc_boot" || return 1
    _hfc_birth=$(tb_framework_birth) || return 1
    hardware_uint "$_hfc_birth" && [ "$_hfc_birth" -gt 0 ] || return 1
    _hfc_stamp=$STATE_DIR/framework-clocks.v1
    _hfc_last=$(rd "$_hfc_stamp")
    [ "$_hfc_last" != "$_hfc_boot:$_hfc_birth" ] || return 0
    _hfc_previous=0
    case "$_hfc_last" in
        "$_hfc_boot:"*) _hfc_previous=${_hfc_last#*:} ;;
    esac
    hardware_uint "$_hfc_previous" && [ "$_hfc_previous" -lt "$_hfc_birth" ] || return 1
    if [ "$_hfc_previous" -gt 0 ]; then
        # A pending recovery owns its revision until it finishes.
        [ ! -e "$PENDING_INDEX" ] || [ "$(wc -l < "$PENDING_INDEX")" -le 2 ] || return 0
        if [ -r "$BATTERY_LEASE" ]; then
            case "$(priority_field "$BATTERY_LEASE" phase)" in
                PREPARING|ACTIVE|ENDING|ATTENTION) return 0 ;;
            esac
        fi
    fi
    printf '%s:%s\n' "$_hfc_boot" "$_hfc_birth" | frequency_atomic "$_hfc_stamp" || return 1
    [ "$_hfc_previous" -gt 0 ] || return 0
    log_msg "framework changed $_hfc_previous -> $_hfc_birth; checking saved FE CPU maxima"
    for _hfc_id in policy7 policy4 policy0; do
        [ "$(managed_get "CPU_${_hfc_id}_DEFAULTS" 1)" = 0 ] || continue
        [ "$(managed_get "BASE_${_hfc_id}_BOOT" '')" = "$_hfc_boot" ] || continue
        [ "$(managed_get "CPU_${_hfc_id}_CAP_OWNER" none)" != none ] || continue
        _hfc_dir=$CPU_ROOT/$_hfc_id
        [ "$(rd "$_hfc_dir/scaling_driver")" = exynos_cpufreq ] || continue
        _hfc_cores=$(rd "$_hfc_dir/related_cpus")
        [ "$_hfc_cores" = "$(managed_get "CPU_${_hfc_id}_CORES" '')" ] || continue
        case "$_hfc_id:$_hfc_cores" in "policy0:0 1 2 3"|"policy4:4 5 6"|"policy7:7") ;; *) continue ;; esac
        _hfc_max=$(managed_get "CPU_${_hfc_id}_MAX" keep)
        _hfc_was=$(rd "$_hfc_dir/scaling_max_freq")
        hardware_uint "$_hfc_max" && hardware_uint "$_hfc_was" && [ "$_hfc_was" -gt 0 ] || continue
        case " $(rd "$_hfc_dir/scaling_available_frequencies") " in *" $_hfc_max "*) ;; *) continue ;; esac
        _hfc_gov=$(rd "$_hfc_dir/scaling_governor")
        [ "$_hfc_gov" = "$(managed_get "CPU_${_hfc_id}_GOVERNOR" '')" ] || continue
        _hfc_action=unchanged
        if [ "$_hfc_was" != "$_hfc_max" ]; then
            [ "$(tb_framework_birth)" = "$_hfc_birth" ] || return 1
            _hfc_tx="resume-$_hfc_boot-$_hfc_birth-$_hfc_id"
            _hfc_action=requested
            managed_request "$_hfc_tx" "$(managed_get REVISION 0)" boot at-boot "$_hfc_boot" \
                policy "$_hfc_id" "$_hfc_gov" "$_hfc_max" "$_hfc_gov" "$_hfc_was" >/dev/null ||
                _hfc_action=failed
        fi
        _hfc_now=$(rd "$_hfc_dir/scaling_max_freq")
        _hfc_trace=/sys/devices/platform/freq-qos-tracer/domain${_hfc_id#policy}/max_limit
        _hfc_votes=''
        if [ -r "$_hfc_trace" ]; then
            _hfc_votes=$(awk -v cap="$_hfc_now" '$2==cap && /Active/ {printf "%s ",$3}' "$_hfc_trace")
        fi
        log_msg "framework $_hfc_id saved=$_hfc_max before=$_hfc_was action=$_hfc_action effective=$_hfc_now holders=$_hfc_votes"
    done
}

hardware_boot() {
    for _hb_p in "$CPU_ROOT"/policy*; do
        [ -d "$_hb_p" ] || continue
        _hb_id=${_hb_p##*/}
        [ "$(managed_get "BOOT_$_hb_id" 0)" = 1 ] || continue
        if [ "$(managed_get "CPU_${_hb_id}_CORES" '')" != "$(rd "$_hb_p/related_cpus")" ]; then
            log_msg "Boot policy $_hb_id not applied: CPU topology changed."
            continue
        fi
        if [ "$(managed_get "CPU_${_hb_id}_DEFAULTS" 0)" = 1 ]; then
            managed_request "boot-$(boot_id)-$_hb_id" "$(managed_get REVISION 0)" boot default-policy "$_hb_id" \
                "$(rd "$_hb_p/scaling_governor")" "$(rd "$(hardware_cpu_read_path "$_hb_id")")" || :
            continue
        fi
        _hb_gov=$(managed_get "CPU_${_hb_id}_GOVERNOR" '')
        _hb_max=$(managed_get "CPU_${_hb_id}_MAX" '')
        if ! hardware_governor_allowed "$_hb_id" "$_hb_gov"; then
            log_msg "Boot policy $_hb_id blocked unsafe governor $_hb_gov on cpufreq_limit+sched_walt kernel; preserving live governor."
            continue
        fi
        managed_request "boot-$(boot_id)-$_hb_id" "$(managed_get REVISION 0)" boot policy "$_hb_id" \
            "$_hb_gov" "$_hb_max" \
            "$(rd "$_hb_p/scaling_governor")" "$(rd "$(hardware_cpu_read_path "$_hb_id")")" || :
    done
    if [ "$(managed_get BOOT_GPU 0)" = 1 ] && hardware_boot_validate boot-gpu 1; then
        if [ "$(managed_get GPU_DEFAULTS 0)" = 1 ]; then
            managed_request "boot-$(boot_id)-gpu" "$(managed_get REVISION 0)" boot default-gpu "$GPU_KIND" \
                "$(rd "$GPU_PATH/governor")" "$(rd "$GPU_PATH/min_freq")" "$(rd "$GPU_PATH/max_freq")" || :
            return
        fi
        managed_request "boot-$(boot_id)-gpu" "$(managed_get REVISION 0)" boot gpu-policy "$GPU_KIND" \
            "$(managed_get GPU_GOVERNOR '')" "$(managed_get GPU_MIN '')" "$(managed_get GPU_MAX '')" \
            "$(rd "$GPU_PATH/governor")" "$(rd "$GPU_PATH/min_freq")" "$(rd "$GPU_PATH/max_freq")" || :
    fi
}
hardware_state() {
    _hs_any_cflm=false
    for _hs_p in "$CPU_ROOT"/policy*; do
        [ -d "$_hs_p" ] || continue
        _hs_id=${_hs_p##*/}
        hardware_policy_id "$_hs_id" || continue
        if hardware_cflm_walt_policy "$_hs_id"; then _hs_any_cflm=true; break; fi
    done
    managed_scalar ",\"hardware\":{\"schema\":1,\"selected_policy_restore\":1,\"cflm_walt_guard\":${_hs_any_cflm},\"policies\":["
    _hs_sep=''
    for _hs_p in "$CPU_ROOT"/policy*; do
        [ -d "$_hs_p" ] || continue
        _hs_id=${_hs_p##*/}
        hardware_policy_id "$_hs_id" || continue
        managed_read "BOOT_$_hs_id" 0
        _hs_boot=$MANAGED_VALUE
        managed_read "CPU_${_hs_id}_GOVERNOR" ''
        _hs_gov=$MANAGED_VALUE
        managed_read "CPU_${_hs_id}_MAX" ''
        _hs_max=$MANAGED_VALUE
        managed_read "CPU_${_hs_id}_CORES" ''
        _hs_cores=$MANAGED_VALUE
        _hs_saved=false
        [ -z "$_hs_gov" ] || _hs_saved=true
        _hs_cflm=false
        ! hardware_cflm_walt_policy "$_hs_id" || _hs_cflm=true
        managed_scalar "${_hs_sep}{\"id\":\"${_hs_id}\",\"boot\":${_hs_boot},\"saved\":${_hs_saved},\"cflm_walt_guard\":${_hs_cflm}"
        _hs_readback=effective-only
        [ ! -r "$_hs_p/scaling_requested_max_freq" ] || _hs_readback=requested
        managed_scalar ",\"max_readback_kind\":\"${_hs_readback}\",\"desired\":"
        if hardware_token "$_hs_gov" && hardware_frequency "$_hs_max"; then
            case "$_hs_cores" in *[!0-9\ ]*) managed_scalar "null" ;;
                *) managed_scalar "{\"governor\":\"${_hs_gov}\",\"max\":\"${_hs_max}\",\"cores\":\"${_hs_cores}\"}" ;;
            esac
        else managed_scalar "null"; fi
        managed_scalar ",\"defaults\":"
        if hardware_default_policy_values "$_hs_id"; then
            managed_scalar "{\"governor\":\"${DEFAULT_GOV}\",\"max\":\"${DEFAULT_MAX}\",\"mode\":\"${DEFAULT_MODE}\"}"
        else managed_scalar "null"; fi
        managed_read "CPU_${_hs_id}_DEFAULTS" 0
        _hs_using_defaults=false
        [ "$MANAGED_VALUE" != 1 ] || _hs_using_defaults=true
        managed_scalar ",\"using_defaults\":${_hs_using_defaults}"
        managed_scalar ",\"restore\":"
        if hardware_policy_restore_values "$_hs_id"; then
            managed_scalar "{\"governor\":\"${RESTORE_GOV}\",\"max\":\"${RESTORE_MAX}\"}"
        else managed_scalar "null"; fi
        managed_scalar "}"
        _hs_sep=,
    done
    managed_read BOOT_GPU 0
    _hs_boot=$MANAGED_VALUE
    managed_read GPU_GOVERNOR ''
    _hs_gov=$MANAGED_VALUE
    _hs_saved=false
    [ -z "$_hs_gov" ] || _hs_saved=true
    managed_scalar "],\"boot_gpu\":${_hs_boot},\"gpu_saved\":${_hs_saved},\"gpu_desired\":"
    managed_read GPU_KIND ''
    _hs_kind=$MANAGED_VALUE
    managed_read GPU_HZ ''
    _hs_hz=$MANAGED_VALUE
    managed_read GPU_MIN ''
    _hs_min=$MANAGED_VALUE
    managed_read GPU_MAX ''
    _hs_max=$MANAGED_VALUE
    if hardware_token "$_hs_gov" && hardware_frequency "$_hs_min" && hardware_frequency "$_hs_max" &&
        { [ "$_hs_kind:$_hs_hz" = kgsl:1 ] || [ "$_hs_kind:$_hs_hz" = sgpu:1000 ]; }; then
        managed_scalar "{\"kind\":\"${_hs_kind}\",\"hz_multiplier\":${_hs_hz},\"governor\":\"${_hs_gov}\",\"min\":\"${_hs_min}\",\"max\":\"${_hs_max}\"}"
    else managed_scalar "null"; fi
    managed_scalar ",\"gpu_defaults\":"
    if hardware_default_gpu_values; then managed_scalar "{\"governor\":\"${DEFAULT_GOV}\"}"; else managed_scalar "null"; fi
    managed_read GPU_DEFAULTS 0
    _hs_using_defaults=false
    [ "$MANAGED_VALUE" != 1 ] || _hs_using_defaults=true
    managed_scalar ",\"gpu_using_defaults\":${_hs_using_defaults}"
    managed_read GPU_PATH ''
    _hs_path=$MANAGED_VALUE
    _hs_matches=false
    if hardware_gpu && [ "$GPU_PATH" = "$_hs_path" ] && [ "$GPU_KIND:$GPU_HZ" = "$_hs_kind:$_hs_hz" ]; then
        _hs_matches=true
    fi
    managed_scalar ",\"gpu_desired_matches_hardware\":${_hs_matches},\"gpu_restore\":"
    if hardware_gpu_restore_values; then managed_scalar "{\"governor\":\"${RESTORE_GOV}\"}"; else managed_scalar "null"; fi
    managed_scalar "}"
}
