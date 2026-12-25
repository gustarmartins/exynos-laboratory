function field(row, key, s) {
    s = row
    if (!match(s, "(^|, )" key "=")) return ""
    s = substr(s, RSTART + RLENGTH)
    sub(/,.*/, "", s)
    return s
}
function positive_integer(s) { return s ~ /^[1-9][0-9]*$/ }
(source == "logical" && /^Display id 0: DisplayInfo\{/ && /type INTERNAL/) ||
(source != "logical" && /DisplayDeviceInfo\{/ && /type INTERNAL/ && /FLAG_ALLOWED_TO_BE_DEFAULT_DISPLAY/) {
    devices++
    if (devices != 1) { bad=1; next }
    id=$0
    if (!match(id, /uniqueId[= ]"[^"]+"/)) { bad=1; next }
    id=substr(id, RSTART+10, RLENGTH-11)
    if (id !~ /^local:[A-Za-z0-9_:.-]+$/) { bad=1; next }
    modes=$0
    if (!match(modes, /supportedModes \[\{/)) { bad=1; next }
    modes=substr(modes, RSTART+RLENGTH)
    if (!match(modes, /\}\], /)) { bad=1; next }
    modes=substr(modes, 1, RSTART-1)
    n=split(modes, entries, /\}, \{/)
    if (n < 1 || n > 64) { bad=1; next }
    output=""
    records=""
    for (i=1;i<=n;i++) {
        mid=field(entries[i], "id")
        w=field(entries[i], "width")
        h=field(entries[i], "height")
        fps=field(entries[i], "fps")
        if (!positive_integer(mid) || !positive_integer(w) || !positive_integer(h) ||
            fps !~ /^[0-9]+(\.[0-9]+)?$/ || fps+0 <= 0 || seen[mid]++) { bad=1; break }
        records=records mid "|" w "|" h "|" fps "\n"
        if (i>1) output=output ","
        output=output "{\"id\":" mid ",\"width\":" w ",\"height\":" h ",\"rate_hz\":" fps "}"
    }
}
END {
    if (bad || devices != 1 || output == "") exit 2
    if (format == "records") { printf "DISPLAY_ID=%s\n%s", id, records; exit }
    print "{\"schema\":1,\"display_identity\":\"" id "\",\"modes\":[" output "]}"
}
