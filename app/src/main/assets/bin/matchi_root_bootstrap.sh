#!/system/bin/sh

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

# mkdir is atomic: only one listener starts.
if ! mkdir "$LOCK_DIR" 2>/dev/null; then
    exit 0
fi
trap 'rmdir "$LOCK_DIR" 2>/dev/null' EXIT

rotate_log

if [ ! -x "$SOCAT" ]; then
    log "socat missing or not executable at $SOCAT, nothing to do"
    exit 0
fi

# PIDs are reused after reboot: trust the PID only with the same boot id.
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

# Use the PID file: pgrep is unreliable here.
OLDPID=$(cat "$PIDFILE" 2>/dev/null)
case "$OLDPID" in ''|*[!0-9]*) OLDPID= ;; esac
# The socket belongs to the app user and nobody else can open it.
APP_UID=$(stat -c %u "$APP_DIR" 2>/dev/null)
case "$APP_UID" in ''|*[!0-9]*) log "cannot read the app uid, no listener started"; exit 0 ;; esac
chmod 700 "$APP_DIR" 2>/dev/null

# Keep a running listener only if its socket is 600.
# An older one (777) is replaced.
if [ "$SAME_BOOT" = 1 ] && [ -n "$OLDPID" ] && [ -S "$SOCK" ] && kill -0 "$OLDPID" 2>/dev/null; then
    if [ "$(stat -c %a "$SOCK" 2>/dev/null)" = 600 ]; then
        exit 0
    fi
    log "listener has an open socket mode, restarting it"
    if [ "$(cat "/proc/$OLDPID/comm" 2>/dev/null)" = socat ]; then
        kill "$OLDPID" 2>/dev/null
        sleep 1
        kill -9 "$OLDPID" 2>/dev/null
    fi
fi

rm -f "$SOCK"
log "starting root bootstrap listener at $SOCK for uid $APP_UID"

"$SOCAT" -d -d UNIX-LISTEN:"$SOCK",fork,reuseaddr,unlink-early,user="$APP_UID",group="$APP_UID",mode=600 EXEC:/system/bin/sh >> "$LOG" 2>&1 &
echo $! > "$PIDFILE"
[ -n "$CUR_BOOT" ] && echo "$CUR_BOOT" > "$BOOTFILE"
sync

# Report the result so a failed lock-down shows in the log.
sleep 1
log "socket now: $(stat -c '%a %u %g' "$SOCK" 2>&1)"
