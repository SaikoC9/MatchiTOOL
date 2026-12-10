package com.matchi.tool

internal class ViewerLock(private val idleMs: Long = IDLE_MS) {
    private var owner: String? = null
    private var seenAt = 0L

    @Synchronized fun mayChange(viewer: String, now: Long): Boolean {
        val o = owner
        if (o == null || o == viewer || now - seenAt > idleMs) { owner = viewer; seenAt = now; return true }
        return false
    }

    companion object { const val IDLE_MS = 10_000L }
}
