package com.matchi.tool

internal object PluginLog {
    fun kindOf(method: String, uri: String): String? = when {
        uri == "/api/user_shell" || uri == "/api/adb_shell" -> "plugin/shell"
        else -> null
    }

    fun level(status: Int, ms: Long): String = when {
        status >= 500 -> "ERROR"
        status >= 400 || ms >= SLOW_MS -> "WARNING"
        else -> "DEBUG"
    }

    fun reason(status: Int): String = when (status) {
        400 -> "bad request"
        401 -> "session expired"
        403 -> "refused (root gate or network)"
        404 -> "unknown route"
        413 -> "too large"
        429 -> "rate limited"
        else -> if (status >= 500) "server error" else ""
    }

    fun message(method: String, uri: String, status: Int, ms: Long): String {
        val path = uri.substringBefore('?').take(60)
        val why = reason(status)
        return "$method $path -> $status" + (if (why.isNotEmpty()) " ($why)" else "") + " in ${ms} ms"
    }

    fun sourceUrlLine(name: String): String = "\n//# sourceURL=matchi-plugin/" + safeName(name)

    fun safeName(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifEmpty { "plugin" }

    fun pluginFromSource(src: String): String? {
        val i = src.indexOf(PREFIX)
        if (i < 0) return null
        val rest = src.substring(i + PREFIX.length)
        val end = rest.indexOfFirst { it == ':' || it == ')' || it == ' ' || it == '\n' }
        return (if (end < 0) rest else rest.substring(0, end)).takeIf { it.isNotEmpty() }
    }

    private const val PREFIX = "matchi-plugin/"
    private const val SLOW_MS = 5000L
}
