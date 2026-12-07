package com.matchi.tool

import org.json.JSONObject

private fun WebServer.wifiAutoJson(): Reply {
    val st = WifiAutoLoop.status(ctx)
    return json(St.OK, JSONObject().put("enabled", st.enabled).put("passwordSaved", st.passwordSaved)
        .put("running", st.running).put("status", st.line))
}

internal fun WebServer.routeWifiAuto(s: Req, uri: String): Reply? = when {
    uri == "/api/wifiauto" && s.method == Method.GET -> wifiAutoJson()
    uri == "/api/wifiauto" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        if (!req.has("enabled") || req.opt("enabled") !is Boolean) throw IllegalArgumentException("enabled must be true or false")
        Prefs.setWifiAutoTether(ctx, req.getBoolean("enabled"))
        WifiAutoLoop.sync(ctx)
        wifiAutoJson()
    }
    else -> null
}
