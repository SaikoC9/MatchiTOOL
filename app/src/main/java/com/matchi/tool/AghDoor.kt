package com.matchi.tool

import android.content.Context

object AghDoor {
    const val CHAIN = "AGH_UI"
    const val DOOR_MS = 30L * 60 * 1000
    private const val SWEEP_MS = 10_000L

    private class Door(val ip: String, val token: String, var until: Long)
    private val doors = LinkedHashMap<String, Door>()
    private var sweeper: Thread? = null
    private val rules = Any()   // one firewall change at a time

    internal fun cleanIp(raw: String?): String? {
        val x = (raw ?: "").trim().substringBefore('%').lowercase().removePrefix("::ffff:")
        val m = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(x)
        if (m != null) return if (m.groupValues.drop(1).all { it.toInt() in 0..255 }) x else null
        return if (x.contains(':') && Regex("^[0-9a-f:]{2,39}$").matches(x)) x else null
    }

    private fun tool(ip: String) = if (ip.contains(':')) "ip6tables" else "iptables"

    internal fun openScript(ip: String): String {
        val t = tool(ip)
        return "$t -w 5 -S $CHAIN >/dev/null 2>&1 || { echo NOCHAIN; exit 1; }\n" +
            "$t -w 5 -C $CHAIN -s $ip -j ACCEPT 2>/dev/null || $t -w 5 -I $CHAIN 1 -s $ip -j ACCEPT || { echo FAIL; exit 1; }\necho OK"
    }

    internal fun closeScript(ip: String): String {
        val t = tool(ip)
        return "i=0; while [ \$i -lt 5 ] && $t -w 5 -D $CHAIN -s $ip -j ACCEPT 2>/dev/null; do i=\$((i+1)); done; $t -w 5 -C $CHAIN -s $ip -j ACCEPT 2>/dev/null && { echo FAIL; exit 1; }; echo OK"
    }

    internal fun resetScript(): String = "for t in iptables ip6tables; do\n" +
        "  command -v \$t >/dev/null 2>&1 || continue\n" +
        "  \$t -w 5 -S $CHAIN >/dev/null 2>&1 || continue\n" +
        "  \$t -w 5 -F $CHAIN; \$t -w 5 -A $CHAIN -i lo -j RETURN; \$t -w 5 -A $CHAIN -j DROP\n" +
        "done\necho OK"

    fun open(ctx: Context, rawIp: String?, token: String?): String? {
        val ip = cleanIp(rawIp) ?: return "not a usable client address"
        if (token.isNullOrEmpty()) return "no session"
        synchronized(rules) {
            val r = RootShell.run(ctx, openScript(ip), 10_000)
            if (!r.content.contains("OK")) {
                return if (r.content.contains("NOCHAIN")) "port 3000 is not protected yet (turn the AdGuard Home web page on LAN off and on again in the plugin)" else "the firewall refused the rule"
            }
            synchronized(doors) { doors[ip] = Door(ip, token, System.currentTimeMillis() + DOOR_MS) }
        }
        startSweeper(ctx.applicationContext)
        return null
    }

    fun close(ctx: Context, rawIp: String?) {
        val ip = cleanIp(rawIp) ?: return
        synchronized(rules) { drop(ctx, ip) }
    }

    private fun drop(ctx: Context, ip: String) {
        val closed = try { RootShell.run(ctx, closeScript(ip), 10_000).content.contains("OK") } catch (e: Exception) { Quiet.note("AghDoor.close", e); false }
        if (closed) synchronized(doors) { doors.remove(ip) }
    }

    private fun dead(ctx: Context, door: Door) =
        System.currentTimeMillis() > door.until || !Sessions.validate(ctx, door.token, touch = false)

    fun sweep(ctx: Context) {
        val all = synchronized(doors) { doors.values.toList() }
        all.filter { dead(ctx, it) }.forEach { old ->
            synchronized(rules) {
                val now = synchronized(doors) { doors[old.ip] }   // may have been reopened
                if (now != null && dead(ctx, now)) drop(ctx, now.ip)
            }
        }
    }

    fun sweepAsync(ctx: Context) {
        WebGate.sweepAsync()
        if (synchronized(doors) { doors.isEmpty() }) return
        val c = ctx.applicationContext
        Thread { try { sweep(c) } catch (e: Exception) { Quiet.note("AghDoor.sweepAsync", e) } }.also { it.isDaemon = true }.start()
    }

    fun closeAll(ctx: Context) {
        WebGate.closeAll()
        synchronized(rules) {
            synchronized(doors) { doors.clear() }
            try { RootShell.run(ctx, resetScript(), 10_000) } catch (e: Exception) { Quiet.note("AghDoor.closeAll", e) }
        }
    }

    private fun startSweeper(c: Context) {
        synchronized(doors) {
            if (sweeper?.isAlive == true) return
            sweeper = Thread {
                while (true) {
                    try { Thread.sleep(SWEEP_MS) } catch (_: InterruptedException) { return@Thread }
                    try { sweep(c) } catch (e: Exception) { Quiet.note("AghDoor.sweeper", e) }
                    if (synchronized(doors) { doors.isEmpty().also { if (it) sweeper = null } }) return@Thread
                }
            }.also { it.isDaemon = true; it.start() }
        }
    }
}
