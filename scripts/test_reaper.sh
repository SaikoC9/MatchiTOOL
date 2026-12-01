#!/bin/bash
# Phase 7 test (A): the uninstall reaper's wipe decision and safety rules, in a fake root folder (no device needed).
# Runs the REAL assets/bin/matchi_reaper.sh ("wipe" mode, MR_ROOT) against a fake getprop / pm / iptables / tc / stat and real decoy processes.
# Complements test_reaper_install.sh (install, update, stub, end to end) and test_reaper_snapshot.sh (plugin snapshot, path parity). Checks:
#   "gone" must be certain: app data present, device-encrypted data present, APK folder present, fresh updating marker, early boot (boot_completed=0,
#       ce_available=false), pm path with text / a bad exit code / a path = NOTHING is deleted (exit 2);
#   a clean wipe: boot entries, console rule, tc, files, stub, reaper folder, log gone; unrelated files and foreign firewall rules stay; second run changes nothing;
#   reinstall during the wipe (the data folder appears after the rules step): the wipe stops, files and tc are not touched;
#   symlinked matchitool folder: refused, the target stays; a foreign tc setup stays and only our filter priorities go;
#   a step that fails: stub, reaper folder and one-line log stay (exit 1), the next run finishes clean and removes them; the retry limit stops it;
#   the reaper does not kill its parent shell even when that is named like one of our programs, and ends a real decoy of that name.
set -u
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/.." && pwd)
work=$(mktemp -d)
fail=0
ok()  { echo "ok   $1"; }
bad() { echo "FAIL $1"; fail=1; }
cleanup() { for p in $(jobs -p 2>/dev/null); do kill -9 "$p" 2>/dev/null; done; rm -rf "$work"; }
trap cleanup EXIT
REAPER="$root/app/src/main/assets/bin/matchi_reaper.sh"
sh -n "$REAPER" || { echo "FAIL reaper does not parse"; exit 1; }

# ---- fakes (controlled through files in $work/ctl)
mkdir -p "$work/bin" "$work/ctl" "$work/decoy"
cat > "$work/bin/getprop" <<'F'
#!/bin/sh
d=$FAKE_CTL
case "$1" in sys.boot_completed) cat "$d/boot" 2>/dev/null || echo 1;; sys.user.0.ce_available) cat "$d/ce" 2>/dev/null || echo true;; *) echo;; esac
F
cat > "$work/bin/pm" <<'F'
#!/bin/sh
d=$FAKE_CTL
if [ "$1" = list ]; then [ -f "$d/pm_list" ] && cat "$d/pm_list" || printf 'package:android\npackage:com.other\n'; exit "$(cat "$d/pm_list_rc" 2>/dev/null || echo 0)"; fi
[ -f "$d/pm_out" ] && cat "$d/pm_out"
exit "$(cat "$d/pm_rc" 2>/dev/null || echo 1)"
F
cat > "$work/bin/ps" <<'F'
#!/bin/sh
[ "$*" = "-A -o PID,ARGS" ] && exec /usr/bin/ps -A -o pid,args
exec /usr/bin/ps "$@"
F
cat > "$work/bin/stat" <<'F'
#!/bin/sh
case "$2" in %u) echo 0;; *) echo "0 drwx------";; esac
F
cat > "$work/bin/iptables" <<'F'
#!/usr/bin/env python3
import sys, os
st = os.environ['FW_STATE'] + '.' + os.path.basename(sys.argv[0])
a = [x for x in sys.argv[1:]]; o = []; i = 0
while i < len(a):
    if a[i] == '-w':
        i += 1
        if i < len(a) and a[i].isdigit(): i += 1
        continue
    o.append(a[i]); i += 1
a = o; table = 'filter'
if len(a) >= 2 and a[0] == '-t': table = a[1]; a = a[2:]
# test hook: the app is "reinstalled" the first time the rule list is read
hook = os.environ.get('FAKE_CTL', '') + '/reinstall_on_iptables'
if os.path.exists(hook):
    os.makedirs(open(hook).read().strip(), exist_ok=True); os.remove(hook)
lines = [l.rstrip('\n') for l in open(st)] if os.path.exists(st) else []
def save(): open(st, 'w').write(''.join(l + '\n' for l in lines))
op, rest = a[0], a[1:]
if op == '-S':
    chain = rest[0] if rest else None
    for l in lines:
        t, r = l.split('|', 1)
        if t == table and (chain is None or r.startswith('-A ' + chain + ' ') or r == '-N ' + chain): print(r)
    sys.exit(0)
if op in ('-D', '-C'):
    target = table + '|-A ' + rest[0] + ' ' + ' '.join(rest[1:])
    if target in lines:
        if op == '-D': lines.remove(target); save()
        sys.exit(0)
    sys.exit(1)
if op == '-F':
    lines = [l for l in lines if not l.startswith(table + '|-A ' + rest[0] + ' ')]; save(); sys.exit(0)
if op == '-X':
    c = rest[0]
    if (table + '|-N ' + c) not in lines: sys.exit(1)
    for l in lines:
        if l.startswith(table + '|-A ' + c + ' ') or l.endswith(' -j ' + c): sys.exit(1)
    lines.remove(table + '|-N ' + c); save(); sys.exit(0)
sys.exit(2)
F
cp "$work/bin/iptables" "$work/bin/ip6tables"
# fake tc: state "qdisc|DEV|TEXT" and "filter|DEV|PRIO" (parent ffff:), every call logged; "qdisc del" fails while ctl/tc_fail exists
cat > "$work/bin/tc" <<'F'
#!/usr/bin/env python3
import sys, os
d = os.environ['FAKE_CTL']; st = d + '/tc_state'; a = sys.argv[1:]
open(d + '/tc_calls', 'a').write(' '.join(a) + '\n')
lines = [l.rstrip('\n') for l in open(st)] if os.path.exists(st) else []
def save(): open(st, 'w').write(''.join(l + '\n' for l in lines))
if a[:2] == ['qdisc', 'show']:
    dev = a[3]
    for l in lines:
        k, dv, t = l.split('|', 2)
        if k == 'qdisc' and dv == dev: print('qdisc ' + t)
    sys.exit(0)
if a[:2] == ['filter', 'show']:
    dev = a[3]
    for l in lines:
        k, dv, t = l.split('|', 2)
        if k == 'filter' and dv == dev: print('filter protocol ip pref %s u32 chain 0' % t)
    sys.exit(0)
if a[:2] == ['filter', 'del']:
    dev = a[3]; p = a[a.index('prio') + 1]
    lines = [l for l in lines if l != 'filter|%s|%s' % (dev, p)]; save(); sys.exit(0)
if a[:2] == ['qdisc', 'del']:
    if os.path.exists(d + '/tc_fail'): sys.exit(2)
    dev = a[3]; lines = [l for l in lines if not (l.startswith('qdisc|%s|' % dev))]; save(); sys.exit(0)
sys.exit(2)
F
# fake ip: state "rule|TEXT" (as "ip rule show" prints it), "link|NAME", "addr|DEV|CIDR" in ctl/ip_state; only what the reaper uses
cat > "$work/bin/ip" <<'F'
#!/usr/bin/env python3
import sys, os
d = os.environ['FAKE_CTL']; st = d + '/ip_state'; a = sys.argv[1:]
open(d + '/ip_calls', 'a').write(' '.join(a) + '\n')
lines = [l.rstrip('\n') for l in open(st)] if os.path.exists(st) else []
def save(): open(st, 'w').write(''.join(l + '\n' for l in lines))
if a and a[0] == '-4': a = a[1:]
if a[:2] == ['rule', 'show']:
    for l in lines:
        if l.startswith('rule|'): print(l[5:])
    sys.exit(0)
if a[:2] == ['rule', 'del']:
    pref = a[a.index('pref') + 1]; kind = a[a.index('pref') + 2]; net = a[a.index('pref') + 3]
    for l in lines:
        if l.startswith('rule|' + pref + ':') and (kind + ' ' + net) in l:
            lines.remove(l); save(); sys.exit(0)
    sys.exit(2)
if a[:2] == ['addr', 'show']:
    dev = a[3]
    for l in lines:
        if l.startswith('addr|' + dev + '|'): print('    inet ' + l.split('|')[2] + ' scope global ' + dev)
    sys.exit(0)
if a[:2] == ['addr', 'del']:
    dev = a[a.index('dev') + 1]; t = 'addr|%s|%s' % (dev, a[2])
    if t in lines: lines.remove(t); save(); sys.exit(0)
    sys.exit(2)
if a[:2] == ['link', 'show']:
    sys.exit(0 if ('link|' + a[3]) in lines else 1)
if a[:2] == ['link', 'set']:
    sys.exit(0)
if a[:2] == ['link', 'del']:
    t = 'link|' + a[3]
    if t in lines: lines.remove(t); save(); sys.exit(0)
    sys.exit(1)
sys.exit(2)
F
chmod +x "$work/bin/"*
export PATH="$work/bin:$PATH" FW_STATE="$work/fw" FAKE_CTL="$work/ctl" MR_WATCH_S=1 MR_CONFIRM_S=1 MR_SETTLE_S=0 MR_RETRY_S=2

B="$work/data/local/matchitool"; D="$B/reaper"; STUB="$work/data/adb/service.d/matchi_reaper.sh"; LOGD="$work/data/adb/service.d/matchi_logd.sh"; LOGF="$work/data/local/matchitool-uninstall.log"
PKG=com.matchi.tool
fw() { cat "$work/fw.iptables" 2>/dev/null; }
tcs() { cat "$work/ctl/tc_state" 2>/dev/null; }
wipe() { env MR_ROOT="$work" sh "$REAPER" wipe; }
alive() { st=$(ps -o stat= -p "$1" 2>/dev/null); [ -n "$st" ] || return 1; case $st in Z*) return 1;; esac; return 0; }

world() {   # a fresh fake phone: the app is gone, everything root-side is still there
  rm -rf "$work/data" "$work/elsewhere" "$work"/fw.* "$work/ctl"/* "$work/parent_done" "$work/parent_rc"
  mkdir -p "$work/data/local/tmp" "$work/data/adb/service.d" "$work/data/app" "$D" "$B/bootlogs" "$B/boot.d" "$work/elsewhere"
  echo x > "$B/boot.sh"; echo x > "$B/boot.d/p.sh"; echo x > "$B/bootlogs/a.log"; echo x > "$B/keepme"
  echo x > "$D/matchi_reaper.sh"; echo x > "$STUB"; echo x > "$LOGD"; echo x > "$work/data/adb/service.d/other.sh"
  echo x > "$work/data/local/tmp/mt_isms.sh"; echo x > "$work/data/local/tmp/curl"; echo x > "$work/data/local/keep.txt"
  for bd in matchi_ttl matchi_dpi matchi_lock matchi_boot; do mkdir -p "$work/data/local/$bd"; echo x > "$work/data/local/$bd/f"; done
  mkdir -p "$work/data/local/adguardhome/data" "$work/data/local/adguardhome2"; echo x > "$work/data/local/adguardhome/data/f"; echo x > "$work/data/local/adguardhome2/f"
  echo x > "$work/elsewhere/x"
  cat > "$work/fw.iptables" <<FW
filter|-A INPUT -i br0 -p tcp -m tcp --dport 2334 -j ACCEPT
filter|-A INPUT -i usb0 -p tcp -m tcp --dport 2334 -j ACCEPT
filter|-A INPUT -i wlan0 -p tcp -m tcp --dport 2334 -j ACCEPT
filter|-A INPUT -p tcp --dport 22 -j ACCEPT
nat|-A PREROUTING -i br0 -p tcp --dport 80 -j REDIRECT --to-ports 8080
FW
  : > "$work/fw.ip6tables"
  printf 'qdisc|br0|htb 1: root refcnt 2 r2q 10\nfilter|wlan0|1005\nfilter|wlan0|1300\nfilter|wlan0|5\nfilter|usb0|2000\nfilter|usb0|1255\n' > "$work/ctl/tc_state"
  echo 1 > "$work/ctl/boot"; echo true > "$work/ctl/ce"; echo 1 > "$work/ctl/pm_rc"
}
untouched() {   # nothing of ours was deleted
  [ -f "$B/boot.sh" ] && [ -f "$B/keepme" ] && [ -f "$D/matchi_reaper.sh" ] && [ -f "$STUB" ] && [ -f "$LOGD" ] && [ -f "$work/data/local/tmp/mt_isms.sh" ] \
    && fw | grep -q 'dport 2334' && tcs | grep -q 'htb 1:' && [ ! -e "$LOGF" ]
}

# ======================================================================== A. "gone" must be certain
refuse() {   # name, then the setup is already done: the wipe must exit 2 and delete nothing
  wipe; rc=$?
  [ "$rc" = 2 ] && untouched && ok "$1: nothing deleted (exit 2)" || bad "$1: exit $rc, untouched=$(untouched && echo yes || echo no)"
}
world; mkdir -p "$work/data/data/$PKG"; printf 'package:android\npackage:%s\n' "$PKG" > "$work/ctl/pm_list"; refuse "uninstalled with data kept (pm list packages -u knows it)"
world; printf 'Error: not running\n' > "$work/ctl/pm_list"; echo 1 > "$work/ctl/pm_list_rc"; refuse "pm list packages fails"
world; : > "$work/ctl/pm_list"; refuse "pm list packages empty (unknown)"
world; mkdir -p "$work/data/data/$PKG/files" "$work/data/user_de/0/$PKG"; echo x > "$work/data/data/$PKG/files/f"; wipe; rc=$?
[ "$rc" = 0 ] && [ ! -e "$work/data/data/$PKG" ] && [ ! -e "$work/data/user_de/0/$PKG" ] && [ ! -e "$B" ] && ok "orphan app data folder: wiped and removed" || bad "orphan data folder blocked the wipe (exit $rc)"
world; mkdir -p "$work/data/app/~~x/$PKG-1";       refuse "APK folder present (/data/app/*/pkg-*)"
world; mkdir -p "$work/data/app/$PKG-1";           refuse "APK folder present (old layout)"
world; echo "$(date +%s)" > "$B/updating";         wipe; rc=$?
[ "$rc" = 2 ] && [ -f "$B/boot.sh" ] && [ -f "$STUB" ] && ok "fresh updating marker: nothing deleted" || bad "updating marker ignored (exit $rc)"
world; echo $(( $(date +%s) - 3600 )) > "$B/updating"; wipe; rc=$?
[ "$rc" = 0 ] && [ ! -e "$B" ] && ok "old updating marker (1 h): does not stop the wipe" || bad "stale marker blocked the wipe (exit $rc)"
world; echo 0 > "$work/ctl/boot";                  refuse "early boot: boot_completed=0, app data not visible yet"
world; echo false > "$work/ctl/ce";                refuse "early boot: user storage not unlocked (ce_available=false)"
world; echo "Error: package service not running" > "$work/ctl/pm_out"; refuse "pm path prints an error"
world; echo "package:/data/app/x/base.apk" > "$work/ctl/pm_out"; echo 0 > "$work/ctl/pm_rc"; refuse "pm path still finds the package"
world; echo 255 > "$work/ctl/pm_rc";               refuse "pm path exits 255 with no text"
world; echo 0 > "$work/ctl/pm_rc";                 wipe; rc=$?
[ "$rc" = 0 ] && ok "pm path exit 0 with no text counts as gone (same as exit 1)" || bad "pm exit 0 / no text: exit $rc"

# ======================================================================== B. a clean wipe, and a second run
world
start() { MATCHI_PLUGIN=Other.js sleep 300 & d3=$!; sleep 300 & d4=$!; ln -sf /bin/sleep "$work/decoy/matchi-guard"; "$work/decoy/matchi-guard" 300 & d1=$!
  ln -sf /bin/sleep "$work/decoy/AdGuardHome"; "$work/decoy/AdGuardHome" 300 & d5=$!
  printf 'while :; do mkdir -p "%s/data/local/matchi_lock"; sleep 0.2; done\n' "$work" > "$work/data/local/matchi_ttl/ttl.sh"   # Bypass watch loop that recreates the lock folder
  sh "$work/data/local/matchi_ttl/ttl.sh" watch & d6=$!; sleep 1; }
start
wipe; rc=$?
[ "$rc" = 0 ] && ok "wipe finished clean (exit 0)" || bad "wipe exit $rc"
[ ! -e "$B" ] && [ ! -e "$STUB" ] && [ ! -e "$LOGD" ] && [ ! -e "$LOGF" ] && [ ! -e "$work/data/local/tmp/mt_isms.sh" ] && ok "folder, reaper, both boot scripts, log and legacy temp file gone" || bad "left: $(find "$work/data" -name '*atchi*' -o -name 'mt_*' | tr '\n' ' ')"
fw | grep -q -e '-i br0 .*dport 2334' -e '-i usb0 .*dport 2334' && bad "console port rule still there" || ok "console port rules removed (br0 and usb0: hotspot / tether side)"
fw | grep -q '\-i wlan0 .*dport 2334' && ok "rule on wlan0 (not a hotspot-side interface) is not ours to remove" || bad "wlan0 rule removed"
fw | grep -q 'dport 22 ' && fw | grep -q 'dport 80' && ok "other firewall rules kept" || bad "foreign firewall rule removed"
tcs | grep -q 'qdisc|br0' && bad "our htb root qdisc still there" || ok "our htb 1: root qdisc removed"
tcs | grep -q 'filter|wlan0|1005' || tcs | grep -q 'filter|usb0|1255' && bad "our ingress filter still there" || ok "our ingress filters (1005, 1300, 1255) removed"
tcs | grep -q 'filter|wlan0|5$' && tcs | grep -q 'filter|usb0|2000' && ok "foreign ingress filters (prio 5, 2000) kept" || bad "foreign ingress filter removed"
! alive $d1 && ok "program named matchi-guard stopped" || bad "matchi-guard decoy still running"
! alive $d5 && ok "program named AdGuardHome stopped" || bad "AdGuardHome decoy still running"
[ ! -e "$work/data/local/adguardhome" ] && ok "AdGuard Home data folder removed (even with an empty plugin snapshot)" || bad "adguardhome folder left"
[ -f "$work/data/local/adguardhome2/f" ] && ok "look-alike folder adguardhome2 kept" || bad "adguardhome2 removed"
! alive $d6 && ok "Bypass script loop (matchi_ttl/ttl.sh watch) stopped" || bad "Bypass script loop still running"
sleep 1; [ ! -e "$work/data/local/matchi_lock" ] && ok "matchi_lock stays gone (nothing recreates it)" || bad "matchi_lock came back"
alive $d3 && alive $d4 && ok "other tag and plain process left alone" || bad "unrelated process killed"
[ ! -e "$work/data/local/matchi_ttl" ] && [ ! -e "$work/data/local/matchi_dpi" ] && [ ! -e "$work/data/local/matchi_lock" ] && [ ! -e "$work/data/local/matchi_boot" ] && ok "Bypass folders (matchi_ttl, matchi_dpi, matchi_lock, matchi_boot) removed" || bad "Bypass folders left: $(ls "$work/data/local" | tr '\n' ' ')"
[ -f "$work/data/local/keep.txt" ] && [ -f "$work/data/local/tmp/curl" ] && [ -f "$work/data/adb/service.d/other.sh" ] && ok "unrelated files kept" || bad "unrelated file removed"
cp "$work/fw.iptables" "$work/fw.before"; tcs > "$work/tc.before"; find "$work/data" | sort > "$work/tree.before"
wipe; rc=$?
find "$work/data" | sort > "$work/tree.after"
[ "$rc" = 0 ] && cmp -s "$work/fw.before" "$work/fw.iptables" && [ "$(tcs)" = "$(cat "$work/tc.before")" ] && cmp -s "$work/tree.before" "$work/tree.after" && ok "second run changes nothing (exit 0)" || bad "second run: exit $rc or something changed"
kill $d3 $d4 $d5 $d6 2>/dev/null; wait $d3 $d4 $d5 $d6 2>/dev/null

# ======================================================================== C. reinstall during the wipe
world; echo "$work/data/app/~~x/$PKG-1" > "$work/ctl/reinstall_on_iptables"
wipe; rc=$?
[ "$rc" = 2 ] && ok "app came back after the rules step: wipe stopped (exit 2)" || bad "reinstall mid-wipe: exit $rc"
[ -f "$B/keepme" ] && [ -f "$B/bootlogs/a.log" ] && [ -f "$work/data/local/tmp/mt_isms.sh" ] && ok "... data files were not deleted" || bad "files deleted after the app came back"
tcs | grep -q 'htb 1:' && ok "... traffic control was not touched" || bad "tc cleaned after the app came back"
[ -f "$D/matchi_reaper.sh" ] && [ -f "$STUB" ] && ok "... reaper and stub stay for the reinstalled app" || bad "reaper or stub deleted"
[ ! -e "$B/boot.sh" ] && ok "(boot entries go first, by design: they are the first step)" || bad "boot.sh still there"

# ======================================================================== D. traps: symlinked folder, foreign tc
world; rm -rf "$B"; ln -s "$work/elsewhere" "$B"
wipe; rc=$?
[ "$rc" = 1 ] && [ -f "$work/elsewhere/x" ] && ok "matchitool folder is a symlink: target untouched, wipe reports incomplete (exit 1)" || bad "symlink trap: exit $rc, target $(ls "$work/elsewhere" 2>&1 | tr '\n' ' ')"
world; printf 'qdisc|br0|fq_codel 0: root refcnt 2\nfilter|wlan0|1005\n' > "$work/ctl/tc_state"; : > "$work/ctl/tc_calls"
wipe; rc=$?
grep -q 'qdisc del' "$work/ctl/tc_calls" && bad "tc qdisc del was called for a qdisc that is not htb 1:" || ok "foreign root qdisc (fq_codel): never deleted"
tcs | grep -q 'fq_codel' && ok "foreign root qdisc still there" || bad "foreign qdisc gone"
tcs | grep -q 'filter|wlan0|1005' && bad "our filter prio 1005 stayed" || ok "our filter priority still removed on its own"
world; rm -f "$work/ctl/tc_state"; wipe; rc=$?
[ "$rc" = 0 ] && ok "no tc state at all: wipe finishes clean" || bad "no tc state: exit $rc"

# ======================================================================== E. a failing step: keep the stub, retry, finish
world; touch "$work/ctl/tc_fail"
wipe; rc=$?
[ "$rc" = 1 ] && ok "tc cannot be removed: wipe reports incomplete (exit 1)" || bad "failing step: exit $rc"
[ -f "$STUB" ] && [ -f "$D/matchi_reaper.sh" ] && ok "... boot stub and reaper stay for the retry" || bad "stub or reaper deleted before the wipe was clean"
[ -f "$LOGF" ] && [ "$(wc -l < "$LOGF")" = 1 ] && grep -q 'retry=1' "$LOGF" && grep -q 'tc-root' "$LOGF" && ok "... one-line log names the leftover (retry=1, tc-root)" || bad "log: $(cat "$LOGF" 2>&1)"
[ ! -e "$B/keepme" ] && [ ! -e "$B/boot.sh" ] && ok "... everything else was still wiped" || bad "other files were not wiped"
wipe; rc=$?; grep -q 'retry=2' "$LOGF" && ok "second failing run counts retry=2 (the counter is not reset by helper loops)" || bad "retry counter: $(cat "$LOGF" 2>&1)"
rm -f "$work/ctl/tc_fail"
wipe; rc=$?
[ "$rc" = 0 ] && [ ! -e "$STUB" ] && [ ! -e "$D" ] && [ ! -e "$LOGF" ] && [ ! -e "$B" ] && ok "next run is clean: stub, reaper folder, log and folder removed" || bad "retry did not finish (exit $rc): $(find "$work/data" -name '*atchi*' | tr '\n' ' ')"
world; touch "$work/ctl/tc_fail"
for i in 1 2 3 4 5; do wipe >/dev/null; done
grep -q 'retry=5' "$LOGF" && ok "five failing runs in a row reach retry=5" || bad "counter after 5 runs: $(cat "$LOGF" 2>&1)"
world; touch "$work/ctl/tc_fail"; echo "2026-01-01 00:00:00 retry=5 left=tc-root " > "$LOGF"
wipe; rc=$?
[ "$rc" = 0 ] && ok "after 5 tries the last pass ends the watching (exit 0)" || bad "retry limit: exit $rc"
[ ! -e "$STUB" ] && [ ! -e "$D" ] && [ ! -e "$B" ] && [ ! -e "$B/keepme" ] && ok "... and it does NOT leave the folder, the reaper or the boot stub behind (the old hole)" || bad "gave up but left files: $(find "$work/data" -name '*atchi*' | tr '\n' ' ')"
[ -f "$LOGF" ] && grep -q 'gave-up left=.*tc-root' "$LOGF" && ! grep -q 'retry=' "$LOGF" && [ "$(wc -l < "$LOGF")" = 1 ] && ok "... only the one-line log stays and names what is left (gave-up, tc-root)" || bad "give-up log: $(cat "$LOGF" 2>&1)"

# ======================================================================== G. OpenWrt VM plugin: made inside owrt-vm.sh, so only the reaper's own list can undo it
OW="$work/data/local/matchi_owrt"
owrt_world() {
  world
  mkdir -p "$OW/run" "$work/proc/sys/net/ipv4" "$work/sys/module/kvm/parameters" "$work/dev/net"
  echo x > "$OW/rootfs.img"; echo x > "$OW/Image"; echo x > "$OW/vm.conf"; echo 0 > "$OW/run/ip_forward"; echo 200000 > "$OW/run/halt_poll_ns"; : > "$OW/run/tun_link"
  echo 1 > "$work/proc/sys/net/ipv4/ip_forward"; echo 0 > "$work/sys/module/kvm/parameters/halt_poll_ns"; ln -s /dev/null "$work/dev/net/tun"
  mkdir -p "$work/data/local/matchi_owrt2"; echo x > "$work/data/local/matchi_owrt2/f"
  cat >> "$work/fw.iptables" <<FW
filter|-N OWRT_FWD
filter|-A FORWARD -j OWRT_FWD
filter|-A OWRT_FWD -i br0 -o br0 -j ACCEPT
filter|-A OWRT_FWD -i owrt-wan -o sipa_eth0 -j ACCEPT
filter|-N OWRT_IN
filter|-A INPUT -j OWRT_IN
filter|-A OWRT_IN -i br0 -p udp -m udp --dport 67 -j DROP
nat|-N OWRT_NAT
nat|-A POSTROUTING -j OWRT_NAT
nat|-A OWRT_NAT -s 192.168.66.0/24 -o sipa_eth0 -j MASQUERADE
nat|-N OWRT_PRE
nat|-A PREROUTING -j OWRT_PRE
nat|-A OWRT_PRE -i br0 -p tcp -m tcp --dport 2223 -j DNAT --to-destination 192.168.66.2:22
FW
  printf 'rule|0:\tfrom all lookup local\nrule|5000:\tfrom all to 192.168.66.0/24 lookup main\nrule|5001:\tfrom 192.168.66.0/24 to 192.168.0.0/24 lookup br0\nrule|5002:\tfrom 192.168.66.0/24 lookup sipa_eth0\nrule|5001:\tfrom 10.9.9.0/24 lookup other\nrule|5100:\tfrom all to 192.168.66.0/24 lookup main\nrule|32766:\tfrom all lookup main\nlink|owrt-lan\nlink|owrt-wan\nlink|br0\naddr|br0|192.168.0.1/24\naddr|br0|192.168.88.2/24\n' > "$work/ctl/ip_state"
}
owrt_world
ln -sf /bin/sleep "$OW/cloud-hypervisor"; "$OW/cloud-hypervisor" 300 & o1=$!
printf 'while :; do sleep 1; done\n' > "$OW/owrt-vm.sh"; sh "$OW/owrt-vm.sh" boot & o2=$!
ln -sf /bin/sleep "$work/decoy/cloud-hypervisor"; "$work/decoy/cloud-hypervisor" 300 & o3=$!
sleep 1
env MR_ROOT="$work" sh "$REAPER" wipe; rc=$?
[ "$rc" = 0 ] && ok "OpenWrt VM left running with its network up: wipe finishes clean (exit 0)" || bad "OpenWrt wipe: exit $rc, left: $(cat "$LOGF" 2>&1)"
! alive $o1 && ! alive $o2 && ok "VM process (cloud-hypervisor) and its manager script (owrt-vm.sh boot) stopped" || bad "OpenWrt VM process still running"
alive $o3 && ok "a cloud-hypervisor that does NOT run from the plugin folder is left alone" || bad "foreign cloud-hypervisor killed"
[ ! -e "$OW" ] && ok "/data/local/matchi_owrt removed (VM files, run/, vm.conf), even with an empty plugin snapshot" || bad "matchi_owrt left: $(ls "$OW" 2>&1 | tr '\n' ' ')"
[ -f "$work/data/local/matchi_owrt2/f" ] && ok "look-alike folder matchi_owrt2 kept" || bad "matchi_owrt2 removed"
fw | grep -q 'OWRT_' && bad "OWRT_ chains or jumps still in the filter table: $(fw | grep OWRT_ | tr '\n' ' ')" || ok "OWRT_FWD / OWRT_IN (the DHCP drop on br0) / OWRT_NAT / OWRT_PRE and their jumps removed"
fw | grep -q 'dport 22 ' && fw | grep -q 'dport 80' && ok "foreign firewall rules kept" || bad "foreign firewall rule removed"
ipst=$(cat "$work/ctl/ip_state" 2>/dev/null)
echo "$ipst" | grep -q -e '^rule|5000:' -e 'rule|5002:' -e 'rule|5001:.*192.168.66.0/24' && bad "policy rules of the VM still there" || ok "policy rules 5000-5002 for 192.168.66.0/24 removed"
echo "$ipst" | grep -q 'rule|5001:.*10.9.9.0/24' && echo "$ipst" | grep -q 'rule|5100:' && echo "$ipst" | grep -q 'rule|32766:' && ok "foreign rules kept (same pref 5001 with another net, pref 5100, main)" || bad "foreign ip rule removed: $ipst"
echo "$ipst" | grep -q '^link|owrt-' && bad "owrt-lan / owrt-wan still there" || ok "tap interfaces owrt-lan and owrt-wan removed"
echo "$ipst" | grep -q '^addr|br0|192.168.88.2/24' && bad "192.168.88.2 still on br0" || ok "192.168.88.2 taken off br0"
echo "$ipst" | grep -q '^addr|br0|192.168.0.1/24' && echo "$ipst" | grep -q '^link|br0' && ok "br0 itself and its own address 192.168.0.1 untouched" || bad "br0 damaged: $ipst"
[ "$(cat "$work/proc/sys/net/ipv4/ip_forward")" = 0 ] && [ "$(cat "$work/sys/module/kvm/parameters/halt_poll_ns")" = 200000 ] && ok "ip_forward and KVM halt polling put back to the values the VM manager saved" || bad "saved values not restored: fwd=$(cat "$work/proc/sys/net/ipv4/ip_forward") halt=$(cat "$work/sys/module/kvm/parameters/halt_poll_ns")"
[ ! -L "$work/dev/net/tun" ] && ok "/dev/net/tun link the VM manager made is removed" || bad "tun link left"
kill $o3 2>/dev/null; wait $o3 2>/dev/null
# a VM whose network cannot be undone must not keep the folder for ever: five failing runs, then the last pass removes the files
owrt_world; touch "$work/ctl/tc_fail"
for i in 1 2 3 4 5; do wipe >/dev/null; done
wipe; rc=$?
[ "$rc" = 0 ] && [ ! -e "$B" ] && [ ! -e "$OW" ] && [ ! -e "$STUB" ] && ok "OpenWrt leftovers + failing step: after the last try folder, VM folder and stub are still gone" || bad "folders kept after give-up (exit $rc): $(find "$work/data" -name '*atchi*' | tr '\n' ' ')"
# no ip tool at all: the OpenWrt step must not break the wipe
owrt_world; mv "$work/bin/ip" "$work/bin/ip.off"
wipe; rc=$?; mv "$work/bin/ip.off" "$work/bin/ip"
[ "$rc" = 0 ] && ok "no ip command on the phone: wipe still finishes clean" || bad "no ip: exit $rc"

# ======================================================================== F. the reaper never kills itself or its parent
world
ln -sf /bin/sh "$work/decoy/matchi-guard"
"$work/decoy/matchi-guard" -c "env MR_ROOT='$work' sh '$REAPER' wipe; echo \$? > '$work/parent_rc'; echo done > '$work/parent_done'" &
pp=$!
for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do [ -f "$work/parent_done" ] && break; sleep 1; done
[ -f "$work/parent_done" ] && [ "$(cat "$work/parent_rc")" = 0 ] && ok "parent shell named matchi-guard survived the wipe and saw exit 0" || bad "parent was killed or the wipe failed (rc=$(cat "$work/parent_rc" 2>&1))"
wait $pp 2>/dev/null
[ ! -e "$B" ] && ok "... and the wipe itself was complete" || bad "wipe incomplete with a same-named parent"

[ "$fail" = 0 ] && echo "reaper wipe tests passed" || { echo "reaper wipe tests FAILED"; exit 1; }
