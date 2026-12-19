#!/system/bin/sh
APP=/data/data/com.matchi.tool/files/hook
D=/data/local/matchitool
MNT=/proc/mounts
J=$APP/jobs
LOG=$D/hook.log
T=$D/hooktmp
L=$D/hook.lock
log() { echo "$(date +%s) $*" >> "$LOG" 2>/dev/null; }
res() { rm -f "$J/$1.res"; ( set -C; printf '%s\n' "$2" > "$J/$1.res" ) 2>/dev/null || return 0; chown "$u:$g" "$J/$1.res" 2>/dev/null; chmod 600 "$J/$1.res" 2>/dev/null; }
mt() { [ -d "$1" ] || return 0; grep -q " $2 " "$MNT" && return 0; e=$(mkdir -p "$2" && mount -o bind "$1" "$2" 2>&1) || { echo "mount $2: $e"; return 1; }; }
um() { grep -q " $1 " "$MNT" || return 0; umount "$1" 2>/dev/null || umount -l "$1" || { echo "umount $1"; return 1; }; }
mounts_on() {
  rc=0
  mt /sdcard/DCIM "/data/SAMBA_SHARE/Internal" || rc=1
  mt /mnt/media_rw "/data/SAMBA_SHARE/External" || rc=1
  mt /storage/sdcard0 "/data/SAMBA_SHARE/SDCard" || rc=1
  return $rc
}
mounts_off() {
  rc=0
  um "/data/SAMBA_SHARE/Internal" || rc=1
  um "/data/SAMBA_SHARE/External" || rc=1
  um "/data/SAMBA_SHARE/SDCard" || rc=1
  return $rc
}
install_apk() {
  [ "$1" = pending.apk ] || { echo "bad apk name"; return 1; }
  case "$2" in ""|*[!0-9a-f]*) echo "bad sha"; return 1;; esac
  [ "${#2}" -eq 64 ] || { echo "bad sha"; return 1; }
  command -v sha256sum >/dev/null 2>&1 || { echo "no sha256sum"; return 1; }
  f=$APP/$1
  [ -f "$f" ] && [ ! -L "$f" ] || { echo "no apk"; return 1; }
  mkdir -p "$T" && chmod 700 "$T" || { echo "no temp folder"; return 1; }
  rm -f "$T/job.apk"
  cp "$f" "$T/job.apk" || { echo "copy failed"; return 1; }
  rm -f "$f"
  got=$(sha256sum "$T/job.apk" | cut -d' ' -f1)
  [ "$got" = "$2" ] || { rm -f "$T/job.apk"; echo "sha mismatch"; return 1; }
  sz=$(wc -c < "$T/job.apk")
  o=$(pm install -r -S "$sz" < "$T/job.apk" 2>&1); rc=$?
  rm -f "$T/job.apk"
  [ $rc -eq 0 ] && am start --user 0 -n com.matchi.tool/.MainActivity >/dev/null 2>&1
  [ $rc -eq 0 ] || echo "install: $o"
  return $rc
}

[ -d "$J" ] && [ ! -L "$J" ] || exit 0
mkdir -p "$D" 2>/dev/null
find "$L" -maxdepth 0 -mmin +2 -exec rmdir {} \; 2>/dev/null
mkdir "$L" 2>/dev/null || exit 0
trap 'rmdir "$L" 2>/dev/null' EXIT
[ -f "$LOG" ] && [ "$(wc -c < "$LOG")" -gt 20000 ] && { tail -n 50 "$LOG" > "$LOG.1" && mv "$LOG.1" "$LOG"; }
u=$(stat -c %u "$J" 2>/dev/null); g=$(stat -c %g "$J" 2>/dev/null)
find "$J" -maxdepth 1 -name '*.res' -mmin +10 -exec rm -f {} \; 2>/dev/null
n=0
for j in "$J"/*.job; do
  [ -f "$j" ] && [ ! -L "$j" ] || continue
  n=$((n+1)); [ $n -le 20 ] || break
  id=${j##*/}; id=${id%.job}
  case "$id" in ""|*[!0-9]*) rm -f "$j"; log "bad id"; continue;; esac
  [ "$(wc -c < "$j")" -le 512 ] || { rm -f "$j"; log "big job $id"; res "$id" "err bad job"; continue; }
  job=; apk=; sha=
  while IFS='=' read -r k v; do
    case "$k" in job) job=$v;; apk) apk=$v;; sha) sha=$v;; esac
  done < "$j"
  rm -f "$j"
  case "$job" in
    mounts_on) o=$(mounts_on); rc=$?;;
    mounts_off) o=$(mounts_off); rc=$?;;
    install_apk) o=$(install_apk "$apk" "$sha"); rc=$?;;
    *) log "unknown job $id"; res "$id" "err unknown job"; continue;;
  esac
  o=$(printf '%s' "$o" | head -c 200 | tr '\n' ' ')
  if [ $rc -eq 0 ]; then log "ok $job $id"; res "$id" ok; else log "fail $job $id $o"; res "$id" "err $o"; fi
done
exit 0
