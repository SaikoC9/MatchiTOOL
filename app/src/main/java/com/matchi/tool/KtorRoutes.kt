package com.matchi.tool

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.request.contentType
import io.ktor.server.request.receive
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/*
 * Ktor routes (1.5.0 step 5). One module: the guard, the page, login, the APK upload, then one handler for every other /api path.
 * That handler reads the body, runs the WebRoutes*.kt groups on Dispatchers.IO (root shell, router and modem calls block; never on a Netty thread)
 * and writes the Reply. A route refuses by throwing IllegalArgumentException (the guard answers 400). Root routes use rootGate(s).
 */

internal fun Application.matchiModule(web: WebServer, env: GuardEnv) {
    install(MatchiGuard) { this.env = env }
    routing {
        get("/") { call.respondPage(web) }
        get("/index.html") { call.respondPage(web) }
        loginRoutes(web)
        updateStageRoute(web)
        // Every other /api path. Method and path are decided by the groups, in the same order as before; an unknown path is the JSON 404.
        route("/api/{path...}") {
            handle {
                val raw = if ((call.request.headers[HttpHeaders.ContentLength]?.trim()?.toLongOrNull() ?: 0L) > 0L) call.receive<ByteArray>() else ByteArray(0)
                val req = Req(call, raw)
                val reply = withContext(Dispatchers.IO) { web.dispatch(req, req.uri) }
                call.respondReply(reply)
            }
        }
    }
}

/** The page: ETag (reload = 304), gzipped once in WebServer, Cache-Control no-cache comes from the guard. */
internal suspend fun ApplicationCall.respondPage(web: WebServer) {
    val h = response.headers
    h.append(HttpHeaders.ETag, web.pageTag)
    h.append(HttpHeaders.Vary, "Accept-Encoding")
    if (request.headers[HttpHeaders.IfNoneMatch] == web.pageTag) { respondBytes(ByteArray(0), ContentType.Text.Html, HttpStatusCode.NotModified); return }
    val gz = web.pageGzip
    val useGz = gz != null && (request.headers[HttpHeaders.AcceptEncoding] ?: "").contains("gzip", ignoreCase = true)
    if (useGz) h.append(HttpHeaders.ContentEncoding, "gzip")
    respondBytes(if (useGz) gz!! else web.pageBytes, ContentType.Text.Html.withCharset(Charsets.UTF_8), HttpStatusCode.OK)
}

/** The client address (socket address; never a forwarded header). */
internal fun ApplicationCall.clientIp(): String = attributes[GuardEnvKey].clientIp(this)

/** The session token of this call (set by the guard from the cookie + x-token header). */
internal fun ApplicationCall.sessionToken(): String? = attributes.getOrNull(SessionTokenKey)

/** A small JSON body (login). A missing Content-Length is an empty body. Decoded as UTF-8 whatever the Content-Type says. */
internal suspend fun ApplicationCall.jsonBody(max: Int): JSONObject {
    val len = request.headers[HttpHeaders.ContentLength]?.trim()?.toLongOrNull() ?: 0L
    if (len > max) throw IllegalArgumentException("request body too large")
    if (len <= 0L) return JSONObject()
    val text = String(receive<ByteArray>(), Charsets.UTF_8).trim()
    return JSONObject(if (text.isEmpty()) "{}" else text)
}

/**
 * APK upload (multipart field "apk"). The guard does not size-limit this path (GUARD_UPLOAD_PATHS); the cap is here: Content-Length first, then the bytes counted
 * while they are written to a temp file. One upload at a time, free space checked, then ApkUpdater checks size, package and signature.
 */
private fun io.ktor.server.routing.Route.updateStageRoute(web: WebServer) = post("/api/update/stage") {
    if (call.denyRoot()) return@post
    val len = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: -1L
    val cap = ApkUpdater.MAX_BYTES + 1_000_000L
    if (len < 0 || len > cap) throw IllegalArgumentException("Upload must be at most ${ApkUpdater.MAX_BYTES / 1024 / 1024} MB")
    if (!call.request.contentType().match(ContentType.MultiPart.FormData)) throw IllegalArgumentException("Upload must be multipart/form-data (field \"apk\")")
    web.auditShell(call.clientIp(), "len=$len", "update-stage")
    val reply = web.withUploadSlot(len) {
        val tmp = File(web.ctx.cacheDir, "upload-ota-${System.currentTimeMillis()}.tmp")
        try {
            var got = false
            call.receiveMultipart().forEachPart { part ->
                if (!got && part is PartData.FileItem && part.name == "apk") {
                    got = true
                    withContext(Dispatchers.IO) {
                        tmp.outputStream().use { out ->
                            part.provider().toInputStream().use { input ->
                                val buf = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    total += n
                                    if (total > cap) throw IllegalArgumentException("Upload must be at most ${ApkUpdater.MAX_BYTES / 1024 / 1024} MB")
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                    }
                }
                part.dispose()
            }
            if (!got) throw IllegalArgumentException("No file received (multipart field \"apk\")")
            withContext(Dispatchers.IO) { stagedJson(ApkUpdater.stageFile(web.ctx, tmp)) }
        } finally { try { tmp.delete() } catch (e: Exception) { Quiet.note("KtorRoutes.updateStage", e) } }
    }
    call.respondReply(reply)
}
