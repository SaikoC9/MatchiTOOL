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

/**
 * The state the route groups share (plugin folder, trace ledger, login lockout, audit log, bundled files). Since 1.5.0 it is not a server:
 * KtorHost listens, KtorGuard checks every call, and [dispatch] asks the WebRoutes*.kt groups.
 */
class WebServer(internal val ctx: Context) {
    internal val pluginDir = File(ctx.filesDir, "plugins").apply { mkdirs() }
    internal val nameRx = Regex("^[A-Za-z0-9._-]{1,80}\\.(js|html)$")
    // Folder for files a plugin wrote earlier; the plugin Delete and sweep steps still list and remove what the trace ledger names here.
    internal val uploadDir = File(ctx.filesDir, "uploads").apply { mkdirs() }
    // Ledger of what each plugin wrote (paths, uploads, side effects), filled from root commands the page attributes to a plugin.
    internal val traceStore = PluginTraceStore(File(ctx.filesDir, "plugin_trace"))

    /** Refuses a root or user command that is clearly destructive or opens a remote shell (see shellDanger). The command text is never logged. */
    internal fun commandBlocked(s: Req, command: String): Reply? {
        val fromPlugin = tracePluginName(s.headers["x-matchi-plugin"]) != null
        val why = shellDanger(command, fromPlugin) ?: return null
        LogCatcher.log("WARNING", "plugin/guard", "Blocked a command: $why" + (if (fromPlugin) " (sent by a plugin)" else ""))
        auditShell(s.remoteIpAddress ?: "?", "BLOCKED: $why", "shell-blocked")
        return json(St.FORBIDDEN, JSONObject().put("code", "blocked").put("error", "Blocked by MatchiTOOL security: this command $why. (This check only catches common mistakes; it is not a security boundary.)"))
    }

    /** Remember the paths and side effects of a command that the page says a plugin sent (header x-matchi-plugin). */
    internal fun traceCommand(s: Req, command: String) {
        val plugin = tracePluginName(s.headers["x-matchi-plugin"]) ?: return
        try {
            traceStore.recordCommand(plugin, command)
        } catch (e: Exception) { Quiet.note("WebServer.traceCommand", e) }
    }
    /** The command with the plugin tag in front, from the x-matchi-plugin header (best effort, see PluginSweep.kt). Use AFTER shellDanger/traceCommand. */
    internal fun tagged(s: Req, command: String): String = tagCommand(s.headers["x-matchi-plugin"], command)
    internal val uploadNameRx = Regex("^[A-Za-z0-9._-]{1,120}$")

    // Brute-force protection for /api/login (per-IP + global back-off, router-forward budget): see LoginGuard.
    internal val guard = LoginGuard()
    // Every root-capable call needs a login that is recent, not just a live 12 h session: see rootGate().
    internal val SHELL_MAX_SESSION_MS = RootGate.MAX_SESSION_MS

    /**
     * One rule for everything that runs as root or makes root run something (shell, AT writes, IMEI, USB mode, screen input,
     * APK install, plugin upload/erase): plain HTTP needs the page's confirmation, and the sign-in must be younger than 4 h.
     * Returns the 403 answer to send, or null when the call may go on. The codes ("insecure", "reauth") are the ones the page handles.
     */
    internal fun rootGate(s: Req): Reply? {
        val r = RootGate.decide(Tls.active, isLoopbackIp(s.remoteIpAddress), Prefs.rootOverHttp(ctx), s.headers["x-insecure-ok"], Sessions.ageMs(ctx, s.token), SHELL_MAX_SESSION_MS) ?: return null
        return json(St.FORBIDDEN, rootRefusalBody(r))
    }

    private val BUNDLED_TOOLS = listOf("jq", "sha256", "zreq", "iperf3", LiveEngine.BINARY, "matchi-doctor", GuardHost.BINARY)

    // Uninstall reaper (Phase 5): the plugin snapshot it reads at wipe time is rebuilt whenever a plugin ledger changes (and when a plugin is installed,
    // approved, switched or deleted: see WebRoutesPlugins). Nothing runs until the first change; the first write is 30 s after start, when root is ready.
    init {
        traceStore.onChange = { Reaper.scheduleSnapshot(ctx) }
        Reaper.bindSnapshotSource { pluginSnapshotBuild() }
        Reaper.scheduleSnapshot(ctx, force = true, delaySec = 30)
    }

    init { LiveEngineSetting.bind(ctx); seedPlugins(); ApkUpdater.cleanStale(ctx); if (Prefs.guardOn(ctx)) Thread({ guardAutostart() }, "guard-autostart").apply { isDaemon = true }.start() }

    /**
     * Prepare the plugin folder (custom plugins only) and the bundled sendat binary. The built-in tools
     * are embedded in the web page itself (web/index.html), not copied into the custom plugin directory.
     */
    private fun seedPlugins() {
        @Suppress("DEPRECATION")
        val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode } catch (_: Exception) { 0 }
        val refresh = Prefs.seededVersion(ctx) != ver
        // sendat (MatchiTOOL's own Go build, tools/sendat) talks to the modem for AT commands. It is a native binary, so it stays in the APK.
        val sendat = File(ctx.filesDir, "sendat")
        var copied = true
        if (refresh || !intact("sendat", sendat)) copied = installSendat(sendat)
        try { sendat.setExecutable(true, false) } catch (e: Exception) { Quiet.note("WebServer.seedPlugins", e) }
        // curl (arm64, built by build-binaries.yml) is for plugins that download files (for example ADGuard Home). Android has no curl.
        val curl = File(ctx.filesDir, "curl")
        if (refresh || !intact("curl", curl)) installBundledBinary("bin/curl", curl)
        try { curl.setExecutable(true, false) } catch (e: Exception) { Quiet.note("WebServer.seedPlugins", e) }
        // jq, sha256 and zreq (arm64, MatchiTOOL's own builds) are for plugins that run them from this app's files folder
        // (/data/data/<this app>/files/NAME). Same copy-then-rename as curl. matchi-sampler is the optional Live panel reader (see LiveEngine).
        for (tool in BUNDLED_TOOLS) {
            val dest = File(ctx.filesDir, tool)
            if (refresh || !intact(tool, dest)) installBundledBinary("bin/$tool", dest)
            try { dest.setExecutable(true, false) } catch (e: Exception) { Quiet.note("WebServer.seedPlugins", e) }
        }
        // Last word on every file: whatever is on disk now must be the build's file. A copy that failed and left an old or damaged
        // file behind is removed here, so it cannot be run as root. A failed copy is tried again at the next start.
        for (name in BinaryHashes.names()) {
            val f = File(ctx.filesDir, name)
            if (f.exists() && BinaryGuard.verdict(name, BinaryGuard.hashFile(f)) == BinaryGuard.Verdict.MISMATCH) {
                BinaryCheck.reject(ctx, name, "the file on disk does not match the hash from the build")
                copied = false
            } else if (f.exists()) BinaryGuard.clearRefusal(name)
        }
        BinaryCheck.checkPermissions(ctx)
        // Only remember the version when the copy worked, so a failed copy is tried again at the next start.
        if (refresh && copied) Prefs.setSeededVersion(ctx, ver)
    }

    /**
     * Copies a bundled file and forces it to disk before the rename. The F50 mounts /data with fsync_mode=nobarrier, so a copy that was
     * only in the page cache when the device rebooted came back as a file of the right size filled with zero bytes (found 15 Nov 2026: sendat
     * "ran", exit 0, printed nothing, and every AT command was silent). The sync closes that window.
     */
    private fun copyAsset(asset: String, tmp: File) {
        ctx.assets.open(asset).use { i -> java.io.FileOutputStream(tmp).use { o -> i.copyTo(o); o.flush(); o.fd.sync() } }
        // The copy must be the file the build was made with. If it is not (a bad write, or a hash list that was not regenerated),
        // it is never renamed into place.
        val name = asset.substringAfterLast('/')
        if (BinaryGuard.verdict(name, BinaryGuard.hashFile(tmp)) == BinaryGuard.Verdict.MISMATCH)
            throw java.io.IOException("the copy of $name does not match the hash from the build")
    }

    /** True when [dest] exists and is exactly the file the build was made with ([BinaryHashes]). A damaged or replaced copy is copied again at the next start. */
    private fun intact(name: String, dest: File): Boolean {
        if (!dest.exists()) return false
        return when (BinaryGuard.verdict(name, BinaryGuard.hashFile(dest))) {
            BinaryGuard.Verdict.OK -> true
            BinaryGuard.Verdict.MISMATCH -> { LogCatcher.log("WARNING", "WebServer", "$name does not match the hash from the build, copying it again"); false }
            else -> false
        }
    }

    /**
     * Copies the bundled sendat next to its final name and renames it into place. Writing straight over the file fails with
     * "Text file busy" while an old sendat is still running (an update right after an AT command), and that exception used
     * to escape the WebServer constructor and keep the whole console from starting. A rename replaces the directory entry
     * and works while the old binary runs. Never throws: on failure the old binary (if any) stays and false is returned.
     */
    private fun installSendat(dest: File): Boolean {
        val tmp = File(dest.parentFile, "sendat.new")
        return try {
            copyAsset("bin/sendat", tmp)
            tmp.setExecutable(true, false)
            if (!tmp.renameTo(dest)) throw java.io.IOException("could not move sendat into place")
            true
        } catch (e: Exception) {
            LogCatcher.log("WARNING", "WebServer", "sendat copy failed, keeping the existing binary: ${e.message}")
            try { tmp.delete() } catch (e: Exception) { Quiet.note("WebServer.installSendat", e) }
            false
        }
    }

    /** Same safe copy-then-rename as [installSendat], for any bundled executable. Never throws; false when the copy failed. */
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

    /** The session token of this request (from the HttpOnly cookie plus the page's x-token marker; the guard checked it, see SessionCookie.kt). */
    internal fun sessionToken(s: Req): String? = s.token

    /**
     * Every app on the device reaches the console as 127.0.0.1 / ::1, so they would all share one lockout bucket and one
     * app could lock the owner out (or the owner's typos could lock apps out). Loopback is therefore never hard-locked;
     * each bad password from it is answered after a short delay instead (see [login]).
     */
    internal fun isLoopbackIp(raw: String): Boolean {
        val x = raw.substringBefore('%').lowercase().removePrefix("::ffff:")
        return x == "::1" || x == "0:0:0:0:0:0:0:1" || x == "localhost" || x.startsWith("127.")
    }

    /**
     * One place for "type the password again" checks (console password, network rules, Root over HTTP, router address / password, plugin changes).
     * Same protection as /api/login: at most [LoginGuard.MAX_PARALLEL_ATTEMPTS] checks at the same moment (a burst of parallel guesses could all pass
     * the lock check before one was counted), the per-address and global lockout, and a bad password is counted. Returns null when the password is right,
     * a 429 answer when the caller must wait, and throws IllegalArgumentException([wrong]) for a wrong password.
     */
    internal fun passwordGate(s: Req, pw: String, wrong: String): Reply? {
        val ip = s.remoteIpAddress
        val loop = isLoopbackIp(ip)
        if (!loop && !guard.tryBeginAttempt())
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
                    // Same rule as /api/login: apps on the phone are never locked, but a wrong guess is answered late (bounded number of waiting threads),
                    // otherwise a plugin in a browser on the phone could guess the password at full speed through every route that uses this gate.
                    if (!guard.enterLoopbackDelay())
                        return json(St.TOO_MANY, JSONObject().put("error", "too many bad attempts, wait a few seconds")).also { it.addHeader("Retry-After", "5") }
                    try { Thread.sleep(guard.loopbackDelayMs()) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                    finally { guard.leaveLoopbackDelay() }
                }
                throw IllegalArgumentException(wrong)
            }
            guard.succeeded(ip, loop)
            return null
        } finally { if (!loop) guard.endAttempt() }
    }

    internal val snapshotBusy = java.util.concurrent.Semaphore(1)

    internal val MAX_LOGIN_BODY = 4 * 1024

    /** The JSON request body, at most [max] bytes (the guard already refused a bad or chunked Content-Length). Decoded as UTF-8 whatever the Content-Type says. */
    internal fun body(s: Req, max: Int = GUARD_MAX_JSON_BODY.toInt()): JSONObject {
        if (s.raw.size > max) throw IllegalArgumentException("request body too large")
        if (s.raw.isEmpty()) return JSONObject()
        val text = String(s.raw, Charsets.UTF_8).trim()
        return JSONObject(if (text.isEmpty()) "{}" else text)
    }

    // The page is read once and answered from memory; it is gzipped ONCE here (the stream is closed, so no Deflater leaks). ETag makes a reload a 304.
    internal val pageBytes: ByteArray by lazy { ctx.assets.open("web/index.html").use { it.readBytes() } }
    internal val pageGzip: ByteArray? by lazy {
        try {
            val out = java.io.ByteArrayOutputStream(pageBytes.size / 4 + 1024)
            java.util.zip.GZIPOutputStream(out).use { it.write(pageBytes) }   // close() ends the Deflater
            out.toByteArray().takeIf { it.size < pageBytes.size }
        } catch (_: Exception) { null }
    }
    internal val pageTag by lazy { "\"" + MessageDigest.getInstance("SHA-256").digest(pageBytes).take(8).joinToString("") { "%02x".format(it) } + "\"" }

    internal val auditLock = Any()

    /**
     * One line per console root command: time, client address and a short SHA-256 of the command (never the command
     * text, which can hold passwords). Kept in the app's private folder, so it needs no root call, takes no root slot and
     * is written even while root is denied. Trimmed to its newest ~32 KB once it passes 64 KB.
     */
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

    /**
     * For calls that tools make many times a second (screen taps, AT polling): at most one audit line per client and kind per
     * 60 s, so they cannot push the rarer, more important entries (shell, USB, IMEI, update) out of the size-capped log.
     */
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

    /** Asks the route groups in order. null = nobody owns the path (the caller answers 404). */
    internal fun dispatch(s: Req, uri: String): Reply =
        routeDevice(s, uri) ?: routeAuth(s, uri) ?: routeLogs(s, uri) ?: routeRoot(s, uri) ?: routeUpdate(s, uri)
            ?: routeRouter(s, uri) ?: routeWifiAuto(s, uri) ?: routeLimit(s, uri) ?: routePlugins(s, uri) ?: routeAgh(s, uri) ?: routeGate(s, uri) ?: routeReaper(s, uri)
            ?: json(St.NOT_FOUND, JSONObject().put("error", "not found"))
}

private val IPV4_HOST = Regex("^(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])){3}$")
private val IPV6_HOST = Regex("^[0-9A-Fa-f:.]{2,45}$")

private fun hostPortOk(s: String): Boolean = s.length in 2..6 && s[0] == ':' && s.substring(1).all { it in '0'..'9' }

/**
 * True only for a Host header that is an IPv4 literal, a bracketed IPv6 literal or "localhost", with an optional
 * port. Pure string checks: nothing is resolved, so a host name is never looked up.
 */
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
