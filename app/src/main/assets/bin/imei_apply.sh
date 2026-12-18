D=/data/local/matchitool
T=$D/imei_target.txt
C=$D/imei_tries.txt
S="__SENDAT__"
[ -s "$T" ] || { echo "no saved IMEI"; exit 0; }
[ -x "$S" ] || { echo "sendat missing"; exit 1; }
i=0
while [ "$i" -lt "${WAIT:-0}" ]; do
  o=$("$S" -n 0 -c 'AT+CGSN' 2>&1)
  echo "$o" | grep -qE '[0-9]{15}' && break
  i=$((i+1)); sleep 3
done
changed=0
fail=0
while read -r slot imei rest; do
  case "$slot" in 0|1) ;; *) continue ;; esac
  echo "$imei" | grep -qE '^[0-9]{15}$' || continue
  cur=$("$S" -n "$slot" -c 'AT+CGSN' </dev/null 2>&1 | grep -oE '[0-9]{15}' | head -n 1)
  if [ -z "$cur" ]; then echo "slot $slot: IMEI unreadable"; echo "SLOT $slot fail"; fail=1; continue; fi
  if [ "$cur" = "$imei" ]; then
    echo "slot $slot: already $imei"
    echo "SLOT $slot ok"
    [ -f "$C" ] && { grep -v "^$slot " "$C" > "$C.n" 2>/dev/null; mv -f "$C.n" "$C"; }
    continue
  fi
  n=$(grep -c "^$slot " "$C" 2>/dev/null)
  if [ "${n:-0}" -ge 3 ] && [ "${FORCE:-0}" != 1 ]; then echo "slot $slot: gave up after 3 tries"; echo "SLOT $slot fail"; fail=1; continue; fi
  echo "$slot $(date +%s)" >> "$C"
  r=$("$S" -n "$slot" -c "AT+SPIMEI=$slot,\"$imei\"" </dev/null 2>&1)
  echo "slot $slot: $cur -> $imei : $r"
  if echo "$r" | grep -q 'OK'; then
    changed=1
    echo "SLOT $slot ok"
    [ -f "$C" ] && { grep -v "^$slot " "$C" > "$C.n" 2>/dev/null; mv -f "$C.n" "$C"; }
  else
    echo "SLOT $slot fail"; fail=1
  fi
done < "$T"
if [ "$changed" = 1 ]; then
  echo "restarting modem"
  "$S" -n 0 -c 'AT+CFUN=1,1' 2>&1
fi
exit "$fail"
