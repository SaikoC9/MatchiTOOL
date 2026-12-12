package com.matchi.tool

import java.net.URI

internal const val GUARD_LOGIN_PATH = "/api/login"
internal const val GUARD_MAX_LOGIN_BODY = 4L * 1024
internal val GUARD_OPEN_PATHS = setOf("/api/terms")
internal const val GUARD_MAX_JSON_BODY = 16L * 1024 * 1024

internal val GUARD_UPLOAD_PATHS = setOf("/api/update/stage")

internal enum class BodyRefusal(val message: String) {
    TOO_LARGE("request body too large"),
    BAD_LENGTH("bad Content-Length"),
    CHUNKED("chunked request bodies are not supported - send a Content-Length (411)"),
}

internal fun bodyRefusal(contentLength: String?, transferEncoding: String?, max: Long): BodyRefusal? {
    if (transferEncoding != null) return BodyRefusal.CHUNKED
    val raw = contentLength?.trim() ?: return null
    val len = raw.toLongOrNull() ?: return BodyRefusal.BAD_LENGTH
    return if (len < 0) BodyRefusal.BAD_LENGTH else if (len > max) BodyRefusal.TOO_LARGE else null
}

internal fun bodyLimit(path: String): Long = if (path == GUARD_LOGIN_PATH || path in GUARD_OPEN_PATHS) GUARD_MAX_LOGIN_BODY else GUARD_MAX_JSON_BODY

internal fun pathSuspicious(path: String): Boolean {
    if (path.contains('%') || path.contains('\\') || path.contains("//")) return true
    return path.split('/').any { it == "." || it == ".." }
}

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

internal fun isLoopbackAddress(raw: String): Boolean {
    val x = raw.substringBefore('%').lowercase().removePrefix("::ffff:")
    return x == "::1" || x == "0:0:0:0:0:0:0:1" || x == "localhost" || x.startsWith("127.")
}

/** "wait 30 s" / "wait 3 minutes" text for a lockout answer. */
internal fun waitText(waitMs: Long): String {
    val secs = (waitMs + 999) / 1000
    return if (secs >= 120) "${(secs + 59) / 60} minutes" else "$secs s"
}
