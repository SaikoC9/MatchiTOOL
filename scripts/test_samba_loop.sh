#!/bin/sh
set -u
here=$(cd "$(dirname "$0")" && pwd)
w=$(mktemp -d)
trap 'kill $(cat "$w/pid" 2>/dev/null) 2>/dev/null; rm -rf "$w"' EXIT
fail=0
ok()  { echo "ok   $1"; }
bad() { echo "FAIL $1"; fail=1; }
chk() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (got '$2', want '$3')"; fi; }

cp "$here/../app/src/main/assets/bin/matchi_samba.sh" "$w/matchi_samba.sh"
export MS_SAMBA="$w/samba.sh" MS_HOOK="$w/hook.sh" MS_PID="$w/pid" MS_SELF="$w/matchi_samba.sh" MS_SH=sh MS_GAP=1
cnt() { wc -l < "$w/ran" 2>/dev/null | tr -d ' '; }
reset() { : > "$w/ran"; rm -f "$w/pid"; }
printf '# stock\necho x >> %s/ran\n# MatchiTOOL begin\n:\n# MatchiTOOL end\n' "$w" > "$w/samba.sh"
: > "$w/hook.sh"

reset; MS_ONCE=1 sh "$w/matchi_samba.sh" run
chk "block present: samba.sh runs once" "$(cnt)" "1"
chk "pid file removed on exit" "$([ -e "$w/pid" ] && echo y || echo n)" "n"

printf '# stock\necho x >> %s/ran\n' "$w" > "$w/samba.sh"
reset; MS_ONCE=1 sh "$w/matchi_samba.sh" run
chk "no block: samba.sh not run" "$(cnt)" "0"

printf 'echo x >> %s/ran\n# MatchiTOOL begin\n# MatchiTOOL end\n' "$w" > "$w/real.sh"
rm -f "$w/samba.sh"; ln -s "$w/real.sh" "$w/samba.sh"
reset; MS_ONCE=1 sh "$w/matchi_samba.sh" run
chk "samba.sh symlink: not run" "$(cnt)" "0"
rm -f "$w/samba.sh"; cp "$w/real.sh" "$w/samba.sh"

rm -f "$w/hook.sh"
reset; MS_ONCE=1 sh "$w/matchi_samba.sh" run
chk "hook.sh gone: not run" "$(cnt)" "0"
chk "hook.sh gone: loop script removes itself" "$([ -e "$w/matchi_samba.sh" ] && echo y || echo n)" "n"
cp "$here/../app/src/main/assets/bin/matchi_samba.sh" "$w/matchi_samba.sh"; : > "$w/hook.sh"

reset; sh "$w/matchi_samba.sh"
i=0; while [ $i -lt 8 ] && [ "$(cnt)" -lt 1 ]; do sleep 1; i=$((i + 1)); done
cp "$w/pid" "$w/pid.1" 2>/dev/null
chk "no argument: starts in background and runs samba.sh" "$([ "$(cnt)" -ge 1 ] && echo y || echo n)" "y"
sleep 3
chk "loop repeats" "$([ "$(cnt)" -ge 3 ] && echo y || echo n)" "y"
sh "$w/matchi_samba.sh" run
chk "second start exits, same pid" "$(cat "$w/pid")" "$(cat "$w/pid.1")"
cp "$w/pid" "$w/pid.keep"
sh "$w/matchi_samba.sh"; sleep 1
chk "second background start keeps one loop" "$(cat "$w/pid")" "$(cat "$w/pid.keep")"
kill "$(cat "$w/pid")"; sleep 1
n=$(cnt); sleep 2
chk "killed loop stops" "$(cnt)" "$n"

echo 999999 > "$w/pid"
reset_ran=$(cnt); sh "$w/matchi_samba.sh"
i=0; while [ $i -lt 6 ] && [ "$(cnt)" -le "$reset_ran" ]; do sleep 1; i=$((i + 1)); done
chk "stale pid: loop starts" "$([ "$(cnt)" -gt "$reset_ran" ] && echo y || echo n)" "y"
cp "$w/pid" "$w/pid.new"; chk "stale pid replaced" "$([ "$(cat "$w/pid.new")" != 999999 ] && echo y || echo n)" "y"
kill "$(cat "$w/pid")"

reset; sh "$w/matchi_samba.sh" run & old=$!
sleep 1; echo 4242 > "$w/pid"; kill "$old"; wait "$old" 2>/dev/null
chk "old loop keeps a newer pid file" "$(cat "$w/pid" 2>/dev/null)" "4242"
rm -f "$w/pid"

ok_n=$(grep -c eval "$w/matchi_samba.sh"); chk "no eval" "$ok_n" "0"
[ $fail -eq 0 ] && echo "all pass" || { echo "FAILED"; exit 1; }
