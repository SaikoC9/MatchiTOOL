package com.matchi.tool

import java.util.concurrent.atomic.AtomicLong

class SourceCounters {
    private val seenN = AtomicLong(); private val passedN = AtomicLong(); private val collapsedN = AtomicLong()
    private val droppedN = AtomicLong(); private val gapsN = AtomicLong()

    data class Snapshot(val seen: Long, val passed: Long, val collapsed: Long, val dropped: Long, val gaps: Long) {
        val unaccounted: Long get() = (seen - passed - collapsed - dropped).coerceAtLeast(0L)
    }

    fun seen(n: Long = 1) { seenN.addAndGet(n) }
    fun passed(n: Long = 1) { passedN.addAndGet(n) }
    fun collapsed(n: Long = 1) { collapsedN.addAndGet(n) }
    fun dropped(n: Long = 1) { droppedN.addAndGet(n) }
    fun gap() { gapsN.incrementAndGet() }
    fun reset() { seenN.set(0); passedN.set(0); collapsedN.set(0); droppedN.set(0); gapsN.set(0) }
    fun snapshot() = Snapshot(seenN.get(), passedN.get(), collapsedN.get(), droppedN.get(), gapsN.get())
}

object SourceStats {
    val app = SourceCounters()       // this app's own process log
    val device = SourceCounters()    // whole-device logcat through root
    val kernel = SourceCounters()    // dmesg through root
    val queueDropped = java.util.concurrent.atomic.AtomicLong()

    fun all(): Map<String, SourceCounters.Snapshot> =
        linkedMapOf("app" to app.snapshot(), "device" to device.snapshot(), "kernel" to kernel.snapshot())

    fun reset() { app.reset(); device.reset(); kernel.reset(); queueDropped.set(0) }
}
