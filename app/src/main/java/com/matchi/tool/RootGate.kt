package com.matchi.tool

object RootGate {
    const val MAX_SESSION_MS = 4L * 60 * 60 * 1000

    /** True when the session is known and young enough. */
    fun freshEnough(ageMs: Long?, maxMs: Long = MAX_SESSION_MS): Boolean = ageMs != null && ageMs >= 0 && ageMs <= maxMs

    fun insecureNeedsConfirm(tlsActive: Boolean, loopback: Boolean, confirmHeader: String?): Boolean =
        !tlsActive && !loopback && confirmHeader != "1"

    fun insecureRefused(tlsActive: Boolean, loopback: Boolean, allowOverHttp: Boolean): Boolean =
        !tlsActive && !loopback && !allowOverHttp

    enum class Refusal(val code: String) { INSECURE_OFF("insecure-off"), INSECURE("insecure"), REAUTH("reauth") }

    fun decide(tlsActive: Boolean, loopback: Boolean, allowOverHttp: Boolean, confirmHeader: String?, sessionAgeMs: Long?, maxMs: Long = MAX_SESSION_MS): Refusal? = when {
        insecureRefused(tlsActive, loopback, allowOverHttp) -> Refusal.INSECURE_OFF
        insecureNeedsConfirm(tlsActive, loopback, confirmHeader) -> Refusal.INSECURE
        !freshEnough(sessionAgeMs, maxMs) -> Refusal.REAUTH
        else -> null
    }

    private val smsListRx = Regex("^content query --uri content://sms --projection [a-z_]+(:[a-z_]+)* --sort \"date DESC\" 2>&1 \\| head -c [0-9]{1,7}$")

    fun isSmsListRead(cmd: String): Boolean = cmd.length <= 200 && smsListRx.matches(cmd.trim())

    val CPU_LIVE_CMD: String = """cs() { while read l; do case "§l" in cpu*) echo "§1§l";; *) break;; esac; done < /proc/stat; }; cs A; sleep 0.5; cs B; S=/sys/devices/system/cpu; p=7; [ -r §S/possible ] && read p < §S/possible; mx=§{p##*[-,]}; case §mx in ""|*[!0-9]*) mx=7;; esac; [ §mx -gt 15 ] && mx=15; n=0; while [ §n -le §mx ]; do d=§S/cpu§n; o=1; f=0; m=0; if [ ! -d §d ]; then o=0; else [ -r §d/online ] && read o < §d/online; [ -r §d/cpufreq/cpuinfo_max_freq ] && read m < §d/cpufreq/cpuinfo_max_freq; if [ "§o" = 1 ] && [ -r §d/cpufreq/scaling_cur_freq ]; then read f < §d/cpufreq/scaling_cur_freq; fi; fi; echo "F:§n §o §f §m"; n=§((n+1)); done; read c < /proc/stat; echo "cpu: §c"; true""".replace('§', '$')

    fun isCpuLiveRead(cmd: String): Boolean = cmd.length <= 1200 && cmd.trim() == CPU_LIVE_CMD

    private val queryRx = Regex("^AT(\\+[A-Z0-9_]+)?(\\?|=\\?)$", RegexOption.IGNORE_CASE)
    private val bareReads = setOf("AT", "ATI", "AT+CSQ", "AT+CESQ", "AT+CGSN", "AT+CIMI", "AT+CCID", "AT+CNUM", "AT+CGMR", "AT+CGMM", "AT+CGMI")

    fun isReadOnlyAt(cmd: String): Boolean {
        val c = cmd.trim()
        if (c.isEmpty() || c.length > 64) return false
        return c.uppercase() in bareReads || queryRx.matches(c)
    }
}
