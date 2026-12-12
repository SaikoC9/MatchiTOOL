package com.matchi.tool

object DiagScript {
    fun script(dir: String, user: Boolean): String {
        val d = "$"
        val rootLine = if (user) "echo 'root: skipped (app user)'" else "[ \"$d(id -u)\" = 0 ] && echo 'UID 0 confirmed' || echo 'root unavailable'"
        val mode = if (user) "echo '--- mode ---'; echo 'checked as app user: root-only lines are skipped'\n" else ""
        return mode + """
        echo '--- identity ---'; id
        echo '--- platform ---'; getprop ro.product.manufacturer; getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk
        echo '--- kernel ---'; uname -a
        echo '--- architecture ---'; getprop ro.product.cpu.abi; getprop ro.product.cpu.abilist
        echo '--- network ---'; ip -brief address 2>/dev/null || ip addr 2>/dev/null | head -80
        echo '--- routes (main table) ---'; ip route 2>/dev/null; ip -6 route 2>/dev/null
        echo '--- policy routing rules ---'; ip rule 2>/dev/null | head -30
        echo '--- default routes in all tables ---'; ip route show table all 2>/dev/null | grep '^default' | head -10; echo '(empty = no default route in any table)'
        echo '--- dns ---'; getprop 2>/dev/null | grep -iE 'dns[0-9]' | head -8
        echo '--- tool availability ---'
        for x in busybox ip nft iptables ip6tables tc bpftool; do p=$d(command -v "${d}x" 2>/dev/null); echo "${d}x: $d{p:-unavailable}"; done
        [ -x "$dir/sendat" ] && echo "sendat: $dir/sendat" || echo "sendat: unavailable"
        [ -x "$dir/curl" ] && echo "curl: $dir/curl (bundled)" || echo "curl: bundled copy unavailable"
        [ -x /data/local/matchitool/dpi/nfqws ] && echo "nfqws: /data/local/matchitool/dpi/nfqws" || echo "nfqws: not installed (optional)"
        echo '--- root capabilities ---'; $rootLine
        echo '--- storage ---'; df -h /data 2>/dev/null; echo '(the mount point shown can be a bind mount such as Android/obb; it is the same /data partition)'; grep ' /data ' /proc/mounts | head -1 | cut -d' ' -f1-3
        """.trimIndent()
    }
}
