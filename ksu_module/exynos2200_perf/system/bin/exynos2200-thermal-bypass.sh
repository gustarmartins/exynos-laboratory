#!/system/bin/sh
# Low-level thermal bypass and its watchdog. Built for Exynos 2200; other Samsung chips get the
# layers their kernel exposes. Battery, AC and modem zones are never disabled.

TB_STATE="$STATE_DIR/thermal-bypass.state"
TB_ORIG="$STATE_DIR/thermal-bypass.orig"
TB_TRIP="$STATE_DIR/thermal-bypass.trip"
TB_LRP="$STATE_DIR/thermal-bypass.lrp"
TB_LOCK="$STATE_DIR/.thermal-bypass.lock"
TB_WARNING="$STATE_DIR/thermal-bypass.warning"
TB_PAUSE="$STATE_DIR/thermal-bypass.pause"

THERMAL_ZONE_ROOT=${THERMAL_ZONE_ROOT:-/sys/class/thermal}
POWER_SUPPLY_ROOT=${POWER_SUPPLY_ROOT:-/sys/class/power_supply}
if [ -z "${UFCC_ROOT:-}" ]; then
    # Samsung has one shared CPU limit node per platform. HyPer writes the same file.
    UFCC_ROOT=/sys/devices/platform/exynos-ufcc/ufc
    for _tbu_dir in "$UFCC_ROOT" /sys/devices/system/cpu/cpufreq_limit; do
        [ -e "$_tbu_dir/cpufreq_max_limit" ] && { UFCC_ROOT=$_tbu_dir; break; }
    done
fi
SGPU_ROOT=${SGPU_ROOT:-/sys/kernel/gpu}
SEC_PM_ROOT=${SEC_PM_ROOT:-/sys/devices/virtual/sec/sec_pm_cpufreq}
KGSL_ROOT=${KGSL_ROOT:-/sys/class/kgsl/kgsl-3d0}

tb_json_escape() {
    printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g' | tr '\n\r' '  '
}

tb_kv_get() {
    _tkg_file=$1
    _tkg_key=$2
    _tkg_def=${3:-}
    _tkg_val=''
    if [ -r "$_tkg_file" ]; then
        while IFS='=' read -r _tkg_k _tkg_v || [ -n "$_tkg_k$_tkg_v" ]; do
            [ "$_tkg_k" = "$_tkg_key" ] && _tkg_val=$_tkg_v
        done < "$_tkg_file"
    fi
    [ -n "$_tkg_val" ] || _tkg_val=$_tkg_def
    printf '%s' "$_tkg_val"
}

tb_lock_acquire() {
    ensure_dir || return 1
    # The open file description owns this lock. Never unlink its inode.
    exec 8>>"$TB_LOCK.flock" || return 1
    _tla_i=0
    while [ "$_tla_i" -lt "${1:-50}" ]; do
        # mksh closes high descriptors across exec, so pass it to toybox as stdin.
        if flock -n 0 <&8; then
            # Older controllers use a PID directory. Leave it to its owner.
            if [ ! -d "$TB_LOCK" ]; then return 0; fi
            _tla_pid=$(rd "$TB_LOCK/pid")
            case "$_tla_pid" in
                ''|0|*[!0-9]*) ;;
                *) if [ ! -d "/proc/$_tla_pid" ]; then return 0; fi ;;
            esac
            flock -u 0 <&8 || return 1
        fi
        _tla_i=$((_tla_i + 1))
        [ "$_tla_i" -ge "${1:-50}" ] || sleep 0.1
    done
    exec 8>&-
    echo "Thermal controller busy" >&2
    return 1
}

tb_lock_release() {
    exec 8>&-
}

tb_zone_protected() {
    case "$1" in
        battery|BATTERY|ac|AC|CP|cp|modem*|MODEM*|chg*|CHG*|charger*|usb*|USB*|pmic*|PMIC*|quiet_therm*|xo_therm*|skin*)
            return 0 ;;
        # On Qualcomm these share cooling devices with the CPU and GPU. Never part of the bypass.
        *bcl*|*ibat*|socd|pm[0-9]*|pmr[0-9]*|xo-therm*|ddr*|mdmss*|sdr*|epm*|aoss*|pa|pa[0-9]*|mmw*|sub[0-9]*)
            return 0 ;;
    esac
    return 1
}

# Avoids a subshell per sysfs field.
tb_read_node() {
    TB_VALUE=''
    [ -r "$1" ] && { IFS= read -r TB_VALUE < "$1" 2>/dev/null || [ -n "$TB_VALUE" ]; }
}

tb_zone_layer() {
    TB_LAYER=''
    _tzl_dir=$1
    _tzl_type=$2
    tb_zone_protected "$_tzl_type" && return 1
    case "$_tzl_type" in
        BIG*|MID*|LITTLE*|cpu*|cpuss*)
            TB_LAYER=cpu_tmu
            return 0 ;;
        G3D*|gpu*|gpuss*|kgsl*)
            TB_LAYER=gpu_tmu
            return 0 ;;
        ISP*|NPU*|nspss*)
            TB_LAYER=aux_tmu
            return 0 ;;
    esac
    for _tzl_cd in "$_tzl_dir"/cdev*/type; do
        [ -r "$_tzl_cd" ] || continue
        tb_read_node "$_tzl_cd" || continue
        _tzl_ct=$TB_VALUE
        case "$_tzl_ct" in
            thermal-cpufreq*|cpufreq-cpu*)
                TB_LAYER=cpu_tmu
                return 0 ;;
            thermal-gpufreq*|gpu-cooling*)
                TB_LAYER=gpu_tmu
                return 0 ;;
            thermal-isp*)
                TB_LAYER=aux_tmu
                return 0 ;;
        esac
    done
    return 1
}

tb_write_node() {
    _twn_path=$1
    _twn_val=$2
    [ -w "$_twn_path" ] || return 1
    printf '%s\n' "$_twn_val" > "$_twn_path" 2>/dev/null
}

# thermal-dev-0 is left out: its stock NPU baseline is cur_state=1.
tb_cdev_clearable() {
    case "$1" in
        thermal-cpufreq*|cpufreq-cpu*|thermal-gpufreq*|gpu-cooling*|thermal-isp*) return 0 ;;
        thermal-pause-*|cpu-hotplug*|devfreq-*kgsl*|cdsp) return 0 ;;
    esac
    return 1
}

# True while a protected zone sharing this device is at its trip point. That vote must stay.
tb_cdev_protected_vote() {
    for _tcp_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
        tb_read_node "$_tcp_z/type" && tb_zone_protected "$TB_VALUE" || continue
        for _tcp_cd in "$_tcp_z"/cdev*/type; do
            tb_read_node "$_tcp_cd" && [ "$TB_VALUE" = "$1" ] || continue
            tb_read_node "$_tcp_z/mode" && [ "$TB_VALUE" = enabled ] || break
            tb_read_node "${_tcp_cd%/type}_trip_point" || continue
            tb_read_node "$_tcp_z/trip_point_${TB_VALUE}_temp" || continue
            _tcp_trip=$TB_VALUE
            tb_read_node "$_tcp_z/temp" || continue
            case "$_tcp_trip:$TB_VALUE" in *[!0-9:]*|:*|*:) continue ;; esac
            [ "$TB_VALUE" -ge "$_tcp_trip" ] && return 0
        done
    done
    return 1
}

tb_clear_cdev_for_zone() {
    _tcz_dir=$1
    for _tcz_cd in "$_tcz_dir"/cdev*; do
        [ -r "$_tcz_cd/type" ] && [ -w "$_tcz_cd/cur_state" ] || continue
        tb_read_node "$_tcz_cd/type" || :
        _tcz_ct=$TB_VALUE
        tb_cdev_clearable "$_tcz_ct" || continue
        tb_read_node "$_tcz_cd/cur_state" || :
        _tcz_cur=$TB_VALUE
        case "$_tcz_cur" in
            ''|0) ;;
            *)
                tb_cdev_protected_vote "$_tcz_ct" && continue
                tb_write_node "$_tcz_cd/cur_state" 0 || return 1
                if [ "$(rd "$_tcz_cd/cur_state")" != 0 ]; then
                    # A thermal kworker in flight can still vote as the zone turns off. Wait briefly and retry once.
                    sleep 0.05
                    tb_write_node "$_tcz_cd/cur_state" 0 && [ "$(rd "$_tcz_cd/cur_state")" = 0 ] || return 1
                fi
                ;;
        esac
    done
}

tb_sgpu_max_clock() {
    _tsm_max=0
    if [ -r "$SGPU_ROOT/gpu_freq_table" ]; then
        for _tsm_f in $(cat "$SGPU_ROOT/gpu_freq_table" 2>/dev/null); do
            case "$_tsm_f" in ''|*[!0-9]*) continue ;; esac
            [ "$_tsm_f" -gt "$_tsm_max" ] && _tsm_max=$_tsm_f
        done
    elif [ -r "$SGPU_ROOT/available_frequencies" ]; then
        for _tsm_f in $(cat "$SGPU_ROOT/available_frequencies" 2>/dev/null); do
            case "$_tsm_f" in ''|*[!0-9]*) continue ;; esac
            [ "$_tsm_f" -gt "$_tsm_max" ] && _tsm_max=$_tsm_f
        done
    fi
    if [ "$_tsm_max" -le 0 ]; then
        _tsm_max=1306000
    fi
    printf '%s' "$_tsm_max"
}

tb_restore_layer_deterministic() {
    _trd_layer=$1
    _trd_ok=0
    _trd_found=' '
    for _trd_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
        [ -r "$_trd_z/type" ] || continue
        tb_read_node "$_trd_z/type" || :
        _trd_type=$TB_VALUE
        tb_zone_layer "$_trd_z" "$_trd_type" || continue
        [ "$TB_LAYER" = "$_trd_layer" ] || continue
        _trd_found="$_trd_found$_trd_type "
        if ! tb_read_node "$_trd_z/mode" || [ "$TB_VALUE" != enabled ]; then
            tb_write_node "$_trd_z/mode" enabled && [ "$(rd "$_trd_z/mode")" = enabled ] || {
                echo "Could not restore $_trd_type mode" >&2
                _trd_ok=1
            }
        fi
    done
    if [ "$(tb_kv_get "$TB_STATE" BOOT '')" = "$(boot_id)" ]; then
        for _trd_saved in $(tb_kv_get "$TB_STATE" "ZONES_$_trd_layer" ''); do
            case "$_trd_found" in
                *" $_trd_saved "*) ;;
                *) echo "Missing thermal zone $_trd_saved" >&2; _trd_ok=1 ;;
            esac
        done
    fi
    return "$_trd_ok"
}

# Only whitelisted nodes from a same-boot journal. If the value changed since, leave it.
tb_direct_limits() {
    _tdl_enable=$1
    _tdl_boot=$(boot_id)
    [ -n "$_tdl_boot" ] || return 1
    _tdl_header=$(head -n 1 "$TB_ORIG" 2>/dev/null)
    if [ "$_tdl_header" != "BOOT|$_tdl_boot" ]; then
        [ "$_tdl_enable" = 1 ] || return 0
        printf 'BOOT|%s\n' "$_tdl_boot" > "$TB_ORIG" || return 1
    fi
    _tdl_ok=0
    # Adreno has no SIOP node; HyPer's own GPU limit is the only direct cap.
    _tdl_hyper_gpu=/none
    [ ! -e "$SGPU_ROOT/gpu_siop_max_clock" ] && [ -d "$KGSL_ROOT" ] &&
        [ -r "$SGPU_ROOT/gpu_freq_table" ] && _tdl_hyper_gpu="$SGPU_ROOT/gpu_max_clock"
    for _tdl_pair in "$UFCC_ROOT/cpufreq_max_limit:-1" "$UFCC_ROOT/little_max_limit:-1" \
        "$_tdl_hyper_gpu:$(tb_sgpu_max_clock)" \
        "$SGPU_ROOT/gpu_siop_max_clock:$(tb_sgpu_max_clock)" "$SEC_PM_ROOT/gpu_freq_max_pm_qos:2147483647"; do
        _tdl_path=${_tdl_pair%:*}
        _tdl_release=${_tdl_pair##*:}
        _tdl_orig=$(awk -F '|' -v p="$_tdl_path" '$1=="NODE" && $2=="direct_limits" && $3==p {print $4;exit}' "$TB_ORIG")
        [ -e "$_tdl_path" ] || { [ -z "$_tdl_orig" ] || _tdl_ok=1; continue; }
        _tdl_now=$(rd "$_tdl_path")
        case "$_tdl_now" in -1) ;; ''|*[!0-9]*) _tdl_ok=1; continue ;; esac
        case "$_tdl_path" in
            "$UFCC_ROOT/"*|"$_tdl_hyper_gpu")
                # show() returns the minimum of all votes, store() changes only USERSPACE. Replaying an old
                # aggregate would create a cap nobody owns.
                if [ "$_tdl_enable" = 1 ] && [ -z "$_tdl_orig" ]; then
                    printf 'NODE|direct_limits|%s|-1\n' "$_tdl_path" >> "$TB_ORIG" || return 1
                    tb_write_node "$_tdl_path" "$_tdl_release" || _tdl_ok=1
                fi
                continue ;;
        esac
        if [ "$_tdl_enable" = 1 ]; then
            if [ -z "$_tdl_orig" ]; then
                printf 'NODE|direct_limits|%s|%s\n' "$_tdl_path" "$_tdl_now" >> "$TB_ORIG" || return 1
            elif [ "$_tdl_now" != "$_tdl_release" ]; then
                continue
            fi
            _tdl_target=$_tdl_release
        else
            [ -n "$_tdl_orig" ] && [ "$_tdl_now" = "$_tdl_release" ] || continue
            case "$_tdl_orig" in -1) ;; *[!0-9]*) _tdl_ok=1; continue ;; esac
            _tdl_target=$_tdl_orig
        fi
        if [ "$_tdl_now" != "$_tdl_target" ]; then
            tb_write_node "$_tdl_path" "$_tdl_target" && [ "$(rd "$_tdl_path")" = "$_tdl_target" ] || {
                echo "Could not verify $_tdl_path" >&2
                _tdl_ok=1
            }
        fi
    done
    if [ "$_tdl_enable" = 0 ] && [ "$_tdl_ok" = 0 ]; then rm -f "$TB_ORIG" || return 1; fi
    return "$_tdl_ok"
}

tb_restore_all_deterministic() {
    _trad_ok=0
    for _trad_layer in cpu_tmu gpu_tmu aux_tmu; do
        tb_restore_layer_deterministic "$_trad_layer" || _trad_ok=1
    done
    tb_direct_limits 0 || _trad_ok=1
    return "$_trad_ok"
}

tb_read_lrp_test() {
    set -- $(rd "$POWER_SUPPLY_ROOT/battery/batt_temp_test")
    [ "$#" = 7 ] || return 1
    case "$7" in ''|*[!0-9]*) return 1 ;; esac
    printf '%s' "$7"
}

tb_charging_guard_restore() {
    [ -f "$TB_LRP" ] || return 0
    IFS='|' read -r _tcg_boot _tcg_prior < "$TB_LRP" || return 1
    if [ "$_tcg_boot" = "$(boot_id)" ]; then
        _tcg_cur=$(tb_read_lrp_test) || return 1
        case "$_tcg_prior" in ''|*[!0-9]*) return 1 ;; esac
        if [ "$_tcg_cur" = 350 ]; then
            tb_write_node "$POWER_SUPPLY_ROOT/battery/batt_temp_test" 'r 0' &&
                [ "$(tb_read_lrp_test)" = 0 ] || return 1
            # Samsung's test store also zeroes LRP. Until SDHMS refreshes, return the last measured LRP, at
            # least the battery temperature.
            _tcg_bat=$(tb_read_tenths_node "$POWER_SUPPLY_ROOT/battery/temp")
            [ "$_tcg_bat" -gt "$_tcg_prior" ] && _tcg_prior=$_tcg_bat
        fi
        if [ "$_tcg_cur" = 350 ] || [ "$_tcg_cur" = 0 ]; then
            if [ "$(rd "$POWER_SUPPLY_ROOT/battery/lrp")" = 0 ]; then
                tb_write_node "$POWER_SUPPLY_ROOT/battery/lrp" "$_tcg_prior" || return 1
            fi
        fi
    fi
    rm -f "$TB_LRP"
}

tb_charging_guard_apply() {
    _tcga_test=$(tb_read_lrp_test) || return 1
    [ "$_tcga_test" = 0 ] || return 0
    _tcga_prior=$(tb_read_tenths_node "$POWER_SUPPLY_ROOT/battery/lrp")
    [ "$_tcga_prior" -gt 0 ] && [ "$_tcga_prior" -le 900 ] || return 1
    printf '%s|%s\n' "$(boot_id)" "$_tcga_prior" > "$TB_LRP.tmp.$$" &&
        mv -f "$TB_LRP.tmp.$$" "$TB_LRP" &&
        tb_write_node "$POWER_SUPPLY_ROOT/battery/batt_temp_test" 'r 350' &&
        [ "$(tb_read_lrp_test)" = 350 ]
}

tb_wired_charger_online() {
    _two_wless=0
    if [ -r "$POWER_SUPPLY_ROOT/wireless/online" ]; then
        [ "$(rd "$POWER_SUPPLY_ROOT/wireless/online")" = 1 ] && _two_wless=1
    fi
    [ "$_two_wless" = 1 ] && return 1
    for _two_ps in ac usb pd; do
        if [ -r "$POWER_SUPPLY_ROOT/$_two_ps/online" ]; then
            [ "$(rd "$POWER_SUPPLY_ROOT/$_two_ps/online")" = 1 ] && return 0
        fi
    done
    return 1
}

tb_read_tenths_node() {
    _trn_path=$1
    [ -r "$_trn_path" ] || { printf '%s' '-1'; return 0; }
    _trn_v=$(rd "$_trn_path")
    case "$_trn_v" in
        ''|*[!0-9]*) printf '%s' '-1' ;;
        *) printf '%s' "$_trn_v" ;;
    esac
}

# Read the thermal HAL directly. The framework cache and shell overrides are not reliable enough here.
tb_parse_skin_status() {
    awk '
        /^[[:space:]]*IsStatusOverride: false[[:space:]]*$/ { native=1 }
        /^[[:space:]]*HAL Ready: true[[:space:]]*$/ { ready=1 }
        /^[[:space:]]*Current temperatures from HAL:/ { sensors=1; next }
        /^[[:space:]]*Current cooling devices/ { sensors=0; next }
        sensors && /Temperature\{/ && /mType=3,/ && /mStatus=[0-6]\}/ {
            value=$0; sub(/^.*mValue=/,"",value); sub(/,.*/,"",value)
            if (value !~ /^[-+]?[0-9]+(\.[0-9]+)?$/ || value+0 < -20 || value+0 > 110) next
            status=$0; sub(/^.*mStatus=/,"",status); sub(/\}.*/,"",status)
            if (!seen || status+0 > max) max=status+0
            seen=1
        }
        END { if (native && ready && seen) print max; else print -1 }
    '
}

tb_read_skin_status() {
    timeout 2 dumpsys thermalservice 2>/dev/null | tb_parse_skin_status
}

# Android's skin temperature is modelled. At CRITICAL also require a warm thermistor; EMERGENCY
# counts directly.
tb_skin_trip_required() {
    [ "$1" -ge 5 ] && return 0
    [ "$1" -ge 4 ] || return 1
    [ "$2" -ge 42000 ] && return 0
    tb_wired_charger_online || return 1
    for _tst_spec in chg_temp:540 dchg_temp:560 usb_temp:450; do
        _tst_value=$(tb_read_tenths_node "$POWER_SUPPLY_ROOT/battery/${_tst_spec%:*}")
        [ "$_tst_value" -ge "${_tst_spec#*:}" ] && [ "$_tst_value" -le 1500 ] && return 0
    done
    return 1
}

tb_watchdog_alive() {
    _twa_pid=$1
    _twa_birth=$2
    case "$_twa_pid" in ''|0|*[!0-9]*) return 1 ;; esac
    kill -0 "$_twa_pid" 2>/dev/null || return 1
    case "$_twa_birth" in
        ''|0|*[!0-9]*) return 1 ;;
        *)
            _twa_cur=$(priority_birth "$_twa_pid" 2>/dev/null || true)
            [ -n "$_twa_cur" ] && [ "$_twa_cur" = "$_twa_birth" ]
            return $?
            ;;
    esac
}

tb_stop_watchdog() {
    _tsw_boot=$1
    [ -r "$TB_STATE" ] || return 0
    _tsw_sb=$(tb_kv_get "$TB_STATE" BOOT '')
    [ "$_tsw_sb" = "$_tsw_boot" ] || return 0
    _tsw_pid=$(tb_kv_get "$TB_STATE" WATCHDOG_PID 0)
    _tsw_birth=$(tb_kv_get "$TB_STATE" WATCHDOG_BIRTH 0)
    if tb_watchdog_alive "$_tsw_pid" "$_tsw_birth"; then
        kill -TERM "$_tsw_pid" 2>/dev/null || :
        _tsw_i=0
        while [ "$_tsw_i" -lt 15 ]; do
            tb_watchdog_alive "$_tsw_pid" "$_tsw_birth" || break
            sleep 0.1
            _tsw_i=$((_tsw_i + 1))
        done
        if tb_watchdog_alive "$_tsw_pid" "$_tsw_birth"; then
            kill -KILL "$_tsw_pid" 2>/dev/null || :
        fi
    fi
}

tb_read_battery_mc() {
    _tbm_v=$(battery_temp)
    case "$_tbm_v" in
        ''|0|*[!0-9]*)
            _tbm_v=0
            for _tbm_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
                [ -r "$_tbm_z/type" ] && [ -r "$_tbm_z/temp" ] || continue
                tb_read_node "$_tbm_z/type" || :
                _tbm_t=$TB_VALUE
                case "$_tbm_t" in battery|BATTERY) ;; *) continue ;; esac
                tb_read_node "$_tbm_z/temp" || :
                _tbm_r=$TB_VALUE
                case "$_tbm_r" in ''|*[!0-9]*) continue ;; esac
                if [ "$_tbm_r" -ge 10000 ]; then _tbm_v=$_tbm_r
                elif [ "$_tbm_r" -ge 100 ]; then _tbm_v=$((_tbm_r * 100))
                else _tbm_v=$((_tbm_r * 1000))
                fi
                break
            done
            ;;
    esac
    printf '%s' "$_tbm_v"
}

# Zone names are fixed per boot. Snapdragon has about 95, so keep only the sensors sampled every 2 s.
tb_cache_soc_zones() {
    TB_SOC_ZONES=''
    for _tcs_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
        tb_read_node "$_tcs_z/type" || continue
        case "$TB_VALUE" in BIG*|MID*|LITTLE*|G3D*|cpu*|gpu*) TB_SOC_ZONES="$TB_SOC_ZONES $_tcs_z" ;; esac
    done
}

tb_read_soc_max_mc() {
    _tsr_max=0
    for _tsr_z in ${TB_SOC_ZONES:-"$THERMAL_ZONE_ROOT"/thermal_zone*}; do
        [ -r "$_tsr_z/type" ] && [ -r "$_tsr_z/temp" ] || continue
        tb_read_node "$_tsr_z/type" || :
        _tsr_t=$TB_VALUE
        case "$_tsr_t" in
            BIG*|MID*|LITTLE*|G3D*|cpu*|gpu*) ;;
            *) continue ;;
        esac
        tb_read_node "$_tsr_z/temp" || :
        _tsr_r=$TB_VALUE
        case "$_tsr_r" in ''|*[!0-9]*) continue ;; esac
        if [ "$_tsr_r" -lt 1000 ]; then
            _tsr_r=$((_tsr_r * 1000))
        fi
        [ "$_tsr_r" -gt "$_tsr_max" ] && _tsr_max=$_tsr_r
    done
    printf '%s' "$_tsr_max"
}

tb_set_tmu_layer_mode() {
    _tlm_layer=$1
    _tlm_enable=$2
    _tlm_seen=0
    if [ "$_tlm_enable" = 1 ]; then
        for _tlm_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
            [ -r "$_tlm_z/type" ] || continue
            tb_read_node "$_tlm_z/type" || :
            _tlm_type=$TB_VALUE
            tb_zone_layer "$_tlm_z" "$_tlm_type" || continue
            [ "$TB_LAYER" = "$_tlm_layer" ] || continue
            _tlm_seen=1
            tb_read_node "$_tlm_z/mode" || :
            _tlm_cur=$TB_VALUE
            if [ "$_tlm_cur" != "disabled" ]; then
                tb_write_node "$_tlm_z/mode" disabled && [ "$(rd "$_tlm_z/mode")" = disabled ] || return 1
            fi
        done
        [ "$_tlm_seen" = 1 ]
    else
        tb_restore_layer_deterministic "$_tlm_layer"
    fi
}

tb_clear_tmu_layer_cdevs() {
    _tlc_layer=$1
    for _tlc_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
        [ -r "$_tlc_z/type" ] || continue
        tb_read_node "$_tlc_z/type" || :
        _tlc_type=$TB_VALUE
        tb_zone_layer "$_tlc_z" "$_tlc_type" || continue
        [ "$TB_LAYER" = "$_tlc_layer" ] || continue
        # Clear frozen cooling votes only after all sibling zones are off.
        tb_clear_cdev_for_zone "$_tlc_z" || return 1
    done
}

tb_apply_tmu_layer() {
    _tat_layer=$1
    _tat_enable=$2
    tb_set_tmu_layer_mode "$_tat_layer" "$_tat_enable" || return 1
    if [ "$_tat_enable" = 1 ]; then
        tb_clear_tmu_layer_cdevs "$_tat_layer" || return 1
    fi
}

# system_server can restart without a Linux reboot. Its start time identifies it; the PID does not.
tb_framework_birth() {
    _tfb_pid=$(pidof system_server 2>/dev/null) || return 1
    case "$_tfb_pid" in ''|0|*[!0-9]*) return 1 ;; esac
    priority_birth "$_tfb_pid"
}

tb_write_state() {
    ensure_dir
    _tws_tmp="$TB_STATE.tmp.$$"
    {
        printf 'BOOT=%s\n' "$1"
        printf 'ENABLED=%s\n' "$2"
        printf 'CPU_TMU=%s\n' "$3"
        printf 'GPU_TMU=%s\n' "$4"
        printf 'AUX_TMU=%s\n' "$5"
        printf 'DIRECT_LIMITS=%s\n' "$6"
        printf 'WATCHDOG=%s\n' "$7"
        printf 'FRAMEWORK_BIRTH=%s\n' "$(tb_framework_birth || echo 0)"
        printf 'LIVE_LIMITS=1\n'
        printf 'BAT_LIMIT_C=%s\n' "$8"
        printf 'SOC_LIMIT_C=%s\n' "$9"
        for _tws_layer in cpu_tmu gpu_tmu aux_tmu; do
            case "$_tws_layer" in cpu_tmu) _tws_on=$3 ;; gpu_tmu) _tws_on=$4 ;; aux_tmu) _tws_on=$5 ;; esac
            [ "$_tws_on" = 1 ] || continue
            printf 'ZONES_%s=' "$_tws_layer"
            for _tws_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
                tb_read_node "$_tws_z/type" || :
                _tws_type=$TB_VALUE
                case "$_tws_type" in ''|*[!A-Za-z0-9_-]*) continue ;; esac
                tb_zone_layer "$_tws_z" "$_tws_type" && [ "$TB_LAYER" = "$_tws_layer" ] && printf '%s ' "$_tws_type"
            done
            printf '\n'
        done
        shift 9
        printf 'WATCHDOG_PID=%s\n' "${1:-0}"
        printf 'WATCHDOG_BIRTH=%s\n' "${2:-0}"
        printf 'CHARGING_GUARD=%s\n' "${3:-0}"
        printf 'EVENT_PACKAGE=%s\n' "${5:-}"
        printf 'CHARGE_BAT_MAX_C=%s\n' "${4:-43}"
    } > "$_tws_tmp" || return 1
    chmod 600 "$_tws_tmp" 2>/dev/null
    mv -f "$_tws_tmp" "$TB_STATE"
}

tb_write_trip() {
    _twt_boot=$1
    _twt_reason=$2
    _twt_bat=$3
    _twt_soc=$4
    ensure_dir
    _twt_tmp="$TB_TRIP.tmp.$$"
    {
        printf 'BOOT=%s\n' "$_twt_boot"
        printf 'REASON=%s\n' "$_twt_reason"
        printf 'BAT_MC=%s\n' "$_twt_bat"
        printf 'SOC_MC=%s\n' "$_twt_soc"
    } > "$_twt_tmp"
    chmod 600 "$_twt_tmp" 2>/dev/null
    mv -f "$_twt_tmp" "$TB_TRIP"
}

# Sets TB_HAS_cpu_tmu, _gpu_tmu, _aux_tmu, _direct and _charging for this kernel.
tb_probe_layers() {
    TB_HAS_cpu_tmu=false; TB_HAS_gpu_tmu=false; TB_HAS_aux_tmu=false
    TB_HAS_direct=false; TB_HAS_charging=false
    for _tpl_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
        [ -w "$_tpl_z/mode" ] && tb_read_node "$_tpl_z/type" || continue
        tb_zone_layer "$_tpl_z" "$TB_VALUE" || continue
        case "$TB_LAYER" in
            cpu_tmu) TB_HAS_cpu_tmu=true ;;
            gpu_tmu) TB_HAS_gpu_tmu=true ;;
            aux_tmu) TB_HAS_aux_tmu=true ;;
        esac
    done
    for _tpl_n in "$UFCC_ROOT/cpufreq_max_limit" "$SGPU_ROOT/gpu_siop_max_clock" "$SEC_PM_ROOT/gpu_freq_max_pm_qos"; do
        [ -w "$_tpl_n" ] && TB_HAS_direct=true
    done
    # The wired override is only measured on the Exynos charger driver.
    [ ! -d "$KGSL_ROOT" ] && [ -w "$POWER_SUPPLY_ROOT/battery/lrp" ] &&
        tb_read_lrp_test >/dev/null && TB_HAS_charging=true
    return 0
}

tb_disabled_zones_json() {
    _tdz_out=''
    for _tdz_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
        [ -r "$_tdz_z/type" ] && [ -r "$_tdz_z/mode" ] || continue
        tb_read_node "$_tdz_z/type" || :
        _tdz_type=$TB_VALUE
        tb_zone_layer "$_tdz_z" "$_tdz_type" || continue
        tb_read_node "$_tdz_z/mode" || :
        _tdz_mode=$TB_VALUE
        [ "$_tdz_mode" = "disabled" ] || continue
        [ -n "$_tdz_out" ] && _tdz_out="$_tdz_out,"
        case "$_tdz_type" in *[!A-Za-z0-9_-]*) _tdz_type=$(tb_json_escape "$_tdz_type") ;; esac
        _tdz_out="${_tdz_out}\"${_tdz_type}\""
    done
    printf '[%s]' "$_tdz_out"
}

tb_stuck_cdevs_json() {
    _tsc_out=''
    for _tsc_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
        [ -r "$_tsc_z/type" ] && [ -r "$_tsc_z/mode" ] || continue
        tb_read_node "$_tsc_z/type" || :
        _tsc_type=$TB_VALUE
        tb_zone_protected "$_tsc_type" && continue
        tb_read_node "$_tsc_z/mode" && [ "$TB_VALUE" = disabled ] || continue
        for _tsc_cd in "$_tsc_z"/cdev*; do
            [ -r "$_tsc_cd/type" ] && [ -r "$_tsc_cd/cur_state" ] || continue
            tb_read_node "$_tsc_cd/type" || :
            _tsc_ct=$TB_VALUE
            tb_cdev_clearable "$_tsc_ct" || continue
            tb_read_node "$_tsc_cd/cur_state" || :
            _tsc_val=$TB_VALUE
            case "$_tsc_val" in
                ''|0|*[!0-9]*) continue ;;
                *)
                    if [ "$_tsc_val" -gt 0 ] && ! tb_cdev_protected_vote "$_tsc_ct"; then
                        case "$_tsc_out" in *"\"$_tsc_ct:"*) continue ;; esac
                        [ -n "$_tsc_out" ] && _tsc_out="$_tsc_out,"
                        _tsc_out="${_tsc_out}\"$(tb_json_escape "${_tsc_ct}:${_tsc_val}")\""
                    fi
                    ;;
            esac
        done
    done
    printf '[%s]' "$_tsc_out"
}

# Notify the app on transitions only.
tb_signal_app() {
    case "${TB_EVENT_PACKAGE:-}" in com.mekki.exynos2200|com.mekki.exynos2200.debug) ;; *) return 0 ;; esac
    am broadcast --user 0 --receiver-include-background --async \
        -a com.mekki.exynos2200.THERMAL_CHANGED \
        -n "$TB_EVENT_PACKAGE/com.mekki.exynos2200.ThermalEventReceiver" >/dev/null 2>&1 || :
}

tb_session() {
    printf '%s:%s:%s' "$(tb_kv_get "$TB_STATE" BOOT '')" \
        "$(tb_kv_get "$TB_STATE" WATCHDOG_PID 0)" "$(tb_kv_get "$TB_STATE" WATCHDOG_BIRTH 0)"
}

# Read a single inode so a concurrent update cannot mix two configurations.
tb_load_state() {
    _tls_framework=0
    _tls_boot='' _tls_on=0 _tls_wd=0 _tls_pid=0 _tls_birth=0 _tls_live=0
    _tls_cpu=0 _tls_gpu=0 _tls_aux=0 _tls_direct=0 _tls_package='' _tls_cg=0
    _tls_bat='' _tls_soc='' _tls_charge=''
    [ -r "$TB_STATE" ] || return 1
    while IFS='=' read -r _tls_key _tls_value; do
        case "$_tls_key" in
            BOOT) _tls_boot=$_tls_value ;;
            ENABLED) _tls_on=$_tls_value ;;
            WATCHDOG) _tls_wd=$_tls_value ;;
            WATCHDOG_PID) _tls_pid=$_tls_value ;;
            WATCHDOG_BIRTH) _tls_birth=$_tls_value ;;
            FRAMEWORK_BIRTH) _tls_framework=$_tls_value ;;
            LIVE_LIMITS) _tls_live=$_tls_value ;;
            CPU_TMU) _tls_cpu=$_tls_value ;;
            GPU_TMU) _tls_gpu=$_tls_value ;;
            AUX_TMU) _tls_aux=$_tls_value ;;
            DIRECT_LIMITS) _tls_direct=$_tls_value ;;
            BAT_LIMIT_C) _tls_bat=$_tls_value ;;
            SOC_LIMIT_C) _tls_soc=$_tls_value ;;
            CHARGING_GUARD) _tls_cg=$_tls_value ;;
            CHARGE_BAT_MAX_C) _tls_charge=$_tls_value ;;
            EVENT_PACKAGE) _tls_package=$_tls_value ;;
        esac
    done < "$TB_STATE" || return 1
}

tb_watchdog_config() {
    tb_load_state || return 1
    [ "$_tls_boot:$_tls_pid:$_tls_birth" = "$_tbw_boot:$$:$_tbw_birth" ] &&
        [ "$_tls_on:$_tls_wd:$_tls_live:$_tls_cg" = "1:1:1:$_tbw_cg" ] || return 1
    case "$_tls_bat" in 0|[45][0-9]|60) ;; *) return 1 ;; esac
    case "$_tls_soc" in 0|8[5-9]|9[0-9]|10[0-9]|11[0-5]) ;; *) return 1 ;; esac
    case "$_tls_charge" in 4[2-5]) ;; *) return 1 ;; esac
    _tbw_bat_mc=$((_tls_bat * 1000))
    _tbw_soc_mc=$((_tls_soc * 1000))
    _tbw_cg_mc=$((_tls_charge * 1000))
}

# Changes only the thresholds of the running worker shown by the app. Keeps the warning history.
tb_limits_locked() {
    [ "$#" = 5 ] && tb_load_state && [ "$_tls_on:$_tls_wd:$_tls_live" = 1:1:1 ] &&
        [ "$_tls_boot" = "$(boot_id)" ] && [ "$1" = "$_tls_boot:$_tls_pid:$_tls_birth" ] &&
        [ "$2" = "$_tls_bat:$_tls_soc:$_tls_charge" ] &&
        tb_watchdog_alive "$_tls_pid" "$_tls_birth" || return 1
    case "$3" in 0|45|48|50) ;; *) return 1 ;; esac
    case "$4" in 0|95|100|105) ;; *) return 1 ;; esac
    case "$5" in 42|43|45) ;; *) return 1 ;; esac
    if [ "$2" != "$3:$4:$5" ]; then
        if [ "$5" != "$_tls_charge" ]; then
            [ "$_tls_cg" = 1 ] && tb_charging_guard_restore || return 1
        fi
        _tul_tmp=$(mktemp "$TB_STATE.limits.XXXXXXXX") || return 1
        if ! awk -F= -v b="$3" -v s="$4" -v c="$5" '
            $1=="BAT_LIMIT_C" {print "BAT_LIMIT_C=" b; nb++; next}
            $1=="SOC_LIMIT_C" {print "SOC_LIMIT_C=" s; ns++; next}
            $1=="CHARGE_BAT_MAX_C" {print "CHARGE_BAT_MAX_C=" c; nc++; next}
            {print}
            END {if(nb!=1 || ns!=1 || nc!=1) exit 1}
        ' "$TB_STATE" > "$_tul_tmp" || ! mv -f "$_tul_tmp" "$TB_STATE"; then
            rm -f "$_tul_tmp"
            return 1
        fi
    fi
    thermal_bypass_status
}

thermal_bypass_limits() {
    tb_lock_acquire || return 1
    _tul_rc=0
    tb_limits_locked "$@" || _tul_rc=$?
    tb_lock_release
    return "$_tul_rc"
}

tb_degrees() {
    printf '%d.%d' "$(($1 / 1000))" "$((($1 % 1000) / 100))"
}

# Keep each sensor's high-water mark for the session, so wobbling around a threshold, dismissing
# an alert or restarting the app cannot warn again.
tb_warn_if_hotter() {
    [ -n "$TB_EVENT_PACKAGE" ] || return 0
    _tw_text=''
    # Dangerous surface heat before a threshold gives one early warning.
    if [ "$_tbw_sequence" = 0 ] && [ "$_tbw_bat_mc" = 0 ] && [ "$_tbw_soc_mc" = 0 ] &&
       tb_skin_trip_required "$_tbw_skin" "$_tbw_bat"; then
        if [ "$_tbw_skin" -ge 5 ]; then _tw_text='Android reported emergency surface heat.'
        else _tw_text='Android reported critical surface heat.'; fi
        # Surface heat does not lower either sensor's threshold.
        if [ "$_tbw_bat" -gt 0 ] && [ "$_tbw_bat" -lt "$_tbw_next_bat" ]; then
            _tw_text="$_tw_text Battery measured $(tb_degrees "$_tbw_bat")°C."
        fi
    fi
    if [ "$_tbw_bat_mc" = 0 ] && [ "$_tbw_bat" -ge "$_tbw_next_bat" ]; then
        _tw_text="${_tw_text:+$_tw_text }Battery reached $(tb_degrees "$_tbw_bat")°C."
        _tbw_next_bat=$((_tbw_bat + 5000))
    fi
    if [ "$_tbw_soc_mc" = 0 ] && [ "$_tbw_soc" -ge "$_tbw_next_soc" ]; then
        _tw_text="${_tw_text:+$_tw_text }Chip reached $(tb_degrees "$_tbw_soc")°C."
        _tbw_next_soc=$((_tbw_soc + 5000))
    fi
    [ -n "$_tw_text" ] || return 0
    _tbw_sequence=$((_tbw_sequence + 1))
    _tw_token="$_tbw_boot:$$:$_tbw_birth:$_tbw_sequence"
    printf 'TOKEN=%s\nTEXT=%s\n' "$_tw_token" "$_tw_text" > "$TB_WARNING.tmp.$$" &&
        mv -f "$TB_WARNING.tmp.$$" "$TB_WARNING" && tb_signal_app
}

thermal_bypass_status() {
    _tbs_boot=$(boot_id)
    _tbs_active=false
    _tbs_cpu=false
    _tbs_gpu=false
    _tbs_aux=false
    _tbs_dir=false
    _tbs_wd=false
    _tbs_wd_alive=false
    _tbs_wd_pid=0
    _tbs_bat_c=48
    _tbs_soc_c=100
    _tbs_cg=false
    _tbs_cg_max_c=43
    _tbs_tripped=false
    _tbs_trip_reason=''

    _tbs_session=''
    if tb_load_state && [ "$_tls_boot" = "$_tbs_boot" ]; then
        [ "$_tls_on" = 1 ] && _tbs_active=true
        [ "$_tls_cpu" = 1 ] && _tbs_cpu=true
        [ "$_tls_gpu" = 1 ] && _tbs_gpu=true
        [ "$_tls_aux" = 1 ] && _tbs_aux=true
        [ "$_tls_direct" = 1 ] && _tbs_dir=true
        [ "$_tls_wd" = 1 ] && _tbs_wd=true
        _tbs_bat_c=${_tls_bat:-48}
        _tbs_soc_c=${_tls_soc:-100}
        _tbs_wd_pid=$_tls_pid
        _tbs_wd_birth=$_tls_birth
        [ "$_tls_cg" = 1 ] && _tbs_cg=true
        _tbs_cg_max_c=${_tls_charge:-43}
        if [ "$_tbs_wd" = true ] && tb_watchdog_alive "$_tbs_wd_pid" "$_tbs_wd_birth"; then
            _tbs_wd_alive=true
            if [ "$_tls_live" = 1 ] && [ "$_tls_on" = 1 ]; then
                _tbs_session="$_tbs_boot:$_tls_pid:$_tls_birth"
            fi
        fi
    fi

    if [ -r "$TB_TRIP" ] && [ "$(tb_kv_get "$TB_TRIP" BOOT '')" = "$_tbs_boot" ]; then
        _tbs_tripped=true
        _tbs_trip_reason=$(tb_kv_get "$TB_TRIP" REASON '')
    fi

    _tbs_zones=$(tb_disabled_zones_json)
    _tbs_lrp_test=$(tb_read_lrp_test)
    _tbs_cg_active=false
    [ -f "$TB_LRP" ] && [ "$_tbs_lrp_test" = 350 ] && _tbs_cg_active=true
    _tbs_orphans='[]'
    if [ "$_tbs_active" = false ]; then
        _tbs_orphans=$_tbs_zones
    fi
    _tbs_stale=false
    if [ "$_tbs_orphans" != '[]' ] ||
       { [ -f "$TB_LRP" ] && [ "$_tbs_wd_alive" = false ]; } ||
       { [ "$_tbs_active" = true ] && [ "$_tbs_wd" = true ] && [ "$_tbs_wd_alive" = false ]; }; then
        _tbs_stale=true
    fi
    _tbs_stuck=$(tb_stuck_cdevs_json)

    _tbs_warning=''
    _tbs_camera=false
    tb_camera_supported && _tbs_camera=true
    _tbs_warn_capable=true
    if [ "$_tbs_wd" = true ] && [ -z "$_tls_package" ]; then _tbs_warn_capable=false; fi
    _tbs_token=''
    _tbs_paused=''
    if [ "$_tbs_wd_alive" = true ] && [ -f "$TB_WARNING" ]; then
        _tbs_token=$(tb_kv_get "$TB_WARNING" TOKEN '')
        case "$_tbs_token" in
            "$(tb_session)":*) _tbs_warning=$(tb_kv_get "$TB_WARNING" TEXT '') ;;
            *) _tbs_token='' ;;
        esac
    fi
    if [ "$(tb_kv_get "$TB_PAUSE" BOOT '')" = "$_tbs_boot" ]; then
        _tbs_paused=$(tb_kv_get "$TB_PAUSE" TOKEN '')
    fi

    tb_probe_layers
    printf '{"schema":2,"layers":{"cpu_tmu":%s,"gpu_tmu":%s,"aux_tmu":%s,"direct_limits":%s,"charging_guard":%s},"camera_cpu_supported":%s,"live_limit_session":"%s","warn_only_supported":%s,"warning_token":"%s","warning":"%s","pause_token":"%s","boot":"%s","active":%s,"cpu_tmu":%s,"gpu_tmu":%s,"aux_tmu":%s,"direct_limits":%s,"watchdog":%s,"watchdog_alive":%s,"watchdog_pid":%s,"bat_limit_c":%s,"soc_limit_c":%s,"charging_guard":%s,"charge_bat_max_c":%s,"charging_guard_active":%s,"lrp_test":%s,"disabled_zones":%s,"orphaned_disabled_zones":%s,"stale_state_detected":%s,"stuck_cdevs":%s,"tripped":%s,"trip_reason":"%s"}\n' \
        "$TB_HAS_cpu_tmu" "$TB_HAS_gpu_tmu" "$TB_HAS_aux_tmu" "$TB_HAS_direct" "$TB_HAS_charging" \
        "$_tbs_camera" "$_tbs_session" "$_tbs_warn_capable" "$_tbs_token" "$(tb_json_escape "$_tbs_warning")" "$_tbs_paused" "$(tb_json_escape "$_tbs_boot")" \
        "$_tbs_active" "$_tbs_cpu" "$_tbs_gpu" "$_tbs_aux" "$_tbs_dir" \
        "$_tbs_wd" "$_tbs_wd_alive" "${_tbs_wd_pid:-0}" \
        "${_tbs_bat_c:-48}" "${_tbs_soc_c:-100}" \
        "$_tbs_cg" "${_tbs_cg_max_c:-43}" "$_tbs_cg_active" "${_tbs_lrp_test:-0}" \
        "$_tbs_zones" "$_tbs_orphans" "$_tbs_stale" "$_tbs_stuck" \
        "$_tbs_tripped" "$(tb_json_escape "$_tbs_trip_reason")"
}

tb_restore_locked() {
    _tbr_reason=${1:-}
    _tbr_boot=$(boot_id)
    tb_stop_watchdog "$_tbr_boot"
    _tbr_ok=0
    tb_charging_guard_restore || _tbr_ok=1
    tb_restore_all_deterministic || _tbr_ok=1
    [ "$_tbr_ok" = 0 ] || return 1
    if [ -n "$_tbr_reason" ]; then
        tb_write_trip "$_tbr_boot" "$_tbr_reason" 0 0 || return 1
        rm -f "$TB_STATE" "$TB_ORIG" "$TB_WARNING" "$TB_PAUSE" || return 1
        log_msg "thermal-bypass restored stock thermal state ($_tbr_reason)"
    else
        rm -f "$TB_STATE" "$TB_ORIG" "$TB_TRIP" "$TB_WARNING" "$TB_PAUSE" || return 1
        log_msg "thermal-bypass restored stock thermal state"
    fi
}

thermal_bypass_restore() {
    _tbr_reason=''
    case "${1:-}" in
        preset) _tbr_reason='Preset turned thermal bypass off.' ;;
    esac
    tb_lock_acquire || return 1
    tb_restore_locked "$_tbr_reason" && thermal_bypass_status
    _tbr_result=$?
    tb_lock_release
    return "$_tbr_result"
}

# Hands over only an active, unchanged session. TB_HANDOFF_REFUSED names the first failed check.
tb_framework_handoff_allowed() {
    TB_HANDOFF_REFUSED=state
    tb_load_state && [ "$_tls_boot" = "$(boot_id)" ] &&
        [ "$_tls_on:$_tls_wd:$_tls_live" = 1:1:1 ] || return 1
    TB_HANDOFF_REFUSED=trip
    if [ -e "$TB_TRIP" ]; then
        _tfh_trip_boot=$(tb_kv_get "$TB_TRIP" BOOT '')
        [ -n "$_tfh_trip_boot" ] && [ "$_tfh_trip_boot" != "$_tls_boot" ] || return 1
    fi
    TB_HANDOFF_REFUSED=pause
    if [ -e "$TB_PAUSE" ]; then
        _tfh_pause_boot=$(tb_kv_get "$TB_PAUSE" BOOT '')
        [ -n "$_tfh_pause_boot" ] && [ "$_tfh_pause_boot" != "$_tls_boot" ] || return 1
    fi
    TB_HANDOFF_REFUSED=saved-settings
    case "$_tls_package" in com.mekki.exynos2200|com.mekki.exynos2200.debug) ;; *) return 1 ;; esac
    for _tfh_flag in "$_tls_cpu" "$_tls_gpu" "$_tls_aux" "$_tls_direct" "$_tls_cg"; do
        case "$_tfh_flag" in 0|1) ;; *) return 1 ;; esac
    done
    case "$_tls_bat" in 0|45|48|50) ;; *) return 1 ;; esac
    case "$_tls_soc" in 0|95|100|105) ;; *) return 1 ;; esac
    case "$_tls_charge" in 42|43|45) ;; *) return 1 ;; esac
    TB_HANDOFF_REFUSED=framework-window
    _tfh_current=$(tb_framework_birth) || return 1
    _tfh_now=$(tb_uptime_seconds) || return 1
    for _tfh_num in "$_tls_pid" "$_tls_framework" "$_tls_birth" "$_tfh_current" "$_tfh_now"; do
        case "$_tfh_num" in ''|0|*[!0-9]*) return 1 ;; esac
    done
    # Process start times are in USER_HZ (100 per second).
    [ "$_tls_framework" -le "$_tls_birth" ] && [ "$_tls_birth" -lt "$_tfh_current" ] &&
        [ "$_tfh_now" -ge "$((_tfh_current / 100))" ] &&
        [ "$((_tfh_now - _tfh_current / 100))" -le 180 ] || return 1
    TB_HANDOFF_REFUSED=watchdog-alive
    tb_watchdog_alive "$_tls_pid" "$_tls_birth" && return 1
    TB_HANDOFF_REFUSED=zones-changed
    # Do not disable a zone that something else already restored.
    _tfh_seen_cpu=0 _tfh_seen_gpu=0 _tfh_seen_aux=0
    for _tfh_z in "$THERMAL_ZONE_ROOT"/thermal_zone*; do
        tb_read_node "$_tfh_z/type" || continue
        tb_zone_layer "$_tfh_z" "$TB_VALUE" || continue
        case "$TB_LAYER" in
            cpu_tmu) _tfh_want=$_tls_cpu; _tfh_seen_cpu=1 ;;
            gpu_tmu) _tfh_want=$_tls_gpu; _tfh_seen_gpu=1 ;;
            aux_tmu) _tfh_want=$_tls_aux; _tfh_seen_aux=1 ;;
            *) continue ;;
        esac
        tb_read_node "$_tfh_z/mode" || return 1
        case "$_tfh_want:$TB_VALUE" in 1:disabled|0:enabled) ;; *) return 1 ;; esac
    done
    [ "$_tfh_seen_cpu" -ge "$_tls_cpu" ] && [ "$_tfh_seen_gpu" -ge "$_tls_gpu" ] &&
        [ "$_tfh_seen_aux" -ge "$_tls_aux" ] || return 1
    TB_HANDOFF_REFUSED=sensors
    _tfh_bat=$(tb_read_battery_mc) || return 1
    _tfh_soc=$(tb_read_soc_max_mc) || return 1
    # The thermal service may still be starting. Never hand over without a skin reading.
    _tfh_try=1
    _tfh_skin=$(tb_read_skin_status) || _tfh_skin=-1
    while [ "$_tfh_skin" -lt 0 ] && [ "$_tfh_try" -lt 3 ]; do
        sleep 1
        _tfh_try=$((_tfh_try + 1))
        _tfh_skin=$(tb_read_skin_status) || _tfh_skin=-1
    done
    TB_HANDOFF_REFUSED=skin-unavailable
    [ "$_tfh_skin" -ge 0 ] || return 1
    TB_HANDOFF_REFUSED=too-warm
    tb_cool_for_resume "$_tfh_bat" "$_tfh_soc" "$_tfh_skin" "$_tls_bat" "$_tls_soc" || return 1
    TB_HANDOFF_REFUSED=framework-changed
    [ "$(tb_framework_birth)" = "$_tfh_current" ] || return 1
    TB_HANDOFF_REFUSED=
}

tb_needs_framework_takeover() {
    tb_load_state && [ "$_tls_boot" = "$(boot_id)" ] &&
        [ "$_tls_on:$_tls_wd:$_tls_live" = 1:1:1 ] &&
        ! tb_watchdog_alive "$_tls_pid" "$_tls_birth"
}

# Takeover after a system_server restart. Waits outside the thermal lock for the framework and
# HAL, then leaves the checks to thermal_bypass_reconcile.
thermal_bypass_framework_takeover() {
    _tft_boot=$(boot_id)
    tb_needs_framework_takeover || return 0
    _tft_session="$_tls_boot:$_tls_pid:$_tls_birth"
    _tft_old_fw=$_tls_framework
    TB_EVENT_PACKAGE=$_tls_package
    case "$_tft_old_fw" in ''|0|*[!0-9]*) _tft_old_fw=0 ;; esac

    _tft_delays=${TB_TAKEOVER_DELAYS:-0 1 2 4 8 8 8}
    for _tft_delay in $_tft_delays; do
        [ "$_tft_delay" = 0 ] || sleep "$_tft_delay"
        [ "$(boot_id)" = "$_tft_boot" ] || return 0
        [ "$(tb_session)" = "$_tft_session" ] || return 0
        if tb_watchdog_alive "$_tls_pid" "$_tls_birth"; then
            return 0
        fi
        _tft_fw=$(tb_framework_birth 2>/dev/null || printf '')
        if [ "$_tft_old_fw" != 0 ] && [ -n "$_tft_fw" ] && [ "$_tft_fw" = "$_tft_old_fw" ]; then
            break
        fi
        if [ -n "$_tft_fw" ] && [ "$_tft_fw" != "$_tft_old_fw" ]; then
            _tft_skin=$(tb_read_skin_status 2>/dev/null || printf '-1')
            [ "$_tft_skin" -ge 0 ] && break
        fi
    done

    [ "$(boot_id)" = "$_tft_boot" ] || return 0
    [ "$(tb_session)" = "$_tft_session" ] || return 0
    thermal_bypass_reconcile >/dev/null
    _tft_rc=$?
    tb_signal_app
    return "$_tft_rc"
}

tb_cool_for_resume() {
    _tcr_bat=$4 _tcr_soc=$5
    [ "$_tcr_bat" != 0 ] || _tcr_bat=50
    [ "$_tcr_soc" != 0 ] || _tcr_soc=100
    [ "$1" -gt 0 ] && [ "$1" -lt "$((_tcr_bat * 1000))" ] &&
        [ "$2" -gt 0 ] && [ "$2" -lt "$((_tcr_soc * 1000))" ] &&
        [ "$3" -ge 0 ] && [ "$3" -lt 3 ]
}

thermal_bypass_reconcile() {
    if [ -r "$TB_PAUSE" ]; then tb_resume_due "$(tb_kv_get "$TB_PAUSE" TOKEN '')" >/dev/null || return 1; fi
    tb_lock_acquire || return 1
    _tbc_boot=$(boot_id)
    _tbc_need_restore=0
    _tbc_reason=''

    if [ -r "$TB_STATE" ]; then
        _tbc_sboot=$(tb_kv_get "$TB_STATE" BOOT '')
        if [ "$_tbc_sboot" != "$_tbc_boot" ]; then
            _tbc_need_restore=1
            _tbc_reason="Cleaned up stale thermal state from previous boot"
        elif [ "$(tb_kv_get "$TB_STATE" ENABLED 0)" = 1 ]; then
            _tbc_swd=$(tb_kv_get "$TB_STATE" WATCHDOG 0)
            _tbc_spid=$(tb_kv_get "$TB_STATE" WATCHDOG_PID 0)
            _tbc_sbirth=$(tb_kv_get "$TB_STATE" WATCHDOG_BIRTH 0)
            if [ "$_tbc_swd" = 1 ] && ! tb_watchdog_alive "$_tbc_spid" "$_tbc_sbirth"; then
                if tb_framework_handoff_allowed; then
                    log_msg "thermal-bypass framework changed; replacing watchdog $_tbc_spid"
                    # The handoff withdraws the charging override, verifies the new worker and releases our lock.
                    _trw_reload=1
                    _tbc_rc=0
                    tb_apply_locked "$_tls_cpu" "$_tls_gpu" "$_tls_aux" "$_tls_direct" 1 \
                        "$_tls_bat" "$_tls_soc" "$_tls_cg" "$_tls_charge" "$_tls_package" || _tbc_rc=$?
                    _trw_reload=0
                    [ "$_tbc_rc" = 0 ] || log_msg "thermal-bypass framework watchdog handoff failed"
                    return "$_tbc_rc"
                fi
                log_msg "thermal-bypass watchdog handoff refused: ${TB_HANDOFF_REFUSED:-unknown}"
                _tbc_need_restore=1
                _tbc_reason="Watchdog died unexpectedly; stock thermal & charging restored"
            fi
        fi
    fi

    if [ "$_tbc_need_restore" = 0 ]; then
        _tbc_zones=$(tb_disabled_zones_json)
        _tbc_enabled=0
        if [ -r "$TB_STATE" ] && [ "$(tb_kv_get "$TB_STATE" BOOT '')" = "$_tbc_boot" ]; then
            _tbc_enabled=$(tb_kv_get "$TB_STATE" ENABLED 0)
        fi
        if [ "$_tbc_enabled" != 1 ] && [ "$_tbc_zones" != '[]' ] && { [ -f "$TB_ORIG" ] || [ -f "$TB_STATE" ]; }; then
            _tbc_need_restore=1
            _tbc_reason="Orphaned disabled thermal zones ($_tbc_zones) restored to stock"
        elif [ -f "$TB_LRP" ]; then
            _tbc_swd=$(tb_kv_get "$TB_STATE" WATCHDOG 0)
            _tbc_spid=$(tb_kv_get "$TB_STATE" WATCHDOG_PID 0)
            _tbc_sbirth=$(tb_kv_get "$TB_STATE" WATCHDOG_BIRTH 0)
            if [ "$_tbc_enabled" != 1 ] || [ "$_tbc_swd" != 1 ] || ! tb_watchdog_alive "$_tbc_spid" "$_tbc_sbirth"; then
                _tbc_need_restore=1
                _tbc_reason="Orphaned charging LRP override restored to stock"
            fi
        fi
    fi

    if [ "$_tbc_need_restore" = 1 ]; then
        _tbc_bat=$(tb_read_battery_mc)
        _tbc_soc=$(tb_read_soc_max_mc)
        tb_restore_locked || { tb_lock_release; return 1; }
        if [ -n "$_tbc_reason" ]; then
            tb_write_trip "$_tbc_boot" "$_tbc_reason" "$_tbc_bat" "$_tbc_soc"
            log_msg "thermal-bypass reconcile: $_tbc_reason"
        fi
    fi

    thermal_bypass_status
    _tb_status_rc=$?
    tb_lock_release
    return "$_tb_status_rc"
}

thermal_bypass_apply() {
    tb_lock_acquire || return 1
    tb_apply_locked "$@"
}

tb_apply_locked() {
    _tba_cpu=${1:-1}
    _tba_gpu=${2:-1}
    _tba_aux=${3:-0}
    _tba_dir=${4:-1}
    _tba_wd=${5:-1}
    _tba_bat_c=${6:-48}
    _tba_soc_c=${7:-100}
    _tba_cg=${8:-0}
    _tba_cg_max_c=${9:-43}
    case "${10:-}" in
        com.mekki.exynos2200|com.mekki.exynos2200.debug) TB_EVENT_PACKAGE=${10} ;;
        *) TB_EVENT_PACKAGE='' ;;
    esac

    case "$_tba_cpu" in 0|1) ;; *) _tba_cpu=1 ;; esac
    case "$_tba_gpu" in 0|1) ;; *) _tba_gpu=1 ;; esac
    case "$_tba_aux" in 0|1) ;; *) _tba_aux=0 ;; esac
    case "$_tba_dir" in 0|1) ;; *) _tba_dir=1 ;; esac
    case "$_tba_wd" in 0|1) ;; *) _tba_wd=1 ;; esac
    case "$_tba_cg" in 0|1) ;; *) _tba_cg=0 ;; esac
    # The wired override is only measured on the Exynos charger.
    [ ! -d "$KGSL_ROOT" ] || _tba_cg=0
    case "$_tba_bat_c" in ''|*[!0-9]*) _tba_bat_c=48 ;; esac
    case "$_tba_soc_c" in ''|*[!0-9]*) _tba_soc_c=100 ;; esac
    case "$_tba_cg_max_c" in ''|*[!0-9]*) _tba_cg_max_c=43 ;; esac
    [ "$_tba_bat_c" -gt 0 ] && [ "$_tba_bat_c" -lt 40 ] && _tba_bat_c=40
    [ "$_tba_bat_c" -gt 60 ] && _tba_bat_c=60
    [ "$_tba_soc_c" -gt 0 ] && [ "$_tba_soc_c" -lt 85 ] && _tba_soc_c=85
    [ "$_tba_soc_c" -gt 115 ] && _tba_soc_c=115
    [ "$_tba_cg_max_c" -lt 42 ] && _tba_cg_max_c=42
    [ "$_tba_cg_max_c" -gt 45 ] && _tba_cg_max_c=45

    rm -f "$TB_PAUSE" "$TB_WARNING" || {
        echo 'Could not clear previous thermal pause or warning.' >&2
        log_msg 'thermal-bypass apply failed: Could not clear previous thermal pause or warning.'
        tb_lock_release
        return 1
    }
    _tba_boot=$(boot_id)
    if [ "$_tba_wd" = 1 ]; then
        _tba_skin=$(tb_read_skin_status)
        _tba_bat=$(tb_read_battery_mc)
        # As in tb_choose_trip, surface heat refuses only callers without the app.
        if [ -z "$TB_EVENT_PACKAGE" ] && tb_skin_trip_required "$_tba_skin" "$_tba_bat"; then
            _tba_reason="Android skin severity $_tba_skin; battery $((_tba_bat / 1000)).$(((_tba_bat % 1000) / 100)) C. Re-arm when the critical condition clears."
            tb_restore_locked && tb_write_trip "$_tba_boot" "$_tba_reason" "$_tba_bat" "$(tb_read_soc_max_mc)"
            tb_lock_release
            echo "$_tba_reason" >&2
            return 1
        fi
    fi
    tb_stop_watchdog "$_tba_boot"
    tb_charging_guard_restore || {
        echo 'Could not reset the charging guard before starting thermal bypass.' >&2
        log_msg 'thermal-bypass apply failed: Could not reset the charging guard before starting thermal bypass.'
        tb_restore_locked
        tb_lock_release
        return 1
    }
    rm -f "$TB_TRIP" || {
        echo 'Could not clear the previous thermal stop record.' >&2
        log_msg 'thermal-bypass apply failed: Could not clear the previous thermal stop record.'
        tb_lock_release
        return 1
    }

    if [ "$_tba_cpu" = 0 ] && [ "$_tba_gpu" = 0 ] && [ "$_tba_aux" = 0 ] && [ "$_tba_dir" = 0 ]; then
        tb_restore_locked || { tb_lock_release; return 1; }
        thermal_bypass_status
        _tba_rc=$?
        tb_lock_release
        return "$_tba_rc"
    fi

    # A live handoff replaces only the worker and keeps current limits and cooling votes.
    if [ "${_trw_reload:-0}" != 1 ]; then
        # Pass 1: switch all zone modes before clearing votes, so zones sharing a device cannot vote again.
        tb_set_tmu_layer_mode cpu_tmu "$_tba_cpu" &&
            tb_set_tmu_layer_mode gpu_tmu "$_tba_gpu" &&
            tb_set_tmu_layer_mode aux_tmu "$_tba_aux" &&
            { [ "$_tba_cpu" != 1 ] || tb_clear_tmu_layer_cdevs cpu_tmu; } &&
            { [ "$_tba_gpu" != 1 ] || tb_clear_tmu_layer_cdevs gpu_tmu; } &&
            { [ "$_tba_aux" != 1 ] || tb_clear_tmu_layer_cdevs aux_tmu; } &&
            tb_direct_limits "$_tba_dir" || {
                echo "Thermal apply incomplete; restoring" >&2
                log_msg "thermal-bypass apply failed: Thermal apply incomplete; restoring"
                tb_restore_locked
                tb_lock_release
                return 1
            }
    fi

    _tba_wd_pid=0
    _tba_wd_birth=0
    # Warn-only sessions need a watchdog too.
    if [ "$_tba_wd" = 1 ]; then
        _tba_self=${EXYNOS_PERF_CTL:-/data/adb/modules/exynos2200_perf/system/bin/exynos2200-perfctl}
        [ -r "$_tba_self" ] || _tba_self=$0
        _tba_bat_mc=$((_tba_bat_c * 1000))
        _tba_soc_mc=$((_tba_soc_c * 1000))
        _tba_cg_mc=$((_tba_cg_max_c * 1000))

        if [ -n "$TB_SETSID" ] && command -v "$TB_SETSID" >/dev/null 2>&1; then
            nohup "$TB_SETSID" /system/bin/sh "$_tba_self" thermal-bypass-watchdog "$_tba_boot" "$_tba_bat_mc" "$_tba_soc_mc" "$_tba_cg" "$_tba_cg_mc" "$TB_EVENT_PACKAGE" 8>&- </dev/null >/dev/null 2>&1 &
        else
            nohup /system/bin/sh "$_tba_self" thermal-bypass-watchdog "$_tba_boot" "$_tba_bat_mc" "$_tba_soc_mc" "$_tba_cg" "$_tba_cg_mc" "$TB_EVENT_PACKAGE" 8>&- </dev/null >/dev/null 2>&1 &
        fi
        _tba_wd_pid=$!
        _tba_wd_birth=$(priority_birth "$_tba_wd_pid" 2>/dev/null || printf '0')
        _tba_wait=0
        _tba_limit=${TB_WATCHDOG_READY_WAIT:-120}
        while [ "$_tba_wait" -lt "$_tba_limit" ]; do
            tb_watchdog_alive "$_tba_wd_pid" "$_tba_wd_birth" || break
            [ "$(rd "$STATE_DIR/.thermal-watchdog-ready.$_tba_wd_pid")" = "$_tba_boot:$_tba_wd_birth" ] && break
            sleep 0.1
            _tba_wait=$((_tba_wait + 1))
        done
        _tba_ready=$(rd "$STATE_DIR/.thermal-watchdog-ready.$_tba_wd_pid")
        _tba_err=$(rd "$STATE_DIR/.thermal-watchdog-err.$_tba_wd_pid")
        rm -f "$STATE_DIR/.thermal-watchdog-ready.$_tba_wd_pid" "$STATE_DIR/.thermal-watchdog-err.$_tba_wd_pid"
        _tba_fail=''
        if [ -z "$_tba_wd_pid" ] || [ "$_tba_wd_pid" = 0 ]; then
            _tba_fail='Could not launch the thermal watchdog process.'
        elif [ "$_tba_ready" != "$_tba_boot:$_tba_wd_birth" ]; then
            if tb_watchdog_alive "$_tba_wd_pid" "$_tba_wd_birth"; then
                kill "$_tba_wd_pid" 2>/dev/null || :
                sleep 0.2
                tb_watchdog_alive "$_tba_wd_pid" "$_tba_wd_birth" && kill -9 "$_tba_wd_pid" 2>/dev/null || :
                _tba_fail='Thermal watchdog timed out before becoming ready.'
            else
                _tba_fail=${_tba_err:-'Thermal watchdog exited before becoming ready.'}
            fi
        elif ! tb_watchdog_alive "$_tba_wd_pid" "$_tba_wd_birth"; then
            _tba_fail=${_tba_err:-'Thermal watchdog exited right after starting.'}
        elif ! tb_write_state "$_tba_boot" 1 "$_tba_cpu" "$_tba_gpu" "$_tba_aux" "$_tba_dir" 1 "$_tba_bat_c" "$_tba_soc_c" "$_tba_wd_pid" "$_tba_wd_birth" "$_tba_cg" "$_tba_cg_max_c" "$TB_EVENT_PACKAGE"; then
            kill "$_tba_wd_pid" 2>/dev/null || :
            _tba_fail='Could not save thermal bypass state.'
        fi
        if [ -n "$_tba_fail" ]; then
            echo "$_tba_fail" >&2
            log_msg "thermal-bypass apply failed: $_tba_fail"
            tb_restore_locked
            tb_lock_release
            return 1
        fi
    else
        # The charging guard never runs without an active watchdog.
        _tba_cg=0
        tb_write_state "$_tba_boot" 1 "$_tba_cpu" "$_tba_gpu" "$_tba_aux" "$_tba_dir" 0 "$_tba_bat_c" "$_tba_soc_c" 0 0 0 "$_tba_cg_max_c" || {
            echo 'Could not save thermal bypass state.' >&2
            log_msg 'thermal-bypass apply failed: Could not save thermal bypass state.'
            tb_restore_locked
            tb_lock_release
            return 1
        }
    fi

    log_msg "thermal-bypass applied cpu=$_tba_cpu gpu=$_tba_gpu aux=$_tba_aux direct=$_tba_dir wd=$_tba_wd bat=${_tba_bat_c}C soc=${_tba_soc_c}C cg=$_tba_cg(${_tba_cg_max_c}C) pid=$_tba_wd_pid"
    thermal_bypass_status
    _tb_status_rc=$?
    tb_lock_release
    return "$_tb_status_rc"
}

# Apply and Restore retire the old worker under the lock. A worker stopped on its own restores itself.
tb_watchdog_exit() {
    [ -z "${_tbw_pulse:-}" ] || rm -f "$_tbw_pulse"
    [ "$(tb_kv_get "$TB_STATE" WATCHDOG_PID 0)" = "$$" ] || return 0
    tb_lock_acquire 1 2>/dev/null || return 0
    if [ "$(tb_kv_get "$TB_STATE" WATCHDOG_PID 0)" = "$$" ] &&
       [ "$(tb_kv_get "$TB_STATE" BOOT '')" = "$_tbw_boot" ]; then
        _twe_ok=0
        tb_charging_guard_restore || _twe_ok=1
        tb_restore_all_deterministic || _twe_ok=1
        if [ "$_twe_ok" = 0 ]; then
            tb_write_trip "$_tbw_boot" "Watchdog exited; stock controls restored" 0 0 &&
                rm -f "$TB_STATE" "$TB_ORIG" && tb_signal_app
        fi
    fi
    tb_lock_release
}

# A second root process listens for the heartbeat on an unlinked FIFO, so beats never reach flash.
tb_start_charge_backup() {
    _tcb_pipe="$STATE_DIR/.charge-pipe.$_tbw_birth.$$"
    mkfifo -m 600 "$_tcb_pipe" || return 1
    exec 6<>"$_tcb_pipe" || return 1
    rm -f "$_tcb_pipe"
    _tcb_ready="$STATE_DIR/.charge-ready.$_tbw_birth.$$"
    _tcb_ctl=${EXYNOS_PERF_CTL:-$0}
    if [ -n "$TB_SETSID" ] && command -v "$TB_SETSID" >/dev/null 2>&1; then
        nohup "$TB_SETSID" /system/bin/sh "$_tcb_ctl" thermal-bypass charge-backup "$_tbw_boot" "$$" "$_tbw_birth" \
            <&6 6>&- 8>&- >/dev/null 2>&1 &
    else
        nohup /system/bin/sh "$_tcb_ctl" thermal-bypass charge-backup "$_tbw_boot" "$$" "$_tbw_birth" \
            <&6 6>&- 8>&- >/dev/null 2>&1 &
    fi
    _tbw_backup=$!
    _tbw_backup_birth=$(priority_birth "$_tbw_backup") || return 1
    _tcb_wait=0
    _tcb_limit=${TB_BACKUP_READY_WAIT:-50}
    while [ "$_tcb_wait" -lt "$_tcb_limit" ]; do
        if [ "$(rd "$_tcb_ready")" = "$_tbw_backup:$_tbw_backup_birth" ]; then
            rm -f "$_tcb_ready"
            return 0
        fi
        tb_watchdog_alive "$_tbw_backup" "$_tbw_backup_birth" || break
        sleep 0.1
        _tcb_wait=$((_tcb_wait + 1))
    done
    rm -f "$_tcb_ready"
    kill "$_tbw_backup" 2>/dev/null || :
    return 1
}

tb_start_handoff_watcher() {
    _thw_ctl=${EXYNOS_PERF_CTL:-$0}
    if [ -n "$TB_SETSID" ] && command -v "$TB_SETSID" >/dev/null 2>&1; then
        nohup "$TB_SETSID" /system/bin/sh "$_thw_ctl" thermal-bypass handoff-watcher "$_tbw_boot" "$$" "$_tbw_birth" \
            8>&- </dev/null >/dev/null 2>&1 &
    else
        nohup /system/bin/sh "$_thw_ctl" thermal-bypass handoff-watcher "$_tbw_boot" "$$" "$_tbw_birth" \
            8>&- </dev/null >/dev/null 2>&1 &
    fi
}

tb_handoff_watcher() {
    _thw_target="$1:$2:$3"
    [ "$(tb_session)" = "$_thw_target" ] || return 0
    tb_enter_root_cgroup "$$" || return 0
    _thw_slice=${TB_HANDOFF_WATCHER_SLICE_S:-5}
    while [ "$(boot_id)" = "$1" ] && [ "$(tb_session)" = "$_thw_target" ]; do
        if ! tb_watchdog_alive "$2" "$3"; then
            thermal_bypass_framework_takeover
            return $?
        fi
        sleep "$_thw_slice"
    done
}

TB_CGROUP_ROOT=${TB_CGROUP_ROOT-/sys/fs/cgroup}
TB_CGROUP_V1_ROOTS=${TB_CGROUP_V1_ROOTS-/dev/acct /dev/freezer /dev/cpuctl /dev/cpuset /dev/blkio}
TB_PROC_ROOT=${TB_PROC_ROOT-/proc}
TB_OOM_SCORE_ADJ=${TB_OOM_SCORE_ADJ--1000}
TB_SETSID=${TB_SETSID-setsid}
# A live watchdog may miss TB_HEARTBEAT_MISSES slices of awake time before bypass is withdrawn.
TB_HEARTBEAT_SLICE_S=2
TB_HEARTBEAT_MISSES=15

# Move to the root cgroups (v2 and every v1 hierarchy) and shield from OOM kills, so Doze or app
# death cannot freeze or kill the helpers. Fails if any move did not hold.
tb_enter_root_cgroup() {
    _tbc_pid=$1
    _tbc_proc="$TB_PROC_ROOT/$_tbc_pid/cgroup"
    _tbc_oom="$TB_PROC_ROOT/$_tbc_pid/oom_score_adj"

    if [ -w "$TB_CGROUP_ROOT/cgroup.procs" ]; then
        printf '%s\n' "$_tbc_pid" > "$TB_CGROUP_ROOT/cgroup.procs" 2>/dev/null || :
    fi
    for _tbc_dir in $TB_CGROUP_V1_ROOTS; do
        _tbc_clean=${_tbc_dir%/}
        if [ -w "$_tbc_clean/cgroup.procs" ]; then
            printf '%s\n' "$_tbc_pid" > "$_tbc_clean/cgroup.procs" 2>/dev/null || :
        fi
    done
    if [ -n "$TB_OOM_SCORE_ADJ" ] && [ -w "$_tbc_oom" ]; then
        printf '%s\n' "$TB_OOM_SCORE_ADJ" > "$_tbc_oom" 2>/dev/null || :
    fi

    _tbc_need_v2=0
    [ -e "$TB_CGROUP_ROOT/cgroup.controllers" ] && _tbc_need_v2=1
    _tbc_v1_ctrls=','
    for _tbc_dir in $TB_CGROUP_V1_ROOTS; do
        _tbc_clean=${_tbc_dir%/}
        [ -e "$_tbc_clean/cgroup.procs" ] || continue
        case "${_tbc_clean##*/}" in
            acct) _tbc_ctrl=cpuacct ;;
            cpuctl) _tbc_ctrl=cpu ;;
            memcg) _tbc_ctrl=memory ;;
            stune) _tbc_ctrl=schedtune ;;
            *) _tbc_ctrl=${_tbc_clean##*/} ;;
        esac
        _tbc_v1_ctrls="${_tbc_v1_ctrls}${_tbc_ctrl},"
    done

    if [ "$_tbc_need_v2" = 0 ] && [ "$_tbc_v1_ctrls" = ',' ]; then
        return 0
    fi
    [ -r "$_tbc_proc" ] || return 1

    _tbc_v2_ok=0
    while IFS=':' read -r _tbc_id _tbc_ctrls _tbc_path || [ -n "$_tbc_id$_tbc_ctrls$_tbc_path" ]; do
        if [ "$_tbc_id" = 0 ] && [ -z "$_tbc_ctrls" ]; then
            [ "$_tbc_path" = '/' ] && _tbc_v2_ok=1
            continue
        fi
        [ "$_tbc_v1_ctrls" = ',' ] && continue
        _tbc_rest="$_tbc_ctrls,"
        while [ -n "$_tbc_rest" ]; do
            _tbc_one=${_tbc_rest%%,*}
            _tbc_rest=${_tbc_rest#*,}
            _tbc_one=${_tbc_one#name=}
            [ -n "$_tbc_one" ] || continue
            case "$_tbc_v1_ctrls" in
                *",$_tbc_one,"*)
                    [ "$_tbc_path" = '/' ] || return 1
                    ;;
            esac
        done
    done < "$_tbc_proc"

    [ "$_tbc_need_v2" = 0 ] || [ "$_tbc_v2_ok" = 1 ]
}

tb_charge_backup() {
    _tcb_target="$1:$2:$3"
    [ "$(tb_session)" = "$_tcb_target" ] || return 1
    tb_enter_root_cgroup "$$" || return 1
    _tcb_self_birth=$(priority_birth "$$") || return 1
    # Move the FIFO from stdin to FD 7 before signalling ready, so no child can steal heartbeat bytes.
    exec 7<&0 </dev/null || return 1
    if ! printf '%s:%s\n' "$$" "$_tcb_self_birth" > "$STATE_DIR/.charge-ready.$3.$2"; then
        exec 7<&-
        return 1
    fi
    # FD 7 is read-write, so it never reports EOF when the watchdog dies. Check the watchdog itself
    # every slice. Beats are one byte because mksh's read -t can lose a prefix on EINTR; "ok\n" from
    # older watchdogs is still accepted.
    _tcb_missed=0
    _tcb_buf=''
    _tcb_eintr_last_s=''
    while :; do
        _tcb_chunk=''
        _tcb_rc=0
        IFS= read -r -t "$TB_HEARTBEAT_SLICE_S" _tcb_chunk <&7 2>/dev/null || _tcb_rc=$?
        if [ "$_tcb_rc" = 0 ]; then
            _tcb_beat="${_tcb_buf}${_tcb_chunk}"
            _tcb_buf=''
            case "$_tcb_beat" in
                ''|ok) ;;
                *) _tcb_why="unexpected heartbeat ($_tcb_beat)"; break ;;
            esac
            _tcb_missed=0
            _tcb_eintr_last_s=''
            continue
        fi
        # A timeout can split "ok\n". Keep a valid prefix but still count the missed slice.
        if [ -n "$_tcb_chunk" ]; then
            _tcb_buf="${_tcb_buf}${_tcb_chunk}"
            case "$_tcb_buf" in
                o|ok) ;;
                *) _tcb_why="unexpected heartbeat ($_tcb_buf)"; break ;;
            esac
        fi
        if ! tb_watchdog_alive "$2" "$3"; then _tcb_why="watchdog $2 exited"; break; fi
        # mksh returns 2 on EINTR without waiting the full slice. Count at most one miss per
        # TB_HEARTBEAT_SLICE_S of uptime so signals or resume cannot use up the budget.
        if [ "$_tcb_rc" = 2 ]; then
            _tcb_now_s=''
            if read -r _tcb_up _ < /proc/uptime 2>/dev/null; then
                _tcb_now_s=${_tcb_up%%.*}
            fi
            if [ -n "$_tcb_now_s" ]; then
                if [ -z "$_tcb_eintr_last_s" ]; then
                    _tcb_eintr_last_s=$_tcb_now_s
                    continue
                fi
                if [ "$((_tcb_now_s - _tcb_eintr_last_s))" -lt "$TB_HEARTBEAT_SLICE_S" ]; then
                    continue
                fi
                _tcb_eintr_last_s=$_tcb_now_s
            fi
        else
            _tcb_eintr_last_s=''
        fi
        _tcb_missed=$((_tcb_missed + 1))
        if [ "$_tcb_missed" -ge "$TB_HEARTBEAT_MISSES" ]; then
            _tcb_why="heartbeat missed ${_tcb_missed}x${TB_HEARTBEAT_SLICE_S}s while watchdog $2 was alive"
            break
        fi
    done
    exec 7<&-
    case "$_tcb_why" in
        'watchdog '*' exited') _tcb_reason="Watchdog died. Charging guard restored stock charging and cooling." ;;
        *) _tcb_reason="Watchdog stopped responding. Charging guard restored stock charging and cooling." ;;
    esac
    # Withdraw only this boot's watchdog. Apply, Restore or Pause may replace it while we wait.
    while [ "$(boot_id)" = "$1" ] && [ "$(tb_session)" = "$_tcb_target" ]; do
        if ! tb_lock_acquire; then sleep 1; continue; fi
        if [ "$(tb_session)" != "$_tcb_target" ]; then tb_lock_release; return 0; fi
        TB_EVENT_PACKAGE=$(tb_kv_get "$TB_STATE" EVENT_PACKAGE '')
        _tcb_saved_fw=$(tb_kv_get "$TB_STATE" FRAMEWORK_BIRTH 0)
        _tcb_now_fw=$(tb_framework_birth 2>/dev/null || printf '')
        case "$_tcb_why:$_tcb_saved_fw" in
            'watchdog '*' exited':[1-9]*)
                if [ -z "$_tcb_now_fw" ] || [ "$_tcb_now_fw" != "$_tcb_saved_fw" ]; then
                    tb_charging_guard_restore || :
                    tb_lock_release
                    log_msg "Charging backup detected watchdog exit during framework change; handing off"
                    thermal_bypass_framework_takeover
                    return $?
                fi
                ;;
        esac
        if tb_restore_locked; then
            tb_write_trip "$1" "$_tcb_reason" 0 0
            tb_lock_release
            log_msg "$_tcb_reason ($_tcb_why)"
            tb_signal_app
            return 0
        fi
        tb_lock_release
        sleep 1
    done
}

tb_charge_allowed() {
    tb_wired_charger_online || return 1
    # Remember the temperature cutout even if another check also fails.
    if [ "$_tbw_bat" -le 0 ] || [ "$_tbw_bat" -gt "$_tbw_cg_mc" ]; then
        _tbw_cg_cooled=0
        return 1
    fi
    if [ "$_tbw_cg_cooled" = 0 ]; then
        [ "$_tbw_bat" -le "$((_tbw_cg_mc - 2000))" ] || return 1
        _tbw_cg_cooled=1
    fi
    # Only the battery limit gates the guard. It overrides LRP alone (field 7 of batt_temp_test);
    # Samsung's charger, USB and battery health protection keep working.
    [ "$(rd "$POWER_SUPPLY_ROOT/battery/status")" = Charging ] &&
        [ "$(rd "$POWER_SUPPLY_ROOT/battery/health")" = Good ]
}

tb_choose_trip() {
    _tbw_reason=''
    if [ "$_tbw_bat_mc" -gt 0 ] && [ "$_tbw_bat" -ge "$_tbw_bat_mc" ]; then
        _tbw_reason="Battery reached $(tb_degrees "$_tbw_bat")°C (limit $((_tbw_bat_mc / 1000))C)"
    elif [ "$_tbw_soc_mc" -gt 0 ] && [ "$_tbw_soc" -ge "$_tbw_soc_mc" ]; then
        _tbw_reason="SoC reached $(tb_degrees "$_tbw_soc")°C (limit $((_tbw_soc_mc / 1000))C)"
    elif [ "$_tbw_bat_mc" = 0 ] && [ "$_tbw_soc_mc" = 0 ] && [ -n "$TB_EVENT_PACKAGE" ]; then
        return 0
    # With the app listening, surface heat only warns; the battery and chip limits stop bypass.
    elif [ -z "$TB_EVENT_PACKAGE" ] && tb_skin_trip_required "$_tbw_skin" "$_tbw_bat"; then
        _tbw_reason="Android skin severity $_tbw_skin."
        [ "$_tbw_bat" -le 0 ] || _tbw_reason="$_tbw_reason Battery measured $(tb_degrees "$_tbw_bat")°C."
    elif [ "$_tbw_bat_mc" = 0 ] && [ "$_tbw_soc_mc" = 0 ] && [ "$_tbw_skin" -lt 0 ]; then
        _tbw_reason="Android skin severity unavailable with both optional limits off"
    elif { [ "$_tbw_bat_mc" -gt 0 ] && [ "$_tbw_bat" -le 0 ]; } ||
         { [ "$_tbw_soc_mc" -gt 0 ] && [ "$_tbw_soc" -le 0 ]; }; then
        _tbw_reason="Watchdog temperature unavailable"
    fi
    return 0
}

# The FE camera uses 5 s requests. No Binder, log or Java work in the thermal loop: a helper gets
# a short permission and qualifies the camera itself.
tb_camera_supported() {
    [ -f "${PRIORITY_JAR:-}" ] && [ -f "${PRIORITY_LAUNCH:-}" ] &&
        [ "$(getprop ro.product.device 2>/dev/null)" = r11s ] &&
        [ "$(getprop ro.build.version.incremental 2>/dev/null)" = S711BXXSHGZG1 ]
}

tb_camera_cool() {
    [ "$_tls_aux" = 1 ] && [ "$_tbw_bat" -gt 0 ] && [ "$_tbw_bat" -lt 40000 ] &&
        [ "$_tbw_soc" -gt 0 ] && [ "$_tbw_soc" -lt 80000 ] &&
        [ "$_tbw_skin" = 0 ] && [ ! -f "$TB_WARNING" ] &&
        [ ! -f "$TB_PAUSE" ] && [ ! -f "$TB_TRIP" ] &&
        tb_read_node "$POWER_SUPPLY_ROOT/battery/status" && [ "$TB_VALUE" = Discharging ] || return 1
    for _tcc_supply in ac usb pd wireless; do
        _tcc_node="$POWER_SUPPLY_ROOT/$_tcc_supply/online"
        [ -e "$_tcc_node" ] || continue
        tb_read_node "$_tcc_node" && [ "$TB_VALUE" = 0 ] || return 1
    done
}

tb_camera_tick() {
    [ "$_tbw_camera" = 1 ] || return 0
    if [ "$_tbw_helper" != 0 ] && ! kill -0 "$_tbw_helper" 2>/dev/null; then
        _tbw_helper=0
        rm -f "$_tbw_pulse"
    fi
    if [ "$_tbw_helper" = 0 ]; then
        # One probe per selector change, even if another cap happens to match a camera profile.
        tb_read_node "$UFCC_ROOT/cpufreq_max_limit" || return 0
        [ "$TB_VALUE" != "$_tbw_last_cap" ] || return 0
        case "$TB_VALUE" in
            768000|1152000|1344000|1920000|2208000|2515000) _tct_cap=$TB_VALUE ;;
            *) _tbw_last_cap=0; return 0 ;;
        esac
    fi
    if ! tb_camera_cool; then
        [ ! -e "$_tbw_pulse" ] || rm -f "$_tbw_pulse"
        return 0
    fi
    read -r _tct_time _ < /proc/uptime || return 0
    _tct_time=${_tct_time%%.*}
    printf '%s\n' "$_tct_time" > "$_tbw_pulse" || return 0
    [ "$_tbw_helper" = 0 ] || return 0
    # The child must not keep the charging backup pipe open.
    _tbw_last_cap=$_tct_cap
    (
        priority_payload_valid || exit 1
        exec sh "$PRIORITY_LAUNCH" com.mekki.exynos2200.worker.CameraCpuWorker \
            "$_tbw_boot" "$_tls_pid" "$_tbw_birth"
    ) 6>&- 8>&- </dev/null >> "$LOG" 2>/dev/null &
    _tbw_helper=$!
}

thermal_bypass_watchdog() {
    _tbw_boot=$1
    _tbw_bat_mc=${2:-48000}
    _tbw_soc_mc=${3:-100000}
    _tbw_cg=${4:-0}
    _tbw_cg_mc=${5:-43000}
    TB_EVENT_PACKAGE=${6:-}
    _tbw_cg_cooled=1
    _tbw_backup=0
    _tbw_backup_birth=0
    _tbw_next_bat=50000
    _tbw_next_soc=100000
    _tbw_sequence=0
    _tbw_skin=-1
    _tbw_skin_tick=0

    trap 'tb_watchdog_exit' EXIT
    trap 'exit 0' INT TERM HUP

    _tbw_err="$STATE_DIR/.thermal-watchdog-err.$$"
    if ! tb_enter_root_cgroup "$$"; then
        printf '%s\n' 'Watchdog could not enter the root cgroup.' > "$_tbw_err" 2>/dev/null || :
        exit 1
    fi
    _tbw_birth=$(priority_birth "$$") || {
        printf '%s\n' 'Watchdog could not read its process start time.' > "$_tbw_err" 2>/dev/null || :
        exit 1
    }
    printf '%s:%s\n' "$_tbw_boot" "$_tbw_birth" > "$STATE_DIR/.thermal-watchdog-ready.$$" || {
        printf '%s\n' 'Watchdog could not write its ready marker.' > "$_tbw_err" 2>/dev/null || :
        exit 1
    }
    _tbw_helper=0 _tbw_last_cap=0 _tbw_camera=0
    _tbw_pulse="$STATE_DIR/.camera-allow.$$.$_tbw_birth"
    tb_camera_supported && _tbw_camera=1
    tb_cache_soc_zones
    # Wait for the parent to publish PID and birth under the same lock.
    tb_lock_acquire || exit 1
    tb_lock_release
    if [ "$_tbw_cg" = 0 ]; then
        tb_start_handoff_watcher
    fi

    while :; do
        [ "$(boot_id)" = "$_tbw_boot" ] || exit 0
        tb_watchdog_config || exit 1

        _tbw_bat=$(tb_read_battery_mc)
        _tbw_soc=$(tb_read_soc_max_mc)
        if [ "$_tbw_cg" = 1 ]; then
            if [ "$_tbw_backup" = 0 ] && ! tb_start_charge_backup; then
                log_msg "Charging backup could not start. Restoring stock controls."
                exit 1
            fi
            if ! tb_watchdog_alive "$_tbw_backup" "$_tbw_backup_birth"; then
                log_msg "Charging backup exited. Restoring stock controls."
                exit 1
            fi
        fi
        # Beat before this tick's Binder read and any lock wait.
        tb_beat
        # Skin severity is slow to read: every fourth tick, or every tick while charging near the cutoff.
        _tbw_charging=0
        if [ "$_tbw_cg" = 1 ] && tb_wired_charger_online; then _tbw_charging=1; fi
        if [ "$_tbw_skin_tick" = 0 ] || [ "$_tbw_helper" != 0 ] ||
           { [ "$_tbw_charging" = 1 ] && { [ "$_tbw_skin" -lt 0 ] || [ "$_tbw_bat" -ge "$((_tbw_cg_mc - 3000))" ]; }; }; then
            _tbw_skin=$(tb_read_skin_status)
        fi
        _tbw_skin_tick=$(((_tbw_skin_tick + 1) % 4))
        tb_choose_trip
        if [ -n "$_tbw_reason" ]; then
            tb_lock_acquire || continue
            # An edit may have finished while we sampled or waited.
            tb_watchdog_config || { tb_lock_release; exit 1; }
            tb_choose_trip
            if [ -z "$_tbw_reason" ]; then tb_lock_release; continue; fi
            _tbw_restored=0
            tb_charging_guard_restore || _tbw_restored=1
            tb_restore_all_deterministic || _tbw_restored=1
            if [ "$_tbw_restored" != 0 ]; then
                tb_lock_release
                sleep 2
                continue
            fi
            tb_write_trip "$_tbw_boot" "$_tbw_reason" "$_tbw_bat" "$_tbw_soc"
            rm -f "$TB_STATE" "$TB_ORIG" 2>/dev/null || :
            tb_lock_release
            log_msg "thermal-bypass WATCHDOG TRIPPED: $_tbw_reason"
            tb_signal_app
            exit 0
        fi

        tb_warn_if_hotter
        tb_camera_tick || :

        if [ "$_tbw_cg" = 1 ]; then
            _tbw_chg_ok=0
            if tb_charge_allowed; then _tbw_chg_ok=1; fi
            # Lock only when the guard must change: apply writes only over Samsung's stock 0.
            _tbw_cg_change=0
            if [ "$_tbw_chg_ok" = 1 ]; then
                case "$(tb_read_lrp_test 2>/dev/null)" in ''|0) _tbw_cg_change=1 ;; esac
            elif [ -f "$TB_LRP" ]; then
                _tbw_cg_change=1
            fi
            if [ "$_tbw_cg_change" = 1 ]; then
                tb_lock_acquire || continue
                _tbw_sample_cutoff=$_tbw_cg_mc
                tb_watchdog_config || { tb_lock_release; exit 1; }
                if [ "$_tbw_sample_cutoff" != "$_tbw_cg_mc" ]; then
                    tb_lock_release
                    continue
                fi
                if [ "$_tbw_chg_ok" = 1 ]; then
                    if ! tb_charging_guard_apply; then
                        tb_charging_guard_restore || { tb_lock_release; exit 1; }
                    fi
                elif ! tb_charging_guard_restore; then
                    tb_lock_release
                    exit 1
                fi
                tb_lock_release
                tb_beat
            fi
        fi

        sleep 2
    done
}

tb_beat() {
    [ "$_tbw_backup" = 0 ] || printf '\n' >&6 || exit 1
}

tb_uptime_seconds() {
    read -r _tu_uptime _ < /proc/uptime || return 1
    printf '%s' "${_tu_uptime%%.*}"
}

# A queued action belongs to one watchdog and never affects the next session.
thermal_warning_action() {
    _twa_action=$1
    _twa_token=$2
    [ -n "$_twa_token" ] || return 1
    tb_lock_acquire || return 1
    if [ "$_twa_action" = stop ] && [ "$(tb_kv_get "$TB_PAUSE" TOKEN '')" = "$_twa_token" ] &&
       [ "$(tb_kv_get "$TB_PAUSE" BOOT '')" = "$(boot_id)" ]; then
        TB_EVENT_PACKAGE=$(tb_kv_get "$TB_PAUSE" EVENT_PACKAGE '')
        rm -f "$TB_PAUSE" || { tb_lock_release; return 1; }
    elif [ "${_twa_token%:*}" = "$(tb_session)" ] &&
         [ "$(tb_kv_get "$TB_STATE" BOOT '')" = "$(boot_id)" ] &&
         [ "$(tb_kv_get "$TB_WARNING" TOKEN '')" = "$_twa_token" ]; then
        TB_EVENT_PACKAGE=$(tb_kv_get "$TB_STATE" EVENT_PACKAGE '')
        if [ "$_twa_action" = pause ]; then
            _twa_now=$(tb_uptime_seconds) || { tb_lock_release; return 1; }
            { cat "$TB_STATE" && printf 'TOKEN=%s\nDUE=%s\n' "$_twa_token" "$((_twa_now + 900))"; } \
                > "$TB_PAUSE.tmp.$$" || { tb_lock_release; return 1; }
        fi
        tb_restore_locked || { rm -f "$TB_PAUSE.tmp.$$"; tb_lock_release; return 1; }
        if [ "$_twa_action" = pause ]; then
            mv -f "$TB_PAUSE.tmp.$$" "$TB_PAUSE" || { tb_lock_release; return 1; }
            _twa_ctl=${EXYNOS_PERF_CTL:-$0}
            if [ -n "$TB_SETSID" ] && command -v "$TB_SETSID" >/dev/null 2>&1; then
                nohup "$TB_SETSID" /system/bin/sh "$_twa_ctl" thermal-bypass wait-pause "$_twa_token" \
                    8>&- </dev/null >/dev/null 2>&1 &
            else
                nohup /system/bin/sh "$_twa_ctl" thermal-bypass wait-pause "$_twa_token" \
                    8>&- </dev/null >/dev/null 2>&1 &
            fi
        fi
    else
        tb_lock_release
        echo 'This thermal warning has expired.' >&2
        return 1
    fi
    if [ "$_twa_action" = stop ]; then
        tb_write_trip "$(boot_id)" "You stopped thermal bypass." 0 0
    fi
    thermal_bypass_status
    tb_lock_release
    tb_signal_app
}

tb_pause_current() {
    [ "$(tb_kv_get "$TB_PAUSE" TOKEN '')" = "$1" ] &&
        [ "$(tb_kv_get "$TB_PAUSE" BOOT '')" = "$(boot_id)" ]
}

tb_resume_due() {
    tb_lock_acquire || return 1
    if ! tb_pause_current "$1" || [ -e "$TB_STATE" ] ||
       [ "$(tb_uptime_seconds)" -lt "$(tb_kv_get "$TB_PAUSE" DUE 0)" ]; then
        tb_lock_release
        return 0
    fi
    TB_EVENT_PACKAGE=$(tb_kv_get "$TB_PAUSE" EVENT_PACKAGE '')
    _tr_bat=$(tb_read_battery_mc)
    _tr_chip=$(tb_read_soc_max_mc)
    _tr_skin=$(tb_read_skin_status)
    _tr_bat_limit=$(tb_kv_get "$TB_PAUSE" BAT_LIMIT_C 0)
    _tr_soc_limit=$(tb_kv_get "$TB_PAUSE" SOC_LIMIT_C 0)
    if [ "$_tr_bat" -le 0 ] || [ "$_tr_chip" -le 0 ] || [ "$_tr_skin" -lt 0 ]; then
        _tr_reason='The pause ended. A temperature reading was unavailable, so thermal bypass stayed off.'
    elif ! tb_cool_for_resume "$_tr_bat" "$_tr_chip" "$_tr_skin" "$_tr_bat_limit" "$_tr_soc_limit"; then
        _tr_reason="The pause ended. The phone was still hot (battery $(tb_degrees "$_tr_bat")°C, chip $(tb_degrees "$_tr_chip")°C). Thermal bypass stayed off."
    else
        set --
        for _tr_key in CPU_TMU GPU_TMU AUX_TMU DIRECT_LIMITS WATCHDOG BAT_LIMIT_C SOC_LIMIT_C CHARGING_GUARD CHARGE_BAT_MAX_C EVENT_PACKAGE; do
            set -- "$@" "$(tb_kv_get "$TB_PAUSE" "$_tr_key" 0)"
        done
        tb_apply_locked "$@"
        _tr_rc=$?
        tb_signal_app
        return "$_tr_rc"
    fi
    tb_write_trip "$(boot_id)" "$_tr_reason" "$_tr_bat" "$_tr_chip" && rm -f "$TB_PAUSE"
    tb_lock_release
    tb_signal_app
}

tb_wait_pause() {
    # The timer runs as root while Android restricts the app. Uptime includes suspend.
    tb_enter_root_cgroup "$$" || :
    while tb_pause_current "$1"; do
        _twp_left=$(($(tb_kv_get "$TB_PAUSE" DUE 0) - $(tb_uptime_seconds)))
        [ "$_twp_left" -gt 0 ] || { tb_resume_due "$1"; return; }
        [ "$_twp_left" -le 15 ] || _twp_left=15
        sleep "$_twp_left"
    done
}

# Reload only the watchdog seen during the module exchange. A newer state wins.
tb_reload_watchdog() {
    tb_lock_acquire || return 1
    if [ "$1" != "$(boot_id)" ] || [ "$(tb_kv_get "$TB_STATE" BOOT '')" != "$1" ] ||
       [ "$(tb_kv_get "$TB_STATE" WATCHDOG_PID 0)" != "$2" ] ||
       [ "$(tb_kv_get "$TB_STATE" WATCHDOG 0)" != 1 ]; then
        tb_lock_release
        return 0
    fi
    if ! tb_watchdog_alive "$2" "$(tb_kv_get "$TB_STATE" WATCHDOG_BIRTH 0)"; then
        tb_lock_release
        thermal_bypass_reconcile
        return 1
    fi
    _trw_package=$(tb_kv_get "$TB_STATE" EVENT_PACKAGE "$3")
    set --
    for _trw_key in CPU_TMU GPU_TMU AUX_TMU DIRECT_LIMITS WATCHDOG BAT_LIMIT_C SOC_LIMIT_C CHARGING_GUARD CHARGE_BAT_MAX_C; do
        set -- "$@" "$(tb_kv_get "$TB_STATE" "$_trw_key" 0)"
    done
    _trw_reload=1
    tb_apply_locked "$@" "$_trw_package"
}

thermal_bypass_main() {
    case "${1:-status}" in
        status) thermal_bypass_status ;;
        charge-backup) shift; [ "$#" = 3 ] && tb_charge_backup "$@" ;;
        handoff-watcher) shift; [ "$#" = 3 ] && tb_handoff_watcher "$@" ;;
        framework-takeover) thermal_bypass_framework_takeover ;;
        reload-watchdog) shift; [ "$#" = 3 ] && tb_reload_watchdog "$@" ;;
        pause|stop) [ "$#" = 2 ] && thermal_warning_action "$1" "$2" ;;
        wait-pause) [ "$#" = 2 ] && tb_wait_pause "$2" ;;
        limits) shift; thermal_bypass_limits "$@" ;;
        apply) shift; thermal_bypass_apply "$@" ;;
        restore) shift; thermal_bypass_restore "$@" ;;
        reconcile) thermal_bypass_reconcile ;;
        *) say 'Usage: exynos2200-perfctl thermal-bypass {status|limits|apply|restore|reconcile}' >&2; exit 2 ;;
    esac
}
