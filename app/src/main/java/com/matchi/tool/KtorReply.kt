package com.matchi.tool

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import org.json.JSONObject
import java.io.InputStream

/*
 * What the route groups (WebRoutes*.kt) talk to (1.5.0 step 5). A route gets a [Req] (the call, its body already read) and returns a [Reply]
 * (or null = "not mine, ask the next group"). One Ktor handler in KtorRoutes.kt runs the groups on Dispatchers.IO and writes the Reply.
 * Security headers, Host / network / Origin / login / session / body-size checks are the guard's job (KtorGuard.kt), not the routes'.
 */

internal enum class Method { GET, POST, PUT, DELETE, HEAD, OPTIONS, OTHER }

/** HTTP status numbers the routes use. */
internal object St {
    const val OK = 200; const val NO_CONTENT = 204; const val BAD_REQUEST = 400; const val UNAUTHORIZED = 401; const val FORBIDDEN = 403
    const val NOT_FOUND = 404; const val CONFLICT = 409; const val TOO_MANY = 429; const val INTERNAL_ERROR = 500
}

/** One answer. A body is [bytes] or a [stream] (copied and flushed as it comes, so event streams work; closed when done). */
internal class Reply(val status: Int, val type: String, val bytes: ByteArray = ByteArray(0), val stream: InputStream? = null) {
    val headers = ArrayList<Pair<String, String>>()
    fun addHeader(name: String, value: String) { headers.add(name to value) }
}

internal const val JSON_TYPE = "application/json; charset=utf-8"

internal fun jsonReply(status: Int, o: Any): Reply = Reply(status, JSON_TYPE, o.toString().toByteArray(Charsets.UTF_8))

internal class Hdr(private val call: ApplicationCall) { operator fun get(name: String): String? = call.request.headers[name] }

/** The request as a route sees it. [raw] is the body (empty for GET); the guard already checked its size. */
internal class Req(val call: ApplicationCall, val raw: ByteArray) {
    val uri: String = call.request.path()
    val method: Method = try { Method.valueOf(call.request.httpMethod.value) } catch (_: IllegalArgumentException) { Method.OTHER }
    val remoteIpAddress: String = call.clientIp()
    val token: String? = call.sessionToken()
    val headers = Hdr(call)
    val parameters: Map<String, List<String>> by lazy { call.request.queryParameters.entries().associate { it.key to it.value } }
}

internal suspend fun ApplicationCall.respondReply(r: Reply) {
    for ((k, v) in r.headers) response.headers.append(k, v)
    val ct = ContentType.parse(r.type)
    val st = HttpStatusCode.fromValue(r.status)
    val s = r.stream
    if (s == null) { respondBytes(r.bytes, ct, st); return }
    respondOutputStream(ct, st) {
        s.use { i ->
            val buf = ByteArray(8192)
            while (true) {
                val n = i.read(buf)
                if (n < 0) break
                write(buf, 0, n)
                flush()   // an event frame must leave now, not when a buffer fills
            }
        }
    }
}
internal fun json(code: Int, o: Any): Reply = jsonReply(code, o)
