package com.matchi.tool

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

internal class WifiAutoPortImpl(private val ctx: Context) : WifiAutoPort {
    companion object {
        const val STATE_NAME = "wifi_auto_off"
        private const val SHELL_MS = 10_000L
        private const val RESCUE_MS = 45_000L
        private const val RESCUE_PAUSE_MS = 3_000L
    }

    private val stateFile: File get() = File(ctx.filesDir, STATE_NAME)
    private val stateTmp: File get() = File(ctx.filesDir, "$STATE_NAME.tmp")

    @Volatile var lastLink: TetherLink? = null; private set
    @Volatile var lastWifiOn: Boolean? = null; private set
    @Volatile var lastHolds: Boolean = false; private set
    /** Shown in the status line; null when nothing is wrong. */
    @Volatile var problem: String? = null; private set

    private var seenLink = TetherLink.UNKNOWN
    private var seenHolds: Boolean? = null

    fun refresh() {
        val holds = try { stateFile.exists() } catch (e: Exception) { null }
        seenHolds = holds
        holds?.let { lastHolds = it }
        val r = try { UserShell.run(ctx.filesDir, TetherState.READ_COMMAND, SHELL_MS) } catch (e: Exception) { ShellResult(false, "") }
        if (!r.success) { seenLink = TetherLink.UNKNOWN; lastLink = TetherLink.UNKNOWN; return }
        seenLink = TetherState.fromOutput(r.content)
        lastLink = seenLink
        if (seenLink == TetherLink.IDLE) problem = null
    }

    override fun link(): TetherLink = seenLink

    override fun wifiOn(): Boolean? = WifiSwitch.isOn(ctx).also { lastWifiOn = it }

    override fun hasState(): Boolean = seenHolds ?: lastHolds

    override fun writeState(): Boolean {
        val seen = WifiSwitch.read(ctx)
        val mode = WifiGoform.mode(seen)
        if (mode == "both" || mode == "other") {
            problem = "Wi-Fi is on both bands (or an unknown one): the router call cannot put that back, so Wi-Fi is left on"
            return false
        }
        val band = WifiGoform.bandOf(seen) ?: return false
        val ok = try {
            FileOutputStream(stateTmp).use { out -> out.write(WifiGoform.stateText(band).toByteArray(Charsets.UTF_8)); out.flush(); out.fd.sync() }
            stateTmp.renameTo(stateFile)
        } catch (e: Exception) { false }
        if (ok) { lastHolds = true; seenHolds = true; problem = null } else log("The state file could not be written, so Wi-Fi is left on")
        return ok
    }

    override fun clearState() {
        val ok = try { (!stateFile.exists() || stateFile.delete()) && (!stateTmp.exists() || stateTmp.delete()) } catch (e: Exception) { false }
        if (ok) { lastHolds = false; seenHolds = false } else log("The state file could not be removed")
    }

    override fun wifiOff(): Boolean = WifiSwitch.off(ctx).also { if (it) lastWifiOn = false }

    private fun savedBand(): String? {
        val text = try { if (stateFile.exists()) stateFile.readText(Charsets.UTF_8) else "" } catch (e: Exception) { return null }
        return WifiGoform.parseState(text) ?: run {
            log("The state file does not name a band; turning Wi-Fi on at 2.4 GHz")
            WifiGoform.BAND_24
        }
    }

    override fun wifiOnAgain(): Boolean {
        val band = savedBand() ?: return false
        return WifiSwitch.on(ctx, band).also { if (it) lastWifiOn = true }
    }

    override fun wifiRescue(): Boolean {
        val band = savedBand() ?: return false
        val end = System.currentTimeMillis() + RESCUE_MS
        var tries = 0
        while (true) {
            tries++
            if (WifiSwitch.on(ctx, band)) { lastWifiOn = true; log("Wi-Fi fallback: the router turned Wi-Fi on (try $tries)"); return true }
            if (System.currentTimeMillis() + RESCUE_PAUSE_MS >= end) break
            try { Thread.sleep(RESCUE_PAUSE_MS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return false }
        }
        log("Wi-Fi fallback: the router did not turn Wi-Fi on after $tries tries")
        return false
    }

    override fun log(message: String) { LogCatcher.log("WARNING", "WifiAuto", message); WifiAutoTrace.note(ctx, message) }
}

object WifiAutoLoop {
    private const val POLL_MS = 3_000L
    private const val FIRST_MS = 5_000L

    private class Seen(val link: TetherLink?, val wifiOn: Boolean?, val holds: Boolean, val problem: String?)

    private var exec: ScheduledExecutorService? = null
    private var port: WifiAutoPortImpl? = null
    private var watcher: WifiAutoWatcher? = null
    @Volatile private var enabled = false
    @Volatile private var appCtx: Context? = null
    @Volatile private var seen: Seen? = null
    private var lastTrace = ""

    /** What the Network window shows. */
    class Status(val enabled: Boolean, val passwordSaved: Boolean, val running: Boolean, val line: String)

    @Synchronized fun sync(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        enabled = Prefs.wifiAutoTether(c)
        if (exec != null) return
        val p = WifiAutoPortImpl(c)
        port = p
        watcher = WifiAutoWatcher(p, WifiAutoRules())
        seen = null
        val e = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "MatchiWifiAuto").apply { isDaemon = true } }
        exec = e
        e.scheduleWithFixedDelay({ tickSafely() }, FIRST_MS, POLL_MS, TimeUnit.MILLISECONDS)
    }

    /** The service stops: the loop ends, the state file stays. */
    @Synchronized fun shutdown() {
        try { exec?.shutdownNow() } catch (e: Exception) { Quiet.note("WifiAutoLoop.shutdown", e) }
        exec = null; port = null; watcher = null; seen = null
    }

    @Synchronized private fun stopIfIdle() {
        if (enabled) return
        try { exec?.shutdown() } catch (e: Exception) { Quiet.note("WifiAutoLoop.stopIfIdle", e) }
        exec = null; port = null; watcher = null
    }

    private fun tickSafely() {
        try { tick() } catch (e: Exception) { LogCatcher.log("WARNING", "WifiAuto", "Look failed: ${e.javaClass.simpleName}: ${e.message}") }
    }

    private fun tick() {
        val c = appCtx ?: return
        val p = port ?: return
        val w = watcher ?: return
        val on = enabled
        if (!WifiSwitch.ready(c)) {
            seen = Seen(null, null, p.lastHolds, null)
            if (!on) {
                p.refresh()
                if (p.lastHolds) LogCatcher.log("WARNING", "WifiAuto", "Switch is off and Wi-Fi may still be off from us, but the router password is not saved, so Wi-Fi cannot be turned back on")
                stopIfIdle()
            }
            return
        }
        p.refresh()
        val now = SystemClock.elapsedRealtime()
        val action = w.tick(now, now, on)
        if (action != WifiAutoAction.NONE) LogCatcher.log("INFO", "WifiAuto", "Action: $action (link=${p.lastLink}, wifiOn=${p.lastWifiOn})")
        val sig = "link=${p.lastLink} wifiOn=${p.lastWifiOn} holds=${p.lastHolds} switch=$on"
        if (action != WifiAutoAction.NONE || sig != lastTrace) { lastTrace = sig; WifiAutoTrace.note(c, "$sig action=$action") }
        seen = Seen(p.lastLink, p.lastWifiOn, p.lastHolds, p.problem)
        if (!on && !p.hasState()) stopIfIdle()
    }

    fun status(ctx: Context): Status {
        val c = ctx.applicationContext
        val on = Prefs.wifiAutoTether(c)
        val ready = WifiSwitch.ready(c)
        val s = seen
        val running = synchronized(this) { exec != null }
        val line = WifiAutoStatus.line(on, ready, s?.link, s?.wifiOn, s?.holds ?: false, SystemClock.elapsedRealtime(), s?.problem)
        return Status(on, ready, running, line)
    }
}
