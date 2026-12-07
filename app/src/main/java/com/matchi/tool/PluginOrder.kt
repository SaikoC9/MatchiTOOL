package com.matchi.tool

import org.json.JSONArray
import org.json.JSONObject

internal fun pluginKind(name: String): String = if (name.endsWith(".html")) "html" else "js"

internal fun orderPlugins(names: Collection<String>, saved: List<String>): List<String> {
    val have = names.toHashSet()
    val out = LinkedHashSet<String>()
    for (n in saved) if (n in have) out.add(n)
    for (n in names.sorted()) out.add(n)
    return out.toList()
}

internal fun parsePluginOrder(raw: String?): List<String> = try {
    val a = JSONArray(raw ?: "[]")
    (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotEmpty() } }
} catch (_: Exception) { emptyList() }

internal fun parsePluginTitles(raw: String?): Map<String, String> = try {
    val o = JSONObject(raw ?: "{}")
    o.keys().asSequence().associateWith { o.optString(it) }.filterValues { it.isNotBlank() }
} catch (_: Exception) { emptyMap() }

internal fun cleanPluginTitle(raw: String): String =
    raw.replace(Regex("[\\r\\n]+"), " ").replace("-->", "- ->").trim().take(120)
