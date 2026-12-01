package com.matchi.tool

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

// Ktor version of WebServer.login (1.5.0 step 5). It is native because it needs the login slot and sets the session cookie.
// The other auth routes (logout, console password, network rules, Root over HTTP) are WebRoutesAuth.kt.

private const val MAX_LOGIN_BODY_BYTES = 4 * 1024

/** Password login. The guard has taken the login slot and checked the lockout and body size; this releases the slot after the local check. */
internal fun Route.loginRoutes(web: WebServer) = post(GUARD_LOGIN_PATH) {
    val ip = call.clientIp()
    val slot = call.attributes[LoginSlotKey]
    val pw = try { call.jsonBody(MAX_LOGIN_BODY_BYTES).optString("password").take(200) } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e } catch (e: Exception) {
        call.respondJson(HttpStatusCode.BadRequest, JSONObject().put("error", "bad request")); return@post
    }
    val ctx = web.ctx
    // Only the admin password logs in. The router's own password is also accepted when no separate console password is set (asked at most 3 times per address, see LoginGuard.mayAskRouter).
    var good = withContext(Dispatchers.IO) { Prefs.hasAdminPassword(ctx) && Prefs.checkAdminPassword(ctx, pw) }
    if (!good && pw.isNotEmpty() && !Prefs.hasConsolePassword(ctx) && web.guard.failCount(ip) < 3 && web.guard.mayAskRouter(ip)) {
        slot.release()   // the router check can wait for the router lock; the router budget limits it, not the slot
        if (withContext(Dispatchers.IO) { ZteClient.verify(ctx, pw) } == true) {
            // Keystore and the session file are disk work: off the Netty call threads.
            withContext(Dispatchers.IO) {
                if (Prefs.setZtePass(ctx, pw)) { Sessions.revokeAll(ctx); AghDoor.sweepAsync(ctx) }   // the password changed (or was learned): every older session ends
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
    // The token goes into an HttpOnly cookie and NOT into the reply (SessionCookie.kt).
    val token = withContext(Dispatchers.IO) { Sessions.issue(ctx) }
    call.response.headers.append("Set-Cookie", sessionCookieHeader(token, Tls.active))
    call.respondJson(HttpStatusCode.OK, JSONObject().put("ok", true))
}
