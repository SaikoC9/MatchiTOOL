package com.matchi.tool

object AdbStatus {
    const val SHELL_UID = 2000

    class View(val state: String, val uid: Int?, val user: String?, val message: String)

    private val idRx = Regex("""uid=(\d+)\((\w+)\)""")

    fun view(state: AdbInstall.State, id: String?): View = when (state) {
        AdbInstall.State.OFF -> View("off", null, null, "Turn on ADB (port 5555)")
        AdbInstall.State.WAITING -> View("waiting", null, null, "Tap Allow on the phone")
        AdbInstall.State.READY -> {
            val m = id?.let { idRx.find(it) }
            if (m == null) View("ready", null, null, "Connected, user not read")
            else View("ready", m.groupValues[1].toInt(), m.groupValues[2], "")
        }
    }
}
