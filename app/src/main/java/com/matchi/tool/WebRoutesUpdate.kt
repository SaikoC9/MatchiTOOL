package com.matchi.tool

import org.json.JSONObject

// App update (APK) routes: stage, check, fetch, install, status.
// Split out of WebServer.kt (route groups are extension functions; helpers moved with them). Each route function
// returns null when the path is not one of its own, so WebServer.route() can ask the next group.

/** The answer for a staged APK (upload or download). The upload route itself is native Ktor: see updateStageRoute in KtorRoutes.kt. */
internal fun stagedJson(staged: ApkUpdater.Staged): Reply = json(St.OK, JSONObject().put("ok", true)
    .put("oldName", staged.oldName).put("oldCode", staged.oldCode)
    .put("newName", staged.newName).put("newCode", staged.newCode)
    .put("relation", staged.relation)
    .put("size", staged.size).put("sha256", staged.sha256).put("installedSha256", staged.installedSha))

/** OTA step 1: {"url":"https://..."}; asks what the link points to (version, size) without downloading the APK. */
internal fun WebServer.updateCheck(req: JSONObject): Reply {
    val r = ApkUpdater.check(ctx, req.optString("url"))
    return json(St.OK, JSONObject().put("ok", true)
        .put("installedName", r.installedName).put("installedCode", r.installedCode)
        .put("remoteName", r.remoteName).put("relation", r.relation)
        .put("size", r.size).put("sha256", r.sha256).put("source", r.source).put("installedSha256", r.installedSha))
}

/** OTA step 2: {"url":"https://..."}; downloaded by the device, then verified exactly like an uploaded file. */
internal fun WebServer.updateFetch(req: JSONObject): Reply {
    return stagedJson(ApkUpdater.stageFromUrl(ctx, req.optString("url")))
}

internal fun WebServer.updateInstall(req: JSONObject, rollbackOk: Boolean): Reply {
    ApkUpdater.installStaged(ctx, req.optString("sha256"), rollbackOk)
    return json(St.OK, JSONObject().put("ok", true).put("note", "Installing. The host restarts in a few seconds; reload the page when it comes back."))
}

@Suppress("DEPRECATION")
internal fun WebServer.updateStatus(s: Req): Reply {
    val ver = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    return json(St.OK, JSONObject().put("version", ver.versionName ?: "").put("code", ver.versionCode).put("lastUpdate", ver.lastUpdateTime)
        .also { if (s.parameters["log"]?.firstOrNull() == "1") it.put("log", ApkUpdater.lastLog(ctx)) })
}

internal fun WebServer.routeUpdate(s: Req, uri: String): Reply? = when {
    // C11 (1.4.3): stage, check and fetch need the fresh sign-in like install. Check and fetch make the device contact any https address and fetch / stage
    // write up to ApkUpdater.MAX_BYTES to the disk, so a stale, stolen or plugin-held session must not be able to trigger them. All three are started by the
    // person in the Update window (no background poll uses them).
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
