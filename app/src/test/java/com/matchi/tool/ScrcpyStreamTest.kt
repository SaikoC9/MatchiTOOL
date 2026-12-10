package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer

class ScrcpyStreamTest {
    private val CONFIG = 1L shl 62
    private val KEY = 1L shl 61

    private fun handshake(name: String = "[ZTE] ZTE F50", codec: Int = ScrcpyStream.CODEC_H264): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(0)
        val n = ByteArray(64); name.toByteArray().copyInto(n); o.write(n)
        o.write(ByteBuffer.allocate(4).putInt(codec).array())
        return o.toByteArray()
    }

    private fun media(ptsAndFlags: Long, data: ByteArray): ByteArray =
        ByteBuffer.allocate(12 + data.size).putLong(ptsAndFlags).putInt(data.size).put(data).array()

    private fun session(w: Int, h: Int, client: Boolean = false): ByteArray =
        ByteBuffer.allocate(12).putInt(Int.MIN_VALUE or (if (client) 1 else 0)).putInt(w).putInt(h).array()

    private fun media(key: Boolean, n: Int) = ScrcpyStream.Packet.Media(false, key, 0, ByteArray(n))

    @Test fun handshakeReadsNameAndCodec() {
        val h = ScrcpyStream.readHandshake(ByteArrayInputStream(handshake()))
        assertEquals("[ZTE] ZTE F50", h.deviceName)
        assertEquals(ScrcpyStream.CODEC_H264, h.codecId)
    }

    @Test fun handshakeRejectsOtherCodecsAndDisabledStreams() {
        for (c in listOf(0x68323635, 0, 1)) {
            try { ScrcpyStream.readHandshake(ByteArrayInputStream(handshake(codec = c))); fail("accepted $c") } catch (_: IOException) { }
        }
    }

    @Test fun handshakeRejectsAnEmptyStream() {
        try { ScrcpyStream.readHandshake(ByteArrayInputStream(ByteArray(0))); fail() } catch (_: IOException) { }
    }

    @Test fun sessionPacket() {
        val p = ScrcpyStream.readPacket(ByteArrayInputStream(session(480, 854, true))) as ScrcpyStream.Packet.Session
        assertEquals(480, p.width); assertEquals(854, p.height); assertTrue(p.clientResize)
        val q = ScrcpyStream.readPacket(ByteArrayInputStream(session(854, 480))) as ScrcpyStream.Packet.Session
        assertFalse(q.clientResize)
    }

    @Test fun configPacket() {
        val p = ScrcpyStream.readPacket(ByteArrayInputStream(media(CONFIG, byteArrayOf(1, 2, 3)))) as ScrcpyStream.Packet.Media
        assertTrue(p.config); assertFalse(p.key); assertEquals(0L, p.ptsUs)
        assertEquals(listOf<Byte>(1, 2, 3), p.data.toList())
    }

    @Test fun keyFrameAndPlainFrame() {
        val k = ScrcpyStream.readPacket(ByteArrayInputStream(media(KEY or 123456L, ByteArray(5)))) as ScrcpyStream.Packet.Media
        assertTrue(k.key); assertFalse(k.config); assertEquals(123456L, k.ptsUs)
        val f = ScrcpyStream.readPacket(ByteArrayInputStream(media(99L, ByteArray(2)))) as ScrcpyStream.Packet.Media
        assertFalse(f.key); assertEquals(99L, f.ptsUs)
    }

    @Test fun packetsFollowEachOtherAndTheStreamEndsCleanly() {
        val all = session(480, 854) + media(CONFIG, ByteArray(4)) + media(KEY or 1L, ByteArray(9)) + media(2L, ByteArray(3))
        val i = ByteArrayInputStream(all)
        assertTrue(ScrcpyStream.readPacket(i) is ScrcpyStream.Packet.Session)
        assertTrue((ScrcpyStream.readPacket(i) as ScrcpyStream.Packet.Media).config)
        assertTrue((ScrcpyStream.readPacket(i) as ScrcpyStream.Packet.Media).key)
        assertEquals(3, (ScrcpyStream.readPacket(i) as ScrcpyStream.Packet.Media).data.size)
        assertNull(ScrcpyStream.readPacket(i))
    }

    @Test fun aCutPacketIsAnError() {
        val full = media(KEY, ByteArray(10))
        try { ScrcpyStream.readPacket(ByteArrayInputStream(full.copyOf(full.size - 1))); fail() } catch (_: EOFException) { }
        try { ScrcpyStream.readPacket(ByteArrayInputStream(full.copyOf(5))); fail() } catch (_: EOFException) { }
    }

    @Test fun aHugeSizeIsRefused() {
        val h = ByteBuffer.allocate(12).putLong(KEY).putInt(ScrcpyStream.MAX_PACKET + 1).array()
        try { ScrcpyStream.readPacket(ByteArrayInputStream(h)); fail() } catch (_: IOException) { }
        val neg = ByteBuffer.allocate(12).putLong(KEY).putInt(-5).array()
        try { ScrcpyStream.readPacket(ByteArrayInputStream(neg)); fail() } catch (_: IOException) { }
    }

    @Test fun cacheNeedsSessionConfigAndKeyFrame() {
        val c = ScrcpyStream.GopCache()
        assertNull(c.snapshot())
        c.add(ScrcpyStream.Packet.Session(480, 854, false))
        c.add(ScrcpyStream.Packet.Media(true, false, 0, ByteArray(3)))
        assertNull(c.snapshot())
        c.add(media(false, 2))
        assertNull(c.snapshot())
        c.add(media(true, 10))
        val s = c.snapshot()
        assertNotNull(s)
        assertEquals(480, s!!.width); assertEquals(854, s.height); assertEquals(1, s.packets.size)
    }

    @Test fun cacheKeepsEverythingSinceTheLastKeyFrame() {
        val c = ScrcpyStream.GopCache()
        c.add(ScrcpyStream.Packet.Session(480, 854, false))
        c.add(ScrcpyStream.Packet.Media(true, false, 0, ByteArray(3)))
        c.add(media(true, 10)); c.add(media(false, 1)); c.add(media(false, 1))
        assertEquals(3, c.snapshot()!!.packets.size)
        c.add(media(true, 20))
        val s = c.snapshot()!!
        assertEquals(1, s.packets.size); assertEquals(20, s.packets[0].data.size); assertTrue(s.packets[0].key)
    }

    @Test fun aNewSessionOrConfigClearsTheCache() {
        val c = ScrcpyStream.GopCache()
        c.add(ScrcpyStream.Packet.Session(480, 854, false))
        c.add(ScrcpyStream.Packet.Media(true, false, 0, ByteArray(3)))
        c.add(media(true, 10))
        c.add(ScrcpyStream.Packet.Session(854, 480, false))
        assertNull(c.snapshot())
        c.add(ScrcpyStream.Packet.Media(true, false, 0, ByteArray(3)))
        c.add(media(true, 10))
        assertEquals(854, c.snapshot()!!.width)
        c.add(ScrcpyStream.Packet.Media(true, false, 0, ByteArray(4)))
        assertNull(c.snapshot())
    }

    @Test fun cacheDropsAGopThatGrowsTooBigAndWaitsForTheNextKeyFrame() {
        val c = ScrcpyStream.GopCache(maxPackets = 3, maxBytes = 100)
        c.add(ScrcpyStream.Packet.Session(480, 854, false))
        c.add(ScrcpyStream.Packet.Media(true, false, 0, ByteArray(3)))
        c.add(media(true, 10)); c.add(media(false, 1)); c.add(media(false, 1)); c.add(media(false, 1))
        assertNull(c.snapshot())
        c.add(media(false, 1))
        assertNull(c.snapshot())
        c.add(media(true, 10))
        assertNotNull(c.snapshot())
        val d = ScrcpyStream.GopCache(maxPackets = 50, maxBytes = 15)
        d.add(ScrcpyStream.Packet.Session(1, 1, false))
        d.add(ScrcpyStream.Packet.Media(true, false, 0, ByteArray(1)))
        d.add(media(true, 10)); d.add(media(false, 10))
        assertNull(d.snapshot())
    }

    @Test fun statsCountPacketsAndKeyInterval() {
        val s = ScrcpyStream.Stats()
        s.add(ScrcpyStream.Packet.Session(480, 854, false), 0)
        s.add(media(true, 10), 1000); s.add(media(false, 5), 1500); s.add(media(true, 10), 2000); s.add(media(true, 10), 3000)
        assertEquals(4, s.packets); assertEquals(35L, s.bytes); assertEquals(3, s.keyFrames)
        assertEquals(1L, s.sessions); assertEquals(480, s.width); assertEquals(854, s.height)
        assertEquals(1000L, s.keyIntervalMs())
        assertEquals(0L, ScrcpyStream.Stats().keyIntervalMs())
    }
}
