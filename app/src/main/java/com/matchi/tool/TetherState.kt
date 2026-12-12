package com.matchi.tool

/** What the USB link to the PC looks like right now. */
enum class TetherLink { ACTIVE, IDLE, UNKNOWN }

object TetherState {
    const val READ_COMMAND =
        "for u in /sys/class/udc/*; do echo \"udc=\$(cat \$u/state 2>/dev/null)\"; done; " +
        "echo \"carrier=\$(cat /sys/class/net/usb0/carrier 2>/dev/null)\"; " +
        "r0=\$(cat /sys/class/net/usb0/statistics/rx_packets 2>/dev/null); " +
        "for ip in \$(awk '\$6==\"br0\"{print \$1}' /proc/net/arp | head -16); do ping -c 1 -W 1 \$ip >/dev/null 2>&1 & done; wait; " +
        "r1=\$(cat /sys/class/net/usb0/statistics/rx_packets 2>/dev/null); " +
        "if [ -n \"\$r0\" ] && [ -n \"\$r1\" ]; then if [ \"\$r1\" -gt \"\$r0\" ]; then echo peer=1; else echo peer=0; fi; else echo peer=; fi"

    fun decide(udcStates: List<String>?, carrier: String?, peer: String? = null): TetherLink {
        val first = udcStates?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val up = when (carrier?.trim()) { "1" -> true; "0" -> false; else -> null }
        if (first != null && first != "configured") return TetherLink.IDLE
        if (up == false) return TetherLink.IDLE
        if (first == "configured" && up == true) return if (peer?.trim() == "0") TetherLink.IDLE else TetherLink.ACTIVE
        return TetherLink.UNKNOWN
    }

    fun fromOutput(output: String?): TetherLink {
        if (output == null) return TetherLink.UNKNOWN
        val lines = output.lines().map { it.trim() }
        val udc = lines.filter { it.startsWith("udc=") }.map { it.removePrefix("udc=") }
        val carrier = lines.lastOrNull { it.startsWith("carrier=") }?.removePrefix("carrier=")
        val peer = lines.lastOrNull { it.startsWith("peer=") }?.removePrefix("peer=")
        return decide(udc.ifEmpty { null }, carrier, peer)
    }
}
