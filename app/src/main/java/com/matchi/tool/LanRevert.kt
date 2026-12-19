package com.matchi.tool

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

object LanRevert {
    private const val TAG = "LanRevert"
    private const val WAIT_MS = 120_000L
    private const val STEP_MS = 5_000L
    private val running = AtomicBoolean(false)

    private fun readNote(ctx: Context): Pair<Boolean, LanPending.Note?> {
        val direct = try { LanPending.file(ctx.filesDir).takeIf { it.isFile }?.readText() } catch (e: Exception) { Quiet.note("LanRevert.readNote", e); null }
        LanPending.parse(direct)?.let { return true to it }
        if (RootShell.inMatchiUserMode()) return true to null
        val new = LanPending.file(ctx.filesDir).path
        return try {
            val r = RootShell.run(ctx, "cat $new 2>/dev/null || cat ${LanPending.OLD_PATH} 2>/dev/null; true", 10_000)
            if (r.success) true to LanPending.parse(r.content) else if (RootShell.matchiUserMode(r)) true to null else false to null
        } catch (_: Exception) { false to null }
    }

    private fun deleteNote(ctx: Context) {
        try { LanPending.file(ctx.filesDir).delete() } catch (e: Exception) { LogCatcher.log("WARNING", TAG, "Could not delete the pending note: ${e.message}") }
        if (RootShell.inMatchiUserMode()) return
        try { RootShell.run(ctx, "rm -f ${LanPending.file(ctx.filesDir).path} ${LanPending.OLD_PATH}", 10_000) } catch (e: Exception) { LogCatcher.log("WARNING", TAG, "Could not delete the pending note: ${e.message}") }
    }

    private fun pointAt(ctx: Context, ip: String) {
        val h = LanPending.hostWithIp(Prefs.zteHost(ctx), ip)
        if (h != Prefs.zteHost(ctx)) { Prefs.setZteHost(ctx, h); LogCatcher.log("INFO", TAG, "Router address for the console set to $h") }
        ZteClient.reset()
    }

    fun applied(ctx: Context, ip: String): Boolean {
        if (!LanPending.appliedOk(readNote(ctx).second, ip)) return false
        pointAt(ctx, ip)
        start(ctx, 20_000L)
        return true
    }

    fun start(ctx: Context, delayMs: Long) {
        val app = ctx.applicationContext
        Thread {
            try { if (delayMs > 0) Thread.sleep(delayMs); runCheck(app) }
            catch (e: InterruptedException) { Thread.currentThread().interrupt() }
            catch (e: Exception) { LogCatcher.log("ERROR", TAG, "Check failed: ${e.javaClass.simpleName}: ${e.message}") }
        }.apply { name = "lan-revert"; isDaemon = true }.start()
    }

    private fun runCheck(ctx: Context) {
        if (!running.compareAndSet(false, true)) return
        try {
            var got = readNote(ctx)
            var tries = 0
            while (!got.first && tries++ < 6) { Thread.sleep(10_000); got = readNote(ctx) }   // root may not be ready right after boot
            val note = got.second ?: return
            LogCatcher.log("INFO", TAG, "Pending router IP change ${note.old.ip} -> ${note.new.ip}: checking")
            val deadline = System.currentTimeMillis() + WAIT_MS
            while (true) {
                if (LanPending.decide(note, System.currentTimeMillis(), false, null, false, false) == LanPending.Verdict.EXPIRED) {
                    LogCatcher.log("INFO", TAG, "The pending note is stale: deleted, nothing changed"); deleteNote(ctx); return
                }
                val newAns = ZteClient.answers(note.new.ip)
                var seen: LanPending.Seen? = null
                if (newAns) {
                    pointAt(ctx, note.new.ip)
                    seen = try { LanPending.seenFrom(ZteClient.call(ctx, "get", mapOf("multi_data" to "1", "cmd" to LanPending.READ_CMD))) } catch (e: Exception) { Quiet.note("LanRevert.readNewRouter", e); null }
                }
                val oldAns = !newAns && ZteClient.answers(note.old.ip)
                val over = System.currentTimeMillis() >= deadline
                when (LanPending.decide(note, System.currentTimeMillis(), newAns, seen, oldAns, over)) {
                    LanPending.Verdict.WAIT -> { Thread.sleep(STEP_MS); continue }
                    LanPending.Verdict.EXPIRED -> { LogCatcher.log("INFO", TAG, "The pending note is stale: deleted, nothing changed"); deleteNote(ctx) }
                    LanPending.Verdict.KEEP_NEW -> { pointAt(ctx, note.new.ip); LogCatcher.log("INFO", TAG, "The router answers at ${note.new.ip}: change kept"); deleteNote(ctx) }
                    LanPending.Verdict.USE_OLD -> { pointAt(ctx, note.old.ip); LogCatcher.log("WARNING", TAG, "Only ${note.old.ip} answers: the change did not take effect, console back on it"); deleteNote(ctx) }
                    LanPending.Verdict.GIVE_UP -> LogCatcher.log("WARNING", TAG, "Neither ${note.new.ip} nor ${note.old.ip} answers within the wait: nothing written; the note stays until it is stale")
                    LanPending.Verdict.REVERT -> {
                        LogCatcher.log("WARNING", TAG, "The router answers at ${note.new.ip} but not with the wanted values: putting ${note.old.ip} back")
                        try {
                            ZteClient.call(ctx, "set", LanPending.revertParams(note))
                            pointAt(ctx, note.old.ip)
                            LogCatcher.log("WARNING", TAG, "Old values sent; the router restarts and comes back on ${note.old.ip}")
                            deleteNote(ctx)
                        } catch (e: Exception) { LogCatcher.log("ERROR", TAG, "Could not put the old values back: ${e.message}. The note stays until it is stale.") }
                    }
                }
                return
            }
        } finally { running.set(false) }
    }
}
