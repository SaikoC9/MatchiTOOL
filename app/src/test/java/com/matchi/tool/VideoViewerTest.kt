package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

class VideoViewerTest {
    private class Msg(val type: Int, val pts: Long, val payload: ByteArray)

    private fun cfg(n: Int = 3) = ScrcpyStream.Packet.Media(true, false, 0, ByteArray(n) { 7 })
    private fun key(pts: Long, n: Int = 10) = ScrcpyStream.Packet.Media(false, true, pts, ByteArray(n) { 1 })
    private fun delta(pts: Long, n: Int = 5) = ScrcpyStream.Packet.Media(false, false, pts, ByteArray(n) { 2 })
    private fun session(w: Int = 480, h: Int = 854) = ScrcpyStream.Packet.Session(w, h, false)

    private fun fill(c: ScrcpyStream.GopCache, p: ScrcpyStream.Packet) = c.add(p)

    private fun readFully(i: InputStream, n: Int): ByteArray {
        val b = ByteArray(n); var got = 0
        while (got < n) { val r = i.read(b, got, n - got); if (r < 0) throw AssertionError("stream ended"); got += r }
        return b
    }

    private fun next(i: InputStream): Msg {
        val h = readFully(i, VideoWire.HEADER)
        var pts = 0L
        for (k in 1..8) pts = (pts shl 8) or (h[k].toLong() and 0xff)
        val len = ((h[9].toInt() and 0xff) shl 24) or ((h[10].toInt() and 0xff) shl 16) or ((h[11].toInt() and 0xff) shl 8) or (h[12].toInt() and 0xff)
        return Msg(h[0].toInt(), pts, readFully(i, len))
    }

    private fun viewer(c: ScrcpyStream.GopCache, valid: () -> Boolean = { true }, closed: AtomicInteger = AtomicInteger(),
                       maxBytes: Int = 4_000_000, maxMessages: Int = 400, heartbeatMs: Long = 2_000L) =
        VideoViewer("v", c, valid, { closed.incrementAndGet() }, maxBytes, maxMessages, heartbeatMs)

    @Test fun wireFraming() {
        val m = VideoWire.msg(VideoWire.KEY, 0x0102030405L, byteArrayOf(9, 8, 7))
        assertEquals(VideoWire.HEADER + 3, m.size)
        assertEquals(VideoWire.KEY.toByte(), m[0])
        assertEquals(0x05.toByte(), m[8]); assertEquals(0x01.toByte(), m[4])
        assertEquals(3.toByte(), m[12])
        val s = VideoWire.size(480, 854)
        assertEquals(VideoWire.HEADER + 8, s.size)
        assertEquals(VideoWire.SIZE.toByte(), s[0])
    }

    @Test fun aNewViewerGetsSizeConfigAndTheCachedGroup() {
        val c = ScrcpyStream.GopCache()
        fill(c, session()); fill(c, cfg()); fill(c, key(100)); fill(c, delta(200))
        val v = viewer(c); v.begin()
        val a = next(v); assertEquals(VideoWire.SIZE, a.type); assertEquals(480, a.payload[2].toInt() * 256 + (a.payload[3].toInt() and 0xff))
        assertEquals(VideoWire.CONFIG, next(v).type)
        val k = next(v); assertEquals(VideoWire.KEY, k.type); assertEquals(100L, k.pts)
        val d = next(v); assertEquals(VideoWire.DELTA, d.type); assertEquals(200L, d.pts)
    }

    @Test fun aViewerThatJoinsBeforeAnyKeyFrameStartsAtTheFirstOne() {
        val c = ScrcpyStream.GopCache()
        val v = viewer(c); v.begin()
        for (p in listOf(session(), cfg(), delta(1))) { fill(c, p); v.offer(p) }
        assertEquals(0, v.available())
        val k = key(50); fill(c, k); v.offer(k)
        assertEquals(VideoWire.SIZE, next(v).type)
        assertEquals(VideoWire.CONFIG, next(v).type)
        assertEquals(50L, next(v).pts)
        val d = delta(60); fill(c, d); v.offer(d)
        assertEquals(VideoWire.DELTA, next(v).type)
    }

    @Test fun aSlowViewerIsDroppedToTheNextKeyFrameAndNeverQueued() {
        val c = ScrcpyStream.GopCache()
        fill(c, session()); fill(c, cfg()); fill(c, key(1))
        val v = viewer(c, maxBytes = 60, maxMessages = 400); v.begin()
        for (i in 2..10) { val d = delta(i.toLong(), 10); fill(c, d); v.offer(d) }
        assertEquals(1L, v.resyncs)
        assertEquals(0, v.available())
        val d = delta(11); fill(c, d); v.offer(d)
        assertEquals(0, v.available())
        val k = key(12); fill(c, k); v.offer(k)
        assertEquals(VideoWire.SIZE, next(v).type)
        assertEquals(VideoWire.CONFIG, next(v).type)
        val kk = next(v); assertEquals(VideoWire.KEY, kk.type); assertEquals(12L, kk.pts)
    }

    @Test fun theMessageCountAlsoLimitsTheQueue() {
        val c = ScrcpyStream.GopCache()
        fill(c, session()); fill(c, cfg()); fill(c, key(1))
        val v = viewer(c, maxMessages = 3); v.begin()
        for (i in 2..6) { val d = delta(i.toLong(), 1); fill(c, d); v.offer(d) }
        assertTrue(v.resyncs >= 1L)
    }

    @Test fun aNewSessionRestartsTheViewerAtTheNextKeyFrame() {
        val c = ScrcpyStream.GopCache()
        fill(c, session()); fill(c, cfg()); fill(c, key(1))
        val v = viewer(c); v.begin()
        repeat(3) { next(v) }
        for (p in listOf(session(854, 480), cfg(4))) { fill(c, p); v.offer(p) }
        assertEquals(0, v.available())
        val k = key(9); fill(c, k); v.offer(k)
        val s = next(v); assertEquals(VideoWire.SIZE, s.type)
        assertEquals(854, (s.payload[2].toInt() and 0xff) * 256 + (s.payload[3].toInt() and 0xff))
        assertEquals(VideoWire.CONFIG, next(v).type)
        assertEquals(VideoWire.KEY, next(v).type)
    }

    @Test fun anIdleViewerGetsAHeartbeat() {
        val c = ScrcpyStream.GopCache()
        val v = viewer(c, heartbeatMs = 20)
        val m = next(v)
        assertEquals(VideoWire.HEARTBEAT, m.type)
        assertEquals(0, m.payload.size)
    }

    @Test fun theStreamEndsWhenTheSessionIsNoLongerValid() {
        val c = ScrcpyStream.GopCache()
        val ok = java.util.concurrent.atomic.AtomicBoolean(true)
        val v = viewer(c, valid = { ok.get() }, heartbeatMs = 20)
        assertEquals(VideoWire.HEARTBEAT, next(v).type)
        ok.set(false)
        var ended = false
        for (i in 0 until 50) { if (v.read(ByteArray(64), 0, 64) < 0) { ended = true; break } }
        assertTrue(ended)
    }

    @Test fun closeWorksOnceAndEndsTheStream() {
        val c = ScrcpyStream.GopCache()
        val n = AtomicInteger()
        val v = viewer(c, closed = n)
        v.close(); v.close()
        assertEquals(1, n.get())
        assertEquals(-1, v.read(ByteArray(8), 0, 8))
        v.offer(session())
        assertFalse(v.available() > 0)
    }

    @Test fun twoViewersDoNotShareAQueue() {
        val c = ScrcpyStream.GopCache()
        fill(c, session()); fill(c, cfg()); fill(c, key(1))
        val a = viewer(c); val b = viewer(c); a.begin(); b.begin()
        repeat(3) { next(a) }
        assertEquals(3 * VideoWire.HEADER + 8 + 3 + 10, b.available())
    }
}
