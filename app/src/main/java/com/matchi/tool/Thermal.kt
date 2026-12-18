package com.matchi.tool

import java.io.File

// The F50 has no battery: use SoC temperature.
object Thermal {
    const val ZONE = "soc-thmzone"
    private const val ADB_CMD = "for z in /sys/class/thermal/thermal_zone*; do echo \"$(cat \$z/type) $(cat \$z/temp)\"; done 2>&1"

    class Reading(val c: Double?, val note: String)

    fun parse(raw: String): Double? {
        val v = raw.trim().toDoubleOrNull() ?: return null
        return if (v > 1000) v / 1000 else v
    }

    fun parseZones(text: String): Map<String, Double> {
        val z = HashMap<String, Double>()
        for (ln in text.lines()) {
            val t = ln.trim()
            val i = t.lastIndexOf(' ')
            if (i <= 0) continue
            val v = parse(t.substring(i + 1)) ?: continue
            z[t.substring(0, i).trim()] = v
        }
        return z
    }

    fun pick(zones: Map<String, Double>): Double? = zones[ZONE] ?: zones.values.maxOrNull()

    fun readC(): Double? = try {
        val z = HashMap<String, Double>()
        for (d in File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") } ?: emptyArray()) {
            try {
                val t = parse(File(d, "temp").readText()) ?: continue
                z[File(d, "type").readText().trim()] = t
            } catch (_: Exception) { continue }   // one unreadable zone must not discard the others
        }
        pick(z)
    } catch (_: Exception) { null }

    fun read(dir: File): Reading {
        readC()?.let { return Reading(it, "app") }
        val r = ScreenAdb.run(dir, ADB_CMD, 4_000L)
        val flat = r.content.take(80).replace('\n', ' ')
        if (!r.success) return Reading(null, "adb failed: $flat")
        val c = pick(parseZones(r.content))
        return Reading(c, if (c == null) "adb no data: $flat" else "adb")
    }
}
