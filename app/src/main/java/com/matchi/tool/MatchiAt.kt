package com.matchi.tool

import android.os.Build

object MatchiAt {
    fun command(cmd: String, slot: Int): String = AtRoute.command(Build.VERSION.SDK_INT, cmd, slot)

    fun matchiUserMode(raw: String): Boolean = AtRoute.binderRefused(raw)

    fun decode(raw: String): String = AtRoute.decode(raw)
}
