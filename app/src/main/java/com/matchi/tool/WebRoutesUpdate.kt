package com.matchi.tool

import org.json.JSONObject

internal fun stagedJson(staged: ApkUpdater.Staged): Reply = json(St.OK, JSONObject().put("ok", true)
    .put("oldName", staged.oldName).put("oldCode", staged.oldCode)
    .put("newName", staged.newName).put("newCode", staged.newCode)
    .put("relation", staged.relation)
    .put("size", staged.size).put("sha256", staged.sha256).put("installedSha256", staged.installedSha))

internal fun WebServer.updateCheck(req: JSONObject): Reply {
    val r = ApkUpdater.check(ctx, req.optString("url"))
    return json(St.OK, JSONObject().put("ok", true)
        .put("installedName", r.installedName).put("installedCode", r.installedCode)
        .put("remoteName", r.remoteName).put("relation", r.relation)
        .put("size", r.size).put("sha256", r.sha256).put("source", r.source).put("installedSha256", r.installedSha))
}

internal fun WebServer.updateFetch(req: JSONObject): Reply {
    return stagedJson(ApkUpdater.stageFromUrl(ctx, req.optString("url")))
}

internal fun WebServer.updateInstall(req: JSONObject, rollbackOk: Boolean): Reply {
    val note = when (ApkUpdater.installStaged(ctx, req.optString("sha256"), rollbackOk)) {
        ApkUpdater.Via.USER -> "Confirm the install on the F50 screen: open MatchiTOOL there. The host restarts after it."
        ApkUpdater.Via.ADB -> "Installing through ADB. The host restarts after it; reload the page when it comes back."
        ApkUpdater.Via.HOOK -> "Queued. The hook installs it within 30 s. The host restarts after it; reload the page when it comes back."
        ApkUpdater.Via.ROOT -> "Installing. The host restarts in a few seconds; reload the page when it comes back."
    }
    return json(St.OK, JSONObject().put("ok", true).put("note", note))
}

@Suppress("DEPRECATION")
internal fun WebServer.updateStatus(s: Req): Reply {
    val ver = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    return json(St.OK, JSONObject().put("version", ver.versionName ?: "").put("code", ver.versionCode).put("lastUpdate", ver.lastUpdateTime)
        .also { if (s.parameters["log"]?.firstOrNull() == "1") it.put("log", ApkUpdater.lastLog(ctx)) })
}

internal fun WebServer.routeUpdate(s: Req, uri: String): Reply? = when {
    uri == "/api/update/check" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        auditBusy(s.remoteIpAddress ?: "?", "update-check")
        updateCheck(req)
    }
    uri == "/api/update/fetch" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        auditShell(s.remoteIpAddress ?: "?", req.toString(), "update-fetch")
        updateFetch(req)
    }
    uri == "/api/update/install" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val rollback = ApkUpdater.stagedIsRollback()
        if (rollback) passwordGate(s, req.optString("password").take(200), "Password is wrong")?.let { return@run it }
        auditShell(s.remoteIpAddress ?: "?", JSONObject().put("sha256", req.optString("sha256")).toString(), "update-install")
        updateInstall(req, rollback)
    }
    uri == "/api/update/status" && s.method == Method.GET -> updateStatus(s)
    else -> null
}
