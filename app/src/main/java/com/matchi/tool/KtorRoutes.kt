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

internal fun Application.matchiModule(web: WebServer, env: GuardEnv) {
    install(MatchiGuard) { this.env = env }
    routing {
        get("/") { call.respondPage(web) }
        get("/index.html") { call.respondPage(web) }
        loginRoutes(web)
        updateStageRoute(web)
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

internal fun ApplicationCall.clientIp(): String = attributes[GuardEnvKey].clientIp(this)

internal fun ApplicationCall.sessionToken(): String? = attributes.getOrNull(SessionTokenKey)

internal suspend fun ApplicationCall.jsonBody(max: Int): JSONObject {
    val len = request.headers[HttpHeaders.ContentLength]?.trim()?.toLongOrNull() ?: 0L
    if (len > max) throw IllegalArgumentException("request body too large")
    if (len <= 0L) return JSONObject()
    val text = String(receive<ByteArray>(), Charsets.UTF_8).trim()
    return JSONObject(if (text.isEmpty()) "{}" else text)
}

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
