statusbar_command() {
    _sbc_output=$(cmd statusbar "$@" </dev/null 2>&1)
    _sbc_result=$?
    printf '%s\n' "$_sbc_output"
    return "$_sbc_result"
}
statusbar_hidden() {
    _sbh_dump=$(dumpsys statusbar 2>/dev/null) || return 1
    printf '%s\n' "$_sbh_dump" | grep -q '^  mCurrentUserId=0$' || return 1
    _sbh_rows=$(printf '%s\n' "$_sbh_dump" | grep 'pkg=android token=.*StatusBarShellCommand')
    if [ -z "$_sbh_rows" ]; then printf 0; return 0; fi
    [ "$(printf '%s\n' "$_sbh_rows" | wc -l)" = 1 ] || return 1
    printf '%s\n' "$_sbh_rows" | grep -q 'userId=0 ' || return 1
    _sbh_one=$(printf '%s\n' "$_sbh_rows" | sed -n 's/.*what1=\(0x[0-9a-fA-F]*\).*/\1/p')
    _sbh_two=$(printf '%s\n' "$_sbh_rows" | sed -n 's/.*what2=\(0x[0-9a-fA-F]*\).*/\1/p')
    case "$_sbh_one:$_sbh_two" in
        0x00020000:0x00000000|0x20000:0x0) printf 1 ;;
        0x00000000:0x00000000|0x0:0x0) printf 0 ;;
        *) return 1 ;;
    esac
}
statusbar_validate() {
    [ "$#" = 3 ] || return 1
    case "$2:$3" in 0:0|0:1|1:0|1:1) ;; *) return 1 ;; esac
    cmd statusbar help 2>/dev/null | grep -q 'notification-icons' || return 1
    [ "$(statusbar_hidden)" = "$3" ]
}
statusbar_apply() {
    statusbar_validate "$@" || return 1
    _sba_want=$2
    printf 'notification-icons|%s|%s\n' "$3" "$2" > "$TX/statusbar-before"
    sync -f "$TX/statusbar-before" 2>/dev/null || sync
    if [ "$2" = 1 ]; then statusbar_command send-disable-flag notification-icons
    else statusbar_command send-disable-flag none
    fi || return 1
    _sba_now=$(statusbar_hidden)
    sleep 0.2
    _sba_later=$(statusbar_hidden)
    printf 'notification-icons|%s|%s|%s\n' "$_sba_want" "$_sba_now" "$_sba_later" >> "$TX/delayed-readback"
    [ "$_sba_now" = "$_sba_want" ] && [ "$_sba_later" = "$_sba_want" ] || return 1
    managed_set HIDE_NOTIFICATION_ICONS "$_sba_want"
}
statusbar_state() {
    _sbs_value=null
    if cmd statusbar help 2>/dev/null | grep -q 'notification-icons'; then
        _sbs_read=$(statusbar_hidden) && _sbs_value=$_sbs_read
    fi
    printf ',"notification_icons_hidden":%s,"hide_icons_saved":%s' "$_sbs_value" "$(managed_get HIDE_NOTIFICATION_ICONS null)"
}
