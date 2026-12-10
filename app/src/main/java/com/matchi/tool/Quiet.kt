package com.matchi.tool

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object Quiet {
    const val FIRST_N = 5L
    const val EVERY_N = 100L

    @Volatile var sink: (String, String) -> Unit = { _, _ -> }

    private val counts = ConcurrentHashMap<String, AtomicLong>()
    private val reporting = ThreadLocal<Boolean>()

    /** Number of failures seen at [site] (reported or not). */
    fun count(site: String): Long = counts[site]?.get() ?: 0L

    /** Total failures seen at all sites. */
    fun total(): Long = counts.values.sumOf { it.get() }

    fun snapshot(): List<Pair<String, Long>> = counts.entries.map { it.key to it.value.get() }.sortedByDescending { it.second }

    /** Forget all counts (tests). */
    fun reset() { counts.clear() }

    /** True when the n-th failure at a site is written to the log. */
    fun shouldReport(n: Long): Boolean = n <= FIRST_N || n % EVERY_N == 0L

    fun note(site: String, error: Throwable) {
        val n = counts.getOrPut(site) { AtomicLong() }.incrementAndGet()
        if (!shouldReport(n)) return
        if (reporting.get() == true) return
        reporting.set(true)
        try {
            val detail = "${error.javaClass.simpleName}: ${error.message ?: "no message"}"
            sink(site, if (n > FIRST_N) "$detail (failure #$n)" else detail)
        } catch (_: Throwable) {
        } finally {
            reporting.set(false)
        }
    }

    inline fun <T> orElse(site: String, fallback: T, block: () -> T): T =
        try { block() } catch (e: Exception) { note(site, e); fallback }

    /** Run [block]; if it throws an Exception, record it. */
    inline fun attempt(site: String, block: () -> Unit) {
        try { block() } catch (e: Exception) { note(site, e) }
    }
}
