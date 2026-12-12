package com.matchi.tool

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val MAX_LOGIN_BODY_BYTES = 4 * 1024

internal fun Route.loginRoutes(web: WebServer) = post(GUARD_LOGIN_PATH) {
    val ip = call.clientIp()
    val slot = call.attributes[LoginSlotKey]
    val pw = try { call.jsonBody(MAX_LOGIN_BODY_BYTES).optString("password").take(200) } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Exception) {
        call.respondJson(HttpStatusCode.BadRequest, JSONObject().put("error", "bad request")); return@post
    }
    val ctx = web.ctx
    var good = withContext(Dispatchers.IO) { Prefs.hasAdminPassword(ctx) && Prefs.checkAdminPassword(ctx, pw) }
    if (!good && pw.isNotEmpty() && !Prefs.hasConsolePassword(ctx) && web.guard.failCount(ip) < 3 && web.guard.mayAskRouter(ip)) {
        slot.release()
        if (withContext(Dispatchers.IO) { ZteClient.verify(ctx, pw) } == true) {
            withContext(Dispatchers.IO) {
                if (Prefs.setZtePass(ctx, pw)) { Sessions.revokeAll(ctx); AghDoor.sweepAsync(ctx) }
                else LogCatcher.log("WARNING", "WebServer", "Signed in with the router password, but it could not be saved (Keystore); older sessions were kept")
            }
            good = true
        }
    }
    if (!good) {
        val loop = isLoopbackAddress(ip)
        web.guard.failed(ip, loop)
        web.auditBusy(ip, "login-failed")   // one line per client per minute
        if (loop) {
            if (!web.guard.enterLoopbackDelay()) {
                call.response.headers.append(HttpHeaders.RetryAfter, "5")
                call.respondJson(HttpStatusCode.TooManyRequests, JSONObject().put("error", "too many bad attempts, wait a few seconds")); return@post
            }
            try { delay(web.guard.loopbackDelayMs()) } finally { web.guard.leaveLoopbackDelay() }
        }
        call.respondJson(HttpStatusCode.Unauthorized, JSONObject().put("error", "Wrong password")); return@post
    }
    web.guard.succeeded(ip, isLoopbackAddress(ip))
    val token = withContext(Dispatchers.IO) { Sessions.issue(ctx) }
    call.response.headers.append("Set-Cookie", sessionCookieHeader(token, Tls.active))
    call.respondJson(HttpStatusCode.OK, JSONObject().put("ok", true))
}
