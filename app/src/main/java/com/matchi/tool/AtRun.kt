package com.matchi.tool

import android.content.Context
import android.os.Build
import java.io.File

object AtRun {
    class Batch(val texts: List<String>?, val note: String)

    private val memo = AtRouteMemo()

    fun batch(ctx: Context, commands: List<String>, slot: Int, timeoutMs: Long): Batch {
        var route = memo.route(!RootShell.inMatchiUserMode())
        if (route == AtRoute.Route.USER_BINDER) {
            val raw = UserShell.run(ctx.filesDir, AtRoute.script(Build.VERSION.SDK_INT, commands, slot), timeoutMs).content
            memo.noteBinder(raw)
            if (!AtRoute.binderRefused(raw)) return Batch(AtRoute.sections(raw, commands.size).map { AtRoute.decode(it) }, "")
            route = memo.route(!RootShell.inMatchiUserMode())
        }
        if (route == AtRoute.Route.ROOT_SKAT) {
            BinaryCheck.problem(ctx, "skat")?.let { return Batch(null, it) }
            val marker = AtBatch.newMarker()
            val r = RootShell.run(ctx, AtBatch.script(File(ctx.filesDir, "skat").absolutePath, slot, commands, marker), timeoutMs)
            if (r.success) return Batch(AtBatch.parse(r.content, marker, commands.size), "")
            return Batch(null, "Modem not reachable")
        }
        return Batch(null, "Modem needs the app route or root")
    }

    fun one(ctx: Context, command: String, slot: Int, timeoutMs: Long): Pair<Boolean, String> {
        val b = batch(ctx, listOf(command), slot, timeoutMs)
        val t = b.texts?.firstOrNull()
        return if (!t.isNullOrBlank()) true to t else false to b.note.ifEmpty { "No reply from modem" }
    }
}
