package com.matchi.tool

/** Pure helper for the router login (no Android classes, unit-tested). */
internal object RouterLogin {
    /**
     * True when [body] looks like the answer of the ZTE goform API: a JSON object. The login sends the admin password only to something that
     * answers like that; a web page or an empty reply means the address is not the router (or not the router any more).
     */
    fun looksLikeGoformJson(body: String): Boolean {
        val t = body.trim()
        return t.length >= 2 && t.startsWith("{") && t.endsWith("}")
    }
}
