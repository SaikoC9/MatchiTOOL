package com.matchi.tool

import org.json.JSONObject

internal fun WebServer.routeAdb(s: Req, uri: String): Reply? = when {
    uri == "/api/adb_shell" && s.method == Method.POST -> rootGate(s) ?: adbShell(s)
    else -> null
}

private fun WebServer.adbShell(s: Req): Reply {
    val req = body(s)
    val command = req.optString("cmd")
    if (command.isBlank() || command.length > 128_000 || command.contains('\u0000'))
        throw IllegalArgumentException("command must be 1 to 128 KB and contain no NUL bytes")
    commandBlocked(s, command)?.let { return it }
    val why = AdbShell.refusal(AdbInstall.probe(ctx.filesDir, 1_500L))
    if (why != null) return adbReply(false, why, ready = false)
    auditShell(s.remoteIpAddress ?: "?", command, "adb_shell")
    traceCommand(s, command)
    val t = AdbShell.timeout(if (req.has("timeout")) req.optLong("timeout", AdbShell.DEFAULT_MS) else null)
    val r = AdbInstall.shell(ctx.filesDir, tagged(s, command), t)
    return adbReply(r.ok, r.message)
}

private fun WebServer.adbReply(success: Boolean, content: String, ready: Boolean = true): Reply =
    json(St.OK, JSONObject().put("success", success).put("content", content).put("adb", true).put("ready", ready))
