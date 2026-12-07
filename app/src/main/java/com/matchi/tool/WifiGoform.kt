package com.matchi.tool

import org.json.JSONArray
import org.json.JSONObject

object WifiGoform {
    const val READ_CMD = "queryWiFiModuleSwitch,queryAccessPointInfo"
    const val BAND_24 = "2g"
    const val BAND_5 = "5g"
    const val OFF = "off"

    data class Seen(val moduleOn: Boolean?, val onChips: List<Int>, val entries: Int)

    fun readParams(): Map<String, String> = linkedMapOf("multi_data" to "1", "cmd" to READ_CMD)

    fun offParams(): Map<String, String> = linkedMapOf("goformId" to "switchWiFiModule", "SwitchOption" to "0")

    fun onParams(band: String?): Map<String, String>? = when (band) {
        BAND_24 -> linkedMapOf("goformId" to "switchWiFiChip", "ChipEnum" to "chip1", "GuestEnable" to "0")
        BAND_5 -> linkedMapOf("goformId" to "switchWiFiChip", "ChipEnum" to "chip2", "GuestEnable" to "0")
        else -> null
    }

    private fun clean(v: Any?): String? {
        if (v == null || v == JSONObject.NULL) return null
        val t = v.toString().trim()
        return t.ifEmpty { null }
    }

    private fun pick(root: JSONObject, name: String): Any? {
        if (root.has(name)) return root.opt(name)
        val keys = root.keys()
        while (keys.hasNext()) {
            var v = root.opt(keys.next())
            if (v is String && v.trim().startsWith("{")) v = try { JSONObject(v) } catch (_: Exception) { continue }
            if (v is JSONObject && v.has(name)) return v.opt(name)
        }
        return null
    }

    private fun list(v: Any?): JSONArray? = when (v) {
        is JSONArray -> v
        is String -> if (v.isBlank()) null else try { JSONArray(v) } catch (_: Exception) { null }
        else -> null
    }

    fun seenFrom(body: String?): Seen? {
        val root = try { JSONObject((body ?: "").trim()) } catch (_: Exception) { return null }
        val sw = clean(pick(root, "WiFiModuleSwitch"))
        val arr = list(pick(root, "ResponseList"))
        val on = ArrayList<Int>()
        var n = 0
        if (arr != null) for (i in 0 until arr.length()) {
            val e = arr.opt(i) as? JSONObject ?: continue
            n++
            if (clean(e.opt("AccessPointSwitchStatus")) == "1") clean(e.opt("ChipIndex"))?.toIntOrNull()?.let { on.add(it) } ?: on.add(-1)
        }
        return Seen(sw?.let { it == "1" }, on, n)
    }

    fun mode(s: Seen?): String? {
        s ?: return null
        val m = s.moduleOn ?: return null
        if (!m) return OFF
        if (s.entries == 0) return null
        if (s.onChips.isEmpty()) return OFF
        if (s.onChips.size > 1) return "both"
        return when (s.onChips[0]) { 0 -> BAND_24; 1 -> BAND_5; else -> "other" }
    }

    /** True / false, or null when the reply does not tell. */
    fun isOn(s: Seen?): Boolean? = mode(s)?.let { it != OFF }

    fun bandOf(s: Seen?): String? = mode(s)?.takeIf { it == BAND_24 || it == BAND_5 }

    fun reached(s: Seen?, want: String): Boolean = (want == OFF || want == BAND_24 || want == BAND_5) && mode(s) == want

    fun stateText(band: String): String = "band=$band\n"

    fun parseState(text: String?): String? {
        val b = Regex("^band=(2g|5g)\\s*$", RegexOption.MULTILINE).find(text ?: "")?.groupValues?.get(1)
        return b
    }
}
