package com.matchi.tool

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class ShellResult(val success: Boolean, val content: String, val ran: Boolean = false)

data class RootStatus(
    val granted: Boolean,
    val uid: String,
    val suPath: String,
    val managerHint: String,
    val detail: String
)

object RootShell {
    private const val MAX_OUTPUT_CHARS = 1_000_000
    private const val MAX_SESSIONS = 4
    private const val MAX_LONG_JOBS = 3
    private const val LONG_JOB_MS = 30_000L
    private const val MAX_QUEUED_LINES = 2048
    private const val IDLE_MS = 180_000L
    private const val KEEP_WARM = 2
    private const val WARM_IDLE_MS = 1_800_000L // 30 minutes
    private const val WAIT_BEFORE_SPAWN_MS = 250L
    private const val MAX_WAIT_MS = 2_000L
    private const val EOF = "\u0000EOF"
    private const val DENIAL_COOLDOWN_MS = 45_000L
    private const val TMP = "/data/local/matchitool/tmp"
    private const val RAN_MARK = "__MATCHI_ROOT_COMMAND_RAN__"

    private class Session(val p: Process) {
        val lines = ArrayBlockingQueue<String>(MAX_QUEUED_LINES)
        private fun enqueue(line: String) {
            if (!lines.offer(line)) {
                lines.poll()
                lines.offer(line)
            }
        }
        val writer = p.outputStream.bufferedWriter(Charsets.UTF_8)
        @Volatile var busy = false
        @Volatile var used = false
        @Volatile var dead = false
        @Volatile var lastUsed = System.currentTimeMillis()
        init {
            Thread({
                try {
                    BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).use { r ->
                        while (true) lines.put(r.readLine() ?: break)
                    }
                } catch (e: Exception) { if (!dead) Quiet.note("RootShell.enqueue", e) }
                enqueue(EOF)
            }, "MatchiRootSession").apply { isDaemon = true; start() }
        }
        fun alive() = !dead && p.isAlive
        fun kill() {
            dead = true
            try { p.outputStream.close() } catch (e: Exception) { Quiet.note("RootShell.kill", e) }
            try { p.destroy() } catch (e: Exception) { Quiet.note("RootShell.kill", e) }
            try {
                if (!p.waitFor(150, TimeUnit.MILLISECONDS) && p.isAlive) p.destroyForcibly()
            } catch (_: Exception) {
                try { if (p.isAlive) p.destroyForcibly() } catch (e: Exception) { Quiet.note("RootShell.kill", e) }
            }
            try { p.inputStream.close() } catch (e: Exception) { Quiet.note("RootShell.kill", e) }
        }
    }

    @Volatile private var suBlockedUntil = 0L
    @Volatile private var suBlockedMsg = ""

    @Volatile private var bootstrapConfirmed = false
    private val suProbeCounter = AtomicLong()
    private const val SU_REPROBE_EVERY = 50L

    private fun blockedResult(): ShellResult? {
        val left = suBlockedUntil - System.currentTimeMillis()
        if (left <= 0L) return null
        return ShellResult(false, "$suBlockedMsg (not asking again for ${(left + 999) / 1000}s)")
    }

    private fun blockSu() {
        suBlockedMsg = "Root was denied or su is not available. Allow MatchiTOOL in your root manager, then try again"
        suBlockedUntil = System.currentTimeMillis() + DENIAL_COOLDOWN_MS
    }

    fun inMatchiUserMode(): Boolean = suBlockedUntil > System.currentTimeMillis()

    fun noteMatchiUserMode() = blockSu()

    fun matchiUserMode(r: ShellResult): Boolean = !r.success && (inMatchiUserMode() || r.content.contains("[root shell closed]") || looksLikeSuRefusal(r))

    fun resetDenial() { suBlockedUntil = 0L }

    private val SU_REFUSAL = Regex("(?m)^\\s*(sh: )?(\\S*/)?su\\b.*(denied|not allowed|authori|not found|no such file|unable to start|cannot run|inaccessible)")
    private val BARE_DENIAL = Regex("^(permission denied|operation not permitted)\\.?$")

    private fun looksLikeSuRefusal(r: ShellResult): Boolean {
        if (r.success || r.content.contains("[timeout after")) return false
        val content = r.content.trim()
        if (content.isBlank()) return !r.ran
        val lower = content.lowercase()
        return SU_REFUSAL.containsMatchIn(lower) || BARE_DENIAL.matches(lower)
    }

    // True only if su itself is broken, not when the command failed.
    private fun suChannelUnusable(r: ShellResult): Boolean {
        if (r.success) return false
        return looksLikeSuRefusal(r) ||
            r.content.startsWith("Root command failed:") ||
            r.content.startsWith("Unable to start su:")
    }

    private fun runViaSambaBootstrap(ctx: Context, script: String, timeoutMs: Long): ShellResult? {
        val sock = SaikoRoot.socketFile(ctx)
        if (!sock.exists()) { bootstrapConfirmed = false; return null }
        val r = try {
            SaikoRoot.runCommandPooled(sock.absolutePath, script, timeoutMs)
        } catch (e: Exception) {
            Quiet.note("RootShell.runViaSambaBootstrap", e)
            null
        } ?: run { bootstrapConfirmed = false; return null }
        bootstrapConfirmed = !r.content.startsWith("Root socket error:")
        return r
    }

    internal fun launcher(pf: String, delim: String, redirect: String): String =
        "if command -v setsid >/dev/null 2>&1; then MS=setsid; else MS=; fi\n" +
        "MT_OK=; mkdir -p $TMP 2>/dev/null; chmod 700 $TMP 2>/dev/null; if [ ! -L $TMP ] && [ \"\$(stat -c %u $TMP 2>/dev/null)\" = 0 ]; then MT_OK=1; else echo 'unsafe root temp folder'; fi\n" +
        "[ -n \"\$MT_OK\" ] && \$MS sh -c 'set -C; echo \$\$ >$pf || exit 1; set +C; exec sh /dev/fd/3' $redirect </dev/null 3<<'$delim'\n"

    private fun killScriptTree(pf: String, outFile: String?): String {
        val rm = if (outFile != null) "$pf $outFile" else pf
        val script = buildString {
            append("{\n")
            append("P=\$(cat $pf 2>/dev/null)\n")
            append("case \"\$P\" in ''|*[!0-9]*) P= ;; esac\n")
            append("if [ -n \"\$P\" ] && [ \"\$P\" -gt 1 ]; then\n")
            append("  kids() { ps -A -o PID,PPID 2>/dev/null | while read a b; do [ \"\$b\" = \"\$1\" ] && echo \"\$a\"; done; }\n")
            append("  tree() { echo \"\$1\"; for c in \$(kids \"\$1\"); do tree \"\$c\"; done; }\n")
            append("  L=\$(tree \"\$P\")\n")
            append("  kill -STOP \$L 2>/dev/null\n")
            append("  kill -9 -- -\$P 2>/dev/null\n")
            append("  kill -9 \$L 2>/dev/null\n")
            append("fi\n")
            append("} >/dev/null 2>&1\n")
            // Read the script output after the kill and before the delete. A timeout otherwise
            // looks empty, because head has not copied this file onto the shell stream yet.
            if (outFile != null) append("head -c 1100000 $outFile 2>/dev/null\n")
            append("rm -f $rm\n")
        }
        return try {
            runOnce(script, 5_000L, isolate = false).content
        } catch (e: Exception) {
            Quiet.note("RootShell.killScriptTree", e)
            ""
        }
    }

    private val pool = ArrayList<Session>()
    private val counter = AtomicLong()
    private val commandSlots = Semaphore(MAX_SESSIONS, true)
    private val longSlots = Semaphore(MAX_LONG_JOBS, true)

    private var spawning = 0

    private fun acquire(): Session? {
        val start = System.currentTimeMillis()
        while (true) {
            val stale = ArrayList<Session>()
            var idle: Session? = null
            var spawn = false
            val now = System.currentTimeMillis()
            synchronized(pool) {
                val iter = pool.iterator()
                while (iter.hasNext()) {
                    val x = iter.next()
                    val limit = if (pool.size <= KEEP_WARM) WARM_IDLE_MS else IDLE_MS
                    if (!x.alive() || (!x.busy && now - x.lastUsed > limit)) { stale.add(x); iter.remove() }
                }
                idle = pool.firstOrNull { !it.busy }?.also { it.busy = true }
                if (idle == null && pool.size + spawning < MAX_SESSIONS && ((pool.isEmpty() && spawning == 0) || now - start >= WAIT_BEFORE_SPAWN_MS)) {
                    spawning++
                    spawn = true
                }
            }
            for (x in stale) x.kill()
            idle?.let { return it }
            if (spawn) return startSession()
            if (now - start >= MAX_WAIT_MS) return null
            try { Thread.sleep(10) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return null }
        }
    }

    private fun startSession(): Session {
        val created = try {
            Session(ProcessBuilder("su", "-c", "sh").redirectErrorStream(true).start())
        } catch (e: Exception) {
            synchronized(pool) { spawning-- }
            throw e
        }
        created.busy = true
        synchronized(pool) {
            spawning--
            pool.add(created)
        }
        return created
    }

    private fun release(s: Session, drop: Boolean) {
        synchronized(pool) {
            s.lastUsed = System.currentTimeMillis()
            if (drop) pool.remove(s)
            s.busy = false
        }
        if (drop) s.kill()
    }

    private fun runOn(s: Session, script: String, timeout: Long): ShellResult? {
        val id = counter.incrementAndGet().toString(36) + System.nanoTime().toString(36)
        val delim = "MATCHI_EOF_$id"
        val end = "@@MATCHI_END_$id:"
        val pf = "$TMP/.matchi_pid_$id"
        val o = "$TMP/.matchi_out_$id"
        s.lines.clear()
        try {
            s.writer.write("set -C\n")
            s.writer.write(launcher(pf, delim, ">$o 2>&1"))
            s.writer.write("ulimit -f 4194304 2>/dev/null || true\n") // 4194304 * 512 bytes = 2 GiB
            s.writer.write(script)
            if (!script.endsWith("\n")) s.writer.write("\n")
            s.writer.write("$delim\nrc=\$?; set +C; head -c 1100000 $o 2>/dev/null; rm -f $o $pf; printf '\\n$end%d\\n' \"\$rc\"\n")
            s.writer.flush()
        } catch (_: IOException) { return null }
        val sb = StringBuilder()
        var outputTruncated = false
        val deadline = System.currentTimeMillis() + timeout
        while (true) {
            val remain = deadline - System.currentTimeMillis()
            if (remain <= 0) {
                s.kill()
                val partial = killScriptTree(pf, o)
                val body = (sb.toString().trimEnd() + "\n" + partial.trim()).trim()
                return ShellResult(false, body + "\n[timeout after ${timeout}ms]")
            }
            val line = s.lines.poll(remain, TimeUnit.MILLISECONDS) ?: continue
            if (line == EOF) {
                val text = sb.toString().trimEnd()
                if (!s.used && looksLikeSuRefusal(ShellResult(false, text))) return null
                val partial = killScriptTree(pf, o).trim()
                val body = (text + "\n" + partial).trim()
                return ShellResult(false, (body + "\n[root shell closed]").trim())
            }
            if (line.startsWith(end)) {
                val rc = line.removePrefix(end).trim().toIntOrNull() ?: 1
                s.used = true
                var text = sb.toString().trim()
                if (text.endsWith('\uFFFD') && text.toByteArray(Charsets.UTF_8).size >= 1_050_000) text = text.trimEnd('\uFFFD')
                val notes = ArrayList<String>(2)
                if (outputTruncated) notes.add("output exceeded the 1 MiB capture limit")
                val note = if (notes.isEmpty()) "" else "\n[output truncated: ${notes.joinToString("; ")}]"
                return ShellResult(rc == 0, text + note, true)
            }
            if (sb.length < MAX_OUTPUT_CHARS) {
                val room = MAX_OUTPUT_CHARS - sb.length
                if (line.length + 1 > room) outputTruncated = true
                sb.append(line.take(room.coerceAtLeast(0)))
                if (sb.length < MAX_OUTPUT_CHARS) sb.append('\n')
            } else {
                outputTruncated = true
            }
        }
    }

    fun run(ctx: Context, script: String, timeoutMs: Long): ShellResult {
        if (script.isBlank()) return ShellResult(false, "No command supplied")
        if (script.length > 128_000 || script.indexOf('\u0000') >= 0)
            return ShellResult(false, "Command rejected: maximum 128 KB and no NUL bytes")
        val timeout = timeoutMs.coerceIn(1_000L, 180_000L)
        val full = script
        blockedResult()?.let { blocked -> return runViaSambaBootstrap(ctx, full, timeout) ?: blocked }
        if (!commandSlots.tryAcquire(2, TimeUnit.SECONDS))
            return ShellResult(false, "Root command capacity reached; wait for the current operation to finish")
        var longHeld = false
        try {
            if (timeout > LONG_JOB_MS) {
                if (!longSlots.tryAcquire(2, TimeUnit.SECONDS))
                    return ShellResult(false, "Root command capacity reached; wait for the current operation to finish")
                longHeld = true
            }
            blockedResult()?.let { blocked -> return runViaSambaBootstrap(ctx, full, timeout) ?: blocked }
            if (bootstrapConfirmed && suProbeCounter.incrementAndGet() % SU_REPROBE_EVERY != 0L) {
                runViaSambaBootstrap(ctx, full, timeout)?.let { return it }
            }
            var sessionFailedToStart = false
            val s = try { acquire() } catch (e: Exception) { Quiet.note("RootShell.acquire", e); sessionFailedToStart = true; null }
            if (s != null) {
                var broken = true
                var r: ShellResult? = null
                try {
                    val firstUse = !s.used
                    val t0 = System.nanoTime()
                    r = runOn(s, full, timeout)
                    broken = r == null || !s.alive()
                    if (firstUse && r != null) {
                        val ms = (System.nanoTime() - t0) / 1_000_000L
                        if (ms >= 300L) LogCatcher.log("INFO", "RootShell", "First command on a new root shell took $ms ms (su start-up)")
                    }
                } catch (e: Exception) {
                    Quiet.note("RootShell.runOn", e)
                } finally { release(s, broken) }
                if (r != null) { bootstrapConfirmed = false; return r }
                sessionFailedToStart = true
            }
            val one = runOnce(full, timeout)
            if (one.success) bootstrapConfirmed = false
            if (sessionFailedToStart && suChannelUnusable(one)) {
                runViaSambaBootstrap(ctx, full, timeout)?.let { return it }
                blockSu()
            }
            return one
        } finally {
            if (longHeld) longSlots.release()
            commandSlots.release()
        }
    }

    private fun runOnce(script: String, timeout: Long, isolate: Boolean = true): ShellResult {
        var process: Process? = null
        val uid = counter.incrementAndGet().toString(36) + System.nanoTime().toString(36)
        val pf: String? = if (isolate) "$TMP/.matchi_pid_$uid" else null
        val delim = "MATCHI_EOF_$uid"
        val output = StringBuilder()
        var readError: String? = null
        var oneShotCut = false
        try {
            val p = ProcessBuilder("su", "-c", "sh")
                .redirectErrorStream(true)
                .start()
            process = p
            val reader = Thread({
                try {
                    BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).use { r ->
                        while (true) {
                            val line = r.readLine() ?: break
                            synchronized(output) {
                                if (output.length < MAX_OUTPUT_CHARS) {
                                    output.append(line).append('\n')
                                } else {
                                    oneShotCut = true
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    readError = e.message
                }
            }, "MatchiRootOutput").apply { isDaemon = true; start() }

            p.outputStream.bufferedWriter(Charsets.UTF_8).use { w ->
                w.write("#!/system/bin/sh\necho $RAN_MARK\n")
                if (pf != null) {
                    w.write(launcher(pf, delim, ""))
                    w.write(script)
                    if (!script.endsWith("\n")) w.write("\n")
                    w.write("$delim\nrc=\$?; rm -f $pf; exit \$rc\n")
                } else {
                    w.write(script)
                    if (!script.endsWith("\n")) w.write("\n")
                }
                w.flush()
            }

            val exited = p.waitFor(timeout, TimeUnit.MILLISECONDS)
            if (!exited) {
                p.destroy()
                if (p.isAlive) p.destroyForcibly()
                reader.join(500)
                if (pf != null) killScriptTree(pf, null)
                return ShellResult(false, synchronized(output) { output.toString().trimEnd() } + "\n[timeout after ${timeout}ms]")
            }
            reader.join(1_000)
            val raw = synchronized(output) { output.toString().trimEnd() }
            val ran = raw.contains(RAN_MARK)
            val text = raw.replaceFirst(RAN_MARK, "").trimStart('\n')
            val code = p.exitValue()
            val detail = (if (!readError.isNullOrBlank()) "\n[output read: $readError]" else "") +
                (if (oneShotCut) "\n[output truncated: exceeded the 1 MiB capture limit]" else "")
            return ShellResult(code == 0, (text + detail).trim(), ran)
        } catch (e: SecurityException) {
            return ShellResult(false, "Unable to start su: ${e.message ?: "permission denied"}")
        } catch (e: Exception) {
            return ShellResult(false, "Root command failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            try { process?.outputStream?.close() } catch (e: Exception) { Quiet.note("RootShell.runOnce", e) }
            try { process?.inputStream?.close() } catch (e: Exception) { Quiet.note("RootShell.runOnce", e) }
            try { process?.destroy() } catch (e: Exception) { Quiet.note("RootShell.runOnce", e) }
        }
    }

    @Volatile var lastGranted: Boolean? = null

    fun status(ctx: Context): RootStatus {
        val script = """
            MUID=$(id -u 2>/dev/null)
            SUPATH=$(command -v su 2>/dev/null)
            HINT="Generic su"
            [ -e /data/adb/magisk ] && HINT="Magisk"
            [ -e /data/adb/ksu ] && HINT="KernelSU"
            [ -e /data/adb/ap ] && HINT="APatch"
            PCMD=$(tr '\0' ' ' < /proc/${'$'}PPID/cmdline 2>/dev/null)
            case "${'$'}PCMD" in *matchi_root_boot.sock*) HINT="Samba root-preexec bootstrap";; esac
            echo "MATCHI_UID=${'$'}{MUID:-unknown}"
            echo "MATCHI_SUPATH=${'$'}{SUPATH:-not found}"
            echo "MATCHI_MANAGER=${'$'}HINT"
        """.trimIndent()
        val r = run(ctx, script, 15_000)
        val values = r.content.lineSequence().mapNotNull {
            val at = it.indexOf('=')
            if (at <= 0) null else it.substring(0, at) to it.substring(at + 1).trim()
        }.toMap()
        val uid = values["MATCHI_UID"] ?: "unknown"
        val path = values["MATCHI_SUPATH"] ?: "unknown"
        val granted = r.success && uid == "0"
        val rawHint = values["MATCHI_MANAGER"] ?: "Unknown su manager"
        val hint = if (granted && path.startsWith("not found")) "Samba root-preexec bootstrap" else rawHint
        val detail = when {
            granted -> "$hint · UID 0"
            !r.success -> r.content.ifBlank { "su request failed or was denied" }.take(240)
            uid != "unknown" -> "su responded with UID $uid; root was not granted"
            else -> "No usable su response"
        }

        if (!granted && SaikoRoot.isActive(ctx)) {
            val probe = runViaSambaBootstrap(ctx, "id -u", 10_000)
            val bootUid = probe?.content?.trim()
            if (probe?.success == true && bootUid == "0") {
                lastGranted = true
                return RootStatus(
                    granted = true,
                    uid = "0",
                    suPath = "(no su — samba root-preexec bootstrap)",
                    managerHint = "Samba root-preexec bootstrap",
                    detail = "Root via samba root-preexec · UID 0 (no root manager installed)"
                )
            }
        }

        lastGranted = granted
        return RootStatus(granted, uid, path, hint, detail)
    }

    fun closeAll() {
        synchronized(pool) {
            pool.toList().forEach { it.kill() }
            pool.clear()
        }
        SaikoRoot.closePool()
    }
}
