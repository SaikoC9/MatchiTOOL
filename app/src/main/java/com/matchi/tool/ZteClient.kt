package com.matchi.tool

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

object ZteClient {
    private const val GET_PATH = "/goform/goform_get_cmd_process"
    private const val SET_PATH = "/goform/goform_set_cmd_process"
    private const val IDLE_RELOGIN_MS = 120_000L
    private const val SLOW_CALL_MS = 1_500L
    private const val LOGIN_COOLDOWN_MS = 60_000L
    private const val SMS_UNCONFIRMED = "The router did not confirm the SMS. Check the Sent box before resending."

    private val lock = Any()
    private var cookie = ""
    private var lastLoginFail = 0L
    private var lastUse = 0L
    private var found = ""
    private var foundFor = ""
    private val CANDIDATE_PORTS = listOf(80, 8080, 9090, 9999)   // F50 stock firmware has nothing on 80

    fun reset() { synchronized(lock) { cookie = ""; lastLoginFail = 0L; lastUse = 0L; found = ""; foundFor = "" }; epoch.incrementAndGet(); fresh.clear() }

    private class Resp(val code: Int, val body: String)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun form(p: Map<String, String>) = p.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }

    private fun sha256Upper(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }

    private fun probe(hostPort: String): Boolean = try {
        val c = URL("http://$hostPort$GET_PATH?isTest=false&cmd=LD").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 1200; c.readTimeout = 2500; c.instanceFollowRedirects = false
            c.setRequestProperty("Referer", "http://$hostPort/index.html")
            val body = (if (c.responseCode >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
            body.trimStart().startsWith("{")
        } finally { c.disconnect() }
    } catch (_: Exception) { false }

    fun answers(host: String): Boolean {
        if (!RouterHost.isValid(host) || host.contains(':')) return false
        return CANDIDATE_PORTS.any { p -> probe(if (p == 80) host else "$host:$p") }
    }

    private fun resolveHost(ctx: Context): String {
        val saved = Prefs.zteHost(ctx)
        if (saved.contains(':')) return saved
        if (found.isNotEmpty() && foundFor == saved) return found
        for (p in CANDIDATE_PORTS) {
            val hp = if (p == 80) saved else "$saved:$p"
            if (probe(hp)) { found = hp; foundFor = saved; return hp }
        }
        return saved
    }

    private fun http(ctx: Context, method: String, path: String, params: Map<String, String>): Resp {
        val host = resolveHost(ctx)
        val q = form(params)
        val url = URL(if (method == "GET") "http://$host$path?$q" else "http://$host$path")
        val c = url.openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 2500
            c.readTimeout = 15000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Referer", "http://$host/index.html")
            c.setRequestProperty("Origin", "http://$host")
            c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")
            c.setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01")
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            if (cookie.isNotEmpty()) c.setRequestProperty("Cookie", cookie)
            if (method == "POST") {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            }
            c.connect()
            val code: Int
            val text: String
            try {
                if (method == "POST") c.outputStream.use { it.write(q.toByteArray(Charsets.UTF_8)) }
                code = c.responseCode
                val stream = if (code >= 400) c.errorStream else c.inputStream
                text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            } catch (e: java.io.IOException) {
                if (params["goformId"] != "SEND_SMS") throw e
                throw IllegalStateException(SMS_UNCONFIRMED)
            }
            val fresh = c.headerFields.entries
                .filter { it.key != null && it.key.equals("Set-Cookie", ignoreCase = true) }
                .flatMap { it.value }
                .map { it.substringBefore(';').trim() }
                .filter { it.contains('=') }
            if (fresh.isNotEmpty()) {
                val jar = LinkedHashMap<String, String>()
                cookie.split(';').map { it.trim() }.filter { it.contains('=') }.forEach { jar[it.substringBefore('=')] = it }
                fresh.forEach { jar[it.substringBefore('=')] = it }
                cookie = jar.values.joinToString("; ")
            }
            return Resp(code, text)
        } finally {
            c.disconnect()
        }
    }

    private fun login(ctx: Context): String? = loginWith(ctx, Prefs.ztePass(ctx), true)

    private fun loginWith(ctx: Context, pw: String, track: Boolean): String? {
        if (pw.isEmpty()) return "Router admin password not known yet: sign in to the web console with it once"
        if (track && System.currentTimeMillis() - lastLoginFail < LOGIN_COOLDOWN_MS)
            return "Router login failed recently, waiting before trying again"
        cookie = ""
        val ldResp = http(ctx, "GET", GET_PATH, mapOf("isTest" to "false", "cmd" to "LD"))
        if (ldResp.code >= 500) throw java.io.IOException("router error HTTP ${ldResp.code} on the login challenge")   // busy / restarting: not "old firmware"
        if (ldResp.code != 200 || !RouterLogin.looksLikeGoformJson(ldResp.body))
            throw java.io.IOException("the gateway address did not answer like a ZTE router (HTTP ${ldResp.code}); the password was not sent")
        val ld = try { JSONObject(ldResp.body).optString("LD") } catch (_: Exception) { "" }
        val secret = if (ld.isNotEmpty()) sha256Upper(sha256Upper(pw) + ld)
                     else Base64.encodeToString(pw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val r = http(ctx, "POST", SET_PATH, mapOf("isTest" to "false", "goformId" to "LOGIN", "password" to secret))
        val result = try { JSONObject(r.body).optString("result") } catch (_: Exception) { "" }
        if (result == "0") return null
        if (track) lastLoginFail = System.currentTimeMillis()
        cookie = ""
        return "Router login failed (result=$result). Check the admin password and gateway address."
    }

    fun verify(ctx: Context, pw: String): Boolean? {
        if (pw.isEmpty() || pw.length > 200) return false
        return synchronized(lock) {
            val keep = cookie
            val r: Boolean? = try {
                if (loginWith(ctx, pw, false) == null) { lastUse = System.currentTimeMillis(); lastLoginFail = 0L; true }
                else { cookie = keep; false }
            } catch (_: java.io.IOException) { cookie = keep; null }
            r
        }
    }

    @Volatile private var autoTried = false
    private var rejectedGuesses = 0
    @Volatile var lastInfo = ""

    @Synchronized
    fun autoDetect(ctx: Context): Boolean {
        if (Prefs.ztePass(ctx).isNotEmpty() || autoTried) return true
        val script = "for k in admin_Password Admin_Password admin_password; do for b in nv /system/bin/nv /system/xbin/nv /vendor/bin/nv; do " +
            "command -v ${'$'}b >/dev/null 2>&1 || continue; v=${'$'}(${'$'}b get ${'$'}k 2>/dev/null); [ -n \"${'$'}v\" ] && echo \"${'$'}v\"; done; done"
        if (RootShell.inMatchiUserMode()) return true
        val res = try { RootShell.run(ctx, script, 15_000) } catch (e: Exception) { Quiet.note("ZteClient.passwordSearch", e); return false }
        if (RootShell.matchiUserMode(res)) { LogCatcher.log("INFO", "ZteClient", "Router password search: skipped (app user)"); return true }
        val out = res.content
        if (out.isBlank()) return false
        val cands = LinkedHashSet<String>()
        for (raw in out.lines()) {
            val line = raw.trim().removeSurrounding("\"")
            if (line.isEmpty() || line.length > 64) continue
            cands.add(line)
            if (line.contains('=')) cands.add(line.substringAfter('='))
            try {
                val dec = String(Base64.decode(line, Base64.DEFAULT), Charsets.UTF_8)
                if (dec.isNotEmpty() && dec.all { it.code in 32..126 }) cands.add(dec)
            } catch (e: Exception) { Quiet.note("ZteClient.autoDetect", e) }
        }
        for (c in cands) {
            if (rejectedGuesses >= 3) break
            when (verify(ctx, c)) {
                true -> { val saved = Prefs.setZtePass(ctx, c); autoTried = true; return saved }
                null -> return false
                else -> rejectedGuesses++
            }
        }
        autoTried = true
        return true
    }

    private fun md5Hex(s: String) =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun adToken(ctx: Context, legacyMd5: Boolean = false): String? = try {
        val v = JSONObject(http(ctx, "GET", GET_PATH, mapOf("isTest" to "false", "cmd" to "wa_inner_version,cr_version", "multi_data" to "1")).body)
        val rd = JSONObject(http(ctx, "GET", GET_PATH, mapOf("isTest" to "false", "cmd" to "RD")).body).optString("RD")
        val ver = v.optString("wa_inner_version") + v.optString("cr_version")
        if (rd.isEmpty() || ver.isEmpty()) null
        else if (legacyMd5) md5Hex(md5Hex(ver) + rd)
        else sha256Upper(sha256Upper(ver) + rd)
    } catch (e: java.io.IOException) { throw e } catch (_: Exception) { null }

    private fun send(ctx: Context, op: String, params: Map<String, String>, legacyMd5: Boolean = false): Resp =
        if (op == "get") http(ctx, "GET", GET_PATH, params + ("isTest" to "false"))
        else {
            val p = LinkedHashMap<String, String>()
            p["isTest"] = "false"
            p.putAll(params.filterKeys { it != "isTest" })
            val ad = adToken(ctx, legacyMd5) ?: adToken(ctx, legacyMd5)
            ad?.let { p["AD"] = it }
            if (ad == null) LogCatcher.log("WARNING", "ZteClient", "No AD token from the router: this change is sent without it and may be ignored (goformId=" + (params["goformId"] ?: "?").take(40) + ")")
            val r = http(ctx, "POST", SET_PATH, p)
            lastInfo = "AD " + (if (ad != null) (if (legacyMd5) "ok/md5" else "ok/sha256") else "missing") + ", session " + (if (cookie.isNotEmpty()) "yes" else "no") +
                ", HTTP " + r.code + ", reply " + (if (r.body.isBlank()) "empty" else r.body.trim().take(60))
            r
        }

    private fun looksUnauthorized(r: Resp) =
        r.code == 401 || r.code == 403 || r.body.isBlank() || r.body.contains("\"result\":\"failure\"")

    fun fetchPage(ctx: Context, path: String): String = synchronized(lock) {
        if (!Regex("^/[A-Za-z0-9._/-]{1,200}$").matches(path) || path.contains("..")) throw IllegalArgumentException("bad path")
        try {
            val host = resolveHost(ctx)
            val c = URL("http://$host$path").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 2500; c.readTimeout = 10000; c.instanceFollowRedirects = false
                val code = c.responseCode
                if (code >= 400) throw IllegalStateException("Router returned HTTP $code for $path")
                c.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                    val sb = StringBuilder(); val buf = CharArray(8192)
                    while (true) { val n = r.read(buf); if (n < 0) break; sb.append(buf, 0, n); if (sb.length > 4_000_000) break }
                    sb.toString()
                }
            } finally { c.disconnect() }
        } catch (e: java.io.IOException) { throw IllegalStateException("Router web page unreachable: ${e.message ?: e.javaClass.simpleName}") }
    }

    private fun sessionAlive(ctx: Context): Boolean = try {
        val o = JSONObject(http(ctx, "GET", GET_PATH, mapOf("isTest" to "false", "cmd" to "loginfo")).body)
        !o.has("loginfo") || o.optString("loginfo") == "ok"
    } catch (e: java.io.IOException) { throw e } catch (e: Exception) { Quiet.note("ZteClient.sessionAlive", e); true }

    private const val READ_TTL_MS = 2_000L
    private const val JOIN_WAIT_MS = 30_000L
    private const val MAX_FRESH = 64
    private class Flight { val done = java.util.concurrent.CountDownLatch(1); @Volatile var body: String? = null; @Volatile var err: Throwable? = null }
    private class Fresh(val at: Long, val body: String)
    private val epoch = java.util.concurrent.atomic.AtomicLong(0L)
    private val fresh = java.util.concurrent.ConcurrentHashMap<String, Fresh>()
    private val flights = java.util.concurrent.ConcurrentHashMap<String, Flight>()
    private fun readKey(params: Map<String, String>) = epoch.get().toString() + "|" + params.toSortedMap().entries.joinToString("&") { it.key + "=" + it.value }

    fun call(ctx: Context, op: String, params: Map<String, String>, retry: Int = 0): String {
        if (op != "get" || retry != 0) {
            if (op == "set") { epoch.incrementAndGet(); fresh.clear() }
            try { return callOnce(ctx, op, params, retry) } finally { if (op == "set") { epoch.incrementAndGet(); fresh.clear() } }
        }
        val key = readKey(params)
        fresh[key]?.let { if (System.currentTimeMillis() - it.at < READ_TTL_MS) return it.body }
        val mine = Flight()
        val other = flights.putIfAbsent(key, mine)
        if (other != null) {
            if (other.done.await(JOIN_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                other.err?.let { throw it }
                other.body?.let { return it }
            }
            return callOnce(ctx, op, params, retry)
        }
        try {
            val body = callOnce(ctx, op, params, retry)
            mine.body = body
            val now = System.currentTimeMillis()
            if (fresh.size >= MAX_FRESH) fresh.entries.removeIf { now - it.value.at >= READ_TTL_MS }
            if (fresh.size >= MAX_FRESH) fresh.clear()
            fresh[key] = Fresh(now, body)
            return body
        } catch (e: Throwable) {
            mine.err = e
            throw e
        } finally {
            flights.remove(key)
            mine.done.countDown()
        }
    }

    private fun callOnce(ctx: Context, op: String, params: Map<String, String>, retry: Int = 0): String {
        val t0 = System.currentTimeMillis()
        var waited = 0L
        try {
            return synchronized(lock) {
                waited = System.currentTimeMillis() - t0
                try {
                    callLocked(ctx, op, params, retry)
                } catch (e: java.io.IOException) {
                    found = ""   // re-detect the port next time
                    val saved = Prefs.zteHost(ctx)
                    val where = if (saved.contains(':')) saved else "$saved (ports ${CANDIDATE_PORTS.joinToString("/")})"
                    throw IllegalStateException("Router web API unreachable at $where (${e.message ?: e.javaClass.simpleName})")
                }
            }
        } finally {
            val total = System.currentTimeMillis() - t0
            if (total >= SLOW_CALL_MS) LogCatcher.log("WARNING", "ZteClient", "Slow router $op: $total ms (queued $waited ms)" + (if (op == "get") " cmd=" + (params["cmd"] ?: "-").take(60) else ""))
        }
    }

    private fun callLocked(ctx: Context, op: String, params: Map<String, String>, retry: Int = 0): String {
        if (retry >= 1) { cookie = ""; lastLoginFail = 0L }
        val hasPass = Prefs.ztePass(ctx).isNotEmpty()
        if (hasPass && cookie.isNotEmpty() && System.currentTimeMillis() - lastUse > IDLE_RELOGIN_MS) cookie = ""
        if (cookie.isEmpty() && hasPass) login(ctx)?.let { throw IllegalStateException(it) }
        if (op == "set" && hasPass && cookie.isNotEmpty() && !sessionAlive(ctx)) { cookie = ""; lastLoginFail = 0L; login(ctx)?.let { throw IllegalStateException(it) } }
        val legacyMd5 = retry >= 2
        var r = send(ctx, op, params, legacyMd5)
        if ((op == "get" && looksUnauthorized(r)) || r.code == 401 || r.code == 403) {
            login(ctx)?.let { throw IllegalStateException(it) }
            r = send(ctx, op, params, legacyMd5)
        }
        if (r.code >= 400) throw IllegalStateException("Router returned HTTP ${r.code}")
        lastUse = System.currentTimeMillis()
        return r.body
    }
}
