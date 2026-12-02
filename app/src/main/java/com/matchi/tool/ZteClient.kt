package com.matchi.tool

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Minimal client for the ZTE router web API (/goform/goform_get_cmd_process and goform_set_cmd_process),
 * the API the router's own web page uses for SMS, settings and signal data. The app runs on the router itself, so it simply
 * talks to the gateway address over HTTP. Logs in with the admin password when the router asks for it.
 */
object ZteClient {
    private const val GET_PATH = "/goform/goform_get_cmd_process"
    private const val SET_PATH = "/goform/goform_set_cmd_process"
    private const val IDLE_RELOGIN_MS = 120_000L   // sign in again after this much idle time instead of reusing a dead cookie
    private const val SLOW_CALL_MS = 1_500L   // router calls slower than this are written to the log
    private const val LOGIN_COOLDOWN_MS = 60_000L   // ZTE firmware can lock the login after a few bad attempts

    private val lock = Any()
    private var cookie = ""
    private var lastLoginFail = 0L
    private var lastUse = 0L          // last successful router call: the router drops idle sessions
    private var found = ""            // host:port that answered the router API last time
    private var foundFor = ""         // the saved gateway value that `found` belongs to
    private val CANDIDATE_PORTS = listOf(80, 8080, 9090, 9999)   // F50 stock firmware has nothing on 80

    /** Forget the cached router session so a newly saved password is used immediately. */
    fun reset() { synchronized(lock) { cookie = ""; lastLoginFail = 0L; lastUse = 0L; found = ""; foundFor = "" }; epoch.incrementAndGet(); fresh.clear() }

    private class Resp(val code: Int, val body: String)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun form(p: Map<String, String>) = p.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }

    private fun sha256Upper(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }

    /** True if host:port answers the ZTE goform API with JSON (not just any web server). */
    private fun probe(hostPort: String): Boolean = try {
        val c = URL("http://$hostPort$GET_PATH?isTest=false&cmd=LD").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 1200; c.readTimeout = 2500; c.instanceFollowRedirects = false
            c.setRequestProperty("Referer", "http://$hostPort/index.html")
            val body = (if (c.responseCode >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
            body.trimStart().startsWith("{")
        } finally { c.disconnect() }
    } catch (_: Exception) { false }

    /** True when [host] (a local IPv4 address without a port) answers the router API on one of the usual ports. Stateless: changes nothing saved. */
    fun answers(host: String): Boolean {
        if (!RouterHost.isValid(host) || host.contains(':')) return false
        return CANDIDATE_PORTS.any { p -> probe(if (p == 80) host else "$host:$p") }
    }

    /** Saved gateway: "host" (port auto-detected from 80, 8080, 9090, 9999) or "host:port" (used as given). */
    private fun resolveHost(ctx: Context): String {
        val saved = Prefs.zteHost(ctx)
        if (saved.contains(':')) return saved
        if (found.isNotEmpty() && foundFor == saved) return found
        for (p in CANDIDATE_PORTS) {
            val hp = if (p == 80) saved else "$saved:$p"
            if (probe(hp)) { found = hp; foundFor = saved; return hp }
        }
        return saved   // nothing answered: keep port 80 so the error is the usual "unreachable"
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
            // The router rejects requests that do not look like they come from its own web UI.
            c.setRequestProperty("Referer", "http://$host/index.html")
            c.setRequestProperty("Origin", "http://$host")
            c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            // The firmware's own web page sends these; some ZTE builds ignore requests that do not look like a browser.
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")
            c.setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01")
            c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            if (cookie.isNotEmpty()) c.setRequestProperty("Cookie", cookie)
            if (method == "POST") {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                c.outputStream.use { it.write(q.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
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

    /** Returns null on success, otherwise a human readable error. */
    private fun login(ctx: Context): String? = loginWith(ctx, Prefs.ztePass(ctx), true)

    /** [track] = remember a failure so the saved password is not retried for a minute (not for a typed guess). */
    private fun loginWith(ctx: Context, pw: String, track: Boolean): String? {
        if (pw.isEmpty()) return "Router admin password not known yet: sign in to the web console with it once"
        if (track && System.currentTimeMillis() - lastLoginFail < LOGIN_COOLDOWN_MS)
            return "Router login failed recently, waiting before trying again"
        cookie = ""
        // A network error here (timeout, reset, refused) must NOT be mistaken for "old firmware without LD": it propagates as an
        // IOException (callers report "router unreachable"), so the password is never posted in the weak base64 form on a
        // transient failure, and a failed attempt is not counted as a wrong password. Only a router that ANSWERS without an
        // LD value is treated as older firmware.
        val ldResp = http(ctx, "GET", GET_PATH, mapOf("isTest" to "false", "cmd" to "LD"))
        if (ldResp.code >= 500) throw java.io.IOException("router error HTTP ${ldResp.code} on the login challenge")   // busy / restarting: not "old firmware"
        // Whatever answered must look like the goform API (a JSON object). Another web server (a replaced router, a different network with the
        // same gateway address) answers with HTML or nothing: the password is then not sent at all, not even in the weak base64 form.
        // Thrown as IOException like any unreachable router: verify() reports "unreachable" (null), not "password rejected", and the
        // guess counter of autoDetect is not used up.
        if (ldResp.code != 200 || !RouterLogin.looksLikeGoformJson(ldResp.body))
            throw java.io.IOException("the gateway address did not answer like a ZTE router (HTTP ${ldResp.code}); the password was not sent")
        val ld = try { JSONObject(ldResp.body).optString("LD") } catch (_: Exception) { "" }
        // Newer firmware: SHA256(SHA256(password) + LD). Older firmware: base64(password).
        val secret = if (ld.isNotEmpty()) sha256Upper(sha256Upper(pw) + ld)
                     else Base64.encodeToString(pw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val r = http(ctx, "POST", SET_PATH, mapOf("isTest" to "false", "goformId" to "LOGIN", "password" to secret))
        val result = try { JSONObject(r.body).optString("result") } catch (_: Exception) { "" }
        if (result == "0") return null
        if (track) lastLoginFail = System.currentTimeMillis()
        cookie = ""
        return "Router login failed (result=$result). Check the admin password and gateway address."
    }

    /**
     * Checks a password against the router itself, so the web console accepts the router's own admin password
     * whatever is stored. true = accepted, false = rejected, null = the router API could not be reached.
     */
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

    @Volatile private var autoTried = false   // true once the search ended with a definite answer (found, or nothing worked)
    private var rejectedGuesses = 0           // guesses the router actually REFUSED; capped so its own login lock is never triggered
    /** Short facts about the last "set" call (AD token, session, HTTP code, start of the reply) for error messages. */
    @Volatile var lastInfo = ""

    /**
     * Learns the router admin password without the user typing it: reads the router's own setting as root and keeps
     * a value only if the router accepts it (wrong guesses are never saved). At most 3 guesses the router refuses.
     * Does nothing when a password is already saved. Signing in to the web console with the password also saves it.
     *
     * Returns true when there is nothing more to do (password saved or already known, or the search ended with a definite
     * answer) and false when it could not finish yet (root not ready, or the router web API unreachable, which is normal
     * right after boot); the caller should call it again later. An unreachable router or an empty root answer is not a
     * guess and is not counted.
     */
    @Synchronized
    fun autoDetect(ctx: Context): Boolean {
        if (Prefs.ztePass(ctx).isNotEmpty() || autoTried) return true
        val script = "for k in admin_Password Admin_Password admin_password; do for b in nv /system/bin/nv /system/xbin/nv /vendor/bin/nv; do " +
            "command -v ${'$'}b >/dev/null 2>&1 || continue; v=${'$'}(${'$'}b get ${'$'}k 2>/dev/null); [ -n \"${'$'}v\" ] && echo \"${'$'}v\"; done; done"
        val out = try { RootShell.run(ctx, script, 15_000).content } catch (_: Exception) { return false }
        if (out.isBlank()) return false   // root not granted/ready yet, or no such setting: try again later (bounded by the caller)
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
                true -> { val saved = Prefs.setZtePass(ctx, c); autoTried = true; return saved }   // false: key store could not encrypt it, nothing was saved
                null -> return false   // router API unreachable: not a guess, retry later
                else -> rejectedGuesses++
            }
        }
        autoTried = true
        return true
    }

    private fun md5Hex(s: String) =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /**
     * Newer ZTE firmware (F50 included) answers every "set" that lacks a valid AD token with an empty body or
     * {"result":"failure"} and does nothing: SMS delete / send, settings. The router's own page builds it as
     *   AD = SHA256( SHA256(wa_inner_version + cr_version) + RD )   (upper-case hex both times),
     * where RD is a fresh value for every request. Older firmware used MD5 instead: [legacyMd5] = md5(md5(wa_inner_version +
     * cr_version) + RD), lower case. The SHA-256 form is tried first; the MD5 form is the last retry (see [callLocked]).
     */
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
            p["isTest"] = "false"          // same field order as the router's own page: isTest, goformId, ..., AD
            p.putAll(params.filterKeys { it != "isTest" })
            val ad = adToken(ctx, legacyMd5) ?: adToken(ctx, legacyMd5)   // one more try: the router's answer to RD or the version read can be empty for a moment
            ad?.let { p["AD"] = it }
            if (ad == null) LogCatcher.log("WARNING", "ZteClient", "No AD token from the router: this change is sent without it and may be ignored (goformId=" + (params["goformId"] ?: "?").take(40) + ")")
            val r = http(ctx, "POST", SET_PATH, p)
            lastInfo = "AD " + (if (ad != null) (if (legacyMd5) "ok/md5" else "ok/sha256") else "missing") + ", session " + (if (cookie.isNotEmpty()) "yes" else "no") +
                ", HTTP " + r.code + ", reply " + (if (r.body.isBlank()) "empty" else r.body.trim().take(60))
            r
        }

    private fun looksUnauthorized(r: Resp) =
        r.code == 401 || r.code == 403 || r.body.isBlank() || r.body.contains("\"result\":\"failure\"")

    /** Plain GET of one static file of the router's own web page (e.g. /index.html or a script it loads). Read-only. */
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

    /** false only when the router answers the "loginfo" read with a value other than "ok" (our session is gone); true when signed in or unknown. */
    private fun sessionAlive(ctx: Context): Boolean = try {
        val o = JSONObject(http(ctx, "GET", GET_PATH, mapOf("isTest" to "false", "cmd" to "loginfo")).body)
        !o.has("loginfo") || o.optString("loginfo") == "ok"
    } catch (e: java.io.IOException) { throw e } catch (_: Exception) { true }

    // Router reads. The router's web server answers one request at a time and is slow, and every router call shares [lock], so seven pages
    // that all ask for the same thing used to queue seven identical reads one behind the other (one read took 20 s). Now an identical read
    // that is already on its way is waited for instead of repeated, and its answer is reused for READ_TTL_MS. A "set" starts a new [epoch]:
    // nothing read before it is reused or joined afterwards, so a read-back after a change always asks the router.
    private const val READ_TTL_MS = 2_000L
    private const val JOIN_WAIT_MS = 30_000L
    private const val MAX_FRESH = 64
    private class Flight { val done = java.util.concurrent.CountDownLatch(1); @Volatile var body: String? = null; @Volatile var err: Throwable? = null }
    private class Fresh(val at: Long, val body: String)
    private val epoch = java.util.concurrent.atomic.AtomicLong(0L)   // atomic: two "set" calls at once must not lose a step
    private val fresh = java.util.concurrent.ConcurrentHashMap<String, Fresh>()
    private val flights = java.util.concurrent.ConcurrentHashMap<String, Flight>()
    private fun readKey(params: Map<String, String>) = epoch.get().toString() + "|" + params.toSortedMap().entries.joinToString("&") { it.key + "=" + it.value }

    /** op is "get" or "set". Returns the router's raw response body. */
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
            return callOnce(ctx, op, params, retry)   // the first read did not finish in time: ask on our own
        }
        try {
            val body = callOnce(ctx, op, params, retry)
            mine.body = body
            val now = System.currentTimeMillis()
            if (fresh.size >= MAX_FRESH) fresh.entries.removeIf { now - it.value.at >= READ_TTL_MS }   // entries older than the TTL are never used again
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
                waited = System.currentTimeMillis() - t0   // time spent queued behind another router call (all router calls share this lock)
                try {
                    callLocked(ctx, op, params, retry)
                } catch (e: java.io.IOException) {
                    // Connection refused / timed out / no route: the router web API cannot be reached at all, so the
                    // password is irrelevant. Callers (the SMS tool) recognise the "unreachable" wording and fall back to
                    // the modem's AT commands instead of showing a raw socket error.
                    found = ""   // re-detect the port next time
                    val saved = Prefs.zteHost(ctx)
                    val where = if (saved.contains(':')) saved else "$saved (ports ${CANDIDATE_PORTS.joinToString("/")})"
                    throw IllegalStateException("Router web API unreachable at $where (${e.message ?: e.javaClass.simpleName})")
                }
            }
        } finally {
            // A slow router read shows up in the Logs tab with how much of it was queueing and how much the router itself took. Only the read key is named, never values.
            val total = System.currentTimeMillis() - t0
            if (total >= SLOW_CALL_MS) LogCatcher.log("WARNING", "ZteClient", "Slow router $op: $total ms (queued $waited ms)" + (if (op == "get") " cmd=" + (params["cmd"] ?: "-").take(60) else ""))
        }
    }

    /**
     * [retry] is used by the SMS tool for an idempotent "set" (delete) that the router answered with an empty body:
     * 1 = throw the cached session away and sign in again first, 2 = the same plus the older MD5 AD token form.
     */
    private fun callLocked(ctx: Context, op: String, params: Map<String, String>, retry: Int = 0): String {
        if (retry >= 1) { cookie = ""; lastLoginFail = 0L }
        // The router expires idle sessions but still answers HTTP 200 {"result":"failure"} to a "set" made with the dead
        // cookie (delete / send SMS then silently do nothing). A "set" must not be repeated blindly, so renew the
        // session up front when it has been idle for a while.
        val hasPass = Prefs.ztePass(ctx).isNotEmpty()
        if (hasPass && cookie.isNotEmpty() && System.currentTimeMillis() - lastUse > IDLE_RELOGIN_MS) cookie = ""
        if (cookie.isEmpty() && hasPass) login(ctx)?.let { throw IllegalStateException(it) }
        // The router can end our session at any time (its own web page signed in elsewhere, its session timer, a router-side restart of the web
        // server) while reads still work, so lastUse stays fresh. A "set" made with a dead session is answered with an empty body and does nothing, which
        // is why mobile data off and renaming a device stopped working until the router was rebooted. Ask the router whether the session is still
        // signed in before every "set" and sign in again when it says it is not. Only an explicit answer other than "ok" counts: a firmware that does
        // not know the key (no "loginfo" in the reply) is left alone.
        if (op == "set" && hasPass && cookie.isNotEmpty() && !sessionAlive(ctx)) { cookie = ""; lastLoginFail = 0L; login(ctx)?.let { throw IllegalStateException(it) } }
        val legacyMd5 = retry >= 2
        var r = send(ctx, op, params, legacyMd5)
        // Retry once after logging in. Only for reads (or an explicit 401/403): a failed "set" must never be repeated blindly.
        if ((op == "get" && looksUnauthorized(r)) || r.code == 401 || r.code == 403) {
            login(ctx)?.let { throw IllegalStateException(it) }
            r = send(ctx, op, params, legacyMd5)
        }
        if (r.code >= 400) throw IllegalStateException("Router returned HTTP ${r.code}")
        lastUse = System.currentTimeMillis()
        return r.body
    }
}
