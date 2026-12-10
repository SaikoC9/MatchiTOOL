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

/** Samba root-preexec bootstrap for stock (non-Magisk) ZTE F50 firmware: */
object SaikoRoot {
    private const val CONF = SmbConf.CONF
    private const val BOOT_SCRIPT_ASSET = "bin/matchi_root_bootstrap.sh"
    private const val BOOT_SCRIPT_NAME = "matchi_root_bootstrap.sh"
    private const val SOCAT_ASSET = "bin/socat"
    private const val SOCAT_NAME = "socat"
    private const val SOCAT_SHA256 = "08795b34246ffb90ad74c23b962313d9899e057c9fc91d9dc86d618efe46337e"
    private const val SOCKET_NAME = "matchi_root_boot.sock"
    private const val PID_NAME = "matchi_root_boot.pid"
    private const val BOOT_ID_NAME = "matchi_root_boot.bootid"

    data class BootstrapResult(val ok: Boolean, val message: String)

    internal fun socketFile(ctx: Context): File = File(ctx.filesDir, SOCKET_NAME)

    /** Absolute path to the PID file matchi_root_bootstrap.sh writes — teardown keys off this, not pgrep (unreliable on this firmware for a cmdline this long). */
    private fun pidFilePath(ctx: Context): String = File(ctx.filesDir, PID_NAME).absolutePath

    /** Absolute path to the boot-id stamp the script writes next to the PID file, so a PID surviving a reboot (in app storage) is never trusted as still alive. */
    private fun bootIdFilePath(ctx: Context): String = File(ctx.filesDir, BOOT_ID_NAME).absolutePath

    private fun bootScriptDest(ctx: Context): File = File(ctx.filesDir, BOOT_SCRIPT_NAME)

    /** True only if the socket file exists AND something is actually listening (not a stale file left by a dead socat). */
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

    /**
     * The share name the bootstrap block carries, also the self-connect target.
     * Fixed (not the device model): the firmware rebuilds the config at boot with
     * its own share named after the model, and a same-name bootstrap share would
     * then be rejected as "in use" after every reboot.
     */
    fun shareName(): String = "MatchiBoot"

    private fun plainShell(cmd: String, timeoutMs: Long = 10_000): Pair<Boolean, String> {
        return try {
            val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
            val exited = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!exited) { p.destroyForcibly(); return false to (out.trim() + "\n[timeout]") }
            (p.exitValue() == 0) to out.trim()
        } catch (e: Exception) {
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

    /** Installs the bootstrap script and adds the bootstrap block to the Samba config. */
    private fun stage(ctx: Context): BootstrapResult {
        val socat = File(ctx.filesDir, SOCAT_NAME)
        if (BinaryGuard.hashFile(socat) != SOCAT_SHA256) {
            try {
                val tmp = File(ctx.filesDir, "$SOCAT_NAME.new")
                ctx.assets.open(SOCAT_ASSET).use { i -> FileOutputStream(tmp).use { o -> i.copyTo(o); o.flush(); o.fd.sync() } }
                val gotHash = BinaryGuard.hashFile(tmp)
                if (gotHash != SOCAT_SHA256) { tmp.delete(); return BootstrapResult(false, "Bundled socat did not match its pinned hash") }
                tmp.setExecutable(true, false)
                if (!tmp.renameTo(socat)) return BootstrapResult(false, "Could not install socat into place")
            } catch (e: Exception) {
                return BootstrapResult(false, "Could not install socat: ${e.message}")
            }
        }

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

    /** Locks the Samba config through the open root socket so stock services can't revert it. False if there is no socket or the lock did not hold. */
    private fun lock(ctx: Context): Boolean {
        val sock = socketFile(ctx)
        if (!sock.exists()) return false
        return SambaShares.failure(runCommand(sock.absolutePath, SmbConf.lockScript(CONF), 5_000).content) == null
    }

    /** Clears the lock before reboot/shutdown: it survives a reboot, the root socket doesn't. */
    fun unlockBeforeShutdown(ctx: Context) {
        val sock = socketFile(ctx)
        if (!sock.exists()) return
        try {
            SambaShares.failure(runCommand(sock.absolutePath, SmbConf.unlockScript(CONF), 3_000).content)
                ?.let { LogCatcher.log("WARNING", "SaikoRoot", "Could not unlock the Samba config: $it") }
        } catch (e: Exception) {
            LogCatcher.log("WARNING", "SaikoRoot", "Unlock before shutdown failed: ${e.message}")
        }
    }

    /** Stages the bootstrap and returns immediately (does not block the HTTP request thread). */
    fun enable(ctx: Context): BootstrapResult = SaikoCore.exclusive {
        val staged = stage(ctx)
        if (!staged.ok) return@exclusive staged
        Prefs.setSambaBootstrapWanted(ctx, true)

        if (isActive(ctx)) {
            if (!lock(ctx)) return@exclusive BootstrapResult(false, "Root bootstrap is active but not locked. Retrying.")
            return@exclusive BootstrapResult(
                true,
                "Root bootstrap is active. RootShell will use it automatically whenever su is unavailable."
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

    /** Locks the config as soon as the socket is up (see SaikoCore.followLock). One follower at a time, never on the request thread. */
    private fun lockSoon(ctx: Context) {
        if (!following.compareAndSet(false, true)) return
        val t = Thread({
            try { SaikoCore.followLock(ops(ctx)) }
            catch (e: Exception) { LogCatcher.log("WARNING", "SaikoRoot", "Lock follow failed: ${e.message}") }
            finally { following.set(false) }
        }, "saiko-lock")
        t.isDaemon = true
        t.start()
    }

    /** Cheap, non-blocking re-arm for boot and the periodic watchdog. If staging fails nothing is started, and it skips while enable/disable runs. */
    fun rearm(ctx: Context) = SaikoCore.rearm(ops(ctx))

    /** Reverses enable(). Stays enabled (and retryable) until the config is restored; the listener is stopped only after that. */
    fun disable(ctx: Context): BootstrapResult = SaikoCore.disable(ops(ctx)).let { BootstrapResult(it.ok, it.message) }

    /** Stops the listener and clears its runtime files through the root socket, guarded by boot id and process name (see SaikoCore.cleanupScript). */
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
        override fun waitActive(ms: Long): Boolean {
            var waited = 0L
            while (waited < ms && !isActive(ctx)) { Thread.sleep(500); waited += 500 }
            return isActive(ctx)
        }
        override fun stopListener(): SaikoCore.Outcome = stopListener(ctx)
        override fun log(level: String, message: String): Unit = LogCatcher.log(level, "SaikoRoot", message)
    }

    /**
     * Starts a long-running script through the root socket and streams its output line by line.
     * Used when the root manager refuses `su` for the app (Magisk "request rejected"), so a
     * process that has to keep running (matchi-sampler) can still start as root.
     * The script should `exec` the program: when the socket is closed the program's next write
     * fails (broken pipe) and it exits, so nothing is left behind.
     * Throws IOException when nothing is listening on the socket.
     */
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
            // shutdown first: it wakes a reader that is blocked in readLine()
            try { socket.shutdownInput() } catch (e: Exception) { Quiet.note("SaikoRoot.stream.shutdownInput", e) }
            try { socket.shutdownOutput() } catch (e: Exception) { Quiet.note("SaikoRoot.stream.shutdownOutput", e) }
            try { socket.close() } catch (e: Exception) { Quiet.note("SaikoRoot.stream.close", e) }
        }
    }

    /** Runs one script through the root socket opened by matchi_root_bootstrap.sh and reports its real exit code, mirroring RootShell's ShellResult shape. */
    fun runCommand(socketPath: String, script: String, timeoutMs: Long): ShellResult {
        val socket = LocalSocket()
        return try {
            socket.connect(LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM))
            socket.soTimeout = timeoutMs.coerceIn(1_000L, Int.MAX_VALUE.toLong()).toInt()
            val out = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)
            val input = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
            val tag = "__MATCHI_SOCK_END_${UUID.randomUUID()}__"

            out.write(script)
            if (!script.endsWith("\n")) out.write("\n")
            out.write("__MATCHI_RC=\$?\nprintf '%s%d\\n' '$tag' \"\$__MATCHI_RC\"\n")
            out.flush()

            val sb = StringBuilder()
            var rc = 1
            while (true) {
                val line = input.readLine() ?: break
                val idx = line.indexOf(tag)
                if (idx >= 0) {
                    if (idx > 0) sb.append(line.substring(0, idx))
                    rc = line.substring(idx + tag.length).trim().toIntOrNull() ?: 1
                    break
                }
                sb.append(line).append('\n')
            }
            ShellResult(rc == 0, sb.toString().trim())
        } catch (e: Exception) {
            ShellResult(false, "Root socket error: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            try { socket.close() } catch (e: Exception) { Quiet.note("SaikoRoot.runCommand.close", e) }
        }
    }
}
