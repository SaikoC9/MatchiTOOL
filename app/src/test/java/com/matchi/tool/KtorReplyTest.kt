package com.matchi.tool

import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.get
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.request.receive
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/** The Req / Reply layer the WebRoutes*.kt groups use (KtorReply.kt), behind the real guard and a fake app environment. */
private class ReplyEnv : GuardEnv {
    override val login = LoginGuard()
    override val tlsActive = false
    override fun isHotspotClient(ip: String) = true
    override fun sessionValid(token: String?, touch: Boolean) = token == "good"
    override fun sessionAgeMs(token: String?): Long? = 1000L
    override fun rootOverHttp() = false
    override fun csp() = "default-src 'self'"
    override fun log(level: String, tag: String, msg: String) {}
    override fun unexpected(site: String, e: Throwable) {}
    override fun clientIp(call: ApplicationCall) = "192.168.0.7"
    override fun hostHeader(call: ApplicationCall) = "192.168.0.1:8080"
}

private class ClosingStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
    @Volatile var closed = false
    override fun close() { closed = true; super.close() }
}

private fun ApplicationTestBuilder.setup(answer: (Req) -> Reply) {
    application {
        install(MatchiGuard) { env = ReplyEnv() }
        routing {
            route("/api/{path...}") {
                handle {
                    val raw = if ((call.request.headers["Content-Length"]?.toLongOrNull() ?: 0L) > 0L) call.receive<ByteArray>() else ByteArray(0)
                    call.respondReply(answer(Req(call, raw)))
                }
            }
        }
    }
}

private fun io.ktor.client.request.HttpRequestBuilder.session() { header("Cookie", "matchi_sid=good"); header("x-token", "cookie") }

class KtorReplyTest {
    @Test fun reqCarriesMethodUriParametersHeadersBodyAndAddress() = testApplication {
        setup { s ->
            json(St.OK, JSONObject().put("method", s.method.name).put("uri", s.uri).put("since", s.parameters["since"]?.firstOrNull() ?: "")
                .put("plugin", s.headers["x-matchi-plugin"] ?: "").put("ip", s.remoteIpAddress).put("token", s.token ?: "")
                .put("body", s.raw.toString(Charsets.UTF_8)))
        }
        val r = client.post("/api/logs/entries?since=42") { session(); header("x-matchi-plugin", "P.js"); setBody("{\"a\":\"ü\"}") }
        val o = JSONObject(r.bodyAsText())
        assertEquals("POST", o.getString("method"))
        assertEquals("/api/logs/entries", o.getString("uri"))
        assertEquals("42", o.getString("since"))
        assertEquals("P.js", o.getString("plugin"))
        assertEquals("192.168.0.7", o.getString("ip"))
        assertEquals("good", o.getString("token"))
        assertEquals("{\"a\":\"ü\"}", o.getString("body"))   // UTF-8 kept
    }

    @Test fun jsonReplyHasStatusHeadersAndUtf8Type() = testApplication {
        setup { Reply(St.TOO_MANY, JSON_TYPE, "{\"error\":\"x\"}".toByteArray()).also { it.addHeader("Retry-After", "5") } }
        val r = client.get("/api/x") { session() }
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertEquals("5", r.headers["Retry-After"])
        assertTrue(r.headers["Content-Type"]!!.contains("application/json"))
        assertTrue(r.headers["Content-Type"]!!.contains("charset=utf-8", ignoreCase = true))
        assertEquals("no-store", r.headers["Cache-Control"])   // the guard's header is still there
    }

    @Test fun noContentHasNoBody() = testApplication {
        setup { Reply(St.NO_CONTENT, "text/plain") }
        val r = client.get("/api/screen/frame") { session() }
        assertEquals(HttpStatusCode.NoContent, r.status)
        assertEquals("", r.bodyAsText())
    }

    @Test fun binaryBodyAndCustomHeadersArrive() = testApplication {
        setup { Reply(St.OK, "image/jpeg", byteArrayOf(1, 2, 3)).also { it.addHeader("X-Screen-W", "720") } }
        val r = client.get("/api/screen/frame") { session() }
        assertEquals("720", r.headers["X-Screen-W"])
        assertEquals("image/jpeg", r.headers["Content-Type"])
        assertEquals(3, r.bodyAsText().length)
    }

    @Test fun streamIsCopiedAndClosed() = testApplication {
        val s = ClosingStream("event: a\n\nevent: b\n\n".toByteArray())
        setup { Reply(St.OK, "text/event-stream; charset=utf-8", stream = s).also { it.addHeader("X-Accel-Buffering", "no") } }
        val r = client.get("/api/logs/stream") { session() }
        assertEquals("event: a\n\nevent: b\n\n", r.bodyAsText())
        assertEquals("no", r.headers["X-Accel-Buffering"])
        assertTrue(s.closed)
    }

    @Test fun rootRefusalCodesAreTheOnesThePageHandles() {
        assertEquals("reauth", rootRefusalBody(RootGate.Refusal.REAUTH).getString("code"))
        assertEquals("insecure", rootRefusalBody(RootGate.Refusal.INSECURE).getString("code"))
        assertEquals(RootGate.Refusal.INSECURE_OFF.code, rootRefusalBody(RootGate.Refusal.INSECURE_OFF).getString("code"))
    }
}
