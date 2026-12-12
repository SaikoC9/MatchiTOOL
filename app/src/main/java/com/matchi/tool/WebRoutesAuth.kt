package com.matchi.tool

import org.json.JSONArray
import org.json.JSONObject

internal fun WebServer.routeAuth(s: Req, uri: String): Reply? = when {
    uri == "/api/logout" && s.method == Method.POST -> {
        Sessions.revoke(ctx, sessionToken(s))
        AghDoor.sweepAsync(ctx)
        json(St.OK, JSONObject().put("ok", true)).also { it.addHeader("Set-Cookie", clearSessionCookieHeader(Tls.active)) }
    }
    uri == "/api/terms" && s.method == Method.GET ->
        TermsGate.accepted(Prefs.terms(ctx)).let { ok ->
            val o = JSONObject().put("accepted", ok)
            if (!ok) RootShell.lastGranted?.let { o.put("root", it) }
            json(St.OK, o)
        }
    uri == "/api/terms" && s.method == Method.POST -> run {
        if (!body(s).optBoolean("accept", false)) return@run json(St.BAD_REQUEST, JSONObject().put("error", "accept must be true"))
        if (!TermsGate.accepted(Prefs.terms(ctx))) {
            Prefs.setTerms(ctx, TermsGate.OK)
            LogCatcher.log("INFO", "WebServer", "Terms accepted from " + (s.remoteIpAddress ?: "?"))
        }
        json(St.OK, JSONObject().put("ok", true).put("accepted", true))
    }
    uri == "/api/console/password" && s.method == Method.GET ->
        json(St.OK, JSONObject().put("separate", Prefs.hasConsolePassword(ctx)).put("minLength", Prefs.MIN_CONSOLE_PW))
    uri == "/api/console/password" && s.method == Method.POST -> run {
        val req = body(s, MAX_LOGIN_BODY)
        passwordGate(s, req.optString("current").take(200), "Current password is wrong")?.let { return@run it }
        Prefs.setConsolePassword(ctx, req.optString("password").take(200))   // empty = go back to the router password
        Sessions.revokeAllExcept(ctx, sessionToken(s))
        AghDoor.sweepAsync(ctx)
        auditShell(s.remoteIpAddress ?: "?", "console-password " + (if (Prefs.hasConsolePassword(ctx)) "set" else "removed"), "console-password")
        json(St.OK, JSONObject().put("ok", true).put("separate", Prefs.hasConsolePassword(ctx)))
    }
    uri == "/api/security/net" && s.method == Method.GET ->
        json(St.OK, JSONObject().put("strict", Prefs.netStrict(ctx)).put("defaults", JSONArray(NetPolicy.DEFAULT_HOSTS)).put("extra", JSONArray(Prefs.netHosts(ctx))))
    uri == "/api/security/net" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val ip = s.remoteIpAddress ?: "?"
        passwordGate(s, req.optString("password").take(200), "Password is wrong")?.let { return@run it }
        if (req.has("strict")) Prefs.setNetStrict(ctx, req.optBoolean("strict", true))
        val bad = JSONArray()
        if (req.has("hosts")) {
            val arr = req.optJSONArray("hosts") ?: throw IllegalArgumentException("hosts must be an array")
            val raw = (0 until arr.length()).map { arr.optString(it) }
            for (r in raw) if (r.isNotBlank() && NetPolicy.cleanEntry(r) == null) bad.put(r.take(100))
            Prefs.setNetHosts(ctx, raw)
        }
        auditShell(ip, "net-policy strict=" + Prefs.netStrict(ctx) + " hosts=" + Prefs.netHosts(ctx).joinToString(","), "net-policy")
        json(St.OK, JSONObject().put("ok", true).put("strict", Prefs.netStrict(ctx)).put("extra", JSONArray(Prefs.netHosts(ctx))).put("rejected", bad))
    }
    uri == "/api/security/http" && s.method == Method.GET ->
        json(St.OK, JSONObject().put("allowRootOverHttp", Prefs.rootOverHttp(ctx)).put("tls", Tls.active))
    uri == "/api/security/http" && s.method == Method.POST -> run {
        val req = body(s)
        val ip = s.remoteIpAddress ?: "?"
        if (!RootGate.freshEnough(Sessions.ageMs(ctx, sessionToken(s)), SHELL_MAX_SESSION_MS))
            return@run json(St.FORBIDDEN, JSONObject().put("code", "reauth").put("error", "Session too old - sign in again"))
        passwordGate(s, req.optString("password").take(200), "Password is wrong")?.let { return@run it }
        Prefs.setRootOverHttp(ctx, req.optBoolean("allow", false))
        auditShell(ip, "root-over-http " + Prefs.rootOverHttp(ctx), "net-policy")
        json(St.OK, JSONObject().put("ok", true).put("allowRootOverHttp", Prefs.rootOverHttp(ctx)))
    }
    else -> null
}
