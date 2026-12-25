package com.matchi.tool

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal fun WebServer.pluginOtherPaths(name: String): Map<String, List<String>> {
    val others = HashMap<String, List<String>>()
    pluginDir.listFiles { x -> x.isFile && x.name != name && (x.name.endsWith(".js") || x.name.endsWith(".html")) }?.forEach { o ->
        val oc = try { o.readText() } catch (_: Exception) { "" }
        val od = pluginUninstallDeclarations(oc)
        others[o.name] = (pluginDataDeclarations(oc) + traceStore.read(o.name).paths + commandPaths(od.commands, od.check)).distinct()
    }
    return others
}

internal fun WebServer.pluginUndo(name: String): UndoPlan {
    val led = traceStore.read(name)
    val others = HashMap<String, UndoUse>()
    pluginDir.listFiles { x -> x.isFile && x.name != name && (x.name.endsWith(".js") || x.name.endsWith(".html")) }?.forEach { o ->
        val oc = try { o.readText() } catch (_: Exception) { "" }
        val od = pluginUninstallDeclarations(oc)
        val ol = traceStore.read(o.name)
        others[o.name] = UndoUse(ol.chains, (ol.bootFiles + od.bootFiles).distinct(), (od.commands + listOfNotNull(od.check)).joinToString("\n"))
    }
    return undoPlan(led.chains, led.bootFiles, others)
}

internal fun UndoPlan.toJson(): JSONObject {
    val arr = JSONArray()
    for (i in items) arr.put(JSONObject().put("kind", i.kind).put("label", i.label))
    return JSONObject().put("items", arr).put("notUndone", JSONArray(notUndone)).put("hash", hash)
}

internal fun WebServer.pluginSweepInputs(name: String): Pair<List<String>, Map<String, List<String>>> {
    val ledger = traceStore.read(name).paths.distinct()
    val others = pluginOtherPaths(name)
    return ledger to others
}

internal fun WebServer.pluginSweep(name: String): SweepView {
    val (ledger, others) = pluginSweepInputs(name)
    val granted = RootShell.status(ctx).granted
    val script = sweepProbeScript(sweepPidfilePaths(ledger))
    if (granted) return buildSweepView(name, true, RootShell.run(ctx, script, SWEEP_PROBE_TIMEOUT_MS), ledger, others)
    return buildSweepView(name, true, UserShell.run(ctx.filesDir, script, SWEEP_PROBE_TIMEOUT_MS), ledger, others, user = true)
}

internal fun SweepView.toJson(): JSONObject {
    val cands = JSONArray()
    for (c in result.candidates) cands.put(JSONObject().put("pid", c.pid).put("start", c.start).put("how", c.how).put("args", c.args))
    return JSONObject().put("rootOk", checked).put("candidates", cands).put("notStopped", JSONArray(result.notStopped))
        .put("notes", JSONArray(result.notes)).put("found", result.found).put("overCap", result.overCap)
        .put("complete", result.complete).put("sweepHash", hash).put("asUser", user)
}

internal fun WebServer.pluginSnapshotBuild(): SnapBuild {
    val records = Prefs.pluginRecords(ctx)
    val modes = Prefs.pluginModes(ctx)
    val files = pluginDir.listFiles { x -> x.isFile && (x.name.endsWith(".js") || x.name.endsWith(".html")) }?.sortedBy { it.name }.orEmpty()
    val plugins = ArrayList<SnapPlugin>()
    for (f in files) {
        val name = f.name
        val bytes = try { f.readBytes() } catch (_: Exception) { continue }
        val code = String(bytes, Charsets.UTF_8)
        val led = traceStore.read(name)
        val decl = pluginUninstallDeclarations(code)
        val integrity = integrityState(records[name]?.sha, sha256Hex(bytes))
        val sandboxed = pluginKind(name) == "js" && modes[name] == "sandbox"
        val grant = sandboxGrant(records[name]?.caps, integrity)
        val plan = stopPlan(name, code, integrity, sandboxed, grant, emptyList(), { shellDanger(it, true) }, { it })
        plugins.add(SnapPlugin(name, led.paths, pluginDataDeclarations(code), led.chains, led.bootFiles + decl.bootFiles, led.rules,
            if (plan.blocked == null) plan.commands else emptyList()))
    }
    return buildPluginSnapshot(plugins)
}

internal fun WebServer.pluginDataPlan(name: String): Pair<List<String>, List<Pair<String, String>>> {
    val f = File(pluginDir, name)
    val code = if (f.isFile) try { f.readText() } catch (_: Exception) { "" } else ""
    val ok = ArrayList<String>()
    val bad = ArrayList<Pair<String, String>>()
    val mine = pluginBaseNames(name).toSet()
    val twin = pluginDir.listFiles { x -> x.isFile && x.name != name && (x.name.endsWith(".js") || x.name.endsWith(".html")) }
        ?.firstOrNull { x -> pluginBaseNames(x.name).any { it in mine } }?.name
    if (twin == null) ok.add(pluginDataDir(name)) else bad.add(pluginDataDir(name) to "also used by $twin, so it is kept")
    val others = pluginOtherPaths(name)
    fun shareNote(d: String): String? = pluginsUsingPath(d, others).takeIf { it.isNotEmpty() }?.let { "also used by " + it.joinToString(", ") + ", so it is kept" }
    fun addDefault(d: String) {
        if (twin != null || d.startsWith("/sdcard/") || checkPluginDataPath(d, name) != null || d in ok) return
        val shared = shareNote(d)
        if (shared == null) ok.add(d) else bad.add(d to shared)
    }
    implicitPluginPaths(name).forEach(::addDefault)
    for (d in pluginDataDeclarations(code)) {
        val why = checkPluginDataPath(d, name) ?: shareNote(d)
        if (why == null) { if (d !in ok) ok.add(d) } else bad.add(d to why)
    }
    for (d in traceStore.read(name).paths) if (checkPluginDataPath(d, name) == null && d !in ok) {
        val dir = pluginDataDir(name)
        val shared = if (twin != null && (d == dir || d.startsWith("$dir/"))) "also used by $twin, so it is kept" else shareNote(d)
        if (shared == null) ok.add(d) else if (bad.none { it.first == d }) bad.add(d to shared)
    }
    implicitPluginFiles(name).forEach(::addDefault)
    val pruned = ok.filter { p -> ok.none { q -> q != p && p.startsWith("$q/") } }.take(100)
    return pruned to bad
}

internal fun WebServer.pluginStopPlan(name: String): StopPlan {
    val f = File(pluginDir, name)
    val bytes = if (f.isFile) try { f.readBytes() } catch (_: Exception) { null } else null
    if (bytes == null) return stopPlan(name, "", "ok", false, emptyList(), emptyList(), { null }, { it })
    val records = Prefs.pluginRecords(ctx)
    val integrity = integrityState(records[name]?.sha, sha256Hex(bytes))
    val sandboxed = pluginKind(name) == "js" && Prefs.pluginModes(ctx)[name] == "sandbox"
    val grant = sandboxGrant(records[name]?.caps, integrity)
    val others = pluginDir.listFiles { x -> x.isFile && x.name != name && (x.name.endsWith(".js") || x.name.endsWith(".html")) }
        ?.mapNotNull { x -> try { x.name to x.readText() } catch (_: Exception) { null } }.orEmpty()
    return stopPlan(name, String(bytes, Charsets.UTF_8), integrity, sandboxed, grant, others, { shellDanger(it, true) }, { it })
}

internal fun StopPlan.toJson(): JSONObject {
    val refusedArr = JSONArray()
    for ((c, why) in refused) refusedArr.put(JSONObject().put("command", c).put("reason", why))
    return JSONObject().put("commands", JSONArray(commands)).put("check", check ?: JSONObject.NULL).put("bootFiles", JSONArray(bootFiles))
        .put("refused", refusedArr).put("blocked", blocked ?: JSONObject.NULL).put("shared", JSONArray(shared)).put("planHash", planHash)
}

internal fun StopReport.toJson(): JSONObject {
    val cmds = JSONArray()
    for (o in outcomes) cmds.put(JSONObject().put("command", o.command).put("status", o.status).put("output", o.output))
    return JSONObject().put("success", success).put("log", log).put("leftovers", JSONArray(leftovers)).put("notChecked", JSONArray(notChecked)).put("commands", cmds)
}

internal fun WebServer.eraseScript(paths: List<String>, pluginName: String) = paths.joinToString("\n") { p ->
    val links = symlinkAncestors(p).joinToString(" || ") { "[ -L '$it' ]" }.ifEmpty { "false" }
    val parents = prunableParents(p, pluginName).joinToString(" ") { "'$it'" }
    val prune = if (parents.isEmpty()) "" else " rmdir -- $parents 2>/dev/null;"
    "if [ -e '$p' ] || [ -L '$p' ]; then if $links; then echo \"SKIPPED $p\"; " +
    "elif rm -rf -- '$p'; then echo \"REMOVED $p\";$prune else echo \"FAILED $p\"; fi; fi"
} + "\ntrue"

private val uploadSlot = java.util.concurrent.Semaphore(1)

internal suspend fun <T> WebServer.withUploadSlot(len: Long, block: suspend () -> T): T {
    if (!uploadSlot.tryAcquire()) throw IllegalArgumentException("Another upload is in progress; try again when it has finished")
    try {
        val free = try { android.os.StatFs(ctx.cacheDir.absolutePath).availableBytes } catch (_: Exception) { Long.MAX_VALUE }
        if (!uploadSpaceOk(free, len)) throw IllegalArgumentException("Not enough free space on the device for this upload")
        return block()
    } finally { uploadSlot.release() }
}

internal fun WebServer.pluginPasswordCheck(s: Req, req: JSONObject, what: String, always: Boolean = false): Reply? {
    if (!always && Prefs.pluginPwOff(ctx)) return null
    val pw = req.optString("password").take(200)
    if (pw.isEmpty()) return json(St.FORBIDDEN, JSONObject().put("code", "plugin-password").put("error", "Enter your sign-in password to $what"))
    return passwordGate(s, pw, "Password is wrong")
}

internal fun WebServer.routePlugins(s: Req, uri: String): Reply? = when {
    uri == "/api/plugins" && s.method == Method.GET -> {
        val off = Prefs.disabled(ctx)
        val arr = JSONArray()
        val all = pluginDir.listFiles { f -> f.isFile && (f.name.endsWith(".js") || f.name.endsWith(".html")) }
            ?.associateBy { it.name }.orEmpty()
        val titles = Prefs.pluginTitles(ctx)
        val netExtra = Prefs.netHosts(ctx)
        val records = Prefs.pluginRecords(ctx)
        val modes = Prefs.pluginModes(ctx)
        for (n in orderPlugins(all.keys, Prefs.pluginOrder(ctx))) {
            val f = all.getValue(n)
            val bytes = try { f.readBytes() } catch (_: java.io.IOException) { continue }
            val src = String(bytes, Charsets.UTF_8)
            val sc = scanPlugin(src, netExtra)
            val sha = sha256Hex(bytes)
            val integrity = integrityState(records[n]?.sha, sha)   // ok | changed | untracked
            val needs = if (pluginKind(n) == "js") sandboxNeeds(src) { shellDanger(it, true) } else null
            val sandboxed = needs != null && modes[n] == "sandbox"
            val o = JSONObject().put("name", n).put("code", src).put("enabled", n !in off)
                .put("kind", pluginKind(n)).put("title", titles[n] ?: pluginBaseName(n))
                .put("risk", sc.risk).put("sha256", sha)
                .put("integrity", integrity)
                .put("caps", JSONArray(if (needs != null && sandboxed) needs.caps + uninstallCaps(src) else pluginCaps(src, sc.hosts)))
                .put("mode", if (sandboxed) "sandbox" else "trusted")
            if (needs != null) o.put("declared", JSONArray(needs.caps)).put("sbxProblems", JSONArray(needs.problems))
            if (sandboxed) o.put("grant", JSONArray(sandboxGrant(records[n]?.caps, integrity)))
            arr.put(o)
        }
        json(St.OK, arr)
    }
    uri == "/api/plugins/pwskip" && s.method == Method.GET ->
        json(St.OK, JSONObject().put("off", Prefs.pluginPwOff(ctx)))
    uri == "/api/plugins/pwskip" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        passwordGate(s, req.optString("password").take(200), "Password is wrong")?.let { return@run it }
        Prefs.setPluginPwOff(ctx, req.optBoolean("off", false))
        auditShell(s.remoteIpAddress ?: "?", "plugin-password " + (if (Prefs.pluginPwOff(ctx)) "off" else "on"), "plugin-pw")
        json(St.OK, JSONObject().put("ok", true).put("off", Prefs.pluginPwOff(ctx)))
    }
    uri == "/api/plugins" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val name = req.optString("name"); val code = req.optString("code")
        if (!nameRx.matches(name) || name.contains("..")) throw IllegalArgumentException("invalid plugin name")
        val codeBytes = code.toByteArray(Charsets.UTF_8).size
        if (code.isBlank() || codeBytes > 1_048_576) throw IllegalArgumentException("plugin must be 1 byte to 1 MB")
        val reserved = setOf("AT_Radio.js", "Network_Diagnostics.js",
            "Live_Status.js", "Memory_Cleaner.js", "Change_IP.js", "SMS.js", "Screen_Control.js")
        if (name in reserved) throw IllegalArgumentException("built-in tool names are reserved")
        gateUploadProblem(name, code, Prefs.PORT)?.let { throw IllegalArgumentException(it) }
        val files = pluginDir.listFiles { f -> f.isFile && (f.name.endsWith(".js") || f.name.endsWith(".html")) }?.toList().orEmpty()
        if (files.none { it.name == name } && files.size >= 50) throw IllegalArgumentException("maximum of 50 custom plugins reached")
        val total = files.filter { it.name != name }.sumOf { it.length() } + codeBytes
        if (total > 5L * 1024L * 1024L) throw IllegalArgumentException("custom plugin storage limit is 5 MB")
        val target = File(pluginDir, name)
        val newBytes = code.toByteArray(Charsets.UTF_8)
        val newSha = sha256Hex(newBytes)
        val oldBytes = if (target.isFile) target.readBytes() else null
        val record = Prefs.pluginRecords(ctx)[name]
        val unchanged = oldBytes != null && record?.sha == newSha && sha256Hex(oldBytes) == newSha
        if (!unchanged)
            pluginPasswordCheck(s, req, if (oldBytes != null) "replace an installed plugin" else "install a plugin")?.let { return@run it }
        val sandboxed = Prefs.pluginModes(ctx)[name] == "sandbox" && pluginKind(name) == "js"   // a replaced plugin keeps its mode
        val scan = scanPlugin(code, Prefs.netHosts(ctx))
        if (scan.blocked) {
            if (!req.optBoolean("force", false)) {
                val arr = JSONArray()
                for (f in scan.findings) if (f.level != "info") arr.put(JSONObject().put("level", f.level).put("code", f.code).put("message", f.message))
                return@run json(St.CONFLICT, JSONObject().put("code", "risky").put("error", "This plugin has risky code").put("findings", arr))
            }
            LogCatcher.log("WARNING", "plugin/guard", "[$name] installed after the person accepted: " + scan.findings.filter { it.level == "block" }.joinToString(", ") { it.code })
        }
        val caps = effectiveCaps(code, scan.hosts, sandboxed) { shellDanger(it, true) }
        if (oldBytes != null) {
            val oldSrc = String(oldBytes, Charsets.UTF_8)
            val before = record?.caps ?: effectiveCaps(oldSrc, scanPlugin(oldSrc, Prefs.netHosts(ctx)).hosts, sandboxed) { shellDanger(it, true) }
            val added = addedCaps(before, caps)
            if (added.isNotEmpty() && !req.optBoolean("confirmCaps", false))
                return@run json(St.CONFLICT, JSONObject().put("code", "newcaps").put("error", "This update adds new abilities")
                    .put("added", JSONArray(added.map { describeCap(it) })))
        }
        auditShell(s.remoteIpAddress ?: "?", name + "\n" + code, "plugin-upload")
        AtomicWrite.write(target, newBytes)
        Prefs.setPluginRecord(ctx, name, PluginRecord(newSha, caps))
        Reaper.scheduleSnapshot(ctx)
        if (req.has("title")) Prefs.setPluginTitle(ctx, name, cleanPluginTitle(req.optString("title")).ifBlank { null })
        json(St.OK, JSONObject().put("ok", true))
    }
    uri == "/api/plugins/order" && s.method == Method.POST -> rootGate(s) ?: run {
        val arr = body(s).optJSONArray("names") ?: throw IllegalArgumentException("names must be an array")
        if (arr.length() > 50) throw IllegalArgumentException("at most 50 names")
        val have = pluginDir.listFiles { f -> f.isFile }?.map { it.name }?.toSet().orEmpty()
        val names = (0 until arr.length()).map { arr.optString(it) }
        if (names.any { !nameRx.matches(it) || it.contains("..") }) throw IllegalArgumentException("invalid plugin name")
        Prefs.setPluginOrder(ctx, names.filter { it in have })
        json(St.OK, JSONObject().put("ok", true))
    }
    uri == "/api/plugins/state" && s.method == Method.POST -> { // @expensive-route
        val name = body(s).optString("name")
        if (!nameRx.matches(name) || name.contains("..")) throw IllegalArgumentException("invalid plugin name")
        val gated = rootGate(s) != null
        json(St.OK, JSONObject().put("sweep", (if (gated) refusedSweep() else pluginSweep(name)).toJson()))
    }
    uri == "/api/plugins/data" && s.method == Method.POST -> { // @expensive-route
        val name = body(s).optString("name")
        if (!nameRx.matches(name) || name.contains("..")) throw IllegalArgumentException("invalid plugin name")
        val (paths, rejected) = pluginDataPlan(name)
        val gated = rootGate(s) != null
        val probe = if (gated) ShellResult(false, "") else ProbeCache.get(paths.joinToString("|")) { RootShell.run(ctx, probeScript(paths), 15_000) }
        val found = HashMap<String, Long>()
        if (probe.success) probe.content.lineSequence().forEach { line ->
            val m = Regex("^EXISTS (\\d*) (/\\S+)$").find(line.trim()) ?: return@forEach
            found[m.groupValues[2]] = m.groupValues[1].toLongOrNull() ?: -1L
        }
        val items = JSONArray()
        for (p in paths) items.put(JSONObject().put("path", p).apply {
            if (probe.success) { put("exists", p in found); if ((found[p] ?: -1L) >= 0) put("kb", found[p]) }
        })
        val bad = JSONArray()
        for ((p, why) in rejected) bad.put(JSONObject().put("path", p).put("reason", why))
        val led = traceStore.read(name)
        val ups = JSONArray(); for (u in led.uploads) if (File(uploadDir, u).isFile) ups.put(u)
        json(St.OK, JSONObject().put("items", items).put("rejected", bad).put("rootOk", probe.success)
            .put("uploads", ups).put("effects", JSONArray(led.effects)).put("stopPlan", pluginStopPlan(name).toJson()).put("sweep", (if (gated) refusedSweep() else pluginSweep(name)).toJson()).put("undo", pluginUndo(name).toJson()))
    }
    uri == "/api/plugins/delete" && s.method == Method.POST -> run {
        ProbeCache.clear()
        val req = body(s)
        val wantStop = req.optBoolean("stop", false)
        val keep = req.optBoolean("keep", false)
        if (req.optBoolean("erase", false) || wantStop) rootGate(s)?.let { return@run it }
        if (!keep) pluginPasswordCheck(s, req, "delete a plugin")?.let { return@run it }
        val name = req.optString("name")
        if (!nameRx.matches(name) || name.contains("..")) throw IllegalArgumentException("invalid plugin name")
        val ip = s.remoteIpAddress ?: "?"
        val stopPlanNow = if (wantStop) pluginStopPlan(name) else null
        val skipStop = req.optBoolean("skipStop", false)
        if (keep && (!wantStop || skipStop || req.optBoolean("erase", false))) throw IllegalArgumentException("keep needs stop, and no skipStop or erase")
        if (keep && !File(pluginDir, name).isFile) throw IllegalArgumentException("no such plugin")
        if (req.has("hookRan")) auditShell(ip, hookAuditLine(name, req.optBoolean("hookRan", false), req.optString("hookStatus")), "plugin-hook") // audit only; never read for the outcome
        val sweepNow = if (stopPlanNow != null && !skipStop && req.has("sweepHash")) pluginSweep(name) else null // BEFORE anything runs
        var stopOut: JSONObject? = null
        if (sweepNow != null && !sweepHashMatches(req.optString("sweepHash"), sweepNow))
            return@run json(St.CONFLICT, JSONObject().put("code", "plan-changed").put("error", "The processes it started changed since you reviewed it; open the delete dialog again"))
        val undoNow = if (stopPlanNow != null && !skipStop && req.has("undoHash")) pluginUndo(name) else null // BEFORE anything runs
        if (undoNow != null && req.optString("undoHash") != undoNow.hash)
            return@run json(St.CONFLICT, JSONObject().put("code", "plan-changed").put("error", "What it left behind in the system changed since you reviewed it; open the delete dialog again"))
        val undoCount = undoNow?.items?.size ?: 0
        val sweepFound = sweepNow?.result?.found ?: 0
        if (stopPlanNow != null && stopMode(true, skipStop, stopPlanNow, sweepFound, undoCount) == StopMode.RUN) {
            if (!stopHashMatches(req.optString("planHash"), stopPlanNow))
                return@run json(St.CONFLICT, JSONObject().put("code", "plan-changed").put("error", "The plugin changed since you reviewed it; open the delete dialog again"))
            val rootOk = RootShell.status(ctx).granted
            val userSweep = !rootOk && sweepNow?.user == true && stopPlanNow.commands.isEmpty() && stopPlanNow.check == null && stopPlanNow.bootFiles.isEmpty() && undoCount == 0
            val report = if ((stopPlanNow.commands.isNotEmpty() || sweepFound > 0 || undoCount > 0) && !rootOk && !userSweep) {
                val off = stopPlanNow.commands.map { CommandOutcome(it, "notRun", "root not available") }
                val offSweep = sweepNow?.let { v -> SweepStopResult(true, emptyList(), false, emptyList(), v.result.candidates.map { "not stopped (root not available): PID ${it.pid} ${it.args}" }) }
                withUndo(stopReport(stopPlanNow, off, StopVerify.NOT_RUN, "Could not stop: root not available", offSweep), undoNow?.let { UndoStopResult.notRun(it, "root not available") })
            } else {
                val t0 = System.currentTimeMillis()
                val exec = { cmd: String, ms: Long -> if (userSweep) UserShell.run(ctx.filesDir, cmd, ms) else RootShell.run(ctx, cmd, ms) }
                val audit = { cmd: String -> auditShell(ip, cmd, "plugin-uninstall") }
                val outcomes = runStopCommands(stopPlanNow.commands, STOP_TOTAL_MS, System::currentTimeMillis, exec, audit, t0)
                val sweepRes = if (sweepNow != null && stopPlanNow.blocked == null && stopPlanNow.refused.isEmpty()) {
                    val (ledgerPaths, others) = pluginSweepInputs(name)
                    val auditSweep = { line: String -> auditShell(ip, line, "plugin-sweep") }
                    runSweepStop(name, sweepNow, STOP_TOTAL_MS, t0, System::currentTimeMillis, exec, ledgerPaths, others, auditSweep, auditSweep)
                } else null
                val undoRes = if (undoNow != null && stopPlanNow.blocked == null && stopPlanNow.refused.isEmpty()) {
                    runUndoStop(undoNow, STOP_TOTAL_MS, t0, System::currentTimeMillis, exec, onRun = { line -> auditShell(ip, line, "plugin-undo") })
                } else undoNow?.let { UndoStopResult.notRun(it, "the stop was blocked or has refused commands") }
                val undoVer = if (undoNow != null && undoNow.items.isNotEmpty()) {
                    if (undoRes != null && undoRes.ran) verifyUndo(undoNow, STOP_TOTAL_MS, t0, System::currentTimeMillis, exec, onRun = { line -> auditShell(ip, line, "plugin-undo") })
                    else UndoVerify.notRun(undoNow, "the undo did not run")
                } else null
                val verify = withUndoVerify(withSweepVerify(verifyStop(stopPlanNow, STOP_TOTAL_MS, t0, System::currentTimeMillis, exec, audit), sweepRes), undoVer)
                withUndo(stopReport(stopPlanNow, outcomes, verify, null, sweepRes), undoRes)
            }
            stopOut = report.toJson()
            if (!report.success) return@run json(St.OK, JSONObject().put("ok", false).put("kept", true).put("stop", stopOut))
        }
        if (keep) {
            Prefs.setEnabled(ctx, name, false)
            gateNamesOfPlugin(name).forEach { WebGate.stop(ctx, it) }   // its protected web page closes with it
            auditShell(ip, "disable " + name, "plugin-disable")
            val outKeep = JSONObject().put("ok", true).put("disabled", true)
            if (stopOut != null) outKeep.put("stop", stopOut)
            return@run json(St.OK, outKeep)
        }
        val plan = if (req.optBoolean("erase", false)) pluginDataPlan(name) else null // read the source BEFORE it is deleted
        val ledger = if (plan != null) traceStore.read(name) else null
        val gateNames = gateNamesOfPlugin(name)   // read BEFORE the file is removed
        val deleted = File(pluginDir, name).delete()
        if (deleted) gateNames.forEach { WebGate.stop(ctx, it) }
        Prefs.setEnabled(ctx, name, true)
        if (deleted) { Prefs.forgetPlugin(ctx, name); Reaper.scheduleSnapshot(ctx) }
        val out = JSONObject().put("ok", deleted)
        if (stopOut != null) out.put("stop", stopOut)
        if (deleted && ledger != null) {
            var removed = 0
            for (u in ledger.uploads) if (uploadNameRx.matches(u) && !u.contains("..") && File(uploadDir, u).delete()) removed++
            traceStore.clear(name)
            out.put("uploadsRemoved", removed).put("effects", JSONArray(ledger.effects))
        }
        if (plan != null && deleted) {
            val script = eraseScript(plan.first, name)
            auditShell(ip, script, "plugin-erase")
            val r = RootShell.run(ctx, script, 30_000)
            val bad = JSONArray()
            for ((p, why) in plan.second) bad.put(JSONObject().put("path", p).put("reason", why))
            out.put("erase", JSONObject().put("success", r.success && !r.content.contains("FAILED ") && !r.content.contains("SKIPPED ")).put("log", r.content.take(2000)).put("rejected", bad))
        }
        json(St.OK, out)
    }
    uri == "/api/plugins/toggle" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s); val name = req.optString("name")
        if (!nameRx.matches(name) || name.contains("..")) throw IllegalArgumentException("invalid plugin name")
        Prefs.setEnabled(ctx, name, req.optBoolean("enabled", true))
        if (!req.optBoolean("enabled", true)) gateNamesOfPlugin(name).forEach { WebGate.stop(ctx, it) }
        json(St.OK, JSONObject().put("ok", true))
    }
    uri == "/api/plugins/approve" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val name = req.optString("name")
        if (!nameRx.matches(name) || name.contains("..")) throw IllegalArgumentException("invalid plugin name")
        val f = File(pluginDir, name)
        if (!f.isFile) throw IllegalArgumentException("no such plugin")
        pluginPasswordCheck(s, req, "approve this plugin")?.let { return@run it }
        val bytes = f.readBytes()
        val src = String(bytes, Charsets.UTF_8)
        val sandboxed = Prefs.pluginModes(ctx)[name] == "sandbox" && pluginKind(name) == "js"
        Prefs.setPluginRecord(ctx, name, PluginRecord(sha256Hex(bytes), effectiveCaps(src, scanPlugin(src, Prefs.netHosts(ctx)).hosts, sandboxed) { shellDanger(it, true) }))
        auditShell(s.remoteIpAddress ?: "?", "approve " + name, "plugin-approve")
        Reaper.scheduleSnapshot(ctx)
        json(St.OK, JSONObject().put("ok", true))
    }
    uri == "/api/plugins/mode" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val name = req.optString("name")
        if (!nameRx.matches(name) || name.contains("..")) throw IllegalArgumentException("invalid plugin name")
        val mode = req.optString("mode")
        if (mode != "sandbox" && mode != "trusted") throw IllegalArgumentException("mode must be sandbox or trusted")
        val f = File(pluginDir, name)
        if (!f.isFile) throw IllegalArgumentException("no such plugin")
        if (pluginKind(name) != "js") throw IllegalArgumentException("only .js plugins can run sandboxed; .html blocks are not loaded")
        val sandboxed = mode == "sandbox"
        pluginPasswordCheck(s, req, if (sandboxed) "run this plugin in the sandbox" else "make this plugin trusted", true)?.let { return@run it }
        val bytes = f.readBytes()
        val src = String(bytes, Charsets.UTF_8)
        Prefs.setPluginSandboxed(ctx, name, sandboxed)
        Prefs.setPluginRecord(ctx, name, PluginRecord(sha256Hex(bytes), effectiveCaps(src, scanPlugin(src, Prefs.netHosts(ctx)).hosts, sandboxed) { shellDanger(it, true) }))
        auditShell(s.remoteIpAddress ?: "?", "mode " + name + " " + mode, "plugin-mode")
        Reaper.scheduleSnapshot(ctx)
        json(St.OK, JSONObject().put("ok", true).put("mode", mode))
    }
    uri == "/api/plugins/call" && s.method == Method.POST -> run {
        val req = body(s)
        val name = req.optString("name")
        if (!nameRx.matches(name) || name.contains("..")) throw IllegalArgumentException("invalid plugin name")
        val op = req.optString("op")
        val arr = req.optJSONArray("args") ?: JSONArray()
        if (arr.length() > SBX_MAX_ROUTER) throw IllegalArgumentException("too many arguments")
        val args = ArrayList<String>()
        for (i in 0 until arr.length()) args.add(arr.opt(i) as? String ?: throw IllegalArgumentException("arguments must be strings"))
        val f = File(pluginDir, name)
        if (!f.isFile || pluginKind(name) != "js" || Prefs.pluginModes(ctx)[name] != "sandbox")
            return@run json(St.FORBIDDEN, JSONObject().put("code", "not-sandboxed").put("error", "This plugin does not run in the sandbox"))
        val record = Prefs.pluginRecords(ctx)[name]
        val grant = sandboxGrant(record?.caps, integrityState(record?.sha, sha256Hex(f.readBytes())))
        sandboxCallError(grant, op, args)?.let { why ->
            LogCatcher.log("WARNING", "plugin/sandbox", "[$name] call refused by the host: $op ($why)")
            return@run json(St.FORBIDDEN, JSONObject().put("code", "not-approved").put("error", why))
        }
        val ip = s.remoteIpAddress ?: "?"
        when (op) {
            "at" -> {
                auditBusy(ip, "plugin-at")
                val (ok, text) = AtRun.one(ctx, args[0].trim(), 0, 15000)
                json(St.OK, JSONObject().put("success", ok).put("result", text.trim()))
            }
            "router.get" -> {
                val fields = args.map { it.trim() }
                val p = LinkedHashMap<String, String>()
                p["cmd"] = fields.joinToString(",")
                if (fields.size > 1) p["multi_data"] = "1"
                Reply(St.OK, JSON_TYPE, ZteClient.call(ctx, "get", p).toByteArray(Charsets.UTF_8))
            }
            else -> {
                rootGate(s)?.let { return@run it }
                val command = args[0]
                shellDanger(command, true)?.let { why ->
                    auditShell(ip, "BLOCKED: $why", "shell-blocked")
                    return@run json(St.FORBIDDEN, JSONObject().put("code", "blocked").put("error", "Blocked by MatchiTOOL security: this command $why"))
                }
                auditShell(ip, command, "plugin-shell")
                try {
                    traceStore.recordCommand(name, command)
                } catch (e: Exception) { Quiet.note("WebRoutesPlugins.pluginCall", e) }
                val r = RootShell.run(ctx, tagCommand(name, command), 20_000)
                json(St.OK, JSONObject().put("success", r.success).put("content", r.content))
            }
        }
    }
    uri == "/api/plugins/scan" && s.method == Method.POST -> {
        val name = body(s).optString("name")
        if (!nameRx.matches(name) || name.contains("..")) throw IllegalArgumentException("invalid plugin name")
        val f = File(pluginDir, name)
        if (!f.isFile) throw IllegalArgumentException("no such plugin")
        val r = scanPlugin(f.readText(), Prefs.netHosts(ctx))
        val arr = JSONArray()
        for (x in r.findings) arr.put(JSONObject().put("level", x.level).put("code", x.code).put("message", x.message))
        json(St.OK, JSONObject().put("risk", r.risk).put("findings", arr).put("hosts", JSONArray(r.hosts)))
    }
    else -> null
}
