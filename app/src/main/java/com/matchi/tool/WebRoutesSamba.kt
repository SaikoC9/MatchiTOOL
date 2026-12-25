package com.matchi.tool

import org.json.JSONArray
import org.json.JSONObject

private const val FIX_GAP_MS = 60_000L
private val fixing = java.util.concurrent.atomic.AtomicBoolean(false)
@Volatile private var fixAt = 0L

private fun WebServer.sambaFix(st: SambaShares.Status, hs: SambaHook.Status, hook: Boolean) {
    val shares = SambaShares.needsFix(Prefs.sambaOn(ctx), st, hook)
    val hk = SambaHook.needsFix(hook, hs, HookAsset.sha(ctx), HookAsset.binSha)
    if (!shares && !hk) return
    val now = System.currentTimeMillis()
    if (now - fixAt < FIX_GAP_MS || !fixing.compareAndSet(false, true)) return
    fixAt = now
    Thread({
        try {
            if (hk) {
                val r = SambaHook.reapplyWhile({ Prefs.hookOn(ctx) }, HookAsset.body(ctx), { HookAsset.bin(ctx) }) { RootShell.run(ctx, it, 60_000L) }
                LogCatcher.log("INFO", "Samba", "Hook re-apply: ${if (r?.ok == true) "ok" else r?.error}")
            }
            if (shares) {
                val r = SambaShares.reapplyWhile({ Prefs.sambaOn(ctx) }, { Prefs.sambaRo(ctx) }, { Prefs.hookOn(ctx) }) { RootShell.run(ctx, it, 60_000L) }
                LogCatcher.log("INFO", "Samba", "Re-apply: ${if (r?.ok == true) "ok" else r?.error}")
            }
        } catch (e: Exception) { LogCatcher.log("ERROR", "Samba", "Re-apply failed: ${e.message}") }
        finally { fixing.set(false) }
    }, "samba-fix").apply { isDaemon = true }.start()
}

private fun WebServer.sambaStatus(): JSONObject {
    val hook = Prefs.hookOn(ctx)
    val out = RootShell.run(ctx, SambaShares.statusScript() + "\n" + SambaHook.statusScript(), 15_000L).content
    val st = SambaShares.parse(out)
    sambaFix(st, SambaHook.parseStatus(out), hook)
    val mounts = JSONArray()
    for (m in st.mounts) mounts.put(JSONObject().put("name", m.dir.substringAfterLast('/')).put("source", m.source).put("mounted", m.mounted))
    return JSONObject().put("on", SambaShares.isOn(st)).put("want", Prefs.sambaOn(ctx)).put("ro", Prefs.sambaRo(ctx))
        .put("hook", hook).put("reason", SambaShares.reason(st, hook) ?: JSONObject.NULL)
        .put("warn", SambaShares.WARN).put("mounts", mounts)
}

internal fun WebServer.routeSamba(s: Req, uri: String): Reply? = when {
    uri == "/api/samba/status" && s.method == Method.GET -> rootGate(s) ?: json(St.OK, sambaStatus())
    uri == "/api/samba/set" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        if (!req.has("on") || req.opt("on") !is Boolean) throw IllegalArgumentException("on must be true or false")
        if (req.has("ro") && req.opt("ro") !is Boolean) throw IllegalArgumentException("ro must be true or false")
        val on = req.getBoolean("on")
        val ro = if (req.has("ro")) req.getBoolean("ro") else Prefs.sambaRo(ctx)
        // Shares stay off: only remember the Read-only choice, no root command.
        if (!on && !Prefs.sambaOn(ctx)) {
            Prefs.setSambaRo(ctx, ro)
            return@run json(St.OK, sambaStatus().put("ok", true).put("error", JSONObject.NULL))
        }
        auditShell(s.remoteIpAddress ?: "?", "samba " + (if (on) "on" else "off") + (if (ro) " ro" else " rw"), "samba-set")
        // Save inside the lock so re-apply never sees half a change.
        val r = SmbConf.locked {
            SambaShares.set(on, ro, Prefs.hookOn(ctx)) { RootShell.run(ctx, it, 60_000L) }.also {
                if (it.ok) {
                    Prefs.setSambaOn(ctx, on)
                    Prefs.setSambaRo(ctx, ro)
                }
            }
        }
        json(if (r.ok) St.OK else St.CONFLICT, sambaStatus().put("ok", r.ok).put("error", r.error ?: JSONObject.NULL))
    }
    uri == "/api/samba/hook" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        if (!req.has("on") || req.opt("on") !is Boolean) throw IllegalArgumentException("on must be true or false")
        val on = req.getBoolean("on")
        auditShell(s.remoteIpAddress ?: "?", "samba hook " + (if (on) "on" else "off"), "samba-hook")
        val r = synchronized(SambaHook) {
            try {
                if (on) SambaHook.ensureJobsDir(ctx.filesDir)
                SambaHook.set(on, HookAsset.body(ctx), if (on) HookAsset.bin(ctx) else SambaHook.Bin("", HookAsset.binSha)) { RootShell.run(ctx, it, 60_000L) }.also { if (it.ok) Prefs.setHookOn(ctx, on) }
            } catch (e: IllegalStateException) { SambaShares.Result(false, e.message) }
        }
        if (r.ok && !on) SambaHook.clearJobs(ctx.filesDir, all = true)
        json(if (r.ok) St.OK else St.CONFLICT, sambaStatus().put("ok", r.ok).put("error", r.error ?: JSONObject.NULL))
    }
    else -> null
}
