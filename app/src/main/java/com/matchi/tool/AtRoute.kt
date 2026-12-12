package com.matchi.tool

object AtRoute {
    enum class Route { USER_BINDER, ROOT_SENDAT, NONE }

    private const val NEW_SERVICE = "vendor.sprd.hardware.tool.IToolControl/default"
    private const val OLD_SERVICE = "vendor.sprd.hardware.log.ILogControl/default"

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("`", "\\`") + "\""

    fun command(sdk: Int, cmd: String, slot: Int): String =
        if (sdk > 33)
            "service call $NEW_SERVICE 3 i32 $slot s16 ${quote(cmd)}"
        else
            "service call $OLD_SERVICE 1 s16 ${quote("miscserver")} s16 ${quote("sendAt $slot $cmd")}"

    fun binderRefused(raw: String): Boolean =
        raw.contains("Permission denied", true) || raw.contains("not allowed", true) ||
            raw.contains("SELinux", true) || raw.contains("Can't find service", true)

    fun decode(raw: String): String {
        val body = raw.substringAfter("Parcel(", raw)
        val word = Regex("""\b[0-9a-fA-F]{8}\b""")
        // first 2 words are the reply header
        val words = word.findAll(body).map { it.value }.toList().drop(2)
        val sb = StringBuilder()
        for (w in words) {
            val c1 = (w.substring(4, 6).toInt(16) shl 8) or w.substring(6, 8).toInt(16)
            val c2 = (w.substring(0, 2).toInt(16) shl 8) or w.substring(2, 4).toInt(16)
            for (code in intArrayOf(c1, c2)) if (code in 32..126 || code == 10) sb.append(code.toChar())
        }
        return sb.toString().trim()
    }

    fun script(sdk: Int, commands: List<String>, slot: Int): String =
        commands.withIndex().joinToString("\n") { (i, c) -> "echo '##AT$i'; " + command(sdk, c, slot) + " 2>&1" } + "\necho '##END'"

    fun sections(raw: String, count: Int): List<String> {
        val out = Array(count) { StringBuilder() }
        var cur = -1
        for (line in raw.split('\n')) {
            val l = line.trimEnd('\r')
            if (l.startsWith("##")) {
                val tag = l.substring(2)
                if (tag == "END") break
                val idx = if (tag.startsWith("AT")) tag.substring(2).toIntOrNull() else null
                if (idx != null && idx in 0 until count) { cur = idx; continue }
            }
            if (cur >= 0) out[cur].append(l).append('\n')
        }
        return out.map { it.toString().trim() }
    }

    fun pick(binderRefused: Boolean?, rootUsable: Boolean): Route = when {
        binderRefused != true -> Route.USER_BINDER
        rootUsable -> Route.ROOT_SENDAT
        else -> Route.NONE
    }
}

class AtRouteMemo(private val now: () -> Long = { System.currentTimeMillis() }, private val ttlMs: Long = 60_000L) {
    @Volatile private var refusedAt = 0L

    fun noteBinder(raw: String) { refusedAt = if (AtRoute.binderRefused(raw)) now().coerceAtLeast(1L) else 0L }

    fun route(rootUsable: Boolean): AtRoute.Route {
        val at = refusedAt
        val remembered: Boolean? = if (at != 0L && now() - at < ttlMs) true else null
        return AtRoute.pick(remembered, rootUsable)
    }

    fun forget() { refusedAt = 0L }
}
