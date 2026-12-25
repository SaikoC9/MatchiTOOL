package com.matchi.tool

object Doctor {
    const val BINARY = "matchi-doctor"

    const val TLS_TARGET = "example.com:443"

    private val SHA = Regex("^[0-9a-f]{64}$")
    private val SKIP = Regex("^[a-z]{2,10}(,[a-z]{2,10}){0,8}$")
    private val NAME = Regex("^[A-Za-z0-9_.-]{1,40}$")

    const val USER_SKIP = "root,at"

    private val ORDER = listOf("root", "selinux", "memory", "storage", "ca", "tls", "router", "at", "binaries",
        "platform", "cpu", "gpu", "thermal", "debugfs", "regulator", "modem")

    fun rank(id: String): Int = ORDER.indexOf(id).let { if (it < 0) ORDER.size else it }

    fun userRoot() = Check("root", "Root", "skip", "app user, no root", "")

    fun userModem(ok: Boolean, text: String): Check =
        if (ok) Check("at", "Modem AT, slot 0", "ok", "the modem answered OK (app route)", "")
        else Check("at", "Modem AT, slot 0", "fail", text.ifBlank { "no answer" }.take(120), "Check the modem service, or run with root.")

    data class Check(val id: String, val title: String, val status: String, val detail: String, val hint: String)

    fun command(dir: String, hashes: Map<String, String>, skip: String = ""): String? {
        if (!LiveEngine.pathIsSafe(dir)) return null
        if (skip.isNotEmpty() && !SKIP.matches(skip)) return null
        val sb = StringBuilder("exec '$dir/$BINARY' -files '$dir' -sendat '$dir/skat' -tls $TLS_TARGET")
        if (skip.isNotEmpty()) sb.append(" -skip $skip")
        for ((name, sha) in hashes.toSortedMap()) {
            if (!NAME.matches(name) || !SHA.matches(sha)) return null
            sb.append(" -hash $name=$sha")
        }
        return sb.append(" </dev/null").toString()
    }

    fun jsonIn(output: String): String? {
        val a = output.indexOf('{')
        val b = output.lastIndexOf('}')
        return if (a in 0 until b) output.substring(a, b + 1) else null
    }

    fun lines(checks: List<Check>): String = checks.joinToString("\n") { c ->
        "[${c.status}] ${c.title} - ${c.detail}" + if (c.hint.isNotBlank() && c.status != "ok") "  (${c.hint})" else ""
    }

    fun summaryLine(ok: Int, warn: Int, fail: Int, skip: Int): String = "summary: $ok ok, $warn warn, $fail fail, $skip skip"

    fun notRun(why: String): String = "matchi-doctor did not run: $why"
}
