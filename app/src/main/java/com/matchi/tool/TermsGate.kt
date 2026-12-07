package com.matchi.tool

internal object TermsGate {
    const val OK = "ok"
    const val PENDING = "pending"
    const val FRESH_WINDOW_MS = 60_000L

    fun firstState(seededVersion: Int, firstInstall: Long, lastUpdate: Long): String =
        if (seededVersion == 0 && lastUpdate - firstInstall in 0..FRESH_WINDOW_MS) PENDING else OK

    fun accepted(state: String?): Boolean = state == OK
}
