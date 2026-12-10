#!/system/bin/sh
# MATCHI_SAMBA_LOOP=1
S=${MS_SAMBA:-/data/samba/samba.sh}
H=${MS_HOOK:-/data/local/matchitool/hook.sh}
P=${MS_PID:-/data/local/matchitool/samba_loop.pid}
Q=${MS_SELF:-/data/adb/service.d/matchi_samba.sh}
SH=${MS_SH:-/system/bin/sh}
GAP=${MS_GAP:-30}
PROC=${MS_PROC:-/proc}

alive() {
  p=$(head -n 1 "$P" 2>/dev/null)
  case $p in ''|*[!0-9]*) return 1;; esac
  [ "$p" = "$$" ] && return 1
  kill -0 "$p" 2>/dev/null || return 1
  [ -r "$PROC/$p/cmdline" ] || return 0
  grep -qa matchi_samba "$PROC/$p/cmdline"
}

loop() {
  alive && return 0
  rm -f "$P"
  ( set -C; echo "$$" > "$P" ) 2>/dev/null || return 0
  # a stopped loop exits late (after its sleep): remove the PID file only if it is still ours
  trap '[ "$(head -n 1 "$P" 2>/dev/null)" = "$$" ] && rm -f "$P"' EXIT
  i=0
  if command -v getprop >/dev/null 2>&1; then
    while [ "$(getprop sys.boot_completed 2>/dev/null)" != 1 ] && [ "$i" -lt 60 ]; do sleep 2; i=$((i + 1)); done
  fi
  T=$(command -v timeout 2>/dev/null) && T='timeout 25'
  while :; do
    [ -f "$H" ] || { rm -f "$Q"; return 0; }
    if [ -f "$S" ] && [ ! -L "$S" ] && grep -q '^# MatchiTOOL begin' "$S" 2>/dev/null; then
      $T "$SH" "$S" </dev/null >/dev/null 2>&1
    fi
    [ -n "${MS_ONCE:-}" ] && return 0
    sleep "$GAP"
  done
}

case ${1:-} in
  run) loop;;
  *)
    if command -v setsid >/dev/null 2>&1; then SS=setsid; else SS=; fi
    $SS nohup "$SH" "$Q" run </dev/null >/dev/null 2>&1 &;;
esac
exit 0
