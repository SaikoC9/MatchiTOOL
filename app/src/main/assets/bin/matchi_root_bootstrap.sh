#!/system/bin/sh

APP_DIR="/data/data/com.matchi.tool/files"
SOCK="$APP_DIR/matchi_root_boot.sock"
PIDFILE="$APP_DIR/matchi_root_boot.pid"
BOOTFILE="$APP_DIR/matchi_root_boot.bootid"
SAIKOROOTD="$APP_DIR/saikorootd"
LOCK_DIR="/data/local/matchitool/root_boot.lock"
LOG="/data/local/matchitool/root_boot.log"
MAX_LOG=$((1024 * 1024))

mkdir -p /data/local/matchitool/share 2>/dev/null
chmod 755 /data/local/matchitool/share 2>/dev/null

log() { echo "[$(date)] $*" >> "$LOG" 2>/dev/null; }

rotate_log() {
    [ -f "$LOG" ] || return 0
    sz=$(wc -c < "$LOG" 2>/dev/null)
    [ -n "$sz" ] && [ "$sz" -ge "$MAX_LOG" ] && echo "[$(date)] log rotated" > "$LOG"
}

# mkdir is atomic: only one listener starts.
LOCK_ID=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
lock_held() {
    boot=; pid=
    { read -r boot pid < "$LOCK_DIR/boot"; } 2>/dev/null
    [ "$boot" = "$LOCK_ID" ] && [ -n "$pid" ] && grep -q matchi_root_bootstrap "/proc/$pid/cmdline" 2>/dev/null
}
if ! mkdir "$LOCK_DIR" 2>/dev/null; then
    [ -f "$LOCK_DIR/boot" ] || sleep 2
    lock_held && exit 0
    rm -f "$LOCK_DIR/boot"
    rmdir "$LOCK_DIR" 2>/dev/null
    mkdir "$LOCK_DIR" 2>/dev/null || exit 0
fi
echo "$LOCK_ID $$" > "$LOCK_DIR/boot"
trap 'rm -f "$LOCK_DIR/boot"; rmdir "$LOCK_DIR" 2>/dev/null' EXIT

rotate_log

if [ ! -x "$SAIKOROOTD" ]; then
    log "no saikorootd in $APP_DIR, nothing to do"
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
    case "$(cat "/proc/$OLDPID/comm" 2>/dev/null)" in
        saikorootd|socat)
            kill "$OLDPID" 2>/dev/null
            sleep 1
            kill -9 "$OLDPID" 2>/dev/null ;;
    esac
fi

rm -f "$SOCK"
log "starting root bootstrap listener at $SOCK for uid $APP_UID"

"$SAIKOROOTD" "$SOCK" "$APP_UID" 600 >> "$LOG" 2>&1 &
PID=$!
sleep 1
if ! kill -0 "$PID" 2>/dev/null || [ ! -S "$SOCK" ]; then
    kill "$PID" 2>/dev/null
    log "saikorootd did not start"
    exit 0
fi
log "listener: saikorootd"
echo "$PID" > "$PIDFILE"
[ -n "$CUR_BOOT" ] && echo "$CUR_BOOT" > "$BOOTFILE"
sync

# Report the result so a failed lock-down shows in the log.
sleep 1
log "socket now: $(stat -c '%a %u %g' "$SOCK" 2>&1)"
