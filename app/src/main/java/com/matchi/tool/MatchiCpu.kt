package com.matchi.tool

import java.io.File

object MatchiCpu {
    private const val S = "/sys/devices/system/cpu"

    private fun rd(path: String): String = try {
        val f = File(path)
        if (f.canRead()) f.readText().lineSequence().firstOrNull().orEmpty().trim() else ""
    } catch (_: Exception) { "" }

    fun read(): String {
        val sb = StringBuilder()
        for (i in 0..7) {
            val d = "$S/cpu$i"
            if (!File(d).isDirectory) continue
            val o = rd("$d/online").ifEmpty { "1" }
            val c = rd("$d/cpufreq/scaling_cur_freq").ifEmpty { "0" }
            val m = rd("$d/cpufreq/cpuinfo_max_freq").ifEmpty { "0" }
            sb.append("C|$i|$o|$c|$m|${rd("$d/cpufreq/scaling_governor")}|${rd("$d/cpufreq/scaling_setspeed")}\n")
        }
        try {
            for (line in File("/proc/stat").readLines()) {
                if (!line.startsWith("cpu")) break
                val p = line.trim().split(Regex("\\s+"))
                val n = p[0].removePrefix("cpu")
                if (n.isNotEmpty() && n.all { it.isDigit() } && p.size >= 9) sb.append("U|$n|${p.subList(1, 9).joinToString(" ")}\n")
            }
        } catch (e: Exception) { LogCatcher.log("WARNING", "MatchiCpu", "Could not read /proc/stat: ${e.message}") }
        sb.append("AGL|${rd("$S/cpu0/cpufreq/scaling_available_governors")}\n")
        sb.append("AGB|${rd("$S/cpu4/cpufreq/scaling_available_governors")}\n")
        sb.append("AFL|${rd("$S/cpu0/cpufreq/scaling_available_frequencies")}\n")
        sb.append("AFB|${rd("$S/cpu4/cpufreq/scaling_available_frequencies")}\n")
        sb.append("BOOT|0\n")
        return sb.toString()
    }
}
