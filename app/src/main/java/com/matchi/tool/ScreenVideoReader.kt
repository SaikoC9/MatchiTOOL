package com.matchi.tool

import dadb.AdbStream
import dadb.Dadb
import java.io.File

/** One connection to the scrcpy video socket on the F50. It has its own ADB connection so shell calls never touch it. */
class ScreenVideoReader(
    private val dir: File,
    private val scid: String,
    private val sink: ((ScrcpyStream.Packet) -> Unit)? = null,
    private val onEnd: (() -> Unit)? = null,
) {
    val cache = ScrcpyStream.GopCache()
    val stats = ScrcpyStream.Stats()
    @Volatile var handshake: ScrcpyStream.Handshake? = null; private set
    @Volatile var error: String? = null; private set
    @Volatile var running = false; private set
    @Volatile private var closed = false
    private var dadb: Dadb? = null
    private var stream: AdbStream? = null
    private var thread: Thread? = null

    fun start() {
        running = true
        thread = Thread({ loop() }, "matchi-screen-video").apply { isDaemon = true; start() }
    }

    private fun loop() {
        try {
            val d = Dadb.create(AdbInstall.HOST, AdbInstall.PORT, AdbInstall.keys(dir))
            dadb = d
            if (closed) return
            val s = d.open(ScrcpyServer.socket(scid))
            stream = s
            val input = s.source.inputStream()
            handshake = ScrcpyStream.readHandshake(input)
            while (!closed) {
                val p = ScrcpyStream.readPacket(input) ?: break
                cache.add(p)
                stats.add(p, System.currentTimeMillis())
                sink?.invoke(p)
            }
        } catch (e: Exception) {
            if (!closed) { error = e.message ?: e.javaClass.simpleName; Quiet.note("ScreenVideoReader", e) }
        } finally {
            running = false
            release()
            if (!closed) try { onEnd?.invoke() } catch (e: Exception) { Quiet.note("ScreenVideoReader.onEnd", e) }
        }
    }

    private fun release() {
        try { stream?.close() } catch (e: Exception) { Quiet.note("ScreenVideoReader.stream", e) }
        try { dadb?.close() } catch (e: Exception) { Quiet.note("ScreenVideoReader.dadb", e) }
    }

    fun close() {
        closed = true
        release()
        thread?.interrupt()
    }
}
