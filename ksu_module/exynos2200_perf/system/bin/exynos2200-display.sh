# Sourced by exynos2200-perfctl.
DISPLAY_AWK=${0%/*}/exynos2200-display-modes.awk

display_binder_read() {
    _dbr_output=$("$@" </dev/null 2>&1)
    _dbr_rc=$?
    printf '%s\n' "$_dbr_output"
    return "$_dbr_rc"
}

display_sha() { printf '%s' "$1" | sha256sum | cut -d ' ' -f 1; }
display_hash_valid() {
    [ "${#1}" = 64 ] || return 1
    case "$1" in *[!0-9a-f]*) return 1 ;; esac
}
display_discover() {
    _dd_tmp=$(mktemp "$STATE_DIR/.display.XXXXXXXX") || return 1
    _dd_rc=1
    if display_binder_read timeout 3 cmd display get-displays --type internal > "$_dd_tmp" &&
       [ "$(stat -c %s "$_dd_tmp")" -le 262144 ]; then
        DISPLAY_RECORDS=$(awk -v source=logical -v format=records -f "$DISPLAY_AWK" "$_dd_tmp")
        _dd_rc=$?
    fi
    if [ "$_dd_rc" != 0 ]; then
        if display_binder_read timeout 6 dumpsys display > "$_dd_tmp" &&
           [ "$(stat -c %s "$_dd_tmp")" -le 2097152 ]; then
            DISPLAY_RECORDS=$(awk -v format=records -f "$DISPLAY_AWK" "$_dd_tmp")
            _dd_rc=$?
        else _dd_rc=1
        fi
    fi
    rm -f "$_dd_tmp"
    [ "$_dd_rc" = 0 ] || return 1
    DISPLAY_ID=${DISPLAY_RECORDS%%
*}
    DISPLAY_ID=${DISPLAY_ID#DISPLAY_ID=}
    [ -n "$DISPLAY_ID" ] || return 1
    DISPLAY_CAP_HASH=$(display_sha "$(boot_id)|$DISPLAY_RECORDS")
}
display_preferred() {
    _dp_raw=$(display_binder_read timeout 3 cmd display get-user-preferred-display-mode 0) || return 1
    [ "${#_dp_raw}" -le 256 ] || return 1
    case "$_dp_raw" in
        'User preferred display mode: null'|'User preferred display mode: -1 -1 0.0')
            DISPLAY_PREFERRED=system ;;
        'User preferred display mode: '*)
            _dp_fields=${_dp_raw#User preferred display mode: }
            set -- $_dp_fields
            [ "$#" = 3 ] || return 1
            for _dp_size in "$1" "$2"; do
                case "$_dp_size" in -1) ;; ''|*[!0-9]*) return 1 ;; esac
            done
            printf '%s\n' "$3" | awk '$0 ~ /^[0-9]+(\.[0-9]+)?$/ {ok=1} END {exit !ok}' || return 1
            DISPLAY_PREFERRED="$1|$2|$3" ;;
        *) return 1 ;;
    esac
    display_range_read || return 1
    DISPLAY_PRIOR_HASH=$(display_sha "$DISPLAY_PREFERRED|$DISPLAY_RANGE_MIN|$DISPLAY_RANGE_PEAK")
}
display_active() {
    _dac_raw=$(display_binder_read timeout 3 cmd display get-active-mode 0) || return 1
    DISPLAY_ACTIVE=$(printf '%s\n' "$_dac_raw" | awk '
      /^  Mode ID: [1-9][0-9]*, Resolution: [1-9][0-9]*x[1-9][0-9]*, Refresh Rate: +[0-9]+(\.[0-9]+)? Hz$/ {
        gsub(/,|x/, " "); n++; value=$3 "|" $5 "|" $6 "|" $9; valid=($9+0>0)
      }
      END {if(n==1 && valid) print value; else exit 2}') || return 1
    IFS='|' read -r DISPLAY_ACTIVE_MODE DISPLAY_WIDTH DISPLAY_HEIGHT DISPLAY_RATE <<DISPLAY_ACTIVE_VALUE
$DISPLAY_ACTIVE
DISPLAY_ACTIVE_VALUE
}
display_saved() {
    managed_read DISPLAY_SELECTED system; DISPLAY_SELECTION=$MANAGED_VALUE
    managed_read DISPLAY_OWNED 0; DISPLAY_OWNED=$MANAGED_VALUE
    managed_read DISPLAY_ID ''; DISPLAY_SELECTION_ID=$MANAGED_VALUE
    managed_read DISPLAY_LAST system; DISPLAY_REQUESTED=$MANAGED_VALUE
    case "$DISPLAY_SELECTION" in system) ;; ''|*[!0-9]*) return 1 ;; esac
    case "$DISPLAY_OWNED" in 0|1) ;; *) return 1 ;; esac
    case "$DISPLAY_SELECTION_ID" in *[!A-Za-z0-9_:.-]*) return 1 ;; esac
    printf '%s\n' "$DISPLAY_REQUESTED" | awk '$0=="system" || $0 ~ /^(-1|[0-9]+)\|(-1|[0-9]+)\|[0-9]+(\.[0-9]+)?$/ {ok=1} END {exit !ok}' || return 1
}
display_panel_json() {
    _dpj_hz=''
    _dpj_probe=${0%/*}/exynos2200-power-probe
    [ -x "$_dpj_probe" ] || _dpj_probe=/data/adb/modules/exynos2200_perf/system/bin/exynos2200-power-probe
    if [ -x "$_dpj_probe" ]; then
        _dpj_out=$("$_dpj_probe" --once --sections 40 </dev/null 2>/dev/null)
        _dpj_disp=$(printf '%s\n' "$_dpj_out" | awk -F'|' '
          /^DISP\|/ {
            seen=1; hz=""; act=""
            for (i=2; i<=NF; i++) {
              if ($i ~ /^panel_hz=[0-9]+$/) hz=substr($i, 10)
              else if ($i ~ /^active=[01]$/) act=substr($i, 8)
            }
            if (act == "0") { print "null"; exit }
            if (hz != "" && hz+0 >= 1 && hz+0 <= 1000) { print hz; exit }
            print "null"; exit
          }
          END { if (!seen) exit 1 }')
        if [ $? -eq 0 ] && [ -n "$_dpj_disp" ]; then
            printf '%s' "$_dpj_disp"
            return 0
        fi
    fi
    [ -r /sys/class/lcd/panel/vrr ] && read -r _dpj_hz _dpj_flags < /sys/class/lcd/panel/vrr
    case "$_dpj_hz" in ''|*[!0-9]*|0*) printf 'null' ;; *) printf '%s' "$_dpj_hz" ;; esac
}
display_observe() {
    display_preferred && display_active && display_saved || return 1
    printf '{"schema":1,"boot":"%s","prior_hash":"%s","preferred":"%s","active":{"id":%s,"width":%s,"height":%s,"rate_hz":%s},"selected":"%s","owned":%s,"selection_identity":"%s","requested":"%s"' \
        "$(boot_id)" "$DISPLAY_PRIOR_HASH" "$DISPLAY_PREFERRED" "$DISPLAY_ACTIVE_MODE" "$DISPLAY_WIDTH" "$DISPLAY_HEIGHT" "$DISPLAY_RATE" "$DISPLAY_SELECTION" "$DISPLAY_OWNED" "$DISPLAY_SELECTION_ID" "$DISPLAY_REQUESTED"
    printf ',"panel_rate_hz":'; display_panel_json
    printf ',"power":'; display_power_json; printf '}\n'
}
display_find_mode() {
    DISPLAY_MODE=$(printf '%s\n' "$DISPLAY_RECORDS" | awk -F '|' -v id="$1" '$1==id {n++; value=$2 "|" $3 "|" $4} END {if(n==1) print value; else exit 2}')
}
display_write_preferred() {
    if [ "$1" = system ]; then
        _dwp_result=$(timeout 3 cmd display clear-user-preferred-display-mode 0 </dev/null 2>&1)
    else
        _dwp_value=$1
        IFS='|' read -r _dwp_width _dwp_height _dwp_rate _dwp_extra <<DISPLAY_VALUE
$_dwp_value
DISPLAY_VALUE
        [ -n "$_dwp_width" ] && [ -n "$_dwp_height" ] && [ -n "$_dwp_rate" ] && [ -z "$_dwp_extra" ] || return 1
        _dwp_result=$(timeout 3 cmd display set-user-preferred-display-mode "$_dwp_width" "$_dwp_height" "$_dwp_rate" 0 true </dev/null 2>&1)
    fi
}
display_validate() {
    [ "$#" = 4 ] && [ "$1" = display-mode ] || return 1
    case "$2" in system) ;; ''|*[!0-9]*) return 1 ;; esac
    display_hash_valid "$3" && display_hash_valid "$4" || return 1
    display_discover && display_preferred || return 1
    [ "$DISPLAY_CAP_HASH" = "$3" ] && [ "$DISPLAY_PRIOR_HASH" = "$4" ] || return 1
    if [ "$2" != system ]; then
        display_find_mode "$2" && display_active || return 1
        case "$DISPLAY_MODE" in "$DISPLAY_WIDTH|$DISPLAY_HEIGHT|"*) ;; *) return 1 ;; esac
    fi
}
display_apply_preference() {
    _da_choice=$2; _da_cap=$3; _da_prior=$4
    display_validate "$@" || return 1
    _da_before=$DISPLAY_PREFERRED; _da_id=$DISPLAY_ID
    _da_owned=$(managed_get DISPLAY_OWNED 0)
    _da_last=$(managed_get DISPLAY_LAST '')
    _da_previous=$(managed_get DISPLAY_PREVIOUS "$_da_last")
    _da_base=$(managed_get DISPLAY_BASE '')
    _da_saved_id=$(managed_get DISPLAY_ID '')
    if [ "$_da_choice" = system ]; then
        if [ "$_da_owned" != 1 ] || [ "$_da_saved_id" != "$_da_id" ] || { [ "$_da_last" != "$_da_before" ] && [ "$_da_previous" != "$_da_before" ]; }; then
            managed_set_policy DISPLAY_OWNED 0 DISPLAY_SELECTED system || return 1
            MANAGED_SUCCESS_MESSAGE='Display request released; newer system selection preserved.'
            printf 'EXTERNAL_SELECTION_PRESERVED\n' > "$TX/display-readback"
            return 0
        fi
        [ -n "$_da_base" ] || return 1
        _da_want=$_da_base
    else
        _da_want=$DISPLAY_MODE
        if [ "$_da_owned" != 1 ] || [ "$_da_saved_id" != "$_da_id" ] || { [ "$_da_last" != "$_da_before" ] && [ "$_da_previous" != "$_da_before" ]; }; then
            _da_base=$_da_before
        fi
    fi
    printf '%s\n' "identity=$_da_id" "before=$_da_before" "requested=$_da_want" > "$TX/display-intent"
    managed_sync "$TX/display-intent" "$TX" || return 1
    display_preferred && [ "$DISPLAY_PREFERRED" = "$_da_before" ] || return 1
    managed_set_policy DISPLAY_ID "$_da_id" DISPLAY_BASE "$_da_base" DISPLAY_LAST "$_da_want" \
        DISPLAY_OWNED 1 DISPLAY_SELECTED "$_da_choice" DISPLAY_PREVIOUS "$_da_before" || return 1
    display_write_preferred "$_da_want" || return 1
    display_preferred || return 1
    printf 'immediate=%s\n' "$DISPLAY_PREFERRED" > "$TX/display-readback"
    [ "$DISPLAY_PREFERRED" = "$_da_want" ] || return 1
    sleep 0.2
    display_preferred || return 1
    printf 'delayed=%s\n' "$DISPLAY_PREFERRED" >> "$TX/display-readback"
    [ "$DISPLAY_PREFERRED" = "$_da_want" ] || return 1
    if [ "$_da_choice" = system ]; then _da_owned=0; else _da_owned=1; fi
    managed_set_policy DISPLAY_ID "$_da_id" DISPLAY_BASE "$_da_base" DISPLAY_LAST "$_da_want" \
        DISPLAY_OWNED "$_da_owned" DISPLAY_SELECTED "$_da_choice" DISPLAY_PREVIOUS "$_da_want" || return 1
}
display_state() {
    display_discover && display_preferred && display_active && display_saved || return 1
    printf '{"schema":1,"boot":"%s","capability_hash":"%s","prior_hash":"%s","physical":' \
        "$(boot_id)" "$DISPLAY_CAP_HASH" "$DISPLAY_PRIOR_HASH"
    _ds_tmp=$(mktemp "$STATE_DIR/.display-json.XXXXXXXX") || return 1
    printf '%s\n' "$DISPLAY_RECORDS" | awk -F '|' '
      NR==1 {sub(/^DISPLAY_ID=/, ""); id=$0; next}
      NF==4 {if(n++) modes=modes ","; modes=modes "{\"id\":" $1 ",\"width\":" $2 ",\"height\":" $3 ",\"rate_hz\":" $4 "}"}
      END {printf "{\"identity\":\"%s\",\"modes\":[%s]}",id,modes}' > "$_ds_tmp" || { rm -f "$_ds_tmp"; return 1; }
    cat "$_ds_tmp"; rm -f "$_ds_tmp"
    printf ',"preferred":"%s","selected":"%s","owned":%s,"selection_identity":"%s","requested":"%s"' \
        "$DISPLAY_PREFERRED" "$DISPLAY_SELECTION" "$DISPLAY_OWNED" "$DISPLAY_SELECTION_ID" "$DISPLAY_REQUESTED"
    printf ',"active":{"id":%s,"width":%s,"height":%s,"rate_hz":%s}' \
        "$DISPLAY_ACTIVE_MODE" "$DISPLAY_WIDTH" "$DISPLAY_HEIGHT" "$DISPLAY_RATE"
    printf ',"panel_rate_hz":'; display_panel_json
    printf ',"power":'; display_power_json; printf '}\n'
}

# On Samsung a user-preferred mode does not lock the rate. Also hold the framework min/peak votes
# and release each only if nobody changed it since.
display_rate_valid() {
    case "$1" in null|Infinity|-Infinity) return 0 ;; esac
    printf '%s\n' "$1" | awk '$0 ~ /^[0-9]+(\.[0-9]+)?$/ {ok=1} END {exit !ok}'
}
display_range_read() {
    DISPLAY_RANGE_MIN=$(timeout 3 settings --user 0 get system min_refresh_rate </dev/null 2>&1) || return 1
    DISPLAY_RANGE_PEAK=$(timeout 3 settings --user 0 get system peak_refresh_rate </dev/null 2>&1) || return 1
    display_rate_valid "$DISPLAY_RANGE_MIN" && display_rate_valid "$DISPLAY_RANGE_PEAK"
}
display_range_write() {
    display_rate_valid "$2" || return 1
    case "$1" in min_refresh_rate|peak_refresh_rate) ;; *) return 1 ;; esac
    if [ "$2" = null ]; then _drw_reply=$(timeout 3 settings --user 0 delete system "$1" </dev/null 2>&1)
    else _drw_reply=$(timeout 3 settings --user 0 put system "$1" "$2" </dev/null 2>&1); fi
}
display_range_effect() {
    _dre_expected_min=$1; _dre_expected_peak=$2; _dre_want_min=$3; _dre_want_peak=$4
    _dre_order='peak_refresh_rate min_refresh_rate'
    if [ "$_dre_want_peak" != null ] && [ "$_dre_expected_min" != null ] &&
       awk -v peak="$_dre_want_peak" -v floor="$_dre_expected_min" 'BEGIN {exit !(peak+0<floor+0)}'; then
        _dre_order='min_refresh_rate peak_refresh_rate'
    fi
    for _dre_key in $_dre_order; do
        display_range_read || return 1
        [ "$DISPLAY_RANGE_MIN" = "$_dre_expected_min" ] && [ "$DISPLAY_RANGE_PEAK" = "$_dre_expected_peak" ] || return 1
        if [ "$_dre_key" = min_refresh_rate ]; then _dre_now=$_dre_expected_min; _dre_want=$_dre_want_min
        else _dre_now=$_dre_expected_peak; _dre_want=$_dre_want_peak; fi
        [ "$_dre_now" != "$_dre_want" ] || continue
        display_range_write "$_dre_key" "$_dre_want" || return 1
        printf '%s %s %s\n' "$_dre_key" "$_dre_now" "$_dre_want" >> "$TX/display-range-written"
        if [ "$_dre_key" = min_refresh_rate ]; then _dre_expected_min=$_dre_want; else _dre_expected_peak=$_dre_want; fi
    done
    sleep 0.2
    display_range_read && [ "$DISPLAY_RANGE_MIN" = "$_dre_want_min" ] && [ "$DISPLAY_RANGE_PEAK" = "$_dre_want_peak" ]
}
display_apply() {
    _dra_choice=$2
    display_validate "$@" || return 1
    _dra_min=$DISPLAY_RANGE_MIN; _dra_peak=$DISPLAY_RANGE_PEAK; _dra_id=$DISPLAY_ID
    _dra_owned=$(managed_get DISPLAY_RANGE_OWNED 0)
    _dra_saved_id=$(managed_get DISPLAY_RANGE_ID '')
    _dra_own_min=$(managed_get DISPLAY_RANGE_OWN_MIN "$_dra_owned"); _dra_own_peak=$(managed_get DISPLAY_RANGE_OWN_PEAK "$_dra_owned")
    _dra_last_min=$(managed_get DISPLAY_RANGE_LAST_MIN null); _dra_last_peak=$(managed_get DISPLAY_RANGE_LAST_PEAK null)
    _dra_previous_min=$(managed_get DISPLAY_RANGE_PREVIOUS_MIN "$_dra_last_min"); _dra_previous_peak=$(managed_get DISPLAY_RANGE_PREVIOUS_PEAK "$_dra_last_peak")
    _dra_base_min=$(managed_get DISPLAY_RANGE_BASE_MIN null); _dra_base_peak=$(managed_get DISPLAY_RANGE_BASE_PEAK null)
    display_rate_valid "$_dra_base_min" && display_rate_valid "$_dra_base_peak" || return 1
    if [ "$_dra_choice" = system ]; then
        _dra_want_min=$_dra_min; _dra_want_peak=$_dra_peak
        if [ "$_dra_owned" = 1 ] && [ "$_dra_saved_id" = "$_dra_id" ]; then
            if [ "$_dra_own_min" = 1 ] && { [ "$_dra_min" = "$_dra_last_min" ] || [ "$_dra_min" = "$_dra_previous_min" ]; }; then
                _dra_want_min=$_dra_base_min
            else _dra_own_min=0; _dra_base_min=$_dra_min; fi
            if [ "$_dra_own_peak" = 1 ] && { [ "$_dra_peak" = "$_dra_last_peak" ] || [ "$_dra_peak" = "$_dra_previous_peak" ]; }; then
                _dra_want_peak=$_dra_base_peak
            else _dra_own_peak=0; _dra_base_peak=$_dra_peak; fi
        else
            _dra_own_min=0; _dra_own_peak=0; _dra_base_min=$_dra_min; _dra_base_peak=$_dra_peak
        fi
    else
        _dra_want_min=${DISPLAY_MODE##*\|}; _dra_want_peak=$_dra_want_min
        if [ "$_dra_owned" != 1 ] || [ "$_dra_saved_id" != "$_dra_id" ] || [ "$_dra_own_min" != 1 ] ||
           { [ "$_dra_min" != "$_dra_last_min" ] && [ "$_dra_min" != "$_dra_previous_min" ]; }; then
            _dra_base_min=$_dra_min
        fi
        if [ "$_dra_owned" != 1 ] || [ "$_dra_saved_id" != "$_dra_id" ] || [ "$_dra_own_peak" != 1 ] ||
           { [ "$_dra_peak" != "$_dra_last_peak" ] && [ "$_dra_peak" != "$_dra_previous_peak" ]; }; then
            _dra_base_peak=$_dra_peak
        fi
        _dra_own_min=1; _dra_own_peak=1
    fi
    printf '%s\n' "before=$_dra_min|$_dra_peak" "target=$_dra_want_min|$_dra_want_peak" > "$TX/display-range-intent"
    managed_sync "$TX/display-range-intent" "$TX" || return 1
    display_apply_preference "$@" || return 1
    managed_set_policy DISPLAY_RANGE_ID "$_dra_id" DISPLAY_RANGE_BASE_MIN "$_dra_base_min" DISPLAY_RANGE_BASE_PEAK "$_dra_base_peak" \
        DISPLAY_RANGE_LAST_MIN "$_dra_want_min" DISPLAY_RANGE_LAST_PEAK "$_dra_want_peak" DISPLAY_RANGE_OWNED 1 \
        DISPLAY_RANGE_PREVIOUS_MIN "$_dra_min" DISPLAY_RANGE_PREVIOUS_PEAK "$_dra_peak" \
        DISPLAY_RANGE_OWN_MIN "$_dra_own_min" DISPLAY_RANGE_OWN_PEAK "$_dra_own_peak" || return 1
    display_range_effect "$_dra_min" "$_dra_peak" "$_dra_want_min" "$_dra_want_peak" || return 1
    if [ "$_dra_choice" = system ]; then
        managed_set_policy DISPLAY_RANGE_OWNED 0 DISPLAY_RANGE_OWN_MIN 0 DISPLAY_RANGE_OWN_PEAK 0
    else
        managed_set_policy DISPLAY_RANGE_PREVIOUS_MIN "$_dra_want_min" DISPLAY_RANGE_PREVIOUS_PEAK "$_dra_want_peak"
    fi
}
