package com.matchi.tool

import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal fun liveJsonString(s: String): String {
    val sb = StringBuilder(s.length + 2)
    sb.append('"')
    for (c in s) {
        if (c == '"') sb.append("\\\"")
        else if (c == '\\') sb.append("\\\\")
        else if (c < ' ' || c == '\u2028' || c == '\u2029') sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
        else sb.append(c)
    }
    return sb.append('"').toString()
}

class LiveFrameEncoder(private val fullEvery: Int = FULL_EVERY) {
    companion object {
        const val VERSION = 1
        const val FULL_EVERY = 30
    }

    private val sent = HashMap<String, String>()
    private var seq = 0L
    private var sinceFull = 0
    @Volatile private var needFull = true

    fun forceFull() { needFull = true }

    private fun num(d: Double): String = if (d.isNaN() || d.isInfinite()) "null" else d.toString()

    fun encode(snap: LiveSnapshot): String {
        val cur = LinkedHashMap<String, String>()
        val cpu = snap.cpuPct
        if (cpu != null) cur["c"] = num(cpu)
        for (c in snap.cores) cur["p" + c.id] = num(c.pct)
        for (f in snap.freqs) cur["f" + f.id] = "[" + (if (f.online) 1 else 0) + "," + f.curKhz + "," + f.maxKhz + "]"
        for (z in snap.zones) cur["z" + z.name] = num(z.celsius)
        val sys = snap.sys
        if (sys != null) {
            cur["s"] = "{\"l\":[" + num(sys.load1) + "," + num(sys.load5) + "," + num(sys.load15) + "],\"up\":" + num(sys.uptimeSec) +
                ",\"mt\":" + sys.memTotalKb + ",\"ma\":" + sys.memAvailKb + ",\"at\":" + (snap.sysAt ?: snap.at) + "}"
        }

        var full = needFull
        if (!full) { sinceFull++; if (sinceFull >= fullEvery) full = true }
        if (full) { needFull = false; sinceFull = 0; sent.clear() }

        var cpuJson: String? = null
        var sysJson: String? = null
        val pc = ArrayList<String>()
        val fq = ArrayList<String>()
        val tz = ArrayList<String>()
        for ((k, v) in cur) {
            if (!full && sent[k] == v) continue
            val id = k.substring(1)
            when (k[0]) {
                'c' -> cpuJson = v
                'p' -> pc.add("\"" + id + "\":" + v)
                'f' -> fq.add("\"" + id + "\":" + v)
                'z' -> tz.add(liveJsonString(id) + ":" + v)
                's' -> sysJson = v
            }
        }
        sent.putAll(cur)

        val sb = StringBuilder(320)
        sb.append("{\"v\":").append(VERSION).append(",\"seq\":").append(++seq).append(",\"t\":").append(snap.at).append(",\"full\":").append(full)
        if (cpuJson != null) sb.append(",\"cpu\":").append(cpuJson)
        if (full || pc.isNotEmpty()) sb.append(",\"pc\":{").append(pc.joinToString(",")).append('}')
        if (full || fq.isNotEmpty()) sb.append(",\"fq\":{").append(fq.joinToString(",")).append('}')
        if (full || tz.isNotEmpty()) sb.append(",\"tz\":{").append(tz.joinToString(",")).append('}')
        if (sysJson != null) sb.append(",\"sys\":").append(sysJson)
        return sb.append('}').toString()
    }
}

data class LiveTiming(
    val tickMs: Long = 1_000,
    val pingMs: Long = 15_000,
    val stallMs: Long = 10_000,
    val maxLifeMs: Long = 20L * 60L * 1000L,
    val allowedEveryMs: Long = 5_000,
    val graceMs: Long = 10_000,
    val cacheMaxMs: Long = 5_000
)

class LiveStream internal constructor(
    private val hub: LiveHub,
    private val allowed: () -> Boolean,
    private val note: () -> String,
    private val timing: LiveTiming,
    private val clock: () -> Long,
    internal val id: String = "",
    private val owner: String = ""
) : InputStream() {
    companion object {
        const val QUEUE = 8
        private val PING = ": ping\n\n".toByteArray(Charsets.UTF_8)
    }

    private val queue = LinkedBlockingQueue<ByteArray>(QUEUE)
    private val born = clock()
    private val released = AtomicBoolean(false)
    private val encoder = LiveFrameEncoder()
    private val encodeLock = Any()
    private var lastPushedAt = Long.MIN_VALUE
    @Volatile internal var visible = true
    @Volatile private var done = false
    @Volatile private var lastFrameAt = born
    private var unlisten: (() -> Unit)? = null
    private var cur = ByteArray(0)
    private var pos = 0
    private var ending = false
    @Volatile private var stale = false
    private var lastWriteAt = born
    private var lastAllowedAt = born

    init { queue.offer(": connected\n\n".toByteArray(Charsets.UTF_8)) }

    internal fun attach(sampler: LiveSampler) { unlisten = sampler.listen { snap -> onSnapshot(snap) } }

    /** Runs on the sampler's thread: short, never blocks. */
    private fun onSnapshot(snap: LiveSnapshot) = push(snap)

    private fun push(snap: LiveSnapshot) {
        if (done) return
        synchronized(encodeLock) {
            if (snap.at < lastPushedAt) return
            lastPushedAt = snap.at
            val bytes = ("data: " + encoder.encode(snap) + "\n\n").toByteArray(Charsets.UTF_8)
            lastFrameAt = clock()
            if (!queue.offer(bytes)) encoder.forceFull()
        }
    }

    internal fun replay(last: LiveSnapshot?, forceFull: Boolean = false) {
        if (last == null || clock() - last.at > timing.cacheMaxMs) return
        if (forceFull) encoder.forceFull()
        push(last)
    }

    internal fun setVisible(v: Boolean, last: LiveSnapshot?) {
        val was = visible
        visible = v
        if (v && !was) { lastFrameAt = clock(); stale = false; replay(last, true) }
    }

    internal fun ownedBy(token: String): Boolean =
        owner.isNotEmpty() && MessageDigest.isEqual(owner.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))

    private fun load(b: ByteArray) { cur = b; pos = 0; lastWriteAt = clock() }

    private fun endReason(now: Long): String? {
        if (now - born > timing.maxLifeMs) return "lifetime"
        if (now - lastAllowedAt >= timing.allowedEveryMs) {
            lastAllowedAt = now
            if (!allowed()) return "session"
        }
        return null
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (true) {
            if (pos < cur.size) {
                val n = minOf(len, cur.size - pos)
                System.arraycopy(cur, pos, b, off, n)
                pos += n
                return n
            }
            if (ending || done) return -1
            val why = endReason(clock())
            if (why != null) {
                ending = true
                load(("event: end\ndata: {\"reason\":\"" + why + "\"}\n\n").toByteArray(Charsets.UTF_8))
                continue
            }
            val next = try { queue.poll(timing.tickMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {
                done = true; Thread.currentThread().interrupt(); return -1
            }
            if (next != null) { stale = false; load(next); continue }
            val now = clock()
            if (!stale && visible && now - lastFrameAt > timing.stallMs) {
                stale = true
                load(("event: stale\ndata: {\"note\":" + liveJsonString(note().take(120)) + "}\n\n").toByteArray(Charsets.UTF_8))
            } else if (now - lastWriteAt >= timing.pingMs) load(PING)
        }
    }

    override fun available(): Int = if (pos < cur.size) cur.size - pos else 0

    override fun close() {
        done = true
        if (!released.compareAndSet(false, true)) return
        try { unlisten?.invoke() } catch (e: Exception) { Quiet.note("LiveStream.close", e) }
        hub.release(this)
    }
}

private val graceTimer: ScheduledExecutorService by lazy {
    Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "MatchiLiveGrace").apply { isDaemon = true } }
}

internal fun liveHubSchedule(ms: Long, task: () -> Unit): () -> Unit {
    val f = graceTimer.schedule(Runnable { task() }, ms, TimeUnit.MILLISECONDS)
    return { f.cancel(false) }
}

class LiveHub(
    private val sampler: LiveSampler,
    private val maxViewers: Int = MAX_VIEWERS,
    private val timing: LiveTiming = LiveTiming(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val schedule: (Long, () -> Unit) -> (() -> Unit) = ::liveHubSchedule
) {
    companion object { const val MAX_VIEWERS = 4 }

    private val lock = Any()
    private val streams = LinkedHashMap<String, LiveStream>()   // guarded by lock
    private val rnd = SecureRandom()
    private var cancelStop: (() -> Unit)? = null
    private var stopGen = 0

    fun viewers(): Int = synchronized(lock) { streams.size }

    fun watching(): Int = synchronized(lock) { streams.values.count { it.visible } }

    private fun newId(): String { val b = ByteArray(12); rnd.nextBytes(b); return b.joinToString("") { "%02x".format(it) } }

    fun open(allowed: () -> Boolean): LiveStream? = open(allowed, "")

    fun open(allowed: () -> Boolean, owner: String): LiveStream? {
        synchronized(lock) {
            if (streams.size >= maxViewers) return null
            var id = newId()
            while (streams.containsKey(id)) id = newId()
            val st = LiveStream(this, allowed, { sampler.lastNote() }, timing, clock, id, owner)
            st.replay(sampler.latest())
            st.attach(sampler)
            streams[id] = st
            refresh()
            return st
        }
    }

    fun setVisible(id: String, owner: String, visible: Boolean): Boolean {
        synchronized(lock) {
            val st = streams[id] ?: return false
            if (!st.ownedBy(owner)) return false
            st.setVisible(visible, sampler.latest())
            refresh()
            return true
        }
    }

    internal fun release(st: LiveStream) {
        synchronized(lock) {
            if (streams.remove(st.id) != null) refresh()
        }
    }

    fun engine(): String = sampler.engine()

    fun restartReader() {
        synchronized(lock) {
            if (!sampler.isRunning()) return
            sampler.stop()
            refresh()
        }
    }

    fun shutdown() {
        val all: List<LiveStream>
        synchronized(lock) { all = streams.values.toList(); cancelPendingStop() }
        for (st in all) st.close()
        synchronized(lock) { cancelPendingStop(); sampler.stop() }
    }

    private fun refresh() {
        if (streams.values.any { it.visible }) {
            cancelPendingStop()
            sampler.start()
        } else if (sampler.isRunning()) {
            if (timing.graceMs <= 0) { cancelPendingStop(); sampler.stop() }
            else if (cancelStop == null) {
                val gen = ++stopGen
                cancelStop = schedule(timing.graceMs) { graceOver(gen) }
            }
        }
    }

    private fun cancelPendingStop() {
        stopGen++
        val c = cancelStop; cancelStop = null
        try { c?.invoke() } catch (e: Exception) { Quiet.note("LiveHub.cancelStop", e) }
    }

    private fun graceOver(gen: Int) {
        synchronized(lock) {
            if (gen != stopGen || cancelStop == null) return
            cancelStop = null
            if (streams.values.none { it.visible }) sampler.stop()
        }
    }
}
