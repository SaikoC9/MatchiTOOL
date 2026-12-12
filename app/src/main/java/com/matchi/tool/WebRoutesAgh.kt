package com.matchi.tool

import org.json.JSONObject

internal fun WebServer.routeAgh(s: Req, uri: String): Reply? = when {
    uri == "/api/agh/door" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val ip = s.remoteIpAddress ?: "?"
        if (isLoopbackIp(ip)) return@run json(St.OK, JSONObject().put("ok", true).put("local", true))
        if (req.optBoolean("close", false)) {
            AghDoor.close(ctx, ip)
            auditShell(ip, "agh-door close", "agh-door")
            return@run json(St.OK, JSONObject().put("ok", true))
        }
        val why = AghDoor.open(ctx, ip, sessionToken(s))
        auditShell(ip, "agh-door open " + (why ?: "ok"), "agh-door")
        if (why != null) json(St.CONFLICT, JSONObject().put("ok", false).put("error", why))
        else json(St.OK, JSONObject().put("ok", true).put("minutes", (AghDoor.DOOR_MS / 60000).toInt()))
    }
    else -> null
}
