package com.matchi.tool

import java.io.File

class AppLiveShell(
    private val read: (String) -> String? = ::readFile,
    private val sleepMs: Long = 1000,
    private val rounds: Int = LiveScript.MAX_ROUNDS
) : LiveShell {
    private val lock = Object()
    private var closed = false
    private var round = 0

    companion object {
        private const val CPU = "/sys/devices/system/cpu"

        fun readFile(path: String): String? = try {
            val f = File(path)
            if (f.exists()) f.readText() else null
        } catch (e: Exception) { null }
    }

    private fun first(path: String): String? = read(path)?.lineSequence()?.firstOrNull()?.trim()

    private fun cpuRows(): String {
        val sb = StringBuilder()
        for (l in (read("/proc/stat") ?: "").lineSequence()) {
            if (!l.startsWith("cpu")) break
            sb.append(';').append(l.trim())
        }
        return sb.toString()
    }

    private fun maxCore(): Int {
        val p = first("$CPU/possible") ?: return 7
        val n = p.substringAfterLast('-').substringAfterLast(',').toIntOrNull() ?: return 7
        return n.coerceIn(0, 15)
    }

    private fun freqs(): String {
        val sb = StringBuilder()
        for (n in 0..maxCore()) {
            val d = "$CPU/cpu$n"
            val online = first("$d/online")
            val max = first("$d/cpufreq/cpuinfo_max_freq")?.toLongOrNull()
            val cpu = first("$d/cpufreq/scaling_cur_freq")?.toLongOrNull()
            if (online == null && max == null && cpu == null) continue
            val o = if (online == "0") 0 else 1
            val cur = if (o == 1) cpu ?: 0L else 0L
            sb.append(';').append(n).append(' ').append(o).append(' ').append(cur).append(' ').append(max ?: 0L)
        }
        return sb.toString()
    }

    private fun zones(): String {
        val sb = StringBuilder()
        var kept = 0
        for (i in 0 until 64) {
            if (kept >= 16) break
            val v = first("/sys/class/thermal/thermal_zone$i/temp") ?: continue
            var k = first("/sys/class/thermal/thermal_zone$i/type") ?: ""
            if (k.isEmpty() || !k.all { it.isLetterOrDigit() && it.code < 128 || it == '_' || it == '.' || it == '-' }) k = "zone$kept"
            sb.append(';').append(k).append('=').append(v)
            kept++
        }
        return sb.toString()
    }

    private fun sys(): String {
        val la = first("/proc/loadavg")?.split(Regex("\\s+")) ?: return ""
        val up = first("/proc/uptime")?.split(Regex("\\s+"))?.firstOrNull() ?: return ""
        var mt = 0L
        var ma = 0L
        for (l in (read("/proc/meminfo") ?: "").lineSequence()) {
            val p = l.trim().split(Regex("\\s+"))
            if (p.size < 2) continue
            if (p[0] == "MemTotal:") mt = p[1].toLongOrNull() ?: 0L
            else if (p[0] == "MemAvailable:") { ma = p[1].toLongOrNull() ?: 0L; break }
        }
        if (la.size < 3) return ""
        return "${la[0]} ${la[1]} ${la[2]} $up $mt $ma"
    }

    internal fun line(r: Int): String =
        "${LiveScript.TAG}|c:${cpuRows()}|f:${freqs()}|z:${zones()}|s:${if (r % LiveScript.SYS_EVERY == 0) sys() else ""}"

    override fun readLine(): String? {
        synchronized(lock) {
            if (round > 0) {
                val end = System.nanoTime() + sleepMs * 1_000_000L
                while (!closed) {
                    val left = (end - System.nanoTime()) / 1_000_000L
                    if (left <= 0) break
                    try { lock.wait(left) } catch (_: InterruptedException) { return null }
                }
            }
            if (closed || round >= rounds) return null
        }
        return line(round++)
    }

    override fun close() { synchronized(lock) { closed = true; lock.notifyAll() } }
}
