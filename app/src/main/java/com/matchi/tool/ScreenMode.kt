package com.matchi.tool

object ScreenMode {
    const val OFF_REASON = "Turn on ADB (port 5555) and allow MatchiTOOL"
    const val WAITING_REASON = "Waiting for ADB. Tap Allow on the F50 when it asks"

    class Choice(val mode: String, val reason: String)

    fun choose(listening: Boolean, ready: Boolean): Choice = when {
        ready -> Choice("video", "")
        listening -> Choice("off", WAITING_REASON)
        else -> Choice("off", OFF_REASON)
    }
}
