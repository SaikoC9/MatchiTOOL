package com.matchi.tool

import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

object AdbInstall {
    const val HOST = "127.0.0.1"
    const val PORT = 5555
    const val AUTH_WAIT_MS = 20_000L
    private const val CONNECT_MS = 500

    enum class State { OFF, WAITING, READY }

    class Result(val ok: Boolean, val message: String)

    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "matchi-adb").apply { isDaemon = true } }
    private val connecting = AtomicBoolean(false)

    internal fun keys(dir: File): AdbKeyPair {
        val d = File(dir, "adb").apply { mkdirs() }
        val priv = File(d, "adbkey")
        val pub = File(d, "adbkey.pub")
        if (!priv.isFile || !pub.isFile) {
            AdbKeyPair.generate(priv, pub)
            priv.setReadable(false, false); priv.setReadable(true, true)
        }
        return AdbKeyPair.read(priv, pub)
    }

    private fun answers(dir: File): Boolean = try {
        Dadb.create(HOST, PORT, keys(dir)).use { it.shell("echo ok").output.trim() == "ok" }
    } catch (e: Exception) {
        Quiet.note("AdbInstall.answers", e)
        false
    }

    fun probe(dir: File, waitMs: Long): State {
        if (!LocalPort.isOpen(HOST, PORT, CONNECT_MS)) return State.OFF
        if (!connecting.compareAndSet(false, true)) return State.WAITING
        val job = pool.submit<Boolean> { try { answers(dir) } finally { connecting.set(false) } }
        return try {
            if (job.get(waitMs, TimeUnit.MILLISECONDS)) State.READY else State.OFF
        } catch (_: TimeoutException) {
            State.WAITING
        } catch (e: Exception) {
            Quiet.note("AdbInstall.probe", e)
            State.OFF
        }
    }

    /** Runs one command over the localhost ADB connection. Best-effort: short timeout, never waits on an unauthorized key prompt. */
    fun shell(dir: File, cmd: String, timeoutMs: Long = 8_000): Result {
        if (!LocalPort.isOpen(HOST, PORT, CONNECT_MS)) return Result(false, "ADB not listening on $PORT")
        val job = pool.submit<Result> {
            try {
                Dadb.create(HOST, PORT, keys(dir)).use {
                    val r = it.shell(cmd)
                    Result(r.exitCode == 0, r.output.trim())
                }
            } catch (e: Exception) {
                Result(false, e.message ?: e.javaClass.simpleName)
            }
        }
        return try {
            job.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            job.cancel(true)
            Result(false, "ADB shell timed out")
        } catch (e: Exception) {
            Result(false, e.message ?: e.javaClass.simpleName)
        }
    }

    fun install(dir: File, apk: File): Result = try {
        Dadb.create(HOST, PORT, keys(dir)).use { it.install(apk, "-r") }
        Result(true, "Installed")
    } catch (e: Exception) {
        Result(false, e.message ?: e.javaClass.simpleName)
    }
}
