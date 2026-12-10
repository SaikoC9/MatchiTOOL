package com.matchi.tool

import java.io.InputStream
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** What the browser reads: type (1 byte), pts in microseconds (8), length (4), payload. */
object VideoWire {
    const val HEARTBEAT = 0
    const val SIZE = 1
    const val CONFIG = 2
    const val KEY = 3
    const val DELTA = 4
    const val HEADER = 13

    fun msg(type: Int, ptsUs: Long, payload: ByteArray): ByteArray {
        val b = ByteArray(HEADER + payload.size)
        b[0] = type.toByte()
        for (i in 0 until 8) b[1 + i] = (ptsUs ushr (56 - 8 * i)).toByte()
        val n = payload.size
        b[9] = (n ushr 24).toByte(); b[10] = (n ushr 16).toByte(); b[11] = (n ushr 8).toByte(); b[12] = n.toByte()
        payload.copyInto(b, HEADER)
        return b
    }

    fun size(w: Int, h: Int): ByteArray = msg(SIZE, 0L, ByteBuffer.allocate(8).putInt(w).putInt(h).array())

    fun packet(p: ScrcpyStream.Packet.Media): ByteArray =
        msg(if (p.config) CONFIG else if (p.key) KEY else DELTA, p.ptsUs, p.data)

    val HEARTBEAT_MSG: ByteArray = msg(HEARTBEAT, 0L, ByteArray(0))
}

/**
 * One browser connection. The host offers every packet; the viewer reads the framed bytes.
 * A slow viewer is never queued without limit: past the limit its queue is dropped and it waits for the next key frame.
 */
class VideoViewer(
    val id: String,
    private val cache: ScrcpyStream.GopCache,
    private val valid: () -> Boolean,
    private val onClose: (VideoViewer) -> Unit,
    private val maxBytes: Int = 4_000_000,
    private val maxMessages: Int = 400,
    private val heartbeatMs: Long = 2_000L,
) : InputStream() {
    private val lock = ReentrantLock()
    private val cond = lock.newCondition()
    private val q = ArrayDeque<ByteArray>()
    private var qBytes = 0
    private var ready = false
    private var waitKey = false
    private var closed = false
    private var cur: ByteArray? = null
    private var pos = 0
    private var lastCheck = System.currentTimeMillis()
    @Volatile var resyncs = 0L; private set

    fun begin() = lock.withLock { tryInit() }

    private fun push(m: ByteArray) { q.addLast(m); qBytes += m.size; cond.signalAll() }

    private fun tryInit() {
        val s = cache.snapshot() ?: return
        push(VideoWire.size(s.width, s.height))
        push(VideoWire.packet(s.config))
        for (p in s.packets) push(VideoWire.packet(p))
        ready = true
        waitKey = false
    }

    fun offer(p: ScrcpyStream.Packet) = lock.withLock {
        if (closed) return@withLock
        if (!ready) {
            if (!waitKey || (p is ScrcpyStream.Packet.Media && p.key)) tryInit()
            return@withLock
        }
        if (p is ScrcpyStream.Packet.Session || (p is ScrcpyStream.Packet.Media && p.config)) {
            ready = false; waitKey = true
            return@withLock
        }
        push(VideoWire.packet(p as ScrcpyStream.Packet.Media))
        if (qBytes > maxBytes || q.size > maxMessages) {
            q.clear(); qBytes = 0
            ready = false; waitKey = true
            resyncs++
        }
    }

    override fun read(): Int {
        val b = ByteArray(1)
        val n = read(b, 0, 1)
        return if (n < 0) -1 else b[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        lock.withLock {
            while (true) {
                if (closed) return -1
                val c = cur
                if (c != null && pos < c.size) {
                    val n = minOf(len, c.size - pos)
                    System.arraycopy(c, pos, b, off, n)
                    pos += n
                    return n
                }
                cur = null
                val m = q.pollFirst()
                if (m != null) { qBytes -= m.size; cur = m; pos = 0; continue }
                val now = System.currentTimeMillis()
                if (now - lastCheck >= heartbeatMs) {
                    lastCheck = now
                    if (!valid()) return -1
                }
                val signalled = cond.await(heartbeatMs, TimeUnit.MILLISECONDS)
                if (!signalled && q.isEmpty() && !closed) { cur = VideoWire.HEARTBEAT_MSG; pos = 0 }
            }
        }
    }

    override fun available(): Int = lock.withLock { (cur?.let { it.size - pos } ?: 0) + qBytes }

    override fun close() {
        val first = lock.withLock {
            if (closed) false else { closed = true; q.clear(); qBytes = 0; cond.signalAll(); true }
        }
        if (first) onClose(this)
    }
}
