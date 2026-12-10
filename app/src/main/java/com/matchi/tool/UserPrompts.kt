package com.matchi.tool

object BatteryAsk {
    const val MAX_ASKS = 2

    enum class Step { NONE, REQUEST, SETTINGS }

    fun step(exempt: Boolean, needed: Boolean, asks: Int, requestResolves: Boolean, settingsResolves: Boolean): Step = when {
        exempt || !needed || asks >= MAX_ASKS -> Step.NONE
        requestResolves -> Step.REQUEST
        settingsResolves -> Step.SETTINGS
        else -> Step.NONE
    }
}

object InstallRoute {
    enum class Route { ROOT, ADB, SESSION, ALLOW_UNKNOWN, ROLLBACK_NEEDS_ROOT }

    fun pick(rootRefused: Boolean, rollback: Boolean, canInstall: Boolean, adbReady: Boolean = false): Route = when {
        !rootRefused -> Route.ROOT
        rollback -> Route.ROLLBACK_NEEDS_ROOT
        adbReady -> Route.ADB
        !canInstall -> Route.ALLOW_UNKNOWN
        else -> Route.SESSION
    }
}

object UnknownSourcesAsk {
    const val MAX_ASKS = 2

    fun due(userMode: Boolean, canInstall: Boolean, asks: Int, settingsResolves: Boolean): Boolean =
        userMode && !canInstall && asks < MAX_ASKS && settingsResolves
}

object AdbWarmup {
    const val MAX_TRIES = 3

    fun due(userMode: Boolean, authorized: Boolean, tries: Int): Boolean = userMode && !authorized && tries < MAX_TRIES
}

object InstallStatus {
    const val SUCCESS = 0
    const val PENDING_USER_ACTION = -1

    fun text(status: Int, message: String?): String {
        val m = message?.trim().orEmpty()
        val base = when (status) {
            SUCCESS -> "Installed"
            PENDING_USER_ACTION -> "Waiting for your confirm tap on the F50 screen"
            2 -> "Blocked by the system"
            3 -> "Cancelled"
            4 -> "The APK is not valid"
            5 -> "Conflicts with the installed app"
            6 -> "Not enough storage"
            7 -> "Not compatible with this device"
            else -> "Install failed"
        }
        return if (m.isEmpty() || status == SUCCESS || status == PENDING_USER_ACTION) base else "$base: $m"
    }
}
