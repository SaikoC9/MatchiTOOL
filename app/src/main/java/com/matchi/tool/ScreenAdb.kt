package com.matchi.tool

import dadb.Dadb
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Local ADB shell for screen input and the scrcpy server. */
object ScreenAdb {
    const val OFF_MSG = "No root and ADB is off. Turn on ADB (port 5555) and allow MatchiTOOL when the phone asks."

    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "matchi-screen-adb").apply { isDaemon = true } }
    private val lock = Any()
    private var conn: Dadb? = null

    private fun open(dir: File): Dadb {
        synchronized(lock) { conn?.let { return it } }
        val d = Dadb.create(AdbInstall.HOST, AdbInstall.PORT, AdbInstall.keys(dir))
        synchronized(lock) {
            val old = conn
            if (old != null) { try { d.close() } catch (e: Exception) { Quiet.note("ScreenAdb.open", e) }; return old }
            conn = d
        }
        return d
    }

    private fun drop() {
        val c = synchronized(lock) { val x = conn; conn = null; x }
        try { c?.close() } catch (e: Exception) { Quiet.note("ScreenAdb.drop", e) }
    }

    private fun call(timeoutMs: Long, block: (Dadb) -> ShellResult, dir: File): ShellResult {
        if (!LocalPort.isOpen(AdbInstall.HOST, AdbInstall.PORT, 500)) return ShellResult(false, OFF_MSG)
        val job = pool.submit<ShellResult> {
            try {
                block(open(dir))
            } catch (e: Exception) {
                drop()
                ShellResult(false, e.message ?: e.javaClass.simpleName)
            }
        }
        return try {
            job.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            job.cancel(true)
            drop()
            ShellResult(false, "ADB timed out. If the phone shows an ADB prompt, tap Allow.")
        } catch (e: Exception) {
            drop()
            ShellResult(false, e.message ?: e.javaClass.simpleName)
        }
    }

    fun run(dir: File, cmd: String, timeoutMs: Long): ShellResult =
        call(timeoutMs, { d -> val r = d.shell(cmd); ShellResult(r.exitCode == 0, r.output) }, dir)

    fun push(dir: File, src: File, remote: String, timeoutMs: Long): ShellResult =
        call(timeoutMs, { d -> d.push(src, remote, 420, src.lastModified()); ShellResult(true, "") }, dir)
}
