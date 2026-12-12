package com.matchi.tool

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.CopyOnWriteArrayList

data class CpuTimes(val total: Long, val idle: Long)

data class CoreFreq(val id: Int, val online: Boolean, val curKhz: Long, val maxKhz: Long)

data class ThermalZone(val name: String, val celsius: Double)

data class SysInfo(val load1: Double, val load5: Double, val load15: Double, val uptimeSec: Double, val memTotalKb: Long, val memAvailKb: Long)

data class CorePct(val id: Int, val pct: Double)

data class LiveLine(
    val cpu: CpuTimes?,
    val cores: Map<Int, CpuTimes>,
    val freqs: List<CoreFreq>,
    val zones: List<ThermalZone>,
    val sys: SysInfo?
)

data class LiveSnapshot(
    val at: Long,
    val cpuPct: Double?,
    val cores: List<CorePct>,
    val freqs: List<CoreFreq>,
    val zones: List<ThermalZone>,
    val sys: SysInfo?,
    val sysAt: Long?
)

object LiveScript {
    const val TAG = "@L1"
    const val SYS_EVERY = 5
    const val MAX_ROUNDS = 3600
    const val MAX_LINE = 8192            // a longer line is not ours
    internal const val DELIM = "MATCHI_LIVE_EOF"

    internal fun body(rounds: Int = MAX_ROUNDS, sleepSec: Int = 1): String = """
S=/sys/devices/system/cpu
p=7; [ -r §S/possible ] && read p < §S/possible
mx=§{p##*[-,]}
case §mx in ""|*[!0-9]*) mx=7;; esac
[ §mx -gt 15 ] && mx=15
r=0
while [ §r -lt @ROUNDS@ ]; do
  c=; while read l; do case "§l" in cpu*) c="§c;§l";; *) break;; esac; done < /proc/stat
  f=; n=0
  while [ §n -le §mx ]; do
    d=§S/cpu§n; o=1; q=0; m=0
    if [ ! -d §d ]; then o=0; else
      [ -r §d/online ] && read o < §d/online
      [ -r §d/cpufreq/cpuinfo_max_freq ] && read m < §d/cpufreq/cpuinfo_max_freq
      if [ "§o" = 1 ] && [ -r §d/cpufreq/scaling_cur_freq ]; then read q < §d/cpufreq/scaling_cur_freq; fi
    fi
    f="§f;§n §o §{q:-0} §{m:-0}"; n=§((n+1))
  done
  z=; i=0
  for t in /sys/class/thermal/thermal_zone*; do
    [ §i -ge 16 ] && break
    read v 2>/dev/null < §t/temp || continue
    read k 2>/dev/null < §t/type || k=
    case "§k" in ""|*[!A-Za-z0-9_.-]*) k=zone§i;; esac
    z="§z;§k=§v"; i=§((i+1))
  done
  s=
  if [ §((r % @SYS@)) -eq 0 ]; then
    read a b e x < /proc/loadavg
    read u x < /proc/uptime
    mt=0; ma=0
    while read k v w; do case §k in MemTotal:) mt=§v;; MemAvailable:) ma=§v; break;; esac; done < /proc/meminfo
    s="§a §b §e §u §mt §ma"
  fi
  echo "@L1|c:§c|f:§f|z:§z|s:§s" || exit 0
  r=§((r+1)); sleep @SLEEP@
done
""".trimStart('\n').replace("@ROUNDS@", rounds.toString()).replace("@SYS@", SYS_EVERY.toString()).replace("@SLEEP@", sleepSec.toString()).replace('§', '$')

    fun launch(rounds: Int = MAX_ROUNDS, sleepSec: Int = 1): String =
        "exec sh /dev/fd/3 </dev/null 3<<'$DELIM'\n" + body(rounds, sleepSec) + "$DELIM\n"

    private val ws = Regex("\\s+")

    private fun nums(s: String, min: Int): LongArray? {
        val p = s.trim().split(ws)
        if (p.size < min) return null
        val out = LongArray(p.size)
        for (i in p.indices) out[i] = p[i].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        return out
    }

    internal fun cpuTimes(row: String): CpuTimes? {
        val a = nums(row, 4) ?: return null
        var total = 0L
        for (i in 0 until minOf(8, a.size)) total += a[i]
        return CpuTimes(total, a[3] + (if (a.size > 4) a[4] else 0L))
    }

    fun parse(line: String): LiveLine? {
        if (line.length > MAX_LINE || !line.startsWith("$TAG|")) return null
        var cpu: CpuTimes? = null
        val cores = HashMap<Int, CpuTimes>()
        val freqs = ArrayList<CoreFreq>()
        val zones = ArrayList<ThermalZone>()
        var sys: SysInfo? = null
        for (sec in line.substring(TAG.length + 1).split('|')) {
            if (sec.length < 2 || sec[1] != ':') continue
            val items = sec.substring(2).split(';').filter { it.isNotBlank() }
            when (sec[0]) {
                'c' -> for (item in items) {
                    val t = item.trim()
                    val sp = t.indexOf(' ')
                    if (sp < 0 || !t.startsWith("cpu")) continue
                    val label = t.substring(0, sp)
                    val times = cpuTimes(t.substring(sp + 1)) ?: continue
                    if (label == "cpu") cpu = times else label.substring(3).toIntOrNull()?.let { id -> cores[id] = times }
                }
                'f' -> for (item in items) {
                    val a = nums(item, 4) ?: continue
                    if (a.size != 4 || a[0] > 255 || (a[1] != 0L && a[1] != 1L)) continue
                    freqs.add(CoreFreq(a[0].toInt(), a[1] == 1L, a[2], a[3]))
                }
                'z' -> for (item in items) {
                    val eq = item.lastIndexOf('=')
                    if (eq <= 0) continue
                    val raw = item.substring(eq + 1).trim().toLongOrNull() ?: continue
                    val c = if (raw > 1000) raw / 1000.0 else raw.toDouble()
                    if (c > 0.0 && c < 150.0) zones.add(ThermalZone(item.substring(0, eq).trim(), c))
                }
                's' -> sys = parseSys(sec.substring(2))
            }
        }
        if (cpu == null && cores.isEmpty() && freqs.isEmpty() && zones.isEmpty() && sys == null) return null
        return LiveLine(cpu, cores, freqs.sortedBy { it.id }, zones, sys)
    }

    private fun parseSys(s: String): SysInfo? {
        val p = s.trim().split(ws)
        if (p.size != 6) return null
        val l1 = p[0].toDoubleOrNull() ?: return null
        val l5 = p[1].toDoubleOrNull() ?: return null
        val l15 = p[2].toDoubleOrNull() ?: return null
        val up = p[3].toDoubleOrNull() ?: return null
        val mt = p[4].toLongOrNull() ?: return null
        val ma = p[5].toLongOrNull() ?: return null
        if (mt <= 0 || ma < 0 || up < 0 || l1 < 0 || l5 < 0 || l15 < 0) return null
        return SysInfo(l1, l5, l15, up, mt, ma)
    }

    fun pct(prev: CpuTimes?, cur: CpuTimes?): Double? {
        if (prev == null || cur == null || cur.total <= prev.total) return null
        val busy = (cur.total - prev.total) - (cur.idle - prev.idle)
        val v = Math.round(1000.0 * busy / (cur.total - prev.total)) / 10.0
        return v.coerceIn(0.0, 100.0)
    }

    internal fun snapshot(prev: LiveLine?, cur: LiveLine, lastSys: SysInfo?, lastSysAt: Long?, now: Long): LiveSnapshot {
        val sys = cur.sys ?: lastSys
        val sysAt = if (cur.sys != null) now else lastSysAt
        val cores = cur.cores.keys.sorted().mapNotNull { id -> pct(prev?.cores?.get(id), cur.cores[id])?.let { CorePct(id, it) } }
        return LiveSnapshot(now, pct(prev?.cpu, cur.cpu), cores, cur.freqs, cur.zones, sys, if (sys == null) null else sysAt)
    }
}

interface LiveShell {
    /** Next output line, or null when the reader has ended. Blocks. */
    fun readLine(): String?
    fun close()
    val engine: String get() = LiveEngine.ENGINE_SHELL
}

class LiveSampler(
    private val launch: () -> LiveShell,
    private val inUserMode: () -> Boolean = { false },
    private val onUserMode: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val delayMs: (Int) -> Long = { backoff(it) },
    private val safeLaunch: (() -> LiveShell)? = null,
    private val onFallback: (String) -> Unit = {}
) {
    companion object {
        fun backoff(failures: Int): Long = minOf(30_000L, 1_000L shl (failures.coerceIn(1, 6) - 1))

        fun forApp(): LiveSampler = LiveSampler(launch = { AppLiveShell() })

        fun forRoot(
            inUserMode: () -> Boolean,
            onUserMode: () -> Unit,
            binaryPath: () -> String? = { null },
            socketPath: () -> String? = { null },
            onFallback: (String) -> Unit = {}
        ): LiveSampler = LiveSampler(
            launch = { RootLiveShell.start(binaryPath(), socketPath()) },
            inUserMode = inUserMode,
            onUserMode = onUserMode,
            safeLaunch = { RootLiveShell.start(null, socketPath()) },
            onFallback = onFallback
        )
    }

    private val monitor = Object()
    private var generation = 0
    private var worker: Thread? = null  // guarded by monitor
    private var active: LiveShell? = null // guarded by monitor
    @Volatile private var latest: LiveSnapshot? = null
    @Volatile private var note: String = ""
    @Volatile private var engineName: String = LiveEngine.ENGINE_SHELL
    private val listeners = CopyOnWriteArrayList<(LiveSnapshot) -> Unit>()

    fun latest(): LiveSnapshot? = latest

    fun engine(): String = engineName

    fun lastNote(): String = note

    fun listen(l: (LiveSnapshot) -> Unit): () -> Unit { listeners.add(l); return { listeners.remove(l) } }

    fun isRunning(): Boolean = synchronized(monitor) { worker != null }

    /** Starts the reader. Does nothing if it is already running. */
    fun start() {
        synchronized(monitor) {
            if (worker != null) return
            val g = ++generation
            worker = Thread({ run(g) }, "MatchiLiveSampler").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        }
    }

    fun stop() {
        val t: Thread?
        val shell: LiveShell?
        synchronized(monitor) {
            generation++
            t = worker; worker = null
            shell = active; active = null
            monitor.notifyAll()
        }
        try { shell?.close() } catch (e: Exception) { Quiet.note("LiveSampler.stop", e) }
        if (t != null && t !== Thread.currentThread()) try { t.join(2_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    private fun current(g: Int) = synchronized(monitor) { generation == g }

    private fun pause(g: Int, ms: Long): Boolean {
        val end = System.nanoTime() + ms * 1_000_000L
        synchronized(monitor) {
            while (generation == g) {
                val left = (end - System.nanoTime()) / 1_000_000L
                if (left <= 0) return true
                try { monitor.wait(left) } catch (_: InterruptedException) { return false }
            }
        }
        return false
    }

    private fun run(g: Int) {
        var failures = 0
        var binaryBad = 0
        try {
            while (current(g)) {
                if (inUserMode()) { failures++; if (!pause(g, delayMs(failures))) return; continue }
                val safe = safeLaunch
                val shell = try {
                    if (safe != null && binaryBad >= LiveEngine.BINARY_TRIES) safe() else launch()
                } catch (e: Exception) {
                    if (e is IOException || e is SecurityException) onUserMode()
                    note = "start failed: " + (e.message ?: e.javaClass.simpleName).take(160)
                    failures++
                    if (!pause(g, delayMs(failures))) return
                    continue
                }
                val ok = synchronized(monitor) { if (generation == g) { active = shell; true } else false }
                if (!ok) { shell.close(); return }
                engineName = shell.engine
                val delivered = try { readLoop(shell, g) } finally {
                    synchronized(monitor) { if (active === shell) active = null }
                    try { shell.close() } catch (e: Exception) { Quiet.note("LiveSampler.close", e) }
                }
                if (delivered > 0) failures = 0 else failures++
                if (shell.engine == LiveEngine.ENGINE_BINARY) {
                    if (delivered > 0) binaryBad = 0
                    else if (++binaryBad == LiveEngine.BINARY_TRIES && safeLaunch != null) {
                        note = "matchi-sampler gave no readings " + LiveEngine.BINARY_TRIES + " times, using the shell loop"
                        onFallback(note + (lastOutput.let { if (it.isEmpty()) "" else " (last output: $it)" }))
                    }
                }
                if (!pause(g, delayMs(maxOf(failures, 1)))) return
            }
        } finally {
            synchronized(monitor) { if (generation == g) worker = null }
        }
    }

    private var lastOutput = ""

    private fun readLoop(shell: LiveShell, g: Int): Int {
        var prev: LiveLine? = null
        var sys: SysInfo? = null
        var sysAt: Long? = null
        var count = 0
        lastOutput = ""
        while (current(g)) {
            val line = (try { shell.readLine() } catch (e: IOException) { null }) ?: break
            val cur = LiveScript.parse(line)
            if (cur == null) {
                if (line.isNotBlank()) { note = line.take(200); lastOutput = note }
                continue
            }
            val snap = LiveScript.snapshot(prev, cur, sys, sysAt, now())
            prev = cur
            sys = snap.sys; sysAt = snap.sysAt
            count++
            if (!current(g)) break
            latest = snap
            for (l in listeners) try { l(snap) } catch (e: Exception) { Quiet.note("LiveSampler.listener", e) }
        }
        return count
    }
}

private class RootLiveShell(private val p: Process, override val engine: String = LiveEngine.ENGINE_SHELL) : LiveShell {
    private val reader = BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))
    @Volatile private var closed = false

    companion object {
        fun start(binary: String? = null, socketPath: String? = null): LiveShell {
            val run = binary?.let { LiveEngine.command(it) }
            // Root socket first: Magisk can reject su for the app uid while the app still has root
            // through the bootstrap socket (advanced root). If nothing listens, fall through to su.
            if (socketPath != null) {
                val engine = if (run != null) LiveEngine.ENGINE_BINARY else LiveEngine.ENGINE_SHELL
                try {
                    return SaikoRoot.openStream(socketPath, run ?: LiveScript.launch(), engine)
                } catch (e: IOException) {
                    Quiet.note("LiveSampler.socket", e)
                }
            }
            if (run != null) {
                val p = ProcessBuilder("su", "-c", run).redirectErrorStream(true).start()
                try { p.outputStream.close() } catch (e: IOException) {
                    try { p.destroy() } catch (x: Exception) { Quiet.note("LiveSampler.start", x) }
                    throw e
                }
                return RootLiveShell(p, LiveEngine.ENGINE_BINARY)
            }
            val p = ProcessBuilder("su", "-c", "sh").redirectErrorStream(true).start()
            try {
                p.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(LiveScript.launch()) }
            } catch (e: IOException) {
                try { p.destroy() } catch (x: Exception) { Quiet.note("LiveSampler.start", x) }
                throw e
            }
            return RootLiveShell(p)
        }
    }

    override fun readLine(): String? = if (closed) null else reader.readLine()

    override fun close() {
        if (closed) return
        closed = true
        try { p.inputStream.close() } catch (e: Exception) { Quiet.note("LiveSampler.close", e) }
        try { p.destroy() } catch (e: Exception) { Quiet.note("LiveSampler.close", e) }
    }
}
