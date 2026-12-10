package com.matchi.tool

import android.util.Log
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal fun WebServer.countersJson(): JSONObject {
    val o = JSONObject()
    SourceStats.all().forEach { (name, c) ->
        o.put(name, JSONObject().put("seen", c.seen).put("passed", c.passed).put("collapsed", c.collapsed)
            .put("dropped", c.dropped).put("gaps", c.gaps))
    }
    return o.put("queueDropped", SourceStats.queueDropped.get()).put("swallowedErrors", Quiet.total())
}

internal fun WebServer.readTail(file: File, maxBytes: Long): Pair<String, Boolean> {
    java.io.RandomAccessFile(file, "r").use { raf ->
        val len = raf.length()
        val start = (len - maxBytes).coerceAtLeast(0L)
        raf.seek(start)
        val buf = ByteArray((len - start).toInt())
        var off = 0
        while (off < buf.size) {
            val n = raf.read(buf, off, buf.size - off)
            if (n < 0) break
            off += n
        }
        var text = String(buf, 0, off, Charsets.UTF_8)
        if (start > 0) text = text.substringAfter('\n', "")
        return text to (start > 0)
    }
}

internal fun WebServer.routeLogs(s: Req, uri: String): Reply? = when {
    uri == "/api/logs/status" && s.method == Method.GET -> json(St.OK, JSONObject()
        .put("running", LogCatcher.isRunning()).put("session", LogCatcher.currentSession() ?: JSONObject.NULL)
        .put("droppedWrites", LogCatcher.droppedWriteCount()).put("lastId", LogCatcher.lastId()).put("counters", countersJson()))
    uri == "/api/logs/start" && s.method == Method.POST -> {
        LogCatcher.start(ctx)
        json(St.OK, JSONObject().put("ok", LogCatcher.isRunning()).put("running", LogCatcher.isRunning()).put("session", LogCatcher.currentSession() ?: JSONObject.NULL))
    }
    uri == "/api/logs/clienterror" && s.method == Method.POST -> {
        val req = body(s, 8 * 1024)
        val plugin = PluginLog.pluginFromSource(req.optString("src"))
        LogCatcher.log("ERROR", if (plugin != null) "plugin/js" else "WebPage", (if (plugin != null) "[$plugin] " else "") + "JS error: " + req.optString("msg").take(500) +
            (req.optString("src").takeIf { it.isNotBlank() }?.let { " @ " + it.take(200) } ?: "") +
            (if (req.has("line")) ":" + req.optInt("line") else ""))
        json(St.OK, JSONObject().put("ok", true))
    }
    uri == "/api/logs/stop" && s.method == Method.POST -> {
        LogCatcher.stop()
        json(St.OK, JSONObject().put("ok", true).put("running", false))
    }
    uri == "/api/logs/entries" && s.method == Method.GET -> {
        val rows = JSONArray()
        val all = LogCatcher.snapshot()
        val lastId = all.lastOrNull()?.id ?: 0L
        val askedSince = s.parameters["since"]?.firstOrNull()?.toLongOrNull() ?: 0L
        val reset = askedSince > lastId
        val since = if (reset) 0L else askedSince
        all.filter { it.id > since }.forEach { e -> rows.put(entryJson(e)) }
        json(St.OK, JSONObject().put("entries", rows).put("lastId", lastId).put("reset", reset)
            .put("droppedWrites", LogCatcher.droppedWriteCount()).put("running", LogCatcher.isRunning()))
    }
    uri == "/api/logs/stream" && s.method == Method.GET -> {
        val since = s.parameters["since"]?.firstOrNull()?.toLongOrNull() ?: 0L
        val live = LogStream.acquire(since)
        if (live == null) json(St.TOO_MANY, JSONObject().put("error", "too many live log streams are open"))
        else Reply(St.OK, "text/event-stream; charset=utf-8", stream = live).also {
            it.addHeader("X-Accel-Buffering", "no")
        }
    }
    uri == "/api/logs/search" && s.method == Method.GET -> {
        fun p(n: String) = s.parameters[n]?.firstOrNull() ?: ""
        val found = LogSearch.run(ctx, p("q"), p("regex") == "1", p("level"), p("from"), p("until"), (p("limit").toIntOrNull() ?: 300).coerceIn(1, 1000))
        json(if (found.busy) St.TOO_MANY else St.OK, found.toJson())
    }
    uri == "/api/logs/export" && s.method == Method.GET -> {
        val kind = s.parameters["kind"]?.firstOrNull()
        val bundle = kind == "bundle"
        val report = kind == "report" || bundle
        val redact = s.parameters["redact"]?.firstOrNull() != "0"
        val gate = if (report) rootGate(s) else null
        if (bundle && gate != null) gate
        else {
            val zip = LogExport.build(ctx, report, report && gate == null, bundle, redact)
            if (zip == null) json(St.INTERNAL_ERROR, JSONObject().put("error", "Could not build the archive (another export is running, or storage is full)"))
            else Reply(St.OK, "application/zip", stream = LogExport.DeleteOnClose(zip)).also {
                it.addHeader("Content-Disposition", "attachment; filename=\"${zip.name}\"")
            }
        }
    }
    uri == "/api/logs/device" && s.method == Method.GET -> {
        val st = DeviceLogs.settings(ctx)
        json(St.OK, JSONObject().put("logcat", st.logcat).put("dmesg", st.dmesg).put("level", st.level).put("keepAll", st.keepAll).put("active", DeviceLogs.isActive()))
    }
    uri == "/api/logs/device" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        auditShell(s.remoteIpAddress ?: "?", req.toString(), "logs-device")
        DeviceLogs.configure(ctx, req.optBoolean("logcat"), req.optBoolean("dmesg"), req.optString("level", "W"), if (req.has("keepAll")) req.optBoolean("keepAll") else null)
        val st = DeviceLogs.settings(ctx)
        json(St.OK, JSONObject().put("ok", true).put("logcat", st.logcat).put("dmesg", st.dmesg).put("level", st.level).put("keepAll", st.keepAll).put("active", DeviceLogs.isActive()))
    }
    uri == "/api/logs/boot/status" && s.method == Method.GET -> rootGate(s) ?: json(St.OK, BootLogd.status(ctx))
    uri == "/api/logs/boot/files" && s.method == Method.GET -> rootGate(s) ?: json(St.OK, BootLogd.files(ctx))
    uri == "/api/logs/boot/counters" && s.method == Method.GET -> rootGate(s) ?: json(St.OK, BootLogd.counters(ctx))
    uri == "/api/logs/boot/read" && s.method == Method.GET -> rootGate(s) ?: run {
        fun p(n: String) = s.parameters[n]?.firstOrNull() ?: ""
        val res = BootLogd.page(ctx, p("file"), p("start").toIntOrNull() ?: 1, p("limit").toIntOrNull() ?: 300, p("from").ifBlank { null })
        json(if (res.optBoolean("ok")) St.OK else St.BAD_REQUEST, res)
    }
    uri == "/api/logs/boot/install" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        auditShell(s.remoteIpAddress ?: "?", req.toString(), "logs-boot-install")
        val cur = BootLogd.config(ctx)
        val cfg = BootLogdModel.Config(req.optInt("fileKb", cur.fileKb), req.optInt("files", cur.files), req.optInt("minFreeMb", cur.minFreeMb), req.optInt("retainDays", cur.retainDays))
        val res = BootLogd.install(ctx, cfg)
        json(if (res.optBoolean("ok")) St.OK else St.INTERNAL_ERROR, res)
    }
    uri == "/api/logs/boot/uninstall" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        auditShell(s.remoteIpAddress ?: "?", req.toString(), "logs-boot-remove")
        val res = BootLogd.uninstall(ctx, req.optBoolean("purge", false))
        json(if (res.optBoolean("ok")) St.OK else St.INTERNAL_ERROR, res)
    }
    uri == "/api/logs/delete" && s.method == Method.POST -> {
        val ok = LogCatcher.deleteSession(ctx, body(s).optString("name", ""))
        json(if (ok) St.OK else St.BAD_REQUEST, JSONObject().put("ok", ok)
            .put("error", if (ok) JSONObject.NULL else "Session not found, or it is still logging"))
    }
    uri == "/api/logs/sessions" && s.method == Method.GET -> {
        val rows = JSONArray()
        LogCatcher.sessions(ctx).forEach { f -> rows.put(JSONObject().put("name", f.name).put("size", f.length()).put("modified", f.lastModified())) }
        json(St.OK, JSONObject().put("sessions", rows).put("bootEnabled", BootLogd.enabled(ctx)))
    }
    uri == "/api/logs/basket" && s.method == Method.GET -> {
        val rows = ArrayList<LogBasket.Row>()
        val activeName = LogCatcher.currentSession()?.let { "$it.log" }
        LogCatcher.sessions(ctx).forEach { f -> rows.add(LogBasket.Row(LogBasket.SESSION, f.name, f.length(), f.lastModified(), "", f.name == activeName)) }
        File(ctx.filesDir, "logs/exports").listFiles()?.filter { it.isFile && it.extension == "txt" }
            ?.forEach { f -> rows.add(LogBasket.Row(LogBasket.EXPORT, f.name, f.length(), f.lastModified())) }
        File(ctx.filesDir, "shell_audit.log").takeIf { it.isFile }
            ?.let { f -> rows.add(LogBasket.Row(LogBasket.AUDIT, f.name, f.length(), f.lastModified())) }
        val installed = BootLogd.enabled(ctx)
        val rootOk = installed && rootGate(s) == null
        if (rootOk) {
            try {
                val files = BootLogd.files(ctx).optJSONArray("files") ?: JSONArray()
                for (i in 0 until files.length()) {
                    val o = files.getJSONObject(i)
                    rows.add(LogBasket.Row(LogBasket.BOOT, o.optString("name"), o.optLong("size"), 0L, o.optString("modified"), false, true))
                }
            } catch (e: Exception) { Quiet.note("WebServer.logsBasket", e) }
        }
        val out = JSONArray()
        LogBasket.arrange(rows).forEach { r ->
            out.put(JSONObject().put("id", r.id).put("type", r.type).put("name", r.name).put("size", r.size)
                .put("modified", r.modified).put("modifiedText", r.modifiedText).put("active", r.active).put("rootOnly", r.rootOnly)
                .put("canView", r.canView).put("canCopy", r.canCopy).put("canDelete", r.canDelete))
        }
        json(St.OK, JSONObject().put("rows", out).put("running", LogCatcher.isRunning())
            .put("bootNote", LogBasket.bootNote(installed, rootOk)))
    }
    uri == "/api/logs/snapshot" && s.method == Method.POST -> {
        if (!snapshotBusy.tryAcquire()) json(St.TOO_MANY, JSONObject().put("error", "A snapshot is already being made")) else try {
        val label = body(s).optString("label", "").takeIf { it in LogSnapshot.LABELS } ?: ""
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val all = LogCatcher.sessions(ctx)
        val base = all.firstOrNull()?.nameWithoutExtension?.substringBefore("_part")
        val parts = if (base == null) emptyList() else all.filter { it.nameWithoutExtension.substringBefore("_part") == base }.sortedBy { it.lastModified() }
        val use = ArrayList<File>(); var budget = 64L * 1024 * 1024
        for (f in parts.asReversed()) { if (budget - f.length() < 0 && use.isNotEmpty()) break; budget -= f.length(); use.add(0, f) }
        val counter = LogSnapshot.Counter(); val tail = java.util.ArrayDeque<String>()
        val fromFiles = try {
            for (f in use) f.useLines(Charsets.UTF_8) { seq -> for (l in seq) { counter.add(l); tail.addLast(l); if (tail.size > LogSnapshot.TAIL_LINES) tail.removeFirst() } }
            use.isNotEmpty()
        } catch (_: Exception) { false }
        val (counts, examined, tailLines, source) = if (fromFiles)
            Quad(counter.counts(), counter.examined, tail.toList(), "newest session, all kept parts (${use.size} file(s))" + (if (LogCatcher.isRunning()) ", still logging" else ""))
        else {
            val buf = if (LogCatcher.isRunning()) LogCatcher.snapshot().map { it.line() } else emptyList()
            Quad(LogSnapshot.count(buf), buf.size, buf, if (buf.isEmpty()) "no session available" else "running session (recent buffer only: no session file yet)")
        }
        @Suppress("DEPRECATION")
        val version = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        val red = Redactor()
        val text = red.text(LogSnapshot.render(version, stamp, label, source, counts, examined, tailLines)) + "\nPrivate data hidden by the snapshot: " + red.summary() + "\n"
        val dir = File(ctx.filesDir, "logs/exports").apply { mkdirs() }
        val file = File(dir, LogSnapshot.fileName(label, stamp))
        file.writeText(text)
        json(St.OK, JSONObject().put("ok", true).put("id", LogBasket.EXPORT + ":" + file.name).put("name", file.name).put("lines", examined).put("source", source))
        } finally { snapshotBusy.release() }
    }
    // Log basket (step 2): the last lines of one session, export or audit file. Boot files keep their own root route.
    uri == "/api/logs/basket/read" && s.method == Method.GET -> {
        val parsed = LogBasket.parseId(s.parameters["id"]?.firstOrNull() ?: "") ?: throw IllegalArgumentException("bad log id")
        val full = s.parameters["full"]?.firstOrNull() == "1"
        val tail = if (full) LogBasket.TAIL_MAX else LogBasket.clampTail(s.parameters["tail"]?.firstOrNull()?.toIntOrNull() ?: LogBasket.TAIL_DEFAULT)
        val file: File? = when (parsed.first) {
            LogBasket.SESSION -> LogCatcher.sessions(ctx).firstOrNull { it.name == parsed.second }
            LogBasket.EXPORT -> File(ctx.filesDir, "logs/exports/" + parsed.second).takeIf { it.isFile && it.extension == "txt" }
            LogBasket.AUDIT -> File(ctx.filesDir, "shell_audit.log").takeIf { it.isFile && parsed.second == "shell_audit.log" }
            else -> throw IllegalArgumentException("boot files are read with /api/logs/boot/read")
        }
        if (file == null) json(St.NOT_FOUND, JSONObject().put("error", "Log not found"))
        else {
            val (text, cut) = readTail(file, 2L * 1024 * 1024)
            val lines = LogBasket.tailLines(text, tail)
            json(St.OK, JSONObject().put("id", s.parameters["id"]?.firstOrNull()).put("size", file.length())
                .put("lines", JSONArray(lines)).put("shown", lines.size)
                .put("truncated", cut || lines.size >= tail))
        }
    }
    uri == "/api/logs/basket/delete" && s.method == Method.POST -> {
        val ids = body(s).optJSONArray("ids") ?: JSONArray()
        if (ids.length() > 100) throw IllegalArgumentException("at most 100 rows at once")
        val results = JSONArray()
        for (i in 0 until ids.length()) {
            val id = ids.optString(i, "")
            val p = LogBasket.parseId(id)
            var reason = ""
            val ok = if (p == null) false else when (p.first) {
                LogBasket.SESSION -> LogCatcher.deleteSession(ctx, p.second)
                LogBasket.EXPORT -> File(ctx.filesDir, "logs/exports/" + p.second).let { it.isFile && it.extension == "txt" && it.delete() }
                LogBasket.AUDIT -> if (p.second != "shell_audit.log") false
                    else if (rootGate(s) != null) { reason = "root sign-in needed"; false }
                    else synchronized(auditLock) { File(ctx.filesDir, "shell_audit.log").let { it.isFile && it.delete() } }
                        .also { done -> if (done) auditShell(s.remoteIpAddress ?: "?", "audit log cleared from the log basket", "audit-cleared") }
                LogBasket.BOOT -> if (!LogBasket.bootDeletable(p.second)) { reason = "only rotated capture files can be deleted"; false }
                    else if (rootGate(s) != null) { reason = "root sign-in needed"; false }
                    else BootLogd.deleteFile(ctx, p.second).also { auditShell(s.remoteIpAddress ?: "?", "boot file " + p.second, "logs-boot-delete") }
                else -> false
            }
            results.put(JSONObject().put("id", id).put("ok", ok).put("reason", reason))
        }
        json(St.OK, JSONObject().put("results", results))
    }
    uri.startsWith("/api/logs/session/") && s.method == Method.GET -> {
        val name = uri.removePrefix("/api/logs/session/")
        val file = LogCatcher.sessions(ctx).firstOrNull { it.name == name }
        if (file == null) json(St.NOT_FOUND, JSONObject().put("error", "Session not found"))
        else json(St.OK, JSONObject().put("name", file.name).put("lines", JSONArray(LogCatcher.readSession(file))))
    }
    else -> null
}
