package com.matchi.tool

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** Reads the scrcpy 5.0.1 video socket: handshake, session packets and media packets. */
object ScrcpyStream {
    const val CODEC_H264 = 0x68323634
    const val NAME_LEN = 64
    const val MAX_PACKET = 8 * 1024 * 1024

    private const val FLAG_CONFIG = 1L shl 62
    private const val FLAG_KEY = 1L shl 61
    private const val PTS_MASK = (1L shl 61) - 1

    class Handshake(val deviceName: String, val codecId: Int)

    sealed class Packet {
        class Session(val width: Int, val height: Int, val clientResize: Boolean) : Packet()
        class Media(val config: Boolean, val key: Boolean, val ptsUs: Long, val data: ByteArray) : Packet()
    }

    private fun readFully(i: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = i.read(b, got, n - got)
            if (r < 0) throw EOFException("scrcpy stream ended in the middle of a packet")
            got += r
        }
        return b
    }

    private fun int(b: ByteArray, at: Int): Int =
        ((b[at].toInt() and 0xff) shl 24) or ((b[at + 1].toInt() and 0xff) shl 16) or ((b[at + 2].toInt() and 0xff) shl 8) or (b[at + 3].toInt() and 0xff)

    private fun long(b: ByteArray, at: Int): Long = (int(b, at).toLong() shl 32) or (int(b, at + 4).toLong() and 0xffffffffL)

    fun readHandshake(i: InputStream): Handshake {
        if (i.read() < 0) throw IOException("scrcpy closed the connection before it sent data")
        val nameBytes = readFully(i, NAME_LEN)
        var end = nameBytes.indexOf(0)
        if (end < 0) end = NAME_LEN
        val name = String(nameBytes, 0, end, Charsets.UTF_8)
        val codec = int(readFully(i, 4), 0)
        if (codec == 0 || codec == 1) throw IOException("scrcpy video stream is disabled (code $codec)")
        if (codec != CODEC_H264) throw IOException("scrcpy sent an unsupported codec 0x" + Integer.toHexString(codec))
        return Handshake(name, codec)
    }

    /** The next packet, or null when the stream ended cleanly between two packets. */
    fun readPacket(i: InputStream): Packet? {
        val first = i.read()
        if (first < 0) return null
        val h = ByteArray(12)
        h[0] = first.toByte()
        val rest = readFully(i, 11)
        System.arraycopy(rest, 0, h, 1, 11)
        if ((first and 0x80) != 0) {
            return Packet.Session(int(h, 4), int(h, 8), (int(h, 0) and 1) != 0)
        }
        val pf = long(h, 0)
        val size = int(h, 8)
        if (size < 0 || size > MAX_PACKET) throw IOException("scrcpy packet size $size is not valid")
        val data = readFully(i, size)
        val config = (pf and FLAG_CONFIG) != 0L
        return Packet.Media(config, !config && (pf and FLAG_KEY) != 0L, if (config) 0L else pf and PTS_MASK, data)
    }

    class Snapshot(val width: Int, val height: Int, val config: Packet.Media, val packets: List<Packet.Media>)

    /** The config packet and every packet since the last key frame, so a new viewer decodes at once. */
    class GopCache(private val maxPackets: Int = 180, private val maxBytes: Int = 3_000_000) {
        private var width = 0
        private var height = 0
        private var config: Packet.Media? = null
        private val gop = ArrayList<Packet.Media>()
        private var bytes = 0
        private var valid = false

        private fun reset() { gop.clear(); bytes = 0; valid = false }

        @Synchronized fun add(p: Packet) {
            when {
                p is Packet.Session -> { width = p.width; height = p.height; config = null; reset() }
                p is Packet.Media && p.config -> { config = p; reset() }
                p is Packet.Media && p.key -> { gop.clear(); gop.add(p); bytes = p.data.size; valid = true }
                p is Packet.Media && valid -> {
                    gop.add(p); bytes += p.data.size
                    if (gop.size > maxPackets || bytes > maxBytes) reset()
                }
            }
        }

        @Synchronized fun snapshot(): Snapshot? {
            val c = config ?: return null
            if (!valid || gop.isEmpty() || width <= 0 || height <= 0) return null
            return Snapshot(width, height, c, gop.toList())
        }
    }

    class Stats {
        var packets = 0L; private set
        var bytes = 0L; private set
        var keyFrames = 0L; private set
        var sessions = 0L; private set
        var width = 0; private set
        var height = 0; private set
        private var lastKeyAt = 0L
        private var keyGapSum = 0L
        private var keyGaps = 0L

        fun add(p: Packet, nowMs: Long) {
            when (p) {
                is Packet.Session -> { sessions++; width = p.width; height = p.height }
                is Packet.Media -> {
                    packets++; bytes += p.data.size
                    if (p.key) {
                        keyFrames++
                        if (lastKeyAt != 0L) { keyGapSum += nowMs - lastKeyAt; keyGaps++ }
                        lastKeyAt = nowMs
                    }
                }
            }
        }

        fun keyIntervalMs(): Long = if (keyGaps == 0L) 0L else keyGapSum / keyGaps
    }
}
