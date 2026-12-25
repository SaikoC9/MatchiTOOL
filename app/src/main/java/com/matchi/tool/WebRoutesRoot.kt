package com.matchi.tool

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal fun WebServer.routeRoot(s: Req, uri: String): Reply? = when {
    uri == "/api/root/status" && s.method == Method.GET -> {
        if (s.parameters["retry"]?.firstOrNull() == "1") RootShell.resetDenial()
        val status = RootShell.status(ctx)
        json(St.OK, JSONObject()
            .put("granted", status.granted)
            .put("uid", status.uid)
            .put("suPath", status.suPath)
            .put("manager", status.managerHint)
            .put("detail", status.detail)
            .put("sambaBootstrapActive", SaikoRoot.isActive(ctx))
            .put("fotaDisabled", if (SaikoRoot.isActive(ctx)) FotaGuard.isDisabled(ctx) else false)
            .put("lastError", SaikoRoot.lastError()?.message ?: JSONObject.NULL)
            .put("lastErrorAt", SaikoRoot.lastError()?.at ?: 0L))
    }
    uri == "/api/root/samba-bootstrap" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val enable = req.optBoolean("enable", true)
        auditShell(s.remoteIpAddress ?: "?", "samba-root-bootstrap enable=$enable", "root-bootstrap")
        val result = if (enable) SaikoRoot.enable(ctx) else SaikoRoot.disable(ctx)
        json(St.OK, JSONObject().put("ok", result.ok).put("message", result.message).put("active", SaikoRoot.isActive(ctx)))
    }
    uri == "/api/shell" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val command = req.optString("cmd")
        if (command.isBlank() || command.length > 128_000 || command.contains('\u0000'))
            throw IllegalArgumentException("command must be 1 to 128 KB and contain no NUL bytes")
        val t = req.optLong("timeout", 20000).coerceIn(1000, 120000)
        commandBlocked(s, command)?.let { return@run it }
        if (RootGate.isSmsListRead(command)) auditBusy(s.remoteIpAddress ?: "?", "sms-list")
        else if (RootGate.isCpuLiveRead(command)) auditBusy(s.remoteIpAddress ?: "?", "cpu-live")
        else auditShell(s.remoteIpAddress ?: "?", command)
        traceCommand(s, command)
        if (command.trim() == "reboot" || command.trim().startsWith("reboot ")) {
            try { SaikoRoot.unlockBeforeShutdown(ctx) } catch (e: Exception) { Quiet.note("api/shell.unlockBeforeShutdown", e) }
        }
        val r = RootShell.run(ctx, tagged(s, command), t)
        json(St.OK, JSONObject().put("success", r.success).put("content", r.content).put("matchiUserMode", RootShell.matchiUserMode(r)))
    }
    uri == "/api/matchi_shell" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val command = req.optString("command")
        if (command.isBlank() || command.length > 128_000 || command.contains('\u0000'))
            throw IllegalArgumentException("command must be 1 to 128 KB and contain no NUL bytes")
        val t = req.optLong("timeout", 10000).coerceIn(1000, 120000)
        commandBlocked(s, command)?.let { return@run it }
        auditShell(s.remoteIpAddress ?: "?", command, "matchi_shell")
        traceCommand(s, command)
        val r = RootShell.run(ctx, tagged(s, command), t)
        json(St.OK, JSONObject().put(if (r.success) "result" else "error", r.content))
    }
    uri == "/api/user_shell" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val command = req.optString("command")
        if (command.isBlank() || command.length > 128_000 || command.contains('\u0000'))
            throw IllegalArgumentException("command must be 1 to 128 KB and contain no NUL bytes")
        val t = req.optLong("timeout", 20000).coerceIn(1000, 120000)
        commandBlocked(s, command)?.let { return@run it }
        if (RootGate.isCpuLiveRead(command)) auditBusy(s.remoteIpAddress ?: "?", "cpu-live")
        else auditShell(s.remoteIpAddress ?: "?", command, "user_shell")
        traceCommand(s, command)
        val r = UserShell.run(ctx.filesDir, tagged(s, command), t)
        json(St.OK, JSONObject().put("success", r.success).put("content", r.content))
    }
    uri == "/api/imei/apply" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        auditShell(s.remoteIpAddress ?: "?", "imei-apply force=" + req.optBoolean("force", true), "imei-apply")
        val r = ImeiGuard.applyResult(ctx, 0, req.optBoolean("force", true))
        val slots = JSONObject(); r.slots.forEach { (k, v) -> slots.put(k.toString(), v) }
        json(St.OK, JSONObject().put("success", r.ok).put("message", r.message).put("slots", slots).put("skipped", r.skipped).put("result", r.message))
    }
    uri == "/api/imei/original" && s.method == Method.POST -> rootGate(s) ?: run {
        val req = body(s)
        val action = req.optString("action")
        auditShell(s.remoteIpAddress ?: "?", "imei-original $action", "imei-original")
        val r = when (action) {
            "save" -> ImeiRestore.save(ctx, req.optInt("slot", 0).coerceIn(0, 1))
            "restore" -> ImeiRestore.restore(ctx)
            else -> throw IllegalArgumentException("action must be save or restore")
        }
        json(St.OK, JSONObject().put("success", r.ok).put("result", r.message))
    }
    uri == "/api/at" && s.method == Method.POST -> run {
        val req = body(s)
        val cmd = req.optString("command").trim()
        val slot = req.optInt("slot", 0).coerceIn(0, 1)
        if (!cmd.startsWith("AT", ignoreCase = true) || cmd.length > 300 || cmd.any { it == '\n' || it == '\r' || it == '\u0000' })
            throw IllegalArgumentException("AT command must start with AT")
        val readOnly = RootGate.isReadOnlyAt(cmd)
        if (!readOnly) rootGate(s)?.let { return@run it }
        ImeiRestore.blockWrite(ctx, cmd)?.let { why -> return@run json(St.OK, JSONObject().put("success", false).put("result", why)) }
        if (readOnly) auditBusy(s.remoteIpAddress ?: "?", "at") else auditShell(s.remoteIpAddress ?: "?", cmd, "at-write")
        BinaryCheck.problem(ctx, "skat")?.let { why -> return@run json(St.OK, JSONObject().put("success", false).put("result", why)) }
        val q = "'" + cmd.replace("'", "'\\''") + "'"
        val shell = runRootThenUser(File(ctx.filesDir, "skat").absolutePath + " -n $slot -c $q", 15000) { MatchiAt.command(cmd, slot) }
        val r = shell.root
        if (shell.userMode) {
            val b = shell.result
            val refused = MatchiAt.matchiUserMode(b.content)
            val reply = if (refused) r.content.trim() else MatchiAt.decode(b.content)
            return@run json(St.OK, JSONObject().put("success", b.success && !refused && reply.isNotBlank())
                .put("result", reply)
                .put("matchiUserMode", true))
        }
        json(St.OK, JSONObject().put("success", r.success && r.content.isNotBlank()).put("result", r.content.trim()).put("matchiUserMode", false))
    }
    uri == "/api/matchi_at" && s.method == Method.POST -> run {
        val req = body(s)
        val cmd = req.optString("command").trim()
        val slot = req.optInt("slot", 0).coerceIn(0, 1)
        if (!cmd.startsWith("AT", ignoreCase = true) || cmd.length > 300 || cmd.any { it == '\n' || it == '\r' || it == '\u0000' })
            throw IllegalArgumentException("AT command must start with AT")
        val readOnly = RootGate.isReadOnlyAt(cmd)
        if (!readOnly) rootGate(s)?.let { return@run it }
        ImeiRestore.blockWrite(ctx, cmd)?.let { why -> return@run json(St.OK, JSONObject().put("success", false).put("result", why)) }
        if (readOnly) auditBusy(s.remoteIpAddress ?: "?", "at-matchi") else auditShell(s.remoteIpAddress ?: "?", cmd, "at-write")
        val r = UserShell.run(ctx.filesDir, MatchiAt.command(cmd, slot), 15000)
        val userMode = MatchiAt.matchiUserMode(r.content)
        val result = if (userMode) "" else MatchiAt.decode(r.content)
        json(St.OK, JSONObject().put("success", r.success && result.isNotBlank()).put("result", result).put("matchiUserMode", userMode).put("raw", r.content.take(2000)))
    }
    uri == "/api/at/batch" && s.method == Method.POST -> run {
        val req = body(s)
        val slot = req.optInt("slot", 0).coerceIn(0, 1)
        val arr = req.optJSONArray("commands") ?: throw IllegalArgumentException("commands must be an array")
        if (arr.length() < 1 || arr.length() > 12) throw IllegalArgumentException("1 to 12 commands")
        val skat = File(ctx.filesDir, "skat").absolutePath
        val cmds = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val cmd = arr.optString(i).trim()
            if (!cmd.startsWith("AT", ignoreCase = true) || cmd.length > 300 || cmd.any { it == '\n' || it == '\r' || it == '\u0000' })
                throw IllegalArgumentException("AT command must start with AT")
            cmds.add(cmd)
        }
        val allReads = cmds.all { RootGate.isReadOnlyAt(it) }
        if (!allReads) rootGate(s)?.let { return@run it }
        if (allReads) {
            auditBusy(s.remoteIpAddress ?: "?", "at-batch")
            val b = AtRun.batch(ctx, cmds, slot, 20000)
            val texts = b.texts
            val replies = cmds.indices.map { texts?.getOrNull(it)?.ifEmpty { "No reply from modem" } ?: b.note }
            val ok = texts != null && texts.size == cmds.size && texts.none { it.isEmpty() }
            return@run json(St.OK, JSONObject().put("success", ok).put("results", JSONArray(replies)))
        }
        auditShell(s.remoteIpAddress ?: "?", cmds.joinToString(";"), "at-batch-write")
        BinaryCheck.problem(ctx, "skat")?.let { why -> return@run json(St.OK, JSONObject().put("success", false).put("results", JSONArray(cmds.map { why }))) }
        val marker = AtBatch.newMarker()
        val r = RootShell.run(ctx, AtBatch.script(skat, slot, cmds, marker), 20000)
        val results = JSONArray(AtBatch.parse(r.content, marker, cmds.size))
        json(St.OK, JSONObject().put("success", r.success).put("results", results))
    }
    else -> null
}
