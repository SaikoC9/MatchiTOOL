package com.matchi.tool

import android.content.Context
import org.json.JSONObject

object ScreenCapture {
    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun coord(o: JSONObject, k: String): Int {
        val v = o.optInt(k, -1)
        if (v < 0 || v > 10_000) throw IllegalArgumentException("$k must be 0..10000")
        return v
    }

    private fun safeText(raw: String): String {
        if (raw.isEmpty() || raw.length > 200) throw IllegalArgumentException("text must be 1 to 200 characters")
        val sb = StringBuilder()
        for (c in raw) {
            when {
                c == ' ' -> sb.append("%s")
                c == '%' || c == '\\' -> throw IllegalArgumentException("character not supported by remote typing: $c")
                c.code in 33..126 -> sb.append(c)
                else -> throw IllegalArgumentException("character not supported by remote typing: $c")
            }
        }
        return sb.toString()
    }

    fun input(ctx: Context, req: JSONObject): ShellResult {
        val script = when (val type = req.optString("type")) {
            "tap" -> "input tap ${coord(req, "x")} ${coord(req, "y")}"
            "long" -> { val x = coord(req, "x"); val y = coord(req, "y"); "input swipe $x $y $x $y 700" }
            "swipe" -> {
                val dur = req.optInt("dur", 250).coerceIn(50, 3_000)
                "input swipe ${coord(req, "x")} ${coord(req, "y")} ${coord(req, "x2")} ${coord(req, "y2")} $dur"
            }
            "key" -> {
                val code = req.optInt("code", -1)
                if (code !in 1..350) throw IllegalArgumentException("key code must be 1..350")
                "input keyevent $code"
            }
            "text" -> "input text ${q(safeText(req.optString("text")))}"
            "wake" -> "input keyevent 224; wm dismiss-keyguard 2>/dev/null; true"
            else -> throw IllegalArgumentException("unsupported input type: $type")
        }
        val viaAdb = RootShell.inMatchiUserMode()
        var r = if (viaAdb) ScreenAdb.run(ctx.filesDir, script, 10_000) else RootShell.run(ctx, script, 10_000)
        if (!viaAdb && !r.success && RootShell.matchiUserMode(r)) r = ScreenAdb.run(ctx.filesDir, script, 10_000)
        return r
    }
}
