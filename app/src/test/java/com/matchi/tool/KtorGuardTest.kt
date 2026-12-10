package com.matchi.tool

import io.ktor.client.request.header
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeEnv : GuardEnv {
    override val login = LoginGuard()
    override var tlsActive = false
    var hotspot = true
    var overHttp = false
    var ageMs: Long? = 1000L
    var lastToken: String? = null
    var lastTouch: Boolean? = null
    val logs = ArrayList<String>()
    val bugs = ArrayList<Throwable>()
    override fun isHotspotClient(ip: String) = hotspot
    override fun sessionValid(token: String?, touch: Boolean): Boolean { lastToken = token; lastTouch = touch; return token == "good" }
    override fun sessionAgeMs(token: String?) = ageMs
    override fun rootOverHttp() = overHttp
    override fun csp() = "default-src 'self'"
    override fun log(level: String, tag: String, msg: String) { logs.add("$level|$tag|$msg") }
    override fun unexpected(site: String, e: Throwable) { bugs.add(e) }
    override fun clientIp(call: ApplicationCall) = call.request.headers["X-Test-Ip"] ?: "192.168.0.2"
    override fun hostHeader(call: ApplicationCall) = call.request.headers["X-Test-Host"] ?: "192.168.0.1:8080"
}

private fun ApplicationTestBuilder.setup(e: FakeEnv) {
    application {
        install(MatchiGuard) { env = e }
        routing {
            get("/") { call.respondText("page") }
            get("/api/ping") { call.respondText("pong") }
            get("/api/terms") { call.respondText("terms") }
            post("/api/terms") { call.respondText("terms-ok") }
            post("/api/login") { call.attributes[LoginSlotKey].release(); call.respondText("login-ok") }
            post("/api/boom") { throw IllegalArgumentException("nope") }
            post("/api/bug") { throw RuntimeException("bug") }
            post("/api/root") { if (call.denyRoot()) return@post; call.respondText("root-ok") }
            get("/api/user_shell") { call.respondText("shell") }
        }
    }
}

private const val SESSION = "matchi_sid=good"

class KtorGuardTest {
    @Test fun hostNameIsRefused() = testApplication {
        val e = FakeEnv(); setup(e)
        val r = client.get("/api/ping") { header("X-Test-Host", "evil.example") }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertTrue(r.bodyAsText().contains("IP address"))
    }

    @Test fun clientOutsideHotspotIsRefusedEvenOnThePage() = testApplication {
        val e = FakeEnv(); e.hotspot = false; setup(e)
        val r = client.get("/")
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertTrue(r.bodyAsText().contains("hotspot"))
    }

    @Test fun pageNeedsNoSession() = testApplication {
        val e = FakeEnv(); setup(e)
        val r = client.get("/")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("no-cache", r.headers["Cache-Control"])
    }

    @Test fun otherPathsAre404() = testApplication {
        val e = FakeEnv(); setup(e)
        val r = client.get("/other")
        assertEquals(HttpStatusCode.NotFound, r.status)
        assertEquals("404", r.bodyAsText())
    }

    @Test fun termsNeedNoSession() = testApplication {
        val e = FakeEnv(); setup(e)
        assertEquals("terms", client.get("/api/terms").bodyAsText())
        assertEquals("terms-ok", client.post("/api/terms") { setBody("{}") }.bodyAsText())
    }

    @Test fun termsStillNeedTheHotspotAndHost() = testApplication {
        val e = FakeEnv(); setup(e)
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/terms") { header("X-Test-Host", "evil.example") }.status)
        e.hotspot = false
        assertEquals(HttpStatusCode.Forbidden, client.get("/api/terms").status)
    }

    @Test fun apiNeedsSession() = testApplication {
        val e = FakeEnv(); setup(e)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/ping").status)
    }

    @Test fun cookieWithoutMarkerHeaderIsNoSession() = testApplication {
        val e = FakeEnv(); setup(e)
        val r = client.get("/api/ping") { header("Cookie", SESSION) }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        assertNull(e.lastToken)
    }

    @Test fun sessionWithMarkerPasses() = testApplication {
        val e = FakeEnv(); setup(e)
        val r = client.get("/api/ping") { header("Cookie", SESSION); header("x-token", "cookie") }
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("pong", r.bodyAsText())
        assertEquals("good", e.lastToken)
        assertEquals(false, e.lastTouch)   // a poll does not restart the idle timer
    }

    @Test fun activeHeaderTouchesTheSession() = testApplication {
        val e = FakeEnv(); setup(e)
        client.get("/api/ping") { header("Cookie", SESSION); header("x-token", "cookie"); header("x-active", "1") }
        assertEquals(true, e.lastTouch)
    }

    @Test fun crossOriginIsRefusedSameOriginPasses() = testApplication {
        val e = FakeEnv(); setup(e)
        val bad = client.get("/api/ping") { header("Cookie", SESSION); header("x-token", "cookie"); header("Origin", "http://evil.example") }
        assertEquals(HttpStatusCode.Forbidden, bad.status)
        assertTrue(bad.bodyAsText().contains("cross-origin"))
        val ok = client.get("/api/ping") { header("Cookie", SESSION); header("x-token", "cookie"); header("Origin", "http://192.168.0.1:8080") }
        assertEquals(HttpStatusCode.OK, ok.status)
    }

    @Test fun answersCarryTheSecurityHeaders() = testApplication {
        val e = FakeEnv(); setup(e)
        val r = client.get("/api/ping") { header("Cookie", SESSION); header("x-token", "cookie") }
        assertEquals("no-store", r.headers["Cache-Control"])
        assertEquals("DENY", r.headers["X-Frame-Options"])
        assertEquals("nosniff", r.headers["X-Content-Type-Options"])
        assertEquals("default-src 'self'", r.headers["Content-Security-Policy"])
    }

    @Test fun deliberateRefusalIsA400WithoutBugLog() = testApplication {
        val e = FakeEnv(); setup(e)
        val r = client.post("/api/boom") { header("Cookie", SESSION); header("x-token", "cookie") }
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertTrue(r.bodyAsText().contains("nope"))
        assertTrue(e.bugs.isEmpty())
    }

    @Test fun unexpectedErrorIsA400AndLogged() = testApplication {
        val e = FakeEnv(); setup(e)
        val r = client.post("/api/bug") { header("Cookie", SESSION); header("x-token", "cookie") }
        assertEquals(HttpStatusCode.BadRequest, r.status)
        assertEquals(1, e.bugs.size)
    }

    @Test fun pluginFacingRouteWritesOneLogLine() = testApplication {
        val e = FakeEnv(); setup(e)
        client.get("/api/user_shell") { header("Cookie", SESSION); header("x-token", "cookie") }
        assertEquals(1, e.logs.size)
        assertTrue(e.logs[0], e.logs[0].contains("|plugin/shell|"))
    }

    @Test fun loginGoesThroughAndHandsTheSlotBack() = testApplication {
        val e = FakeEnv(); setup(e)
        val r = client.post("/api/login") { setBody("{}") }
        assertEquals(HttpStatusCode.OK, r.status)
        repeat(LoginGuard.MAX_PARALLEL_ATTEMPTS) { assertTrue(e.login.tryBeginAttempt()) }   // none was left held
        assertFalse(e.login.tryBeginAttempt())
    }

    @Test fun loginIsRefusedWhenAllSlotsAreTaken() = testApplication {
        val e = FakeEnv(); setup(e)
        repeat(LoginGuard.MAX_PARALLEL_ATTEMPTS) { e.login.tryBeginAttempt() }
        val r = client.post("/api/login") { setBody("{}") }
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertEquals("2", r.headers["Retry-After"])
    }

    @Test fun lockedAddressGets429WithRetryAfter() = testApplication {
        val e = FakeEnv(); setup(e)
        repeat(LoginGuard.MAX_FAILS) { e.login.failed("192.168.0.2", false) }
        val r = client.post("/api/login") { setBody("{}") }
        assertEquals(HttpStatusCode.TooManyRequests, r.status)
        assertTrue(r.bodyAsText().contains("too many bad attempts"))
        assertTrue((r.headers["Retry-After"] ?: "0").toLong() > 0)
        repeat(LoginGuard.MAX_PARALLEL_ATTEMPTS) { assertTrue(e.login.tryBeginAttempt()) }   // the slot was handed back
    }

    @Test fun loopbackIsNeverLocked() = testApplication {
        val e = FakeEnv(); setup(e)
        repeat(50) { e.login.failed("127.0.0.1", true) }
        val r = client.post("/api/login") { header("X-Test-Ip", "127.0.0.1"); setBody("{}") }
        assertEquals(HttpStatusCode.OK, r.status)
    }

    @Test fun rootGateOverPlainHttp() = testApplication {
        val e = FakeEnv(); setup(e)
        suspend fun root(confirm: Boolean) = client.post("/api/root") {
            header("Cookie", SESSION); header("x-token", "cookie"); if (confirm) header("x-insecure-ok", "1")
        }
        var r = root(true)
        assertEquals(HttpStatusCode.Forbidden, r.status); assertTrue(r.bodyAsText().contains("insecure-off"))
        e.overHttp = true
        r = root(false)
        assertEquals(HttpStatusCode.Forbidden, r.status); assertTrue(r.bodyAsText().contains("\"insecure\""))
        r = root(true)
        assertEquals(HttpStatusCode.OK, r.status)
    }

    @Test fun rootGateAskForANewLoginWhenTheSessionIsOld() = testApplication {
        val e = FakeEnv(); e.tlsActive = true; e.ageMs = RootGate.MAX_SESSION_MS + 1; setup(e)
        val r = client.post("/api/root") { header("Cookie", SESSION); header("x-token", "cookie") }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        assertTrue(r.bodyAsText().contains("reauth"))
        e.ageMs = 1000L
        assertEquals(HttpStatusCode.OK, client.post("/api/root") { header("Cookie", SESSION); header("x-token", "cookie") }.status)
    }
}
