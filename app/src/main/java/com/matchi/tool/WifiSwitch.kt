package com.matchi.tool

import android.content.Context

object WifiSwitch {
    private const val POLL_MS = 1_000L
    private const val WAIT_MS = 15_000L

    fun ready(ctx: Context): Boolean = Prefs.ztePass(ctx).isNotEmpty()

    @Volatile private var lastReadNote = ""

    fun read(ctx: Context): WifiGoform.Seen? = try {
        val seen = WifiGoform.seenFrom(ZteClient.call(ctx, "get", WifiGoform.readParams()))
        noteRead(ctx, if (seen == null) "Wi-Fi read: reply not understood" else "")
        seen
    } catch (e: Exception) {
        LogCatcher.log("WARNING", "WifiSwitch", "Wi-Fi read failed: ${e.message}")
        noteRead(ctx, "Wi-Fi read failed: ${e.message}")
        if (e.message?.contains("unreachable") == true) WifiAutoTrace.noteNet(ctx)   // why: the router's own network state
        null
    }

    private fun noteRead(ctx: Context, text: String) {
        if (text == lastReadNote) return
        lastReadNote = text
        WifiAutoTrace.note(ctx, if (text.isEmpty()) "Wi-Fi read ok again" else text)
    }

    fun isOn(ctx: Context): Boolean? = WifiGoform.isOn(read(ctx))

    fun band(ctx: Context): String? = WifiGoform.bandOf(read(ctx))

    /** Turn Wi-Fi off. True only when the read-back says it is off. */
    fun off(ctx: Context): Boolean = change(ctx, WifiGoform.OFF, WifiGoform.offParams())

    fun on(ctx: Context, band: String): Boolean {
        val params = WifiGoform.onParams(band) ?: run {
            LogCatcher.log("WARNING", "WifiSwitch", "Wi-Fi not turned on: unknown band")
            return false
        }
        return change(ctx, band, params)
    }

    private fun change(ctx: Context, want: String, params: Map<String, String>): Boolean {
        if (!ready(ctx)) {
            LogCatcher.log("WARNING", "WifiSwitch", "Wi-Fi not changed: the router password is not saved")
            return false
        }
        if (WifiGoform.reached(read(ctx), want)) return true   // already as wanted: send nothing
        try {
            ZteClient.call(ctx, "set", params, 1)
            WifiAutoTrace.note(ctx, "Wi-Fi set reply: ${ZteClient.lastInfo}")
        } catch (e: Exception) {
            LogCatcher.log("WARNING", "WifiSwitch", "Wi-Fi change to $want failed: ${e.message}")
            WifiAutoTrace.note(ctx, "Wi-Fi change to $want failed: ${e.javaClass.simpleName}")
            return false
        }
        WifiAutoTrace.note(ctx, "Wi-Fi change to $want sent")
        val end = System.currentTimeMillis() + WAIT_MS
        while (true) {
            try { Thread.sleep(POLL_MS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return false }
            if (WifiGoform.reached(read(ctx), want)) { WifiAutoTrace.note(ctx, "Wi-Fi change to $want confirmed"); return true }
            if (System.currentTimeMillis() >= end) break
        }
        LogCatcher.log("WARNING", "WifiSwitch", "Wi-Fi change to $want: the router did not report it within ${WAIT_MS / 1000} s")
        WifiAutoTrace.note(ctx, "Wi-Fi change to $want not confirmed within ${WAIT_MS / 1000} s")
        return false
    }
}
