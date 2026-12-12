package com.matchi.tool

import java.security.SecureRandom

object AtBatch {
    private val rng = SecureRandom()

    fun newMarker(): String {
        val b = ByteArray(16); rng.nextBytes(b)
        return "##" + b.joinToString("") { "%02x".format(it) }
    }

    fun script(sendat: String, slot: Int, commands: List<String>, marker: String): String {
        val sb = StringBuilder()
        for ((i, cmd) in commands.withIndex()) {
            val q = "'" + cmd.replace("'", "'\\''") + "'"
            sb.append("printf '\\n%s\\n' '$marker:AT$i'; \"$sendat\" -n $slot -c $q 2>&1\n")
        }
        sb.append("printf '\\n%s\\n' '$marker:END'\n")
        return sb.toString()
    }

    fun parse(out: String, marker: String, count: Int): List<String> {
        val results = Array(count) { "" }
        val buf = StringBuilder()
        var cur = -1
        fun flush() {
            if (cur in 0 until count) results[cur] = buf.toString().trim()
            buf.setLength(0)
        }
        val prefix = "$marker:"
        for (raw in out.split('\n')) {
            val line = raw.trimEnd('\r')
            if (line.startsWith(prefix)) {
                val tag = line.substring(prefix.length)
                if (tag == "END") { flush(); cur = -1; break }
                if (tag.startsWith("AT")) {
                    val idx = tag.substring(2).toIntOrNull()
                    if (idx != null && idx in 0 until count && tag == "AT$idx") { flush(); cur = idx; continue }
                }
            }
            if (cur >= 0) { if (buf.isNotEmpty()) buf.append('\n'); buf.append(line) }
        }
        flush()
        return results.toList()
    }
}
