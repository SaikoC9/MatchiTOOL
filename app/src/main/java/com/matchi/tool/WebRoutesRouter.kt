package com.matchi.tool

import org.json.JSONObject

internal fun WebServer.routeRouter(s: Req, uri: String): Reply? = when {
    uri == "/api/zte" && s.method == Method.POST -> run {
        val req = body(s)
        val op = req.optString("op")
        if (op != "get" && op != "set") throw IllegalArgumentException("op must be get or set")
        val po = req.optJSONObject("params") ?: JSONObject()
        val p = LinkedHashMap<String, String>()
        for (k in po.keys()) p[k] = po.optString(k)
        if (op == "set" && NetGoform.needsGate(p)) rootGate(s)?.let { return@run it }
        val raw = ZteClient.call(ctx, op, p, req.optInt("retry", 0).coerceIn(0, 2))
        val parsed: Any = try { JSONObject(raw) } catch (_: Exception) { raw }
        json(St.OK, JSONObject().put("success", true).put("data", parsed).put("info", if (op == "set") ZteClient.lastInfo else ""))
    }
    uri == "/api/usage/daily" && s.method == Method.GET -> json(St.OK, DailyUsage.snapshot(ctx))
    uri == "/api/net/whoami" && s.method == Method.GET -> json(St.OK, JSONObject().put("ip", s.remoteIpAddress ?: ""))
    uri == "/api/net/lan-applied" && s.method == Method.POST -> rootGate(s) ?: run {
        val ip = body(s).optString("ip").trim()
        if (!LanRevert.applied(ctx, ip)) throw IllegalArgumentException("no pending router IP change for that address")
        json(St.OK, JSONObject().put("ok", true))
    }
    uri == "/api/zte/page" && s.method == Method.POST ->
        json(St.OK, JSONObject().put("ok", true).put("text", ZteClient.fetchPage(ctx, body(s).optString("path"))))
    uri == "/api/zte/config" && s.method == Method.GET ->
        json(St.OK, JSONObject().put("host", Prefs.zteHost(ctx)).put("passwordSet", Prefs.ztePass(ctx).isNotEmpty())
            .put("passwordStorageReset", Prefs.passwordStorageReset(ctx)).put("passwordStoredInClear", Prefs.passwordStoredInClear(ctx)))
    uri == "/api/zte/config" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        var routerChanged = false
        val newHost = if (req.has("host")) req.optString("host").trim() else null
        val newPass = if (req.has("password")) req.optString("password") else null
        val wouldChange = (newHost != null && newHost != Prefs.zteHost(ctx)) || (newPass != null && newPass != Prefs.ztePass(ctx))
        if (wouldChange && Prefs.hasAdminPassword(ctx)) {
            val ip = s.remoteIpAddress ?: "?"
            passwordGate(s, req.optString("current").take(200), "Current password is wrong (send it as \"current\")")?.let { return@run it }
            auditShell(ip, "zte-config host=" + (newHost != null) + " password=" + (newPass != null), "zte-config")
        }
        if (req.has("host")) {
            val host = req.optString("host").trim()
            val hostChanged = host != Prefs.zteHost(ctx)
            Prefs.setZteHost(ctx, host)
            if (hostChanged) routerChanged = true
        }
        if (req.has("password")) {
            val changed = req.optString("password") != Prefs.ztePass(ctx)
            if (!Prefs.setZtePass(ctx, req.optString("password")))
                throw IllegalArgumentException("The Android key store could not encrypt the password, so it was NOT saved")
            if (changed) {
                routerChanged = true
                Sessions.revokeAllExcept(ctx, sessionToken(s)); AghDoor.sweepAsync(ctx)   // other sessions end; this one stays
            }
        }
        if (routerChanged) ZteClient.reset()
        json(St.OK, JSONObject().put("ok", true))
    }
    else -> null
}
