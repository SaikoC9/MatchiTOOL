#!/bin/sh
set -u
here=$(cd "$(dirname "$0")" && pwd)
src="$here/../app/src/main/assets/bin/hook.sh"
w=$(mktemp -d); trap 'rm -rf "$w"' EXIT
fail=0
ok()  { echo "ok   $1"; }
bad() { echo "FAIL $1"; fail=1; }
chk() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1 (got '$2', want '$3')"; fi; }

mkdir -p "$w/app/jobs" "$w/d" "$w/bin" "$w/src/a" "$w/src/b"
sed -e "s#^APP=.*#APP=$w/app#" -e "s#^D=.*#D=$w/d#" -e "s#^MNT=.*#MNT=$w/mounts#" \
  -e "s#/sdcard/DCIM#$w/src/a#; s#/mnt/media_rw#$w/src/b#; s#/storage/sdcard0#$w/src/none#" \
  -e "s#/data/SAMBA_SHARE#$w/share#g" -e "s#com.matchi.tool/.MainActivity#x/.y#" "$src" > "$w/hook.sh"
: > "$w/mounts"
cat > "$w/bin/mount" <<M
#!/bin/sh
echo "\$3 \$4 bind" >> $w/mounts; echo "mount \$*" >> $w/calls
M
cat > "$w/bin/umount" <<M
#!/bin/sh
grep -v " \$1 " $w/mounts > $w/m2; mv $w/m2 $w/mounts; echo "umount \$*" >> $w/calls
M
cat > "$w/bin/pm" <<M
#!/bin/sh
echo "pm \$*" >> $w/calls; wc -c > $w/pm_in; [ -f $w/pm_fail ] && { echo "Failure [x]"; exit 1; }; echo Success
M
cat > "$w/bin/am" <<M
#!/bin/sh
echo "am \$*" >> $w/calls
M
chmod +x "$w/bin/"*
run() { PATH="$w/bin:$PATH" sh "$w/hook.sh"; }
res() { cat "$w/app/jobs/$1.res" 2>/dev/null; }

printf 'job=mounts_on\n' > "$w/app/jobs/1.job"
run
chk "mounts_on result" "$(res 1)" "ok"
chk "mounts_on job removed" "$(ls "$w/app/jobs"/*.job 2>/dev/null | wc -l | tr -d ' ')" "0"
chk "mounts_on mounts the two sources" "$(wc -l < "$w/mounts" | tr -d ' ')" "2"
chk "mounts_on skips missing source" "$(grep -c none "$w/mounts")" "0"
printf 'job=mounts_on\n' > "$w/app/jobs/2.job"
run
chk "second mounts_on adds nothing" "$(wc -l < "$w/mounts" | tr -d ' ')" "2"
printf 'job=mounts_off\n' > "$w/app/jobs/3.job"
run
chk "mounts_off result" "$(res 3)" "ok"
chk "mounts_off unmounts all" "$(wc -l < "$w/mounts" | tr -d ' ')" "0"

printf 'job=rm -rf /\n' > "$w/app/jobs/4.job"
printf 'job=\n' > "$w/app/jobs/5.job"
printf 'job=mounts_on;id\n' > "$w/app/jobs/6.job"
printf 'nonsense\n' > "$w/app/jobs/7.job"
: > "$w/calls"
run
for i in 4 5 6 7; do chk "unknown job $i ignored" "$(res $i)" "err unknown job"; done
chk "unknown jobs ran nothing" "$(wc -c < "$w/calls" | tr -d ' ')" "0"
chk "unknown jobs logged" "$(grep -c 'unknown job' "$w/d/hook.log")" "4"
chk "unknown jobs removed" "$(ls "$w/app/jobs"/*.job 2>/dev/null | wc -l | tr -d ' ')" "0"

printf 'job=mounts_on\n' > "$w/app/jobs/abc.job"
printf 'job=mounts_on\n' > "$w/app/jobs/1x.job"
run
chk "bad job id removed, nothing mounted" "$(ls "$w/app/jobs"/*.job 2>/dev/null | wc -l | tr -d ' ') $(wc -l < "$w/mounts" | tr -d ' ')" "0 0"
head -c 600 /dev/zero | tr '\0' a > "$w/big"; { printf 'job=mounts_on\n#'; cat "$w/big"; } > "$w/app/jobs/8.job"
run
chk "big job refused" "$(res 8) $(wc -l < "$w/mounts" | tr -d ' ')" "err bad job 0"

ln -s "$w/target" "$w/app/jobs/9.job"
printf 'job=mounts_on\n' > "$w/target"
run
chk "symlink job ignored" "$(wc -l < "$w/mounts" | tr -d ' ')" "0"
rm -f "$w/app/jobs/9.job" "$w/target"
printf 'job=mounts_on\n' > "$w/app/jobs/10.job"
echo keep > "$w/victim"; ln -s "$w/victim" "$w/app/jobs/10.res"
run
chk "result symlink not followed" "$(cat "$w/victim")" "keep"
rm -f "$w/app/jobs/10.res" "$w/victim"; : > "$w/mounts"

apk="$w/app/pending.apk"
printf 'fake apk data' > "$apk"
good=$(sha256sum "$apk" | cut -d' ' -f1)
: > "$w/calls"
printf 'job=install_apk\napk=pending.apk\nsha=%s\n' "$good" > "$w/app/jobs/20.job"
run
chk "install ok result" "$(res 20)" "ok"
chk "install ran pm install -r only" "$(grep '^pm' "$w/calls")" "pm install -r -S 13"
chk "install fed the exact file" "$(cat "$w/pm_in" | tr -d ' ')" "13"
chk "install apk removed" "$([ -e "$apk" ] && echo y || echo n)" "n"
chk "install temp removed" "$([ -e "$w/d/hooktmp/job.apk" ] && echo y || echo n)" "n"

printf 'fake apk data' > "$apk"; : > "$w/calls"
printf 'job=install_apk\napk=pending.apk\nsha=%064d\n' 0 > "$w/app/jobs/21.job"
run
chk "bad sha: refused" "$(res 21)" "err sha mismatch"
chk "bad sha: pm not called" "$(grep -c '^pm' "$w/calls")" "0"
chk "bad sha: apk removed" "$([ -e "$apk" ] && echo y || echo n)" "n"

printf 'fake apk data' > "$apk"
for bad in "" "XYZ" "$(echo $good | tr a-f A-F)" "${good}00" "$(echo $good | cut -c1-63)"; do
  printf 'job=install_apk\napk=pending.apk\nsha=%s\n' "$bad" > "$w/app/jobs/22.job"
  run
  chk "malformed sha '$bad'" "$(res 22)" "err bad sha"
done
printf 'job=install_apk\napk=../x.apk\nsha=%s\n' "$good" > "$w/app/jobs/23.job"
run
chk "other apk name refused" "$(res 23)" "err bad apk name"
rm -f "$apk"
printf 'job=install_apk\napk=pending.apk\nsha=%s\n' "$good" > "$w/app/jobs/24.job"
run
chk "missing apk" "$(res 24)" "err no apk"
printf 'fake apk data' > "$w/real.apk"; ln -s "$w/real.apk" "$apk"
printf 'job=install_apk\napk=pending.apk\nsha=%s\n' "$good" > "$w/app/jobs/25.job"
run
chk "symlink apk refused" "$(res 25)" "err no apk"
rm -f "$apk"

printf 'fake apk data' > "$apk"; touch "$w/pm_fail"
printf 'job=install_apk\napk=pending.apk\nsha=%s\n' "$good" > "$w/app/jobs/26.job"
run
chk "pm failure reported" "$(res 26 | cut -c1-12)" "err install:"
rm -f "$w/pm_fail"

mkdir "$w/d/hook.lock"
printf 'job=mounts_on\n' > "$w/app/jobs/30.job"
run
chk "lock held: nothing runs" "$(wc -l < "$w/mounts" | tr -d ' ')" "0"
rmdir "$w/d/hook.lock"
run
chk "lock free: job runs" "$(wc -l < "$w/mounts" | tr -d ' ')" "2"
chk "lock released" "$([ -d "$w/d/hook.lock" ] && echo y || echo n)" "n"

rm -rf "$w/app/jobs"
run; chk "no jobs folder: exits clean" "$?" "0"
mkdir "$w/app/jobs"
chk "empty jobs folder: exits clean" "$(run; echo $?)" "0"

chk "hook.sh parses" "$(sh -n "$src" && echo y)" "y"
for p in '/sdcard/DCIM|/data/SAMBA_SHARE/Internal' '/mnt/media_rw|/data/SAMBA_SHARE/External' '/storage/sdcard0|/data/SAMBA_SHARE/SDCard'; do
  a=${p%%|*}; b=${p##*|}
  chk "fixed pair $a" "$(grep -c "^  mt $a \"$b\" || rc=1" "$src") $(grep -c "^  um \"$b\" || rc=1" "$src")" "1 1"
done
[ "$fail" = 0 ] && echo "hook.sh tests passed" || { echo "hook.sh tests FAILED"; exit 1; }
