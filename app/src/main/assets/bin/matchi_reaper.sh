#!/system/bin/sh
# MATCHI_REAPER_VERSION=16

R=${MR_ROOT:-}
PROC=${MR_PROC:-/proc}
OWNER=${MR_OWNER_UID:-0}
PKG=com.matchi.tool
B=/data/local/matchitool
RD=$B/reaper
FOTA_REC=$B/fota_off
FOTA_PKGS="com.zte.zdm com.zte.zdmdaemon com.zte.zdmdaemon.install"
LOGF=/data/local/matchitool-uninstall.log
LOGD=/data/adb/service.d/matchi_logd.sh
STUB=/data/adb/service.d/matchi_reaper.sh
SCRCPY="/data/local/tmp/scrcpy-server.jar /data/local/tmp/scrcpy-server.pid /data/local/tmp/scrcpy-server.log"
LEGACY="/data/local/tmp/matchi_jobs /data/local/tmp/matchi_memory_clean /data/local/tmp/mt_isms.sh /data/local/tmp/matchi_update.log /data/local/tmp/.matchi_out_prev.apk /data/local/tmp/matchi_scrdbg"
BYPASS="/data/local/matchi_ttl /data/local/matchi_dpi /data/local/matchi_lock /data/local/matchi_boot"
PLUGDIRS="/data/local/adguardhome /data/local/matchi_owrt"
OWRT=/data/local/matchi_owrt
OW_FCH="OWRT_FWD OWRT_IN"
OW_NCH="OWRT_NAT OWRT_PRE"
OW_LINKS="owrt-lan owrt-wan"
OW_ADDR=192.168.88.2/24
OW_NET=192.168.66.0/24
OW_PLO=5000; OW_PHI=5002
SMB_FILES="/data/samba/etc/smb.conf /data/samba/samba.sh"
SMB_LOOP=/data/adb/service.d/matchi_samba.sh
SHARE=/data/SAMBA_SHARE
SHARE_SUBS="Internal External SDCard"
PORT=2334
IFP="br ap swlan usb rndis ecm"
AGH=AGH_UI
PROCS="matchi-guard matchi-sampler matchi-doctor skat zreq AdGuardHome saikohookd saikorootd"
TCDEV=br0
TCIN="wlan0 usb0"
V4LO=1000; V4HI=1255
V6LO=1300; V6HI=1555
WATCH_S=${MR_WATCH_S:-15}
CONFIRM_S=${MR_CONFIRM_S:-20}
SETTLE_S=${MR_SETTLE_S:-60}
RETRY_S=${MR_RETRY_S:-300}
MAX_TRIES=5
SELF=matchi_reaper

say() { [ -z "${MR_DEBUG:-}" ] || echo "reaper: $*" >&2; return 0; }
STAGEF=$R$LOGF.stage
stage() { echo "$(date '+%F %T') $1" >> "$STAGEF" 2>/dev/null; sync 2>/dev/null; nap 1; }
nap() { sleep "$1" 2>/dev/null; return 0; }

boot_ready() {
  [ "$(getprop sys.boot_completed 2>/dev/null)" = 1 ] || return 1
  ce=$(getprop sys.user.0.ce_available 2>/dev/null)
  [ -z "$ce" ] || [ "$ce" = true ]
}

updating_recent() {
  f=$R$B/updating
  [ -f "$f" ] || return 1
  t=$(head -n 1 "$f" 2>/dev/null)
  case $t in ''|*[!0-9]*) return 1;; esac
  d=$(( $(date +%s) - t ))
  [ "$d" -gt -600 ] && [ "$d" -lt 600 ]
}

gone_once() {
  for d in "$R"/data/app/*/$PKG-* "$R"/data/app/$PKG-*; do    # c) the installed APK
    [ -e "$d" ] && return 1
  done
  updating_recent && return 1
  boot_ready || return 1                                      # e) fully booted, user storage unlocked
  out=$(pm path "$PKG" 2>&1); rc=$?
  [ -z "$out" ] || return 1
  [ "$rc" -eq 0 ] || [ "$rc" -eq 1 ] || return 1
  out=$(pm list packages -u 2>&1); rc=$?
  [ "$rc" -eq 0 ] || return 1
  case $out in *"package:$PKG"[!A-Za-z0-9._]*|*"package:$PKG") return 1;; esac
  case $out in *package:*) ;; *) return 1;; esac
  return 0
}

# Must be gone 3 times in a row.
confirmed_gone() {
  i=0
  while [ "$i" -lt 3 ]; do
    gone_once || return 1
    i=$((i + 1))
    [ "$i" -lt 3 ] && nap "$CONFIRM_S"
  done
  return 0
}

wait_boot() {
  while ! boot_ready; do
    [ -n "${MR_ONCE:-}" ] && return 1
    nap 5
  done
  up=$(cut -d. -f1 "$PROC/uptime" 2>/dev/null)
  case $up in ''|*[!0-9]*) up=0;; esac
  [ "$up" -lt 300 ] && nap "$SETTLE_S"          # just booted: let the system settle
  return 0
}

ok_remove() {
  case $1 in ''|*..*|*//*) return 1;; /*) ;; *) return 1;; esac
  case $1 in
    "$B"|"$B"/*) return 0;;
    "$LOGD"|"$STUB") return 0;;
  esac
  for p in $LEGACY $SCRCPY $BYPASS $PLUGDIRS; do [ "$1" = "$p" ] && return 0; done
  return 1
}

plugin_path_ok() {
  p=$1
  [ ${#p} -le 200 ] || return 1
  case $p in *[!A-Za-z0-9._/-]*) return 1;; esac
  case $p in /data/local/tmp/*) rest=${p#/data/local/tmp/}; tmp=1;; /data/local/*) rest=${p#/data/local/}; tmp=0;; *) return 1;; esac
  [ -n "$rest" ] || return 1
  oldifs=$IFS; IFS=/
  for c in $rest; do
    case $c in ''|.|..) IFS=$oldifs; return 1;; esac
  done
  IFS=$oldifs
  case $rest in */) return 1;; esac
  name=${rest%%/*}
  if [ "$tmp" = 1 ]; then
    low=$(printf '%s' "$name" | tr 'A-Z' 'a-z')
    case $low in matchi*|.matchi*|mt_*|.mt_*|sqlite*|.sqlite*|curl) return 1;; esac
  else
    case $name in tmp|matchitool|matchi_ttl|matchi_dpi|matchi_boot|matchi_lock) return 1;; esac
  fi
  rel=${p#/data/local/}
  oldifs=$IFS; IFS=/
  set -- $rel; count=$#
  IFS=$oldifs
  cur=/data/local; i=0
  for c in "$@"; do
    i=$((i + 1))
    [ "$i" -lt "$count" ] || break
    cur=$cur/$c
    [ -L "$R$cur" ] && return 1
  done
  return 0
}

mount_inside() {
  [ -r "$PROC/mounts" ] || return 1
  while read -r dev mp rest; do
    case $mp in "$R$1"|"$R$1"/*) return 0;; esac
  done < "$PROC/mounts"
  return 1
}

safe_rm() {
  ok_remove "$1" || { say "refused path $1"; return 1; }
  [ -e "$R$1" ] || [ -L "$R$1" ] || return 0
  mount_inside "$1" && { say "mount inside $1"; return 1; }
  rm -rf "$R$1" 2>/dev/null
  return 0
}

trusted() {
  [ -L "$1" ] && return 1
  set -- "$1" $(stat -c '%u %A' "$1" 2>/dev/null)
  [ -n "${2:-}" ] && [ "$2" = "$OWNER" ] || return 1
  case ${3:-} in ?????-??-?) return 0;; esac
  return 1
}

snap_text() {
  [ -d "$R$RD" ] && ! [ -L "$R$RD" ] || return 0
  [ -f "$R$RD/plugins.snap" ] || return 0
  if trusted "$R$B" && trusted "$R$RD" && trusted "$R$RD/plugins.snap"; then
    cat "$R$RD/plugins.snap" 2>/dev/null
  else
    say "plugins.snap not trusted: skipped"; NOTRUST=1
  fi
}

valid_chain() {
  case $1 in ''|*[!A-Za-z0-9_]*) return 1;; esac
  [ ${#1} -le 28 ] || return 1
  case $1 in INPUT|OUTPUT|FORWARD|PREROUTING|POSTROUTING) return 1;; esac
  case $1 in [A-Za-z]*) return 0;; esac
  return 1
}
valid_rule_chain() { case $1 in INPUT|OUTPUT|FORWARD|PREROUTING|POSTROUTING) return 0;; esac; valid_chain "$1"; }
valid_table() { case $1 in filter|nat|mangle|raw) return 0;; esac; return 1; }
valid_tool() { case $1 in iptables|ip6tables) return 0;; esac; return 1; }
valid_tag() { case $1 in ''|*[!A-Za-z0-9._-]*) return 1;; esac; [ ${#1} -le 90 ]; }
valid_spec() { case $1 in ''|*[!A-Za-z0-9_./:,=!+\ -]*) return 1;; esac; [ ${#1} -le 200 ]; }

ipt() {
  t=$1; shift
  "$t" -w 5 "$@" 2>/dev/null || "$t" "$@" 2>/dev/null
}
have() { command -v "$1" >/dev/null 2>&1; }
is_lan_if() {
  case $1 in ''|*[!A-Za-z0-9_.-]*) return 1;; esac
  for p in $IFP; do case $1 in "$p"*) return 0;; esac; done
  return 1
}

console_rule_iface() {
  ipt "$1" -S INPUT | while read -r a b c d rest; do
    [ "$a" = -A ] && [ "$b" = INPUT ] && [ "$c" = -i ] || continue
    is_lan_if "$d" || continue
    case $rest in "-p tcp -m tcp --dport $PORT -j ACCEPT"|"-p tcp --dport $PORT -j ACCEPT") echo "$d"; break;; esac
  done
}
rm_console() {
  for tool in iptables ip6tables; do
    have "$tool" || continue
    n=0
    while [ "$n" -lt 20 ]; do
      i=$(console_rule_iface "$tool")
      [ -n "$i" ] || break
      ipt "$tool" -D INPUT -i "$i" -p tcp -m tcp --dport "$PORT" -j ACCEPT || ipt "$tool" -D INPUT -i "$i" -p tcp --dport "$PORT" -j ACCEPT || break
      n=$((n + 1))
    done
  done
}

chain_jump() {
  ipt "$1" -t "$2" -S | while read -r l; do
    case $l in *\"*|*\'*) continue;; esac
    case $l in -A*" -j $3"|-A*" -j $3 "*) echo "$l"; break;; esac
  done
}
rm_chain() {
  have "$1" || return 0
  n=0
  while [ "$n" -lt 20 ]; do
    ln=$(chain_jump "$1" "$2" "$3")
    [ -n "$ln" ] || break
    set -f; ipt "$1" -t "$2" -D ${ln#-A } || { set +f; break; }; set +f
    n=$((n + 1))
  done
  ipt "$1" -t "$2" -F "$3" >/dev/null; ipt "$1" -t "$2" -X "$3" >/dev/null
  return 0
}
chain_exists() { ipt "$1" -t "$2" -S | while read -r l; do [ "$l" = "-N $3" ] && { echo 1; break; }; done; }

rm_rule() {   # tool table chain spec
  have "$1" || return 0
  n=0
  set -f
  while [ "$n" -lt 5 ]; do
    ipt "$1" -t "$2" -D "$3" $4 >/dev/null || break
    n=$((n + 1))
  done
  set +f
  return 0
}
rule_exists() { have "$1" || return 1; set -f; ipt "$1" -t "$2" -C "$3" $4 >/dev/null; r=$?; set +f; return $r; }

our_prio() {
  case $1 in ''|*[!0-9]*) return 1;; esac
  [ "$1" -ge "$V4LO" ] && [ "$1" -le "$V4HI" ] && return 0
  [ "$1" -ge "$V6LO" ] && [ "$1" -le "$V6HI" ] && return 0
  return 1
}
tc_root_ours() { have tc || return 1; case $(tc qdisc show dev "$TCDEV" 2>/dev/null) in *"qdisc htb 1: root"*) return 0;; esac; return 1; }
ingress_prios() { tc filter show dev "$1" parent ffff: 2>/dev/null | sed -n -e 's/.* pref \([0-9][0-9]*\).*/\1/p' -e 's/.* prio \([0-9][0-9]*\).*/\1/p' | sort -u; }
tc_clean() {
  have tc || return 0
  for dev in $TCIN; do
    for p in $(ingress_prios "$dev"); do our_prio "$p" && tc filter del dev "$dev" parent ffff: prio "$p" 2>/dev/null; done
  done
  tc_root_ours && tc qdisc del dev "$TCDEV" root 2>/dev/null
  return 0
}
tc_left() {
  tc_root_ours && { echo "tc-root"; return; }
  have tc || return 0
  for dev in $TCIN; do
    for p in $(ingress_prios "$dev"); do our_prio "$p" && { echo "tc-filter"; return; }; done
  done
}

tags_wanted() {   # tags from the snapshot, one per line
  printf '%s\n' "$SNAP" | while read -r k v rest; do [ "$k" = T ] && valid_tag "$v" && echo "$v"; done
}
psl() {
  T=$(command -v timeout 2>/dev/null) && T='timeout 6'
  $T ps -A -o PID,ARGS 2>/dev/null
}
args_of() {
  psl | while read -r q a; do [ "$q" = "$1" ] && { echo "$a"; break; }; done
}
bypass_proc() {
  for x in "$1" "$2"; do
    for d in $BYPASS $PLUGDIRS; do case $x in "$R$d"/*) return 0;; esac; done
  done
  return 1
}
find_ours() {
  C=$(psl)
  TT=$(command -v timeout 2>/dev/null) && TT='timeout 8'
  E=$($TT grep -a -o -H -E '(^|[^A-Za-z0-9_])MATCHI_PLUGIN=[A-Za-z0-9._-]+' "$PROC"/[0-9]*/environ 2>/dev/null | $TT tr '\000' ' ')
  printf '%s\n' "$C" | while read -r pid a0 a1 rest; do
    case $pid in ''|*[!0-9]*) continue;; esac
    [ "$pid" = "$$" ] && continue
    [ "$pid" = "${PPID:-0}" ] && continue
    case " $a0 $a1 $rest " in *"$SELF"*) continue;; esac
    [ -n "$a0" ] || continue
    b0=${a0##*/}
    for n in $PROCS; do [ "$b0" = "$n" ] && { echo "$pid"; continue 2; }; done
    bypass_proc "$a0" "$a1" && { echo "$pid"; continue; }
    [ "$a1" = "$R$LOGD" ] && { echo "$pid"; continue; }         # boot log capture loop (and its forks)
    case $E in
      *"$PROC/$pid/environ:"*)
        y=${E#*"$PROC/$pid/environ:"}; y=${y#*MATCHI_PLUGIN=}; tag=${y%%[!A-Za-z0-9._-]*}
        case $tag in boot|boot-*) echo "$pid"; continue;; esac
        for t in $TAGS; do [ "$tag" = "$t" ] && { echo "$pid"; continue 2; }; done;;
    esac
  done
}
kill_pidfile() {
  [ -f "$1" ] || return 0
  p=$(head -n 1 "$1" 2>/dev/null)
  case $p in ''|*[!0-9]*) return 0;; esac
  [ "$p" = "$$" ] && return 0
  set -- $(args_of "$p")
  [ -n "${1:-}" ] || return 0
  case " $* " in *"$SELF"*) return 0;; esac
  b=${1##*/}
  case $b in logcat|dmesg|cat) kill "$p" 2>/dev/null; return 0;; esac
  [ "${2:-}" = "$R$LOGD" ] && kill "$p" 2>/dev/null
  return 0
}
kill_bypass() {
  C=$(psl)
  printf '%s\n' "$C" | while read -r pid a0 a1 rest; do
    case $pid in ''|*[!0-9]*) continue;; esac
    [ "$pid" = "$$" ] && continue
    [ "$pid" = "${PPID:-0}" ] && continue
    case " $a0 $a1 $rest " in *"$SELF"*) continue;; esac
    bypass_proc "$a0" "$a1" && kill "$pid" 2>/dev/null
  done
  nap 1
  return 0
}
kill_all() {
  for p in $(find_ours); do kill "$p" 2>/dev/null; done
  for f in "$R$B"/bootlogs/logd.pid "$R$B"/bootlogs/.cap.*; do kill_pidfile "$f"; done
  nap 2
  for p in $(find_ours); do kill -9 "$p" 2>/dev/null; done
  for f in "$R$B"/bootlogs/logd.pid "$R$B"/bootlogs/.cap.*; do
    [ -f "$f" ] && { kill_pidfile "$f"; }
  done
  return 0
}

run_limited() {
  sh -c "$1" >/dev/null 2>&1 &
  cp=$!; i=0
  while kill -0 "$cp" 2>/dev/null && [ "$i" -lt "$2" ]; do nap 1; i=$((i + 1)); done
  kill -9 "$cp" 2>/dev/null; wait "$cp" 2>/dev/null
  SPENT=$((SPENT + i))
}
run_actions() {
  SPENT=0
  have sha256sum || { say "no sha256sum: stop commands skipped"; return 0; }
  [ -f "$R$RD/plugins.manifest" ] && trusted "$R$RD/plugins.manifest" || return 0
  while read -r k cmd; do
    [ "$k" = X ] || continue
    [ "$SPENT" -lt 60 ] || break
    [ -n "$cmd" ] && [ ${#cmd} -le 300 ] || continue
    case $cmd in *[![:print:]]*) continue;; esac
    h=$(printf '%s' "$cmd" | sha256sum | cut -d' ' -f1)
    ok=
    while read -r mh; do [ "$mh" = "$h" ] && ok=1; done < "$R$RD/plugins.manifest"
    [ -n "$ok" ] || { say "stop command not in manifest: skipped"; continue; }
    run_limited "$cmd" 20
  done <<EOF
$SNAP
EOF
  return 0
}

snap_each() {
  printf '%s\n' "$SNAP" | while read -r k rest; do [ "$k" = "$1" ] && echo "$rest"; done
}

step_boot_entries() {
  safe_rm "$LOGD"
  safe_rm "$B/boot.sh"
  safe_rm "$B/boot.d"
  snap_each B | while read -r p; do
    case $p in "$B"/*) continue;; esac
    plugin_path_ok "$p" && [ ! -d "$R$p" ] && rm -f "$R$p" 2>/dev/null
  done
}
owrt_prefs() {
  have ip || return 0
  ip rule show 2>/dev/null | while read -r pr rest; do
    case $pr in [0-9]*:) pn=${pr%:};; *) continue;; esac
    case $pn in ''|*[!0-9]*) continue;; esac
    [ "$pn" -ge "$OW_PLO" ] && [ "$pn" -le "$OW_PHI" ] || continue
    case $rest in *"from $OW_NET"*) echo "$pn from";; *"to $OW_NET"*) echo "$pn to";; esac
  done
}
owrt_link_exists() { have ip && ip link show dev "$1" >/dev/null 2>&1; }
step_owrt() {
  k=0
  while [ "$k" -lt 12 ]; do
    set -- $(owrt_prefs | head -n 1)
    [ -n "${1:-}" ] || break
    ip rule del pref "$1" "$2" "$OW_NET" 2>/dev/null || break
    k=$((k + 1))
  done
  if have ip; then
    case $(ip -4 addr show dev "$TCDEV" 2>/dev/null) in *"inet $OW_ADDR"*) ip addr del "$OW_ADDR" dev "$TCDEV" 2>/dev/null;; esac
    for l in $OW_LINKS; do
      owrt_link_exists "$l" || continue
      ip link set dev "$l" nomaster 2>/dev/null
      ip link del dev "$l" 2>/dev/null
    done
  fi
  for tool in iptables ip6tables; do
    for c in $OW_FCH; do rm_chain "$tool" filter "$c"; done
    for c in $OW_NCH; do rm_chain "$tool" nat "$c"; done
  done
  rd=$R$OWRT/run
  if [ ! -L "$R$OWRT" ] && [ -d "$rd" ] && ! [ -L "$rd" ] && trusted "$rd"; then
    for what in ip_forward:/proc/sys/net/ipv4/ip_forward halt_poll_ns:/sys/module/kvm/parameters/halt_poll_ns; do
      f=$rd/${what%%:*}; t=$R${what#*:}
      [ -f "$f" ] && ! [ -L "$f" ] || continue
      v=$(head -n 1 "$f" 2>/dev/null)
      case $v in ''|*[!0-9]*) continue;; esac
      [ ${#v} -le 12 ] && [ -w "$t" ] && echo "$v" > "$t" 2>/dev/null
    done
    [ -e "$rd/tun_link" ] && [ -L "$R/dev/net/tun" ] && rm -f "$R/dev/net/tun" 2>/dev/null
  fi
  return 0
}
step_rules() {
  rm_console
  for tool in iptables ip6tables; do rm_chain "$tool" filter "$AGH"; done
  snap_each C | while read -r tbl ch tool; do
    valid_table "$tbl" && valid_chain "$ch" && valid_tool "$tool" && rm_chain "$tool" "$tbl" "$ch"
  done
  snap_each R | while read -r tool tbl ch spec; do
    valid_tool "$tool" && valid_table "$tbl" && valid_rule_chain "$ch" && valid_spec "$spec" && rm_rule "$tool" "$tbl" "$ch" "$spec"
  done
}
orphan_rm() {
  gone_once || return 0
  for p in /data/data/$PKG /data/user_de/0/$PKG; do
    [ -L "$R$p" ] && { rm -f "$R$p" 2>/dev/null; continue; }
    [ -e "$R$p" ] || continue
    mount_inside "$p" && continue
    rm -rf "$R$p" 2>/dev/null
  done
  for p in "$R"/data/system/graphicsstats/*/$PKG; do
    [ -L "$p" ] && { rm -f "$p" 2>/dev/null; continue; }
    [ -d "$p" ] || continue
    mount_inside "${p#$R}" && continue
    rm -rf "$p" 2>/dev/null
  done
}
pkg_listed() { pm list packages $2 2>/dev/null | grep -qx "package:$1"; }
step_fota() {
  f=$R$FOTA_REC
  [ -f "$f" ] && trusted "$R$B" && trusted "$f" || return 0
  failed=
  for p in $FOTA_PKGS; do
    grep -qxF "$p" "$f" && pkg_listed "$p" || continue
    pm enable --user 0 "$p" >/dev/null 2>&1 || failed=1
    pkg_listed "$p" -d && failed=1
  done
  [ -n "$failed" ] || rm -f "$f"
  return 0
}
step_files() {
  if [ -L "$R$B" ]; then say "folder is a symlink: refused"; return 1; fi
  mount_inside "$B" && { say "mount inside $B: not deleting"; return 1; }
  for e in "$R$B"/* "$R$B"/.[!.]* "$R$B"/..?*; do
    { [ -e "$e" ] || [ -L "$e" ]; } || continue
    case ${e##*/} in reaper|fota_off) continue;; esac
    rm -rf "$e" 2>/dev/null
  done
  for p in $LEGACY $SCRCPY $BYPASS $PLUGDIRS; do safe_rm "$p"; done
  orphan_rm
  snap_each P | while read -r p; do
    case $p in "$B"|"$B"/*) continue;; esac
    if plugin_path_ok "$p" && ! mount_inside "$p"; then rm -rf "$R$p" 2>/dev/null; fi
  done
  return 0
}

# Remove our blocks. Change nothing if markers are unbalanced.
strip_blocks() {   # in out
  skip=
  while IFS= read -r line || [ -n "$line" ]; do
    t=${line#"${line%%[![:space:]]*}"}; t=${t%"${t##*[![:space:]]}"}
    case $t in
      "# MatchiTOOL begin"|"# MatchiTOOL bootstrap begin") [ -z "$skip" ] || return 1; skip=${t% begin};;
      "# MatchiTOOL end"|"# MatchiTOOL bootstrap end") [ "$skip" = "${t% end}" ] || return 1; skip=;;
      *) [ -n "$skip" ] || printf '%s\n' "$line";;
    esac
  done < "$1" > "$2" || return 1
  [ -z "$skip" ]
}
has_block() { [ -f "$1" ] && grep -qE '^[[:space:]]*# MatchiTOOL (bootstrap )?(begin|end)' "$1" 2>/dev/null; }
locked_file() { case $(lsattr "$1" 2>/dev/null | cut -d' ' -f1) in *i*) return 0;; esac; return 1; }
clean_conf() {   # edits in place, so owner, mode and SELinux label stay
  f=$R$1
  [ -L "$f" ] && return 1
  if has_block "$f"; then
    tmp=$R$RD/smb.tmp
    strip_blocks "$f" "$tmp" || return 1
    relock=
    if locked_file "$f"; then
      # Our own lock: do not lock again.
      grep -q '# MatchiTOOL bootstrap begin' "$f" || relock=1
      chattr -i "$f" 2>/dev/null
    fi
    cat "$tmp" > "$f" 2>/dev/null; rc=$?
    [ -z "$relock" ] || chattr +i "$f" 2>/dev/null
    [ "$rc" -eq 0 ] && cmp -s "$tmp" "$f" || return 1   # keep the backups
    rm -f "$tmp"
    SMB_CHANGED=1
  fi
  rm -f "$f.matchi.bak" "$f.matchi.prev" "$f.matchi.meta" "$f.matchi.tmp" 2>/dev/null
}
share_mounted() {
  [ -r "$PROC/mounts" ] || return 1
  while read -r dev mp rest; do [ "$mp" = "$R$SHARE/$1" ] && return 0; done < "$PROC/mounts"
  return 1
}
step_samba() {
  rm -f "$R$SMB_LOOP" "$R$SMB_LOOP.tmp" 2>/dev/null
  # Bind mounts of user storage: unmount, rmdir only. Never rm -r.
  for s in $SHARE_SUBS; do
    share_mounted "$s" && { umount "$R$SHARE/$s" 2>/dev/null || umount -l "$R$SHARE/$s" 2>/dev/null; }
    rmdir "$R$SHARE/$s" 2>/dev/null
  done
  rmdir "$R$SHARE" 2>/dev/null
  SMB_CHANGED=
  for c in $SMB_FILES; do clean_conf "$c"; done
  if [ -n "$SMB_CHANGED" ] && [ -z "$R" ]; then
    if have smbcontrol; then smbcontrol smbd reload-config >/dev/null 2>&1; else kill -HUP $(pidof smbd) 2>/dev/null; fi
  fi
  return 0
}
samba_left() {
  for c in $SMB_FILES; do
    has_block "$R$c" && echo "samba-block"
    for x in bak prev meta tmp; do [ -e "$R$c.matchi.$x" ] && echo "samba-backup"; done
  done
  for s in $SHARE_SUBS; do share_mounted "$s" && echo "samba-mount"; done
  [ -e "$R$SMB_LOOP" ] && echo "samba-loop"
}

leftover() {
  samba_left
  [ -n "$(find_ours)" ] && echo "process"
  for tool in iptables ip6tables; do
    have "$tool" || continue
    [ -n "$(console_rule_iface "$tool")" ] && echo "console-rule"
    [ -n "$(chain_exists "$tool" filter "$AGH")" ] && echo "agh-chain"
  done
  snap_each C | while read -r tbl ch tool; do
    valid_table "$tbl" && valid_chain "$ch" && valid_tool "$tool" && have "$tool" && [ -n "$(chain_exists "$tool" "$tbl" "$ch")" ] && echo "chain-$ch"
  done
  snap_each R | while read -r tool tbl ch spec; do
    valid_tool "$tool" && valid_table "$tbl" && valid_rule_chain "$ch" && valid_spec "$spec" && rule_exists "$tool" "$tbl" "$ch" "$spec" && echo "rule-$ch"
  done
  tc_left
  for tool in iptables ip6tables; do
    have "$tool" || continue
    for c in $OW_FCH; do [ -n "$(chain_exists "$tool" filter "$c")" ] && echo "owrt-chain"; done
    for c in $OW_NCH; do [ -n "$(chain_exists "$tool" nat "$c")" ] && echo "owrt-chain"; done
  done
  [ -n "$(owrt_prefs | head -n 1)" ] && echo "owrt-rule"
  for l in $OW_LINKS; do owrt_link_exists "$l" && echo "owrt-link"; done
  [ -e "$R$LOGD" ] && echo "logd-stub"
  [ -e "$R$FOTA_REC" ] && echo "fota"
  for p in /data/data/$PKG /data/user_de/0/$PKG; do { [ -e "$R$p" ] || [ -L "$R$p" ]; } && echo "app-data"; done
  for p in "$R"/data/system/graphicsstats/*/$PKG; do { [ -e "$p" ] || [ -L "$p" ]; } && echo "gfx-stats"; done
  for p in $LEGACY $SCRCPY $BYPASS $PLUGDIRS; do [ -e "$R$p" ] || [ -L "$R$p" ] && echo "tmp-file"; done
  for e in "$R$B"/* "$R$B"/.[!.]* "$R$B"/..?*; do
    { [ -e "$e" ] || [ -L "$e" ]; } || continue
    case ${e##*/} in reaper|fota_off) continue;; esac
    echo "folder"; break
  done
  snap_each P | while read -r p; do
    case $p in "$B"|"$B"/*) continue;; esac
    plugin_path_ok "$p" && { [ -e "$R$p" ] || [ -L "$R$p" ]; } && echo "plugin-path"
  done
  return 0
}

tries_done() {
  t=$(sed -n 's/.*retry=\([0-9][0-9]*\).*/\1/p' "$R$LOGF" 2>/dev/null | head -n 1)
  case $t in ''|*[!0-9]*) t=0;; esac
  echo "$t"
}

run_wipe() {
  tries=$(tries_done)
  last=; [ "$tries" -ge "$MAX_TRIES" ] && last=1
  confirmed_gone || return 2
  SNAP=$(snap_text)
  TAGS=$(tags_wanted)
  stage boot_entries; step_boot_entries
  gone_once || return 2
  stage kill_bypass; kill_bypass
  stage owrt; step_owrt
  stage rules; step_rules
  gone_once || return 2
  stage tc; tc_clean
  gone_once || return 2
  stage kill_all; kill_all
  stage actions; run_actions
  gone_once || return 2
  stage fota; step_fota
  stage files; step_files
  stage samba; step_samba
  stage kill_all2; kill_all
  orphan_rm
  stage leftover; left=$(leftover | sort -u | tr '\n' ' ')
  if [ -n "$left" ] && [ -z "$last" ]; then
    echo "$(date '+%F %T') retry=$((tries + 1)) left=$left" > "$R$LOGF" 2>/dev/null
    say "left: $left"
    return 1
  fi
  if [ -n "$left" ]; then
    echo "$(date '+%F %T') gave-up left=$left" > "$R$LOGF" 2>/dev/null
    say "gave up, left: $left"
    if [ ! -L "$R$B" ] && ! mount_inside "$B"; then rm -rf "$R$RD" 2>/dev/null; rmdir "$R$B" 2>/dev/null; fi
    safe_rm "$STUB"
    return 0
  fi
  rm -rf "$R$RD" 2>/dev/null
  rmdir "$R$B" 2>/dev/null
  safe_rm "$STUB"
  rm -f "$R$LOGF" "$STAGEF" 2>/dev/null
  return 0
}

single() {
  [ -d "$R$RD" ] || return 0
  f=$R$RD/watch.pid
  if [ -f "$f" ]; then
    op=$(head -n 1 "$f" 2>/dev/null)
    case $op in ''|*[!0-9]*) ;; *)
      if [ "$op" != "$$" ] && kill -0 "$op" 2>/dev/null; then
        case $(args_of "$op") in *"$SELF"*) return 1;; esac
      fi;;
    esac
  fi
  echo "$$" > "$f" 2>/dev/null
  return 0
}

watch_loop() {
  single || return 0
  wait_boot || return 0
  while :; do
    run_wipe; rc=$?
    case $rc in
      0) return 0;;
      1) [ -n "${MR_ONCE:-}" ] && return 1; nap "$RETRY_S"; continue;;
    esac
    [ -n "${MR_ONCE:-}" ] && return 0
    nap "$WATCH_S"
  done
}

main() {
  renice -n 19 -p $$ >/dev/null 2>&1
  case ${1:-watch} in
    watch) watch_loop; return $?;;
    wipe) run_wipe; return $?;;
    *) echo "usage: matchi_reaper.sh [watch|wipe]" >&2; return 2;;
  esac
}
main "$@"
exit $?
