package com.matchi.tool

import android.content.Context
import android.os.SystemClock
import java.io.File

internal object WifiAutoTrace {
    const val NAME = "wifi_auto.log"

    private fun file(ctx: Context) = File(ctx.filesDir, NAME)

    private fun write(ctx: Context, message: String) =
        TraceFile.append(file(ctx), TraceFile.line(System.currentTimeMillis(), SystemClock.elapsedRealtime() / 1000, message))

    fun note(ctx: Context, message: String) {
        try { write(ctx, TraceFile.clean(message)) } catch (e: Exception) { Quiet.note("WifiAutoTrace.note", e) }
    }

    @Volatile private var lastNetAt = 0L

    fun noteNet(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastNetAt < 20_000L) return
        lastNetAt = now
        val keep = "tr -cd 'A-Za-z0-9 .,:/_-'"
        val script = ("echo \"net: " +
            "br0=§(cat /sys/class/net/br0/operstate 2>&1 | $keep) " +
            "br0ip=§(ip -4 addr show br0 2>&1 | grep -o 'inet [0-9.]*' | tr ' ' = | tr '\\n' , | $keep) " +
            "ports=§(ls /sys/class/net/br0/brif 2>&1 | tr '\\n' , | $keep) " +
            "usb0=§(cat /sys/class/net/usb0/carrier 2>&1 | $keep) " +
            "wlan0=§(cat /sys/class/net/wlan0/operstate 2>&1 | $keep) " +
            "hostapd=§(getprop init.svc.hostapd | $keep) " +
            "route=§(ip route get 192.168.0.1 2>&1 | head -1 | $keep)\"").replace('§', '$')
        try {
            val r = UserShell.run(ctx.filesDir, script, 5_000L)
            if (r.content.isNotBlank()) write(ctx, TraceFile.clean(r.content.lines().first()))
        } catch (e: Exception) { Quiet.note("WifiAutoTrace.noteNet", e) }
    }
}
