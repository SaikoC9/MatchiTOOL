package com.matchi.tool

import java.io.File
import org.json.JSONObject

object MatchiProbe {
    private fun tryRead(path: String): Pair<Boolean, String> = try {
        val f = File(path)
        if (!f.exists()) false to "missing"
        else true to f.readText().lineSequence().firstOrNull().orEmpty().take(120)
    } catch (e: SecurityException) {
        false to "denied"
    } catch (e: Exception) {
        false to (e.message ?: e.javaClass.simpleName).take(80)
    }

    private fun canWrite(path: String): Boolean = try {
        File(path).canWrite()
    } catch (e: SecurityException) {
        false
    }

    private fun put(out: JSONObject, path: String) {
        val (ok, sample) = tryRead(path)
        out.put(path, JSONObject().put("readable", ok).put("sample", sample))
    }

    fun report(): JSONObject {
        val out = JSONObject()
        for (p in listOf("/proc/stat", "/proc/meminfo", "/proc/loadavg", "/proc/uptime")) put(out, p)
        put(out, "/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq")
        put(out, "/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq")
        val zones = JSONObject()
        for (i in 0 until 16) {
            val t = "/sys/class/thermal/thermal_zone$i/temp"
            if (!File(t).exists()) break
            val (ok, sample) = tryRead(t)
            val name = tryRead("/sys/class/thermal/thermal_zone$i/type").second
            zones.put("zone$i", JSONObject().put("name", name).put("readable", ok).put("sample", sample))
        }
        out.put("thermal_zones", zones)
        val policies = JSONObject()
        val base = File("/sys/devices/system/cpu/cpufreq")
        for (d in (base.listFiles { f -> f.name.startsWith("policy") } ?: emptyArray()).sortedBy { it.name }) {
            val row = JSONObject()
            for (k in listOf("related_cpus", "scaling_governor", "scaling_available_governors", "cpuinfo_min_freq", "scaling_setspeed")) {
                val (ok, sample) = tryRead(d.path + "/" + k)
                row.put(k, JSONObject().put("readable", ok).put("sample", sample))
            }
            for (k in listOf("scaling_governor", "scaling_min_freq", "scaling_max_freq", "scaling_setspeed")) {
                row.put("writable_$k", canWrite(d.path + "/" + k))
            }
            policies.put(d.name, row)
        }
        out.put("cpufreq_policies", policies)
        val online = JSONObject()
        for (i in 0 until 8) {
            val (ok, sample) = tryRead("/sys/devices/system/cpu/cpu$i/online")
            online.put("cpu$i", JSONObject().put("readable", ok).put("sample", sample).put("writable", canWrite("/sys/devices/system/cpu/cpu$i/online")))
        }
        out.put("cpu_online", online)
        return out
    }
}
