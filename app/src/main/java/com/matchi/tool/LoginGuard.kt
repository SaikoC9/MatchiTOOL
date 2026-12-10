package com.matchi.tool

class LoginGuard(private val clock: () -> Long = { System.currentTimeMillis() }) {
    private class Ip(var count: Int, var last: Long, var strikes: Int, var lockUntil: Long)

    private val ips = HashMap<String, Ip>()
    private var gFails = 0
    private var gLast = 0L
    private var loopFails = 0
    private var loopLast = 0L
    private var loopSleepers = 0
    private var loopDayStart = 0L
    private var loopDayFails = 0
    private var attemptsInFlight = 0
    private var loopInFlight = 0
    private val routerAsks = ArrayDeque<Long>()
    private val routerAsksByIp = HashMap<String, ArrayDeque<Long>>()

    fun retryAfterMs(ip: String, loopback: Boolean): Long = synchronized(this) {
        val now = clock()
        if (loopback) return 0L
        var wait = 0L
        ips[ip]?.let { wait = maxOf(wait, it.lockUntil - now) }
        if (gFails > GLOBAL_FREE && now - gLast <= GLOBAL_WINDOW_MS) {
            val w = minOf(GLOBAL_BASE_WAIT_MS shl minOf(gFails - GLOBAL_FREE - 1, 10), GLOBAL_MAX_WAIT_MS)
            wait = maxOf(wait, gLast + w - now)
        }
        maxOf(0L, wait)
    }

    fun tryBeginAttempt(loopback: Boolean = false): Boolean = synchronized(this) {
        if (loopback) { if (loopInFlight >= MAX_PARALLEL_LOOPBACK) false else { loopInFlight++; true } }
        else if (attemptsInFlight >= MAX_PARALLEL_ATTEMPTS) false else { attemptsInFlight++; true }
    }
    fun endAttempt(loopback: Boolean = false) = synchronized(this) {
        if (loopback) { if (loopInFlight > 0) loopInFlight-- } else if (attemptsInFlight > 0) attemptsInFlight--
    }

    /** Record a wrong password. */
    fun failed(ip: String, loopback: Boolean) = synchronized(this) {
        val now = clock()
        if (loopback) {
            if (now - loopLast > GLOBAL_WINDOW_MS) loopFails = 0
            loopFails++; loopLast = now
            if (now - loopDayStart > LOOP_DAY_MS) { loopDayStart = now; loopDayFails = 0 }
            loopDayFails++
            return
        }
        if (now - gLast > GLOBAL_WINDOW_MS) gFails = 0
        gFails++; gLast = now
        if (ip !in ips && ips.size >= MAX_TRACKED) ips.entries.minByOrNull { it.value.last }?.key?.let { ips.remove(it) }
        val e = ips.getOrPut(ip) { Ip(0, now, 0, 0) }
        if (now - e.last > STRIKE_FORGET_MS) e.strikes = 0
        if (now - e.last > COUNT_DECAY_MS && now >= e.lockUntil) e.count = 0
        e.count++; e.last = now
        if (e.count >= MAX_FAILS) {
            e.strikes++
            e.lockUntil = now + minOf(LOCK_MS shl minOf(e.strikes - 1, 10), MAX_LOCK_MS)
            e.count = 0
        }
    }

    fun succeeded(ip: String, loopback: Boolean) = synchronized(this) {
        if (loopback) { loopFails = 0; loopDayFails = 0; return }
        ips.remove(ip)
        gFails = 0
    }

    fun failCount(ip: String): Int = synchronized(this) {
        val e = ips[ip] ?: return 0
        if (clock() - e.last > COUNT_DECAY_MS) 0 else e.count
    }

    fun loopbackDelayMs(): Long = synchronized(this) {
        val now = clock()
        if (now - loopDayStart <= LOOP_DAY_MS && loopDayFails >= LOOP_DAILY_CAP) return LOOP_CAPPED_MS
        if (now - loopLast > GLOBAL_WINDOW_MS) return LOOP_BASE_MS
        if (loopFails < 5) LOOP_BASE_MS else minOf(LOOP_BASE_MS * (1L shl minOf(loopFails - 4, 3)), LOOP_MAX_MS)
    }

    fun enterLoopbackDelay(): Boolean = synchronized(this) {
        if (loopSleepers >= MAX_LOOPBACK_SLEEPERS) false else { loopSleepers++; true }
    }
    fun leaveLoopbackDelay() = synchronized(this) { if (loopSleepers > 0) loopSleepers-- }

    fun mayAskRouter(ip: String = ""): Boolean = synchronized(this) {
        val now = clock()
        while (routerAsks.isNotEmpty() && now - routerAsks.first() > ROUTER_WINDOW_MS) routerAsks.removeFirst()
        if (routerAsksByIp.size > MAX_TRACKED) {
            routerAsksByIp.values.forEach { q -> while (q.isNotEmpty() && now - q.first() > ROUTER_WINDOW_MS) q.removeFirst() }
            routerAsksByIp.entries.removeAll { it.value.isEmpty() }
        }
        val mine = routerAsksByIp.getOrPut(ip) { ArrayDeque() }
        while (mine.isNotEmpty() && now - mine.first() > ROUTER_WINDOW_MS) mine.removeFirst()
        if (mine.size >= ROUTER_BUDGET || routerAsks.size >= ROUTER_GLOBAL_BUDGET) false
        else { mine.addLast(now); routerAsks.addLast(now); true }
    }

    companion object {
        const val MAX_FAILS = 8
        const val LOCK_MS = 60_000L
        const val MAX_LOCK_MS = 15L * 60_000L
        const val LOCK_WINDOW_MS = 60_000L
        const val STRIKE_FORGET_MS = 60L * 60_000L
        const val COUNT_DECAY_MS = STRIKE_FORGET_MS
        const val LOOP_DAY_MS = 24L * 60L * 60_000L
        const val LOOP_DAILY_CAP = 300
        const val LOOP_CAPPED_MS = 30_000L
        const val GLOBAL_FREE = 12
        const val GLOBAL_WINDOW_MS = 10L * 60_000L
        const val GLOBAL_BASE_WAIT_MS = 2_000L
        const val GLOBAL_MAX_WAIT_MS = 30_000L
        const val MAX_TRACKED = 256
        const val LOOP_BASE_MS = 2_000L
        const val LOOP_MAX_MS = 10_000L
        const val MAX_LOOPBACK_SLEEPERS = 4
        const val MAX_PARALLEL_LOOPBACK = 4
        const val MAX_PARALLEL_ATTEMPTS = 2
        const val ROUTER_BUDGET = 3          // per address
        const val ROUTER_GLOBAL_BUDGET = 9
        const val ROUTER_WINDOW_MS = 10L * 60_000L
    }
}
