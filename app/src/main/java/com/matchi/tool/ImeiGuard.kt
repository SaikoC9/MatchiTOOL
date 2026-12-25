package com.matchi.tool

import android.content.Context
import java.io.File

object ImeiGuard {
    // skipped: no saved IMEI, nothing written.
    data class Result(val ok: Boolean, val message: String, val slots: Map<Int, Boolean>, val skipped: Boolean = false)

    private val slotLine = Regex("^SLOT ([01]) (ok|fail)$")

    fun applyResult(ctx: Context, waitSteps: Int, force: Boolean): Result {
        BinaryCheck.problem(ctx, "skat")?.let { return Result(false, it, emptyMap()) }
        val skat = File(ctx.filesDir, "skat").absolutePath
        val script = ctx.assets.open("bin/imei_apply.sh").bufferedReader().use { it.readText() }.replace("__SKAT__", skat)
        val steps = waitSteps.coerceIn(0, 60)
        val budget = (steps * 3 + 50).coerceAtMost(130)
        val r = RootShell.run(ctx, "WAIT=$steps\nBUDGET=$budget\nFORCE=${if (force) 1 else 0}\n$script", 180_000)
        val slots = linkedMapOf<Int, Boolean>()
        val text = r.content.lines().filter { line ->
            val m = slotLine.matchEntire(line.trim())
            if (m != null) { slots[m.groupValues[1].toInt()] = m.groupValues[2] == "ok"; false } else true
        }.joinToString("\n").trim()
        val skipped = r.success && slots.isEmpty() && text.contains("no saved IMEI")
        val ok = r.success && slots.isNotEmpty() && slots.values.all { it }
        return Result(ok, text, slots, skipped)
    }

    fun apply(ctx: Context, waitSteps: Int, force: Boolean): String {
        val r = applyResult(ctx, waitSteps, force)
        return if (r.ok || r.skipped) r.message else "FAILED: " + r.message
    }
}
