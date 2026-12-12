package com.matchi.tool

object RouterHost {
    private val rx = Regex("^([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})(?::([0-9]{1,5}))?$")
    private val localhostRx = Regex("^localhost(?::([0-9]{1,5}))?$", RegexOption.IGNORE_CASE)

    fun isValid(h: String): Boolean {
        if (h.length > 21) return false
        localhostRx.matchEntire(h)?.let { return portOk(it.groupValues[1]) }
        val m = rx.matchEntire(h) ?: return false
        val o = IntArray(4) { i ->
            val s = m.groupValues[i + 1]
            if (s.length > 1 && s.startsWith("0")) return false
            s.toInt().also { if (it > 255) return false }
        }
        if (!portOk(m.groupValues[5])) return false
        return o[0] == 10 ||                                   // 10.0.0.0/8
            (o[0] == 172 && o[1] in 16..31) ||                 // 172.16.0.0/12
            (o[0] == 192 && o[1] == 168) ||                    // 192.168.0.0/16
            (o[0] == 169 && o[1] == 254) ||                    // link-local
            o[0] == 127                                        // loopback
    }

    private fun portOk(p: String): Boolean = p.isEmpty() || p.toInt() in 1..65535
}
