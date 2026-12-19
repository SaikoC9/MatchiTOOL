package com.matchi.tool

internal object UsbScripts {
    val STATUS = """
        echo "ADB=$(settings get global adb_enabled 2>/dev/null | tr -d '\r')"
        echo "CONFIG=$(getprop sys.usb.config | tr -d '\r')"
        echo "STATE=$(getprop sys.usb.state | tr -d '\r')"
        echo "PERSIST=$(getprop persist.sys.usb.config | tr -d '\r')"
        echo "TCP_SVC=$(getprop service.adb.tcp.port | tr -d '\r')"
        echo "TCP_PERSIST=$(getprop persist.adb.tcp.port | tr -d '\r')"
        echo "RNDIS_SUPPORTED=$(for f in /config/usb_gadget/*/functions/rndis.* /sys/kernel/config/usb_gadget/*/functions/rndis.*; do [ -e "${'$'}f" ] && { echo 1; exit; }; done; case "$(getprop sys.usb.config),$(getprop sys.usb.state)" in *rndis*) echo 1;; *) echo 0;; esac)"
        echo "ECM_SUPPORTED=$(for f in /config/usb_gadget/*/functions/ecm.* /sys/kernel/config/usb_gadget/*/functions/ecm.* /config/usb_gadget/*/functions/cdc_ecm.* /sys/kernel/config/usb_gadget/*/functions/cdc_ecm.*; do [ -e "${'$'}f" ] && { echo 1; exit; }; done; case "$(getprop sys.usb.config),$(getprop sys.usb.state)" in *ecm*) echo 1;; *) echo 0;; esac)"
        echo "NETIFS=$(ip -o link show 2>/dev/null | sed 's/: .*//' | tr '\n' ' ')"
    """.trimIndent()

    private fun persistAfterReboot(fn: String): String = """
        if [ §OK = 1 ]; then
          W="§(getprop sys.usb.config)"
          case "§W" in *$fn*)
            mkdir -p /data/local/matchitool
            [ -f /data/local/matchitool/usb_persist_orig ] || getprop persist.sys.usb.config > /data/local/matchitool/usb_persist_orig
            setprop persist.sys.usb.config "§W" && echo "Kept after reboot: persist.sys.usb.config=§(getprop persist.sys.usb.config)" ;;
          esac
        fi
    """.trimIndent().replace('§', '$')

    fun enable(fn: String, persist: Boolean = false): String {
        val keepAfterReboot = if (persist) persistAfterReboot(fn) else ""
        return """
        has() { ls -l /config/usb_gadget/*/configs/*/ 2>/dev/null | grep -qi "§1"; }
        ADB="§(settings get global adb_enabled 2>/dev/null | tr -d '\r')"
        # adb already in the live config counts as on
        case ",§(getprop sys.usb.config)," in *,adb,*) ADB=1 ;; esac
        if [ "§ADB" = 1 ]; then CANDS="$fn,mtp,adb $fn,adb"; else CANDS="$fn,mtp $fn"; fi
        echo "Before: sys.usb.config=§(getprop sys.usb.config)"
        OK=0
        for C in §CANDS; do
          echo "Trying sys.usb.config=§C"
          setprop sys.usb.config "§C"
          sleep 3
          if has $fn; then OK=1; echo "Active with §C"; break; fi
        done
        if [ §OK = 0 ]; then
          echo "init did not apply it; trying svc (10 s limit)"
          # svc takes ONE function only (no ",adb", no "ecm")
          case "$fn" in
            rndis) timeout 10 svc usb setFunctions rndis 2>&1; sleep 3; has $fn && OK=1 ;;
            *) echo "svc cannot set $fn (not an Android USB function), skipped" ;;
          esac
        fi
        for IF in usb0 rndis0 ecm0 ncm0; do
          if ip link show "§IF" >/dev/null 2>&1; then
            ip link set "§IF" up 2>&1
            ip link set "§IF" master br0 2>&1 && echo "bridged §IF into br0"
          fi
        done
        $keepAfterReboot
        echo "--- gadget ---"
        echo "config=§(getprop sys.usb.config) state=§(getprop sys.usb.state)"
        ls -l /config/usb_gadget/*/configs/*/ 2>&1 | grep -- '->'
        ls /config/usb_gadget/*/functions 2>&1
        ip -o link show 2>/dev/null | grep -E 'usb|rndis|ecm|ncm|br0' || true
        if [ §OK = 0 ]; then echo "USB function $fn is not active"; exit 3; fi
    """.trimIndent().replace('§', '$')
    }

    val UNBRIDGE = "for IF in usb0 rndis0 ecm0 ncm0; do ip link set \"§IF\" nomaster 2>/dev/null; done; ".replace('§', '$')

    val RESTORE = """
        BASE="§(getprop persist.sys.usb.config)"; [ -n "§BASE" ] || BASE=mtp
        BASE="§(printf '%s' "§BASE" | sed 's/\(^\|,\)rndis\($\|,\)/\1/g; s/\(^\|,\)ecm\($\|,\)/\1/g; s/\(^\|,\)cdc_ecm\($\|,\)/\1/g; s/,,*/,/g; s/^,//; s/,$//')"
        [ -n "§BASE" ] || BASE=mtp
        ADBON=0; [ "§(settings get global adb_enabled 2>/dev/null | tr -d '\r')" = 1 ] && ADBON=1
        case ",§(getprop sys.usb.config)," in *,adb,*) ADBON=1 ;; esac
        if [ "§ADBON" = 1 ]; then case ",§BASE," in *,adb,*) ;; *) BASE="§BASE,adb" ;; esac; fi
        echo "Restoring sys.usb.config=§BASE"
        setprop sys.usb.config "§BASE"
        sleep 3
        if [ "§(getprop sys.usb.config)" != "§BASE" ]; then
          S="§(printf '%s' "§BASE" | tr ',' '\n' | grep -vx adb | head -n 1)"
          case "§S" in
            mtp|ptp|midi|ncm) echo "init did not apply it; trying svc usb setFunctions §S"; timeout 10 svc usb setFunctions "§S" 2>&1; sleep 2 ;;
            *) echo "svc fallback skipped (§S is not a single Android USB function)" ;;
          esac
        fi
        F=/data/local/matchitool/usb_persist_orig
        if [ -f §F ]; then O="§(cat §F)"; if [ -n "§O" ]; then setprop persist.sys.usb.config "§O" && echo "Saved USB mode restored: §O"; fi; rm -f §F; fi
        echo "config=§(getprop sys.usb.config) state=§(getprop sys.usb.state)"
        [ -n "§(getprop sys.usb.config)" ]
    """.trimIndent().replace('§', '$')

    val NETADB_ON = """
        setprop persist.adb.tcp.port 5555; setprop persist.service.adb.tcp.port 5555; setprop service.adb.tcp.port 5555
        stop adbd; sleep 1; start adbd; sleep 1
        [ "§(getprop service.adb.tcp.port)" = 5555 ]
    """.trimIndent().replace('§', '$')
    val NETADB_OFF = """
        setprop persist.adb.tcp.port 0; setprop persist.service.adb.tcp.port 0; setprop service.adb.tcp.port 0
        stop adbd; sleep 1; start adbd; sleep 2
        [ "§(getprop service.adb.tcp.port)" = 0 ]
    """.trimIndent().replace('§', '$')

    fun userMode(fn: String): String = """
        C="$fn,mtp"; case ",§(getprop sys.usb.config)," in *,adb,*) C="$fn,mtp,adb" ;; esac
        setprop sys.usb.config "§C"; sleep 3
        echo "config=§(getprop sys.usb.config) state=§(getprop sys.usb.state)"
        case ",§(getprop sys.usb.state)," in *,$fn,*) ;; *) exit 3 ;; esac
    """.trimIndent().replace('§', '$')
}
