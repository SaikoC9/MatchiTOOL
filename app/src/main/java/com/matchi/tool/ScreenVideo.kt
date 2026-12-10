package com.matchi.tool

import android.content.Context
import java.io.File
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/** Starts and stops the scrcpy server on the F50 through the localhost ADB shell. No root. */
object ScreenVideo {
    class Started(val ok: Boolean, val scid: String, val message: String)

    private const val CALL_MS = 8_000L
    private const val PUSH_MS = 20_000L
    private const val READY_MS = 12_000L
    private const val POLL_MS = 200L

    private val lock = Any()
    private val rnd = SecureRandom()
    private var scid: String? = null

    @Volatile private var startMs = 0L

    fun running(): String? = synchronized(lock) { scid }

    /** How long the last successful server start took until its socket was ready. */
    fun lastStartMs(): Long = startMs

    fun start(ctx: Context, bitrate: Int, maxFps: Int, maxSize: Int): Started = synchronized(lock) {
        val dir = ctx.cacheDir
        ScreenAdb.run(dir, ScrcpyServer.stopCommand(), CALL_MS).let { if (!it.success) return@synchronized fail(it.content) }
        scid = null
        val jar = try { localJar(ctx) } catch (e: Exception) { return@synchronized fail(e.message ?: "scrcpy-server could not be read") }
        val have = ScreenAdb.run(dir, ScrcpyServer.remoteHashCommand(), CALL_MS)
        if (!have.success || ScrcpyServer.firstToken(have.content) != ScrcpyServer.SHA256) {
            val up = ScreenAdb.push(dir, jar, ScrcpyServer.REMOTE_JAR, PUSH_MS)
            if (!up.success) return@synchronized fail("Could not copy scrcpy-server to the F50: ${up.content}")
        }
        val id = ScrcpyServer.scid(rnd.nextInt())
        val began = System.currentTimeMillis()
        val go = ScreenAdb.run(dir, ScrcpyServer.startCommand(id, bitrate, maxFps, maxSize), CALL_MS)
        if (!go.success) return@synchronized fail(go.content)
        val end = System.currentTimeMillis() + READY_MS
        while (System.currentTimeMillis() < end) {
            if (ScreenAdb.run(dir, ScrcpyServer.readyCommand(id), CALL_MS).success) {
                scid = id
                startMs = System.currentTimeMillis() - began
                return@synchronized Started(true, id, "")
            }
            try { Thread.sleep(POLL_MS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
        }
        val log = ScreenAdb.run(dir, ScrcpyServer.logCommand(), CALL_MS).content.trim()
        ScreenAdb.run(dir, ScrcpyServer.stopCommand(), CALL_MS)
        fail("scrcpy-server did not start in ${READY_MS / 1000} s" + if (log.isNotEmpty()) ": " + log.take(300) else "")
    }

    fun stop(ctx: Context): Boolean = synchronized(lock) {
        scid = null
        ScreenAdb.run(ctx.cacheDir, ScrcpyServer.stopCommand(), CALL_MS).success
    }

    private val probing = AtomicBoolean(false)

    fun probing(): Boolean = probing.get()

    /** Diagnostic: starts the server, reads the stream for a few seconds, stops it, returns what was seen. */
    fun probe(ctx: Context, ms: Long): JSONObject {
        if (ScreenVideoHub.active()) return JSONObject().put("ok", false).put("error", "A screen viewer is open. Close it and try again")
        if (!probing.compareAndSet(false, true)) return JSONObject().put("ok", false).put("error", "A probe is already running")
        try {
            val st = start(ctx, 2_000_000, 60, 1920)
            if (!st.ok) return JSONObject().put("ok", false).put("error", st.message)
            val r = ScreenVideoReader(ctx.cacheDir, st.scid)
            r.start()
            try { Thread.sleep(ms) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            val s = r.stats
            val h = r.handshake
            val snap = r.cache.snapshot()
            val o = JSONObject().put("ok", r.error == null && s.packets > 0)
                .put("device", h?.deviceName ?: "")
                .put("codec", if (h == null) "" else "h264")
                .put("width", s.width).put("height", s.height)
                .put("sessions", s.sessions).put("packets", s.packets).put("bytes", s.bytes)
                .put("keyFrames", s.keyFrames).put("keyIntervalMs", s.keyIntervalMs())
                .put("cachedPackets", snap?.packets?.size ?: 0)
                .put("ms", ms)
            r.error?.let { o.put("error", it) }
            r.close()
            return o
        } finally {
            stop(ctx)
            probing.set(false)
        }
    }

    private fun fail(msg: String) = Started(false, "", msg)

    private fun localJar(ctx: Context): File {
        val f = File(ctx.cacheDir, "scrcpy-server.jar")
        if (!f.isFile || BinaryGuard.hashFile(f) != ScrcpyServer.SHA256) {
            val tmp = File(ctx.cacheDir, "scrcpy-server.jar.tmp")
            ctx.assets.open(ScrcpyServer.ASSET).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            if (BinaryGuard.hashFile(tmp) != ScrcpyServer.SHA256) { tmp.delete(); throw IllegalStateException("Bundled scrcpy-server did not match its pinned hash") }
            if (!tmp.renameTo(f)) { tmp.delete(); throw IllegalStateException("Could not prepare scrcpy-server") }
        }
        return f
    }
}
