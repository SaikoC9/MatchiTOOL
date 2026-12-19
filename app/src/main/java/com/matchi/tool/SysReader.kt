package com.matchi.tool

import java.io.File

internal object SysReader {
    fun line(path: String): String = try {
        val f = File(path)
        if (f.canRead()) f.readText().lineSequence().firstOrNull().orEmpty().trim() else ""
    } catch (_: Exception) { "" }

    fun zoneTemps(dir: String = "/sys/class/thermal"): Map<String, String> {
        val z = HashMap<String, String>()
        val zones = File(dir).listFiles { f -> f.name.startsWith("thermal_zone") } ?: return z
        for (d in zones) {
            val temp = line(File(d, "temp").path)
            val type = line(File(d, "type").path)
            if (temp.isNotEmpty() && type.isNotEmpty()) z[type] = temp
        }
        return z
    }

    fun probe(path: String): Pair<Boolean, String> = try {
        val f = File(path)
        if (!f.exists()) false to "missing"
        else true to f.readText().lineSequence().firstOrNull().orEmpty().take(120)
    } catch (e: SecurityException) {
        false to "denied"
    } catch (e: Exception) {
        false to (e.message ?: e.javaClass.simpleName).take(80)
    }
}
