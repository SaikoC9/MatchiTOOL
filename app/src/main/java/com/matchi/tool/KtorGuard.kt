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
    fun deliberate(e: Exception): Boolean = e is IllegalArgumentException || e is IllegalStateException || e is java.io.IOException || e is org.json.JSONException
    fun clientIp(call: ApplicationCall): String = call.request.local.remoteAddress
    fun hostHeader(call: ApplicationCall): String? = try {
        val l = call.request.local
        val h = l.serverHost
        if (h.contains(':') && !h.startsWith("[")) "[$h]:${l.serverPort}" else "$h:${l.serverPort}"
    } catch (_: Exception) { null }
}

internal class GuardConfig { var env: GuardEnv? = null }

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
    hardenHeaders(env, c, if (isPage) "no-cache" else "no-store")
    val host = env.hostHeader(c)
    val ip = env.clientIp(c)
    if (!hostHeaderAllowed(host)) { deny(HttpStatusCode.Forbidden, JSONObject().put("error", "open the console by its IP address, not a host name")); return }
    if (!env.isHotspotClient(ip)) { deny(HttpStatusCode.Forbidden, JSONObject().put("error", "ZTE hotspot network access only")); return }
    if (isPage) return
    if (!path.startsWith("/api/") || pathSuspicious(path)) {
        c.respondText("404", ContentType.Text.Plain, HttpStatusCode.NotFound); finish(); return
    }
    val origin = c.request.headers[HttpHeaders.Origin]
    if (origin != null && !originAllowed(origin, host, env.tlsActive)) { deny(HttpStatusCode.Forbidden, JSONObject().put("error", "cross-origin request refused")); return }

    if (c.request.httpMethod == HttpMethod.Post && path == GUARD_LOGIN_PATH) { loginCall(env, ip, path); return }

    if (path in GUARD_OPEN_PATHS) { if (bodyDenied(path)) return; runRoute(env, path); return }

    val token = requestToken(c.request.headers[HttpHeaders.Cookie], c.request.headers["x-token"])
    if (!env.sessionValid(token, touch = c.request.headers["x-active"] == "1")) { deny(HttpStatusCode.Unauthorized, JSONObject().put("error", "Session expired or invalid - log in again")); return }
    if (token != null) c.attributes.put(SessionTokenKey, token)
    if (bodyDenied(path)) return
    runRoute(env, path)
}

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
    if (path in GUARD_UPLOAD_PATHS && context.request.httpMethod == HttpMethod.Post) return false
    val h = context.request.headers
    val m = context.request.httpMethod
    val h2 = try { context.request.local.version.startsWith("HTTP/2") } catch (_: Exception) { false }
    if (h2 && (m == HttpMethod.Post || m == HttpMethod.Put) && h[HttpHeaders.ContentLength] == null) {
        deny(HttpStatusCode.LengthRequired, JSONObject().put("error", "send a Content-Length (411)")); return true
    }
    val why = bodyRefusal(h[HttpHeaders.ContentLength], h[HttpHeaders.TransferEncoding], bodyLimit(path)) ?: return false
    deny(HttpStatusCode.BadRequest, JSONObject().put("error", why.message))
    return true
}

private suspend fun <C : ApplicationCall> PipelineContext<Unit, C>.runRoute(env: GuardEnv, path: String) {
    val method = context.request.httpMethod.value
    val kind = PluginLog.kindOf(method, path)
    val t0 = System.nanoTime()
    try {
        proceed()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (context.response.isCommitted) return
        if (!env.deliberate(e)) env.unexpected("KtorGuard.route", e)
        try { context.respondJson(HttpStatusCode.BadRequest, JSONObject().put("error", e.message ?: "bad request")) }
        catch (e2: Exception) { env.unexpected("KtorGuard.answer", e2) }
    }
    if (kind != null) {
        val ms = (System.nanoTime() - t0) / 1_000_000L
        val code = context.response.status()?.value ?: 200
        env.log(PluginLog.level(code, ms), kind, PluginLog.message(method, path, code, ms))
    }
}

internal fun rootRefusalBody(r: RootGate.Refusal): JSONObject = JSONObject().put("code", r.code).put("error", when (r) {
    RootGate.Refusal.INSECURE_OFF -> "Root actions are off while this console runs over plain HTTP (not encrypted). Open the console over HTTPS, or switch on \"Root over HTTP\" under Plugins > Root over HTTP."
    RootGate.Refusal.INSECURE -> "This connection is not encrypted (HTTP). Confirm in the page to run root commands anyway."
    RootGate.Refusal.REAUTH -> "Session too old for root commands - sign in again"
})

internal suspend fun ApplicationCall.denyRoot(): Boolean {
    val env = attributes[GuardEnvKey]
    val r = RootGate.decide(env.tlsActive, isLoopbackAddress(env.clientIp(this)), env.rootOverHttp(), request.headers["x-insecure-ok"],
        env.sessionAgeMs(attributes.getOrNull(SessionTokenKey)), RootGate.MAX_SESSION_MS) ?: return false
    respondJson(HttpStatusCode.Forbidden, rootRefusalBody(r))
    return true
}
