#!/bin/sh
# Verifies matchi_root_bootstrap.sh does not mistake a reused PID from a
# previous boot for its own still-running listener.
set -u
here=$(cd "$(dirname "$0")" && pwd)
src="$here/../app/src/main/assets/bin/matchi_root_bootstrap.sh"
w=$(mktemp -d); trap 'rm -rf "$w"' EXIT
fail=0
ok()  { echo "ok   $1"; }
bad() { echo "FAIL $1"; fail=1; }

mkdir -p "$w/app" "$w/local" "$w/bin"
sed -e "s#^APP_DIR=.*#APP_DIR=\"$w/app\"#" \
    -e "s#^LOCK_DIR=.*#LOCK_DIR=\"$w/local/root_boot.lock\"#" \
    -e "s#^LOG=.*#LOG=\"$w/local/root_boot.log\"#" "$src" > "$w/script.sh"

cat > "$w/app/socat" <<'M'
#!/bin/sh
exit 0
M
chmod +x "$w/app/socat"

run() { sh "$w/script.sh"; }
started() { [ -f "$w/local/root_boot.log" ] && grep -q "starting root bootstrap listener" "$w/local/root_boot.log"; }

# A real unix socket file (so `[ -S ... ]` is true) with a process actually
# holding it open, standing in for a live socat listener.
start_fake_listener() {
    python3 -I -c '
import socket, sys, time
p = sys.argv[1]
s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
s.bind(p)
s.listen(1)
time.sleep(30)
' "$1" &
    echo $!
}

# Case 1: real, still-live listener from this same boot — must not restart.
rm -f "$w/app/matchi_root_boot.sock"
pid=$(start_fake_listener "$w/app/matchi_root_boot.sock")
# give the listener a moment to bind before we trust the socket exists
for i in 1 2 3 4 5 6 7 8 9 10; do [ -S "$w/app/matchi_root_boot.sock" ] && break; sleep 0.2; done
cur=$(( $(date +%s) - $(cut -d. -f1 /proc/uptime) ))
echo "$pid" > "$w/app/matchi_root_boot.pid"
echo "$cur" > "$w/app/matchi_root_boot.bootid"
rm -f "$w/local/root_boot.log"
run
if started; then bad "same-boot: restarted a listener that should still be alive"; else ok "same-boot: left the live listener alone"; fi
kill "$pid" 2>/dev/null

# Case 2: PID file + socket survive a reboot (different boot id); the old PID
# happens to collide with some other live process — must NOT trust it, and
# must restart the listener instead.
rm -rf "$w/local/root_boot.lock"
rm -f "$w/local/root_boot.log" "$w/app/matchi_root_boot.sock"
pid2=$(start_fake_listener "$w/app/matchi_root_boot.sock")
for i in 1 2 3 4 5 6 7 8 9 10; do [ -S "$w/app/matchi_root_boot.sock" ] && break; sleep 0.2; done
echo "$pid2" > "$w/app/matchi_root_boot.pid"      # same "colliding" PID
echo $((cur - 99999)) > "$w/app/matchi_root_boot.bootid"  # stale: a different boot
run
if started; then ok "stale-boot: ignored the reused PID and restarted"; else bad "stale-boot: trusted a PID left over from a previous boot"; fi
kill "$pid2" 2>/dev/null

exit $fail
