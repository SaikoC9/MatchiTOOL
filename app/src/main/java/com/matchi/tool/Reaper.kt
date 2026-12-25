package com.matchi.tool

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

object Reaper {
    private const val TAG = "Reaper"
    private const val PREFS = "matchi_reaper"
    private const val KEY_ENABLED = "enabled"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun bundledScript(ctx: Context): String = ctx.assets.open("bin/matchi_reaper.sh").bufferedReader().use { it.readText() }

    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, true)

    @Synchronized
    fun install(ctx: Context): JSONObject {
        val cmd = ReaperModel.installCommand(bundledScript(ctx))
            ?: return JSONObject().put("ok", false).put("error", "Bundled reaper script is invalid")
        val r = RootShell.run(ctx, cmd, 40_000)
        val ok = r.success && r.content.contains("INSTALLED=1")
        val running = ok && r.content.contains("RUNNING=1")
        LogCatcher.log(if (ok && running) "INFO" else "WARNING", TAG, "Reaper install: ${if (ok) "done" else "failed"}; running=$running")
        val res = JSONObject().put("ok", ok).put("running", running).put("output", r.content.take(600))
        if (!ok) res.put("error", r.content.lineSequence().firstOrNull { it.startsWith("ERROR=") }?.removePrefix("ERROR=") ?: "Install failed: ${r.content.take(200)}")
        else if (!running) res.put("error", "Installed, but the watcher did not start")
        if (ok) scheduleSnapshot(ctx, force = true)
        return res
    }

    @Synchronized
    fun remove(ctx: Context): JSONObject {
        val r = RootShell.run(ctx, ReaperModel.removeCommand(), 20_000)
        val ok = r.success && r.content.contains("REMOVED=1")
        LogCatcher.log("INFO", TAG, "Reaper removed: $ok")
        if (ok) lastWritten = null
        return JSONObject().put("ok", ok).put("error", if (ok) JSONObject.NULL else r.content.take(200))
    }

    @Synchronized
    fun setEnabled(ctx: Context, on: Boolean): JSONObject {
        val res = if (on) install(ctx) else remove(ctx)
        if (res.optBoolean("ok")) {
            prefs(ctx).edit().putBoolean(KEY_ENABLED, on).apply()
            if (on) scheduleSnapshot(ctx, force = true)
        }
        return res.put("enabled", enabled(ctx))
    }

    fun status(ctx: Context): JSONObject {
        val bundled = ReaperModel.scriptVersion(bundledScript(ctx))
        val r = RootShell.run(ctx, ReaperModel.statusCommand(), 15_000)
        val s = ReaperModel.parseStatus(r.content)
        val outdated = s.installed && ReaperModel.needsReinstall(s.version, bundled)
        val j = JSONObject().put("ok", r.success).put("enabled", enabled(ctx))
            .put("installed", s.installed).put("installedVersion", s.version ?: JSONObject.NULL)
            .put("bundledVersion", bundled ?: JSONObject.NULL).put("outdated", outdated)
            .put("running", s.running).put("stub", s.stub).put("stubCurrent", ReaperModel.stubCurrent(s.stubVersion))
        if (!r.success) j.put("error", r.content.take(200))
        return j
    }

    @Synchronized
    fun ensureCurrent(ctx: Context): Boolean {
        if (!enabled(ctx)) return true
        return try {
            val st = status(ctx)
            if (!st.optBoolean("ok")) return false
            val needs = !st.optBoolean("installed") || st.optBoolean("outdated") || !st.optBoolean("running") || !st.optBoolean("stub") || !st.optBoolean("stubCurrent")
            if (!needs) { scheduleSnapshot(ctx); return true }
            val r = install(ctx)
            LogCatcher.log("INFO", TAG, "Reaper refreshed (installed=${st.optBoolean("installed")}, outdated=${st.optBoolean("outdated")}, running=${st.optBoolean("running")}, stub=${st.optBoolean("stub")}): ok=${r.optBoolean("ok")}")
            r.optBoolean("ok") && r.optBoolean("running")
        } catch (e: Exception) { LogCatcher.log("WARNING", TAG, "Reaper check failed: ${e.message}"); false }
    }

    private const val SNAP_DELAY_S = 5L
    private const val SNAP_RETRY_S = 60L
    private const val SNAP_MAX_TRIES = 5

    @Volatile private var snapshotSource: (() -> SnapBuild)? = null
    @Volatile private var lastWritten: String? = null
    @Volatile private var snapTries = 0
    @Volatile private var snapUserNoted = false
    @Volatile private var snapRepairTried = false
    private val snapLock = Any()
    private var snapPending: ScheduledFuture<*>? = null
    private val snapExec by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "reaper-snapshot").apply { isDaemon = true } } }

    internal fun bindSnapshotSource(source: () -> SnapBuild) { snapshotSource = source }

    fun scheduleSnapshot(ctx: Context, force: Boolean = false, delaySec: Long = SNAP_DELAY_S) {
        if (!enabled(ctx) || snapshotSource == null) return
        val app = ctx.applicationContext
        synchronized(snapLock) {
            if (force) { lastWritten = null; snapTries = 0 }
            snapPending?.cancel(false)
            snapPending = snapExec.schedule({ runSnapshot(app) }, delaySec, TimeUnit.SECONDS)
        }
    }

    private fun runSnapshot(ctx: Context) {
        try {
            if (!enabled(ctx)) return
            val build = snapshotSource?.invoke() ?: return
            if (build.hash == lastWritten) return
            val cmd = ReaperModel.snapshotCommand(build.snap, build.manifest)
            if (cmd == null) { LogCatcher.log("WARNING", TAG, "Plugin snapshot not written: the text cannot be carried safely"); return }
            val r = RootShell.run(ctx, cmd, 20_000)
            if (r.success && r.content.contains("SNAPSHOT=1")) {
                lastWritten = build.hash; snapTries = 0; snapUserNoted = false; snapRepairTried = false
                LogCatcher.log("INFO", TAG, "Plugin snapshot written (${build.summary()})")
                return
            }
            if (RootShell.matchiUserMode(r)) {
                if (!snapUserNoted) { snapUserNoted = true; LogCatcher.log("INFO", TAG, "Plugin snapshot: skipped (app user)") }
                return
            }
            val why = r.content.lineSequence().firstOrNull { it.startsWith("ERROR=") }?.removePrefix("ERROR=") ?: r.content.take(120)
            if (why == "reaper folder is missing" && !snapRepairTried) {
                snapRepairTried = true
                if (ensureCurrent(ctx)) return // install() schedules a new snapshot
            }
            LogCatcher.log("WARNING", TAG, "Plugin snapshot not written: $why")
            if (++snapTries < SNAP_MAX_TRIES) scheduleSnapshot(ctx, delaySec = SNAP_RETRY_S)
        } catch (e: Exception) { LogCatcher.log("WARNING", TAG, "Plugin snapshot failed: ${e.message}") }
    }
}
