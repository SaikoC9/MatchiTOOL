package com.matchi.tool

import java.io.File

object MatchiCpu {
    private const val S = "/sys/devices/system/cpu"

    fun read(): String {
        val sb = StringBuilder()
        for (i in 0..7) {
            val d = "$S/cpu$i"
            if (!File(d).isDirectory) continue
            val o = SysReader.line("$d/online").ifEmpty { "1" }
            val c = SysReader.line("$d/cpufreq/scaling_cur_freq").ifEmpty { "0" }
            val m = SysReader.line("$d/cpufreq/cpuinfo_max_freq").ifEmpty { "0" }
            sb.append("C|$i|$o|$c|$m|${SysReader.line("$d/cpufreq/scaling_governor")}|${SysReader.line("$d/cpufreq/scaling_setspeed")}\n")
        }
        try {
            for (line in File("/proc/stat").readLines()) {
                if (!line.startsWith("cpu")) break
                val p = line.trim().split(Regex("\\s+"))
                val n = p[0].removePrefix("cpu")
                if (n.isNotEmpty() && n.all { it.isDigit() } && p.size >= 9) sb.append("U|$n|${p.subList(1, 9).joinToString(" ")}\n")
            }
        } catch (e: Exception) { LogCatcher.log("WARNING", "MatchiCpu", "Could not read /proc/stat: ${e.message}") }
        sb.append("AGL|${SysReader.line("$S/cpu0/cpufreq/scaling_available_governors")}\n")
        sb.append("AGB|${SysReader.line("$S/cpu4/cpufreq/scaling_available_governors")}\n")
        sb.append("AFL|${SysReader.line("$S/cpu0/cpufreq/scaling_available_frequencies")}\n")
        sb.append("AFB|${SysReader.line("$S/cpu4/cpufreq/scaling_available_frequencies")}\n")
        sb.append("BOOT|0\n")
        return sb.toString()
    }
}
