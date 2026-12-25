package com.matchi.tool

import android.content.Context
import java.io.File

/** Saves each slot's own IMEI once and writes only that saved value back. */
object ImeiRestore {
    private const val DIR = "/data/local/matchitool"
    private val digits = Regex("""(?<!\d)\d{15}(?!\d)""")
    private val spimei = Regex("""SPIMEI\s*=\s*([01])""", RegexOption.IGNORE_CASE)

    data class Reply(val ok: Boolean, val message: String)

    // skat has no port for slot 1 on this device, so slot 1 goes through the vendor service.
    private fun at(ctx: Context, slot: Int, cmd: String): String {
        val q = "'" + cmd.replace("'", "'\\''") + "'"
        val line = if (slot == 0) File(ctx.filesDir, "skat").absolutePath + " -n 0 -c $q" else MatchiAt.command(cmd, slot)
        val r = RootShell.run(ctx, line, 15_000)
        return if (slot == 0) r.content else MatchiAt.decode(r.content)
    }

    private fun current(ctx: Context, slot: Int): String? = digits.find(at(ctx, slot, "AT+CGSN"))?.value

    fun saved(ctx: Context, slot: Int): String? =
        digits.find(RootShell.run(ctx, "cat $DIR/imei_original_$slot 2>/dev/null", 10_000).content)?.value

    private fun usable(n: String): Boolean {
        if (n.all { it == '0' } || n.startsWith("11111111111111")) return false
        val sum = n.mapIndexed { i, c -> val d = (c - '0') * (if (i % 2 == 1) 2 else 1); if (d > 9) d - 9 else d }.sum()
        return sum % 10 == 0
    }

    // Android's own copy of the first slot, for when AT+CGSN gives nothing usable.
    private fun fromAndroid(ctx: Context): String? {
        val out = RootShell.run(ctx, "service call iphonesubinfo 1 s16 com.android.shell", 10_000).content
        val text = Regex("'([^']*)'").findAll(out).joinToString("") { m -> m.groupValues[1].filter { it in '0'..'9' } }
        return digits.find(text)?.value
    }

    fun save(ctx: Context, slot: Int): Reply {
        saved(ctx, slot)?.let { return Reply(true, "SIM $slot: original already saved") }
        val modem = current(ctx, slot)
        // SIM 1 is backed up as reported, placeholder included. SIM 0 must be a real number.
        val n = (if (slot == 1) modem?.takeIf { m -> m.any { it != '0' } } else modem?.takeIf(::usable) ?: fromAndroid(ctx)?.takeIf(::usable))
            ?: return Reply(false, "SIM $slot: no usable IMEI, not saved")
        // A file with no IMEI in it is removed; noclobber keeps a saved original.
        val f = "$DIR/imei_original_$slot"
        val drop = "{ grep -qE '(^|[^0-9])[0-9]{15}([^0-9]|\$)' $f 2>/dev/null || rm -f $f; }"
        val r = RootShell.run(ctx, "mkdir -p $DIR && $drop && (set -C; echo $n > $f)", 10_000)
        return Reply(r.success, "SIM $slot: " + if (r.success) "original saved" else "could not save")
    }

    /** Call before an AT write. Returns why the write must not run, or null. */
    fun blockWrite(ctx: Context, cmd: String): String? {
        val slot = spimei.find(cmd)?.groupValues?.get(1)?.toInt() ?: return null
        return if (saved(ctx, 0) != null && saved(ctx, slot) != null) null
        else "Blocked: press Save original IMEI first"
    }

    fun restore(ctx: Context): Reply {
        val want = (0..1).mapNotNull { s -> saved(ctx, s)?.let { s to it } }
        if (want.isEmpty()) return Reply(false, "No saved original IMEI")
        // Otherwise the boot keeper could put an older value back.
        if (!RootShell.run(ctx, "rm -f $DIR/imei_target.txt $DIR/imei_tries.txt", 10_000).success)
            return Reply(false, "Could not clear the boot keeper files, nothing written")
        val log = mutableListOf<String>()
        var pending = want.filter { (slot, n) ->
            val now = current(ctx, slot)
            // A zeroed slot with only a placeholder saved is left alone: it returns once SIM 0 is restored.
            val idle = !usable(n) && now != null && now.all { it == '0' }
            if (now == n) log.add("SIM $slot: already original")
            else if (idle) log.add("SIM $slot: reads zero, not written. Returns when SIM 0 is restored")
            now != n && !idle
        }
        // No modem restart here: AT+CFUN=1,1 leaves both slots reading zero until a full reboot.
        var written = false
        for (attempt in 1..3) {
            if (pending.isEmpty()) break
            pending = pending.filterNot { (slot, n) ->
                at(ctx, slot, "AT+SPIMEI=$slot,\"$n\"")
                Thread.sleep(2000)
                (current(ctx, slot) == n).also { if (it) { written = true; log.add("SIM $slot: written and verified") } }
            }
        }
        for ((slot, _) in pending) log.add("SIM $slot: NOT restored after 3 tries, the saved original is kept, press Restore again")
        val ok = pending.isEmpty()
        if (written) log.add("Reboot the F50 to finish")
        (0..1).filter { s -> want.none { it.first == s } }.forEach { log.add("SIM $it: no saved original, not touched") }
        return Reply(ok, log.joinToString("\n"))
    }
}
