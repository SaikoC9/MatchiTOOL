package com.matchi.tool

import java.util.TreeMap

internal class UsageDays(var lastDown: Long? = null, var lastUp: Long? = null, val days: TreeMap<String, LongArray> = TreeMap()) {

    fun record(day: String, down: Long, up: Long): Boolean {
        if (down < 0 || up < 0 || !DAY_RX.matches(day)) return false
        val dd = step(lastDown, down)
        val du = step(lastUp, up)
        val changed = lastDown != down || lastUp != up || !days.containsKey(day)
        lastDown = down; lastUp = up
        val e = days.getOrPut(day) { LongArray(2) }
        e[0] += dd; e[1] += du
        while (days.size > KEEP_DAYS) days.pollFirstEntry()
        return changed
    }

    fun encode(): String {
        val sb = StringBuilder("L ").append(lastDown ?: "-").append(' ').append(lastUp ?: "-").append('\n')
        for ((d, v) in days) sb.append("D ").append(d).append(' ').append(v[0]).append(' ').append(v[1]).append('\n')
        return sb.toString()
    }

    companion object {
        const val KEEP_DAYS = 30
        const val MAX_STEP = 200L * 1024 * 1024 * 1024
        private val DAY_RX = Regex("^\\d{4}-\\d{2}-\\d{2}$")

        fun step(last: Long?, now: Long): Long {
            // A small drop is the router restoring an older counter after a reboot, not a reset
            val s = when { last == null -> 0L; now >= last -> now - last; now >= last / 2 -> 0L; else -> now }
            return if (s > MAX_STEP) 0L else s
        }

        fun decode(text: String): UsageDays {
            val u = UsageDays()
            for (line in text.lineSequence()) {
                val p = line.trim().split(' ')
                try {
                    if (p.size == 3 && p[0] == "L") { u.lastDown = p[1].toLongOrNull(); u.lastUp = p[2].toLongOrNull() }
                    else if (p.size == 4 && p[0] == "D" && DAY_RX.matches(p[1])) {
                        val a = p[2].toLong(); val b = p[3].toLong()
                        if (a >= 0 && b >= 0) u.days[p[1]] = longArrayOf(a, b)
                    }
                } catch (_: NumberFormatException) { /* skip the line */ }
            }
            while (u.days.size > KEEP_DAYS) u.days.pollFirstEntry()
            return u
        }
    }
}
