package com.matchi.tool

import java.io.File

object AdbFallback {
    const val LOGCAT = "logcat -d -v threadtime -t 500 '*:W'"
    const val KERNEL_DENIED = "Kernel log: not readable over ADB on this firmware (needs root)."
    const val CUT_LINK = "Turning network ADB off would cut the link this app uses. Do it on the phone."
    const val SWITCH_NOTE = "The switch can restart ADB. Check the USB status again."
    const val ALREADY_ON = "Network ADB is already on."

    enum class Via { ADB, APP, ALREADY_ON }

    private val denial = Regex("(?i)klogctl|permission denied|operation not permitted")

    fun kernel(text: String): String = if (text.lines().size <= 3 && denial.containsMatchIn(text)) KERNEL_DENIED else text

    fun usbVia(action: String, ready: Boolean): Via = when {
        !ready || action == "netadb_disable" -> Via.APP
        action == "netadb_enable" -> Via.ALREADY_ON
        else -> Via.ADB
    }

    fun usbNote(action: String, via: Via, success: Boolean): String? = when {
        success -> null
        action == "netadb_disable" -> CUT_LINK
        via == Via.ADB -> SWITCH_NOTE
        else -> AdbShell.NOT_READY
    }

    fun ready(dir: File): Boolean = AdbInstall.probe(dir, 1_500L) == AdbInstall.State.READY

    // The ADB reply carries stdout only, so stderr is merged in the script.
    fun run(dir: File, script: String, timeoutMs: Long): ShellResult {
        val r = AdbInstall.shell(dir, "exec 2>&1\n$script", timeoutMs)
        return ShellResult(r.ok, r.message)
    }

    fun logs(dir: File): Pair<String, String> =
        Pair(run(dir, LOGCAT, 15_000L).content, kernel(run(dir, BootUser.DMESG, 15_000L).content))
}
