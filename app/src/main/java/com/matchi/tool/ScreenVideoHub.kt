package com.matchi.tool

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** One scrcpy server and one reader, shared by every browser that watches the screen. */
object ScreenVideoHub {
    const val MAX_VIEWERS = 3
    const val IDLE_STOP_MS = 6_000L
    private const val TICK_MS = 3_000L
    private const val MAX_SIZE = 1920

    class Opened(val viewer: VideoViewer?, val error: String?, val tooMany: Boolean = false)

    private val lock = Any()
    private val viewers = CopyOnWriteArrayList<VideoViewer>()
    private val settings = ViewerLock()
    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "matchi-screen-video-hub").apply { isDaemon = true } }
    private var reader: ScreenVideoReader? = null
    private var stopJob: ScheduledFuture<*>? = null
    private var appCtx: Context? = null
    @Volatile private var lastError = ""
    @Volatile var fpsMode = "auto"; private set
    private val auto = FpsPolicy.Auto()
    private var serverFps = 0
    private var lastLag = 0L
    @Volatile private var lastTemp: Double? = null
    @Volatile private var lastNote = ""

    init {
        exec.scheduleWithFixedDelay({ tick() }, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS)
    }

    fun open(ctx: Context, viewerId: String, fps: String?, valid: () -> Boolean): Opened = synchronized(lock) {
        val app = ctx.applicationContext
        appCtx = app
        if (ScreenVideo.probing()) return@synchronized Opened(null, "A screen probe is running. Try again in a few seconds")
        if (viewers.size >= MAX_VIEWERS) return@synchronized Opened(null, "Too many screen viewers are open", tooMany = true)
        stopJob?.cancel(false); stopJob = null
        if (fps != null && fps in FpsPolicy.MODES && settings.mayChange(viewerId, System.currentTimeMillis())) fpsMode = fps
        val want = FpsPolicy.effective(fpsMode, auto.fps)
        val old = reader
        val rd: ScreenVideoReader
        if (old != null && old.running && want == serverFps) {
            rd = old
        } else {
            if (old != null) dropAll()
            val st = ScreenVideo.start(app, FpsPolicy.bitrate(want), want, MAX_SIZE)
            if (!st.ok) {
                lastError = st.message
                if (viewers.isEmpty()) scheduleStop()
                return@synchronized Opened(null, st.message)
            }
            lastError = ""
            serverFps = want
            rd = ScreenVideoReader(app.cacheDir, st.scid, { p -> dispatch(p) }, { ended() })
            reader = rd
            rd.start()
        }
        val v = VideoViewer(viewerId, rd.cache, valid, { removed(it) })
        viewers.add(v)
        v.begin()
        Opened(v, null)
    }

    private fun dropAll() {
        for (v in viewers) v.close()
        stopJob?.cancel(false); stopJob = null
        reader?.close(); reader = null
        appCtx?.let { ScreenVideo.stop(it) }
    }

    private fun tick() {
        try {
            val app = synchronized(lock) {
                val a = appCtx
                val r = reader
                if (a == null || r == null || !r.running || viewers.isEmpty()) null else a
            } ?: return
            val t = Thermal.read(app.cacheDir)
            lastTemp = t.c
            lastNote = t.note
            synchronized(lock) {
                val r = reader
                if (r == null || !r.running || viewers.isEmpty()) return
                val lag = viewers.sumOf { it.resyncs }
                val lagged = lag > lastLag
                lastLag = lag
                val a = auto.update(System.currentTimeMillis(), t.c, lagged)
                if (fpsMode == "auto" && a != serverFps) dropAll()
            }
        } catch (e: Exception) { Quiet.note("ScreenVideoHub.tick", e) }
    }

    private fun dispatch(p: ScrcpyStream.Packet) { for (v in viewers) v.offer(p) }

    private fun removed(v: VideoViewer) {
        viewers.remove(v)
        if (viewers.isEmpty()) {
            synchronized(lock) { if (viewers.isEmpty()) scheduleStop() }
        }
    }

    private fun scheduleStop() {
        stopJob?.cancel(false)
        stopJob = exec.schedule(Runnable { stopIfIdle() }, IDLE_STOP_MS, TimeUnit.MILLISECONDS)
    }

    private fun stopIfIdle() {
        synchronized(lock) {
            if (viewers.isNotEmpty()) return
            reader?.close()
            reader = null
            val app = appCtx
            if (app != null) ScreenVideo.stop(app)
        }
    }

    private fun ended() {
        exec.execute {
            synchronized(lock) {
                val r = reader
                if (r != null && !r.running) {
                    lastError = r.error ?: "The screen stream ended"
                    reader = null
                    for (v in viewers) v.close()
                    val app = appCtx
                    if (app != null) ScreenVideo.stop(app)
                }
            }
        }
    }

    fun shutdown(ctx: Context) {
        val had = synchronized(lock) {
            val was = reader != null || ScreenVideo.running() != null
            for (v in viewers) v.close()
            stopJob?.cancel(false); stopJob = null
            reader?.close(); reader = null
            was
        }
        if (had) ScreenVideo.stop(ctx.applicationContext)
    }

    fun active(): Boolean = synchronized(lock) { reader != null || viewers.isNotEmpty() }

    fun status(): JSONObject {
        val r = synchronized(lock) { reader }
        return JSONObject()
            .put("running", r != null && r.running)
            .put("viewers", viewers.size)
            .put("fps", fpsMode)
            .put("serverFps", serverFps)
            .put("autoFps", auto.fps)
            .put("tempC", lastTemp ?: JSONObject.NULL)
            .put("tempNote", lastNote)
            .put("startMs", ScreenVideo.lastStartMs())
            .put("width", r?.stats?.width ?: 0)
            .put("height", r?.stats?.height ?: 0)
            .put("lastError", lastError)
    }
}
