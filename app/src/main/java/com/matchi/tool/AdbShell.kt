package com.matchi.tool

object AdbShell {
    const val DEFAULT_MS = 8_000L
    const val MIN_MS = 1_000L
    const val MAX_MS = 30_000L
    const val NOT_READY = "Turn on ADB and tap Allow on the phone"

    fun timeout(requested: Long?): Long = (requested ?: DEFAULT_MS).coerceIn(MIN_MS, MAX_MS)

    fun refusal(state: AdbInstall.State): String? = if (state == AdbInstall.State.READY) null else NOT_READY
}
