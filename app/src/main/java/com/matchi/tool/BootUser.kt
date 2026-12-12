package com.matchi.tool

object BootUser {
    const val SKIPPED_NOTE = "boot capture: root only, skipped"
    const val DMESG = "dmesg 2>&1 | tail -n 500"

    val INFO = """
        echo '--- boot props ---'
        getprop 2>/dev/null | grep -E '^\[(ro\.boot\.bootreason|sys\.boot\.reason|persist\.sys\.boot\.reason|ro\.boottime\.[^]]*)\]'
        echo '--- pstore files ---'
        ls -l /sys/fs/pstore 2>&1
    """.trimIndent()
}

object OldTmpGate {
    enum class Step { RUN, DONE, SKIP_USER }

    fun step(cleaned: Boolean, userMode: Boolean): Step = when {
        cleaned -> Step.DONE
        userMode -> Step.SKIP_USER
        else -> Step.RUN
    }
}
