package com.matchi.tool

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.StringReader
import org.xmlpull.v1.XmlPullParser
import android.util.Xml
import java.security.MessageDigest

class WebServer(internal val ctx: Context) {
    internal val pluginDir = File(ctx.filesDir, "plugins").apply { mkdirs(); AtomicWrite.cleanStale(this) }
    internal val nameRx = Regex("^[A-Za-z0-9._-]{1,80}\\.(js|html)$")
    internal val uploadDir = File(ctx.filesDir, "uploads").apply { mkdirs() }
    internal val traceStore = PluginTraceStore(File(ctx.filesDir, "plugin_trace"))

    internal fun commandBlocked(s: Req, command: String): Reply? {
        val fromPlugin = tracePluginName(s.headers["x-matchi-plugin"]) != null
        val why = shellDanger(command, fromPlugin) ?: return null
        LogCatcher.log("WARNING", "plugin/guard", "Blocked a command: $why" + (if (fromPlugin) " (sent by a plugin)" else ""))
        auditShell(s.remoteIpAddress ?: "?", "BLOCKED: $why", "shell-blocked")
        return json(St.FORBIDDEN, JSONObject().put("code", "blocked").put("error", "Blocked by MatchiTOOL security: this command $why. (This check only catches common mistakes; it is not a security boundary.)"))
    }

    internal fun traceCommand(s: Req, command: String) {
        val plugin = tracePluginName(s.headers["x-matchi-plugin"]) ?: return
        try {
            traceStore.recordCommand(plugin, command)
        } catch (e: Exception) { Quiet.note("WebServer.traceCommand", e) }
    }
    internal fun tagged(s: Req, command: String): String = tagCommand(s.headers["x-matchi-plugin"], command)
    internal val uploadNameRx = Regex("^[A-Za-z0-9._-]{1,120}$")

    internal val guard = LoginGuard()
    internal val SHELL_MAX_SESSION_MS = RootGate.MAX_SESSION_MS

    internal fun rootGate(s: Req): Reply? {
        val r = RootGate.decide(Tls.active, isLoopbackIp(s.remoteIpAddress), Prefs.rootOverHttp(ctx), s.headers["x-insecure-ok"], Sessions.ageMs(ctx, s.token), SHELL_MAX_SESSION_MS) ?: return null
        return json(St.FORBIDDEN, rootRefusalBody(r))
    }

    private val BUNDLED_TOOLS = listOf("jq", "sha256", "zreq", "iperf3", LiveEngine.BINARY, "matchi-doctor", GuardHost.BINARY)

    init {
        traceStore.onChange = { Reaper.scheduleSnapshot(ctx) }
        Reaper.bindSnapshotSource { pluginSnapshotBuild() }
        Reaper.scheduleSnapshot(ctx, force = true, delaySec = 30)
    }

    init { Prefs.termsInit(ctx); LiveEngineSetting.bind(ctx); seedPlugins(); ApkUpdater.cleanStale(ctx); if (Prefs.guardOn(ctx)) Thread({ guardAutostart() }, "guard-autostart").apply { isDaemon = true }.start() }

    private fun seedPlugins() {
        @Suppress("DEPRECATION")
        val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode } catch (e: Exception) { Quiet.note("WebServer.seedPlugins.version", e); 0 }
        val refresh = Prefs.seededVersion(ctx) != ver
        val skat = File(ctx.filesDir, "skat")
        var copied = true
        File(ctx.filesDir, "sendat").delete() // remove the legacy alias; IMEI now uses skat directly
        if (refresh || !intact("skat", skat)) copied = installSkat(skat) && copied
        try { skat.setExecutable(true, false) } catch (e: Exception) { Quiet.note("WebServer.seedPlugins", e) }
        val curl = File(ctx.filesDir, "curl")
        if (refresh || !intact("curl", curl)) installBundledBinary("bin/curl", curl)
        try { curl.setExecutable(true, false) } catch (e: Exception) { Quiet.note("WebServer.seedPlugins", e) }
        for (tool in BUNDLED_TOOLS) {
            val dest = File(ctx.filesDir, tool)
            if (refresh || !intact(tool, dest)) installBundledBinary("bin/$tool", dest)
            try { dest.setExecutable(true, false) } catch (e: Exception) { Quiet.note("WebServer.seedPlugins", e) }
        }
        for (name in BinaryHashes.names()) {
            val f = File(ctx.filesDir, name)
            if (f.exists() && BinaryGuard.verdict(name, BinaryGuard.hashFile(f)) == BinaryGuard.Verdict.MISMATCH) {
                BinaryCheck.reject(ctx, name, "the file on disk does not match the hash from the build")
                copied = false
            } else if (f.exists()) BinaryGuard.clearRefusal(name)
        }
        BinaryCheck.checkPermissions(ctx)
        if (refresh && copied) Prefs.setSeededVersion(ctx, ver)
    }

    private fun copyAsset(asset: String, tmp: File) {
        ctx.assets.open(asset).use { i -> java.io.FileOutputStream(tmp).use { o -> i.copyTo(o); o.flush(); o.fd.sync() } }
        val name = asset.substringAfterLast('/')
        if (BinaryGuard.verdict(name, BinaryGuard.hashFile(tmp)) == BinaryGuard.Verdict.MISMATCH)
            throw java.io.IOException("the copy of $name does not match the hash from the build")
    }

    private fun intact(name: String, dest: File): Boolean {
        if (!dest.exists()) return false
        return when (BinaryGuard.verdict(name, BinaryGuard.hashFile(dest))) {
            BinaryGuard.Verdict.OK -> true
            BinaryGuard.Verdict.MISMATCH -> { LogCatcher.log("WARNING", "WebServer", "$name does not match the hash from the build, copying it again"); false }
            else -> false
        }
    }

    private fun installSkat(dest: File): Boolean {
        val tmp = File(dest.parentFile, "skat.new")
        return try {
            copyAsset("bin/skat", tmp)
            tmp.setExecutable(true, false)
            if (!tmp.renameTo(dest)) throw java.io.IOException("could not move skat into place")
            true
        } catch (e: Exception) {
            LogCatcher.log("WARNING", "WebServer", "skat copy failed, keeping the existing binary: ${e.message}")
            try { tmp.delete() } catch (e: Exception) { Quiet.note("WebServer.installSkat", e) }
            false
        }
    }

    private fun installBundledBinary(asset: String, dest: File): Boolean {
        val tmp = File(dest.parentFile, dest.name + ".new")
        return try {
            copyAsset(asset, tmp)
            tmp.setExecutable(true, false)
            if (!tmp.renameTo(dest)) throw java.io.IOException("could not move ${dest.name} into place")
            true
        } catch (e: Exception) {
            LogCatcher.log("WARNING", "WebServer", "${dest.name} copy failed, keeping the existing binary: ${e.message}")
            try { tmp.delete() } catch (e2: Exception) { Quiet.note("WebServer.installBundledBinary", e2) }
            false
        }
    }

    internal fun sessionToken(s: Req): String? = s.token

    internal fun isLoopbackIp(raw: String): Boolean {
        val x = raw.substringBefore('%').lowercase().removePrefix("::ffff:")
        return x == "::1" || x == "0:0:0:0:0:0:0:1" || x == "localhost" || x.startsWith("127.")
    }

    internal fun passwordGate(s: Req, pw: String, wrong: String): Reply? {
        val ip = s.remoteIpAddress
        val loop = isLoopbackIp(ip)
        if (!guard.tryBeginAttempt(loop))
            return json(St.TOO_MANY, JSONObject().put("error", "too many attempts at once, wait a moment")).also { it.addHeader("Retry-After", "2") }
        try {
            val wait = guard.retryAfterMs(ip, loop)   // asked after the slot was taken
            if (wait > 0) {
                val secs = (wait + 999) / 1000
                return json(St.TOO_MANY, JSONObject().put("error", "too many bad attempts, wait ${if (secs >= 120) "${(secs + 59) / 60} minutes" else "$secs s"}"))
                    .also { it.addHeader("Retry-After", secs.toString()) }
            }
            if (!Prefs.checkAdminPassword(ctx, pw)) {
                guard.failed(ip, loop)
                if (loop) {
                    if (!guard.enterLoopbackDelay())
                        return json(St.TOO_MANY, JSONObject().put("error", "too many bad attempts, wait a few seconds")).also { it.addHeader("Retry-After", "5") }
                    try { Thread.sleep(guard.loopbackDelayMs()) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                    finally { guard.leaveLoopbackDelay() }
                }
                throw IllegalArgumentException(wrong)
            }
            guard.succeeded(ip, loop)
            return null
        } finally { guard.endAttempt(loop) }
    }

    internal val snapshotBusy = java.util.concurrent.Semaphore(1)

    internal val MAX_LOGIN_BODY = 4 * 1024

    internal fun body(s: Req, max: Int = GUARD_MAX_JSON_BODY.toInt()): JSONObject {
        if (s.raw.size > max) throw IllegalArgumentException("request body too large")
        if (s.raw.isEmpty()) return JSONObject()
        val text = String(s.raw, Charsets.UTF_8).trim()
        return JSONObject(if (text.isEmpty()) "{}" else text)
    }

    internal val pageBytes: ByteArray by lazy { ctx.assets.open("web/index.html").use { it.readBytes() } }
    internal val pageGzip: ByteArray? by lazy {
        try {
            val out = java.io.ByteArrayOutputStream(pageBytes.size / 4 + 1024)
            java.util.zip.GZIPOutputStream(out).use { it.write(pageBytes) }   // close() ends the Deflater
            out.toByteArray().takeIf { it.size < pageBytes.size }
        } catch (e: Exception) { Quiet.note("WebServer.gzip", e); null }
    }
    internal val pageTag by lazy { "\"" + MessageDigest.getInstance("SHA-256").digest(pageBytes).take(8).joinToString("") { "%02x".format(it) } + "\"" }

    internal val auditLock = Any()

    internal fun auditShell(ip: String, command: String, kind: String = "shell") {
        try {
            val h = MessageDigest.getInstance("SHA-256").digest(command.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            synchronized(auditLock) {
                val f = File(ctx.filesDir, "shell_audit.log")
                if (f.length() > 64 * 1024) {
                    val tail = String(f.readBytes().takeLast(32 * 1024).toByteArray(), Charsets.UTF_8)
                    f.writeText(tail.substringAfter('\n', tail))
                }
                f.appendText("$stamp $kind ip=$ip sha256=$h len=${command.length}\n")
            }
        } catch (e: Exception) { Quiet.note("WebServer.auditShell", e) }
    }

    private val busyAudit = HashMap<String, Long>()

    internal fun auditBusy(ip: String, kind: String) {
        val now = System.currentTimeMillis()
        val key = "$kind|$ip"
        val log = synchronized(busyAudit) {
            if (busyAudit.size > 200) busyAudit.clear()
            val last = busyAudit[key] ?: 0L
            if (now - last >= 60_000L) { busyAudit[key] = now; true } else false
        }
        if (log) auditShell(ip, "$kind (first call in 60 s)", kind)
    }

    internal fun dispatch(s: Req, uri: String): Reply =
        routeDevice(s, uri) ?: routeAuth(s, uri) ?: routeLogs(s, uri) ?: routeRoot(s, uri) ?: routeAdb(s, uri) ?: routeUpdate(s, uri)
            ?: routeRouter(s, uri) ?: routeWifiAuto(s, uri) ?: routeLimit(s, uri) ?: routeProbe(s, uri) ?: routePlugins(s, uri) ?: routeAgh(s, uri) ?: routeSamba(s, uri) ?: routeGate(s, uri) ?: routeReaper(s, uri)
            ?: json(St.NOT_FOUND, JSONObject().put("error", "not found"))
}

private val IPV4_HOST = Regex("^(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])){3}$")
private val IPV6_HOST = Regex("^[0-9A-Fa-f:.]{2,45}$")

private fun hostPortOk(s: String): Boolean = s.length in 2..6 && s[0] == ':' && s.substring(1).all { it in '0'..'9' }

internal fun hostHeaderAllowed(raw: String?): Boolean {
    val h = raw?.trim().orEmpty()
    if (h.isEmpty() || h.length > 64) return false
    if (h.startsWith("[")) {
        val end = h.indexOf(']')
        if (end < 0) return false
        val rest = h.substring(end + 1)
        if (rest.isNotEmpty() && !hostPortOk(rest)) return false
        val inner = h.substring(1, end)
        return inner.contains(':') && IPV6_HOST.matches(inner)
    }
    val colon = h.lastIndexOf(':')
    val name = if (colon >= 0) {
        if (!hostPortOk(h.substring(colon))) return false
        h.substring(0, colon)
    } else h
    return name.equals("localhost", ignoreCase = true) || IPV4_HOST.matches(name)
}
