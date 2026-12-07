package com.matchi.tool

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import io.ktor.util.AttributeKey
import io.ktor.util.pipeline.PipelineContext
import org.json.JSONObject
import kotlin.coroutines.cancellation.CancellationException

/*
 * The one guard for the Ktor web host (1.5.0 step 3). It runs before every route and does what WebServer.serve() does now, in the same order:
 * Host header, hotspot network, page / 404, Origin, login lockout, session cookie, body limit, error answer, plugin log line.
 * Routes (step 5) only call rootGate: `if (call.denyRoot()) return@post`.
 * Whatever is not "/", "/index.html" or a plain "/api/..." path is answered 404 here and never reaches a route.
 * The client address is the socket address (request.local): no forwarded header is ever trusted.
 */

/** Everything the guard needs from the app. The Android version is KtorGuardEnv.kt; tests use a fake. */
internal interface GuardEnv {
    val login: LoginGuard
    val tlsActive: Boolean
    fun isHotspotClient(ip: String): Boolean
    fun sessionValid(token: String?, touch: Boolean): Boolean
    fun sessionAgeMs(token: String?): Long?
    fun rootOverHttp(): Boolean
    fun csp(): String
    fun log(level: String, tag: String, msg: String)
    fun unexpected(site: String, e: Throwable)
    /** A refusal a route throws on purpose (shown as a plain 400); anything else is also logged as a bug. */
    fun deliberate(e: Exception): Boolean = e is IllegalArgumentException || e is IllegalStateException || e is java.io.IOException || e is org.json.JSONException
    fun clientIp(call: ApplicationCall): String = call.request.local.remoteAddress
    // Host the client asked for, "host:port". NOT headers[Host]: over HTTP/2 Ktor has no Host header and keeps ":authority" out of headers;
    // only call.request.local (Http2LocalConnectionPoint / NettyConnectionPoint, Ktor 3.0.3) gives it, for HTTP/1.1 and HTTP/2 alike.
    // Both read what the client sent and fall back to the local address only when it sent nothing. A bad port makes toInt() throw: refused.
    fun hostHeader(call: ApplicationCall): String? = try {
        val l = call.request.local
        val h = l.serverHost
        if (h.contains(':') && !h.startsWith("[")) "[$h]:${l.serverPort}" else "$h:${l.serverPort}"
    } catch (_: Exception) { null }
}

internal class GuardConfig { var env: GuardEnv? = null }

/** The login slot of this call. A route that is done with the local password check calls release() (router checks can wait); the guard releases it at the end anyway. */
internal class LoginSlot(private val guard: LoginGuard, private var held: Boolean, private val loopback: Boolean = false) {
    @Synchronized fun release() { if (held) { held = false; guard.endAttempt(loopback) } }
}

internal val GuardEnvKey = AttributeKey<GuardEnv>("matchi.guardEnv")
internal val SessionTokenKey = AttributeKey<String>("matchi.sessionToken")
internal val LoginSlotKey = AttributeKey<LoginSlot>("matchi.loginSlot")

internal val MatchiGuard = createApplicationPlugin(name = "MatchiGuard", createConfiguration = ::GuardConfig) {
    val env = pluginConfig.env ?: throw IllegalStateException("MatchiGuard: env is not set")
    application.intercept(ApplicationCallPipeline.Plugins) { guardCall(env) }
}

internal suspend fun ApplicationCall.respondJson(status: HttpStatusCode, o: Any) =
    respondText(o.toString(), ContentType.Application.Json.withCharset(Charsets.UTF_8), status)

private suspend fun <C : ApplicationCall> PipelineContext<Unit, C>.deny(status: HttpStatusCode, o: Any, retryAfter: String? = null) {
    if (retryAfter != null) context.response.headers.append(HttpHeaders.RetryAfter, retryAfter)
    context.respondJson(status, o)
    finish()
}

private fun hardenHeaders(env: GuardEnv, call: ApplicationCall, cache: String) {
    val h = call.response.headers
    h.append(HttpHeaders.CacheControl, cache)
    h.append("X-Content-Type-Options", "nosniff")
    h.append("X-Frame-Options", "DENY")
    h.append("Referrer-Policy", "no-referrer")
    h.append("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
    h.append("Content-Security-Policy", env.csp())
}

private suspend fun <C : ApplicationCall> PipelineContext<Unit, C>.guardCall(env: GuardEnv) {
    val c: ApplicationCall = context
    val path = c.request.path()
    val isPage = path == "/" || path == "/index.html"
    c.attributes.put(GuardEnvKey, env)
    // The page route sets nothing but its ETag: its Cache-Control (no-cache) is set here, every other answer is no-store.
    hardenHeaders(env, c, if (isPage) "no-cache" else "no-store")
    val host = env.hostHeader(c)
    val ip = env.clientIp(c)
    // DNS-rebinding guard: only IP addresses and "localhost" are valid Host values.
    if (!hostHeaderAllowed(host)) { deny(HttpStatusCode.Forbidden, JSONObject().put("error", "open the console by its IP address, not a host name")); return }
    // Network check first for EVERY path, so hosts outside the hotspot cannot fingerprint the app.
    if (!env.isHotspotClient(ip)) { deny(HttpStatusCode.Forbidden, JSONObject().put("error", "ZTE hotspot network access only")); return }
    if (isPage) return
    if (!path.startsWith("/api/") || pathSuspicious(path)) {
        c.respondText("404", ContentType.Text.Plain, HttpStatusCode.NotFound); finish(); return
    }
    val origin = c.request.headers[HttpHeaders.Origin]
    if (origin != null && !originAllowed(origin, host, env.tlsActive)) { deny(HttpStatusCode.Forbidden, JSONObject().put("error", "cross-origin request refused")); return }

    if (c.request.httpMethod == HttpMethod.Post && path == GUARD_LOGIN_PATH) { loginCall(env, ip, path); return }

    val token = requestToken(c.request.headers[HttpHeaders.Cookie], c.request.headers["x-token"])
    if (!env.sessionValid(token, touch = c.request.headers["x-active"] == "1")) { deny(HttpStatusCode.Unauthorized, JSONObject().put("error", "Session expired or invalid - log in again")); return }
    if (token != null) c.attributes.put(SessionTokenKey, token)
    if (bodyDenied(path)) return
    runRoute(env, path)
}

/** Only password guesses at /api/login count toward the lockout (same order as WebServer.serve): slot, lock check, body limit, then the route. */
private suspend fun <C : ApplicationCall> PipelineContext<Unit, C>.loginCall(env: GuardEnv, ip: String, path: String) {
    val loop = isLoopbackAddress(ip)
    if (!env.login.tryBeginAttempt(loop)) { deny(HttpStatusCode.TooManyRequests, JSONObject().put("error", "too many attempts at once, wait a moment"), "2"); return }
    val slot = LoginSlot(env.login, held = true, loopback = loop)
    context.attributes.put(LoginSlotKey, slot)
    try {
        val wait = env.login.retryAfterMs(ip, loop)   // asked after the slot was taken
        if (wait > 0) { deny(HttpStatusCode.TooManyRequests, JSONObject().put("error", "too many bad attempts, wait ${waitText(wait)}"), ((wait + 999) / 1000).toString()); return }
        if (bodyDenied(path)) return
        runRoute(env, path)
    } finally { slot.release() }
}

private suspend fun <C : ApplicationCall> PipelineContext<Unit, C>.bodyDenied(path: String): Boolean {
    if (path in GUARD_UPLOAD_PATHS && context.request.httpMethod == HttpMethod.Post) return false   // POST only: any other method gets the normal cap
    val h = context.request.headers
    // Over HTTP/2 a body can arrive with no Content-Length; the routes would read it as empty. Browsers always send the length.
    val m = context.request.httpMethod
    val h2 = try { context.request.local.version.startsWith("HTTP/2") } catch (_: Exception) { false }
    if (h2 && (m == HttpMethod.Post || m == HttpMethod.Put) && h[HttpHeaders.ContentLength] == null) {
        deny(HttpStatusCode.LengthRequired, JSONObject().put("error", "send a Content-Length (411)")); return true
    }
    val why = bodyRefusal(h[HttpHeaders.ContentLength], h[HttpHeaders.TransferEncoding], bodyLimit(path)) ?: return false
    deny(HttpStatusCode.BadRequest, JSONObject().put("error", why.message))
    return true
}

/** Runs the route. A route that throws gets the same 400 answer as before; the plugin-facing routes get one log line (kind, status, time; never the request). */
private suspend fun <C : ApplicationCall> PipelineContext<Unit, C>.runRoute(env: GuardEnv, path: String) {
    val method = context.request.httpMethod.value
    val kind = PluginLog.kindOf(method, path)
    val t0 = System.nanoTime()
    try {
        proceed()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A stream the browser closed (tab shut) fails its write after the answer started: nothing to answer, nothing to report.
        if (context.response.isCommitted) return
        if (!env.deliberate(e)) env.unexpected("KtorGuard.route", e)
        try { context.respondJson(HttpStatusCode.BadRequest, JSONObject().put("error", e.message ?: "bad request")) }
        catch (e2: Exception) { env.unexpected("KtorGuard.answer", e2) }   // the answer was already started: nothing more to send
    }
    if (kind != null) {
        val ms = (System.nanoTime() - t0) / 1_000_000L
        val code = context.response.status()?.value ?: 200
        env.log(PluginLog.level(code, ms), kind, PluginLog.message(method, path, code, ms))
    }
}

// ---- root gate (used by routes) ----

internal fun rootRefusalBody(r: RootGate.Refusal): JSONObject = JSONObject().put("code", r.code).put("error", when (r) {
    RootGate.Refusal.INSECURE_OFF -> "Root actions are off while this console runs over plain HTTP (not encrypted). Open the console over HTTPS, or switch on \"Root over HTTP\" under Plugins > Root over HTTP."
    RootGate.Refusal.INSECURE -> "This connection is not encrypted (HTTP). Confirm in the page to run root commands anyway."
    RootGate.Refusal.REAUTH -> "Session too old for root commands - sign in again"
})

/**
 * One rule for everything that runs as root or makes root run something (shell, AT writes, IMEI, USB mode, screen input, APK install, plugin upload/erase).
 * Answers 403 and returns true when the call must stop: `if (call.denyRoot()) return@post`.
 */
internal suspend fun ApplicationCall.denyRoot(): Boolean {
    val env = attributes[GuardEnvKey]
    val r = RootGate.decide(env.tlsActive, isLoopbackAddress(env.clientIp(this)), env.rootOverHttp(), request.headers["x-insecure-ok"],
        env.sessionAgeMs(attributes.getOrNull(SessionTokenKey)), RootGate.MAX_SESSION_MS) ?: return false
    respondJson(HttpStatusCode.Forbidden, rootRefusalBody(r))
    return true
}
