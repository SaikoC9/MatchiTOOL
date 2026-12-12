#!/system/bin/sh
# MatchiTOOL root bootstrap — samba "root preexec" technique.

APP_DIR="/data/data/com.matchi.tool/files"
SOCK="$APP_DIR/matchi_root_boot.sock"
PIDFILE="$APP_DIR/matchi_root_boot.pid"
BOOTFILE="$APP_DIR/matchi_root_boot.bootid"
SOCAT="$APP_DIR/socat"
LOCK_DIR="/data/local/matchitool/root_boot.lock"
LOG="/data/local/matchitool/root_boot.log"
MAX_LOG=$((1024 * 1024))

mkdir -p /data/local/matchitool 2>/dev/null

log() { echo "[$(date)] $*" >> "$LOG" 2>/dev/null; }

rotate_log() {
    [ -f "$LOG" ] || return 0
    sz=$(wc -c < "$LOG" 2>/dev/null)
    [ -n "$sz" ] && [ "$sz" -ge "$MAX_LOG" ] && echo "[$(date)] log rotated" > "$LOG"
}

# mkdir is atomic: several smbd connections landing at once must still only
# start one listener.
if ! mkdir "$LOCK_DIR" 2>/dev/null; then
    exit 0
fi
trap 'rmdir "$LOCK_DIR" 2>/dev/null' EXIT

rotate_log

if [ ! -x "$SOCAT" ]; then
    log "socat missing or not executable at $SOCAT, nothing to do"
    exit 0
fi

# PIDFILE/SOCK survive a reboot (app storage); the socat process does not. Android
# reassigns PIDs from low numbers right after boot, so an old PID can coincidentally
# match an unrelated new process — kill -0 alone can't tell "still alive" from "reused
# after reboot". Guard it with a boot-id (now - uptime) stamped alongside the PID: only
# trust OLDPID when that stamp matches the current boot.
boot_id() {
    up=$(cut -d. -f1 /proc/uptime 2>/dev/null)
    now=$(date +%s 2>/dev/null)
    [ -n "$up" ] && [ -n "$now" ] && echo $((now - up))
}
CUR_BOOT=$(boot_id)
OLD_BOOT=$(cat "$BOOTFILE" 2>/dev/null)
case "$OLD_BOOT" in ''|*[!0-9]*) OLD_BOOT= ;; esac
SAME_BOOT=0
if [ -n "$CUR_BOOT" ] && [ -n "$OLD_BOOT" ]; then
    diff=$((CUR_BOOT - OLD_BOOT)); [ "$diff" -lt 0 ] && diff=$((0 - diff))
    [ "$diff" -le 10 ] && SAME_BOOT=1
fi

# pgrep -f on a cmdline this long is unreliable on this firmware (it can miss a live listener), so liveness is a PID file, not pgrep.
OLDPID=$(cat "$PIDFILE" 2>/dev/null)
case "$OLDPID" in ''|*[!0-9]*) OLDPID= ;; esac
if [ "$SAME_BOOT" = 1 ] && [ -n "$OLDPID" ] && [ -S "$SOCK" ] && kill -0 "$OLDPID" 2>/dev/null; then
    exit 0
fi

rm -f "$SOCK"
log "starting root bootstrap listener at $SOCK"

# mode=777 is required:
"$SOCAT" -d -d UNIX-LISTEN:"$SOCK",fork,reuseaddr,unlink-early,mode=777 EXEC:/system/bin/sh >> "$LOG" 2>&1 &
echo $! > "$PIDFILE"
[ -n "$CUR_BOOT" ] && echo "$CUR_BOOT" > "$BOOTFILE"
sync
