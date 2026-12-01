package com.matchi.tool

import java.net.URI

/*
 * Pure rules of the Ktor guard (KtorGuard.kt). No Android, no Ktor, no org.json: unit tested in plain JVM.
 * Same rules WebServer.serve() applies today; WebServer.kt is removed at 1.5.0 step 7.
 */

internal const val GUARD_LOGIN_PATH = "/api/login"
internal const val GUARD_MAX_LOGIN_BODY = 4L * 1024
internal const val GUARD_MAX_JSON_BODY = 16L * 1024 * 1024

/** Multipart uploads: the route caps them itself (ApkUpdater.MAX_BYTES). Every other path gets the JSON cap. */
internal val GUARD_UPLOAD_PATHS = setOf("/api/update/stage")

internal enum class BodyRefusal(val message: String) {
    TOO_LARGE("request body too large"),
    BAD_LENGTH("bad Content-Length"),
    CHUNKED("chunked request bodies are not supported - send a Content-Length (411)"),
}

/** Checks a request body BEFORE anything reads it. Null = go on. Any Transfer-Encoding is refused, even beside a Content-Length. A missing Content-Length is an empty body. */
internal fun bodyRefusal(contentLength: String?, transferEncoding: String?, max: Long): BodyRefusal? {
    if (transferEncoding != null) return BodyRefusal.CHUNKED
    val raw = contentLength?.trim() ?: return null
    val len = raw.toLongOrNull() ?: return BodyRefusal.BAD_LENGTH
    return if (len < 0) BodyRefusal.BAD_LENGTH else if (len > max) BodyRefusal.TOO_LARGE else null
}

internal fun bodyLimit(path: String): Long = if (path == GUARD_LOGIN_PATH) GUARD_MAX_LOGIN_BODY else GUARD_MAX_JSON_BODY

/**
 * True for a path the guard never lets through to the routes: an empty or dot segment, "//", a percent escape or a backslash.
 * Routes see only plain /api/NAME paths, so no route can be reached by a spelling the guard did not check.
 */
internal fun pathSuspicious(path: String): Boolean {
    if (path.contains('%') || path.contains('\\') || path.contains("//")) return true
    return path.split('/').any { it == "." || it == ".." }
}

/** Same-origin test for the Origin header: scheme, host and port must match the Host header and the console's own scheme. */
internal fun originAllowed(origin: String, host: String?, tls: Boolean): Boolean {
    val scheme = if (tls) "https" else "http"
    val hostUri = try { URI("$scheme://${host ?: ""}") } catch (_: Exception) { null }
    val originUri = try { URI(origin) } catch (_: Exception) { null }
    if (hostUri == null || originUri == null) return false
    val def = if (tls) 443 else 80
    return originUri.scheme == scheme &&
        originUri.host?.equals(hostUri.host, ignoreCase = true) == true &&
        (if (originUri.port >= 0) originUri.port else def) == (if (hostUri.port >= 0) hostUri.port else def)
}

/** True for this device itself (apps on the phone). Same rule as WebServer.isLoopbackIp. */
internal fun isLoopbackAddress(raw: String): Boolean {
    val x = raw.substringBefore('%').lowercase().removePrefix("::ffff:")
    return x == "::1" || x == "0:0:0:0:0:0:0:1" || x == "localhost" || x.startsWith("127.")
}

/** "wait 30 s" / "wait 3 minutes" text for a lockout answer. */
internal fun waitText(waitMs: Long): String {
    val secs = (waitMs + 999) / 1000
    return if (secs >= 120) "${(secs + 59) / 60} minutes" else "$secs s"
}
