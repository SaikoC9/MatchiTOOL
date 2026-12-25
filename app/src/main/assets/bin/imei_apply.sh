#!/system/bin/sh

D=/data/local/matchitool
T=$D/imei_target.txt
C=$D/imei_tries.txt
S="__SKAT__"

mkdir -p "$D" 2>/dev/null || true

[ -s "$T" ] || { echo "no saved IMEI"; exit 0; }
[ -x "$S" ] || { echo "skat missing"; exit 1; }

is_15_digits() {
  echo "$1" | grep -qE '^[0-9]{15}$'
}

is_all_zeros() {
  echo "$1" | grep -qE '^0{15}$'
}

read_imei() {
  "$S" -n "$1" -c 'AT+CGSN' </dev/null 2>&1 | grep -oE '[0-9]{15}' | head -n 1
}

clear_tries() {
  if [ -f "$C" ]; then
    grep -v "^$1 " "$C" > "$C.n" 2>/dev/null || true
    mv -f "$C.n" "$C"
  fi
}

budget_left() {
  if [ "${end:-0}" -gt 0 ]; then
    echo $(( end - $(date +%s) ))
  else
    echo 9999
  fi
}

i=0
end=0
if [ -n "${BUDGET:-}" ]; then
  end=$(( $(date +%s) + BUDGET ))
fi

while [ "$i" -lt "${WAIT:-0}" ]; do
  left=$(budget_left)
  if [ "$left" -le 0 ]; then
    echo "modem wait budget used"
    break
  fi

  o=$("$S" -n 0 -c 'AT+CGSN' </dev/null 2>&1) || true
  if echo "$o" | grep -oE '[0-9]{15}' | grep -qvE '^0{15}$'; then
    break
  fi

  i=$((i + 1))
  [ "$i" -ge "${WAIT:-0}" ] && break

  if [ "$left" -gt 3 ]; then
    sleep 3
  else
    sleep "$left"
  fi
done

changed=0
fail=0
handled=0
seen=" "

pending=""
pending0=""
pending1=""

while read -r slot imei rest; do
  case "$slot" in
    0|1) ;;
    *) continue ;;
  esac

  case "$seen" in
    *" $slot "*) continue ;;
  esac
  seen="$seen$slot "
  handled=1

  if ! is_15_digits "$imei"; then
    echo "slot $slot: bad IMEI"
    echo "SLOT $slot fail"
    fail=1
    continue
  fi

  if is_all_zeros "$imei"; then
    echo "slot $slot: all-zero IMEI refused"
    echo "SLOT $slot fail"
    fail=1
    continue
  fi

  if [ "$imei" != "$(head -n 1 "$D/imei_original_$slot" 2>/dev/null)" ]; then
    echo "slot $slot: not the saved original, refused"
    echo "SLOT $slot fail"
    fail=1
    continue
  fi

  cur=$(read_imei "$slot") || true
  if [ -z "$cur" ]; then
    echo "slot $slot: IMEI unreadable, use Restore IMEI"
    echo "SLOT $slot fail"
    fail=1
    continue
  fi

  if [ "$cur" = "$imei" ]; then
    echo "slot $slot: already $imei"
    echo "SLOT $slot ok"
    clear_tries "$slot"
    continue
  fi

  n=$(grep -c "^$slot " "$C" 2>/dev/null || true)
  if [ "${n:-0}" -ge 3 ] && [ "${FORCE:-0}" != 1 ]; then
    echo "slot $slot: gave up after 3 tries"
    echo "SLOT $slot fail"
    fail=1
    continue
  fi

  echo "$slot $(date +%s)" >> "$C"
  r=$("$S" -n "$slot" -c "AT+SPIMEI=$slot,\"$imei\"" </dev/null 2>&1) || true
  echo "slot $slot: $cur -> $imei : $r"

  if echo "$r" | grep -qiE '(^|[^A-Za-z])ERROR([^A-Za-z]|$)'; then
    echo "SLOT $slot fail"
    fail=1
  elif echo "$r" | grep -qiE '(^|[^A-Za-z])OK([^A-Za-z]|$)'; then
    changed=1
    pending="$pending $slot"
    if [ "$slot" = 0 ]; then
      pending0="$imei"
    else
      pending1="$imei"
    fi
  else
    echo "SLOT $slot fail"
    fail=1
  fi
done < "$T"

if [ "$handled" = 0 ]; then
  echo "no saved IMEI"
  exit 0
fi

if [ "$changed" = 1 ]; then
  for slot in $pending; do
    if [ "$slot" = 0 ]; then
      target="$pending0"
    else
      target="$pending1"
    fi
    [ -z "$target" ] && continue

    new=$(read_imei "$slot") || true
    if [ "$new" = "$target" ]; then
      echo "slot $slot: verified $target, reboot to finish"
      echo "SLOT $slot ok"
      clear_tries "$slot"
    else
      echo "slot $slot: write accepted but read-back is '${new:-unreadable}' (wanted $target)"
      echo "SLOT $slot fail"
      fail=1
    fi
  done
fi

exit "$fail"