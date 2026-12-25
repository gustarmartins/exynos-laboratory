# Samsung's refresh-only power saving option, detected by its settings keys.
display_power_supported() {
    case "$(getprop ro.product.manufacturer)" in
        [Ss][Aa][Mm][Ss][Uu][Nn][Gg]) ;;
        *) return 1 ;;
    esac
    [ "$(display_binder_read timeout 2 am get-current-user)" = 0 ]
}
display_power_read() {
    _dpr_g=$({ display_binder_read timeout 3 settings --user 0 list global && printf '\nEXYNOS_READ_OK\n'; } | awk -F= '
      $0=="EXYNOS_READ_OK" {ok=1}
      $1=="low_power" || $1=="psm_refresh_rate_tag" || $1=="pms_settings_refresh_rate_enabled" ||
      $1=="sem_power_mode_refresh_rate" || $1=="y_power_mode_state" {v[$1]=$2}
      END {if(!ok) exit 1; printf "%s|%s|%s|%s|%s",(v["low_power"]!=""?v["low_power"]:"null"),(v["psm_refresh_rate_tag"]!=""?v["psm_refresh_rate_tag"]:"null"),(v["pms_settings_refresh_rate_enabled"]!=""?v["pms_settings_refresh_rate_enabled"]:"null"),(v["sem_power_mode_refresh_rate"]!=""?v["sem_power_mode_refresh_rate"]:"null"),(v["y_power_mode_state"]!=""?v["y_power_mode_state"]:"null")}') || return 1
    _dpr_s=$({ display_binder_read timeout 3 settings --user 0 list secure && printf '\nEXYNOS_READ_OK\n'; } | awk -F= '
      $0=="EXYNOS_READ_OK" {ok=1}
      $1=="refresh_rate_mode" || $1=="pms_override_refresh_rate_mode" || $1=="sem_power_mode_ebs_option" {v[$1]=$2}
      END {if(!ok) exit 1; printf "%s|%s|%s",(v["refresh_rate_mode"]!=""?v["refresh_rate_mode"]:"null"),(v["pms_override_refresh_rate_mode"]!=""?v["pms_override_refresh_rate_mode"]:"null"),(v["sem_power_mode_ebs_option"]!=""?v["sem_power_mode_ebs_option"]:"null")}') || return 1
    DISPLAY_POWER_VALUE=$_dpr_g'|'$_dpr_s
    display_power_parse "$DISPLAY_POWER_VALUE" || return 1
    DISPLAY_POWER_HASH=$(display_sha "$(boot_id)|$DISPLAY_POWER_VALUE")
}
display_power_parse() {
    IFS='|' read -r DP_LOW DP_TAG DP_FLAG DP_TUPLE DP_STATE DP_MODE DP_OVERRIDE DP_EBS _dp_extra <<DP_VALUE
$1
DP_VALUE
    [ -z "$_dp_extra" ] || return 1
    case "$DP_LOW:$DP_FLAG:$DP_MODE" in [01]:[01]:[012]) ;; *) return 1 ;; esac
    case "$DP_TAG" in null|-1|0|1) ;; *) return 1 ;; esac
    case "$DP_STATE" in null|-1|0|1) ;; *) return 1 ;; esac
    case "$DP_OVERRIDE" in null|-1|0|1|2) ;; *) return 1 ;; esac
    case "$DP_EBS" in null|0|1) ;; *) return 1 ;; esac
    printf '%s\n' "$DP_TUPLE" | awk -F, 'NF==4 {ok=1; for(i=1;i<=4;i++) if($i !~ /^(-1|[012])$/) ok=0} END{exit !ok}' || return 1
}
display_power_pack() { printf '%s|%s|%s|%s|%s|%s|%s|%s' "$DP_LOW" "$DP_TAG" "$DP_FLAG" "$DP_TUPLE" "$DP_STATE" "$DP_MODE" "$DP_OVERRIDE" "$DP_EBS"; }
display_power_target() {
    # Leave every other power saving option alone.
    [ "$DP_EBS" != 1 ] || return 1
    case "$1" in allow) DP_TAG=0 ;; limit) DP_TAG=1 ;; *) return 1 ;; esac
    if [ "$DP_LOW" = 1 ]; then
        if [ "$1" = allow ] && [ "$DP_FLAG" = 1 ]; then
            _dpt_restore=${DP_TUPLE##*,}
            case "$_dpt_restore" in 0|1|2) ;; *) return 1 ;; esac
            [ "$DP_MODE" = 0 ] && [ "$DP_OVERRIDE" = "$_dpt_restore" ] || return 1
            DP_MODE=$_dpt_restore; DP_OVERRIDE=-1; DP_FLAG=0; DP_STATE=0
        elif [ "$1" = limit ] && [ "$DP_FLAG" = 0 ]; then
            DP_TUPLE=${DP_TUPLE%,*},$DP_MODE
            DP_OVERRIDE=$DP_MODE; DP_MODE=0; DP_FLAG=1; DP_STATE=1
        fi
    elif [ "$DP_FLAG" != 0 ]; then return 1
    fi
    DISPLAY_POWER_TARGET=$(display_power_pack)
}
display_power_write_key() {
    if [ "$3" = null ]; then _dpw_output=$(timeout 3 settings --user 0 delete "$1" "$2" </dev/null 2>&1)
    else _dpw_output=$(timeout 3 settings --user 0 put "$1" "$2" "$3" </dev/null 2>&1); fi
}
display_power_fields() {
    display_power_parse "$1" || return 1
    # Same write order as Device Care, which Samsung's observers expect.
    printf '%s\n' "global psm_refresh_rate_tag $DP_TAG" "global sem_power_mode_refresh_rate $DP_TUPLE"
    if [ "$DP_FLAG" = 0 ]; then
        printf '%s\n' "secure refresh_rate_mode $DP_MODE" "global pms_settings_refresh_rate_enabled $DP_FLAG" \
            "secure pms_override_refresh_rate_mode $DP_OVERRIDE"
    else
        printf '%s\n' "secure pms_override_refresh_rate_mode $DP_OVERRIDE" "secure refresh_rate_mode $DP_MODE" \
            "global pms_settings_refresh_rate_enabled $DP_FLAG"
    fi
    printf '%s\n' "global y_power_mode_state $DP_STATE"
}
display_power_change() {
    _dpc_expected=$1; _dpc_target=$2
    display_power_fields "$1" > "$TX/display-power-before-fields" || return 1
    display_power_fields "$2" > "$TX/display-power-target-fields" || return 1
    while read -r _dpc_scope _dpc_key _dpc_want; do
        _dpc_was=$(awk -v k="$_dpc_key" '$2==k {print $3}' "$TX/display-power-before-fields")
        [ "$_dpc_want" != "$_dpc_was" ] || continue
        display_power_read && [ "$DISPLAY_POWER_VALUE" = "$_dpc_expected" ] || return 1
        display_power_write_key "$_dpc_scope" "$_dpc_key" "$_dpc_want" || return 1
        printf '%s %s %s %s\n' "$_dpc_scope" "$_dpc_key" "$_dpc_was" "$_dpc_want" >> "$TX/display-power-written"
        display_power_parse "$_dpc_expected" || return 1
        case "$_dpc_key" in
            sem_power_mode_refresh_rate) DP_TUPLE=$_dpc_want ;; pms_override_refresh_rate_mode) DP_OVERRIDE=$_dpc_want ;;
            refresh_rate_mode) DP_MODE=$_dpc_want ;; pms_settings_refresh_rate_enabled) DP_FLAG=$_dpc_want ;;
            y_power_mode_state) DP_STATE=$_dpc_want ;; psm_refresh_rate_tag) DP_TAG=$_dpc_want ;;
        esac
        _dpc_expected=$(display_power_pack)
    done < "$TX/display-power-target-fields"
    display_power_read && [ "$DISPLAY_POWER_VALUE" = "$_dpc_target" ]
}
display_power_rollback() {
    _dprb_before=$1; _dprb_want=$2
    display_power_read || return 1
    _dprb_current=$DISPLAY_POWER_VALUE
    printf '%s\n%s\n%s\n' "$_dprb_before" "$_dprb_want" "$_dprb_current" | awk -F'|' '
      NR==1 {for(i=1;i<=8;i++) b[i]=$i}
      NR==2 {for(i=1;i<=8;i++) w[i]=$i}
      NR==3 {for(i=1;i<=8;i++) if($i!=b[i] && $i!=w[i]) exit 1; if($1!=b[1] || $8!=b[8]) exit 1}' || return 1
    display_power_change "$_dprb_current" "$_dprb_before"
}
display_power_validate() {
    [ "$#" = 4 ] && [ "$1" = display-power ] || return 1
    case "$2" in allow|limit|system) ;; *) return 1 ;; esac
    display_hash_valid "$3" && display_hash_valid "$4" || return 1
    display_power_supported && display_discover && display_power_read || return 1
    [ "$3" = "$DISPLAY_CAP_HASH" ] && [ "$4" = "$DISPLAY_POWER_HASH" ] && [ "$DP_EBS" != 1 ]
}
display_power_apply() {
    _dpa_choice=$2
    display_power_validate "$@" || return 1
    _dpa_before=$DISPLAY_POWER_VALUE; _dpa_id=$DISPLAY_ID
    _dpa_original_choice=$(managed_get DISPLAY_POWER_SELECTED system)
    _dpa_base=$(managed_get DISPLAY_POWER_BASE '')
    _dpa_last=$(managed_get DISPLAY_POWER_LAST '')
    _dpa_original_base=$_dpa_base
    _dpa_owned=$(managed_get DISPLAY_POWER_OWNED 0)
    _dpa_identity=$(managed_get DISPLAY_POWER_ID '')
    if [ "$_dpa_choice" = system ]; then
        if [ "$_dpa_owned" != 1 ] || [ "$_dpa_identity" != "$_dpa_id" ] || [ "$_dpa_last" != "$_dpa_before" ]; then
            managed_set_policy DISPLAY_POWER_OWNED 0 DISPLAY_POWER_SELECTED system || return 1
            MANAGED_SUCCESS_MESSAGE='Override released; newer system settings preserved.'
            printf 'EXTERNAL_OR_CONTEXT_CHANGE_PRESERVED\n' > "$TX/display-power-readback"
            return 0
        fi
        display_power_parse "$_dpa_base" || return 1
        DISPLAY_POWER_TARGET=$_dpa_base
    else
        display_power_target "$_dpa_choice" || return 1
        if [ "$_dpa_owned" != 1 ] || [ "$_dpa_identity" != "$_dpa_id" ] || [ "$_dpa_last" != "$_dpa_before" ]; then _dpa_base=$_dpa_before; fi
    fi
    _dpa_want=$DISPLAY_POWER_TARGET
    printf '%s\n' "before=$_dpa_before" "target=$_dpa_want" > "$TX/display-power-intent"
    managed_sync "$TX/display-power-intent" "$TX" || return 1
    managed_set_policy DISPLAY_POWER_ID "$_dpa_id" DISPLAY_POWER_BASE "$_dpa_base" DISPLAY_POWER_LAST "$_dpa_want" \
        DISPLAY_POWER_OWNED 1 DISPLAY_POWER_SELECTED "$_dpa_choice" || return 1
    if ! display_power_change "$_dpa_before" "$_dpa_want"; then
        if display_power_rollback "$_dpa_before" "$_dpa_want"; then
            managed_set_policy DISPLAY_POWER_ID "$_dpa_identity" DISPLAY_POWER_BASE "$_dpa_original_base" \
                DISPLAY_POWER_LAST "$_dpa_last" DISPLAY_POWER_OWNED "$_dpa_owned" DISPLAY_POWER_SELECTED "$_dpa_original_choice" || return 1
            printf 'FAILED_RESTORED\n' > "$TX/display-power-readback"
        else printf 'PARTIAL_OR_CHANGED_READBACK\n' > "$TX/display-power-readback"
        fi
        return 1
    fi
    sleep 0.2
    display_power_read && [ "$DISPLAY_POWER_VALUE" = "$_dpa_want" ] || return 1
    if [ "$_dpa_choice" = system ]; then _dpa_owned=0; else _dpa_owned=1; fi
    managed_set_policy DISPLAY_POWER_OWNED "$_dpa_owned" || return 1
    printf 'VERIFIED\n' > "$TX/display-power-readback"
}
display_power_json() {
    if ! display_power_supported; then printf 'null'; return; fi
    if ! display_power_read; then printf '{"supported":true,"available":false}'; return; fi
    _dpj_choice=$(managed_get DISPLAY_POWER_SELECTED system)
    case "$_dpj_choice" in system|allow|limit) ;; *) _dpj_choice=system ;; esac
    _dpj_ebs=$DP_EBS; [ "$_dpj_ebs" != null ] || _dpj_ebs=0
    _dpj_available=true; [ "$DP_EBS" != 1 ] || _dpj_available=false
    printf '{"supported":true,"available":%s,"hash":"%s","low_power":%s,"limited":%s,"tag":"%s","selected":"%s","ebs":%s}' \
        "$_dpj_available" "$DISPLAY_POWER_HASH" "$DP_LOW" "$DP_FLAG" "$DP_TAG" "$_dpj_choice" "$_dpj_ebs"
}
