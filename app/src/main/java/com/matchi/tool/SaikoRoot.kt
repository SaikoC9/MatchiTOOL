package com.matchi.tool

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.TimeUnit

// Root through smbd root preexec, for F50 without Magisk.
object SaikoRoot {
    private const val CONF = SmbConf.CONF
    private const val BOOT_SCRIPT_ASSET = "bin/matchi_root_bootstrap.sh"
    private const val BOOT_SCRIPT_NAME = "matchi_root_bootstrap.sh"
    private const val SAIKOROOTD_ASSET = "bin/saikorootd"
    private const val SAIKOROOTD_NAME = "saikorootd"
    private const val SAIKOROOTD_SHA256 = "0448515ad18c0651ad75864ba987d2539d5ace52246e86c30a005a1fd6ca690e"
    private const val SOCKET_NAME = "matchi_root_boot.sock"
    private const val PID_NAME = "matchi_root_boot.pid"
    private const val BOOT_ID_NAME = "matchi_root_boot.bootid"

    data class BootstrapResult(val ok: Boolean, val message: String)

    data class LastError(val message: String, val at: Long)

    @Volatile private var lastError: LastError? = null

    fun lastError(): LastError? = lastError

    private fun setError(message: String) { lastError = LastError(message, System.currentTimeMillis()) }

    private fun clearError() { lastError = null }

    private class PoolSession(val socket: LocalSocket) {
        val out = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)
        val input = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
        @Volatile var busy = false
        @Volatile var dead = false
        @Volatile var lastUsed = System.currentTimeMillis()
        fun kill() {
            dead = true
            try { socket.close() } catch (e: Exception) { Quiet.note("SaikoRoot.pool.kill", e) }
        }
    }

    private const val POOL_MAX = 2
    private const val POOL_IDLE_MS = 180_000L
    private const val CONNECT_RETRY_AFTER_MS = 10_000L
    private val pool = ArrayList<PoolSession>()

    private fun poolAcquire(socketPath: String): PoolSession? {
        synchronized(pool) {
            val now = System.currentTimeMillis()
            val iter = pool.iterator()
            while (iter.hasNext()) {
                val s = iter.next()
                if (s.dead || (!s.busy && now - s.lastUsed > POOL_IDLE_MS)) { iter.remove(); s.kill() }
            }
            pool.firstOrNull { !it.busy }?.let { it.busy = true; return it }
            if (pool.size >= POOL_MAX) return null
        }
        return try {
            val socket = LocalSocket()
            socket.connect(LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM))
            val s = PoolSession(socket)
            s.busy = true
            synchronized(pool) { pool.add(s) }
            s
        } catch (e: Exception) {
            Quiet.note("SaikoRoot.poolAcquire", e)
            null
        }
    }

    private fun poolRelease(s: PoolSession, drop: Boolean) {
        synchronized(pool) {
            s.lastUsed = System.currentTimeMillis()
            if (drop) pool.remove(s)
            s.busy = false
        }
        if (drop) s.kill()
    }

    fun closePool() {
        synchronized(pool) {
            pool.toList().forEach { it.kill() }
            pool.clear()
        }
    }

    private const val MAX_OUTPUT_CHARS = 1_000_000
    private const val TAIL_CHARS = 256

    private fun readCapped(input: BufferedReader): String? {
        val head = StringBuilder()
        val tail = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (head.isEmpty()) null else head.append(tail).toString()
            if (c == '\n'.code) return head.append(tail).toString()
            if (head.length <= MAX_OUTPUT_CHARS) head.append(c.toChar())
            else {
                tail.append(c.toChar())
                if (tail.length > TAIL_CHARS * 2) tail.delete(0, tail.length - TAIL_CHARS)
            }
        }
    }

    private class Talk(val result: ShellResult, val sent: Boolean, val clean: Boolean)

    private fun talk(socket: LocalSocket, out: OutputStreamWriter, input: BufferedReader, script: String, timeoutMs: Long, socketPath: String?): Talk {
        val id = UUID.randomUUID()
        val tag = "__MATCHI_SOCK_END_${id}__"
        val pidTag = "__MATCHI_SOCK_PID_${id}__"
        val limit = timeoutMs.coerceIn(1_000L, Int.MAX_VALUE.toLong())
        val sb = StringBuilder()
        var sent = false
        var pid = 0
        var deadline = Long.MAX_VALUE
        var cut = false
        fun keep(text: String) {
            val room = MAX_OUTPUT_CHARS - sb.length
            if (text.length > room) cut = true
            sb.append(text, 0, text.length.coerceAtMost(room.coerceAtLeast(0)))
        }
        fun output() = sb.toString().trim() + if (cut) "\n[output truncated: exceeded the 1 MiB capture limit]" else ""
        return try {
            out.write("printf '%s%d\\n' '$pidTag' \"\$\$\"\n")
            // Subshell: "exit" in the script must not end this shell before the end marker.
            out.write("(\n")
            out.write(script)
            if (!script.endsWith("\n")) out.write("\n")
            out.write(")\n")
            out.write("__MATCHI_RC=\$?\nprintf '%s%d\\n' '$tag' \"\$__MATCHI_RC\"\n")
            out.flush()
            sent = true
            deadline = System.nanoTime() + limit * 1_000_000L
            var rc = 1
            var clean = false
            while (true) {
                val left = (deadline - System.nanoTime()) / 1_000_000L
                if (left <= 0L) throw java.net.SocketTimeoutException()
                socket.soTimeout = left.toInt().coerceAtLeast(1)
                val line = readCapped(input) ?: break
                if (line.startsWith(pidTag)) {
                    pid = line.removePrefix(pidTag).trim().toIntOrNull() ?: 0
                    continue
                }
                val idx = line.indexOf(tag)
                if (idx >= 0) {
                    if (idx > 0) keep(line.substring(0, idx))
                    rc = line.substring(idx + tag.length).trim().toIntOrNull() ?: 1
                    clean = true
                    break
                }
                keep(line)
                keep("\n")
            }
            Talk(ShellResult(rc == 0, output(), true), sent, clean)
        } catch (e: Exception) {
            Quiet.note("SaikoRoot.talk", e)
            val timedOut = sent && (e is java.net.SocketTimeoutException || System.nanoTime() >= deadline - 50_000_000L)
            val text = if (timedOut) {
                if (socketPath != null) killShellTree(socketPath, pid)
                (output() + "\n[timeout after ${limit}ms]").trim()
            } else {
                "Root socket error: ${e.message ?: e.javaClass.simpleName}"
            }
            Talk(ShellResult(false, text, sent), sent, false)
        }
    }

    private fun killShellTree(socketPath: String, pid: Int) {
        if (pid <= 1) return
        val script = listOf(
            "[ \"\$(cat /proc/$pid/comm 2>/dev/null)\" = sh ] || exit 0",
            "kids() { ps -A -o PID,PPID 2>/dev/null | while read a b; do [ \"\$b\" = \"\$1\" ] && echo \"\$a\"; done; }",
            "tree() { echo \"\$1\"; for c in \$(kids \"\$1\"); do tree \"\$c\"; done; }",
            "L=\$(tree $pid)",
            "kill -STOP \$L 2>/dev/null",
            "kill -9 \$L 2>/dev/null"
        ).joinToString("\n")
        oneShot(socketPath, script, 5_000L, killOnTimeout = false)
    }

    // Reuses an open shell over the socket when possible; falls back to a one-shot connection.
    fun runCommandPooled(socketPath: String, script: String, timeoutMs: Long): ShellResult {
        val s = poolAcquire(socketPath) ?: return runCommand(socketPath, script, timeoutMs)
        val t = talk(s.socket, s.out, s.input, script, timeoutMs, socketPath)
        poolRelease(s, drop = !t.clean)
        return if (t.sent) t.result else runCommand(socketPath, script, timeoutMs)
    }

    internal fun socketFile(ctx: Context): File = File(ctx.filesDir, SOCKET_NAME)

    private fun pidFilePath(ctx: Context): String = File(ctx.filesDir, PID_NAME).absolutePath

    private fun bootIdFilePath(ctx: Context): String = File(ctx.filesDir, BOOT_ID_NAME).absolutePath

    private fun bootScriptDest(ctx: Context): File = File(ctx.filesDir, BOOT_SCRIPT_NAME)

    // True only if something is listening, not just a stale file.
    fun isActive(ctx: Context): Boolean {
        val f = socketFile(ctx)
        if (!f.exists()) return false
        val s = LocalSocket()
        return try {
            s.connect(LocalSocketAddress(f.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            true
        } catch (e: Exception) {
            Quiet.note("SaikoRoot.isActive", e)
            false
        } finally {
            try { s.close() } catch (e: Exception) { Quiet.note("SaikoRoot.isActive.close", e) }
        }
    }

    // Fixed name: the firmware rebuilds the config at boot.
    fun shareName(): String = "MatchiBoot"

    private fun plainShell(cmd: String, timeoutMs: Long = 10_000): Pair<Boolean, String> {
        var p: Process? = null
        return try {
            p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            val proc = p
            val buf = java.io.ByteArrayOutputStream()
            val reader = Thread {
                try { proc.inputStream.use { it.copyTo(buf) } } catch (e: Exception) { Quiet.note("SaikoRoot.plainShell.read", e) }
            }.also { it.isDaemon = true; it.start() }
            val exited = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!exited) {
                proc.destroyForcibly()
                try { proc.inputStream.close() } catch (e: Exception) { Quiet.note("SaikoRoot.plainShell.close", e) }
            }
            reader.join(1_000)
            val out = synchronized(buf) { buf.toString("UTF-8") }.trim()
            if (!exited) return false to (out + "\n[timeout]").trim()
            (proc.exitValue() == 0) to out
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            p?.destroyForcibly()
            false to (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun runners(ctx: Context): List<(String) -> ShellResult> {
        val list = mutableListOf<(String) -> ShellResult>()
        if (isActive(ctx)) list.add { s -> runCommand(socketFile(ctx).absolutePath, s, 10_000) }
        list.add { s -> plainShell(s).let { ShellResult(it.first, it.second) } }
        if (Prefs.adbAuthorized(ctx)) list.add { s -> AdbInstall.shell(ctx.filesDir, s, 8_000).let { ShellResult(it.ok, it.message) } }
        return list
    }

    private fun transact(ctx: Context, edit: (String) -> SambaShares.Edit): BootstrapResult = SmbConf.locked {
        var last = "the config could not be read"
        for (run in runners(ctx)) {
            val before = BootBlock.read(CONF, run) ?: continue
            val e = edit(before)
            val after = e.text ?: return@locked BootstrapResult(false, e.error ?: "Edit failed")
            val r = BootBlock.commit(CONF, before, after, run)
            if (r.ok) return@locked BootstrapResult(true, "staged")
            last = r.error ?: "Write failed"
            if (last.endsWith(BootBlock.RECOVERY_FAILED)) break
        }
        BootstrapResult(
            false,
            "Could not update the Samba config: $last. This device likely already needs a root manager " +
                "(Magisk/KernelSU/APatch) before MatchiTOOL can do anything. See docs/F50_STOCK_ROOT.md."
        )
    }

    // Null when the binary is in place.
    private fun installListener(ctx: Context, asset: String, name: String, sha256: String): BootstrapResult? {
        val dest = File(ctx.filesDir, name)
        if (BinaryGuard.hashFile(dest) == sha256) return null
        try {
            val tmp = File(ctx.filesDir, "$name.new")
            ctx.assets.open(asset).use { i -> FileOutputStream(tmp).use { o -> i.copyTo(o); o.flush(); o.fd.sync() } }
            if (BinaryGuard.hashFile(tmp) != sha256) { tmp.delete(); return BootstrapResult(false, "Bundled $name did not match its pinned hash") }
            tmp.setExecutable(true, false)
            if (!tmp.renameTo(dest)) return BootstrapResult(false, "Could not install $name into place")
        } catch (e: Exception) {
            return BootstrapResult(false, "Could not install $name: ${e.message}")
        }
        return null
    }

    private fun stage(ctx: Context): BootstrapResult {
        installListener(ctx, SAIKOROOTD_ASSET, SAIKOROOTD_NAME, SAIKOROOTD_SHA256)?.let { return it }
        File(ctx.filesDir, "socat").delete()

        val dest = bootScriptDest(ctx)
        try {
            ctx.assets.open(BOOT_SCRIPT_ASSET).use { i ->
                FileOutputStream(dest).use { o -> i.copyTo(o); o.flush(); o.fd.sync() }
            }
            dest.setExecutable(true, false)
            dest.setReadable(true, false)
        } catch (e: Exception) {
            return BootstrapResult(false, "Could not install the bootstrap script: ${e.message}")
        }

        return transact(ctx) { BootBlock.add(it, shareName(), dest.absolutePath) }
    }

    private fun unstage(ctx: Context): BootstrapResult {
        val r = transact(ctx) { BootBlock.remove(it) }
        if (!r.ok) return r
        if (isActive(ctx)) {
            val out = runCommand(socketFile(ctx).absolutePath, SmbConf.unlockScript(CONF), 5_000)
            SambaShares.failure(out.content)?.let { return BootstrapResult(false, "Could not unlock the Samba config: $it") }
        }
        return BootstrapResult(true, "restored")
    }

    // Lock the config so stock services cannot revert it.
    private fun lock(ctx: Context): Boolean {
        val sock = socketFile(ctx)
        if (!sock.exists()) return false
        return SambaShares.failure(runCommand(sock.absolutePath, SmbConf.lockScript(CONF), 5_000).content) == null
    }

    // Unlock before reboot: the lock survives, the socket does not.
    fun unlockBeforeShutdown(ctx: Context) {
        closePool()
        val sock = socketFile(ctx)
        if (!sock.exists()) return
        try {
            SambaShares.failure(runCommand(sock.absolutePath, SmbConf.unlockScript(CONF), 3_000).content)
                ?.let { LogCatcher.log("WARNING", "SaikoRoot", "Could not unlock the Samba config: $it") }
        } catch (e: Exception) {
            LogCatcher.log("WARNING", "SaikoRoot", "Unlock before shutdown failed: ${e.message}")
        }
    }

    fun enable(ctx: Context): BootstrapResult = SaikoCore.exclusive {
        val staged = stage(ctx)
        if (!staged.ok) { setError(staged.message); return@exclusive staged }
        clearError()
        Prefs.setSambaBootstrapWanted(ctx, true)

        if (isActive(ctx)) {
            val check = runCommand(socketFile(ctx).absolutePath, "id -u", 5_000).let { SaikoCore.rootCheck(it.success, it.content) }
            if (check != null) { setError(check); return@exclusive BootstrapResult(false, check) }
            // FOTA first: a lock that fails must not leave the update packages enabled.
            val fota = FotaGuard.disable(ctx)
            if (!lock(ctx)) {
                setError("Samba config is not locked")
                return@exclusive BootstrapResult(false, "Root bootstrap is active but not locked. Retrying.")
            }
            return@exclusive BootstrapResult(
                true,
                "Root bootstrap is active. RootShell will use it automatically whenever su is unavailable. " +
                    if (fota.ok) "FOTA (firmware update) is now disabled while Advanced is on."
                    else "FOTA could not be disabled yet (${fota.message}). It is retried every 30 seconds."
            )
        }
        SaikoConnect.trigger(ctx, shareName())
        lockSoon(ctx)
        BootstrapResult(
            true,
            "The Samba config now points at the bootstrap script. MatchiTOOL is connecting to its own share now " +
                "to start the root socket. Check /api/root/status in a few seconds."
        )
    }

    private val following = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun lockSoon(ctx: Context) {
        if (!following.compareAndSet(false, true)) return
        val t = Thread({
            try { SaikoCore.followLock(ops(ctx)) }
            catch (e: Exception) { LogCatcher.log("WARNING", "SaikoRoot", "Lock follow failed: ${e.message}") }
            finally {
                keepFotaOff(ctx, true)
                following.set(false)
            }
        }, "saiko-lock")
        t.isDaemon = true
        t.start()
    }

    // Cheap re-arm for boot and watchdog. Skips during enable/disable.
    fun rearm(ctx: Context): SaikoCore.Rearm {
        lockFilesDir(ctx)
        val result = SaikoCore.rearm(ops(ctx))
        keepFotaOff(ctx, false)
        return result
    }

    // Boot only: wait for self-connect so plugins needing root are not skipped.
    fun waitUntilActiveIfWanted(ctx: Context, ms: Long) {
        if (!Prefs.sambaBootstrapWanted(ctx)) return
        var waited = 0L
        var retried = false
        while (waited < ms && !isActive(ctx)) {
            if (!retried && waited >= CONNECT_RETRY_AFTER_MS) {
                retried = true
                LogCatcher.log("INFO", "SaikoRoot", "Root still inactive after ${waited / 1000} s, retrying self-connect")
                SaikoConnect.trigger(ctx, shareName())
            }
            Thread.sleep(500)
            waited += 500
        }
    }

    // While Advanced is on, FOTA stays off. Same lock as enable/disable.
    private fun keepFotaOff(ctx: Context, wait: Boolean) {
        val job: () -> Unit = {
            if (Prefs.sambaBootstrapWanted(ctx) && isActive(ctx) && !FotaGuard.isDisabled(ctx)) FotaGuard.disable(ctx)
        }
        if (wait) SaikoCore.exclusive { job() } else SaikoCore.tryExclusive { job() }
    }

    fun disable(ctx: Context): BootstrapResult = SaikoCore.exclusive {
        closePool()
        SaikoCore.disable(ops(ctx)).let {
            if (it.ok) clearError() else setError(it.message)
            BootstrapResult(it.ok, it.message)
        }
    }

    // Mode 600 only. Group or other access is an open root shell.
    internal fun isSocketOpen(ctx: Context): Boolean = try {
        (android.system.Os.stat(socketFile(ctx).absolutePath).st_mode and 0x3F) != 0
    } catch (e: Exception) {
        Quiet.note("SaikoRoot.isSocketOpen", e)
        false
    }

    // Re-run the bootstrap to restart a listener whose socket is not 600.
    private fun hardenSocket(ctx: Context) {
        val script = bootScriptDest(ctx).absolutePath
        val cmd = "nohup sh '" + script + "' >/dev/null 2>&1 &"
        try { runCommand(socketFile(ctx).absolutePath, cmd, 5_000) } catch (e: Exception) { LogCatcher.log("WARNING", "SaikoRoot", "Socket hardening failed: ${e.message}") }
        lockFilesDir(ctx)
    }

    // The app owns its folder, so it can drop group and other access itself.
    internal fun lockFilesDir(ctx: Context) {
        try {
            val d = ctx.filesDir
            d.setReadable(false, false); d.setWritable(false, false); d.setExecutable(false, false)
            d.setReadable(true, true); d.setWritable(true, true); d.setExecutable(true, true)
        } catch (e: Exception) { Quiet.note("SaikoRoot.lockFilesDir", e) }
    }

    private fun stopListener(ctx: Context): SaikoCore.Outcome {
        val script = SaikoCore.cleanupScript(pidFilePath(ctx), bootIdFilePath(ctx), socketFile(ctx).absolutePath)
        val out = runCommand(socketFile(ctx).absolutePath, script, 15_000)
        val err = SambaShares.failure(out.content)
        return if (out.success && err == null) SaikoCore.Outcome(true, "stopped") else SaikoCore.Outcome(false, err ?: out.content.ifBlank { "cleanup failed" })
    }

    private fun ops(ctx: Context) = object : SaikoCore.Ops {
        override fun wanted(): Boolean = Prefs.sambaBootstrapWanted(ctx)
        override fun setWanted(v: Boolean): Unit = Prefs.setSambaBootstrapWanted(ctx, v)
        override fun active(): Boolean = isActive(ctx)
        override fun socketFileExists(): Boolean = socketFile(ctx).exists()
        override fun stage(): SaikoCore.Outcome = stage(ctx).let { SaikoCore.Outcome(it.ok, it.message) }
        override fun unstage(): SaikoCore.Outcome = unstage(ctx).let { SaikoCore.Outcome(it.ok, it.message) }
        override fun lock(): Boolean = lock(ctx)
        override fun connect(): Unit = SaikoConnect.trigger(ctx, shareName())
        override fun lockSoon(): Unit = lockSoon(ctx)
        override fun socketOpen(): Boolean = isSocketOpen(ctx)
        override fun hardenSocket(): Unit = hardenSocket(ctx)
        override fun waitActive(ms: Long): Boolean {
            var waited = 0L
            while (waited < ms && !isActive(ctx)) { Thread.sleep(500); waited += 500 }
            return isActive(ctx)
        }
        override fun restoreFota(): Boolean = FotaGuard.enable(ctx).ok.also { closePool() }
        override fun stopListener(): SaikoCore.Outcome = stopListener(ctx)
        override fun onError(message: String): Unit = setError(message)
        override fun onHealthy(): Unit = clearError()
        override fun log(level: String, message: String): Unit = LogCatcher.log(level, "SaikoRoot", message)
    }

    // Stream a script over the root socket, for when su is refused.
    fun openStream(socketPath: String, script: String, engine: String): LiveShell {
        val socket = LocalSocket()
        try {
            socket.connect(LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM))
            val out = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)
            out.write(script)
            if (!script.endsWith("\n")) out.write("\n")
            out.flush()
            return SocketLiveShell(socket, BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8)), engine)
        } catch (e: Exception) {
            try { socket.close() } catch (x: Exception) { Quiet.note("SaikoRoot.openStream.close", x) }
            throw if (e is java.io.IOException) e else java.io.IOException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    private class SocketLiveShell(
        private val socket: LocalSocket,
        private val reader: BufferedReader,
        override val engine: String
    ) : LiveShell {
        @Volatile private var closed = false

        override fun readLine(): String? = if (closed) null else reader.readLine()

        override fun close() {
            if (closed) return
            closed = true
            // Shutdown first to wake a blocked readLine().
            try { socket.shutdownInput() } catch (e: Exception) { Quiet.note("SaikoRoot.stream.shutdownInput", e) }
            try { socket.shutdownOutput() } catch (e: Exception) { Quiet.note("SaikoRoot.stream.shutdownOutput", e) }
            try { socket.close() } catch (e: Exception) { Quiet.note("SaikoRoot.stream.close", e) }
        }
    }

    fun runCommand(socketPath: String, script: String, timeoutMs: Long): ShellResult =
        oneShot(socketPath, script, timeoutMs, killOnTimeout = true)

    private fun oneShot(socketPath: String, script: String, timeoutMs: Long, killOnTimeout: Boolean): ShellResult {
        val socket = LocalSocket()
        return try {
            socket.connect(LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM))
            val out = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)
            val input = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
            talk(socket, out, input, script, timeoutMs, if (killOnTimeout) socketPath else null).result
        } catch (e: Exception) {
            ShellResult(false, "Root socket error: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            try { socket.close() } catch (e: Exception) { Quiet.note("SaikoRoot.runCommand.close", e) }
        }
    }
}
