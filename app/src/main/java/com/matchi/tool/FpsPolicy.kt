package com.matchi.tool

object FpsPolicy {
    const val HOT_C = 85.0
    const val COOL_C = 70.0
    const val LAG_HOLD_MS = 60_000L
    const val MIN_SWITCH_MS = 30_000L
    val MODES = setOf("auto", "30", "60")

    fun effective(mode: String, autoFps: Int): Int = when (mode) {
        "30" -> 30
        "60" -> 60
        else -> autoFps
    }

    fun bitrate(fps: Int): Int = if (fps <= 30) 1_200_000 else 2_000_000

    class Auto {
        var fps = 60; private set
        private var holdUntil = 0L
        private var switchedAt = Long.MIN_VALUE / 2

        fun update(nowMs: Long, tempC: Double?, lagged: Boolean): Int {
            if (lagged) holdUntil = nowMs + LAG_HOLD_MS
            val hot = tempC != null && tempC >= HOT_C
            val cool = tempC == null || tempC <= COOL_C
            val want = when {
                hot || nowMs < holdUntil -> 30
                fps == 30 && !cool -> 30
                else -> 60
            }
            if (want != fps && (hot || nowMs - switchedAt >= MIN_SWITCH_MS)) {
                fps = want
                switchedAt = nowMs
            }
            return fps
        }
    }
}
