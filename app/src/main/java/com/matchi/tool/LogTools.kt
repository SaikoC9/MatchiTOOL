package com.matchi.tool

import android.app.ActivityManager
import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.Process as AndroidProcess
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

fun entryJson(e: CatchLog): JSONObject = JSONObject()
    .put("id", e.id).put("timestamp", e.timestamp).put("level", e.level)
    .put("function", e.function).put("message", e.message).put("session", e.session)
    .put("source", e.source)

class NoiseGate(private val perWindow: Int = 3, private val windowMs: Long = 2000L,
                private val emit: (String, String, String) -> Unit) {
    private class Slot(val level: String, val tag: String, val sample: String, var n: Int)

    companion object {
        @Volatile var keepEverything = false

        private val SILENT_TAGS = setOf("TrafficStats", "mali_gralloc")

        private val KERNEL_CHATTER = Regex(
            """^(?:\[\s*\d+\.\d+\]\s*)?(?:\[c\d+\]\s*)?(?:""" +
            """(?:sprd-wlan: |sc2355_\w+[:,])(?!.*(?i:disconn|fail|error|\berr\b|timeout))""" +
            """|\[SPRD_PDBG\]|sprd-mpm:|sprd-cpufreq|sprd_cpufreq_cooling:|sprd_wdt_fiq:|WCN (BASE|PCIE)|sipa_rm:|sipa_dele:|sipa \d+\.sipa:|sipa resume|sipa_eth: (dev |stop queue|wakeup queue)""" +
            """|sc27xx-fgu|charger-manager|healthd:|wlan0: sprd_cfg80211_get_station|bq2560x: set watchdog|systemserver cmd\d)""")

        private val POLLING_TAGS = setOf("PinModule", "PinApi", "EmptyModule", "PollingCommandProcessor", "DispatchModule",
            "MobilePhoneStateCache", "ThermalManager", "BatteryService", "ZteBatteryService", "ThermalHalWrapper", "UnisocWatchdog",
            "DeviceCommandProcesser", "DataUsageStats", "DataUsageManager", "keystore2")

        private val BENIGN = Regex(
            """sprd_wdt_fiq: sprd wdt load value|UnisocWatchdog|WDT_Monitor|UNISOCWATCHDOG_MESSAGE|can't find this type sensor|Failed to getCurrentTemperaturesWithType""" +
            """|No SAE PMK found|sipa_eth: fail to send, ret -115|succeeded to send cmd|Getting response size|Bluetooth service is null|Unable to start service Intent \{ act=EVENT_WIFI_STATION_CONNECTED|Calling a method in the system process without a qualified user""")

        fun levelFor(level: String, msg: String): String =
            if ((level == "ERROR" || level == "WARNING") && BENIGN.containsMatchIn(msg)) "INFO" else level

        fun kernelLevel(line: String, err: Regex, warn: Regex): String = when {
            BENIGN.containsMatchIn(line) -> "INFO"
            err.containsMatchIn(line) -> "ERROR"
            warn.containsMatchIn(line) -> "WARNING"
            else -> "INFO"
        }
    }

    private val slots = HashMap<String, Slot>()
    private val digits = Regex("\\d+")
    private var windowStart = 0L

    var stats: SourceCounters? = null

    fun allow(level: String, tag: String, msg: String): Boolean {
        if (keepEverything) { stats?.passed(); return true }
        val bare = tag.removePrefix("device/")
        if (bare in SILENT_TAGS && level != "ERROR") { stats?.dropped(); return false }
        if (bare in POLLING_TAGS && (level == "INFO" || level == "DEBUG")) { stats?.dropped(); return false }   // ZTE polling chatter, see POLLING_TAGS
        if (bare == "kernel" && level == "INFO" && KERNEL_CHATTER.containsMatchIn(msg)) { stats?.dropped(); return false }   // driver heartbeat spam
        if (bare == "tool" && msg.startsWith("type=1400 audit(") && "permissive=1" in msg) { stats?.dropped(); return false }   // permissive SELinux audit lines
        val now = System.currentTimeMillis()
        if (now - windowStart >= windowMs || slots.size > 500) { flush(); windowStart = now }
        val key = tag + "|" + digits.replace(msg, "#").take(160)
        val slot = slots.getOrPut(key) { Slot(level, tag, msg.take(160), 0) }
        slot.n++
        val allowed = slot.n <= perWindow
        if (allowed) stats?.passed() else stats?.collapsed()
        return allowed
    }

    fun flush() {
        for (slot in slots.values) {
            if (slot.n > perWindow) emit(slot.level, slot.tag, "(repeated ${slot.n - perWindow} more times, hidden) ${slot.sample}")
        }
        slots.clear()
    }
}

object DeviceLogs {
    private const val TAG = "MatchiDeviceLogs"
    private const val PREFS = "matchi_log_catcher"

    data class Settings(val logcat: Boolean, val dmesg: Boolean, val level: String, val keepAll: Boolean = false)

    private val gen = AtomicInteger()
    private val closers = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var running = false
    private var alive = 0   // capture threads of this generation, guarded by this object
    private const val TICK = "__MATCHI_TICK__"

    private val KERN_ERR = Regex("""(?i)\b(error|fail(ed|ure)?|panic|oops|fatal|segfault)\b""")
    private val KERN_WARN = Regex("""(?i)\b(warn(ing)?|timeout|timed out|retry)\b""")

    fun settings(ctx: Context): Settings {
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val level = (p.getString("device_level", "W") ?: "W").take(1).uppercase(Locale.US)
        val keep = p.getBoolean("keep_all", false)
        NoiseGate.keepEverything = keep
        return Settings(p.getBoolean("device_logcat", false), p.getBoolean("device_dmesg", false),
            if (level in listOf("V", "D", "I", "W", "E")) level else "W", keep)
    }

    fun isActive(): Boolean = running

    fun configure(ctx: Context, logcat: Boolean, dmesg: Boolean, level: String, keepAll: Boolean? = null) {
        val lvl = level.take(1).uppercase(Locale.US).let { if (it in listOf("V", "D", "I", "W", "E")) it else "W" }
        val ed = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("device_logcat", logcat).putBoolean("device_dmesg", dmesg).putString("device_level", lvl)
        if (keepAll != null) ed.putBoolean("keep_all", keepAll)
        ed.apply()
        NoiseGate.keepEverything = keepAll ?: NoiseGate.keepEverything
        if (LogCatcher.isRunning()) start(ctx) else stop()
    }

    @Synchronized fun start(ctx: Context) {
        stop()
        val st = settings(ctx)
        if (!st.logcat && !st.dmesg) return
        val app = ctx.applicationContext
        val g = gen.incrementAndGet()
        alive = (if (st.logcat) 1 else 0) + (if (st.dmesg) 1 else 0)
        running = true
        if (st.logcat) Thread({ runLogcat(app, g, st.level) }, "MatchiTOOL-DevLogcat").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        if (st.dmesg) Thread({ runDmesg(app, g) }, "MatchiTOOL-DevDmesg").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        LogCatcher.log("INFO", "DeviceLogs", "Device capture started (logcat=${st.logcat}, dmesg=${st.dmesg}, level=${st.level})")
    }

    @Synchronized fun stop() {
        gen.incrementAndGet()
        running = false
        closers.forEach { try { it() } catch (e: Exception) { Quiet.note("LogTools.stop", e) } }
        closers.clear()
    }

    private class Feed(val input: InputStream, val output: OutputStream, val close: () -> Unit)

    private fun suFeed(command: String): Feed {
        val p = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        return Feed(p.inputStream, p.outputStream) { p.destroy() }
    }

    // Advanced root: saikorootd gives each connection its own shell and ends it when the client hangs up.
    private fun socketFeed(ctx: Context, command: String): Feed {
        val socket = LocalSocket()
        // Shutdown first: close() alone does not wake a blocked read, so the daemon would not see the hang-up.
        val close: () -> Unit = {
            try { socket.shutdownInput(); socket.shutdownOutput() } catch (e: Exception) { Quiet.note("LogTools.socketFeed", e) }
            socket.close()
        }
        try {
            socket.connect(LocalSocketAddress(SaikoRoot.socketFile(ctx).absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            socket.outputStream.write((command + "\n").toByteArray(Charsets.UTF_8))
            socket.outputStream.flush()
            return Feed(socket.inputStream, socket.outputStream, close)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    // su first, then the Advanced socket. read() sets ran once the capture has really produced output.
    private fun capture(ctx: Context, g: Int, name: String, suCommand: String, socketCommand: String,
                        counters: SourceCounters, read: (Feed, AtomicBoolean) -> Unit) {
        val ran = AtomicBoolean()
        fun attempt(open: () -> Feed) {
            var feed: Feed? = null
            try {
                val f = open()
                feed = f
                closers.add(f.close)
                if (gen.get() == g) read(f, ran)
            } catch (e: Exception) {
                if (gen.get() == g) Log.w(TAG, "Device $name capture: ${e.message}")
            } finally {
                feed?.let {
                    try { it.close() } catch (e: Exception) { Quiet.note("LogTools.capture", e) }
                    closers.remove(it.close)
                }
            }
        }
        try {
            if (!RootShell.inMatchiUserMode()) attempt { suFeed(suCommand) }
            if (!ran.get() && gen.get() == g) {
                SaikoRoot.waitUntilActiveIfWanted(ctx, 15_000)
                if (gen.get() == g && SaikoRoot.isActive(ctx)) attempt { socketFeed(ctx, socketCommand) }
            }
        } finally {
            val current = synchronized(this) {
                if (gen.get() == g && --alive == 0) running = false
                gen.get() == g
            }
            if (current) {
                counters.gap()
                LogCatcher.log("WARNING", "DeviceLogs", if (ran.get()) "Device $name capture stopped"
                    else "Device $name capture could not start: it needs su or Advanced root")
            }
        }
    }

    private fun runLogcat(ctx: Context, g: Int, level: String) {
        val command = "logcat -v threadtime -T 1 '*:$level'"
        val myPid = AndroidProcess.myPid().toString()
        val gate = NoiseGate { l, t, m -> LogCatcher.log(l, t, m) }.also { it.stats = SourceStats.device }
        capture(ctx, g, "logcat", command, "exec $command 2>&1", SourceStats.device) { feed, ran ->
            var lines = 0
            feed.input.bufferedReader().useLines { seq ->
                for (line in seq) {
                    if (gen.get() != g || !LogCatcher.isRunning()) break
                    if (++lines > 1) ran.set(true)   // a refusal is a single line
                    SourceStats.device.seen()
                    val parsed = CaptureLines.parseDevice(line, myPid)
                    if (parsed == null) { SourceStats.device.dropped(); continue }
                    val tag = parsed.tag; val lvl = parsed.level; val msg = parsed.message
                    val shown = NoiseGate.levelFor(lvl, msg)
                    if (gate.allow(shown, "device/$tag", msg)) LogCatcher.log(shown, "device/$tag", msg)
                }
            }
        }
    }

    private fun runDmesg(ctx: Context, g: Int) {
        val command = "while read x; do dmesg 2>&1 | tail -n 200; echo $TICK; done"
        val kgate = NoiseGate { l, t, m -> LogCatcher.log(l, t, m) }.also { it.stats = SourceStats.kernel }
        capture(ctx, g, "kernel log", command, "$command; exit", SourceStats.kernel) { feed, ran ->
            val ticker = Thread({
                try { while (gen.get() == g) { feed.output.write(10); feed.output.flush(); Thread.sleep(4000) } } catch (e: Exception) { Quiet.note("LogTools.runDmesg", e) }
            }, "MatchiTOOL-DevDmesgTick").apply { isDaemon = true; start() }
            val seen = LinkedHashSet<String>()
            val batch = ArrayList<String>()
            var baseline = true
            try {
                feed.input.bufferedReader().useLines { seq ->
                    for (line in seq) {
                        if (gen.get() != g || !LogCatcher.isRunning()) break
                        if (line == TICK) {
                            ran.set(true)
                            for (l in batch) if (seen.add(l) && !baseline) { SourceStats.kernel.seen(); emitKernel(l, kgate) }
                            kgate.flush()
                            while (seen.size > 1000) { val iter = seen.iterator(); iter.next(); iter.remove() }
                            batch.clear()
                            baseline = false
                        } else if (line.isNotBlank()) batch.add(line)
                    }
                }
            } finally { ticker.interrupt() }
        }
    }

    private fun emitKernel(line: String, gate: NoiseGate) {
        val l = line.trim()
        val level = NoiseGate.kernelLevel(l, KERN_ERR, KERN_WARN)
        if (gate.allow(level, "kernel", l)) LogCatcher.log(level, "kernel", l)
    }
}

class LogStream private constructor() : InputStream() {
    companion object {
        private const val MAX_STREAMS = 3
        private const val MAX_LIFETIME_MS = 20L * 60L * 1000L
        private val openCount = AtomicInteger()

        fun acquire(since: Long): LogStream? {
            if (openCount.incrementAndGet() > MAX_STREAMS) { openCount.decrementAndGet(); return null }
            return LogStream().also { it.begin(since) }
        }
    }

    private val queue = LinkedBlockingQueue<ByteArray>(1500)
    private val born = System.currentTimeMillis()
    @Volatile private var closed = false
    @Volatile private var overflow = false
    private var cur = ByteArray(0)
    private var pos = 0
    private val listener: (CatchLog) -> Unit = { e -> if (!closed && !queue.offer(frame(e))) overflow = true }

    private fun frame(e: CatchLog): ByteArray = ("data: " + entryJson(e).toString() + "\n\n").toByteArray(Charsets.UTF_8)

    private fun begin(since: Long) {
        queue.offer(": connected\n\n".toByteArray(Charsets.UTF_8))
        LogCatcher.subscribe(listener)
        val snap = LogCatcher.snapshot()
        val from = if (since > (snap.lastOrNull()?.id ?: 0L)) {
            queue.offer("event: reset\ndata: 1\n\n".toByteArray(Charsets.UTF_8)); 0L
        } else since
        snap.filter { it.id > from }.forEach { if (!queue.offer(frame(it))) overflow = true }
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (true) {
            if (closed || System.currentTimeMillis() - born > MAX_LIFETIME_MS) return -1
            if (pos < cur.size) {
                val n = minOf(len, cur.size - pos)
                System.arraycopy(cur, pos, b, off, n)
                pos += n
                return n
            }
            val next = try { queue.poll(15, TimeUnit.SECONDS) } catch (_: InterruptedException) { closed = true; return -1 }
            cur = when {
                next != null -> next
                overflow -> { overflow = false; "event: lagged\ndata: 1\n\n".toByteArray(Charsets.UTF_8) }
                else -> ": ping\n\n".toByteArray(Charsets.UTF_8)
            }
            pos = 0
        }
    }

    override fun available(): Int = if (pos < cur.size) cur.size - pos else 0

    override fun close() {
        if (closed) return
        closed = true
        LogCatcher.unsubscribe(listener)
        openCount.decrementAndGet()
    }
}

object LogSearch {
    class Hit(val session: String, val line: Int, val text: String)

    class Result(val hits: List<Hit>, val scanned: Int, val truncated: Boolean, val error: String?, val busy: Boolean = false) {
        fun toJson(): JSONObject {
            val arr = JSONArray()
            hits.forEach { arr.put(JSONObject().put("session", it.session).put("line", it.line).put("text", it.text)) }
            return JSONObject().put("hits", arr).put("scanned", scanned).put("truncated", truncated)
                .put("error", error ?: JSONObject.NULL)
        }
    }

    private val gate = Semaphore(1)
    private const val BUDGET_NS = 8_000_000_000L

    private class Timeout : RuntimeException()

    private class Deadline(val until: Long) {
        var n = 0
        fun check() { if ((++n and 0x3ff) == 0 && System.nanoTime() > until) throw Timeout() }
    }

    private class Guarded(private val s: CharSequence, private val d: Deadline) : CharSequence {
        override val length: Int get() = s.length
        override fun get(index: Int): Char { d.check(); return s[index] }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = Guarded(s.subSequence(startIndex, endIndex), d)
        override fun toString(): String = s.toString()
    }

    private fun levelOf(line: String): String? {
        val a = line.indexOf(" [")
        if (a < 0) return null
        val b = line.indexOf(']', a + 2)
        return if (b > a + 2) line.substring(a + 2, b) else null
    }

    private fun matches(p: Pattern, line: String, d: Deadline): Boolean =
        try { p.matcher(Guarded(line, d)).find() } catch (_: StackOverflowError) { false }

    fun run(ctx: Context, q: String, regex: Boolean, level: String, from: String, until: String, limit: Int): Result {
        if (q.length > 200) return Result(emptyList(), 0, false, "Search text is limited to 200 characters")
        if (!gate.tryAcquire()) return Result(emptyList(), 0, false, "A search is already running; try again in a moment", busy = true)
        try {
            val pattern: Pattern? = if (regex && q.isNotEmpty()) {
                try { Pattern.compile(q, Pattern.CASE_INSENSITIVE) }
                catch (e: PatternSyntaxException) { return Result(emptyList(), 0, false, "Invalid regular expression: ${e.description}") }
            } else null
            val lv = level.uppercase(Locale.US).takeIf { it in listOf("ERROR", "WARNING", "INFO", "DEBUG") }
            val d = Deadline(System.nanoTime() + BUDGET_NS)
            val hits = ArrayList<Hit>()
            var scanned = 0
            var truncated = false
            outer@ for (file in LogCatcher.sessions(ctx)) {
                if (System.nanoTime() > d.until) { truncated = true; break }
                scanned++
                val reader = try { file.bufferedReader() } catch (_: IOException) { continue }
                try {
                    var n = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        n++
                        if (line.startsWith("#")) continue
                        if (lv != null && levelOf(line) != lv) continue
                        if (from.isNotEmpty() && line.take(from.length) < from) continue
                        if (until.isNotEmpty() && line.take(until.length) > until) continue
                        if (q.isNotEmpty()) {
                            val ok = if (pattern != null) matches(pattern, line, d) else line.contains(q, true)
                            if (!ok) continue
                        }
                        hits.add(Hit(file.name, n, line.take(600)))
                        if (hits.size >= limit) { truncated = true; break@outer }
                    }
                } catch (_: Timeout) {
                    truncated = true; break@outer
                } catch (_: IOException) {
                } finally {
                    try { reader.close() } catch (e: IOException) { Quiet.note("LogTools.run", e) }
                }
            }
            return Result(hits, scanned, truncated, null)
        } finally {
            gate.release()
        }
    }
}

object LogExport {
    private val busy = Semaphore(1)
    private const val MAX_BYTES = 64L * 1024L * 1024L

    class DeleteOnClose(private val file: File) : FilterInputStream(FileInputStream(file)) {
        override fun close() { try { super.close() } finally { file.delete() } }
    }

    fun build(ctx: Context, report: Boolean, rootOk: Boolean, bundle: Boolean = false, redact: Boolean = true): File? {
        if (!busy.tryAcquire()) return null
        var out: File? = null
        var tmp: File? = null
        try {
            val dir = File(ctx.cacheDir, "log_exports").apply { mkdirs() }
            dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000L }?.forEach { it.delete() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val prefix = if (bundle) "matchitool_bundle_" else if (report) "matchitool_report_" else "matchitool_sessions_"
            val zipFile = File(dir, prefix + stamp + ".zip")
            out = zipFile
            val red = if (redact) Redactor() else null
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { z ->
                fun put(name: String, text: String) {
                    z.putNextEntry(ZipEntry(name)); z.write((red?.text(text) ?: text).toByteArray(Charsets.UTF_8)); z.closeEntry()
                }
                fun putFile(name: String, file: File): Long {
                    z.putNextEntry(ZipEntry(name))
                    if (red == null) file.inputStream().use { it.copyTo(z) }
                    else file.bufferedReader(Charsets.UTF_8).use { r ->
                        val w = z.bufferedWriter(Charsets.UTF_8)
                        while (true) { val l = r.readLine() ?: break; w.write(red.line(l)); w.write("\n") }
                        w.flush()   // not closed: that would close the zip
                    }
                    z.closeEntry()
                    return file.length()
                }
                if (report || bundle) put("device.txt", deviceInfo(ctx, rootOk))
                put("recent_buffer.txt", LogCatcher.snapshot().joinToString("\n") { it.line() })
                var rootUsable = rootOk
                if (report || bundle) {
                    val r = if (rootOk) RootShell.run(ctx, BootUser.DMESG, 15_000) else null
                    if (r != null && !RootShell.matchiUserMode(r)) put("dmesg.txt", r.content)
                    else {
                        rootUsable = false
                        // rootOk means the caller passed the gate, which ADB output needs too.
                        val adb = if (rootOk && AdbFallback.ready(ctx.filesDir)) AdbFallback.logs(ctx.filesDir) else null
                        if (adb != null) put("logcat.txt", adb.first)
                        else if (rootOk) put("logcat.txt", AdbShell.NOT_READY + "\n")
                        put("dmesg.txt", adb?.second ?: UserShell.run(ctx.filesDir, BootUser.DMESG, 15_000).content)
                        put("boot_user.txt", UserShell.run(ctx.filesDir, BootUser.INFO, 15_000).content)
                    }
                }
                var total = 0L
                if (bundle && !rootUsable) put("BOOT_CAPTURE_SKIPPED.txt", BootUser.SKIPPED_NOTE + "\n")
                if (bundle && rootUsable) {
                    val t = File(ctx.cacheDir, "boot_export").also { tmp = it }
                    val uid = android.os.Process.myUid()
                    val cp = RootShell.run(ctx, "T='${t.absolutePath}'; rm -rf \"\$T\"; mkdir -p \"\$T\" && cp ${BootLogdModel.LOG_DIR}/* \"\$T\"/ 2>/dev/null; " +
                        "chown -R $uid:$uid \"\$T\" 2>/dev/null; chmod -R u+rwX,go-rwx \"\$T\" 2>/dev/null; restorecon -R \"\$T\" 2>/dev/null; echo COPIED", 60_000)
                    val files = t.listFiles()?.filter { it.isFile && BootLogdModel.isSafeFileName(it.name) }.orEmpty()
                        .sortedWith(compareBy({ BootLogdModel.bundleOrder(it.name) }, { BootLogdModel.rotationIndex(it.name) }))
                    if (!cp.content.contains("COPIED") || files.isEmpty())
                        put("BOOT_CAPTURE_MISSING.txt", "No boot capture files could be read (is boot capture turned on, and did root allow the copy?). ${cp.content.take(200)}")
                    var cut = false
                    for (f in files) {
                        if (total + f.length() > MAX_BYTES) { cut = true; break }
                        total += putFile("bootcapture/" + f.name, f)
                    }
                    if (cut) put("TRUNCATED_BOOTCAPTURE.txt", "Older boot capture parts were left out: the archive is limited to ${MAX_BYTES / (1024 * 1024)} MB.")
                }
                for (file in LogCatcher.sessions(ctx)) {
                    if (total + file.length() > MAX_BYTES) {
                        put("TRUNCATED.txt", "Older sessions were left out: the archive is limited to ${MAX_BYTES / (1024 * 1024)} MB.")
                        break
                    }
                    total += putFile("sessions/" + file.name, file)
                }
                z.putNextEntry(ZipEntry("REDACTION.txt"))
                z.write((if (red != null) "Private data was hidden in this archive (SMS text, phone numbers, IMEI/ICCID, passwords, tokens).\n" +
                    "The files on the device are unchanged. Rules lean towards hiding too much.\n\n" + red.summary() + "\n"
                else "NOT redacted: this archive holds the original text and can contain private data. Do not share it publicly.\n").toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            return zipFile
        } catch (e: Exception) {
            Log.e("MatchiLogExport", "Archive failed", e)
            try { out?.delete() } catch (e: Exception) { Quiet.note("LogTools.put", e) }
            return null
        } finally {
            try { tmp?.deleteRecursively() } catch (e: Exception) { Quiet.note("LogExport.tmp", e) }
            busy.release()
        }
    }

    private fun deviceInfo(ctx: Context, rootOk: Boolean): String {
        val sb = StringBuilder()
        fun line(k: String, v: Any?) { sb.append(k).append(": ").append(v).append('\n') }
        line("generated", SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date()))
        @Suppress("DEPRECATION")
        val pi = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0) } catch (_: Exception) { null }
        line("app version", pi?.versionName ?: "?")
        line("manufacturer / model", "${Build.MANUFACTURER} / ${Build.MODEL}")
        line("android", "${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT})")
        line("build", Build.DISPLAY)
        line("abi", Build.SUPPORTED_ABIS.joinToString(","))
        try {
            val mi = ActivityManager.MemoryInfo()
            (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
            line("memory", "${mi.availMem / (1024 * 1024)} MB free of ${mi.totalMem / (1024 * 1024)} MB, low=${mi.lowMemory}")
        } catch (e: Exception) { Quiet.note("LogTools.line", e) }
        line("app storage free", "${ctx.filesDir.usableSpace / (1024 * 1024)} MB")
        line("log session running", LogCatcher.isRunning())
        line("log disk writes dropped", LogCatcher.droppedWriteCount())
        val dev = DeviceLogs.settings(ctx)
        line("device capture", "logcat=${dev.logcat}, dmesg=${dev.dmesg}, level=${dev.level}, active=${DeviceLogs.isActive()}")
        if (rootOk) {
            try { val st = RootShell.status(ctx); line("root", "granted=${st.granted}, uid=${st.uid}, manager=${st.managerHint}") }
            catch (_: Exception) { line("root", "status check failed") }
        } else line("root", "not queried (HTTP needs confirmation, or the sign-in is too old); dmesg read as app user")
        return sb.toString()
    }
}
