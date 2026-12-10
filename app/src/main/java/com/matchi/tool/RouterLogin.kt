package com.matchi.tool

internal object RouterLogin {
    fun looksLikeGoformJson(body: String): Boolean {
        val t = body.trim()
        return t.length >= 2 && t.startsWith("{") && t.endsWith("}")
    }
}
