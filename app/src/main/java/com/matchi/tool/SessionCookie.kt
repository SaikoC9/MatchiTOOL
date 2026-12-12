package com.matchi.tool

internal const val SESSION_COOKIE = "matchi_sid"
internal const val SESSION_COOKIE_PATH = "/api"

private val COOKIE_VALUE_RX = Regex("^[A-Za-z0-9._~-]{1,128}$")
private const val MAX_COOKIE_HEADER = 8192

internal fun cookieValue(header: String?, name: String = SESSION_COOKIE): String? {
    if (header.isNullOrEmpty() || header.length > MAX_COOKIE_HEADER) return null
    for (part in header.split(';')) {
        val p = part.trim()
        val eq = p.indexOf('=')
        if (eq <= 0 || p.substring(0, eq) != name) continue
        val v = p.substring(eq + 1).trim()
        return if (COOKIE_VALUE_RX.matches(v)) v else null
    }
    return null
}

internal fun requestToken(cookieHeader: String?, markerHeader: String?): String? {
    if (markerHeader.isNullOrEmpty()) return null
    return cookieValue(cookieHeader)
}

internal fun sessionCookieHeader(token: String, secure: Boolean): String =
    "$SESSION_COOKIE=$token; Path=$SESSION_COOKIE_PATH; HttpOnly; SameSite=Strict" + if (secure) "; Secure" else ""

/** Set-Cookie value that removes the cookie (sign-out). */
internal fun clearSessionCookieHeader(secure: Boolean): String =
    "$SESSION_COOKIE=; Path=$SESSION_COOKIE_PATH; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; HttpOnly; SameSite=Strict" + if (secure) "; Secure" else ""
