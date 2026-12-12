package com.matchi.tool

object Cesq {
    data class Values(val lteRsrp: Int?, val lteRsrq: Int?, val nrRsrp: Int?, val nrRsrq: Int?, val nrSinr: Int?)

    private val rx = Regex("""\+CESQ:\s*(\d+),(\d+),(\d+),(\d+),(\d+),(\d+)(?:,(\d+),(\d+),(\d+))?""")

    private fun field(m: MatchResult, i: Int, max: Int): Int? = m.groupValues.getOrNull(i)?.toIntOrNull()?.takeIf { it <= max }

    private fun round(v: Double): Int = Math.round(v).toInt()

    fun parse(text: String): Values? {
        val m = rx.find(text) ?: return null
        val rsrq = field(m, 5, 34)?.let { round(it / 2.0 - 20) }
        val rsrp = field(m, 6, 97)?.let { it - 140 }
        val nrRsrq = field(m, 7, 126)?.let { round(it / 2.0 - 43) }
        val nrRsrp = field(m, 8, 126)?.let { it - 156 }
        val nrSinr = field(m, 9, 126)?.let { round(it / 2.0 - 23) }
        return Values(rsrp, rsrq, nrRsrp, nrRsrq, nrSinr)
    }
}
