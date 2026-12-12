package com.matchi.tool

import java.io.File
import org.json.JSONObject

object LanPending {
    const val NAME = "lan_pending.json"
    const val OLD_PATH = "/data/local/matchitool/lan_pending.json"
    const val MAX_AGE_MS = 30L * 60_000L
    const val READ_CMD = "lan_ipaddr,lan_netmask,dhcpEnabled,dhcpStart,dhcpEnd,dhcpLease_hour"

    data class Snap(val ip: String, val mask: String, val start: String, val end: String, val lease: Int)
    data class Note(val old: Snap, val new: Snap, val at: Long)
    data class Seen(val ip: String?, val mask: String?, val dhcpOn: Boolean, val start: String?, val end: String?, val lease: Int?)
    enum class Verdict { EXPIRED, KEEP_NEW, REVERT, USE_OLD, WAIT, GIVE_UP }

    private val v4 = Regex("^(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})$")
    private fun ipOk(t: String?): Boolean { val m = t?.let { v4.matchEntire(it) } ?: return false; return (1..4).all { m.groupValues[it].toInt() <= 255 } }
    private fun addrOk(t: String?) = ipOk(t) && RouterHost.isValid(t!!)

    private fun snap(o: JSONObject?): Snap? {
        o ?: return null
        val ip = o.optString("ip"); val mask = o.optString("mask"); val a = o.optString("start"); val b = o.optString("end"); val lease = o.optInt("lease", -1)
        if (!addrOk(ip) || !ipOk(mask) || !ipOk(a) || !ipOk(b) || lease !in 1..9999) return null
        return Snap(ip, mask, a, b, lease)
    }

    fun parse(text: String?): Note? {
        val j = try { JSONObject((text ?: "").trim()) } catch (_: Exception) { return null }
        val old = snap(j.optJSONObject("old")) ?: return null
        val new = snap(j.optJSONObject("new")) ?: return null
        val at = j.optLong("at", 0L)
        return Note(old, new, at)
    }

    fun file(filesDir: File): File = File(filesDir, NAME)

    fun seenFrom(body: String?): Seen? {
        val j = try { JSONObject((body ?: "").trim()) } catch (_: Exception) { return null }
        fun s(k: String) = j.optString(k, "").trim().ifEmpty { null }
        val on = s("dhcpEnabled")?.lowercase().let { it == "1" || it == "on" || it == "true" }
        val lease = s("dhcpLease_hour")?.let { Regex("^(\\d+)\\s*h?$", RegexOption.IGNORE_CASE).matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
        return Seen(s("lan_ipaddr"), s("lan_netmask"), on, s("dhcpStart"), s("dhcpEnd"), lease)
    }

    /** Does the router report exactly the wanted values? */
    fun matches(want: Snap, seen: Seen): Boolean =
        seen.dhcpOn && seen.ip == want.ip && seen.mask == want.mask && seen.start == want.start && seen.end == want.end && seen.lease == want.lease

    fun decide(note: Note, now: Long, newAnswers: Boolean, seen: Seen?, oldAnswers: Boolean, waitOver: Boolean): Verdict {
        if (note.at <= 0L || now - note.at > MAX_AGE_MS) return Verdict.EXPIRED
        if (newAnswers) {
            if (seen != null) return if (matches(note.new, seen)) Verdict.KEEP_NEW else Verdict.REVERT
            return if (waitOver) Verdict.KEEP_NEW else Verdict.WAIT
        }
        if (oldAnswers && note.old.ip != note.new.ip) return Verdict.USE_OLD
        return if (waitOver) Verdict.GIVE_UP else Verdict.WAIT
    }

    fun revertParams(note: Note): Map<String, String> = linkedMapOf(
        "goformId" to "DHCP_SETTING", "lanIp" to note.old.ip, "lanNetmask" to note.old.mask, "lanDhcpType" to "SERVER",
        "dhcpStart" to note.old.start, "dhcpEnd" to note.old.end, "dhcpLease" to note.old.lease.toString(),
        "dhcp_reboot_flag" to "1", "mac_ip_reset" to if (note.old.ip != note.new.ip) "1" else "0",
    )

    fun hostWithIp(saved: String, ip: String): String { val i = saved.indexOf(':'); return if (i < 0) ip else ip + saved.substring(i) }

    fun appliedOk(note: Note?, ip: String): Boolean = note != null && addrOk(ip) && note.new.ip == ip
}
